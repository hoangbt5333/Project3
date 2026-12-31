package com.example.testcamera.print

import com.example.testcamera.data.Student
import com.example.testcamera.data.TranscriptEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Xây dựng dữ liệu tài liệu bảng điểm thuần Kotlin (không phụ thuộc Android SDK)
 * để đảm bảo dễ dàng kiểm thử bằng JVM unit test.
 */
object TranscriptDocumentBuilder {

    const val DEFAULT_FIRST_PAGE_ROWS = 18
    const val DEFAULT_NEXT_PAGE_ROWS = 24
    const val ALL_SEMESTERS_LABEL = "Tất cả học kỳ"
    const val MIN_COPIES = 1
    const val MAX_COPIES = 3

    private val letterToScale4: Map<String, Float> = mapOf(
        "A+" to 4.0f,
        "A" to 4.0f,
        "B+" to 3.5f,
        "B" to 3.0f,
        "C+" to 2.5f,
        "C" to 2.0f,
        "D+" to 1.5f,
        "D" to 1.0f,
        "F" to 0.0f
    )

    fun toScale4(letterGrade: String): Float? {
        return letterToScale4[letterGrade.trim().uppercase(Locale.US)]
    }

    /**
     * Lấy danh sách học kỳ duy nhất từ bảng điểm, sắp xếp giảm dần (mới nhất trước).
     */
    fun extractSemesters(entries: List<TranscriptEntry>): List<String> {
        return entries
            .map { it.semester.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedDescending()
    }

    /**
     * Lọc bảng điểm theo học kỳ; nếu [semesterFilter] null hoặc rỗng thì giữ nguyên toàn bộ.
     */
    fun filterBySemester(
        entries: List<TranscriptEntry>,
        semesterFilter: String?
    ): List<TranscriptEntry> {
        val normalizedFilter = semesterFilter?.trim().orEmpty()
        val filtered = if (normalizedFilter.isEmpty()) {
            entries
        } else {
            entries.filter { it.semester.equals(normalizedFilter, ignoreCase = true) }
        }
        return filtered.sortedWith(
            compareByDescending<TranscriptEntry> { it.semester }
                .thenBy { it.subjectCode }
        )
    }

    /**
     * Tính GPA hệ 10 có trọng số theo tín chỉ (chỉ tính các học phần có score != null và credits > 0).
     */
    fun calculateGpaScale10(entries: List<TranscriptEntry>): Float? {
        var weightedSum = 0.0
        var totalCredits = 0
        for (entry in entries) {
            val score = entry.score ?: continue
            if (entry.credits <= 0) continue
            weightedSum += score.toDouble() * entry.credits
            totalCredits += entry.credits
        }
        if (totalCredits == 0) return null
        return ((weightedSum / totalCredits) * 100.0).roundToInt() / 100.0f
    }

    /**
     * Tính GPA hệ 4 có trọng số theo tín chỉ dựa trên điểm chữ chuẩn HUST.
     */
    fun calculateGpaScale4(entries: List<TranscriptEntry>): Float? {
        var weightedSum = 0.0
        var totalCredits = 0
        for (entry in entries) {
            val gradePoint = toScale4(entry.letterGrade) ?: continue
            if (entry.credits <= 0) continue
            weightedSum += gradePoint.toDouble() * entry.credits
            totalCredits += entry.credits
        }
        if (totalCredits == 0) return null
        return ((weightedSum / totalCredits) * 100.0).roundToInt() / 100.0f
    }

    /**
     * Chia danh sách dòng học phần thành các trang A4.
     * Trả về danh sách rỗng nếu không có dòng nào.
     */
    fun paginate(
        entries: List<TranscriptEntry>,
        maxFirstPageRows: Int = DEFAULT_FIRST_PAGE_ROWS,
        maxNextPageRows: Int = DEFAULT_NEXT_PAGE_ROWS
    ): List<List<TranscriptEntry>> {
        if (entries.isEmpty()) return emptyList()
        require(maxFirstPageRows > 0) { "maxFirstPageRows must be > 0" }
        require(maxNextPageRows > 0) { "maxNextPageRows must be > 0" }

        val pages = mutableListOf<List<TranscriptEntry>>()
        var index = 0
        val firstEnd = minOf(entries.size, maxFirstPageRows)
        pages.add(entries.subList(0, firstEnd).toList())
        index = firstEnd

        while (index < entries.size) {
            val end = minOf(entries.size, index + maxNextPageRows)
            pages.add(entries.subList(index, end).toList())
            index = end
        }
        return pages
    }

    /**
     * Kết quả phân trang theo chiều cao thực tế (pt) của từng dòng học phần.
     * [requiresExtraSummaryPage] = true nếu trang cuối không còn đủ chỗ cho khối tổng kết GPA/TC.
     */
    data class HeightPaginationResult(
        val pages: List<List<TranscriptEntry>>,
        val requiresExtraSummaryPage: Boolean
    )

    /**
     * Phân trang thuần Kotlin theo chiều cao thực tế để tránh tràn footer hoặc mất khối GPA
     * khi nhiều tên học phần xuống dòng.
     */
    fun paginateByHeight(
        entries: List<TranscriptEntry>,
        firstPageMaxHeightPt: Float,
        nextPageMaxHeightPt: Float,
        summaryBlockHeightPt: Float,
        measureRowHeightPt: (TranscriptEntry) -> Float
    ): HeightPaginationResult {
        if (entries.isEmpty()) return HeightPaginationResult(emptyList(), false)
        require(firstPageMaxHeightPt > 0f) { "firstPageMaxHeightPt must be > 0" }
        require(nextPageMaxHeightPt > 0f) { "nextPageMaxHeightPt must be > 0" }
        require(summaryBlockHeightPt >= 0f) { "summaryBlockHeightPt must be >= 0" }

        val pages = mutableListOf<List<TranscriptEntry>>()
        var currentPage = mutableListOf<TranscriptEntry>()
        var currentHeight = 0f
        var maxHeight = firstPageMaxHeightPt

        for (entry in entries) {
            val rowHeight = measureRowHeightPt(entry).coerceAtLeast(1f)
            if (currentPage.isNotEmpty() && currentHeight + rowHeight > maxHeight) {
                pages.add(currentPage.toList())
                currentPage = mutableListOf()
                currentHeight = 0f
                maxHeight = nextPageMaxHeightPt
            }
            currentPage.add(entry)
            currentHeight += rowHeight
        }

        if (currentPage.isNotEmpty()) {
            pages.add(currentPage.toList())
        }

        val needsExtraSummaryPage = currentHeight + summaryBlockHeightPt > maxHeight
        return HeightPaginationResult(
            pages = pages,
            requiresExtraSummaryPage = needsExtraSummaryPage
        )
    }

    /**
     * Sinh mã phiếu in ngắn gọn để hiển thị trên bản in và nhật ký vận hành.
     */
    fun generateJobCode(
        nowMs: Long = System.currentTimeMillis(),
        suffix: String? = null
    ): String {
        val formatter = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
        val timePart = formatter.format(Date(nowMs))
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val randomSuffix = suffix ?: buildString {
            repeat(4) { append(chars[Random.nextInt(chars.length)]) }
        }
        return "BD-$timePart-$randomSuffix"
    }

    fun clampCopies(copies: Int): Int = copies.coerceIn(MIN_COPIES, MAX_COPIES)

    /**
     * Xây dựng tài liệu hoàn chỉnh sẵn sàng render PDF.
     * Trả về null nếu sau khi lọc không có học phần nào.
     */
    fun build(
        student: Student,
        allEntries: List<TranscriptEntry>,
        semesterFilter: String? = null,
        isVirtualMode: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        jobCodeSuffix: String? = null,
        maxFirstPageRows: Int = DEFAULT_FIRST_PAGE_ROWS,
        maxNextPageRows: Int = DEFAULT_NEXT_PAGE_ROWS
    ): TranscriptPrintDocument? {
        val filtered = filterBySemester(allEntries, semesterFilter)
        if (filtered.isEmpty()) return null

        val semesterLabel = semesterFilter?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "Học kỳ $it" }
            ?: ALL_SEMESTERS_LABEL

        val totalCredits = filtered.sumOf { it.credits.coerceAtLeast(0) }
        val pages = paginate(filtered, maxFirstPageRows, maxNextPageRows)

        return TranscriptPrintDocument(
            jobCode = generateJobCode(nowMs, jobCodeSuffix),
            studentName = student.fullName,
            studentId = student.studentId,
            className = student.className,
            faculty = student.faculty,
            semesterLabel = semesterLabel,
            entries = filtered,
            totalCredits = totalCredits,
            gpaScale10 = calculateGpaScale10(filtered),
            gpaScale4 = calculateGpaScale4(filtered),
            generatedAtMs = nowMs,
            pages = pages,
            isVirtualMode = isVirtualMode
        )
    }
}
