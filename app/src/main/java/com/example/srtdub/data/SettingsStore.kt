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

const val DEFAULT_STYLE =
    "Giọng trẻ, sáng, nhẹ nhàng nhưng rõ chữ, không kéo dài câu chữ, ngữ điệu Miền Tây tự nhiên"

val MALE_VOICES = listOf("Puck", "Orus")
val FEMALE_VOICES = listOf("Zephyr", "Kore")
val TTS_MODELS = listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-3.1-flash-tts-preview")

data class Settings(
    val apiKey: String = "",
    val maleVoice: String = MALE_VOICES.first(),
    val femaleVoice: String = FEMALE_VOICES.first(),
    val style: String = DEFAULT_STYLE,
    val ttsModel: String = TTS_MODELS.first(),
    val visionModel: String = "gemini-3.8-flash",
    val offline: Boolean = false,
    val offlineMale: String = "Adam",
    val offlineFemale: String = "Ái Hân",
    val offlineSpeed: String = "Nhanh",
)

/** API key được mã hóa AES-GCM bằng khóa nằm trong Android Keystore rồi mới ghi vào DataStore. */
class SettingsStore(private val context: Context) {
    private val kKey = stringPreferencesKey("api_key_enc")
    private val kMale = stringPreferencesKey("male_voice")
    private val kFemale = stringPreferencesKey("female_voice")
    private val kStyle = stringPreferencesKey("style")
    private val kTts = stringPreferencesKey("tts_model")
    private val kVision = stringPreferencesKey("vision_model")

    private val kOffline = stringPreferencesKey("offline")
    private val kOffMale = stringPreferencesKey("offline_male")
    private val kOffFemale = stringPreferencesKey("offline_female")
    private val kOffSpeed = stringPreferencesKey("offline_speed")

    suspend fun load(): Settings {
        val p = context.dataStore.data.first()
        val d = Settings()
        return Settings(
            apiKey = p[kKey]?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty(),
            maleVoice = p[kMale] ?: d.maleVoice,
            femaleVoice = p[kFemale] ?: d.femaleVoice,
            style = p[kStyle] ?: d.style,
            ttsModel = p[kTts] ?: d.ttsModel,
            visionModel = p[kVision] ?: d.visionModel,
            offline = p[kOffline] == "1",
            offlineMale = p[kOffMale] ?: d.offlineMale,
            offlineFemale = p[kOffFemale] ?: d.offlineFemale,
            offlineSpeed = p[kOffSpeed] ?: d.offlineSpeed,
        )
    }

    suspend fun save(s: Settings) {
        context.dataStore.edit {
            it[kKey] = encrypt(s.apiKey.trim())
            it[kMale] = s.maleVoice
            it[kFemale] = s.femaleVoice
            it[kStyle] = s.style
            it[kTts] = s.ttsModel
            it[kVision] = s.visionModel.trim()
            it[kOffline] = if (s.offline) "1" else "0"
            it[kOffMale] = s.offlineMale
            it[kOffFemale] = s.offlineFemale
            it[kOffSpeed] = s.offlineSpeed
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
