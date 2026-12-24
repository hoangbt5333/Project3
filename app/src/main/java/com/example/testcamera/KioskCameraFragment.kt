package com.example.testcamera

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Rect
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import android.os.SystemClock
import com.example.testcamera.data.AccountRepository
import com.example.testcamera.data.AccountStatus
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.Student
import com.example.testcamera.data.StudentRepository
import com.example.testcamera.data.UserAccount
import com.example.testcamera.data.UserFaceModel
import com.example.testcamera.data.UserFaceRepository
import com.example.testcamera.data.UserRole
import com.example.testcamera.databinding.FragmentKioskCameraBinding
import com.example.testcamera.ml.AntiSpoofingEngine
import com.example.testcamera.ml.AttackScenario
import com.example.testcamera.ml.FaceNetModel
import com.example.testcamera.ml.LivenessBenchmarkLogger
import com.example.testcamera.ml.LivenessMode
import com.example.testcamera.ml.LivenessResult
import com.example.testcamera.ml.TestDistance
import com.example.testcamera.util.IrMetrics
import com.example.testcamera.util.IrOpticalAnalyzer
import com.example.testcamera.util.NV21ToBitmapConverter
import com.example.testcamera.util.ParallaxMapper
import com.example.testcamera.util.UsbDeviceInfo
import com.example.testcamera.util.UsbDiagnosticHelper
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.jiangdg.ausbc.MultiCameraClient
import com.jiangdg.ausbc.callback.ICameraStateCallBack
import com.jiangdg.ausbc.callback.ICaptureCallBack
import com.jiangdg.ausbc.callback.IDeviceConnectCallBack
import com.jiangdg.ausbc.callback.IPreviewDataCallBack
import com.jiangdg.ausbc.camera.bean.CameraRequest
import com.serenegiant.usb.USBMonitor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class KioskCameraFragment : Fragment() {

    enum class CameraUiMode {
        STUDENT_VERIFICATION,
        ENROLLMENT,
        TECH_DIAGNOSTICS
    }

    companion object {
        private const val ARG_OPEN_IN_TECH_MODE = "arg_open_in_tech_mode"
        private const val ARG_CAMERA_UI_MODE = "arg_camera_ui_mode"
        private const val REQUIRED_CONSECUTIVE_MATCHES = 3
        private const val STREAK_TIMEOUT_MS = 1200L
        private const val MIN_FACE_PIXEL_SIZE = 90
        private const val MAX_HEAD_POSE_DEGREE = 18f
        private const val REQUIRED_ENROLLMENT_SAMPLES = 3
        private const val REQUIRED_LIVENESS_FRAMES = 3
        private const val LIVENESS_SAMPLE_INTERVAL_MS = 200L
        private const val CAMERA_IDLE_TIMEOUT_MS = 45_000L
        private const val UNRECOGNIZED_AUTO_RESET_MS = 4500L
        private const val ENROLLMENT_TIMEOUT_MS = 8000L

        fun newInstance(
            openInTechMode: Boolean = false,
            uiMode: CameraUiMode = if (openInTechMode) CameraUiMode.TECH_DIAGNOSTICS else CameraUiMode.STUDENT_VERIFICATION
        ): KioskCameraFragment {
            val fragment = KioskCameraFragment()
            val args = Bundle().apply {
                putBoolean(ARG_OPEN_IN_TECH_MODE, openInTechMode)
                putString(ARG_CAMERA_UI_MODE, uiMode.name)
            }
            fragment.arguments = args
            return fragment
        }
    }

    enum class VerificationState {
        CAMERA_CONNECTING,
        IDLE,
        DETECTING,
        CHECKING_LIVENESS,
        LIVENESS_FAILED,
        VERIFYING,
        SUCCESS,
        UNRECOGNIZED,
        ACCOUNT_DISABLED
    }

    private var _binding: FragmentKioskCameraBinding? = null
    private val binding get() = _binding!!

    private var mMultiCameraClient: MultiCameraClient? = null
    private var isRequestingUsbPermission = false

    // Panel A (Camera 1 / IR Anti-Spoofing)
    private var assignedDeviceA: UsbDevice? = null
    private var mCameraA: MultiCameraClient.Camera? = null
    private var frameCountA = 0
    private var fpsA = 0
    @Volatile private var latestIrFrameBytes: ByteArray? = null
    @Volatile private var latestIrTimestamp: Long = 0L
    private var latestIrWidth = 640
    private var latestIrHeight = 480
    private var latestIrMetrics: IrMetrics? = null

    // Panel B (Camera 2 / RGB)
    private var assignedDeviceB: UsbDevice? = null
    private var mCameraB: MultiCameraClient.Camera? = null
    private var frameCountB = 0
    private var fpsB = 0

    // Google ML Kit Face Detection
    private var faceDetector: FaceDetector? = null
    private val isProcessingFaceFrame = AtomicBoolean(false)
    private var faceDetectCount = 0
    private var faceDetectFps = 0

    // Anti-Spoofing & Liveness Engine (Stage 3 & 4)
    private var antiSpoofingEngine: AntiSpoofingEngine? = null
    private var benchmarkLogger: LivenessBenchmarkLogger? = null
    private var currentTrackingId: Int? = null
    private var isLivenessVerified = false
    private var livenessPassStreak = 0
    private var lastLivenessSampleTimestamp = 0L
    private var consecutiveSpoofFailures = 0
    private var livenessCooldownUntilMs = 0L
    private var latestLivenessResult: LivenessResult? = null
    // Debug-only bypass strictly scoped to TECH_DIAGNOSTICS for testing FaceNet with phone photos.
    private var isBypassLivenessForFrTest = false

    private fun isDebuggableBuild(): Boolean {
        val flags = context?.applicationInfo?.flags ?: return false
        return (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    private fun isFrTestLivenessBypassActive(): Boolean {
        return isDebuggableBuild() &&
                isBypassLivenessForFrTest &&
                currentUiMode == CameraUiMode.TECH_DIAGNOSTICS &&
                isTechModeVisible
    }

    private fun resetFrTestBypass() {
        isBypassLivenessForFrTest = false
        if (_binding != null) {
            binding.btnToggleFrTestBypassLiveness.text = "🧪 Bỏ qua Liveness (Test FR): TẮT"
        }
    }

    private fun resetLivenessStreak() {
        currentTrackingId = null
        isLivenessVerified = false
        livenessPassStreak = 0
    }

    private fun updateBenchmarkUI() {
        if (_binding == null) return
        val logger = benchmarkLogger ?: return
        val stats = logger.getInMemoryStats()
        binding.tvBenchmarkSummary.text = String.format(
            Locale.US,
            "Mẫu: %d | APCER: %.1f%% (%d/%d) | BPCER: %.1f%% (%d/%d) | ACER: %.1f%%",
            stats.totalSamples,
            stats.apcer * 100f,
            stats.attackFalseAcceptCount,
            stats.attackCount,
            stats.bpcer * 100f,
            stats.bonaFideFalseRejectCount,
            stats.bonaFideCount,
            stats.acer * 100f
        )
        binding.btnToggleBenchmarkRecording.text = if (logger.isRecording) {
            "⏹️ Dừng Ghi (${logger.getRecordsCount()})"
        } else {
            "🔴 Bắt đầu Ghi (${logger.getRecordsCount()})"
        }
        binding.btnSelectAttackScenario.text = "🎯 ${logger.currentScenario.displayName}"
        binding.btnSelectTestDistance.text = "📏 ${logger.currentDistance.label}"
    }

    // Face Recognition (Phase 3 & 4)
    private var faceNetModel: FaceNetModel? = null
    private var latestDetectedBox: Rect? = null
    private var latestNv21Bytes: ByteArray? = null
    private var latestFrameWidth = 640
    private var latestFrameHeight = 480
    private var isAutoVerificationEnabled = true
    private var isNavigatingToProfile = false

    // Temporal Multi-Frame Verification (Phase 4)
    private var currentStreakStudentId: String? = null
    private var currentStreakCount = 0
    private var currentStreakSimilaritySum = 0f
    private var lastStreakTimestamp = 0L

    // Multi-Sample Enrollment (Phase 5)
    private var pendingRegistrationAccount: UserAccount? = null
    private val enrollmentSamples = mutableListOf<FloatArray>()

    private fun clearEnrollmentSamples(reason: String? = null) {
        if (enrollmentSamples.isEmpty()) return
        enrollmentSamples.clear()
        if (_binding != null) {
            binding.progressEnrollment.progress = 0
            if (pendingRegistrationAccount != null) {
                binding.tvEnrollmentProgressText.text = "Đã reset mẫu (0/$REQUIRED_ENROLLMENT_SAMPLES). Vui lòng giữ thẳng khuôn mặt..."
            }
        }
        if (reason != null) {
            appendLog("🧹 [ĐĂNG KÝ] Xóa mẫu tạm: $reason")
        }
    }

    // Disabled Account Dialog & Cooldown
    private var isShowingDisabledAccountDialog = false
    private var disabledAccountCooldownUntil = 0L
    private var disabledAccountDialog: AlertDialog? = null

    private fun resetVerificationStreak() {
        currentStreakStudentId = null
        currentStreakCount = 0
        currentStreakSimilaritySum = 0f
        lastStreakTimestamp = 0L
    }

    private var currentVerificationState = VerificationState.CAMERA_CONNECTING
    private var currentUiMode = CameraUiMode.STUDENT_VERIFICATION
    private var isTechModeVisible = false
    private var isLogPanelVisible = true
    private val mainHandler = Handler(Looper.getMainLooper())

    private val cameraIdleTimeoutRunnable = Runnable {
        if (_binding != null && isAdded &&
            currentUiMode == CameraUiMode.STUDENT_VERIFICATION &&
            !isNavigatingToProfile &&
            !isShowingDisabledAccountDialog &&
            !KioskSessionManager.isSessionActive
        ) {
            appendLog("⏱️ Hết thời gian chờ (45s) tại màn hình Camera - quay về Màn hình chính.")
            (activity as? MainActivity)?.navigateToHome()
        }
    }

    private val unrecognizedResetRunnable = Runnable {
        if (_binding != null && isAdded && currentVerificationState == VerificationState.UNRECOGNIZED) {
            resetVerificationStreak()
            resetLivenessStreak()
            setVerificationState(VerificationState.IDLE)
        }
    }

    private var enrollmentTimeoutRunnable: Runnable? = null

    private fun resetCameraIdleTimer() {
        mainHandler.removeCallbacks(cameraIdleTimeoutRunnable)
        if (currentUiMode == CameraUiMode.STUDENT_VERIFICATION &&
            !isNavigatingToProfile &&
            !isShowingDisabledAccountDialog &&
            !KioskSessionManager.isSessionActive
        ) {
            mainHandler.postDelayed(cameraIdleTimeoutRunnable, CAMERA_IDLE_TIMEOUT_MS)
        }
    }

    private fun cancelUnrecognizedAutoReset() {
        mainHandler.removeCallbacks(unrecognizedResetRunnable)
    }

    private fun cancelEnrollmentTimeout() {
        enrollmentTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        enrollmentTimeoutRunnable = null
    }

    private val fpsRunnable = object : Runnable {
        override fun run() {
            fpsA = frameCountA
            frameCountA = 0
            fpsB = frameCountB
            frameCountB = 0

            faceDetectFps = faceDetectCount
            faceDetectCount = 0

            if (_binding != null) {
                updateStatsPanelA()
                updateStatsPanelB()
            }
            mainHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentKioskCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        appendLog("🚀 Khởi tạo Fragment Dual Camera Kiosk & Student DB...")

        val ctx = requireContext()
        UserFaceRepository.init(ctx)
        isNavigatingToProfile = false

        val requestedModeName = arguments?.getString(ARG_CAMERA_UI_MODE)
        val openInTech = arguments?.getBoolean(ARG_OPEN_IN_TECH_MODE, false) ?: false
        val requestedMode = requestedModeName?.let {
            runCatching { CameraUiMode.valueOf(it) }.getOrNull()
        } ?: if (openInTech) CameraUiMode.TECH_DIAGNOSTICS else CameraUiMode.STUDENT_VERIFICATION

        val hasTechAccess = KioskSessionManager.isSessionActive && KioskSessionManager.hasTechAccess()
        currentUiMode = if (requestedMode != CameraUiMode.STUDENT_VERIFICATION && !hasTechAccess) {
            appendLog("⛔ [RBAC] Từ chối mở chế độ $requestedMode khi chưa có phiên Quản trị/Kỹ thuật.")
            CameraUiMode.STUDENT_VERIFICATION
        } else {
            requestedMode
        }
        isTechModeVisible = (currentUiMode == CameraUiMode.TECH_DIAGNOSTICS)
        isAutoVerificationEnabled = (currentUiMode != CameraUiMode.ENROLLMENT)

        initFaceDetector()
        initFaceRecognitionModel()
        initAntiSpoofingEngine()
        initMultiCameraClient()
        setupListeners()
        updateTechModeUI()

        setVerificationState(VerificationState.CAMERA_CONNECTING)
        resetCameraIdleTimer()

        if (KioskSessionManager.isSessionActive) {
            KioskSessionManager.setOnSessionEndedListener {
                activity?.runOnUiThread {
                    (activity as? MainActivity)?.navigateToHome()
                }
            }
        }

        mainHandler.post(fpsRunnable)
    }

    private fun initFaceDetector() {
        try {
            val options = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
                .enableTracking()
                .setMinFaceSize(0.15f)
                .build()
            faceDetector = FaceDetection.getClient(options)
            binding.tvFaceStatusB.text = "👤 ML Kit: Sẵn sàng (Ready)"
            appendLog("✅ Khởi tạo Google ML Kit Face Detector thành công.")
        } catch (e: Exception) {
            appendLog("❌ Lỗi khởi tạo ML Kit Face Detector: ${e.message}")
            binding.tvFaceStatusB.text = "⚠️ ML Kit: Lỗi khởi tạo (${e.message})"
        }
    }

    private fun initFaceRecognitionModel() {
        try {
            val ctx = context ?: return
            faceNetModel = FaceNetModel(ctx)
            updateRecognitionStatusUI()
            if (faceNetModel?.isModelReady() == true) {
                appendLog("✅ Khởi tạo Face Recognition Model (MobileFaceNet TFLite) thành công.")
            } else {
                val errorMsg = faceNetModel?.loadError ?: "Không tìm thấy tệp mobilefacenet.tflite trong assets"
                appendLog("❌ [LỖI TFLITE] Mô hình chưa sẵn sàng: $errorMsg")
            }
        } catch (e: Exception) {
            appendLog("⚠️ Khởi tạo Face Recognition Model: ${e.message}")
        }
    }

    private fun initAntiSpoofingEngine() {
        try {
            val ctx = context ?: return
            benchmarkLogger = LivenessBenchmarkLogger.getInstance(ctx)
            antiSpoofingEngine = AntiSpoofingEngine(ctx)
            if (antiSpoofingEngine?.isModelReady() == true) {
                appendLog("✅ Khởi tạo AntiSpoofingEngine (MiniFASNetV2 + IR Hybrid) thành công.")
            } else {
                val errorMsg = antiSpoofingEngine?.loadError ?: "Không tìm thấy tệp silentface.tflite trong assets"
                appendLog("❌ [LỖI FAS TFLITE] Mô hình chưa sẵn sàng: $errorMsg")
            }
            updateBenchmarkUI()
        } catch (e: Exception) {
            appendLog("⚠️ Khởi tạo Anti-Spoofing Engine: ${e.message}")
        }
    }

    private fun initMultiCameraClient() {
        val ctx = context ?: return

        mMultiCameraClient = MultiCameraClient(ctx, object : IDeviceConnectCallBack {
            override fun onAttachDev(device: UsbDevice?) {
                device?.let {
                    appendLog("🔌 USB Attached: ${it.productName ?: it.deviceName} (${getVidPidString(it)})")
                    refreshUsbDevices()
                }
            }

            override fun onDetachDec(device: UsbDevice?) {
                device?.let {
                    appendLog("🔌 USB Detached: ${it.productName ?: it.deviceName}")
                    onDeviceDetached(it)
                }
            }

            override fun onConnectDev(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
                isRequestingUsbPermission = false
                if (device != null && ctrlBlock != null) {
                    appendLog("🟢 USB Connected & Permitted: ${device.productName ?: device.deviceName} (${getVidPidString(device)})")
                    onDeviceConnected(device, ctrlBlock)
                    mainHandler.postDelayed({
                        checkAndAutoRequestUsbPermissions()
                    }, 300L)
                }
            }

            override fun onDisConnectDec(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
                if (device != null) {
                    appendLog("🔴 USB Disconnected: ${device.productName ?: device.deviceName}")
                    onDeviceDisconnected(device)
                }
            }

            override fun onCancelDev(device: UsbDevice?) {
                isRequestingUsbPermission = false
                if (device != null) {
                    appendLog("⛔ Quyền USB bị từ chối: ${device.productName ?: device.deviceName}")
                    refreshUsbDevices()
                }
            }
        })

        mMultiCameraClient?.register()
        refreshUsbDevices()
    }

    private fun setupListeners() {
        // Navigation Buttons
        binding.btnBackToHome.setOnClickListener {
            if (KioskSessionManager.isSessionActive) {
                KioskSessionManager.endSession()
            }
            (activity as? MainActivity)?.navigateToHome()
        }

        binding.btnToggleTechMode.setOnClickListener {
            if (!KioskSessionManager.isSessionActive || !KioskSessionManager.hasTechAccess()) {
                Toast.makeText(context, "Chức năng Kỹ thuật chỉ dành cho Quản trị viên/Kỹ thuật viên!", Toast.LENGTH_SHORT).show()
                appendLog("⛔ [RBAC] Từ chối truy cập Kỹ thuật: Chưa xác thực quyền Quản trị/Kỹ thuật.")
                return@setOnClickListener
            }
            KioskSessionManager.touchInactivity()
            toggleTechMode()
        }

        binding.btnSelectEnrollAccount.setOnClickListener {
            KioskSessionManager.touchInactivity()
            showStudentPickerRegistrationDialog()
        }

        binding.btnBackToAdminFromEnroll.setOnClickListener {
            KioskSessionManager.touchInactivity()
            cancelEnrollmentTimeout()
            pendingRegistrationAccount = null
            enrollmentSamples.clear()
            parentFragmentManager.popBackStack()
        }

        binding.btnRetryVerification.setOnClickListener {
            cancelUnrecognizedAutoReset()
            resetVerificationStreak()
            resetLivenessStreak()
            livenessCooldownUntilMs = 0L
            consecutiveSpoofFailures = 0
            disabledAccountCooldownUntil = 0L
            setVerificationState(VerificationState.IDLE)
            isAutoVerificationEnabled = (currentUiMode != CameraUiMode.ENROLLMENT)
            resetCameraIdleTimer()
            if (mCameraB == null || mCameraB?.isCameraOpened() != true) {
                connectCameraB()
            }
        }

        binding.btnToggleLivenessMode.setOnClickListener {
            val engine = antiSpoofingEngine ?: return@setOnClickListener
            resetFrTestBypass()
            engine.mode = when (engine.mode) {
                LivenessMode.HYBRID_AND -> LivenessMode.RGB_ONLY
                LivenessMode.RGB_ONLY -> LivenessMode.IR_ONLY
                LivenessMode.IR_ONLY -> LivenessMode.HYBRID_AND
            }
            val modeLabel = when (engine.mode) {
                LivenessMode.HYBRID_AND -> "HYBRID (IR + RGB)"
                LivenessMode.RGB_ONLY -> "CHỈ RGB (MiniFASNet)"
                LivenessMode.IR_ONLY -> "CHỈ IR (Quang phổ)"
            }
            binding.btnToggleLivenessMode.text = "🛡️ Chế độ Liveness: $modeLabel"
            appendLog("🛡️ Chuyển chế độ Liveness: $modeLabel")
            Toast.makeText(context, "Chế độ Liveness: $modeLabel", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleFrTestBypassLiveness.setOnClickListener {
            if (!isDebuggableBuild() || currentUiMode != CameraUiMode.TECH_DIAGNOSTICS || !isTechModeVisible) {
                resetFrTestBypass()
                return@setOnClickListener
            }
            isBypassLivenessForFrTest = !isBypassLivenessForFrTest
            resetLivenessStreak()
            livenessCooldownUntilMs = 0L
            consecutiveSpoofFailures = 0
            if (isBypassLivenessForFrTest) {
                binding.btnToggleFrTestBypassLiveness.text = "⚠️ Bỏ qua Liveness (Test FR): BẬT"
                appendLog("⚠️ [FR_TEST] ĐÃ BẬT bỏ qua Liveness (CHỈ dùng kiểm thử FaceNet trong Tech Mode debug).")
                Toast.makeText(context, "Đang BỎ QUA Liveness (chỉ test FaceNet)", Toast.LENGTH_SHORT).show()
            } else {
                binding.btnToggleFrTestBypassLiveness.text = "🧪 Bỏ qua Liveness (Test FR): TẮT"
                appendLog("🛡️ [FR_TEST] Đã TẮT bỏ qua Liveness. Khôi phục kiểm tra Anti-Spoofing.")
                Toast.makeText(context, "Đã bật lại kiểm tra Liveness", Toast.LENGTH_SHORT).show()
            }
        }

        // Benchmark & Evaluation Listeners (Stage 5)
        binding.btnSelectAttackScenario.setOnClickListener {
            val logger = benchmarkLogger ?: return@setOnClickListener
            logger.currentScenario = logger.currentScenario.next()
            updateBenchmarkUI()
            appendLog("🎯 Chọn kịch bản kiểm thử: ${logger.currentScenario.displayName}")
        }

        binding.btnSelectTestDistance.setOnClickListener {
            val logger = benchmarkLogger ?: return@setOnClickListener
            logger.currentDistance = logger.currentDistance.next()
            updateBenchmarkUI()
            appendLog("📏 Chọn khoảng cách đo: ${logger.currentDistance.label}")
        }

        binding.btnToggleBenchmarkRecording.setOnClickListener {
            val logger = benchmarkLogger ?: return@setOnClickListener
            val isRec = logger.toggleRecording()
            if (isRec) {
                appendLog("🔴 [BENCHMARK] Bắt đầu phiên ghi log dữ liệu...")
            } else {
                appendLog("⏹️ [BENCHMARK] Đã dừng ghi log dữ liệu. Tổng số mẫu: ${logger.getRecordsCount()}")
            }
            updateBenchmarkUI()
        }

        binding.btnExportBenchmarkStats.setOnClickListener {
            val logger = benchmarkLogger ?: return@setOnClickListener
            val summary = logger.getFormattedSummary()
            val file = logger.getBenchmarkFile()
            appendLog("📁 [BENCHMARK EXPORT]\n$summary\n📄 File CSV: ${file.absolutePath} (${if (file.exists()) file.length() else 0} bytes)")
            Toast.makeText(context, "Đã xuất thống kê! Xem trong Log Console.", Toast.LENGTH_LONG).show()
            updateBenchmarkUI()
        }

        binding.btnClearBenchmarkData.setOnClickListener {
            val logger = benchmarkLogger ?: return@setOnClickListener
            logger.clearAllData()
            updateBenchmarkUI()
            appendLog("🗑️ Đã xóa sạch dữ liệu Benchmark trong bộ nhớ và file CSV.")
            Toast.makeText(context, "Đã xóa log benchmark!", Toast.LENGTH_SHORT).show()
        }

        // Panel A Buttons
        binding.btnConnectA.setOnClickListener { connectCameraA() }
        binding.btnStopA.setOnClickListener { closeCameraA() }
        binding.btnCaptureA.setOnClickListener { captureImageA() }

        // Panel B Buttons
        binding.btnConnectB.setOnClickListener { connectCameraB() }
        binding.btnStopB.setOnClickListener { closeCameraB() }
        binding.btnCaptureB.setOnClickListener { captureImageB() }

        // Shared Face Recognition & Student Registration Buttons
        binding.btnRegisterFaceB.setOnClickListener { showStudentPickerRegistrationDialog() }
        binding.btnVerifyFaceB.setOnClickListener { toggleAutoVerification() }
        binding.btnClearFacesB.setOnClickListener { clearRegisteredFaceDatabase() }

        binding.btnOpenAdminDashboardFromCamera.setOnClickListener {
            if (!KioskSessionManager.isSessionActive || !KioskSessionManager.hasTechAccess()) {
                Toast.makeText(context, "Yêu cầu đăng nhập Quản trị viên hoặc Kỹ thuật viên!", Toast.LENGTH_SHORT).show()
                appendLog("⛔ [RBAC] Từ chối mở Admin Dashboard từ màn hình Camera.")
                return@setOnClickListener
            }
            KioskSessionManager.touchInactivity()
            if (parentFragmentManager.backStackEntryCount > 0) {
                parentFragmentManager.popBackStack()
            } else {
                (activity as? MainActivity)?.navigateToFragment(AdminDashboardFragment(), addToBackStack = true)
            }
        }

        // Bottom Bar
        binding.btnRefreshUsb.setOnClickListener {
            appendLog("🔄 Thực hiện quét lại thiết bị USB...")
            refreshUsbDevices()
        }

        binding.btnToggleLogView.setOnClickListener {
            toggleLogPanel()
        }
    }

    private fun toggleTechMode() {
        isTechModeVisible = !isTechModeVisible
        currentUiMode = if (isTechModeVisible) CameraUiMode.TECH_DIAGNOSTICS else CameraUiMode.STUDENT_VERIFICATION
        isNavigatingToProfile = false
        cancelUnrecognizedAutoReset()
        resetVerificationStreak()
        resetLivenessStreak()
        resetFrTestBypass()
        if (currentUiMode != CameraUiMode.TECH_DIAGNOSTICS) {
            antiSpoofingEngine?.mode = LivenessMode.HYBRID_AND
            if (_binding != null) {
                binding.btnToggleLivenessMode.text = "🛡️ Chế độ Liveness: HYBRID (IR + RGB)"
            }
        }
        if (mCameraB?.isCameraOpened() == true) {
            setVerificationState(VerificationState.IDLE)
        }
        updateTechModeUI()
    }

    private fun updateTechModeUI() {
        if (_binding == null) return
        val density = resources.displayMetrics.density
        val cs = ConstraintSet()
        cs.clone(binding.cardStudentCameraView)
        val hasTechAccess = KioskSessionManager.isSessionActive && KioskSessionManager.hasTechAccess()

        if (isTechModeVisible && currentUiMode == CameraUiMode.TECH_DIAGNOSTICS) {
            // 1. Show Technical Panel, Hide Student & Enrollment views
            binding.layoutTechnicalPanel.visibility = View.VISIBLE
            binding.layoutEnrollmentPanel.visibility = View.GONE
            binding.tvInstructionHint.visibility = View.GONE
            binding.cardVerificationStatus.visibility = View.GONE
            binding.viewFaceGuideTarget.visibility = View.GONE
            binding.btnBackToHome.visibility = View.VISIBLE
            binding.btnToggleTechMode.visibility = if (hasTechAccess) View.VISIBLE else View.GONE
            binding.tvMainStatusBadge.visibility = if (hasTechAccess) View.VISIBLE else View.GONE
            binding.btnToggleTechMode.text = "👤 Chế độ SV"
            binding.tvCameraScreenTitle.text = "BẢNG KỸ THUẬT & CAMERA"
            binding.tvBadgeIrA.text = "IR (Camera A)"
            binding.pipContainerA.alpha = 1f
            binding.tvBadgeIrA.visibility = View.VISIBLE
            binding.faceOverlayA.visibility = View.VISIBLE
            binding.btnToggleFrTestBypassLiveness.visibility = if (isDebuggableBuild()) View.VISIBLE else View.GONE
            binding.btnToggleFrTestBypassLiveness.text = if (isBypassLivenessForFrTest) {
                "⚠️ Bỏ qua Liveness (Test FR): BẬT"
            } else {
                "🧪 Bỏ qua Liveness (Test FR): TẮT"
            }
            if (mCameraA?.isCameraOpened() != true) {
                binding.tvOverlayA.visibility = View.VISIBLE
            }

            // 2. Adjust Camera Preview Container size for Tech Mode
            val containerParams = binding.cardStudentCameraView.layoutParams as LinearLayout.LayoutParams
            containerParams.height = (230 * density).toInt()
            containerParams.weight = 0f
            val m8 = (8 * density).toInt()
            val m4 = (4 * density).toInt()
            containerParams.setMargins(m8, m4, m8, m4)
            binding.cardStudentCameraView.layoutParams = containerParams

            // 3. Side-by-side Camera Layout in Tech Mode:
            // Camera A (pipContainerA) on the LEFT (50%)
            cs.clear(R.id.pipContainerA)
            cs.connect(R.id.pipContainerA, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            cs.connect(R.id.pipContainerA, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            cs.connect(R.id.pipContainerA, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, (4 * density).toInt())
            cs.connect(R.id.pipContainerA, ConstraintSet.END, R.id.uvcSurfaceViewB, ConstraintSet.START, (2 * density).toInt())
            cs.constrainWidth(R.id.pipContainerA, ConstraintSet.MATCH_CONSTRAINT)
            cs.constrainHeight(R.id.pipContainerA, ConstraintSet.MATCH_CONSTRAINT)
            cs.setDimensionRatio(R.id.pipContainerA, "4:3")

            // Camera B (uvcSurfaceViewB) on the RIGHT (50%)
            cs.clear(R.id.uvcSurfaceViewB)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.START, R.id.pipContainerA, ConstraintSet.END, (2 * density).toInt())
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, (4 * density).toInt())
            cs.constrainWidth(R.id.uvcSurfaceViewB, ConstraintSet.MATCH_CONSTRAINT)
            cs.constrainHeight(R.id.uvcSurfaceViewB, ConstraintSet.MATCH_CONSTRAINT)
            cs.setDimensionRatio(R.id.uvcSurfaceViewB, "4:3")

            cs.applyTo(binding.cardStudentCameraView)
        } else {
            val isEnrollment = (currentUiMode == CameraUiMode.ENROLLMENT)
            resetFrTestBypass()
            antiSpoofingEngine?.mode = LivenessMode.HYBRID_AND
            binding.btnToggleFrTestBypassLiveness.visibility = View.GONE
            binding.btnToggleLivenessMode.text = "🛡️ Chế độ Liveness: HYBRID (IR + RGB)"
            // 1. Hide Technical Panel, Show Student or Enrollment views
            binding.layoutTechnicalPanel.visibility = View.GONE
            binding.layoutEnrollmentPanel.visibility = if (isEnrollment) View.VISIBLE else View.GONE
            binding.cardVerificationStatus.visibility = if (isEnrollment) View.GONE else View.VISIBLE
            binding.tvInstructionHint.visibility = View.VISIBLE
            binding.viewFaceGuideTarget.visibility = View.VISIBLE
            binding.btnBackToHome.visibility = if (isEnrollment) View.GONE else View.VISIBLE
            binding.btnToggleTechMode.visibility = if (!isEnrollment && hasTechAccess) View.VISIBLE else View.GONE
            binding.tvMainStatusBadge.visibility = View.GONE
            binding.btnToggleTechMode.text = "⚙️ Kỹ thuật"
            binding.tvCameraScreenTitle.text = if (isEnrollment) {
                "ĐĂNG KÝ KHUÔN MẶT TÀI KHOẢN"
            } else {
                "XÁC THỰC DANH TÍNH SINH VIÊN"
            }
            binding.tvInstructionHint.text = if (isEnrollment) {
                "Vui lòng nhìn thẳng vào khung camera để hệ thống thu thập 3 mẫu khuôn mặt"
            } else {
                "Vui lòng đứng thẳng, nhìn vào khung camera để hệ thống nhận diện"
            }

            // Keep Camera A Surface alive at 1dp x 1dp (alpha 0f) so IR frames stream silently for Anti-Spoofing
            binding.pipContainerA.alpha = 0f
            binding.tvBadgeIrA.visibility = View.GONE
            binding.tvOverlayA.visibility = View.GONE
            binding.faceOverlayA.visibility = View.GONE

            // 2. Adjust Camera Preview Container size (weight 1)
            val containerParams = binding.cardStudentCameraView.layoutParams as LinearLayout.LayoutParams
            containerParams.height = 0
            containerParams.weight = 1f
            val m20 = (20 * density).toInt()
            containerParams.setMargins(m20, 0, m20, 0)
            binding.cardStudentCameraView.layoutParams = containerParams

            // 3. Full RGB Layout + hidden 1dp IR surface
            cs.clear(R.id.uvcSurfaceViewB)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            cs.connect(R.id.uvcSurfaceViewB, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            cs.constrainWidth(R.id.uvcSurfaceViewB, ConstraintSet.MATCH_CONSTRAINT)
            cs.constrainHeight(R.id.uvcSurfaceViewB, ConstraintSet.MATCH_CONSTRAINT)
            cs.setDimensionRatio(R.id.uvcSurfaceViewB, "4:3")

            cs.clear(R.id.pipContainerA)
            val minSize = (1 * density).toInt().coerceAtLeast(1)
            cs.connect(R.id.pipContainerA, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            cs.connect(R.id.pipContainerA, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            cs.constrainWidth(R.id.pipContainerA, minSize)
            cs.constrainHeight(R.id.pipContainerA, minSize)
            cs.setDimensionRatio(R.id.pipContainerA, null)

            cs.applyTo(binding.cardStudentCameraView)
        }
    }

    private fun setVerificationState(state: VerificationState, account: UserAccount? = null) {
        if (_binding == null) return
        currentVerificationState = state
        val ctx = context ?: return

        if (state != VerificationState.UNRECOGNIZED) {
            cancelUnrecognizedAutoReset()
        }

        when (state) {
            VerificationState.CAMERA_CONNECTING -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_face_scan)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.status_info))
                binding.tvStatusTitle.text = "Đang kết nối camera Kiosk..."
                binding.tvStatusMessage.text = "Vui lòng đợi thiết bị khởi tạo kết nối"
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
            }
            VerificationState.IDLE -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_face_scan)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.hust_red))
                binding.tvStatusTitle.text = "Chờ xác thực"
                binding.tvStatusMessage.text = "Vui lòng nhìn thẳng vào khung camera để nhận diện"
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.hust_gold))
            }
            VerificationState.DETECTING -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_face_scan)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.hust_gold))
                binding.tvStatusTitle.text = "Đã phát hiện khuôn mặt"
                binding.tvStatusMessage.text = "Vui lòng giữ nguyên vị trí trong khung hình..."
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.hust_gold))
            }
            VerificationState.CHECKING_LIVENESS -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_face_scan)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.hust_gold))
                binding.tvStatusTitle.text = "Đang kiểm tra xác thực sinh trắc học..."
                binding.tvStatusMessage.text = "Vui lòng giữ nguyên vị trí và nhìn thẳng..."
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.VISIBLE
                binding.progressVerification.progress = livenessPassStreak.coerceIn(0, REQUIRED_LIVENESS_FRAMES)
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.hust_gold))
            }
            VerificationState.LIVENESS_FAILED -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_alert)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.status_warning))
                binding.tvStatusTitle.text = "Vui lòng nhìn thẳng và giữ yên"
                binding.tvStatusMessage.text = "Hệ thống đang chuẩn bị lại cảm biến..."
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_error))
            }
            VerificationState.VERIFYING -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_face_scan)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.hust_red))
                binding.tvStatusTitle.text = "Đang xác minh danh tính..."
                binding.tvStatusMessage.text = "Vui lòng giữ nguyên khuôn mặt trong giây lát..."
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.VISIBLE
                binding.progressVerification.progress = currentStreakCount.coerceIn(1, REQUIRED_CONSECUTIVE_MATCHES)
                binding.layoutSuccessBanner.visibility = View.GONE
            }
            VerificationState.SUCCESS -> {
                mainHandler.removeCallbacks(cameraIdleTimeoutRunnable)
                binding.ivStatusIcon.setImageResource(R.drawable.ic_check_circle)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.status_success))
                binding.tvStatusTitle.text = when (account?.role) {
                    UserRole.ADMIN -> "Đăng nhập Quản trị viên"
                    UserRole.TECHNICIAN -> "Đăng nhập Kỹ thuật viên"
                    else -> "Xác thực thành công!"
                }
                binding.tvStatusMessage.text = if (account != null) "Xin chào: ${account.displayName} (${account.accountId})" else "Xác thực thành công"
                binding.btnRetryVerification.visibility = View.GONE
                binding.progressVerification.visibility = View.GONE

                if (account != null) {
                    binding.tvSuccessStudentName.text = "Xin chào: ${account.displayName}"
                    binding.tvSuccessStudentId.text = when (account.role) {
                        UserRole.STUDENT -> "MSSV: ${account.accountId} • Lớp: ${account.studentDetails?.className ?: "N/A"}"
                        UserRole.ADMIN -> "Mã: ${account.accountId} • Quản trị viên Kiosk"
                        UserRole.TECHNICIAN -> "Mã: ${account.accountId} • Kỹ thuật viên Kiosk"
                    }
                    binding.tvSuccessNextScreen.text = when (account.role) {
                        UserRole.STUDENT -> "Đang chuyển tới Cổng dịch vụ sinh viên..."
                        UserRole.ADMIN, UserRole.TECHNICIAN -> "Đang chuyển tới Bảng điều khiển quản trị..."
                    }
                }
                binding.layoutSuccessBanner.visibility = if (isTechModeVisible) View.GONE else View.VISIBLE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_success))
            }
            VerificationState.UNRECOGNIZED -> {
                binding.ivStatusIcon.setImageResource(R.drawable.ic_alert)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.status_warning))
                binding.tvStatusTitle.text = "Không nhận diện được khuôn mặt"
                binding.tvStatusMessage.text = "Vui lòng đứng thẳng trước camera hoặc liên hệ bộ phận hỗ trợ. Hệ thống tự thử lại sau giây lát."
                binding.btnRetryVerification.visibility = View.VISIBLE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_error))
                cancelUnrecognizedAutoReset()
                mainHandler.postDelayed(unrecognizedResetRunnable, UNRECOGNIZED_AUTO_RESET_MS)
            }
            VerificationState.ACCOUNT_DISABLED -> {
                mainHandler.removeCallbacks(cameraIdleTimeoutRunnable)
                binding.ivStatusIcon.setImageResource(R.drawable.ic_alert)
                binding.ivStatusIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.status_error))
                binding.tvStatusTitle.text = "Tài khoản bị vô hiệu hóa"
                binding.tvStatusMessage.text = if (account != null) "Tài khoản '${account.displayName}' (${account.accountId}) đã bị khóa" else "Tài khoản bị vô hiệu hóa"
                binding.btnRetryVerification.visibility = View.VISIBLE
                binding.progressVerification.visibility = View.GONE
                binding.layoutSuccessBanner.visibility = View.GONE
                binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_error))
            }
        }
    }

    fun refreshUsbDevices() {
        val ctx = context ?: return
        val allUsbDevices = UsbDiagnosticHelper.getConnectedUsbDevices(ctx)
        val uvcDevices = allUsbDevices.filter { it.isUvcCamera }

        val sb = StringBuilder()
        sb.append("Phát hiện ${uvcDevices.size} camera UVC (Tổng thiết bị USB: ${allUsbDevices.size}):\n")

        for ((index, devInfo) in uvcDevices.withIndex()) {
            val permText = if (devInfo.hasPermission) "✅ Đã cấp quyền" else "🔐 Chưa cấp quyền"
            val roleTag = when {
                devInfo.isIrCamera -> " [IR CAM - 0xFF90]"
                devInfo.isRgbCamera -> " [RGB CAM - 0xFF20]"
                else -> ""
            }
            sb.append(" • Cam #${index + 1}: ${devInfo.productName ?: devInfo.deviceName} [${devInfo.getFormattedVidPid()}]$roleTag - $permText\n")
        }

        activity?.runOnUiThread {
            if (_binding != null) {
                binding.tvUsbDevicesInfo.text = sb.toString().trimEnd()

                if (uvcDevices.isEmpty()) {
                    binding.tvMainStatusBadge.text = "KHÔNG CÓ CAM UVC"
                    binding.tvMainStatusBadge.setBackgroundColor(0xFF757575.toInt())
                } else {
                    binding.tvMainStatusBadge.text = "PHÁT HIỆN ${uvcDevices.size} CAM UVC"
                    binding.tvMainStatusBadge.setBackgroundColor(0xFF1565C0.toInt())
                }
            }
        }

        // --- HARDWARE BINDING THEO PID ---
        // Camera A = IR Camera (ZM-MTW172IR, PID 0xFF90)
        // Camera B = RGB Camera (ZM-MTW172C, PID 0xFF20)
        val irInfo = uvcDevices.find { it.isIrCamera }
        val rgbInfo = uvcDevices.find { it.isRgbCamera }

        if (irInfo != null || rgbInfo != null) {
            assignedDeviceA = irInfo?.device
            updateDeviceInfoA(irInfo)

            assignedDeviceB = rgbInfo?.device
            updateDeviceInfoB(rgbInfo)
        } else {
            // FALLBACK CHO MÔI TRƯỜNG DEV (khi dùng webcam ngoài hoặc camera thử nghiệm khác)
            if (uvcDevices.isNotEmpty()) {
                assignedDeviceA = uvcDevices[0].device
                updateDeviceInfoA(uvcDevices[0])
            } else {
                assignedDeviceA = null
                updateDeviceInfoA(null)
            }

            if (uvcDevices.size > 1) {
                assignedDeviceB = uvcDevices[1].device
                updateDeviceInfoB(uvcDevices[1])
            } else {
                assignedDeviceB = null
                updateDeviceInfoB(null)
            }
        }
        checkAndAutoRequestUsbPermissions()
    }

    private fun checkAndAutoRequestUsbPermissions() {
        if (isRequestingUsbPermission) return
        val client = mMultiCameraClient ?: return
        val ctx = context ?: return

        // Đảm bảo assignedDeviceA/B được gán nếu có thiết bị cắm
        if (assignedDeviceA == null || assignedDeviceB == null) {
            val connected = UsbDiagnosticHelper.getConnectedUsbDevices(ctx)
            if (assignedDeviceA == null) {
                assignedDeviceA = connected.find { it.isIrCamera }?.device
            }
            if (assignedDeviceB == null) {
                assignedDeviceB = connected.find { it.isRgbCamera }?.device
            }
        }

        // Ưu tiên xin quyền Camera B (RGB) trước
        val devB = assignedDeviceB
        if (devB != null && client.hasPermission(devB) != true) {
            isRequestingUsbPermission = true
            appendLog("🔐 [AUTO PERM] Tự động xin quyền USB cho Camera B (${getVidPidString(devB)})...")
            client.requestPermission(devB)
            return
        }

        // Sau đó xin quyền Camera A (IR)
        val devA = assignedDeviceA
        if (devA != null && client.hasPermission(devA) != true) {
            isRequestingUsbPermission = true
            appendLog("🔐 [AUTO PERM] Tự động xin quyền USB cho Camera A (${getVidPidString(devA)})...")
            client.requestPermission(devA)
            return
        }
    }

    private fun updateDeviceInfoA(info: UsbDeviceInfo?) {
        if (info == null) {
            binding.tvDeviceInfoA.text = "Thiết bị: Chưa kết nối"
            binding.tvStatusBadgeA.text = "CHƯA PHÁT HIỆN"
            binding.tvStatusBadgeA.setBackgroundColor(0xFF555555.toInt())
            binding.tvOverlayA.text = "Chưa cắm Cam A (IR)"
            binding.tvOverlayA.visibility = View.VISIBLE
        } else {
            val typeLabel = if (info.isIrCamera) " [IR]" else ""
            binding.tvDeviceInfoA.text = "${info.productName ?: info.deviceName} (${info.getFormattedVidPid()})$typeLabel"
            if (!info.hasPermission) {
                binding.tvStatusBadgeA.text = "CẦN QUYỀN USB"
                binding.tvStatusBadgeA.setBackgroundColor(0xFFE65100.toInt())
                binding.tvOverlayA.text = "Đang xin quyền truy cập USB..."
                binding.tvOverlayA.visibility = View.VISIBLE
            } else if (mCameraA?.isCameraOpened() != true) {
                binding.tvStatusBadgeA.text = "SẴN SÀNG"
                binding.tvStatusBadgeA.setBackgroundColor(0xFF1565C0.toInt())
                binding.tvOverlayA.text = "Camera IR sẵn sàng. Đang kết nối luồng video..."
                binding.tvOverlayA.visibility = View.VISIBLE
                // Tự động kết nối Camera A (IR) nếu đã có quyền
                connectCameraA()
            }
        }
    }

    private fun updateDeviceInfoB(info: UsbDeviceInfo?) {
        if (info == null) {
            binding.tvDeviceInfoB.text = "Thiết bị: Chưa kết nối"
            binding.tvStatusBadgeB.text = "CHƯA PHÁT HIỆN"
            binding.tvStatusBadgeB.setBackgroundColor(0xFF555555.toInt())
            binding.tvOverlayB.text = "Vui lòng cắm Camera UVC RGB"
            binding.tvOverlayB.visibility = View.VISIBLE
            setVerificationState(VerificationState.CAMERA_CONNECTING)
        } else {
            val typeLabel = if (info.isRgbCamera) " [RGB]" else ""
            binding.tvDeviceInfoB.text = "${info.productName ?: info.deviceName} (${info.getFormattedVidPid()})$typeLabel"
            if (!info.hasPermission) {
                binding.tvStatusBadgeB.text = "CẦN QUYỀN USB"
                binding.tvStatusBadgeB.setBackgroundColor(0xFFE65100.toInt())
                binding.tvOverlayB.text = "Đang xin quyền truy cập USB Camera..."
                binding.tvOverlayB.visibility = View.VISIBLE
                setVerificationState(VerificationState.CAMERA_CONNECTING)
            } else if (mCameraB?.isCameraOpened() != true) {
                binding.tvStatusBadgeB.text = "SẴN SÀNG"
                binding.tvStatusBadgeB.setBackgroundColor(0xFF1565C0.toInt())
                binding.tvOverlayB.text = "Camera sẵn sàng. Đang kết nối luồng video..."
                binding.tvOverlayB.visibility = View.VISIBLE
                // Tự động kết nối Camera B nếu đã có quyền
                connectCameraB()
            }
        }
    }

    private fun connectCameraA() {
        var device = assignedDeviceA
        if (device == null) {
            val ctx = context ?: return
            val connectedDevs = UsbDiagnosticHelper.getConnectedUsbDevices(ctx)
            val irInfo = connectedDevs.find { it.isIrCamera } ?: connectedDevs.firstOrNull { it.isUvcCamera }
            device = irInfo?.device
            assignedDeviceA = device
        }

        if (device == null) {
            Toast.makeText(context, "Chưa tìm thấy thiết bị Camera A!", Toast.LENGTH_SHORT).show()
            appendLog("⚠️ Camera A: Không tìm thấy thiết bị USB.")
            return
        }

        val hasPerm = mMultiCameraClient?.hasPermission(device) == true
        if (!hasPerm) {
            appendLog("🔐 Đang xin quyền USB cho Camera A (${getVidPidString(device)})...")
            isRequestingUsbPermission = true
            mMultiCameraClient?.requestPermission(device)
            return
        }

        appendLog("▶️ Bắt đầu mở luồng video Camera A...")
        mMultiCameraClient?.requestPermission(device)
    }

    private fun connectCameraB() {
        var device = assignedDeviceB
        if (device == null) {
            val ctx = context ?: return
            val connectedDevs = UsbDiagnosticHelper.getConnectedUsbDevices(ctx)
            val rgbInfo = connectedDevs.find { it.isRgbCamera } ?: connectedDevs.filter { it.isUvcCamera }.getOrNull(1)
            device = rgbInfo?.device
            assignedDeviceB = device
        }

        if (device == null) {
            Toast.makeText(context, "Chưa tìm thấy thiết bị Camera B!", Toast.LENGTH_SHORT).show()
            appendLog("⚠️ Camera B: Không tìm thấy thiết bị USB.")
            return
        }

        val hasPerm = mMultiCameraClient?.hasPermission(device) == true
        if (!hasPerm) {
            appendLog("🔐 Đang xin quyền USB cho Camera B (${getVidPidString(device)})...")
            isRequestingUsbPermission = true
            mMultiCameraClient?.requestPermission(device)
            return
        }

        appendLog("▶️ Bắt đầu mở luồng video Camera B...")
        mMultiCameraClient?.requestPermission(device)
    }

    private fun onDeviceConnected(device: UsbDevice, ctrlBlock: USBMonitor.UsbControlBlock) {
        when {
            UsbDiagnosticHelper.isIrCamera(device) -> {
                assignedDeviceA = device
                openCameraPanelA(device, ctrlBlock)
            }
            UsbDiagnosticHelper.isRgbCamera(device) -> {
                assignedDeviceB = device
                openCameraPanelB(device, ctrlBlock)
            }
            assignedDeviceA?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceA, device) -> {
                openCameraPanelA(device, ctrlBlock)
            }
            assignedDeviceB?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceB, device) -> {
                openCameraPanelB(device, ctrlBlock)
            }
            else -> {
                if (assignedDeviceA == null) {
                    assignedDeviceA = device
                    openCameraPanelA(device, ctrlBlock)
                } else if (assignedDeviceB == null) {
                    assignedDeviceB = device
                    openCameraPanelB(device, ctrlBlock)
                }
            }
        }
    }

    private fun updatePreviewAspectRatio(surfaceView: View, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val params = surfaceView.layoutParams as? ConstraintLayout.LayoutParams ?: return
        val ratio = "$width:$height"
        if (params.dimensionRatio != ratio) {
            params.dimensionRatio = ratio
            surfaceView.layoutParams = params
        }
    }

    private fun openCameraPanelA(device: UsbDevice, ctrlBlock: USBMonitor.UsbControlBlock) {
        if (mCameraA?.isCameraOpened() == true) {
            appendLog("ℹ️ Camera A đã mở luồng streaming, bỏ qua khởi tạo lại.")
            return
        }
        closeCameraA()

        val ctx = context ?: return
        appendLog("🎥 Khởi tạo Camera A: ${device.productName ?: device.deviceName}")

        val camera = MultiCameraClient.Camera(ctx, device)
        camera.setUsbControlBlock(ctrlBlock)
        camera.setCameraStateCallBack(object : ICameraStateCallBack {
            override fun onCameraState(
                self: MultiCameraClient.Camera,
                code: ICameraStateCallBack.State,
                msg: String?
            ) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    when (code) {
                        ICameraStateCallBack.State.OPENED -> {
                            appendLog("🟢 Camera A: Đã mở luồng video thành công!")
                            self.getPreviewSize()?.let { size ->
                                updatePreviewAspectRatio(binding.uvcSurfaceViewA, size.width, size.height)
                                latestIrWidth = size.width
                                latestIrHeight = size.height
                            }
                            binding.tvStatusBadgeA.text = "STREAMING"
                            binding.tvStatusBadgeA.setBackgroundColor(0xFF2E7D32.toInt())
                            binding.tvOverlayA.visibility = View.GONE
                        }
                        ICameraStateCallBack.State.CLOSED -> {
                            appendLog("🔴 Camera A: Đã đóng.")
                            binding.tvStatusBadgeA.text = "ĐÃ ĐÓNG"
                            binding.tvStatusBadgeA.setBackgroundColor(0xFF757575.toInt())
                            binding.tvOverlayA.text = "Camera A đã đóng"
                            binding.tvOverlayA.visibility = View.VISIBLE
                        }
                        ICameraStateCallBack.State.ERROR -> {
                            appendLog("❌ Camera A Lỗi: ${msg ?: "Không xác định"}")
                            binding.tvStatusBadgeA.text = "LỖI"
                            binding.tvStatusBadgeA.setBackgroundColor(0xFFB71C1C.toInt())
                            binding.tvOverlayA.text = "Lỗi Cam A: ${msg ?: "Lỗi"}"
                            binding.tvOverlayA.visibility = View.VISIBLE
                        }
                    }
                }
            }
        })

        camera.addPreviewDataCallBack(object : IPreviewDataCallBack {
            override fun onPreviewData(data: ByteArray?, format: IPreviewDataCallBack.DataFormat) {
                frameCountA++
                if (data != null) {
                    latestIrFrameBytes = data.clone()
                    latestIrTimestamp = SystemClock.elapsedRealtime()
                }
            }
        })

        val req = CameraRequest.Builder()
            .setPreviewWidth(640)
            .setPreviewHeight(480)
            .create()

        camera.openCamera(binding.uvcSurfaceViewA, req)
        mCameraA = camera
    }

    private fun openCameraPanelB(device: UsbDevice, ctrlBlock: USBMonitor.UsbControlBlock) {
        if (mCameraB?.isCameraOpened() == true) {
            appendLog("ℹ️ Camera B đã mở luồng streaming, bỏ qua khởi tạo lại.")
            return
        }
        closeCameraB()

        val ctx = context ?: return
        appendLog("🎥 Khởi tạo Camera B (RGB): ${device.productName ?: device.deviceName}")

        val camera = MultiCameraClient.Camera(ctx, device)
        camera.setUsbControlBlock(ctrlBlock)
        camera.setCameraStateCallBack(object : ICameraStateCallBack {
            override fun onCameraState(
                self: MultiCameraClient.Camera,
                code: ICameraStateCallBack.State,
                msg: String?
            ) {
                activity?.runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    when (code) {
                        ICameraStateCallBack.State.OPENED -> {
                            appendLog("🟢 Camera B (RGB): Đã mở luồng video thành công!")
                            self.getPreviewSize()?.let { size ->
                                updatePreviewAspectRatio(binding.uvcSurfaceViewB, size.width, size.height)
                            }
                            binding.tvStatusBadgeB.text = "STREAMING"
                            binding.tvStatusBadgeB.setBackgroundColor(0xFF2E7D32.toInt())
                            binding.tvOverlayB.visibility = View.GONE
                            binding.tvFaceStatusB.text = "👤 ML Kit: Đang quét khuôn mặt..."
                            setVerificationState(VerificationState.IDLE)
                        }
                        ICameraStateCallBack.State.CLOSED -> {
                            appendLog("🔴 Camera B: Đã đóng.")
                            binding.tvStatusBadgeB.text = "ĐÃ ĐÓNG"
                            binding.tvStatusBadgeB.setBackgroundColor(0xFF757575.toInt())
                            binding.tvOverlayB.text = "Camera B đã đóng"
                            binding.tvOverlayB.visibility = View.VISIBLE
                            binding.faceOverlayB.clear()
                            binding.tvFaceStatusB.text = "👤 ML Kit: Camera B đã đóng"
                            if (!isShowingDisabledAccountDialog) {
                                setVerificationState(VerificationState.CAMERA_CONNECTING)
                            }
                        }
                        ICameraStateCallBack.State.ERROR -> {
                            appendLog("❌ Camera B Lỗi: ${msg ?: "Không xác định"}")
                            binding.tvStatusBadgeB.text = "LỖI"
                            binding.tvStatusBadgeB.setBackgroundColor(0xFFB71C1C.toInt())
                            binding.tvOverlayB.text = "Lỗi Camera B: ${msg ?: "Không mở được stream"}"
                            binding.tvOverlayB.visibility = View.VISIBLE
                            binding.faceOverlayB.clear()
                            binding.tvFaceStatusB.text = "⚠️ ML Kit: Tạm dừng do lỗi Camera B"
                            if (!isShowingDisabledAccountDialog) {
                                setVerificationState(VerificationState.CAMERA_CONNECTING)
                            }
                        }
                    }
                }
            }
        })

        camera.addPreviewDataCallBack(object : IPreviewDataCallBack {
            override fun onPreviewData(data: ByteArray?, format: IPreviewDataCallBack.DataFormat) {
                frameCountB++
                if (data != null) {
                    processFaceDetectionFrame(data)
                }
            }
        })

        val req = CameraRequest.Builder()
            .setPreviewWidth(640)
            .setPreviewHeight(480)
            .create()

        camera.openCamera(binding.uvcSurfaceViewB, req)
        mCameraB = camera
    }

    private fun processFaceDetectionFrame(nv21Data: ByteArray) {
        val detector = faceDetector ?: return
        if (isProcessingFaceFrame.get() || isNavigatingToProfile || isShowingDisabledAccountDialog) {
            return
        }

        val previewSize = mCameraB?.getPreviewSize()
        val width = previewSize?.width ?: 640
        val height = previewSize?.height ?: 480

        if (width <= 0 || height <= 0) return

        isProcessingFaceFrame.set(true)

        try {
            val frameBytes = nv21Data.clone()
            val inputImage = InputImage.fromByteArray(
                frameBytes,
                width,
                height,
                0,
                InputImage.IMAGE_FORMAT_NV21
            )

            detector.process(inputImage)
                .addOnSuccessListener { faces ->
                    faceDetectCount++
                    activity?.runOnUiThread {
                        if (_binding != null && !isShowingDisabledAccountDialog) {
                            if (faces.isEmpty()) {
                                latestDetectedBox = null
                                latestNv21Bytes = null
                                latestIrMetrics = null
                                resetVerificationStreak()
                                resetLivenessStreak()
                                clearEnrollmentSamples("Mất khuôn mặt")
                                binding.faceOverlayB.clear()
                                binding.faceOverlayA.clear()
                                binding.tvIrTelemetryA.text = "IR Quang phổ: Chờ phát hiện mặt..."
                                binding.tvFaceStatusB.text = "👤 ML Kit: Không có khuôn mặt (0 face) | Detect FPS: $faceDetectFps"

                                if (currentVerificationState == VerificationState.DETECTING ||
                                    currentVerificationState == VerificationState.CHECKING_LIVENESS ||
                                    currentVerificationState == VerificationState.VERIFYING) {
                                    setVerificationState(VerificationState.IDLE)
                                }
                            } else {
                                // User is actively present in front of camera: refresh idle timers
                                resetCameraIdleTimer()
                                if (KioskSessionManager.isSessionActive && currentUiMode != CameraUiMode.STUDENT_VERIFICATION) {
                                    KioskSessionManager.touchInactivity()
                                }
                                // Select primary face (largest area and closest to screen center)
                                val face = if (faces.size > 1) {
                                    faces.maxByOrNull { f ->
                                        val b = f.boundingBox
                                        val area = b.width().coerceAtLeast(1) * b.height().coerceAtLeast(1)
                                        val cx = b.exactCenterX()
                                        val cy = b.exactCenterY()
                                        val dx = cx - width / 2f
                                        val dy = cy - height / 2f
                                        val distSq = dx * dx + dy * dy
                                        area / (1.0f + distSq * 0.001f)
                                    } ?: faces[0]
                                } else {
                                    faces[0]
                                }

                                val box = face.boundingBox
                                val trackId = face.trackingId
                                latestDetectedBox = box
                                latestNv21Bytes = frameBytes
                                latestFrameWidth = width
                                latestFrameHeight = height

                                binding.faceOverlayB.setFaces(listOf(face), width, height)

                                // Hiệu chuẩn và phân tích quang phổ IR (Giai đoạn 2)
                                val rgbTimestamp = SystemClock.elapsedRealtime()
                                val irBytes = latestIrFrameBytes
                                val irW = latestIrWidth
                                val irH = latestIrHeight
                                val deltaTimestamp = Math.abs(rgbTimestamp - latestIrTimestamp)
                                val irBox = ParallaxMapper.mapRgbToIr(box, width, height, irW, irH)

                                binding.faceOverlayA.setCustomRects(listOf(irBox), irW, irH)

                                // Khóa định danh khuôn mặt bằng ML Kit Tracking ID (Giai đoạn 4)
                                if (trackId == null || trackId != currentTrackingId) {
                                    if (currentTrackingId != null || enrollmentSamples.isNotEmpty()) {
                                        appendLog("👤 Đổi/mất track khuôn mặt: #${currentTrackingId ?: "NONE"} -> #${trackId ?: "NONE"} (Reset Liveness & Mẫu đăng ký)")
                                    }
                                    currentTrackingId = trackId
                                    isLivenessVerified = false
                                    livenessPassStreak = 0
                                    resetVerificationStreak()
                                    clearEnrollmentSamples()
                                }

                                // Quality checks: face size, head pose angles, and boundary clipping
                                val isSizeOk = box.width() >= MIN_FACE_PIXEL_SIZE && box.height() >= MIN_FACE_PIXEL_SIZE
                                val yaw = face.headEulerAngleY
                                val pitch = face.headEulerAngleX
                                val roll = face.headEulerAngleZ
                                val isPoseOk = Math.abs(yaw) <= MAX_HEAD_POSE_DEGREE &&
                                        Math.abs(pitch) <= MAX_HEAD_POSE_DEGREE &&
                                        Math.abs(roll) <= MAX_HEAD_POSE_DEGREE
                                val isNotClipped = box.left >= 4 && box.top >= 4 && box.right <= width - 4 && box.bottom <= height - 4

                                val isQualityOk = isSizeOk && isPoseOk && isNotClipped

                                if (!isQualityOk) {
                                    resetVerificationStreak()
                                    resetLivenessStreak()
                                    clearEnrollmentSamples("Khuôn mặt chưa đạt chuẩn chất lượng")
                                    if (currentVerificationState == VerificationState.CHECKING_LIVENESS ||
                                        currentVerificationState == VerificationState.VERIFYING) {
                                        setVerificationState(VerificationState.DETECTING)
                                    }
                                    if (!isSizeOk) {
                                        binding.tvFaceStatusB.text = "👤 Vui lòng lại gần camera hơn (Mặt: ${box.width()}px < ${MIN_FACE_PIXEL_SIZE}px)"
                                        binding.tvStatusTitle.text = "Di chuyển lại gần hơn"
                                        binding.tvStatusMessage.text = "Vui lòng đứng gần camera hơn để hệ thống nhận diện rõ khuôn mặt"
                                    } else if (!isPoseOk) {
                                        binding.tvFaceStatusB.text = "👤 Vui lòng nhìn thẳng camera (Yaw:${yaw.toInt()}°, Pitch:${pitch.toInt()}°)"
                                        binding.tvStatusTitle.text = "Vui lòng nhìn thẳng"
                                        binding.tvStatusMessage.text = "Giữ đầu thẳng và nhìn trực diện vào khung camera"
                                    } else {
                                        binding.tvFaceStatusB.text = "👤 Vui lòng đưa khuôn mặt vào giữa khung hình"
                                        binding.tvStatusTitle.text = "Điều chỉnh vị trí khuôn mặt"
                                        binding.tvStatusMessage.text = "Đưa toàn bộ khuôn mặt vào giữa khung hướng dẫn"
                                    }
                                    if (currentUiMode == CameraUiMode.ENROLLMENT && pendingRegistrationAccount != null) {
                                        binding.tvEnrollmentProgressText.text = binding.tvStatusTitle.text.toString() + " — " + binding.tvStatusMessage.text.toString()
                                    }
                                } else {
                                    binding.tvFaceStatusB.text = "👤 ML Kit: Khung hình đạt chuẩn | Detect FPS: $faceDetectFps"

                                    val ctx = context
                                    val now = SystemClock.elapsedRealtime()

                                    val bypassLivenessForFrTest = isFrTestLivenessBypassActive()

                                    // 1. Kiểm tra Cooldown bảo vệ sau khi bị từ chối (bỏ qua khi đang test FR trong Tech Mode debug)
                                    if (!bypassLivenessForFrTest && now < livenessCooldownUntilMs) {
                                        val remainingSec = Math.ceil((livenessCooldownUntilMs - now) / 1000.0).toInt().coerceAtLeast(1)
                                        setVerificationState(VerificationState.LIVENESS_FAILED)
                                        binding.tvStatusTitle.text = "Vui lòng nhìn thẳng và giữ yên"
                                        binding.tvStatusMessage.text = "Hệ thống đang chuẩn bị lại cảm biến (${remainingSec}s)..."
                                        binding.tvFaceStatusB.text = "⏳ Cooldown an ninh: Chờ ${remainingSec}s trước khi quét tiếp"
                                        if (ctx != null) {
                                            binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_warning))
                                        }
                                        return@runOnUiThread
                                    }

                                    // 2. Cổng Anti-Spoofing & Liveness (Temporal Voting 3 khung hình liên tiếp ở tốc độ 4-5 fps)
                                    if (bypassLivenessForFrTest) {
                                        isLivenessVerified = true
                                        binding.tvIrTelemetryA.text = "🧪 [FR_TEST] Bỏ qua Liveness (chỉ kiểm thử FaceNet)"
                                    } else if (!isLivenessVerified) {
                                        if (now - lastLivenessSampleTimestamp >= LIVENESS_SAMPLE_INTERVAL_MS) {
                                            lastLivenessSampleTimestamp = now
                                            setVerificationState(VerificationState.CHECKING_LIVENESS)
                                            binding.tvStatusTitle.text = "Kiểm tra độ sống khuôn mặt..."
                                            binding.tvStatusMessage.text = "Vui lòng giữ nguyên khuôn mặt (${livenessPassStreak + 1}/$REQUIRED_LIVENESS_FRAMES)..."

                                            val fas = antiSpoofingEngine
                                            if (fas != null && fas.isModelReady()) {
                                                val liveness = fas.classifyLiveness(
                                                    rgbNv21 = frameBytes,
                                                    rgbWidth = width,
                                                    rgbHeight = height,
                                                    rgbFaceBox = box,
                                                    irNv21 = irBytes,
                                                    irWidth = irW,
                                                    irHeight = irH,
                                                    irFaceBox = irBox,
                                                    deltaTimestampMs = deltaTimestamp
                                                )
                                                latestLivenessResult = liveness
                                                binding.tvIrTelemetryA.text = liveness.toDiagnosticString()
                                                binding.faceOverlayA.setHighlightColor(if (liveness.irPass) 0xFF4CAF50.toInt() else 0xFFFF5252.toInt())

                                                // Ghi nhận dữ liệu thực nghiệm Benchmark (Stage 5)
                                                val logger = benchmarkLogger
                                                if (logger != null && logger.isRecording) {
                                                    logger.recordSample(liveness, trackId ?: -1)
                                                    updateBenchmarkUI()
                                                }

                                                if (liveness.isLive) {
                                                    livenessPassStreak++
                                                    if (_binding != null) {
                                                        binding.progressVerification.progress = livenessPassStreak.coerceIn(0, REQUIRED_LIVENESS_FRAMES)
                                                    }
                                                    if (ctx != null) {
                                                        binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.hust_gold))
                                                    }
                                                    appendLog("🛡️ [LIVENESS] Khung $livenessPassStreak/$REQUIRED_LIVENESS_FRAMES ĐẠT: Real=${(liveness.realScore * 100).toInt()}%, IR=${if (liveness.irPass) "PASS" else "FAIL"}")

                                                    if (livenessPassStreak >= REQUIRED_LIVENESS_FRAMES) {
                                                        isLivenessVerified = true
                                                        consecutiveSpoofFailures = 0
                                                        appendLog("✅ [LIVENESS] Xác nhận người thật thành công sau $livenessPassStreak khung hình! (Track #${trackId ?: "N/A"})")
                                                    } else {
                                                        return@runOnUiThread
                                                    }
                                                } else {
                                                    // Không vượt qua liveness
                                                    livenessPassStreak = 0
                                                    isLivenessVerified = false
                                                    consecutiveSpoofFailures++
                                                    val cooldownMs = when (consecutiveSpoofFailures) {
                                                        1 -> 2500L
                                                        2 -> 5000L
                                                        else -> 15000L
                                                    }
                                                    livenessCooldownUntilMs = now + cooldownMs
                                                    appendLog("❌ [SPOOF_REJECTED] Lần $consecutiveSpoofFailures: ${liveness.rejectionReason} -> Cooldown ${cooldownMs / 1000}s (Track #${trackId ?: "N/A"})")

                                                    setVerificationState(VerificationState.LIVENESS_FAILED)
                                                    binding.tvStatusTitle.text = "Vui lòng nhìn thẳng và giữ yên"
                                                    binding.tvStatusMessage.text = "Hệ thống đang chuẩn bị lại (${cooldownMs / 1000}s)..."
                                                    if (ctx != null) {
                                                        binding.faceOverlayB.setHighlightColor(ContextCompat.getColor(ctx, R.color.status_error))
                                                    }
                                                    return@runOnUiThread
                                                }
                                            } else {
                                                // Engine chưa sẵn sàng
                                                isLivenessVerified = true
                                            }
                                        } else {
                                            // Đang chờ khoảng cách lấy mẫu
                                            return@runOnUiThread
                                        }
                                    }

                                    // 3. Multi-Sample Enrollment Handler (Phase 5) - Chỉ thực thi khi ĐÃ xác minh liveness!
                                    val enrollAcc = pendingRegistrationAccount
                                    if (enrollAcc != null) {
                                        val model = faceNetModel
                                        if (model != null && model.isModelReady()) {
                                            val cropped = NV21ToBitmapConverter.cropFaceBitmap(frameBytes, width, height, box)
                                            if (cropped != null) {
                                                val emb = model.extractEmbedding(cropped)
                                                cropped.recycle()
                                                if (emb.size == FaceNetModel.EMBEDDING_SIZE && !emb.any { it.isNaN() } && emb.any { it != 0f }) {
                                                    enrollmentSamples.add(emb)
                                                    val count = enrollmentSamples.size
                                                    appendLog("📸 [ĐĂNG KÝ] Đã chụp mẫu $count/$REQUIRED_ENROLLMENT_SAMPLES cho ${enrollAcc.displayName}")
                                                    binding.tvFaceStatusB.text = "📸 Đang quét mẫu: $count/$REQUIRED_ENROLLMENT_SAMPLES..."
                                                    binding.progressEnrollment.progress = count.coerceIn(0, REQUIRED_ENROLLMENT_SAMPLES)
                                                    binding.tvEnrollmentProgressText.text = "Đang thu thập mẫu khuôn mặt: $count/$REQUIRED_ENROLLMENT_SAMPLES..."

                                                    if (count >= REQUIRED_ENROLLMENT_SAMPLES) {
                                                        cancelEnrollmentTimeout()
                                                        val finalEmbedding = UserFaceRepository.computeNormalizedAverageEmbedding(enrollmentSamples)
                                                        pendingRegistrationAccount = null
                                                        enrollmentSamples.clear()
                                                        binding.tvEnrollmentProgressText.text = "Đã thu thập đủ $REQUIRED_ENROLLMENT_SAMPLES/$REQUIRED_ENROLLMENT_SAMPLES mẫu — Đang lưu..."
                                                        val currentCtx = context
                                                        if (currentCtx != null) {
                                                            completeAccountRegistration(currentCtx, enrollAcc, finalEmbedding)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        return@runOnUiThread
                                    }

                                    // 4. Face Recognition Verification Handler - Chỉ thực thi khi ĐÃ xác minh liveness!
                                    if (currentVerificationState != VerificationState.SUCCESS && !isNavigatingToProfile && currentVerificationState != VerificationState.VERIFYING) {
                                        setVerificationState(VerificationState.DETECTING)
                                    }

                                    if (isAutoVerificationEnabled && ctx != null && UserFaceRepository.getUserCount(ctx) > 0 && !isNavigatingToProfile && currentVerificationState != VerificationState.UNRECOGNIZED) {
                                        performFaceVerification(frameBytes, width, height, face.boundingBox)
                                    }
                                }
                            }
                        }
                    }
                }
                .addOnFailureListener { e ->
                    activity?.runOnUiThread {
                        if (_binding != null) {
                            binding.tvFaceStatusB.text = "⚠️ ML Kit Lỗi: ${e.message}"
                        }
                    }
                }
                .addOnCompleteListener {
                    isProcessingFaceFrame.set(false)
                }
        } catch (_: Exception) {
            isProcessingFaceFrame.set(false)
        }
    }

    private fun showStudentPickerRegistrationDialog() {
        if (currentUiMode == CameraUiMode.TECH_DIAGNOSTICS) {
            val box = latestDetectedBox
            val nv21 = latestNv21Bytes
            if (box == null || nv21 == null) {
                Toast.makeText(context, "Vui lòng đứng trước Camera B để nhận diện khuôn mặt!", Toast.LENGTH_SHORT).show()
                appendLog("⚠️ Đăng ký thất bại: Không tìm thấy khuôn mặt trong khung hình.")
                return
            }
        }

        val ctx = context ?: return
        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_student_picker, null)

        val etSearch = dialogView.findViewById<EditText>(R.id.etSearchStudent)
        val containerList = dialogView.findViewById<LinearLayout>(R.id.containerStudentList)
        val cardDetails = dialogView.findViewById<LinearLayout>(R.id.cardSelectedStudentDetails)
        val tvId = dialogView.findViewById<TextView>(R.id.tvSelectedStudentId)
        val tvName = dialogView.findViewById<TextView>(R.id.tvSelectedStudentName)
        val tvClass = dialogView.findViewById<TextView>(R.id.tvSelectedStudentClass)
        val tvEmail = dialogView.findViewById<TextView>(R.id.tvSelectedStudentEmail)

        var selectedAccount: UserAccount? = null

        fun renderAccountList(accounts: List<UserAccount>) {
            containerList.removeAllViews()
            if (accounts.isEmpty()) {
                val emptyTv = TextView(ctx).apply {
                    text = "Không tìm thấy tài khoản nào khớp từ khóa"
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    setPadding(16, 16, 16, 16)
                    textSize = 12f
                }
                containerList.addView(emptyTv)
                return
            }

            for (acc in accounts) {
                val registeredFace = UserFaceRepository.findUserByStudentId(acc.accountId)
                val isReg = registeredFace != null
                val isSelected = selectedAccount?.accountId == acc.accountId

                val itemView = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(16, 14, 16, 14)
                    setBackgroundColor(
                        if (isSelected) ContextCompat.getColor(ctx, R.color.hust_red_soft_bg)
                        else Color.TRANSPARENT
                    )

                    val titleTv = TextView(ctx).apply {
                        text = "${acc.getRoleBadgeText()} ${acc.accountId} - ${acc.displayName} ${if (isReg) "✅ (Đã đăng ký)" else ""}"
                        setTextColor(
                            if (isReg) ContextCompat.getColor(ctx, R.color.status_success)
                            else ContextCompat.getColor(ctx, R.color.text_primary)
                        )
                        textSize = 13f
                        paint.isFakeBoldText = true
                    }

                    val subTv = TextView(ctx).apply {
                        text = if (acc.isStudent()) "Lớp: ${acc.studentDetails?.className} | Khoa: ${acc.studentDetails?.faculty}" else "Vai trò: ${acc.role.displayName} • Trạng thái: ${acc.status.description}"
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                        textSize = 11f
                    }

                    addView(titleTv)
                    addView(subTv)

                    setOnClickListener {
                        KioskSessionManager.touchInactivity()
                        selectedAccount = acc
                        renderAccountList(accounts)

                        cardDetails.visibility = View.VISIBLE
                        tvId.text = "Mã TK: ${acc.accountId} [${acc.getRoleBadgeText()}] ${if (isReg) "(Đã nạp khuôn mặt)" else ""}"
                        tvName.text = "Họ tên: ${acc.displayName}"
                        tvClass.text = if (acc.isStudent()) "Lớp: ${acc.studentDetails?.className} | Khoa: ${acc.studentDetails?.faculty}" else "Vai trò: ${acc.role.displayName} • Trạng thái: ${acc.status.description}"
                        tvEmail.text = "Email: ${acc.email ?: "N/A"}"
                    }
                }
                containerList.addView(itemView)
            }
        }

        renderAccountList(AccountRepository.getAllAccounts())

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                KioskSessionManager.touchInactivity()
                val query = s?.toString() ?: ""
                renderAccountList(AccountRepository.searchAccounts(query))
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val btnCancel = dialogView.findViewById<Button>(R.id.btnCancelStudentPicker)
        val btnConfirm = dialogView.findViewById<Button>(R.id.btnConfirmStudentPicker)

        val dialog = AlertDialog.Builder(ctx)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        btnCancel.setOnClickListener {
            KioskSessionManager.touchInactivity()
            dialog.dismiss()
        }

        btnConfirm.setOnClickListener {
            KioskSessionManager.touchInactivity()
            val acc = selectedAccount
            if (acc != null) {
                dialog.dismiss()
                startMultiSampleEnrollment(ctx, acc)
            } else {
                Toast.makeText(ctx, "Vui lòng chọn một tài khoản từ danh sách!", Toast.LENGTH_SHORT).show()
            }
        }

        dialog.show()
    }

    private fun startMultiSampleEnrollment(ctx: Context, account: UserAccount) {
        val model = faceNetModel
        if (model == null || !model.isModelReady()) {
            Toast.makeText(ctx, "Hệ thống nhận diện chưa sẵn sàng!", Toast.LENGTH_SHORT).show()
            appendLog("❌ [ĐĂNG KÝ] Không thể đăng ký: Model FaceNet chưa sẵn sàng")
            return
        }

        cancelEnrollmentTimeout()
        pendingRegistrationAccount = account
        enrollmentSamples.clear()
        if (_binding != null) {
            binding.tvEnrollAccountTitle.text = "${account.displayName} (${account.accountId})"
            binding.tvEnrollAccountSubtitle.text = if (account.isStudent()) {
                "Lớp: ${account.studentDetails?.className ?: "N/A"} • Khoa: ${account.studentDetails?.faculty ?: "N/A"}"
            } else {
                "Vai trò: ${account.role.displayName}"
            }
            binding.progressEnrollment.progress = 0
            binding.tvEnrollmentProgressText.text = "Vui lòng nhìn thẳng vào camera để thu thập 0/$REQUIRED_ENROLLMENT_SAMPLES mẫu..."
        }
        appendLog("📸 [ĐĂNG KÝ] Bắt đầu quét $REQUIRED_ENROLLMENT_SAMPLES mẫu khuôn mặt chuẩn cho: ${account.displayName} (${account.accountId}). Vui lòng nhìn thẳng camera...")
        Toast.makeText(ctx, "Vui lòng nhìn thẳng camera để quét $REQUIRED_ENROLLMENT_SAMPLES mẫu...", Toast.LENGTH_SHORT).show()

        val timeoutRunnable = Runnable {
            if (pendingRegistrationAccount?.accountId == account.accountId) {
                val collectedCount = enrollmentSamples.size
                if (collectedCount > 0) {
                    val finalEmbedding = UserFaceRepository.computeNormalizedAverageEmbedding(enrollmentSamples)
                    val targetAcc = pendingRegistrationAccount!!
                    pendingRegistrationAccount = null
                    enrollmentSamples.clear()
                    appendLog("⚠️ [ĐĂNG KÝ] Hết thời gian chờ: Tự động hoàn tất với $collectedCount mẫu đã thu thập.")
                    completeAccountRegistration(ctx, targetAcc, finalEmbedding)
                } else {
                    pendingRegistrationAccount = null
                    enrollmentSamples.clear()
                    if (_binding != null) {
                        binding.progressEnrollment.progress = 0
                        binding.tvEnrollmentProgressText.text = "Chưa thu được mẫu đạt chuẩn. Vui lòng nhấn chọn lại tài khoản để thử lại."
                    }
                    appendLog("❌ [ĐĂNG KÝ] Hết thời gian: Không thu nhận được mẫu khuôn mặt đạt chuẩn.")
                    Toast.makeText(ctx, "Hủy đăng ký: Khuôn mặt chưa đạt chuẩn", Toast.LENGTH_SHORT).show()
                }
            }
        }
        enrollmentTimeoutRunnable = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, ENROLLMENT_TIMEOUT_MS)
    }

    private fun completeAccountRegistration(
        ctx: Context,
        account: UserAccount,
        embedding: FloatArray
    ) {
        // 1. Check duplicate Student ID / Account ID
        val existingFace = UserFaceRepository.findUserByStudentId(account.accountId)
        if (existingFace != null) {
            AlertDialog.Builder(ctx)
                .setTitle("⚠️ Tài Khoản Đã Đăng Ký Khuôn Mặt")
                .setMessage("Tài khoản ${account.displayName} (${account.accountId}) đã có dữ liệu khuôn mặt!\nBạn có muốn CẬP NHẬT LẠI khuôn mặt mới không?")
                .setPositiveButton("Cập nhật mới") { _, _ ->
                    val updatedUser = UserFaceModel(account.accountId, account.displayName, embedding)
                    UserFaceRepository.updateStudentFace(ctx, updatedUser)
                    appendLog("🔄 Đã cập nhật lại mẫu khuôn mặt (Trung bình 3 khung hình) cho: ${account.displayName} (${account.accountId})")
                    Toast.makeText(ctx, "✅ Đã cập nhật khuôn mặt cho ${account.displayName}!", Toast.LENGTH_SHORT).show()
                    if (_binding != null) {
                        binding.tvEnrollmentProgressText.text = "✅ Đã cập nhật khuôn mặt cho ${account.displayName} (${account.accountId})."
                    }
                    updateRecognitionStatusUI()
                }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }

        // 2. Check duplicate Face Embedding (threshold 0.75)
        val duplicateFaceMatch = UserFaceRepository.checkDuplicateFace(embedding, duplicateThreshold = UserFaceRepository.DEFAULT_DUPLICATE_THRESHOLD)
        if (duplicateFaceMatch != null) {
            val (dupUser, similarity) = duplicateFaceMatch
            val dupAccount = AccountRepository.findAccountById(dupUser.studentId)
            val dupName = dupAccount?.displayName ?: dupUser.name
            val percentStr = String.format(Locale.getDefault(), "%.1f%%", similarity * 100)

            AlertDialog.Builder(ctx)
                .setTitle("🚨 Cảnh Báo Trùng Khuôn Mặt")
                .setMessage("Khuôn mặt này trùng khớp $percentStr với '${dupName}' (${dupUser.studentId}) đã đăng ký!\nBạn muốn xử lý thế nào?")
                .setPositiveButton("Cập nhật cho '$dupName'") { _, _ ->
                    val updatedUser = UserFaceModel(dupUser.studentId, dupName, embedding)
                    UserFaceRepository.updateStudentFace(ctx, updatedUser)
                    appendLog("🔄 Đã cập nhật khuôn mặt cho tài khoản cũ: $dupName (${dupUser.studentId})")
                    Toast.makeText(ctx, "✅ Đã cập nhật khuôn mặt cho $dupName!", Toast.LENGTH_SHORT).show()
                    if (_binding != null) {
                        binding.tvEnrollmentProgressText.text = "✅ Đã cập nhật khuôn mặt cho $dupName (${dupUser.studentId})."
                    }
                    updateRecognitionStatusUI()
                }
                .setNeutralButton("Vẫn liên kết cho '${account.displayName}'") { _, _ ->
                    val registeredUser = UserFaceRepository.registerStudentFace(ctx, account.accountId, account.displayName, embedding)
                    appendLog("✅ Đã liên kết khuôn mặt (Trung bình 3 khung hình) cho: ${registeredUser.name} (${registeredUser.studentId})")
                    Toast.makeText(ctx, "✅ Đã đăng ký khuôn mặt cho ${registeredUser.name}!", Toast.LENGTH_SHORT).show()
                    if (_binding != null) {
                        binding.tvEnrollmentProgressText.text = "✅ Đã lưu mẫu khuôn mặt cho ${registeredUser.name} (${registeredUser.studentId})."
                    }
                    updateRecognitionStatusUI()
                }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }

        // 3. Normal registration
        val registeredUser = UserFaceRepository.registerStudentFace(ctx, account.accountId, account.displayName, embedding)
        appendLog("✅ Đã đăng ký khuôn mặt thành công (Mẫu trung bình 3 khung hình): ${registeredUser.name} (${registeredUser.studentId}) [${account.role.displayName}]")
        Toast.makeText(ctx, "✅ Đã đăng ký khuôn mặt cho ${registeredUser.name}!", Toast.LENGTH_SHORT).show()
        if (_binding != null) {
            binding.tvEnrollmentProgressText.text = "✅ Đã lưu mẫu khuôn mặt cho ${registeredUser.name} (${registeredUser.studentId})."
        }
        updateRecognitionStatusUI()
    }

    private fun toggleAutoVerification() {
        val ctx = context ?: return
        if (UserFaceRepository.getUserCount(ctx) == 0) {
            Toast.makeText(ctx, "Chưa có mẫu khuôn mặt nào! Hãy nhấn '📝 Đăng ký' trước.", Toast.LENGTH_SHORT).show()
            appendLog("⚠️ So khớp thất bại: Cơ sở dữ liệu đăng ký đang trống.")
            return
        }

        isAutoVerificationEnabled = !isAutoVerificationEnabled
        if (isAutoVerificationEnabled) {
            binding.btnVerifyFaceB.text = "🔍 Tắt So khớp"
            appendLog("🔍 Bật chế độ tự động So khớp khuôn mặt thời gian thực.")
            Toast.makeText(ctx, "Bật tự động So khớp khuôn mặt", Toast.LENGTH_SHORT).show()

            val box = latestDetectedBox
            val nv21 = latestNv21Bytes
            if (box != null && nv21 != null) {
                performFaceVerification(nv21, latestFrameWidth, latestFrameHeight, box)
            }
        } else {
            binding.btnVerifyFaceB.text = "🔍 So khớp"
            appendLog("🔍 Tắt chế độ tự động So khớp.")
            Toast.makeText(ctx, "Tắt So khớp khuôn mặt", Toast.LENGTH_SHORT).show()
            updateRecognitionStatusUI()
        }
    }

    private fun performFaceVerification(
        nv21: ByteArray,
        width: Int,
        height: Int,
        box: Rect
    ) {
        if (isNavigatingToProfile) return

        if (!isLivenessVerified) {
            appendLog("⚠️ [FR] Từ chối so khớp: Chưa vượt qua kiểm tra Anti-Spoofing (Liveness).")
            return
        }

        val model = faceNetModel
        if (model == null || !model.isModelReady()) {
            appendLog("⚠️ [FR] FaceNetModel chưa sẵn sàng hoặc lỗi TFLite - từ chối xác thực")
            return
        }

        val ctx = context ?: return
        val userCount = UserFaceRepository.getUserCount(ctx)
        if (userCount == 0) {
            appendLog("⚠️ [FR] Chưa có sinh viên nào đăng ký trong DB - không thực hiện so khớp")
            return
        }

        val threshold = UserFaceRepository.DEFAULT_MATCH_THRESHOLD
        appendLog("🔍 [FR] Bắt đầu xác thực: Crop ${box.width()}x${box.height()}px | DB có $userCount sinh viên | Ngưỡng: ${String.format(Locale.getDefault(), "%.1f%%", threshold * 100)}")

        val croppedFace = NV21ToBitmapConverter.cropFaceBitmap(nv21, width, height, box)
        if (croppedFace == null) {
            appendLog("⚠️ [FR] Tiền xử lý thất bại: crop kích thước không hợp lệ (<40px) - từ chối xác thực")
            return
        }

        val isTechDiagnostics = currentUiMode == CameraUiMode.TECH_DIAGNOSTICS || isTechModeVisible

        try {
            setVerificationState(VerificationState.VERIFYING)

            val liveEmbedding = model.extractEmbedding(croppedFace)
            croppedFace.recycle()

            // Validate embedding vector
            val isEmbeddingValid = liveEmbedding.size == FaceNetModel.EMBEDDING_SIZE &&
                    liveEmbedding.any { it != 0f } &&
                    liveEmbedding.none { it.isNaN() }

            if (!isEmbeddingValid) {
                appendLog("⚠️ [FR] Trích xuất embedding thất bại: vector rỗng, toàn 0 hoặc NaN - từ chối xác thực")
                binding.tvRecognitionResultB.text = "⚠️ Embedding không hợp lệ"
                binding.tvRecognitionResultB.setTextColor(0xFFFF5252.toInt())
                setVerificationState(if (isTechDiagnostics) VerificationState.DETECTING else VerificationState.UNRECOGNIZED)
                return
            }

            val eval = UserFaceRepository.evaluateMatch(liveEmbedding, threshold = threshold)
            val matchResult = eval.matchResult

            val rawTop1Id = eval.rawTop1User?.studentId ?: "NONE"
            val rawTop2Id = eval.rawTop2User?.studentId ?: "NONE"
            val rawTop1SimStr = String.format(Locale.US, "%.3f", eval.rawTop1Similarity)
            val rawTop2SimStr = String.format(Locale.US, "%.3f", eval.rawTop2Similarity)
            val rawMarginStr = String.format(Locale.US, "%.3f", eval.margin)
            val thrStr = String.format(Locale.US, "%.2f", eval.effectiveThreshold)
            val diagDecision = if (matchResult != null) "PASS" else "REJECT:${eval.rejectionReason ?: "NO_MATCH"}"
            val diagLog = "[FR_DIAG] bbox=${box.width()}x${box.height()} | db=${eval.dbSize} | thr=$thrStr | top1=$rawTop1Id($rawTop1SimStr) | top2=$rawTop2Id($rawTop2SimStr) | margin=$rawMarginStr | result=$diagDecision"
            try {
                android.util.Log.d("FR_DIAGNOSTIC", diagLog)
            } catch (_: Exception) {}

            if (matchResult != null) {
                val (matchedUser, similarity) = matchResult
                val now = System.currentTimeMillis()

                if (currentStreakStudentId == matchedUser.studentId && (now - lastStreakTimestamp) <= STREAK_TIMEOUT_MS) {
                    currentStreakCount++
                    currentStreakSimilaritySum += similarity
                    lastStreakTimestamp = now
                } else {
                    currentStreakStudentId = matchedUser.studentId
                    currentStreakCount = 1
                    currentStreakSimilaritySum = similarity
                    lastStreakTimestamp = now
                }

                val currentAvgSim = currentStreakSimilaritySum / currentStreakCount
                val percentStr = String.format(Locale.getDefault(), "%.1f%%", currentAvgSim * 100)
                val marginStr = String.format(Locale.getDefault(), "%.2f", matchResult.margin)

                // Temporal Multi-Frame Confirmation (Require 3 consecutive matching frames)
                if (currentStreakCount < REQUIRED_CONSECUTIVE_MATCHES) {
                    appendLog("⏳ [FR] Tiến trình: $currentStreakCount/$REQUIRED_CONSECUTIVE_MATCHES khung hình cho ${matchedUser.name} ($percentStr | Margin=$marginStr)")
                    binding.tvRecognitionResultB.text = "⏳ Đang xác nhận: $currentStreakCount/$REQUIRED_CONSECUTIVE_MATCHES khung hình ($percentStr)..."
                    binding.tvRecognitionResultB.setTextColor(0xFF29B6F6.toInt())
                    setVerificationState(VerificationState.VERIFYING)
                    return
                }

                // Completed required streak!
                appendLog("✅ [FR] Xác thực thành công sau $currentStreakCount khung hình liên tiếp! ID=${matchedUser.studentId}, Tương đồng TB=$percentStr | Margin=$marginStr")
                appendLog("📊 $diagLog | streak=$currentStreakCount/$REQUIRED_CONSECUTIVE_MATCHES | DECISION=ACCEPTED")
                resetVerificationStreak()
                resetLivenessStreak()

                // Tra cứu tài khoản theo định danh ID
                val account = AccountRepository.findAccountById(matchedUser.studentId)

                if (account == null) {
                    appendLog("⚠️ [RBAC] NO MATCH: Mẫu khuôn mặt khớp ID ${matchedUser.studentId} nhưng không tồn tại tài khoản tương ứng trong AccountRepository")
                    val resultText = "⚠️ Không tìm thấy tài khoản tương ứng trong hệ thống (ID: ${matchedUser.studentId})"
                    binding.tvRecognitionResultB.text = resultText
                    binding.tvRecognitionResultB.setTextColor(0xFFFF5252.toInt())
                    setVerificationState(if (isTechDiagnostics) VerificationState.DETECTING else VerificationState.UNRECOGNIZED)
                    return
                }

                // Kiểm tra trạng thái tài khoản
                if (!account.isActive()) {
                    val currentTimeMs = System.currentTimeMillis()
                    if (!isTechDiagnostics && currentTimeMs < disabledAccountCooldownUntil) {
                        appendLog("⏳ [RBAC] Đang trong thời gian chờ (cooldown) sau cảnh báo tài khoản bị khóa: ${account.displayName}")
                        return
                    }

                    appendLog("⛔ [RBAC] TỪ CHỐI TRUY CẬP: Tài khoản ${account.displayName} (${account.accountId}) đang ở trạng thái ${account.status.description}")
                    val resultText = "⛔ TÀI KHOẢN BỊ VÔ HIỆU HÓA!\n${account.displayName} (${account.accountId})\nVui lòng liên hệ ban quản trị Kiosk để được hỗ trợ."
                    binding.tvRecognitionResultB.text = resultText
                    binding.tvRecognitionResultB.setTextColor(0xFFFF5252.toInt())
                    setVerificationState(VerificationState.ACCOUNT_DISABLED, account)

                    if (!isTechDiagnostics) {
                        // Dừng luồng camera và hiển thị popup cảnh báo
                        showDisabledAccountPopup(account)
                    }
                    return
                }

                val resultText = when (account.role) {
                    UserRole.STUDENT -> {
                        val st = account.studentDetails
                        "✅ XÁC THỰC THÀNH CÔNG!\nMSSV: ${account.accountId} | Họ tên: ${account.displayName}\nLớp: ${st?.className ?: "N/A"} | Khoa: ${st?.faculty ?: "N/A"} | Tương đồng: $percentStr"
                    }
                    UserRole.ADMIN -> {
                        "🛡️ XÁC THỰC QUẢN TRỊ VIÊN!\n[ADMIN] ${account.displayName} (Mã: ${account.accountId})\nQuyền: Quản trị Kiosk toàn diện | Tương đồng: $percentStr"
                    }
                    UserRole.TECHNICIAN -> {
                        "⚙️ XÁC THỰC KỸ THUẬT VIÊN!\n[TECHNICIAN] ${account.displayName} (Mã: ${account.accountId})\nQuyền: Chẩn đoán camera & Thiết bị | Tương đồng: $percentStr"
                    }
                }

                binding.tvRecognitionResultB.text = resultText
                binding.tvRecognitionResultB.setTextColor(0xFF00E676.toInt())

                // Show success status card & overlay banner (banner stays GONE in Tech Diagnostics)
                setVerificationState(VerificationState.SUCCESS, account)

                if (isTechDiagnostics) {
                    // Trong chế độ Chẩn đoán Kỹ thuật: chỉ hiển thị thông tin, giữ phiên hiện tại và không chuyển trang
                    KioskSessionManager.touchInactivity()
                    appendLog("🔬 [TECH_DIAG] Đã nhận diện: ${account.displayName} (${account.accountId}) [${account.role.displayName}] | Tương đồng: $percentStr (Giữ nguyên trang Chẩn đoán).")
                    return
                }

                // Khóa callback để ngăn chặn duplicate session
                isNavigatingToProfile = true
                isAutoVerificationEnabled = false

                // Start kiosk session with 90s inactivity timeout
                KioskSessionManager.startSession(account)
                appendLog("✅ [RBAC] Xác thực thành công: ${account.displayName} (${account.accountId}) [${account.role.displayName}] - Chuyển sang màn hình ${if (account.isStudent()) "Trang cá nhân SV" else "Admin Dashboard"} sau 1.0 giây.")

                // Hold for exactly 1000ms (0.8s - 1.2s requirement)
                mainHandler.postDelayed({
                    activity?.runOnUiThread {
                        if (_binding != null && isAdded) {
                            try {
                                when (account.role) {
                                    UserRole.STUDENT -> {
                                        (activity as? MainActivity)?.navigateToFragment(StudentProfileFragment(), addToBackStack = false)
                                    }
                                    UserRole.ADMIN, UserRole.TECHNICIAN -> {
                                        (activity as? MainActivity)?.navigateToFragment(AdminDashboardFragment(), addToBackStack = false)
                                    }
                                }
                            } catch (e: Exception) {
                                appendLog("❌ [FR] Lỗi chuyển hướng trang: ${e.message}")
                                isNavigatingToProfile = false
                                setVerificationState(VerificationState.IDLE)
                            }
                        }
                    }
                }, 1000)
            } else {
                resetVerificationStreak()
                val rejectDetail = when (eval.rejectionReason) {
                    "LOW_MARGIN" -> "Margin=${String.format(Locale.US, "%.2f", eval.margin)} < ${String.format(Locale.US, "%.2f", eval.minMargin)}"
                    "BELOW_THRESHOLD" -> "Top-1=${String.format(Locale.US, "%.1f%%", eval.rawTop1Similarity * 100)} < ${String.format(Locale.US, "%.1f%%", eval.effectiveThreshold * 100)}"
                    else -> eval.rejectionReason ?: "NO_MATCH"
                }
                appendLog("❌ [FR] NO MATCH ($rejectDetail)")
                appendLog("📊 $diagLog")
                binding.tvRecognitionResultB.text = "❌ Không khớp DB ($rejectDetail | Top-1=$rawTop1Id)"
                binding.tvRecognitionResultB.setTextColor(0xFFFF5252.toInt())
                setVerificationState(if (isTechDiagnostics) VerificationState.DETECTING else VerificationState.UNRECOGNIZED)
            }
        } catch (e: Exception) {
            appendLog("❌ [FR] Ngoại lệ khi xác thực: ${e.message}")
            binding.tvRecognitionResultB.text = "⚠️ Lỗi so khớp: ${e.message}"
            setVerificationState(if (isTechDiagnostics) VerificationState.DETECTING else VerificationState.UNRECOGNIZED)
        }
    }

    private fun clearRegisteredFaceDatabase() {
        val ctx = context ?: return
        val count = UserFaceRepository.getUserCount(ctx)
        if (count == 0) {
            Toast.makeText(ctx, "Cơ sở dữ liệu vốn đã trống!", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(ctx)
            .setTitle("Xác nhận xóa dữ liệu khuôn mặt")
            .setMessage("Bạn có chắc chắn muốn xóa toàn bộ $count mẫu khuôn mặt đã đăng ký? Thao tác này không thể hoàn tác.")
            .setPositiveButton("Xóa toàn bộ") { _, _ ->
                UserFaceRepository.clearAllUsers(ctx)
                isAutoVerificationEnabled = false
                binding.btnVerifyFaceB.text = "🔍 So khớp"
                appendLog("🗑️ Đã xóa sạch $count mẫu khuôn mặt đã đăng ký.")
                Toast.makeText(ctx, "Đã xóa sạch cơ sở dữ liệu đăng ký!", Toast.LENGTH_SHORT).show()
                updateRecognitionStatusUI()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun updateRecognitionStatusUI() {
        if (_binding == null) return
        val ctx = context
        val count = if (ctx != null) UserFaceRepository.getUserCount(ctx) else 0
        if (count == 0) {
            binding.tvRecognitionResultB.text = "🆔 Nhận diện: Chưa có sinh viên nào đăng ký"
            binding.tvRecognitionResultB.setTextColor(0xFFFFB74D.toInt())
        } else {
            binding.tvRecognitionResultB.text = "🆔 Đã đăng ký khuôn mặt cho $count sinh viên | Sẵn sàng so khớp"
            binding.tvRecognitionResultB.setTextColor(0xFF29B6F6.toInt())
        }
    }

    private fun showDisabledAccountPopup(account: UserAccount) {
        val ctx = context ?: return
        if (isShowingDisabledAccountDialog) return
        isShowingDisabledAccountDialog = true

        // Xóa streak và overlay nhận diện
        resetVerificationStreak()
        resetLivenessStreak()
        binding.faceOverlayB.clear()

        // Giữ luồng Camera B streaming, chỉ dừng xử lý frame bằng cờ isShowingDisabledAccountDialog
        appendLog("⚠️ Tạm dừng nhận diện: Tài khoản ${account.displayName} (${account.accountId}) bị vô hiệu hóa.")

        try {
            val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_account_disabled, null)
            val tvName = dialogView.findViewById<TextView>(R.id.tvDisabledStudentName)
            val tvId = dialogView.findViewById<TextView>(R.id.tvDisabledStudentId)
            val tvClass = dialogView.findViewById<TextView>(R.id.tvDisabledStudentClass)
            val tvStatus = dialogView.findViewById<TextView>(R.id.tvDisabledStatus)
            val btnConfirm = dialogView.findViewById<Button>(R.id.btnConfirmDisabledAccount)

            tvName.text = account.displayName
            tvId.text = "Mã tài khoản: ${account.accountId}"
            tvClass.text = if (account.isStudent()) {
                "Lớp: ${account.studentDetails?.className ?: "N/A"} • Khoa: ${account.studentDetails?.faculty ?: "N/A"}"
            } else {
                "Vai trò: ${account.role.displayName}"
            }
            tvStatus.text = "TRẠNG THÁI: ${account.status.description.uppercase()}"

            val dialog = AlertDialog.Builder(ctx)
                .setView(dialogView)
                .setCancelable(false)
                .create()

            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

            btnConfirm.setOnClickListener {
                dialog.dismiss()
                disabledAccountDialog = null
                isShowingDisabledAccountDialog = false
                disabledAccountCooldownUntil = System.currentTimeMillis() + 4000L // 4s cooldown để người dùng rời khỏi camera
                resetVerificationStreak()
                resetLivenessStreak()
                binding.faceOverlayB.clear()
                setVerificationState(VerificationState.IDLE)
                binding.tvRecognitionResultB.text = "👤 Camera sẵn sàng nhận diện"
                binding.tvRecognitionResultB.setTextColor(0xFF888888.toInt())
                appendLog("▶️ Đã đóng thông báo tài khoản vô hiệu hóa. Tiếp tục quét.")
                resetCameraIdleTimer()
                if (mCameraB == null || mCameraB?.isCameraOpened() != true) {
                    connectCameraB()
                }
            }

            disabledAccountDialog = dialog
            dialog.show()
        } catch (e: Exception) {
            appendLog("❌ Lỗi khi hiển thị popup tài khoản bị khóa: ${e.message}")
            isShowingDisabledAccountDialog = false
            if (mCameraB == null || mCameraB?.isCameraOpened() != true) {
                connectCameraB()
            }
        }
    }

    private fun closeCameraA() {
        try {
            if (mCameraA?.isCameraOpened() == true) {
                mCameraA?.closeCamera()
                appendLog("⏹️ Đã đóng Camera A.")
            }
            mCameraA = null
            latestIrFrameBytes = null
            latestIrTimestamp = 0L
            latestIrMetrics = null
            activity?.runOnUiThread {
                if (_binding != null) {
                    binding.faceOverlayA.clear()
                    binding.tvIrTelemetryA.text = "IR Quang phổ: Camera A đã đóng"
                }
            }
        } catch (e: Exception) {
            appendLog("⚠️ Lỗi khi đóng Camera A: ${e.message}")
        }
    }

    private fun closeCameraB() {
        try {
            if (mCameraB?.isCameraOpened() == true) {
                mCameraB?.closeCamera()
                appendLog("⏹️ Đã đóng Camera B.")
            }
            mCameraB = null
            if (_binding != null) {
                binding.faceOverlayB.clear()
                binding.tvFaceStatusB.text = "👤 ML Kit: Camera B đã đóng"
                updateRecognitionStatusUI()
            }
        } catch (e: Exception) {
            appendLog("⚠️ Lỗi khi đóng Camera B: ${e.message}")
        }
    }

    private fun captureImageA() {
        val camera = mCameraA
        if (camera?.isCameraOpened() != true) {
            Toast.makeText(context, "Camera A chưa mở luồng video!", Toast.LENGTH_SHORT).show()
            return
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val storageDir = requireContext().getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        val photoFile = File(storageDir, "KIOSK_CAM_A_$timestamp.jpg")

        appendLog("📸 Camera A: Đang thực hiện chụp ảnh...")
        camera.captureImage(object : ICaptureCallBack {
            override fun onBegin() {
                appendLog("📸 Camera A: Đang ghi hình...")
            }

            override fun onComplete(path: String?) {
                val msg = "✅ Camera A Chụp ảnh thành công! Đã lưu: ${path ?: photoFile.absolutePath}"
                appendLog(msg)
                activity?.runOnUiThread {
                    Toast.makeText(context, "Camera A: Chụp ảnh thành công!", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onError(error: String?) {
                val msg = "❌ Camera A Lỗi chụp ảnh: ${error ?: "Chưa rõ"}"
                appendLog(msg)
                activity?.runOnUiThread {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }, photoFile.absolutePath)
    }

    private fun captureImageB() {
        val camera = mCameraB
        if (camera?.isCameraOpened() != true) {
            Toast.makeText(context, "Camera B chưa mở luồng video!", Toast.LENGTH_SHORT).show()
            return
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val storageDir = requireContext().getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        val photoFile = File(storageDir, "KIOSK_CAM_B_$timestamp.jpg")

        appendLog("📸 Camera B: Đang thực hiện chụp ảnh...")
        camera.captureImage(object : ICaptureCallBack {
            override fun onBegin() {
                appendLog("📸 Camera B: Đang ghi hình...")
            }

            override fun onComplete(path: String?) {
                val msg = "✅ Camera B Chụp ảnh thành công! Đã lưu: ${path ?: photoFile.absolutePath}"
                appendLog(msg)
                activity?.runOnUiThread {
                    Toast.makeText(context, "Camera B: Chụp ảnh thành công!", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onError(error: String?) {
                val msg = "❌ Camera B Lỗi chụp ảnh: ${error ?: "Chưa rõ"}"
                appendLog(msg)
                activity?.runOnUiThread {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }, photoFile.absolutePath)
    }

    private fun onDeviceDetached(device: UsbDevice) {
        if (UsbDiagnosticHelper.isIrCamera(device) || assignedDeviceA?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceA, device)) {
            appendLog("🔌 Ngắt kết nối USB Camera A (IR)")
            closeCameraA()
            assignedDeviceA = null
        }
        if (UsbDiagnosticHelper.isRgbCamera(device) || assignedDeviceB?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceB, device)) {
            appendLog("🔌 Ngắt kết nối USB Camera B (RGB)")
            closeCameraB()
            assignedDeviceB = null
        }
        refreshUsbDevices()
    }

    private fun onDeviceDisconnected(device: UsbDevice) {
        if (UsbDiagnosticHelper.isIrCamera(device) || assignedDeviceA?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceA, device)) {
            closeCameraA()
        }
        if (UsbDiagnosticHelper.isRgbCamera(device) || assignedDeviceB?.deviceId == device.deviceId || isSameUsbDevice(assignedDeviceB, device)) {
            closeCameraB()
        }
    }

    fun isEnrollmentOrTechMode(): Boolean {
        return currentUiMode != CameraUiMode.STUDENT_VERIFICATION
    }

    fun onUsbPermissionGranted(device: UsbDevice) {
        appendLog("✅ Được cấp quyền USB cho: ${device.productName ?: device.deviceName}")
        refreshUsbDevices()
        mMultiCameraClient?.requestPermission(device)
    }

    fun onCameraConnected(device: UsbDevice) {
        appendLog("🔌 MainActivity USB Attached: ${device.productName ?: device.deviceName}")
        refreshUsbDevices()
    }

    fun onCameraDisconnected(device: UsbDevice) {
        appendLog("🔌 MainActivity USB Detached: ${device.productName ?: device.deviceName}")
        onDeviceDetached(device)
    }

    private fun updateStatsPanelA() {
        val size = mCameraA?.getPreviewSize()
        val sizeStr = if (size != null) "${size.width}x${size.height}" else "640x480"
        binding.tvStatsA.text = "Độ phân giải: $sizeStr | FPS: $fpsA"
    }

    private fun updateStatsPanelB() {
        val size = mCameraB?.getPreviewSize()
        val sizeStr = if (size != null) "${size.width}x${size.height}" else "640x480"
        binding.tvStatsB.text = "Độ phân giải: $sizeStr | FPS: $fpsB"
    }

    private fun toggleLogPanel() {
        isLogPanelVisible = !isLogPanelVisible
        binding.scrollDiagnosticPanel.visibility = if (isLogPanelVisible) View.VISIBLE else View.GONE
        binding.btnToggleLogView.text = if (isLogPanelVisible) "📊 Ẩn Log" else "📊 Hiện Log"
    }

    private fun appendLog(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val formattedLog = "[$time] $message\n"
        activity?.runOnUiThread {
            if (_binding != null) {
                binding.tvLogConsole.append(formattedLog)
                binding.scrollDiagnosticPanel.post {
                    binding.scrollDiagnosticPanel.fullScroll(View.FOCUS_DOWN)
                }
            }
        }
    }

    private fun getVidPidString(device: UsbDevice): String {
        return String.format("VID:0x%04X, PID:0x%04X", device.vendorId, device.productId)
    }

    private fun isSameUsbDevice(dev1: UsbDevice?, dev2: UsbDevice?): Boolean {
        if (dev1 == null || dev2 == null) return false
        return dev1.vendorId == dev2.vendorId && dev1.productId == dev2.productId && dev1.deviceName == dev2.deviceName
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mainHandler.removeCallbacks(fpsRunnable)
        mainHandler.removeCallbacks(cameraIdleTimeoutRunnable)
        cancelUnrecognizedAutoReset()
        cancelEnrollmentTimeout()
        resetFrTestBypass()

        try {
            disabledAccountDialog?.dismiss()
            disabledAccountDialog = null
        } catch (e: Exception) {
            e.printStackTrace()
        }
        isShowingDisabledAccountDialog = false

        closeCameraA()
        closeCameraB()

        try {
            antiSpoofingEngine?.close()
            antiSpoofingEngine = null
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            faceNetModel?.close()
            faceNetModel = null
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            faceDetector?.close()
            faceDetector = null
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            mMultiCameraClient?.unRegister()
            mMultiCameraClient?.destroy()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        _binding = null
    }
}
