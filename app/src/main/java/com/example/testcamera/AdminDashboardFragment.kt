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
import androidx.activity.result.contract.ActivityResultContracts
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
import com.example.testcamera.print.PrintPhase
import com.example.testcamera.print.PrintResult
import com.example.testcamera.print.PrinterProvider
import com.example.testcamera.print.PrinterStatus
import com.example.testcamera.print.TranscriptDocumentBuilder
import com.example.testcamera.print.TranscriptPdfGenerator
import com.example.testcamera.print.TranscriptPrintService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AdminDashboardFragment : Fragment() {

    private val lockPollHandler = Handler(Looper.getMainLooper())
    private var lockPollRunnable: Runnable? = null
    private var isLockTransitionInProgress = false
    private var expectedLockStateAfterTransition: Boolean? = null

    private val exportTestPdfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val ctx = context ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        val printer = PrinterProvider.getActivePrinter()
        val nowMs = System.currentTimeMillis()
        val jobCode = TranscriptDocumentBuilder.generateJobCode(nowMs)
        runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                TranscriptPdfGenerator.writeTestPagePdf(
                    outputStream = out,
                    jobCode = jobCode,
                    printerMode = printer.modeName,
                    isVirtual = printer.isVirtual,
                    nowMs = nowMs
                )
            } ?: error("Không mở được luồng ghi file.")
        }.onSuccess {
            Toast.makeText(ctx, "Đã xuất PDF trang thử ($jobCode)", Toast.LENGTH_LONG).show()
        }.onFailure { err ->
            Toast.makeText(ctx, "Không xuất được PDF thử: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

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
            Toast.makeText(context, "Cần quyền Quản trị", Toast.LENGTH_LONG).show()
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
            tvHeaderTitle?.text = "QUẢN TRỊ HỆ THỐNG"
            tvRoleBadge?.text = "🛡️ ADMIN"
            tvRoleBadge?.setTextColor(ContextCompat.getColor(requireContext(), R.color.hust_gold))
        } else {
            tvHeaderTitle?.text = "KỸ THUẬT HỆ THỐNG"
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
                    Toast.makeText(mainActivity, "Không thể bật khóa màn hình", Toast.LENGTH_SHORT).show()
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
                Toast.makeText(context, "Chỉ Quản trị viên được đổi PIN", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showChangeAdminPinDialog(view)
        }

        // Quick Action 5: Virtual Printer Controls (Admin & Technician)
        view.findViewById<Button>(R.id.btnAdminPrinterCondition)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            showPrinterStatusDialog(view)
        }
        view.findViewById<Button>(R.id.btnAdminPrinterTest)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            runAdminTestPrint(view)
        }
        view.findViewById<Button>(R.id.btnAdminPrinterLogs)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            showPrinterLogsDialog()
        }
        view.findViewById<Button>(R.id.btnAdminPrinterExportPdf)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            val ctx = context ?: return@setOnClickListener
            val fileName = "kiosk_test_${TranscriptDocumentBuilder.generateJobCode()}.pdf"
            runCatching {
                exportTestPdfLauncher.launch(fileName)
            }.onFailure {
                Toast.makeText(ctx, "Không mở được trình lưu file khi đang khóa màn hình.", Toast.LENGTH_LONG).show()
            }
        }

        // Session timeout & countdown listeners
        val tvSessionTimer = view.findViewById<TextView>(R.id.tvAdminSessionTimer)
        KioskSessionManager.setOnCountdownTickListener { seconds ->
            activity?.runOnUiThread {
                if (isAdded) {
                    tvSessionTimer?.text = "Phiên: ${seconds}s"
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
                        tvSessionTimer?.text = "Phiên: ${seconds}s"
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

        // 1. Update Kiosk Lock card, Admin PIN status, Printer status & stats
        updateKioskLockCard(rootView)
        updateAdminPinStatusCard(rootView)
        updatePrinterStatusCard(rootView)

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
                        .setTitle("Đổi trạng thái")
                        .setMessage("Xác nhận $actionName '${acc.displayName}' (${acc.accountId})?")
                        .setPositiveButton("Đồng ý") { _, _ ->
                            AccountRepository.updateAccountStatus(acc.accountId, newStatus)
                            Toast.makeText(ctx, "Đã cập nhật: ${newStatus.description}", Toast.LENGTH_SHORT).show()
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
                if (expectLocked) "✅ Đã bật khóa màn hình" else "🔓 Đã tắt khóa màn hình",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        isLockTransitionInProgress = true
        expectedLockStateAfterTransition = expectLocked
        btnToggle?.isEnabled = false
        btnToggle?.text = if (expectLocked) "Đang bật..." else "Đang tắt..."
        tvStatus?.text = if (expectLocked) "⏳ Đang bật khóa..." else "⏳ Đang tắt khóa..."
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
                        if (expectLocked) "✅ Đã bật khóa màn hình" else "🔓 Đã tắt khóa màn hình",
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
                        if (expectLocked) "Chưa bật được khóa màn hình" else "Không tắt được khóa màn hình",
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
                tvStatus.text = "🔒 Đã khóa (Device Owner)"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
                btnToggle.text = "Mở khóa"
            }
            KioskLockStatus.LOCK_TASK_PINNED -> {
                tvStatus.text = "📌 Đã ghim màn hình"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
                btnToggle.text = "Mở khóa"
            }
            KioskLockStatus.UNLOCKED -> {
                tvStatus.text = "🔓 Chưa khóa"
                tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning))
                btnToggle.text = "Bật khóa"
            }
        }

        tvHint.text = if (isOwner) {
            "Đã bật Device Owner."
        } else {
            "Dùng Screen Pinning."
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
                        if (expectedState) "✅ Đã bật khóa màn hình" else "🔓 Đã tắt khóa màn hình",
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
            tvStatus.text = "Đã đổi mã PIN"
            tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
        } else {
            tvStatus.text = "Đang dùng PIN mặc định"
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
            .setTitle("Đổi mã PIN")
            .setView(dialogView)
            .setPositiveButton("Lưu", null)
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
                        Toast.makeText(ctx, "Đã đổi mã PIN", Toast.LENGTH_SHORT).show()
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

    private fun updatePrinterStatusCard(rootView: View) {
        val ctx = context ?: return
        val tvTitle = rootView.findViewById<TextView>(R.id.tvAdminPrinterTitle)
        val tvStatus = rootView.findViewById<TextView>(R.id.tvAdminPrinterStatus) ?: return
        val tvStats = rootView.findViewById<TextView>(R.id.tvAdminPrinterStats) ?: return
        val btnCondition = rootView.findViewById<Button>(R.id.btnAdminPrinterCondition)

        val printer = PrinterProvider.getActivePrinter()
        tvTitle?.text = if (printer.isVirtual) {
            "Máy in Kiosk (Máy in ảo)"
        } else {
            "Máy in Kiosk (${printer.modeName})"
        }
        val status = printer.getStatus()
        tvStatus.text = "● ${status.displayName} • Chế độ: ${printer.modeName}"
        val colorRes = when (status) {
            PrinterStatus.READY -> R.color.status_success
            PrinterStatus.BUSY -> R.color.status_warning
            PrinterStatus.OUT_OF_PAPER,
            PrinterStatus.PAPER_JAM,
            PrinterStatus.OFFLINE,
            PrinterStatus.NO_DEVICE,
            PrinterStatus.PERMISSION_REQUIRED,
            PrinterStatus.DISCONNECTED,
            PrinterStatus.TIMEOUT -> R.color.status_error
        }
        tvStatus.setTextColor(ContextCompat.getColor(ctx, colorRes))

        btnCondition?.isEnabled = printer.supportsSimulatedStatus
        btnCondition?.alpha = if (printer.supportsSimulatedStatus) 1.0f else 0.5f

        tvStats.text = "${printer.getTotalJobsCompleted()} lệnh hoàn tất • ${printer.getTotalPagesPrinted()} trang A4"
    }

    private fun showPrinterStatusDialog(rootView: View) {
        val ctx = context ?: return
        val printer = PrinterProvider.getActivePrinter()
        if (!printer.supportsSimulatedStatus) {
            Toast.makeText(ctx, "Máy in hiện tại không hỗ trợ giả lập trạng thái.", Toast.LENGTH_SHORT).show()
            return
        }
        val statuses = PrinterStatus.values()
        val labels = statuses.map { status ->
            if (status.isReady) "${status.displayName} (Bình thường)" else "${status.displayName} (Giả lập lỗi)"
        }.toTypedArray()
        val currentIdx = statuses.indexOf(printer.getStatus()).coerceAtLeast(0)

        AlertDialog.Builder(ctx)
            .setTitle("Trạng thái máy in ảo")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                KioskSessionManager.touchInactivity()
                val chosen = statuses[which]
                printer.setSimulatedStatus(chosen)
                updatePrinterStatusCard(rootView)
                Toast.makeText(ctx, "Đã đặt máy in: ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Đóng") { _, _ ->
                KioskSessionManager.touchInactivity()
            }
            .show()
    }

    private fun runAdminTestPrint(rootView: View) {
        val ctx = context ?: return
        val btnTest = rootView.findViewById<Button>(R.id.btnAdminPrinterTest)
        btnTest?.isEnabled = false
        btnTest?.text = "Đang in..."

        TranscriptPrintService.submitTestPage(
            context = ctx,
            onProgress = { /* Trạng thái ngắn gọn qua Toast khi hoàn tất */ },
            onComplete = { result ->
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    btnTest?.isEnabled = true
                    btnTest?.text = "In thử"
                    updatePrinterStatusCard(rootView)

                    val msg = when (result) {
                        is PrintResult.Success -> "✅ In thử thành công (${result.pagesPrinted} trang • ${result.jobId})"
                        is PrintResult.Failure -> "⚠ In thử thất bại: ${result.message}"
                        is PrintResult.Cancelled -> "Đã hủy lệnh in thử"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun showPrinterLogsDialog() {
        val ctx = context ?: return
        val printer = PrinterProvider.getActivePrinter()
        val logs = printer.getRecentLogs()
        val formatter = SimpleDateFormat("HH:mm:ss dd/MM", Locale.US)

        val message = if (logs.isEmpty()) {
            "Chưa có lệnh in nào trong phiên hoạt động này."
        } else {
            logs.take(15).joinToString("\n\n") { entry ->
                val typeLabel = if (entry.isTestPage) "In thử" else "Bảng điểm"
                val phaseIcon = when (entry.finalPhase) {
                    PrintPhase.COMPLETED -> "✅"
                    PrintPhase.FAILED -> "⚠"
                    PrintPhase.CANCELLED -> "⏹"
                    else -> "•"
                }
                val errLine = entry.errorSummary?.let { "\n   Lý do: $it" } ?: ""
                "$phaseIcon [${entry.jobId}] $typeLabel • ${entry.pageCount}tr x${entry.copies}\n" +
                    "   ${formatter.format(Date(entry.timestampMs))} • ${entry.printerMode} • ${entry.finalPhase.displayName}$errLine"
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle("Nhật ký in ẩn danh (${logs.size})")
            .setMessage(message)
            .setPositiveButton("Đóng") { _, _ ->
                KioskSessionManager.touchInactivity()
            }
            .setNeutralButton("Xóa log") { _, _ ->
                KioskSessionManager.touchInactivity()
                printer.clearLogs()
                view?.let { updatePrinterStatusCard(it) }
                Toast.makeText(ctx, "Đã xóa nhật ký máy in", Toast.LENGTH_SHORT).show()
            }
            .show()
    }
}
