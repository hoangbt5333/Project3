package com.example.testcamera

import com.example.testcamera.data.AccountRepository
import com.example.testcamera.data.AccountStatus
import com.example.testcamera.data.AdminPinManager
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.PinChangeValidationResult
import com.example.testcamera.data.Student
import com.example.testcamera.data.StudentRepository
import com.example.testcamera.data.UserRole
import com.example.testcamera.kiosk.BackNavigationAction
import com.example.testcamera.kiosk.KioskLockManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskLogicTest {

    @Test
    fun testStudentRepositoryFindAndSearch() {
        val student = StudentRepository.findStudentById("20231001")
        assertNotNull(student)
        assertEquals("Nguyễn Văn An", student?.fullName)
        assertEquals("IT1-01", student?.className)
        assertEquals("Công nghệ Thông tin", student?.faculty)

        val searchResults = StudentRepository.searchStudents("Bách Khoa")
        assertTrue(searchResults.isEmpty())

        val searchByName = StudentRepository.searchStudents("An")
        assertTrue(searchByName.isNotEmpty())
        assertTrue(searchByName.any { it.studentId == "20231001" })

        val allStudents = StudentRepository.getAllStudents()
        assertEquals(12, allStudents.size)
    }

    @Test
    fun testVerificationStatesEnum() {
        val states = KioskCameraFragment.VerificationState.values()
        assertEquals(9, states.size)
        assertTrue(states.contains(KioskCameraFragment.VerificationState.CAMERA_CONNECTING))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.IDLE))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.DETECTING))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.CHECKING_LIVENESS))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.LIVENESS_FAILED))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.VERIFYING))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.SUCCESS))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.UNRECOGNIZED))
        assertTrue(states.contains(KioskCameraFragment.VerificationState.ACCOUNT_DISABLED))
    }

    @Test
    fun testDisabledAccountStatusAndVerification() {
        val activeAccount = AccountRepository.findAccountById("20231001")
        assertNotNull(activeAccount)
        assertTrue(activeAccount!!.isActive())
        assertEquals(AccountStatus.ACTIVE, activeAccount.status)

        val disabledAccount = AccountRepository.findAccountById("20231012")
        assertNotNull(disabledAccount)
        assertFalse(disabledAccount!!.isActive())
        assertEquals(AccountStatus.DISABLED, disabledAccount.status)
        assertEquals("Bị vô hiệu hóa", disabledAccount.status.description)
    }

    @Test
    fun testCameraUiModesEnum() {
        val modes = KioskCameraFragment.CameraUiMode.values()
        assertEquals(3, modes.size)
        assertTrue(modes.contains(KioskCameraFragment.CameraUiMode.STUDENT_VERIFICATION))
        assertTrue(modes.contains(KioskCameraFragment.CameraUiMode.ENROLLMENT))
        assertTrue(modes.contains(KioskCameraFragment.CameraUiMode.TECH_DIAGNOSTICS))
    }

    @Test
    fun testSessionManagerLifecycleAndRbac() {
        KioskSessionManager.endSession()
        assertFalse(KioskSessionManager.isSessionActive)
        assertEquals(0, KioskSessionManager.remainingSeconds)
        assertNull(KioskSessionManager.currentAccount)

        val studentAccount = AccountRepository.findAccountById("20231001")!!
        KioskSessionManager.startSession(studentAccount)
        assertTrue(KioskSessionManager.isSessionActive)
        assertEquals(KioskSessionManager.INACTIVITY_TIMEOUT_SECONDS, KioskSessionManager.remainingSeconds)
        assertEquals(UserRole.STUDENT, KioskSessionManager.getCurrentRole())
        assertFalse(KioskSessionManager.hasTechAccess())

        val adminAccount = AccountRepository.findAccountById("ADMIN_01")!!
        KioskSessionManager.startSession(adminAccount)
        assertTrue(KioskSessionManager.isSessionActive)
        assertTrue(KioskSessionManager.isAdmin())
        assertTrue(KioskSessionManager.hasTechAccess())

        KioskSessionManager.endSession()
        assertFalse(KioskSessionManager.isSessionActive)
        assertEquals(0, KioskSessionManager.remainingSeconds)
        assertNull(KioskSessionManager.currentAccount)
    }

    @Test
    fun testKioskBackNavigationPolicy() {
        assertEquals(
            BackNavigationAction.BLOCK_AT_ROOT,
            KioskLockManager.resolveBackNavigation("KioskHomeFragment", backStackEntryCount = 0)
        )
        assertEquals(
            BackNavigationAction.BLOCK_AT_ROOT,
            KioskLockManager.resolveBackNavigation("StudentProfileFragment", backStackEntryCount = 0)
        )
        assertEquals(
            BackNavigationAction.RETURN_TO_HOME,
            KioskLockManager.resolveBackNavigation(
                "KioskCameraFragment",
                backStackEntryCount = 0,
                isEnrollmentOrTechCameraMode = false
            )
        )
        assertEquals(
            BackNavigationAction.POP_BACK_STACK,
            KioskLockManager.resolveBackNavigation(
                "KioskCameraFragment",
                backStackEntryCount = 2,
                isEnrollmentOrTechCameraMode = true
            )
        )
        assertEquals(
            BackNavigationAction.POP_ADMIN_AND_END_SESSION,
            KioskLockManager.resolveBackNavigation("AdminDashboardFragment", backStackEntryCount = 1)
        )
        assertEquals(
            BackNavigationAction.POP_BACK_STACK,
            KioskLockManager.resolveBackNavigation("StudentTranscriptFragment", backStackEntryCount = 1)
        )
        assertEquals(
            BackNavigationAction.POP_BACK_STACK,
            KioskLockManager.resolveBackNavigation("TranscriptPrintFragment", backStackEntryCount = 1)
        )
    }

    @Test
    fun testAdminPinValidationAndHashing() {
        assertTrue(AdminPinManager.isValidPinFormat("246810"))
        assertTrue(AdminPinManager.isValidPinFormat("1234"))
        assertFalse(AdminPinManager.isValidPinFormat("123"))
        assertFalse(AdminPinManager.isValidPinFormat("12ab56"))
        assertFalse(AdminPinManager.isValidPinFormat("1234567890123"))

        assertEquals(
            PinChangeValidationResult.WRONG_CURRENT_PIN,
            AdminPinManager.validatePinChange(false, "000000", "246810", "246810")
        )
        assertEquals(
            PinChangeValidationResult.INVALID_NEW_PIN_FORMAT,
            AdminPinManager.validatePinChange(true, "123456", "12", "12")
        )
        assertEquals(
            PinChangeValidationResult.PIN_CONFIRM_MISMATCH,
            AdminPinManager.validatePinChange(true, "123456", "246810", "246811")
        )
        assertEquals(
            PinChangeValidationResult.SAME_AS_CURRENT_PIN,
            AdminPinManager.validatePinChange(true, "123456", "123456", "123456")
        )
        assertEquals(
            PinChangeValidationResult.SUCCESS,
            AdminPinManager.validatePinChange(true, "123456", "246810", "246810")
        )

        val hash1 = AdminPinManager.hashPin("246810", "salt_a")
        val hash2 = AdminPinManager.hashPin("246810", "salt_a")
        val hashOtherSalt = AdminPinManager.hashPin("246810", "salt_b")
        assertEquals(64, hash1.length)
        assertEquals(hash1, hash2)
        assertNotEquals(hash1, hashOtherSalt)
    }
}
