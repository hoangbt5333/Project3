package com.example.testcamera

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.example.testcamera.data.AccountRepository
import com.example.testcamera.data.AccountStatus
import com.example.testcamera.data.AdminPinManager
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.PinChangeValidationResult
import com.example.testcamera.data.UserAccount
import com.example.testcamera.data.UserFaceRepository
import com.example.testcamera.data.UserRole
import com.example.testcamera.kiosk.KioskLockManager
import com.example.testcamera.kiosk.KioskLockStatus

class AdminDashboardFragment : Fragment() {

    private val lockPollHandler = Handler(Looper.getMainLooper())
    private var lockPollRunnable: Runnable? = null
    private var isLockTransitionInProgress = false
    private var expectedLockStateAfterTransition: Boolean? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_admin_dashboard, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val account = KioskSessionManager.currentAccount
        if (account == null || (!account.isAdmin() && !account.isTechnician())) {
            Toast.makeText(context, "Truy cập bị từ chối: Yêu cầu quyền Quản trị viên!", Toast.LENGTH_LONG).show()
            (activity as? MainActivity)?.navigateToHome()
            return
        }

        // Global touch handler to refresh 90s inactivity timer
        view.findViewById<View>(R.id.rootAdminDashboard)?.setOnTouchListener { _, _ ->
            KioskSessionManager.touchInactivity()
            false
        }

        // Header info
        val tvHeaderTitle = view.findViewById<TextView>(R.id.tvAdminHeaderTitle)
        val tvRoleBadge = view.findViewById<TextView>(R.id.tvAdminRoleBadge)
        val tvName = view.findViewById<TextView>(R.id.tvAdminAccountName)
        val tvId = view.findViewById<TextView>(R.id.tvAdminAccountId)

        if (account.isAdmin()) {
            tvHeaderTitle?.text = "BẢNG ĐIỀU KHIỂN QUẢN TRỊ VIÊN (ADMIN)"
            tvRoleBadge?.text = "🛡️ ADMIN"
            tvRoleBadge?.setTextColor(ContextCompat.getColor(requireContext(), R.color.hust_gold))
        } else {
            tvHeaderTitle?.text = "BẢNG ĐIỀU KHIỂN KỸ THUẬT VIÊN"
            tvRoleBadge?.text = "⚙️ TECHNICIAN"
            tvRoleBadge?.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_info))
        }

        tvName?.text = account.displayName
        tvId?.text = "Mã tài khoản: ${account.accountId} • ${account.email ?: "N/A"}"

        // Logout
        view.findViewById<Button>(R.id.btnAdminLogout)?.setOnClickListener {
            KioskSessionManager.endSession()
            (activity as? MainActivity)?.navigateToHome()
        }

        // Quick Action 1: Open Dual Camera Technical Diagnostics
        view.findViewById<View>(R.id.btnOpenTechDiagnostics)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            val cameraFragment = KioskCameraFragment.newInstance(
                openInTechMode = true,
                uiMode = KioskCameraFragment.CameraUiMode.TECH_DIAGNOSTICS
            )
            (activity as? MainActivity)?.navigateToFragment(cameraFragment, addToBackStack = true)
        }

        // Quick Action 2: Open Dedicated Face Registration Mode
        view.findViewById<View>(R.id.btnOpenRegisterFace)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            val cameraFragment = KioskCameraFragment.newInstance(
                openInTechMode = false,
                uiMode = KioskCameraFragment.CameraUiMode.ENROLLMENT
            )
            (activity as? MainActivity)?.navigateToFragment(cameraFragment, addToBackStack = true)
        }

        // Quick Action 3: Toggle Kiosk Screen Lock (Lock Task Mode / Screen Pinning)
        view.findViewById<Button>(R.id.btnToggleKioskLock)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            if (isLockTransitionInProgress) return@setOnClickListener
            val mainActivity = activity as? MainActivity ?: return@setOnClickListener
            val isCurrentlyLocked = KioskLockManager.isCurrentlyInLockTask(mainActivity)
            if (isCurrentlyLocked) {
                mainActivity.disableKioskScreenLock()
                awaitLockTaskTransition(view, expectLocked = false)
            } else {
                val started = mainActivity.enableKioskScreenLock()
                if (!started) {
                    Toast.makeText(mainActivity, "Không thể bật khóa màn hình Kiosk trên thiết bị này.", Toast.LENGTH_SHORT).show()
                    updateKioskLockCard(view)
                } else {
                    awaitLockTaskTransition(view, expectLocked = true)
                }
            }
        }

        // Quick Action 4: Change Admin PIN
        view.findViewById<Button>(R.id.btnChangeAdminPin)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            if (!KioskSessionManager.isSessionActive || !KioskSessionManager.isAdmin()) {
                Toast.makeText(context, "Chỉ Quản trị viên mới có quyền đổi mật khẩu Admin!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showChangeAdminPinDialog(view)
        }

        // Session timeout & countdown listeners
        val tvSessionTimer = view.findViewById<TextView>(R.id.tvAdminSessionTimer)
        KioskSessionManager.setOnCountdownTickListener { seconds ->
            activity?.runOnUiThread {
                if (isAdded) {
                    tvSessionTimer?.text = "Phiên hoạt động: ${seconds}s"
                }
            }
        }
        KioskSessionManager.setOnSessionEndedListener {
            activity?.runOnUiThread {
                (activity as? MainActivity)?.navigateToHome()
            }
        }

        refreshDashboard(view)
    }

    override fun onResume() {
        super.onResume()
        val currentView = view ?: return
        if (KioskSessionManager.isSessionActive && KioskSessionManager.hasTechAccess()) {
            KioskSessionManager.setOnSessionEndedListener {
                activity?.runOnUiThread {
                    (activity as? MainActivity)?.navigateToHome()
                }
            }
            val tvSessionTimer = currentView.findViewById<TextView>(R.id.tvAdminSessionTimer)
            KioskSessionManager.setOnCountdownTickListener { seconds ->
                activity?.runOnUiThread {
                    if (isAdded) {
                        tvSessionTimer?.text = "Phiên hoạt động: ${seconds}s"
                    }
                }
            }
            refreshDashboard(currentView)
        }
    }

    override fun onDestroyView() {
        cancelLockPoll()
        KioskSessionManager.setOnCountdownTickListener(null)
        super.onDestroyView()
    }

    private fun refreshDashboard(rootView: View) {
        val ctx = context ?: return

        // 1. Update Kiosk Lock card, Admin PIN status & stats
        updateKioskLockCard(rootView)
        updateAdminPinStatusCard(rootView)

        UserFaceRepository.init(ctx)
        val registeredFaceCount = UserFaceRepository.getUserCount(ctx)
        val allAccounts = AccountRepository.getAllAccounts()
        val disabledCount = allAccounts.count { !it.isActive() }
        val studentCount = allAccounts.count { it.role == UserRole.STUDENT }
        val adminCount = allAccounts.count { it.role == UserRole.ADMIN }
        val techCount = allAccounts.count { it.role == UserRole.TECHNICIAN }

        rootView.findViewById<TextView>(R.id.tvStatRegisteredFaces)?.text = registeredFaceCount.toString()
        rootView.findViewById<TextView>(R.id.tvStatTotalAccounts)?.text = allAccounts.size.toString()
        rootView.findViewById<TextView>(R.id.tvStatRolesBreakdown)?.text = "$studentCount SV • $adminCount Admin • $techCount Tech"
        rootView.findViewById<TextView>(R.id.tvStatDisabledAccounts)?.text = disabledCount.toString()

        // 2. Render accounts list
        val container = rootView.findViewById<LinearLayout>(R.id.containerAdminAccountList) ?: return
        container.removeAllViews()

        for (acc in allAccounts) {
            val isFaceRegistered = UserFaceRepository.findUserByStudentId(acc.accountId) != null

            val rowView = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 4, 0, 4)
                }
                setPadding(16, 12, 16, 12)
                setBackgroundColor(0xFFF9FAFB.toInt())
                gravity = android.view.Gravity.CENTER_VERTICAL
            }

            // Info Column
            val infoLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvTitle = TextView(ctx).apply {
                text = "${acc.getRoleBadgeText()}  ${acc.displayName} (${acc.accountId})"
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                textSize = 13f
                paint.isFakeBoldText = true
            }

            val tvSub = TextView(ctx).apply {
                val faceStatus = if (isFaceRegistered) "✅ Đã nạp khuôn mặt" else "⚪ Chưa nạp khuôn mặt"
                text = "${acc.email ?: "N/A"} • $faceStatus"
                setTextColor(if (isFaceRegistered) 0xFF2E7D32.toInt() else 0xFF757575.toInt())
                textSize = 11f
            }

            infoLayout.addView(tvTitle)
            infoLayout.addView(tvSub)
            rowView.addView(infoLayout)

            // Status Toggle Button
            val btnStatusToggle = TextView(ctx).apply {
                setPadding(20, 10, 20, 10)
                textSize = 11f
                paint.isFakeBoldText = true

                if (acc.isActive()) {
                    text = "HOẠT ĐỘNG"
                    setTextColor(0xFF2E7D32.toInt())
                    setBackgroundColor(0xFFE8F5E9.toInt())
                } else {
                    text = "VÔ HIỆU HÓA"
                    setTextColor(0xFFC62828.toInt())
                    setBackgroundColor(0xFFFFEBEE.toInt())
                }

                setOnClickListener {
                    KioskSessionManager.touchInactivity()
                    val newStatus = if (acc.isActive()) AccountStatus.DISABLED else AccountStatus.ACTIVE
                    val actionName = if (newStatus == AccountStatus.DISABLED) "vô hiệu hóa" else "kích hoạt lại"

                    AlertDialog.Builder(ctx)
                        .setTitle("Xác nhận thay đổi trạng thái")
                        .setMessage("Bạn có chắc chắn muốn $actionName tài khoản '${acc.displayName}' (${acc.accountId}) không?")
                        .setPositiveButton("Đồng ý") { _, _ ->
                            AccountRepository.updateAccountStatus(acc.accountId, newStatus)
                            Toast.makeText(ctx, "Đã cập nhật trạng thái: ${newStatus.description}", Toast.LENGTH_SHORT).show()
                            refreshDashboard(rootView)
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                }
            }

            rowView.addView(btnStatusToggle)
            container.addView(rowView)
        }
    }

    private fun cancelLockPoll() {
        lockPollRunnable?.let { lockPollHandler.removeCallbacks(it) }
        lockPollRunnable = null
        isLockTransitionInProgress = false
        expectedLockStateAfterTransition = null
    }

    private fun awaitLockTaskTransition(rootView: View, expectLocked: Boolean) {
        cancelLockPoll()
        val ctx = context ?: return

        val tvStatus = rootView.findViewById<TextView>(R.id.tvKioskLockStatus)
        val btnToggle = rootView.findViewById<Button>(R.id.btnToggleKioskLock)

        // Nếu hệ thống đã chuyển trạng thái ngay lập tức (vd: Device Owner hoặc stopLockTask nhanh)
        if (KioskLockManager.isCurrentlyInLockTask(ctx) == expectLocked) {
            updateKioskLockCard(rootView)
            Toast.makeText(
                ctx,
                if (expectLocked) "✅ Đã kích hoạt khóa màn hình Kiosk." else "🔓 Đã tắt khóa màn hình Kiosk.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        isLockTransitionInProgress = true
        expectedLockStateAfterTransition = expectLocked
        btnToggle?.isEnabled = false
        btnToggle?.text = if (expectLocked) "Đang bật..." else "Đang tắt..."
        tvStatus?.text = if (expectLocked) "⏳ Đang chờ hệ thống xác nhận khóa Kiosk..." else "⏳ Đang mở khóa Kiosk..."
        tvStatus?.setTextColor(ContextCompat.getColor(ctx, R.color.status_info))

        var attempts = 0
        val maxAttempts = 50 // tối đa 7.5 giây (50 * 150ms) để chờ ScreenPinningConfirmation của Android
        val runnable = object : Runnable {
            override fun run() {
                if (!isAdded || view == null) {
                    cancelLockPoll()
                    return
                }
                val currentCtx = context ?: run {
                    cancelLockPoll()
                    return
                }
                val currentLocked = KioskLockManager.isCurrentlyInLockTask(currentCtx)
                if (currentLocked == expectLocked) {
                    cancelLockPoll()
                    btnToggle?.isEnabled = true
                    updateKioskLockCard(rootView)
                    Toast.makeText(
                        currentCtx,
                        if (expectLocked) "✅ Đã kích hoạt khóa màn hình Kiosk." else "🔓 Đã tắt khóa màn hình Kiosk.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return
                }

                attempts++
                if (attempts >= maxAttempts) {
                    cancelLockPoll()
                    btnToggle?.isEnabled = true
                    updateKioskLockCard(rootView)
                    Toast.makeText(
                        currentCtx,
                        if (expectLocked) "⚠️ Khóa màn hình chưa được bật (đã hủy hoặc hệ thống từ chối)." else "⚠️ Không thể tắt khóa màn hình Kiosk.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return
                }
                lockPollHandler.postDelayed(this, 150L)
            }
        }
        lockPollRunnable = runnable
        lockPollHandler.postDelayed(runnable, 150L)
    }

    private fun updateKioskLockCard(rootView: View) {
        if (isLockTransitionInProgress) return
        val ctx = context ?: return
        val tvStatus = rootView.findViewById<TextView>(R.id.tvKioskLockStatus) ?: return
        val tvHint = rootView.findViewById<TextView>(R.id.tvKioskLockHint) ?: return
        val btnToggle = rootView.findViewById<Button>(R.id.btnToggleKioskLock) ?: return

        val isOwner = KioskLockManager.isDeviceOwner(ctx)
        val lockStatus = KioskLockManager.getLockStatus(ctx)

        when (lockStatus) {
            KioskLockStatus.LOCK_TASK_DEVICE_OWNER -> {
                tvStatus.text = "🔒 Đang khóa toàn phần (Device Owner)"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
                btnToggle.text = "Mở khóa Kiosk"
            }
            KioskLockStatus.LOCK_TASK_PINNED -> {
                tvStatus.text = "📌 Đang ghim màn hình (Screen Pinning)"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
                btnToggle.text = "Mở khóa Kiosk"
            }
            KioskLockStatus.UNLOCKED -> {
                tvStatus.text = "🔓 Chưa khóa OS (Đang bật chặn nút Back & Immersive)"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning))
                btnToggle.text = "Bật khóa Kiosk"
            }
        }

        tvHint.text = if (isOwner) {
            "Device Owner đã kích hoạt — khóa im lặng, chặn Home, Recents và thanh thông báo."
        } else {
            "Chưa kích hoạt Device Owner — đang dùng Screen Pinning của Android (hoặc cấp quyền qua adb dpm)."
        }
    }

    fun refreshKioskLockStatus() {
        val rootView = view ?: return
        if (isAdded) {
            val expectedState = expectedLockStateAfterTransition
            if (isLockTransitionInProgress && expectedState != null) {
                val ctx = context ?: return
                val isLocked = KioskLockManager.isCurrentlyInLockTask(ctx)
                if (isLocked == expectedState) {
                    cancelLockPoll()
                    rootView.findViewById<Button>(R.id.btnToggleKioskLock)?.isEnabled = true
                    Toast.makeText(
                        ctx,
                        if (expectedState) "✅ Đã kích hoạt khóa màn hình Kiosk." else "🔓 Đã tắt khóa màn hình Kiosk.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            updateKioskLockCard(rootView)
        }
    }

    private fun updateAdminPinStatusCard(rootView: View) {
        val ctx = context ?: return
        val tvStatus = rootView.findViewById<TextView>(R.id.tvAdminPinStatus) ?: return
        val btnChange = rootView.findViewById<Button>(R.id.btnChangeAdminPin) ?: return

        val isAdmin = KioskSessionManager.isAdmin()
        btnChange.isEnabled = isAdmin
        btnChange.alpha = if (isAdmin) 1.0f else 0.5f

        if (AdminPinManager.hasCustomPin(ctx)) {
            tvStatus.text = "✅ Đã thiết lập mã PIN tùy chỉnh (lưu mã hóa SHA-256)"
            tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
        } else {
            tvStatus.text = "⚠️ Đang dùng mã PIN mặc định (khuyến nghị đổi ngay)"
            tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning))
        }
    }

    private fun showChangeAdminPinDialog(rootView: View) {
        val ctx = context ?: return
        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_change_admin_pin, null)
        val etCurrentPin = dialogView.findViewById<EditText>(R.id.etCurrentAdminPin)
        val etNewPin = dialogView.findViewById<EditText>(R.id.etNewAdminPin)
        val etConfirmPin = dialogView.findViewById<EditText>(R.id.etConfirmAdminPin)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Đổi mật khẩu (PIN) Quản trị")
            .setView(dialogView)
            .setPositiveButton("Lưu mật khẩu", null)
            .setNegativeButton("Hủy") { _, _ ->
                KioskSessionManager.touchInactivity()
            }
            .create()

        dialog.setOnShowListener {
            val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveButton.setOnClickListener {
                KioskSessionManager.touchInactivity()
                etCurrentPin.error = null
                etNewPin.error = null
                etConfirmPin.error = null

                val currentPin = etCurrentPin.text?.toString().orEmpty()
                val newPin = etNewPin.text?.toString().orEmpty()
                val confirmPin = etConfirmPin.text?.toString().orEmpty()

                when (AdminPinManager.changePin(ctx, currentPin, newPin, confirmPin)) {
                    PinChangeValidationResult.SUCCESS -> {
                        Toast.makeText(ctx, "✅ Đã đổi mã PIN Quản trị viên thành công.", Toast.LENGTH_SHORT).show()
                        updateAdminPinStatusCard(rootView)
                        dialog.dismiss()
                    }
                    PinChangeValidationResult.WRONG_CURRENT_PIN -> {
                        etCurrentPin.error = "Mã PIN hiện tại không đúng"
                        etCurrentPin.requestFocus()
                    }
                    PinChangeValidationResult.INVALID_NEW_PIN_FORMAT -> {
                        etNewPin.error = "Mã PIN phải gồm ${AdminPinManager.MIN_PIN_LENGTH}-${AdminPinManager.MAX_PIN_LENGTH} chữ số"
                        etNewPin.requestFocus()
                    }
                    PinChangeValidationResult.PIN_CONFIRM_MISMATCH -> {
                        etConfirmPin.error = "Mã PIN xác nhận không khớp"
                        etConfirmPin.requestFocus()
                    }
                    PinChangeValidationResult.SAME_AS_CURRENT_PIN -> {
                        etNewPin.error = "Mã PIN mới không được trùng mã PIN hiện tại"
                        etNewPin.requestFocus()
                    }
                }
            }
        }
        dialog.show()
    }
}
