package com.example.testcamera.kiosk

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import com.example.testcamera.KioskDeviceAdminReceiver

enum class KioskLockStatus {
    UNLOCKED,
    LOCK_TASK_PINNED,
    LOCK_TASK_DEVICE_OWNER
}

enum class BackNavigationAction {
    BLOCK_AT_ROOT,
    RETURN_TO_HOME,
    POP_BACK_STACK,
    POP_ADMIN_AND_END_SESSION
}

/**
 * Quản lý trạng thái khóa màn hình Kiosk (Lock Task Mode / Device Owner / Screen Pinning)
 * và quy tắc chặn nút Back hệ thống theo từng màn hình.
 */
object KioskLockManager {

    private const val PREFS_NAME = "kiosk_lock_prefs"
    private const val KEY_LOCK_ENABLED = "kiosk_lock_enabled"

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        return runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
    }

    /**
     * Mặc định bật khóa Kiosk khi khởi chạy trừ khi Quản trị viên tắt thủ công.
     * Nếu thiết bị đã cấp Device Owner sẽ khóa im lặng toàn phần (LOCK_TASK_MODE_LOCKED),
     * nếu chưa cấp Device Owner sẽ kích hoạt Screen Pinning (LOCK_TASK_MODE_PINNED).
     */
    fun isKioskLockEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_LOCK_ENABLED, true)
    }

    fun setKioskLockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOCK_ENABLED, enabled)
            .apply()
    }

    fun getLockTaskModeState(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ActivityManager.LOCK_TASK_MODE_NONE
        return runCatching { am.lockTaskModeState }.getOrDefault(ActivityManager.LOCK_TASK_MODE_NONE)
    }

    fun getLockStatus(context: Context): KioskLockStatus {
        return when (getLockTaskModeState(context)) {
            ActivityManager.LOCK_TASK_MODE_LOCKED -> KioskLockStatus.LOCK_TASK_DEVICE_OWNER
            ActivityManager.LOCK_TASK_MODE_PINNED -> KioskLockStatus.LOCK_TASK_PINNED
            else -> KioskLockStatus.UNLOCKED
        }
    }

    fun isCurrentlyInLockTask(context: Context): Boolean {
        return getLockTaskModeState(context) != ActivityManager.LOCK_TASK_MODE_NONE
    }

    /**
     * Cấu hình whitelist LockTask và ẩn thanh thông báo/Home/Recents nếu app là Device Owner,
     * sau đó gọi startLockTask() trên Activity.
     * Trả về true nếu gọi startLockTask() thành công (không ném ngoại lệ).
     */
    fun startKioskLock(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false

        val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && runCatching { dpm.isDeviceOwnerApp(activity.packageName) }.getOrDefault(false)) {
            val adminComponent = ComponentName(activity, KioskDeviceAdminReceiver::class.java)
            runCatching {
                dpm.setLockTaskPackages(adminComponent, arrayOf(activity.packageName))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                }
            }
        }

        if (isCurrentlyInLockTask(activity)) {
            return true
        }

        return runCatching {
            activity.startLockTask()
            true
        }.getOrDefault(false)
    }

    fun stopKioskLock(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!isCurrentlyInLockTask(activity)) return true
        return runCatching {
            activity.stopLockTask()
            true
        }.getOrDefault(false)
    }

    /**
     * Xác định hành vi nút Back hệ thống nhằm không cho người dùng thoát ra ngoài Android Launcher.
     */
    fun resolveBackNavigation(
        currentScreenName: String?,
        backStackEntryCount: Int,
        isEnrollmentOrTechCameraMode: Boolean = false
    ): BackNavigationAction {
        return when (currentScreenName) {
            "KioskCameraFragment" -> {
                if (isEnrollmentOrTechCameraMode && backStackEntryCount > 0) {
                    BackNavigationAction.POP_BACK_STACK
                } else {
                    BackNavigationAction.RETURN_TO_HOME
                }
            }
            "AdminDashboardFragment" -> {
                if (backStackEntryCount > 0) {
                    BackNavigationAction.POP_ADMIN_AND_END_SESSION
                } else {
                    BackNavigationAction.RETURN_TO_HOME
                }
            }
            "StudentTranscriptFragment", "TranscriptPrintFragment", "KioskServicePlaceholderFragment" -> {
                if (backStackEntryCount > 0) {
                    BackNavigationAction.POP_BACK_STACK
                } else {
                    BackNavigationAction.BLOCK_AT_ROOT
                }
            }
            // KioskHomeFragment, StudentProfileFragment hoặc màn hình gốc không có back stack
            else -> BackNavigationAction.BLOCK_AT_ROOT
        }
    }
}
