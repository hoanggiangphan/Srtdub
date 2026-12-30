package com.example.srtdub.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore("settings")

/** Tên nhịp đọc -> hệ số rút ngắn thời lượng model dự đoán. */
val PACES = linkedMapOf("Chậm" to 0.95, "Vừa" to 1.0, "Gọn" to 1.08, "Rất gọn" to 1.15)

data class Settings(
    val apiKey: String = "",
    val visionModel: String = "gemini-3.8-flash",
    val maleVoice: String = "Adam",
    val femaleVoice: String = "Ái Hân",
    val speed: String = "Nhanh",
    val pace: String = "Gọn",
)

/** API key được mã hóa AES-GCM bằng khóa nằm trong Android Keystore rồi mới ghi vào DataStore. */
class SettingsStore(private val context: Context) {
    private val kKey = stringPreferencesKey("api_key_enc")
    private val kMale = stringPreferencesKey("offline_male")
    private val kFemale = stringPreferencesKey("offline_female")
    private val kSpeed = stringPreferencesKey("offline_speed")
    private val kPace = stringPreferencesKey("pace")
    private val kVision = stringPreferencesKey("vision_model")

    suspend fun load(): Settings {
        val p = context.dataStore.data.first()
        val d = Settings()
        return Settings(
            apiKey = p[kKey]?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty(),
            visionModel = p[kVision] ?: d.visionModel,
            maleVoice = p[kMale] ?: d.maleVoice,
            femaleVoice = p[kFemale] ?: d.femaleVoice,
            speed = p[kSpeed] ?: d.speed,
            pace = p[kPace] ?: d.pace,
        )
    }

    suspend fun save(s: Settings) {
        context.dataStore.edit {
            it[kKey] = encrypt(s.apiKey.trim())
            it[kVision] = s.visionModel.trim()
            it[kMale] = s.maleVoice
            it[kFemale] = s.femaleVoice
            it[kSpeed] = s.speed
            it[kPace] = s.pace
        }
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(data: String): String {
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
        return String(c.doFinal(bytes, 12, bytes.size - 12))
    }

    private companion object { const val ALIAS = "srtdub_api_key" }
}
