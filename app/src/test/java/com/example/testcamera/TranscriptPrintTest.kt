package com.example.testcamera

import com.example.testcamera.data.GradeRepository
import com.example.testcamera.data.Student
import com.example.testcamera.data.StudentRepository
import com.example.testcamera.data.TranscriptEntry
import com.example.testcamera.print.PrintJob
import com.example.testcamera.print.PrintPhase
import com.example.testcamera.print.PrintResult
import com.example.testcamera.print.PrinterStatus
import com.example.testcamera.print.TranscriptDocumentBuilder
import com.example.testcamera.print.VirtualPdfPrinter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptPrintTest {

    @Test
    fun testLetterGradeToScale4Mapping() {
        assertEquals(4.0f, TranscriptDocumentBuilder.toScale4("A+")!!, 0.001f)
        assertEquals(4.0f, TranscriptDocumentBuilder.toScale4("a")!!, 0.001f)
        assertEquals(3.5f, TranscriptDocumentBuilder.toScale4("B+")!!, 0.001f)
        assertEquals(3.0f, TranscriptDocumentBuilder.toScale4("B")!!, 0.001f)
        assertEquals(2.5f, TranscriptDocumentBuilder.toScale4("C+")!!, 0.001f)
        assertEquals(2.0f, TranscriptDocumentBuilder.toScale4("C")!!, 0.001f)
        assertEquals(1.5f, TranscriptDocumentBuilder.toScale4("D+")!!, 0.001f)
        assertEquals(1.0f, TranscriptDocumentBuilder.toScale4("D")!!, 0.001f)
        assertEquals(0.0f, TranscriptDocumentBuilder.toScale4("F")!!, 0.001f)
        assertNull(TranscriptDocumentBuilder.toScale4("UNKNOWN"))
    }

    @Test
    fun testGpaCalculationWeightedByCredits() {
        val entries = listOf(
            TranscriptEntry("S1", "20252", "IT1001", "Môn 1", 3, "A", 9.0f),   // 4.0 * 3 = 12.0, 9.0 * 3 = 27.0
            TranscriptEntry("S1", "20252", "IT1002", "Môn 2", 2, "B", 7.5f),   // 3.0 * 2 = 6.0,  7.5 * 2 = 15.0
            TranscriptEntry("S1", "20252", "IT1003", "Môn 3", 1, "F", 3.0f),   // 0.0 * 1 = 0.0,  3.0 * 1 = 3.0
            TranscriptEntry("S1", "20252", "IT1004", "Môn 4", 2, "A+", null)   // 4.0 * 2 = 8.0,  score skipped
        )

        // GPA hệ 4: (12 + 6 + 0 + 8) / (3 + 2 + 1 + 2) = 26 / 8 = 3.25
        val gpa4 = TranscriptDocumentBuilder.calculateGpaScale4(entries)
        assertNotNull(gpa4)
        assertEquals(3.25f, gpa4!!, 0.001f)

        // GPA hệ 10: (27 + 15 + 3) / (3 + 2 + 1) = 45 / 6 = 7.50
        val gpa10 = TranscriptDocumentBuilder.calculateGpaScale10(entries)
        assertNotNull(gpa10)
        assertEquals(7.50f, gpa10!!, 0.001f)
    }

    @Test
    fun testExtractAndFilterSemesters() {
        val grades = GradeRepository.getGradesByStudentId("20231001")
        val semesters = TranscriptDocumentBuilder.extractSemesters(grades)
        assertEquals(listOf("20253", "20252", "20251"), semesters)

        val hk20252 = TranscriptDocumentBuilder.filterBySemester(grades, "20252")
        assertTrue(hk20252.isNotEmpty())
        assertTrue(hk20252.all { it.semester == "20252" })

        val all = TranscriptDocumentBuilder.filterBySemester(grades, null)
        assertEquals(grades.size, all.size)
    }

    @Test
    fun testPaginationBoundaries() {
        fun makeEntries(count: Int): List<TranscriptEntry> = (1..count).map { i ->
            TranscriptEntry("S1", "20252", "IT%04d".format(i), "Học phần $i", 2, "A", 8.5f)
        }

        assertTrue(TranscriptDocumentBuilder.paginate(emptyList()).isEmpty())

        val page1Only = TranscriptDocumentBuilder.paginate(makeEntries(18))
        assertEquals(1, page1Only.size)
        assertEquals(18, page1Only[0].size)

        val twoPages = TranscriptDocumentBuilder.paginate(makeEntries(19))
        assertEquals(2, twoPages.size)
        assertEquals(18, twoPages[0].size)
        assertEquals(1, twoPages[1].size)

        val threePages = TranscriptDocumentBuilder.paginate(makeEntries(43))
        assertEquals(3, threePages.size)
        assertEquals(18, threePages[0].size)
        assertEquals(24, threePages[1].size)
        assertEquals(1, threePages[2].size)
    }

    @Test
    fun testBuildDocumentForValidAndEmptyStudent() {
        val student = StudentRepository.findStudentById("20231001")!!
        val grades = GradeRepository.getGradesByStudentId("20231001")
        val doc = TranscriptDocumentBuilder.build(
            student = student,
            allEntries = grades,
            semesterFilter = null,
            isVirtualMode = true,
            nowMs = 1_767_142_800_000L,
            jobCodeSuffix = "ABCD"
        )
        assertNotNull(doc)
        assertEquals("20231001", doc!!.studentId)
        assertEquals(20, doc.totalCredits)
        assertEquals(1, doc.pages.size)
        assertTrue(doc.isVirtualMode)
        assertTrue(doc.jobCode.endsWith("-ABCD"))

        val emptyStudent = Student("20231012", "Võ Hoàng Nam", "ET1-01", "ĐTVT", "nam@sis.hust.edu.vn")
        val emptyDoc = TranscriptDocumentBuilder.build(
            student = emptyStudent,
            allEntries = GradeRepository.getGradesByStudentId("20231012")
        )
        assertNull(emptyDoc)
    }

    @Test
    fun testClampCopies() {
        assertEquals(1, TranscriptDocumentBuilder.clampCopies(0))
        assertEquals(1, TranscriptDocumentBuilder.clampCopies(-2))
        assertEquals(2, TranscriptDocumentBuilder.clampCopies(2))
        assertEquals(3, TranscriptDocumentBuilder.clampCopies(3))
        assertEquals(3, TranscriptDocumentBuilder.clampCopies(9))
    }

    @Test
    fun testVirtualPrinterHappyPathAndAnonymousLogs() {
        var fakeTime = 1000L
        val printer = VirtualPdfPrinter(
            stepDelayMs = 0L,
            maxLogEntries = 3,
            clock = { fakeTime += 100; fakeTime },
            pdfValidator = { null }
        )

        val job = PrintJob(
            jobId = "BD-TEST-0001",
            pdfFilePath = "/cache/print_jobs/test.pdf",
            pageCount = 2,
            copies = 3,
            semesterLabel = "Tất cả học kỳ",
            createdAtMs = 1000L
        )
        val phases = mutableListOf<PrintPhase>()
        val result = printer.print(job, onProgress = { phases.add(it.phase) })

        assertTrue(result is PrintResult.Success)
        val success = result as PrintResult.Success
        assertEquals(6, success.pagesPrinted)
        assertEquals(
            listOf(
                PrintPhase.CONNECTING,
                PrintPhase.SPOOLING,
                PrintPhase.PRINTING,
                PrintPhase.COMPLETED
            ),
            phases
        )
        assertEquals(1, printer.getTotalJobsCompleted())
        assertEquals(6, printer.getTotalPagesPrinted())

        val logs = printer.getRecentLogs()
        assertEquals(1, logs.size)
        assertEquals("BD-TEST-0001", logs[0].jobId)
        assertEquals(PrintPhase.COMPLETED, logs[0].finalPhase)
        assertNull(logs[0].errorSummary)

        // Kiểm tra giới hạn số dòng nhật ký ẩn danh
        repeat(5) { idx ->
            printer.print(job.copy(jobId = "BD-CAP-$idx"))
        }
        assertEquals(3, printer.getRecentLogs().size)
        assertEquals("BD-CAP-4", printer.getRecentLogs().first().jobId)
    }

    @Test
    fun testVirtualPrinterSimulatedErrors() {
        val printer = VirtualPdfPrinter(stepDelayMs = 0L, pdfValidator = { null })
        val job = PrintJob(
            jobId = "BD-ERR-0001",
            pdfFilePath = "/cache/print_jobs/err.pdf",
            pageCount = 1,
            copies = 1,
            semesterLabel = "Học kỳ 20252",
            createdAtMs = 1000L
        )

        val faultStatuses = listOf(
            PrinterStatus.OFFLINE,
            PrinterStatus.BUSY,
            PrinterStatus.OUT_OF_PAPER,
            PrinterStatus.PAPER_JAM,
            PrinterStatus.NO_DEVICE,
            PrinterStatus.PERMISSION_REQUIRED,
            PrinterStatus.DISCONNECTED,
            PrinterStatus.TIMEOUT
        )
        for (status in faultStatuses) {
            printer.setSimulatedStatus(status)
            assertFalse(printer.getStatus().isReady)
            val result = printer.print(job.copy(jobId = "BD-ERR-${status.name}"))
            assertTrue(result is PrintResult.Failure)
            assertEquals(status, (result as PrintResult.Failure).status)
        }
        assertEquals(0, printer.getTotalJobsCompleted())
        assertEquals(0, printer.getTotalPagesPrinted())
        assertEquals(faultStatuses.size, printer.getRecentLogs().size)
    }

    @Test
    fun testVirtualPrinterCancellation() {
        val printer = VirtualPdfPrinter(stepDelayMs = 0L, pdfValidator = { null })
        val job = PrintJob(
            jobId = "BD-CANCEL-0001",
            pdfFilePath = "/cache/print_jobs/cancel.pdf",
            pageCount = 2,
            copies = 1,
            semesterLabel = "Tất cả học kỳ",
            createdAtMs = 1000L
        )

        var checks = 0
        val result = printer.print(
            job = job,
            isCancelled = {
                checks++
                checks >= 2
            }
        )
        assertTrue(result is PrintResult.Cancelled)
        assertEquals(0, printer.getTotalJobsCompleted())
        assertEquals(PrintPhase.CANCELLED, printer.getRecentLogs().first().finalPhase)
    }

    @Test
    fun testPaginateByHeightHandlesWrappedRowsAndExtraSummaryPage() {
        val entries = (1..5).map { i ->
            TranscriptEntry("S1", "20252", "IT%04d".format(i), "Môn $i", 2, "A", 8.5f)
        }

        // Trang 1 vừa 100pt (mỗi dòng 40pt -> 2 dòng = 80pt), trang sau vừa 120pt (3 dòng = 120pt).
        // Trang cuối đầy 120pt nên summaryBlock (40pt) phải tách sang trang phụ.
        val result = TranscriptDocumentBuilder.paginateByHeight(
            entries = entries,
            firstPageMaxHeightPt = 100f,
            nextPageMaxHeightPt = 120f,
            summaryBlockHeightPt = 40f,
            measureRowHeightPt = { 40f }
        )
        assertEquals(2, result.pages.size)
        assertEquals(2, result.pages[0].size)
        assertEquals(3, result.pages[1].size)
        assertTrue(result.requiresExtraSummaryPage)

        // Khi trang cuối còn đủ chỗ cho khối tổng kết thì không cần trang phụ.
        val fitsResult = TranscriptDocumentBuilder.paginateByHeight(
            entries = entries,
            firstPageMaxHeightPt = 100f,
            nextPageMaxHeightPt = 170f,
            summaryBlockHeightPt = 40f,
            measureRowHeightPt = { 40f }
        )
        assertEquals(2, fitsResult.pages.size)
        assertFalse(fitsResult.requiresExtraSummaryPage)
    }

    @Test
    fun testVirtualPrinterFailClosedOnInvalidPdf() {
        val missingFilePrinter = VirtualPdfPrinter(stepDelayMs = 0L)
        val missingJob = PrintJob(
            jobId = "BD-MISSING-0001",
            pdfFilePath = "/path/does/not/exist/missing.pdf",
            pageCount = 1,
            copies = 1,
            semesterLabel = "Tất cả học kỳ",
            createdAtMs = 1000L
        )
        val missingResult = missingFilePrinter.print(missingJob)
        assertTrue(missingResult is PrintResult.Failure)
        assertEquals(0, missingFilePrinter.getTotalJobsCompleted())
        assertEquals(PrintPhase.FAILED, missingFilePrinter.getRecentLogs().first().finalPhase)

        val mismatchPrinter = VirtualPdfPrinter(
            stepDelayMs = 0L,
            pdfValidator = { "Số trang PDF không khớp (2/1)." }
        )
        val mismatchResult = mismatchPrinter.print(missingJob.copy(jobId = "BD-MISMATCH-0001"))
        assertTrue(mismatchResult is PrintResult.Failure)
        assertTrue((mismatchResult as PrintResult.Failure).message.contains("không khớp"))
        assertEquals(0, mismatchPrinter.getTotalJobsCompleted())
    }

    @Test
    fun testVirtualPrinterMidPrintUsbDisconnect() {
        val printer = VirtualPdfPrinter(stepDelayMs = 0L, pdfValidator = { null })
        val job = PrintJob(
            jobId = "BD-USB-DROP-0001",
            pdfFilePath = "/cache/print_jobs/drop.pdf",
            pageCount = 2,
            copies = 1,
            semesterLabel = "Tất cả học kỳ",
            createdAtMs = 1000L
        )
        val result = printer.print(
            job = job,
            onProgress = { progress ->
                if (progress.phase == PrintPhase.SPOOLING) {
                    printer.setSimulatedStatus(PrinterStatus.DISCONNECTED)
                }
            }
        )
        assertTrue(result is PrintResult.Failure)
        assertEquals(PrinterStatus.DISCONNECTED, (result as PrintResult.Failure).status)
        assertEquals(0, printer.getTotalJobsCompleted())
        assertEquals(PrintPhase.FAILED, printer.getRecentLogs().first().finalPhase)
    }

    @Test
    fun testMultiPageMockStudentDataExists() {
        val student = StudentRepository.findStudentById("20231011")!!
        val grades = GradeRepository.getGradesByStudentId("20231011")
        assertTrue(grades.size >= 25)
        assertTrue(grades.any { it.score == null })
        assertTrue(grades.any { it.subjectName.length >= 50 })

        val doc = TranscriptDocumentBuilder.build(student, grades, isVirtualMode = true)
        assertNotNull(doc)
        assertTrue(doc!!.pages.size >= 2)
    }
}
