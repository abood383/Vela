package app.vela.vehicle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import app.vela.core.nav.NavSession
import app.vela.core.vehicle.RoadExtras
import app.vela.core.vehicle.SomeIpGuideLine
import app.vela.core.vehicle.SomeIpHudArrows
import app.vela.core.vehicle.SomeIpHudFrame
import app.vela.core.vehicle.VehicleSupport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Drives a BYD windshield HUD from the live [NavSession] over the SOME/IP gateway (SPEC 10.9): the
 * arrow picture, distance, next road and ETA while guiding, cleared when the drive ends. It is the
 * glass transport, separate from the FCE cluster HUD and from the cluster map. Off unless the head
 * unit has the gateway and the user turned it on; it binds nothing on a head unit that lacks it.
 *
 * The arrow is Vela's own maneuver glyph rendered to a transparent PNG (the head unit draws it from
 * field 8); the maneuver id in field 28 is the shared table. Reads navigation on the caller's
 * scope and hands frames to [SomeIpHudTransport], which serializes the Binder work off the main
 * thread. The gateway is probed on each update, so a head unit that gains the service after launch
 * (or after the user turns the setting on) still attaches without a process restart.
 */
class SomeIpHud(
    private val appContext: Context,
    private val navSession: NavSession,
) {
    @Volatile var support: VehicleSupport = VehicleSupport.UNKNOWN
        private set

    private var transport: SomeIpHudTransport? = null
    private var job: Job? = null
    private var clearedOnce = false
    private var lastRich = false
    private val etaFormat = SimpleDateFormat("HH:mm", Locale.US)

    // Cumulative-distance array cached per route polyline, so the guide-line geometry is not O(route)
    // every tick. Keyed on the polyline instance: a new route is a new list.
    private var cumPoly: List<app.vela.core.model.LatLng>? = null
    private var cumArr: DoubleArray? = null

    /** Follows navigation for the life of the process. The setting and the gateway presence are
     *  read live on each update, so turning the feature on or a late-appearing gateway takes effect
     *  without a restart. */
    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = navSession.state.onEach { refresh(it) }.launchIn(scope)
        // Probe once so Diagnostics does not stay UNKNOWN until the first nav tick.
        if (!SomeIpHudTransport.available(appContext)) support = VehicleSupport.NOT_PRESENT
    }

    fun stop() {
        job?.cancel()
        job = null
        transport?.stop()
        transport = null
    }

    /** The settings screen calls this when the windshield-HUD toggle changes. Turning it off blanks
     *  the glass at once (the keepalive would otherwise keep re-firing the last frame until the next
     *  navigation update, which may not come while the car is stopped). Turning it on re-probes the
     *  gateway and refreshes from the current nav state. */
    fun onSettingChanged() {
        if (!app.vela.ui.SomeIpHudPref.on.value) {
            transport?.clear(lastRich)
            clearedOnce = true
        } else {
            refresh(navSession.state.value)
        }
    }

    private fun refresh(s: NavSession.State) {
        val maneuver = s.route?.maneuvers?.getOrNull(s.nav.stepIndex)
        val guiding = app.vela.core.vehicle.someIpHudGuiding(
            enabled = app.vela.ui.SomeIpHudPref.on.value,
            navigating = s.navigating, paused = s.paused, arrived = s.arrived, hasManeuver = maneuver != null,
        )
        if (!guiding) {
            if (!clearedOnce) {
                transport?.clear(lastRich)
                clearedOnce = true
            }
            // Resolve support at most once while idle, and only with the feature on: the probe is a
            // PackageManager IPC, so do not run it on the main thread every tick. A late-appearing
            // gateway is still caught by ensureTransport when guiding starts.
            if (transport == null && support == VehicleSupport.UNKNOWN && app.vela.ui.SomeIpHudPref.on.value) {
                support = if (SomeIpHudTransport.available(appContext)) VehicleSupport.AVAILABLE else VehicleSupport.NOT_PRESENT
            }
            return
        }
        val t = ensureTransport() ?: return
        clearedOnce = false
        val rich = app.vela.ui.SomeIpHudPref.detailed.value || app.vela.ui.AppTune.localOn(DIAL_RICH)
        lastRich = rich
        val other = app.vela.ui.OtherHudPref.on.value
        val frame = runCatching {
            if (other) buildOtherFrame(s, maneuver!!) else buildFrame(s, maneuver!!, rich)
        }.getOrNull() ?: return
        val mapSpec = if (rich && !other) mapCardSpec(s, maneuver!!) else null
        t.send(frame, mapSpec, fast = rich && !other)
        support = t.support
    }

    // The 0x8003 map-window card inputs: the maneuver, distance, road and a remaining summary. Only
    // built in rich mode; the transport renders it off the main thread, once per content change.
    private fun mapCardSpec(s: NavSession.State, maneuver: app.vela.core.model.Maneuver): SomeIpMapCard.Spec {
        val remaining = listOfNotNull(
            distanceSummary(s.remainingDistance),
            remainingTimeText(s.remainingDuration),
        ).joinToString(" · ").ifEmpty { null }
        return SomeIpMapCard.Spec(maneuver.type, SomeIpMapCard.distanceText(s.nav.distanceToNextManeuver.toInt()), app.vela.core.vehicle.HudRoadText.of(maneuver), remaining)
    }

    private fun distanceSummary(meters: Double): String? {
        if (meters <= 0) return null
        return if (meters >= 1000) String.format(Locale.US, "%.1f km", meters / 1000.0) else "${meters.toInt()} m"
    }

    @Volatile private var lastLogged: String? = null
    @Volatile private var lastProbed: app.vela.core.model.Maneuver? = null

    /** The maneuver with its local-script road names swapped for the basemap's Latin forms, the same
     *  swap the banner makes ([SpokenScript.forDisplay]), always for a Latin reader: the glass draws
     *  Latin only. A name with no Latin form keeps its script, and [HudRoadText] then leaves it out. */
    private fun latinized(m: app.vela.core.model.Maneuver): app.vela.core.model.Maneuver {
        val dict = roadNameLatin
        if (dict.isEmpty()) return m
        fun r(t: String) = app.vela.core.voice.SpokenScript.forDisplay(t, "en", dict)
        return m.copy(instruction = r(m.instruction), road = m.road?.let(::r))
    }

    /** A roundabout's exit angle: its geometry, else measured on the route line (Google steps). */
    private fun rbAngle(s: NavSession.State, m: app.vela.core.model.Maneuver): Double? {
        m.roundabout?.let { return it.exitAngleDeg }
        if (m.type != app.vela.core.model.ManeuverType.ROUNDABOUT && m.type != app.vela.core.model.ManeuverType.EXIT_ROUNDABOUT) return null
        val route = s.route ?: return m.roundabout?.exitAngleDeg
        rbCache?.let { (k, v) -> if (k === m) return v }
        val v = app.vela.core.vehicle.RoundaboutExitAngle.of(route.legs.flatMap { it.maneuvers }, m, route.polyline)
        rbCache = m to v
        return v
    }

    /** The last maneuver's angle, so the route line is scanned once per roundabout, not per frame. */
    @Volatile private var rbCache: Pair<app.vela.core.model.Maneuver, Double?>? = null

    private fun buildFrame(s: NavSession.State, maneuver: app.vela.core.model.Maneuver, rich: Boolean): ByteArray {
        val dist = s.nav.distanceToNextManeuver.toInt()
        // adb-only probe (SPEC 10.9): `setprop debug.vela.tune.hudRoad "<text>"` replaces the road text.
        val road = app.vela.ui.AppTune.text("hudRoad") ?: app.vela.core.vehicle.HudRoadText.of(latinized(maneuver))
        // No place name in a log (CLAUDE.md, location hygiene): only the text's shape.
        val shown = "type=${maneuver.type} dist=$dist roadChars=${road.length} roadBytes=${road.toByteArray().size} nonAscii=${road.any { it.code > 127 }} exitText=${road.startsWith("Exit ")} instrOnto=${maneuver.instruction.contains(" onto ")} instrExitNo=${app.vela.core.vehicle.HudRoadText.roundaboutExit(maneuver.instruction)} instrNonAscii=${maneuver.instruction.any { it.code > 127 }} storedExit=${maneuver.roundaboutExit} rbAngle=${rbAngle(s, maneuver)?.toInt()} latinNames=${roadNameLatin.size}"
        if (shown != lastLogged) {
            lastLogged = shown
            Log.d(TAG, "frame $shown")
            // What the roundabout detector sees round this step (angles and meters only).
            if (lastProbed !== maneuver) s.route?.let { r ->
                lastProbed = maneuver
                val ms = r.legs.flatMap { it.maneuvers }
                Log.d(TAG, "rbProbe type=${maneuver.type} source=${r.source} geom=${maneuver.roundabout != null} " +
                    app.vela.core.data.RoundaboutDetect.probe(ms, ms.indexOf(maneuver), r.polyline))
            }
        }
        val eta = etaFormat.format(Date(System.currentTimeMillis() + (s.remainingDuration * 1000).toLong()))
        val png = arrowPng(maneuver, rbAngle(s, maneuver))
        if (!rich) {
            return SomeIpHudFrame.guidance(SomeIpHudFrame.maneuverId(maneuver), dist, road, eta, png)
        }
        // Rich mode (dev dial): the stock-vocabulary id, real route progress and a world-anchored
        // guide line, all from Vela's own route and distance traveled. Still car-unverified.
        // adb-only probe (SPEC 10.9) for learning a glass's arrow vocabulary on a drive: a fixed
        // arrow code (`setprop debug.vela.tune.hudArrow <n>`). Unset, the frame is unchanged.
        val f28 = app.vela.ui.AppTune.local("hudArrow")?.toInt()?.takeIf { it > 0 }
            ?: SomeIpHudArrows.roundaboutAsTurn(maneuver, SomeIpHudArrows.Table.LAUNCHERMAP, rbAngle(s, maneuver))
            ?: SomeIpHudArrows.of(maneuver, SomeIpHudArrows.Table.LAUNCHERMAP)
        // The route's own polyline, which traveledM and distanceToNextManeuver are measured along
        // (NavEngine), NOT the display-only drawPolyline, or the car point would sit off the route.
        val poly = s.route?.polyline ?: emptyList()
        val carM = s.nav.traveledM
        val derived = if (poly.size >= 2)
            SomeIpGuideLine.extras(poly, cumFor(poly), carM, carM + s.nav.distanceToNextManeuver, carM + s.remainingDistance)
        else SomeIpGuideLine.Derived()
        val extras = RoadExtras(
            remainingMeters = s.remainingDistance.toInt().takeIf { it >= 0 },
            remainingSeconds = s.remainingDuration.toInt().takeIf { it >= 0 },
            remainingTimeText = remainingTimeText(s.remainingDuration),
            carLon = derived.carLon, carLat = derived.carLat, headingDeg = derived.headingDeg,
            progress = derived.progress, guideLineJson = derived.guideLineJson, maneuverPoint = derived.maneuverPoint,
        )
        return SomeIpHudFrame.guidanceRich(f28, dist, road, eta, png, extras)
    }

    /** Other HUD: the BYD Mate HUD frame (OtherHudFrame). It uses the LAUNCHERMAP maneuver id
     *  vocabulary (gaode code) and the minimal field set with the distance/ETA/road. The PNG arrow
     *  picture is the same glyph SomeIpHud draws for the stock frame. */
    private fun buildOtherFrame(s: NavSession.State, maneuver: app.vela.core.model.Maneuver): ByteArray {
        val dist = s.nav.distanceToNextManeuver.toInt()
        val road = app.vela.core.vehicle.HudRoadText.of(latinized(maneuver))
        val eta = etaFormat.format(Date(System.currentTimeMillis() + (s.remainingDuration * 1000).toLong()))
        val png = arrowPng(maneuver, rbAngle(s, maneuver))
        val gaode = SomeIpHudArrows.roundaboutAsTurn(maneuver, SomeIpHudArrows.Table.LAUNCHERMAP, rbAngle(s, maneuver))
            ?: SomeIpHudArrows.of(maneuver, SomeIpHudArrows.Table.LAUNCHERMAP)
        return OtherHudFrame.buildFrame(
            maneuverGaode = gaode,
            distanceMeters = dist,
            road = road,
            etaString = eta,
            totalDistMeters = s.remainingDistance.toInt().coerceAtLeast(0),
            speedLimit = 0,
            maneuverIconPng = png,
            speedSignPng = null,
        )
    }

    // Remaining travel time for field 27, dev-only (adb dial), so plain English is acceptable here.
    private fun remainingTimeText(seconds: Double): String? {
        if (seconds <= 0) return null
        val total = (seconds / 60).toInt()
        return if (total < 60) "$total min" else "${total / 60} h ${total % 60} min"
    }

    // Cumulative distances for this polyline, recomputed only when the route changes.
    private fun cumFor(poly: List<app.vela.core.model.LatLng>): DoubleArray {
        if (poly === cumPoly) return cumArr!!
        val a = app.vela.core.nav.RouteProjection.cumulative(poly)
        cumPoly = poly; cumArr = a
        return a
    }

    /** Attach the transport the first time the gateway is present. Returns null while absent. */
    private fun ensureTransport(): SomeIpHudTransport? {
        transport?.let { return it }
        if (!SomeIpHudTransport.available(appContext)) {
            support = VehicleSupport.NOT_PRESENT
            return null
        }
        transport = SomeIpHudTransport(appContext)
        support = VehicleSupport.AVAILABLE
        Log.i(TAG, "SOME/IP HUD transport ready")
        return transport
    }

    // Vela's own maneuver glyph on a transparent background, as PNG bytes. Null (empty field 8) if
    // it cannot be drawn; the frame still carries the maneuver id and the readouts.
    private fun arrowPng(m: app.vela.core.model.Maneuver, rbAngle: Double? = null): ByteArray? = runCatching {
        // A roundabout with a known exit gets its own picture with the exit where it leaves; the
        // stock glyph is one circle with a straight arrow for every exit (SPEC 10.9). Traffic is
        // taken as counter-clockwise when the route does not say (Google steps carry no geometry).
        val bmp = if (rbAngle != null && (m.roundabout != null || m.type == app.vela.core.model.ManeuverType.ROUNDABOUT || m.type == app.vela.core.model.ManeuverType.EXIT_ROUNDABOUT))
            HudRoundaboutPicture.draw(rbAngle, m.roundabout?.clockwise ?: false, GLYPH_PX)
        else app.vela.service.NavGlyphs.bitmap(m.type, GLYPH_PX, Color.TRANSPARENT)
        ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
    }.getOrNull()

    companion object {
        /** Local road name to its Latin form, filled as nav tiles load (MapViewModel.onNavRoadLatin)
         *  and cleared when a drive ends; the banner and the voice read the same table. */
        @Volatile var roadNameLatin: Map<String, String> = emptyMap()
        private const val TAG = "VelaSomeIp"
        private const val GLYPH_PX = 128
        /** adb-only dev dial (`setprop debug.vela.tune.hudRich 1`) that forces the rich frame on,
         *  whatever the "Detailed windshield guidance" setting says. */
        private const val DIAL_RICH = "hudRich"
    }
}
