package com.example.testcamera.print

import com.example.testcamera.data.TranscriptEntry

/**
 * Trạng thái vật lý (hoặc giả lập) của máy in Kiosk.
 */
enum class PrinterStatus(val displayName: String, val isReady: Boolean) {
    READY("Sẵn sàng", true),
    OFFLINE("Ngoại tuyến", false),
    BUSY("Đang bận", false),
    OUT_OF_PAPER("Hết giấy", false),
    PAPER_JAM("Kẹt giấy", false),
    NO_DEVICE("Chưa kết nối USB", false),
    PERMISSION_REQUIRED("Cần cấp quyền USB", false),
    DISCONNECTED("Mất kết nối USB", false),
    TIMEOUT("Hết thời gian chờ", false)
}

/**
 * Các pha thực thi của một lệnh in bảng điểm.
 */
enum class PrintPhase(val displayName: String) {
    IDLE("Chờ in"),
    CONNECTING("Đang kết nối máy in..."),
    SPOOLING("Đang gửi dữ liệu bản in..."),
    PRINTING("Đang in bảng điểm..."),
    COMPLETED("In hoàn tất"),
    FAILED("In thất bại"),
    CANCELLED("Đã hủy lệnh in")
}

/**
 * Dữ liệu yêu cầu gửi tới [TranscriptPrinter].
 * Không chứa dữ liệu sinh trắc học (192-D FloatArray).
 */
data class PrintJob(
    val jobId: String,
    val pdfFilePath: String,
    val pageCount: Int,
    val copies: Int,
    val semesterLabel: String,
    val createdAtMs: Long,
    val isTestPage: Boolean = false
)

/**
 * Tiến độ thực thi lệnh in để cập nhật UI.
 */
data class PrintProgress(
    val jobId: String,
    val phase: PrintPhase,
    val progressPercent: Int,
    val message: String
)

/**
 * Kết quả cuối cùng sau khi thực thi [TranscriptPrinter.print].
 */
sealed class PrintResult {
    data class Success(
        val jobId: String,
        val pagesPrinted: Int,
        val completedAtMs: Long
    ) : PrintResult()

    data class Failure(
        val jobId: String,
        val status: PrinterStatus,
        val message: String
    ) : PrintResult()

    data class Cancelled(
        val jobId: String
    ) : PrintResult()
}

/**
 * Nhật ký vận hành ẩn danh dành cho Admin/Technician.
 * Tuyệt đối không lưu tên sinh viên, MSSV, bảng điểm chi tiết hay dữ liệu sinh trắc học.
 */
data class PrintLogEntry(
    val jobId: String,
    val timestampMs: Long,
    val pageCount: Int,
    val copies: Int,
    val printerMode: String,
    val finalPhase: PrintPhase,
    val isTestPage: Boolean = false,
    val errorSummary: String? = null
)

/**
 * Tài liệu bảng điểm đã được lọc, tính GPA và phân trang trước khi render PDF.
 */
data class TranscriptPrintDocument(
    val jobCode: String,
    val studentName: String,
    val studentId: String,
    val className: String,
    val faculty: String,
    val semesterLabel: String,
    val entries: List<TranscriptEntry>,
    val totalCredits: Int,
    val gpaScale10: Float?,
    val gpaScale4: Float?,
    val generatedAtMs: Long,
    val pages: List<List<TranscriptEntry>>,
    val isVirtualMode: Boolean,
    val totalPdfPages: Int = pages.size
)
