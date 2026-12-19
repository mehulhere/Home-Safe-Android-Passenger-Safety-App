package com.routeguard.app

import android.Manifest
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.fragment.app.FragmentActivity
import com.routeguard.app.ui.RouteGuardApp
import com.routeguard.app.ui.RouteGuardTheme
import com.routeguard.app.ui.RouteGuardViewModel

class MainActivity : FragmentActivity() {
    private val viewModel by viewModels<RouteGuardViewModel>()
    private var criticalPermissionsGranted by mutableStateOf(false)

    private val credentialLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) viewModel.stopTripAfterAuthentication()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        criticalPermissionsGranted = hasCriticalPermissions()
        viewModel.refreshOrigin()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val contacts by viewModel.contacts.collectAsStateWithLifecycle()
            val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
            val planner by viewModel.planner.collectAsStateWithLifecycle()
            RouteGuardTheme {
                RouteGuardApp(
                    settings = settings,
                    contacts = contacts,
                    activeTrip = activeTrip,
                    planner = planner,
                    suggestedCountry = EmergencyCountryDetector.suggestedCountry(this),
                    hasPermissions = criticalPermissionsGranted,
                    requestPermissions = ::requestCriticalPermissions,
                    saveSetup = viewModel::saveSetup,
                    searchPlaces = viewModel::searchPlaces,
                    selectDestination = viewModel::selectDestination,
                    addWaypoint = viewModel::addWaypoint,
                    selectRoute = viewModel::selectRoute,
                    beginTrip = viewModel::beginTrip,
                    routePoints = viewModel::routePoints,
                    refreshOrigin = viewModel::refreshOrigin,
                    callNow = viewModel::callNow,
                    sendManualAlert = viewModel::sendManualAlert,
                    authenticateAndStop = ::authenticateAndStop,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val granted = hasCriticalPermissions()
        if (granted && !criticalPermissionsGranted) viewModel.refreshOrigin()
        criticalPermissionsGranted = granted
    }

    private fun requestCriticalPermissions() {
        permissionLauncher.launch(buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray())
    }

    private fun hasCriticalPermissions(): Boolean {
        val location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val camera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return location && camera && notifications
    }

    @Suppress("DEPRECATION")
    private fun authenticateAndStop() {
        val promptInfo = endTripPrompt(Build.VERSION.SDK_INT)
        if (promptInfo == null) {
            val intent = getSystemService(KeyguardManager::class.java)
                .createConfirmDeviceCredentialIntent("End protected trip", "Confirm your device screen lock")
            if (intent != null) credentialLauncher.launch(intent)
            else Toast.makeText(this, "Set a device screen lock to end the trip.", Toast.LENGTH_LONG).show()
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    viewModel.stopTripAfterAuthentication()
                }
            },
        )
        prompt.authenticate(promptInfo)
    }
}

internal fun endTripPrompt(sdk: Int): BiometricPrompt.PromptInfo? {
    // AndroidX cannot combine strong biometrics and device credentials on Android 9 and 10.
    if (sdk in Build.VERSION_CODES.P..Build.VERSION_CODES.Q) return null
    return BiometricPrompt.PromptInfo.Builder()
        .setTitle("End protected trip")
        .setSubtitle("Confirm with biometrics or your device PIN")
        .setAllowedAuthenticators(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        )
        .build()
}
