package com.example.testcamera

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.kiosk.BackNavigationAction
import com.example.testcamera.kiosk.KioskLockManager
import com.example.testcamera.print.TranscriptPrintService
import com.example.testcamera.util.UsbDiagnosticHelper

class MainActivity : AppCompatActivity() {

    private var sessionExpiryWarningDialog: AlertDialog? = null
    private var hasAttemptedLockTaskOnStart = false

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        if (!cameraGranted) {
            Toast.makeText(this, "Cần quyền camera", Toast.LENGTH_LONG).show()
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }

            val fragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? KioskCameraFragment
            val isPrinterDevice = UsbDiagnosticHelper.isUsbPrinter(device)

            when (action) {
                UsbDiagnosticHelper.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (isPrinterDevice && device != null) {
                        UsbDiagnosticHelper.dispatchUsbPrinterPermissionResult(device, granted)
                        if (!granted) {
                            Toast.makeText(this@MainActivity, "Cần quyền máy in USB", Toast.LENGTH_SHORT).show()
                        }
                    } else if (granted && device != null) {
                        fragment?.onUsbPermissionGranted(device)
                    } else if (device != null) {
                        Toast.makeText(this@MainActivity, "Cần quyền USB camera", Toast.LENGTH_SHORT).show()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    device?.let { usbDevice ->
                        if (isPrinterDevice) {
                            UsbDiagnosticHelper.dispatchUsbPrinterConnected(usbDevice)
                        } else {
                            fragment?.onCameraConnected(usbDevice)
                        }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    device?.let { usbDevice ->
                        if (isPrinterDevice) {
                            UsbDiagnosticHelper.dispatchUsbPrinterDisconnected(usbDevice)
                        } else {
                            fragment?.onCameraDisconnected(usbDevice)
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        enableImmersiveKioskMode()

        checkAndRequestPermissions()
        registerUsbReceiver()

        KioskSessionManager.setOnExpiryWarningListener {
            runOnUiThread {
                showSessionExpiryWarningDialog()
            }
        }

        registerKioskBackHandler()

        if (savedInstanceState == null) {
            navigateToHome()
        }
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveKioskMode()
        applyKioskLockIfConfigured()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveKioskMode()
            (supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? AdminDashboardFragment)
                ?.refreshKioskLockStatus()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
            KioskSessionManager.isSessionActive &&
            sessionExpiryWarningDialog?.isShowing != true
        ) {
            KioskSessionManager.touchInactivity()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun enableImmersiveKioskMode() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun registerKioskBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val currentFragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
                val isEnrollmentOrTech = (currentFragment as? KioskCameraFragment)?.isEnrollmentOrTechMode() == true
                when (KioskLockManager.resolveBackNavigation(
                    currentScreenName = currentFragment?.javaClass?.simpleName,
                    backStackEntryCount = supportFragmentManager.backStackEntryCount,
                    isEnrollmentOrTechCameraMode = isEnrollmentOrTech
                )) {
                    BackNavigationAction.POP_BACK_STACK -> {
                        if (KioskSessionManager.isSessionActive) {
                            KioskSessionManager.touchInactivity()
                        }
                        supportFragmentManager.popBackStack()
                    }
                    BackNavigationAction.POP_ADMIN_AND_END_SESSION -> {
                        KioskSessionManager.endSession()
                        navigateToHome()
                    }
                    BackNavigationAction.RETURN_TO_HOME -> {
                        if (KioskSessionManager.isSessionActive) {
                            KioskSessionManager.endSession()
                        }
                        navigateToHome()
                    }
                    BackNavigationAction.BLOCK_AT_ROOT -> {
                        if (KioskSessionManager.isSessionActive) {
                            KioskSessionManager.touchInactivity()
                        }
                    }
                }
            }
        })
    }

    fun applyKioskLockIfConfigured() {
        if (!KioskLockManager.isKioskLockEnabled(this)) return
        // Không khóa/ghim màn hình khi còn thiết bị USB (camera UVC hoặc máy in USB) chưa được cấp quyền
        // vì Lock Task Mode / Screen Pinning sẽ chặn hộp thoại xin quyền USB của hệ thống.
        if (!UsbDiagnosticHelper.areAllRequiredUsbDevicesPermitted(this)) {
            return
        }
        if (KioskLockManager.isDeviceOwner(this)) {
            KioskLockManager.startKioskLock(this)
        } else if (!hasAttemptedLockTaskOnStart) {
            hasAttemptedLockTaskOnStart = true
            KioskLockManager.startKioskLock(this)
        }
    }

    fun temporarilyUnlockForUsbPermission() {
        if (KioskLockManager.isCurrentlyInLockTask(this)) {
            hasAttemptedLockTaskOnStart = false
            KioskLockManager.stopKioskLock(this)
        }
    }

    fun enableKioskScreenLock(): Boolean {
        KioskLockManager.setKioskLockEnabled(this, true)
        hasAttemptedLockTaskOnStart = true
        return KioskLockManager.startKioskLock(this)
    }

    fun disableKioskScreenLock(): Boolean {
        KioskLockManager.setKioskLockEnabled(this, false)
        return KioskLockManager.stopKioskLock(this)
    }

    private fun showSessionExpiryWarningDialog() {
        if (isFinishing || isDestroyed || !KioskSessionManager.isSessionActive) return
        if (sessionExpiryWarningDialog?.isShowing == true) return

        val dialog = AlertDialog.Builder(this)
            .setTitle("Sắp hết phiên")
            .setMessage("Tự thoát sau ${KioskSessionManager.EXPIRY_WARNING_THRESHOLD_SECONDS}s. Tiếp tục?")
            .setCancelable(false)
            .setPositiveButton("Tiếp tục") { _, _ ->
                KioskSessionManager.touchInactivity()
            }
            .setNegativeButton("Thoát") { _, _ ->
                KioskSessionManager.endSession()
                navigateToHome()
            }
            .create()
        sessionExpiryWarningDialog = dialog
        dialog.show()
    }

    private fun dismissSessionExpiryWarningDialog() {
        try {
            sessionExpiryWarningDialog?.dismiss()
        } catch (_: Exception) {
        } finally {
            sessionExpiryWarningDialog = null
        }
    }

    fun navigateToFragment(fragment: Fragment, addToBackStack: Boolean = false) {
        val transaction = supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
        if (addToBackStack) {
            transaction.addToBackStack(null)
        }
        transaction.commitAllowingStateLoss()
    }

    fun navigateToHome() {
        dismissSessionExpiryWarningDialog()
        TranscriptPrintService.cleanupAllTempFiles(this)
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        navigateToFragment(KioskHomeFragment(), addToBackStack = false)
    }

    private fun checkAndRequestPermissions() {
        val permissionsNeeded = mutableListOf<String>()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.CAMERA)
        }

        if (permissionsNeeded.isNotEmpty()) {
            requestPermissionLauncher.launch(permissionsNeeded.toTypedArray())
        }
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(UsbDiagnosticHelper.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, RECEIVER_EXPORTED)
        } else {
            ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }
    }

    override fun onDestroy() {
        dismissSessionExpiryWarningDialog()
        KioskSessionManager.setOnExpiryWarningListener(null)
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
