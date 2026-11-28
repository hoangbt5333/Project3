package com.example.testcamera

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.example.testcamera.data.AccountRepository
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.UserFaceRepository

class KioskHomeFragment : Fragment() {

    companion object {
        private const val ADMIN_HOLD_DURATION_MS = 2000L
    }

    private val adminTriggerHandler = Handler(Looper.getMainLooper())
    private var adminHoldRunnable: Runnable? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_kiosk_home, container, false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val btnStart = view.findViewById<Button>(R.id.btnStartAuthentication)
        btnStart.setOnClickListener {
            (activity as? MainActivity)?.navigateToFragment(KioskCameraFragment(), addToBackStack = false)
        }

        // Hidden admin access: press and hold HUST emblem for 2 seconds
        val ivEmblem = view.findViewById<ImageView>(R.id.ivHomeEmblem)
        ivEmblem?.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAdminHoldTimer()
                    val runnable = Runnable {
                        if (isAdded && context != null) {
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            showAdminLoginDialog()
                        }
                    }
                    adminHoldRunnable = runnable
                    adminTriggerHandler.postDelayed(runnable, ADMIN_HOLD_DURATION_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelAdminHoldTimer()
                    true
                }
                else -> false
            }
        }

        // Update system status indicator without exposing internal database counts
        val ctx = context
        val tvStatus = view.findViewById<TextView>(R.id.tvHomeSystemStatus)
        if (ctx != null) {
            UserFaceRepository.init(ctx)
            tvStatus?.text = getString(R.string.kiosk_system_ready)
        }
    }

    private fun cancelAdminHoldTimer() {
        adminHoldRunnable?.let { adminTriggerHandler.removeCallbacks(it) }
        adminHoldRunnable = null
    }

    private fun showAdminLoginDialog() {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            hint = "Nhập mã PIN quản trị viên"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setPadding(40, 30, 40, 30)
        }

        AlertDialog.Builder(ctx)
            .setTitle("Đăng nhập Quản trị viên")
            .setMessage("Vui lòng nhập mã PIN để truy cập Bảng điều khiển Quản trị viên:")
            .setView(input)
            .setPositiveButton("Đăng nhập") { _, _ ->
                val pin = input.text.toString().trim()
                if (pin == "123456" || pin == "888888") {
                    val adminAccount = AccountRepository.findAccountById("ADMIN_01")
                    if (adminAccount != null) {
                        KioskSessionManager.startSession(adminAccount)
                        Toast.makeText(ctx, "Đăng nhập Quản trị viên thành công.", Toast.LENGTH_SHORT).show()
                        (activity as? MainActivity)?.navigateToFragment(AdminDashboardFragment(), addToBackStack = true)
                    }
                } else {
                    Toast.makeText(ctx, "Mã PIN không chính xác!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    override fun onDestroyView() {
        cancelAdminHoldTimer()
        super.onDestroyView()
    }
}
