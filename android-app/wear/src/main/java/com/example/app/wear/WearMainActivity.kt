package com.example.app.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

// False positive: an old androidx.fragment arrives transitively via play-services,
// but this is a ComponentActivity, not a Fragment host, so the bug the check
// guards against (Fragment < 1.3 dropping activity results) cannot occur here.
@SuppressLint("InvalidFragmentVersionForActivityResult")
class WearMainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        Log.i(TAG, "Permission result: $results")
        if (hasPermission(Manifest.permission.BODY_SENSORS)) {
            HrMonitoringService.start(this)
            requestBackgroundSensorsIfNeeded()
        } else {
            Log.w(TAG, "BODY_SENSORS not granted; monitoring will not start")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashRelay.install(this)
        requestBatteryOptimizationExemptionIfNeeded()
        setContent { WearStatusUi() }

        val needed = buildList {
            if (!hasPermission(Manifest.permission.BODY_SENSORS)) {
                add(Manifest.permission.BODY_SENSORS)
            }
            if (!hasPermission(HEALTH_READ_HEART_RATE)) {
                add(HEALTH_READ_HEART_RATE)
            }
            if (!hasPermission(Manifest.permission.ACTIVITY_RECOGNITION)) {
                add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
        else requestBackgroundSensorsIfNeeded()
    }

    // Without it, a service Android restarts on its own (after a kill, at boot) runs
    // "in the background" and gets no heart rate. Must be asked alone, after the rest.
    private val backgroundLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> Log.i(TAG, "Background sensors granted=$granted") }

    private fun requestBackgroundSensorsIfNeeded() {
        val perm = if (Build.VERSION.SDK_INT >= 36) HEALTH_READ_IN_BACKGROUND
            else Manifest.permission.BODY_SENSORS_BACKGROUND
        if (!hasPermission(perm)) backgroundLauncher.launch(perm)
    }

    // Every time the app is opened, not only on a fresh launch: if the service died,
    // reopening the app brings it back. Starting a running service is a no-op.
    override fun onResume() {
        super.onResume()
        if (hasPermission(Manifest.permission.BODY_SENSORS)) HrMonitoringService.start(this)
    }

    private fun hasPermission(name: String): Boolean =
        ContextCompat.checkSelfPermission(this, name) == PackageManager.PERMISSION_GRANTED

    /**
     * Ask to be exempted from Doze, mirroring what the phone app already does.
     *
     * The 5 s sleep cadence relies on the wake-up accelerometer's FIFO burst
     * waking the SoC. Doze defers exactly that, so without the exemption the
     * cadence holds at the median and then stalls: measured gaps of 44-142 s
     * against a 5 s target.
     *
     * Only asked once - Android hides the dialog if already granted, and the
     * check keeps us from launching an Activity on every open. Wrapped in
     * runCatching because a Wear build without the Settings activity would
     * otherwise crash the app on launch over a battery hint.
     */
    private fun requestBatteryOptimizationExemptionIfNeeded() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName"),
                )
            )
        }.onFailure { Log.w(TAG, "Battery-optimisation exemption prompt unavailable", it) }
    }

    companion object {
        private const val TAG = "WearMainActivity"
        private const val HEALTH_READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
        private const val HEALTH_READ_IN_BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
    }
}

/** Service -> UI status, shared in-process; Compose redraws when it changes. */
object WatchStatus {
    var hrv by mutableStateOf("HRV: starting…")
}

@Composable
fun WearStatusUi() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "CalmSense",
                color = Color(0xFF8FB3C8),
                fontSize = 18.sp,
                fontWeight = FontWeight.Light,
            )
            Text(
                text = "Monitoring HR",
                color = Color(0xFFA5C49A),
                fontSize = 14.sp,
            )
            // Whether HRV is a real measurement or the bpm-derived estimate,
            // and why - the first thing to check when detection misbehaves.
            Text(
                text = WatchStatus.hrv,
                color = Color(0xFF8FB3C8),
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            )
            // The watch has no settings screen, so this status face is the only
            // place a version can live - and it is the build people will need
            // to quote when the phone and watch disagree. Dimmed so it reads as
            // a footnote on a screen that is otherwise glanced at, not read.
            Text(
                text = "v" + BuildConfig.VERSION_NAME,
                color = Color(0xFF6E7A82),
                fontSize = 10.sp,
            )
        }
    }

}
