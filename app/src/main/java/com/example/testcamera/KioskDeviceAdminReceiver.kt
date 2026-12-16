package com.example.testcamera

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * DeviceAdminReceiver cho phép thiết bị kích hoạt chế độ Device Owner
 * để khóa Kiosk (Lock Task Mode) im lặng không cần xác nhận thủ công:
 * `adb shell dpm set-device-owner com.example.testcamera/.KioskDeviceAdminReceiver`
 */
class KioskDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
    }
}
