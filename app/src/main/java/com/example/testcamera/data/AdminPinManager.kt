package com.example.testcamera.data

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

enum class PinChangeValidationResult {
    SUCCESS,
    WRONG_CURRENT_PIN,
    INVALID_NEW_PIN_FORMAT,
    PIN_CONFIRM_MISMATCH,
    SAME_AS_CURRENT_PIN
}

/**
 * Quản lý mã PIN đăng nhập khu vực Quản trị viên (Admin) với lưu trữ băm SHA-256 + salt.
 * Trước khi đổi PIN lần đầu, hệ thống chấp nhận PIN mặc định ("123456" / "888888").
 * Sau khi đổi PIN thành công, chỉ chấp nhận mã PIN mới đã lưu.
 */
object AdminPinManager {

    private const val PREFS_NAME = "admin_security_prefs"
    private const val KEY_PIN_HASH = "admin_pin_hash"
    private const val KEY_PIN_SALT = "admin_pin_salt"
    private const val KEY_HAS_CUSTOM_PIN = "admin_has_custom_pin"

    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 12
    private val DEFAULT_PINS = setOf("123456", "888888")

    fun hasCustomPin(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_HAS_CUSTOM_PIN, false)
    }

    fun verifyPin(context: Context, inputPin: String): Boolean {
        val cleanPin = inputPin.trim()
        if (cleanPin.isEmpty()) return false

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasCustom = prefs.getBoolean(KEY_HAS_CUSTOM_PIN, false)
        if (!hasCustom) {
            return cleanPin in DEFAULT_PINS
        }

        val savedHash = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val savedSalt = prefs.getString(KEY_PIN_SALT, null) ?: return false
        return hashPin(cleanPin, savedSalt) == savedHash
    }

    fun changePin(
        context: Context,
        currentPin: String,
        newPin: String,
        confirmPin: String
    ): PinChangeValidationResult {
        val cleanCurrent = currentPin.trim()
        val cleanNew = newPin.trim()
        val cleanConfirm = confirmPin.trim()

        val isCurrentValid = verifyPin(context, cleanCurrent)
        val validation = validatePinChange(
            isCurrentPinValid = isCurrentValid,
            currentPin = cleanCurrent,
            newPin = cleanNew,
            confirmPin = cleanConfirm
        )
        if (validation != PinChangeValidationResult.SUCCESS) {
            return validation
        }

        val salt = generateSalt()
        val hash = hashPin(cleanNew, salt)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .putBoolean(KEY_HAS_CUSTOM_PIN, true)
            .apply()

        return PinChangeValidationResult.SUCCESS
    }

    fun validatePinChange(
        isCurrentPinValid: Boolean,
        currentPin: String,
        newPin: String,
        confirmPin: String
    ): PinChangeValidationResult {
        if (!isCurrentPinValid) {
            return PinChangeValidationResult.WRONG_CURRENT_PIN
        }
        val cleanNew = newPin.trim()
        val cleanConfirm = confirmPin.trim()
        if (!isValidPinFormat(cleanNew)) {
            return PinChangeValidationResult.INVALID_NEW_PIN_FORMAT
        }
        if (cleanNew != cleanConfirm) {
            return PinChangeValidationResult.PIN_CONFIRM_MISMATCH
        }
        if (cleanNew == currentPin.trim()) {
            return PinChangeValidationResult.SAME_AS_CURRENT_PIN
        }
        return PinChangeValidationResult.SUCCESS
    }

    fun isValidPinFormat(pin: String): Boolean {
        return pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }
    }

    fun hashPin(pin: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun generateSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
