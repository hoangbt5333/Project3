package com.example.testcamera.data

import android.os.Handler
import android.os.Looper

object KioskSessionManager {

    const val INACTIVITY_TIMEOUT_SECONDS = 90
    const val EXPIRY_WARNING_THRESHOLD_SECONDS = 15
    private const val INACTIVITY_TIMEOUT_MS = INACTIVITY_TIMEOUT_SECONDS * 1000L

    var currentAccount: UserAccount? = null
        private set

    /**
     * Tương thích ngược với các màn hình sinh viên hiện có
     */
    val currentStudent: Student?
        get() = currentAccount?.studentDetails

    var sessionStartTime: Long = 0L
        private set

    var isSessionActive: Boolean = false
        private set

    var remainingSeconds: Int = 0
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var onSessionEndedListener: (() -> Unit)? = null
    private var onCountdownTickListener: ((Int) -> Unit)? = null
    private var onExpiryWarningListener: (() -> Unit)? = null
    private var warningDispatchedForCycle = false

    private val timeoutRunnable = Runnable {
        endSession()
    }

    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (!isSessionActive) return
            if (remainingSeconds > 0) {
                remainingSeconds--
            }
            onCountdownTickListener?.invoke(remainingSeconds)
            if (remainingSeconds == EXPIRY_WARNING_THRESHOLD_SECONDS && !warningDispatchedForCycle) {
                warningDispatchedForCycle = true
                onExpiryWarningListener?.invoke()
            }
            if (remainingSeconds > 0) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    /**
     * Bắt đầu phiên làm việc bằng tài khoản đã được phân quyền (STUDENT / ADMIN / TECHNICIAN)
     */
    fun startSession(account: UserAccount) {
        currentAccount = account
        sessionStartTime = System.currentTimeMillis()
        isSessionActive = true
        touchInactivity()
    }

    /**
     * Hàm hỗ trợ tương thích ngược khi truyền trực tiếp đối tượng Student
     */
    fun startSession(student: Student) {
        val account = AccountRepository.findAccountById(student.studentId) ?: UserAccount(
            accountId = student.studentId,
            username = student.studentId,
            displayName = student.fullName,
            role = UserRole.STUDENT,
            status = AccountStatus.ACTIVE,
            email = student.email,
            studentDetails = student
        )
        startSession(account)
    }

    fun touchInactivity() {
        if (!isSessionActive) return
        handler.removeCallbacks(timeoutRunnable)
        handler.removeCallbacks(countdownRunnable)
        remainingSeconds = INACTIVITY_TIMEOUT_SECONDS
        warningDispatchedForCycle = false
        onCountdownTickListener?.invoke(remainingSeconds)
        handler.postDelayed(timeoutRunnable, INACTIVITY_TIMEOUT_MS)
        handler.postDelayed(countdownRunnable, 1000L)
    }

    fun endSession() {
        handler.removeCallbacks(timeoutRunnable)
        handler.removeCallbacks(countdownRunnable)
        currentAccount = null
        sessionStartTime = 0L
        remainingSeconds = 0
        warningDispatchedForCycle = false
        isSessionActive = false
        onCountdownTickListener?.invoke(0)
        onSessionEndedListener?.invoke()
    }

    fun setOnSessionEndedListener(listener: (() -> Unit)?) {
        this.onSessionEndedListener = listener
    }

    fun setOnCountdownTickListener(listener: ((Int) -> Unit)?) {
        this.onCountdownTickListener = listener
        if (isSessionActive) {
            listener?.invoke(remainingSeconds)
        }
    }

    fun setOnExpiryWarningListener(listener: (() -> Unit)?) {
        this.onExpiryWarningListener = listener
    }

    fun getCurrentRole(): UserRole? = currentAccount?.role

    fun hasRole(role: UserRole): Boolean = currentAccount?.role == role

    fun isAdmin(): Boolean = currentAccount?.isAdmin() == true

    fun isTechnician(): Boolean = currentAccount?.isTechnician() == true

    fun hasTechAccess(): Boolean = currentAccount?.hasTechAccess() == true
}
