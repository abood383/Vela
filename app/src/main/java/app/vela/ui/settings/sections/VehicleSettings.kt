package app.vela.ui.settings.sections

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.vela.R
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.PageIntro
import app.vela.ui.settings.SelectableRow
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.vehicle.ClusterMapController
import app.vela.vehicle.FceCarPropertyTransport
import app.vela.vehicle.SomeIpHudTransport
import app.vela.vehicle.SteeringWheelService
import app.vela.vehicle.VehicleCapabilities

/**
 * The BYD vehicle page (SPEC 10.9): every BYD integration in one place, reached straight from
 * the Settings hub instead of sitting at the bottom of Navigation. Every row is off by default
 * and independent: a car may offer one and not another. The rows describe what the driver gets.
 */
@Composable
internal fun VehicleSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    SettingsScaffold(stringResource(R.string.settings_vehicle_screen), onBack) {
        Spacer(Modifier.height(4.dp))
        PageIntro(stringResource(R.string.settings_vehicle_intro))
        VehicleSettingsGroup()
        Spacer(Modifier.height(8.dp))
        // Cluster and wheel status (SPEC 10.9): what the vehicle integrations can do on this head
        // unit, read live. On a phone or an unsupported car every line reads "not present". It adds
        // no analytics or telemetry; it only reports local capability states.
        SettingsGroup(title = stringResource(R.string.settings_vehicle_diagnostics)) {
            for (line in app.vela.vehicle.VehicleCapabilities.report(context)) {
                Hint("${line.label}: ${line.state.name.lowercase().replace('_', ' ')}" +
                    (line.detail?.let { " ($it)" } ?: ""))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The vehicle integration rows (SPEC 10.9), every row off by default. The rows describe what the
 * driver gets, never the mechanism, and each is independent: a car may offer one and not another.
 */
@Composable
internal fun VehicleSettingsGroup() {
    val context = LocalContext.current
    SettingsGroup(title = stringResource(R.string.settings_vehicle_group)) {
        // The cluster firmware path. The app cannot read the BYD software version, so the driver
        // picks the path: before 0926 the cluster display is visible to apps and no adb is used;
        // 0926 and later may hide it, so the adb route is allowed to identify the screen.
        Hint(stringResource(R.string.settings_cluster_firmware))
        SelectableRow(
            label = stringResource(R.string.settings_cluster_firmware_pre),
            selected = !app.vela.ui.ClusterFirmwarePref.adbPath.value,
            onClick = {
                app.vela.ui.ClusterFirmwarePref.set(context, false)
                VehicleCapabilities.clusterController?.onSettingChanged()
            },
        )
        SelectableRow(
            label = stringResource(R.string.settings_cluster_firmware_adb),
            selected = app.vela.ui.ClusterFirmwarePref.adbPath.value,
            onClick = {
                app.vela.ui.ClusterFirmwarePref.set(context, true)
                VehicleCapabilities.clusterController?.onSettingChanged()
            },
        )
        Hint(stringResource(
            if (app.vela.ui.ClusterFirmwarePref.adbPath.value) R.string.settings_cluster_firmware_adb_hint
            else R.string.settings_cluster_firmware_pre_hint
        ))
        GroupDivider()
        // The cluster map (a Presentation on the cluster display).
        ToggleRow(
            label = stringResource(R.string.settings_cluster_map),
            checked = app.vela.ui.ClusterMapPref.on.value,
            onCheckedChange = {
                app.vela.ui.ClusterMapPref.set(context, it)
                VehicleCapabilities.clusterController?.onSettingChanged()
            },
            hint = stringResource(R.string.settings_cluster_map_hint),
        )
        if (app.vela.ui.ClusterMapPref.on.value) {
            val controller = VehicleCapabilities.clusterController
            val targets = controller?.targets().orEmpty()
            if (targets.isEmpty()) {
                Hint(stringResource(R.string.settings_cluster_map_none))
                // The adb route is offered only when the app sees no cluster display and the
                // driver picked the 0926-and-later firmware path (SPEC 10.9).
                if (app.vela.ui.ClusterFirmwarePref.adbPath.value) {
                    ToggleRow(
                        label = stringResource(R.string.settings_cluster_adb),
                        checked = app.vela.ui.ClusterAdbPref.on.value,
                        onCheckedChange = {
                            app.vela.ui.ClusterAdbPref.set(context, it)
                            if (it) controller?.adbRefresh()
                            controller?.onSettingChanged()
                        },
                        hint = stringResource(R.string.settings_cluster_adb_hint),
                    )
                    if (app.vela.ui.ClusterAdbPref.on.value && controller != null) {
                        val state = controller.adbState.value
                        LaunchedEffect(Unit) {
                            if (controller.adbState.value == ClusterMapController.AdbState.OFF) controller.adbRefresh()
                        }
                        Hint(stringResource(adbStatus(state)))
                        val adbNames = controller.adbTargets.value
                        if (state == ClusterMapController.AdbState.READY && adbNames.isNotEmpty()) {
                            ClusterDisplayPicker(adbNames)
                        } else if (state != ClusterMapController.AdbState.CONNECTING) {
                            SelectableRow(
                                label = stringResource(R.string.settings_cluster_adb_retry),
                                selected = false,
                                onClick = { controller.adbRefresh() },
                            )
                        }
                    }
                }
            } else {
                ClusterDisplayPicker(targets)
            }
        }
        // Show the cluster map without starting a drive: the map is drawn as a follow map on the
        // cluster whenever the cluster map is on, so a route is not needed to see it.
        ToggleRow(
            label = stringResource(R.string.settings_cluster_always),
            checked = app.vela.ui.ClusterAlwaysPref.on.value,
            onCheckedChange = {
                app.vela.ui.ClusterAlwaysPref.set(context, it)
                VehicleCapabilities.clusterController?.onSettingChanged()
            },
            hint = stringResource(R.string.settings_cluster_always_hint),
        )
        GroupDivider()
        // The cluster's built-in turn view (FCE vehicle properties).
        ToggleRow(
            label = stringResource(R.string.settings_cluster_hud),
            checked = app.vela.ui.FceClusterHudPref.on.value,
            onCheckedChange = { app.vela.ui.FceClusterHudPref.set(context, it) },
            hint = stringResource(R.string.settings_cluster_hud_hint),
        )
        if (app.vela.ui.FceClusterHudPref.on.value && !FceCarPropertyTransport.available()) {
            Hint(stringResource(R.string.settings_cluster_hud_absent))
        }
        GroupDivider()
        // The windshield HUD (road-info frames to the glass).
        ToggleRow(
            label = stringResource(R.string.settings_windshield_hud),
            checked = app.vela.ui.SomeIpHudPref.on.value,
            onCheckedChange = {
                app.vela.ui.SomeIpHudPref.set(context, it)
                VehicleCapabilities.someIpHud?.onSettingChanged()
            },
            hint = stringResource(R.string.settings_windshield_hud_hint),
        )
        if (app.vela.ui.SomeIpHudPref.on.value && !SomeIpHudTransport.available(context)) {
            Hint(stringResource(R.string.settings_windshield_hud_absent))
        }
        // The rich frame: street names, exit numbers and roundabout pictures, for a glass that
        // draws them. Offered while the windshield display is on (SPEC 10.9).
        if (app.vela.ui.SomeIpHudPref.on.value) {
            ToggleRow(
                label = stringResource(R.string.settings_windshield_detailed),
                checked = app.vela.ui.SomeIpHudPref.detailed.value,
                onCheckedChange = {
                    app.vela.ui.SomeIpHudPref.setDetailed(context, it)
                    VehicleCapabilities.someIpHud?.onSettingChanged()
                },
                hint = stringResource(R.string.settings_windshield_detailed_hint),
            )
        }
        // Other HUD: the BYD Mate frame path, an optional alternative to the built-in frame.
        // Independent of the firmware path, cluster map and detailed guidance.
        ToggleRow(
            label = stringResource(R.string.settings_other_hud),
            checked = app.vela.ui.OtherHudPref.on.value,
            onCheckedChange = {
                app.vela.ui.OtherHudPref.set(context, it)
                VehicleCapabilities.someIpHud?.onSettingChanged()
            },
            hint = stringResource(R.string.settings_other_hud_hint),
        )
        GroupDivider()
        // The steering-wheel voice key. An app cannot turn its own accessibility service on, so the
        // switch reflects the system state and tapping it opens the system screen that does.
        var enabled by remember { mutableStateOf(SteeringWheelService.isEnabled(context)) }
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_RESUME) enabled = SteeringWheelService.isEnabled(context)
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
        ToggleRow(
            label = stringResource(R.string.settings_wheel_voice),
            checked = enabled,
            onCheckedChange = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            hint = stringResource(if (enabled) R.string.settings_wheel_voice_enabled else R.string.settings_wheel_voice_hint),
        )
    }
    Spacer(Modifier.height(8.dp))
}

/** "Choose automatically" and one row per cluster display name. */
@Composable
private fun ClusterDisplayPicker(names: List<String>) {
    val context = LocalContext.current
    val chosen = app.vela.ui.ClusterMapPref.display.value
    SelectableRow(
        label = stringResource(R.string.settings_cluster_map_display_auto),
        selected = chosen == null,
        onClick = {
            app.vela.ui.ClusterMapPref.setDisplay(context, null)
            VehicleCapabilities.clusterController?.onSettingChanged()
        },
    )
    for (name in names) {
        SelectableRow(
            label = name,
            selected = chosen == name,
            onClick = {
                app.vela.ui.ClusterMapPref.setDisplay(context, name)
                VehicleCapabilities.clusterController?.onSettingChanged()
            },
        )
    }
}

private fun adbStatus(state: ClusterMapController.AdbState): Int = when (state) {
    ClusterMapController.AdbState.OFF, ClusterMapController.AdbState.CONNECTING -> R.string.settings_cluster_adb_connecting
    ClusterMapController.AdbState.AWAITING_APPROVAL -> R.string.settings_cluster_adb_approve
    ClusterMapController.AdbState.READY -> R.string.settings_cluster_adb_ready
    ClusterMapController.AdbState.NO_ADB -> R.string.settings_cluster_adb_no_adb
    ClusterMapController.AdbState.FAILED -> R.string.settings_cluster_adb_failed
}
