package com.pocketrisu.app

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Base64
import android.view.WindowManager
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * KakaoTalk-style app lock for Android: 4-digit PIN (salted PBKDF2-HMAC-SHA256)
 * with optional native BiometricPrompt (fingerprint / face).
 */
object AppLock {
    private const val KEY_ENABLED = "lock_enabled"
    private const val KEY_PIN_SALT = "lock_pin_salt"
    private const val KEY_PIN_HASH = "lock_pin_hash"
    private const val KEY_BIOMETRIC = "lock_biometric"
    private const val KEY_HIDE_PREVIEW = "lock_hide_preview"
    private const val KEY_FAILED_ATTEMPTS = "lock_failed_attempts"
    private const val KEY_COOLDOWN_UNTIL = "lock_cooldown_until"

    private const val PBKDF2_ITERATIONS = 60_000
    private const val PBKDF2_KEY_BITS = 256
    private const val MAX_ATTEMPTS_BEFORE_COOLDOWN = 5
    private const val COOLDOWN_MS = 30_000L

    fun isEnabled(context: Context): Boolean {
        val prefs = AppSettings.prefs(context)
        return prefs.getBoolean(KEY_ENABLED, false) && hasPin(context)
    }

    fun hasPin(context: Context): Boolean {
        val prefs = AppSettings.prefs(context)
        return !prefs.getString(KEY_PIN_SALT, null).isNullOrEmpty() &&
            !prefs.getString(KEY_PIN_HASH, null).isNullOrEmpty()
    }

    fun isBiometricEnabled(context: Context): Boolean =
        isEnabled(context) &&
            AppSettings.prefs(context).getBoolean(KEY_BIOMETRIC, false) &&
            canUseBiometric(context)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        AppSettings.prefs(context).edit().putBoolean(KEY_BIOMETRIC, enabled).apply()
    }

    fun shouldHideNotificationPreview(context: Context): Boolean =
        isEnabled(context) && AppSettings.prefs(context).getBoolean(KEY_HIDE_PREVIEW, true)

    fun setHideNotificationPreview(context: Context, hide: Boolean) {
        AppSettings.prefs(context).edit().putBoolean(KEY_HIDE_PREVIEW, hide).apply()
    }

    fun canUseBiometric(context: Context): Boolean {
        val bm = context.getSystemService(BiometricManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 30) {
            bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            ) == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        }
    }

    fun enableWithPin(context: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hashPin(pin, salt)
        AppSettings.prefs(context).edit()
            .putBoolean(KEY_ENABLED, true)
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_COOLDOWN_UNTIL, 0L)
            .apply()
    }

    fun updatePin(context: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hashPin(pin, salt)
        AppSettings.prefs(context).edit()
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_COOLDOWN_UNTIL, 0L)
            .apply()
    }

    fun disable(context: Context) {
        AppSettings.prefs(context).edit()
            .putBoolean(KEY_ENABLED, false)
            .putBoolean(KEY_BIOMETRIC, false)
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_COOLDOWN_UNTIL, 0L)
            .apply()
    }

    fun remainingCooldownSeconds(context: Context): Long {
        val until = AppSettings.prefs(context).getLong(KEY_COOLDOWN_UNTIL, 0L)
        val diff = until - System.currentTimeMillis()
        return if (diff > 0L) (diff + 999L) / 1000L else 0L
    }

    fun resetFailures(context: Context) {
        AppSettings.prefs(context).edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_COOLDOWN_UNTIL, 0L)
            .apply()
    }

    /** Returns true if PIN matches; otherwise increments failure counter and enforces cooldown after 5 misses. */
    fun verifyPin(context: Context, pin: String): Boolean {
        val prefs = AppSettings.prefs(context)
        val saltB64 = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val hashB64 = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val salt = try { Base64.decode(saltB64, Base64.NO_WRAP) } catch (_: Exception) { return false }
        val expected = try { Base64.decode(hashB64, Base64.NO_WRAP) } catch (_: Exception) { return false }
        val actual = hashPin(pin, salt)
        val ok = MessageDigest.isEqual(actual, expected)
        if (ok) {
            resetFailures(context)
        } else {
            val fails = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
            val edit = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, fails)
            if (fails >= MAX_ATTEMPTS_BEFORE_COOLDOWN) {
                edit.putLong(KEY_COOLDOWN_UNTIL, System.currentTimeMillis() + COOLDOWN_MS)
                edit.putInt(KEY_FAILED_ATTEMPTS, 0)
            }
            edit.apply()
        }
        return ok
    }

    /** Sets or clears FLAG_SECURE so multitasking thumbnails never leak chats while lock is enabled. */
    fun applySecureFlag(activity: Activity) {
        if (isEnabled(activity)) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Shows Android's native BiometricPrompt. Returns CancellationSignal so caller can cancel on stop. */
    fun promptBiometric(
        activity: Activity,
        title: String = "PocketRisu 잠금 해제",
        subtitle: String = "생체인식으로 잠금을 해제하세요.",
        onSuccess: () -> Unit,
        onFallbackToPin: () -> Unit = {},
    ): CancellationSignal? {
        if (!canUseBiometric(activity)) return null
        val executor = ContextCompat.getMainExecutor(activity)
        val cancellation = CancellationSignal()
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton("PIN으로 입력", executor) { _, _ -> onFallbackToPin() }
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
        }
        try {
            builder.build().authenticate(
                cancellation,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        resetFailures(activity)
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        onFallbackToPin()
                    }
                },
            )
        } catch (_: Exception) {
            return null
        }
        return cancellation
    }

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}
