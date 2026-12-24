package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

// Settings for the BYD vehicle integrations (SPEC 10.9). Process-wide holders, started in
// VelaApp, each a mutableStateOf mirror over the shared vela_settings file. All default off: the
// features touch a car's displays and HAL and must be chosen, never on for a phone or an unrelated
// head unit.

/** The cluster map (a Presentation on a BYD cluster display). [display] is the chosen display's
 *  name, null for the first one Vela offers. */
object ClusterMapPref {
    val on = mutableStateOf(false)
    val display = mutableStateOf<String?>(null)

    fun init(context: Context) {
        val p = prefs(context)
        on.value = p.getBoolean(KEY_ON, false)
        display.value = p.getString(KEY_DISPLAY, null)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY_ON, value).apply()
    }

    fun setDisplay(context: Context, name: String?) {
        display.value = name
        prefs(context).edit().putString(KEY_DISPLAY, name).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_ON = "cluster_map_on"
    private const val KEY_DISPLAY = "cluster_map_display"
}

/**
 * The cluster map's adb route (SPEC 10.9, The adb cluster route): reach a cluster display the
 * firmware hides from apps through the car's own adb. Off by default, and offered only where no
 * cluster display is visible to the app, so a car where the Presentation path works never sees it.
 */
/**
 * Show the cluster map without a drive: the map is drawn on the cluster whenever the cluster map
 * is on, as a follow map, instead of only while navigating a route. Off by default.
 */
object ClusterAlwaysPref {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY_ON, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY_ON, value).apply()
    }

    /** The main map's cluster button flips the same setting as Settings and refreshes the screen. */
    fun toggle(context: Context) {
        set(context, !on.value)
        app.vela.vehicle.VehicleCapabilities.clusterController?.onSettingChanged()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_ON = "cluster_map_always"
}

object ClusterAdbPref {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY_ON, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY_ON, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_ON = "cluster_adb_on"
}

/**
 * The BYD cluster firmware path the driver picks in Settings (SPEC 10.9): software before 0926
 * hides nothing, so the cluster map uses the public Presentation route and the adb route is not
 * offered. Software 0926 and later may hide the cluster displays from apps, so the adb route is
 * allowed to identify the cluster screen. The app cannot see the firmware version itself; the
 * driver picks the path (pre-0926 by default).
 */
object ClusterFirmwarePref {
    val adbPath = mutableStateOf(false)

    fun init(context: Context) {
        adbPath.value = prefs(context).getBoolean(KEY_ADB, false)
    }

    fun set(context: Context, value: Boolean) {
        adbPath.value = value
        prefs(context).edit().putBoolean(KEY_ADB, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_ADB = "cluster_firmware_adb"
}

/** The windshield HUD (road-info frames to the glass over the SOME/IP gateway). */
object SomeIpHudPref {
    val on = mutableStateOf(false)
    /** The rich frame (SPEC 10.9): street names, exit numbers and the roundabout picture, for a
     *  glass that draws them. Off by default; the adb dial `hudRich` still forces it on. */
    val detailed = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        detailed.value = prefs(context).getBoolean(KEY_DETAILED, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setDetailed(context: Context, value: Boolean) {
        detailed.value = value
        prefs(context).edit().putBoolean(KEY_DETAILED, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "someip_hud_on"
    private const val KEY_DETAILED = "someip_hud_detailed"
}

/** Other HUD: the BYD Mate HUD frame path (HudProtobufBuilder) sent to the windshield HUD. */
object OtherHudPref {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "other_hud_on"
}

/** The FCE cluster HUD (vendor vehicle properties on head units that have the FCE HAL). */
object FceClusterHudPref {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "fce_cluster_hud_on"
}
