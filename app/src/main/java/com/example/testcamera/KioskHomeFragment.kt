package com.example.testcamera

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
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
import com.example.testcamera.data.AdminPinManager
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.UserFaceRepository

class KioskHomeFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_kiosk_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val btnStart = view.findViewById<Button>(R.id.btnStartAuthentication)
        btnStart.setOnClickListener {
            (activity as? MainActivity)?.navigateToFragment(KioskCameraFragment(), addToBackStack = false)
        }

        // Admin access: tap HUST emblem to enter PIN
        val ivEmblem = view.findViewById<ImageView>(R.id.ivHomeEmblem)
        ivEmblem?.setOnClickListener {
            if (isAdded && context != null) {
                showAdminLoginDialog()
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
                if (AdminPinManager.verifyPin(ctx, pin)) {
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
}
