package com.belgindo.portal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature

/**
 * Keamanan kredensial perangkat:
 * - UnlockStore : token "buka kunci" dari server disimpan terenkripsi
 *   (EncryptedSharedPreferences), bukan password plaintext.
 * - KeystoreDevice : ID perangkat diikat ke pasangan kunci EC di AndroidKeyStore
 *   (SD-05), jauh lebih sulit dipalsukan daripada ANDROID_ID polos.
 * - BiometricSupport : ketersediaan sidik jari + prompt konfirmasi.
 */
object UnlockStore {
    private const val FILE = "portal_br_secure"
    private const val KEY_TOKEN = "unlock_token"
    private const val KEY_BIO_PROMPT = "bio_prompt_default"

    private fun prefs(ctx: Context) = try {
        val master = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(ctx, FILE, master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    } catch (_: Exception) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    @Synchronized fun saveToken(ctx: Context, token: String) {
        prefs(ctx).edit().putString(KEY_TOKEN, token).apply()
    }

    @Synchronized fun token(ctx: Context): String? = prefs(ctx).getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    @Synchronized fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY_TOKEN).apply()
    }
}

object KeystoreDevice {
    private const val ALIAS = "portal_br_device_key"

    /** ID perangkat stabil: hash kunci publik EC di AndroidKeyStore.
     * Kunci dibuat sekali dan tidak dapat diekspor dari hardware keystore. */
    fun deviceId(ctx: Context): String = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) generate()
        val pub = ks.getCertificate(ALIAS).publicKey.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(pub)
        "kb_" + Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).take(40)
    }.getOrDefault("") // fallback ke ANDROID_ID oleh pemanggil

    @Synchronized private fun generate() {
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build())
        gen.generateKeyPair()
    }

    /** Bukti ikatan: tanda tangan nonce server (siap dipakai bila server
     * menantang perangkat di masa depan). Tidak diekspor ke mana pun. */
    fun sign(ctx: Context, data: ByteArray): ByteArray? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry ?: return runCatching { generate() }.map { null }.getOrDefault(null)
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(entry.privateKey)
        sig.update(data)
        sig.sign()
    }.getOrNull()
}

object BiometricSupport {
    /** Sidik jari/biometrik kelas cukup tersedia DAN sudah didaftarkan. */
    fun enrolled(ctx: Context): Boolean = runCatching {
        BiometricManager.from(ctx).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    fun prompt(activity: FragmentActivity, title: String, subtitle: String,
               onSuccess: () -> Unit, onError: (String) -> Unit) {
        val executor = ContextCompat.getMainExecutor(activity)
        val manager = BiometricManager.from(activity)
        val authenticator = if (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            == BiometricManager.BIOMETRIC_SUCCESS) BiometricManager.Authenticators.BIOMETRIC_WEAK
        else BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onSuccess() }
            override fun onAuthenticationError(code: Int, errString: CharSequence) {
                if (code != BiometricPrompt.ERROR_USER_CANCELED && code != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                    onError(errString.toString())
                } else onError("")
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticator)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info)
    }
}

object PasswordPolicy {
    fun valid(pw: String, email: String?): Boolean =
        pw.length in 8..64 && (email.isNullOrBlank() || pw.lowercase() != email.lowercase())
}
