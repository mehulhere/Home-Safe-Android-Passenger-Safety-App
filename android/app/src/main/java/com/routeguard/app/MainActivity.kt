package com.routeguard.app

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.routeguard.app.ui.RouteGuardApp
import com.routeguard.app.ui.RouteGuardTheme
import com.routeguard.app.ui.RouteGuardViewModel
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val viewModel by viewModels<RouteGuardViewModel>()
    private var criticalPermissionsGranted by mutableStateOf(false)
    private var deviceScreenLockSet by mutableStateOf(false)

    private val credentialLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) viewModel.stopTripAfterAuthentication()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        criticalPermissionsGranted = hasCriticalPermissions()
        if (criticalPermissionsGranted) viewModel.refreshOrigin()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.resumeProtectionOrPlanner(hasPlannerPermissions = false)
            }
        }
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val contacts by viewModel.contacts.collectAsStateWithLifecycle()
            val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
            val tripLoaded by viewModel.tripLoaded.collectAsStateWithLifecycle()
            val planner by viewModel.planner.collectAsStateWithLifecycle()
            val lightHeader = activeTrip == null && !isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = lightHeader
            }
            RouteGuardTheme {
                RouteGuardApp(
                    settings = settings,
                    contacts = contacts,
                    activeTrip = activeTrip,
                    tripLoaded = tripLoaded,
                    leavePlanner = viewModel::leavePlanner,
                    planner = planner,
                    suggestedCountry = EmergencyCountryDetector.suggestedCountry(this),
                    hasPermissions = criticalPermissionsGranted,
                    requestPermissions = ::requestCriticalPermissions,
                    openAppSettings = ::openAppSettings,
                    hasDeviceScreenLock = deviceScreenLockSet,
                    openSecuritySettings = { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) },
                    saveSetup = viewModel::saveSetup,
                    editSafetySetup = viewModel::editSafetySetup,
                    cancelSafetySetupEdit = viewModel::cancelSafetySetupEdit,
                    editDestination = viewModel::editDestination,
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
        deviceScreenLockSet = getSystemService(KeyguardManager::class.java).isDeviceSecure
        criticalPermissionsGranted = hasCriticalPermissions()
    }

    private fun openAppSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun requestCriticalPermissions() {
        permissionLauncher.launch(buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (!BuildConfig.LOCAL_ALERTS_ONLY) add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray())
    }

    private fun hasCriticalPermissions(): Boolean {
        val location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val camera = BuildConfig.LOCAL_ALERTS_ONLY || ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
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
