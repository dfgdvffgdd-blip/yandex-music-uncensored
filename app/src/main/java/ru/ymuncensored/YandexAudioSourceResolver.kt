package ru.ymuncensored

import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Resolves a Yandex Music track to a short-lived direct audio URL using the
 * authenticated account's download-info endpoint. It does not scrape webpages
 * or bypass DRM/paywalls. The account must be entitled to stream the track.
 */
class YandexAudioSourceResolver(
    private val tokenProvider: () -> String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    data class AudioSource(
        val url: String,
        val mimeType: String,
        val bitrateKbps: Int
    )

    fun resolve(trackId: String): AudioSource {
        require(trackId.isNotBlank()) { "Не указан ID трека." }
        val token = tokenProvider().takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Сначала подключи аккаунт Яндекса.")

        val info = getJson(
            "https://api.music.yandex.net/tracks/$trackId/download-info",
            token
        )
        val options = info.optJSONArray("result")
            ?: throw IllegalStateException("Яндекс не вернул варианты аудиопотока.")
        val allOptions = (0 until options.length()).mapNotNull { options.optJSONObject(it) }
        // Yandex can return 30-second preview variants alongside full tracks.
        // Never silently choose a preview just because it has the highest bitrate.
        val fullLengthCandidates = allOptions
            .filter { !it.optBoolean("preview", false) }
            .filter {
                it.optString("codec") in setOf("mp3", "aac") &&
                    it.optString("downloadInfoUrl").isNotBlank()
            }
            .sortedByDescending { it.optInt("bitrateInKbps") }

        val selected = fullLengthCandidates.firstOrNull()
            ?: run {
                val previewCount = allOptions.count { it.optBoolean("preview", false) }
                if (previewCount > 0) {
                    throw IllegalStateException(
                        "Яндекс выдал только 30-секундные превью для этого трека. " +
                            "Полная версия недоступна этому аккаунту или для этого трека. " +
                            "Проверь подписку Яндекс Плюс и доступность трека."
                    )
                }
                throw IllegalStateException("Яндекс не предоставил полноценный поток MP3/AAC для этого трека.")
            }

        val xmlUrl = selected.getString("downloadInfoUrl")
        val xml = getText(xmlUrl, token)
        val fields = parseDownloadInfo(xml)
        val path = fields.getValue("path")
        val digestInput = "XGRlBW9FXlekgbPrRHuSiA" + path.removePrefix("/") + fields.getValue("s")
        val digest = md5(digestInput)
        val host = fields.getValue("host")
        val ts = fields.getValue("ts")
        val audioUrl = "https://$host/get-mp3/$digest/$ts$path?track-id=$trackId"
        return AudioSource(
            url = audioUrl,
            mimeType = if (selected.optString("codec") == "aac") "audio/aac" else "audio/mpeg",
            bitrateKbps = selected.optInt("bitrateInKbps")
        )
    }

    private fun getJson(url: String, token: String): JSONObject =
        JSONObject(getText(url, token))

    private fun getText(url: String, token: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "OAuth $token")
            .header("Accept", "application/json, application/xml, text/xml, */*")
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Источник Яндекс Музыки ответил HTTP ${response.code}: ${body.take(220)}")
            }
            return body
        }
    }

    private fun parseDownloadInfo(xml: String): Map<String, String> {
        val parser = Xml.newPullParser()
        parser.setInput(xml.reader())
        val result = mutableMapOf<String, String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "host", "path", "ts", "s" -> {
                        val key = parser.name
                        val value = parser.nextText()
                        result[key] = value
                    }
                }
            }
            event = parser.next()
        }
        val required = listOf("host", "path", "ts", "s")
        val missing = required.filter { result[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            throw IllegalStateException("Яндекс вернул неполные данные потока: ${missing.joinToString()}.")
        }
        return result
    }

    private fun md5(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
