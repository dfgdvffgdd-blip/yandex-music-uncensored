package ru.ymuncensored

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class MusicTrack(val id: String, val title: String, val artists: String)
data class DeviceAuthCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val interval: Long,
    val expiresIn: Long
)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
    private val musicToken = mutableStateOf("")
    private val status = mutableStateOf("Подключи Яндекс Музыку, чтобы загрузить лайки.")
    private val busy = mutableStateOf(false)
    private val userCode = mutableStateOf("")
    private val verificationUrl = mutableStateOf("")
    private val tracks = mutableStateOf(listOf<MusicTrack>())

    // Публичные OAuth-реквизиты Android-клиента Яндекс Музыки,
    // используемые в описанном сообществом Device Flow.
    private val musicClientId = "23cabbbdc6cd418abb4b39c32c41195d"
    private val musicClientSecret = "53bc75238f0c4d08a118e51fe9203300"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8B5CF6))) {
                val currentStatus by status
                val isBusy by busy
                val code by userCode
                val verifyUrl by verificationUrl
                val likedTracks by tracks

                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("Yandex Music Uncensored", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text("Подключение Музыки · лайки · поиск совпадений")
                        Spacer(Modifier.height(22.dp))
                        Button(
                            enabled = !isBusy,
                            onClick = { startMusicAuthorization() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (isBusy) "Подключаю…" else "Подключить Яндекс Музыку") }

                        if (code.isNotBlank()) {
                            Spacer(Modifier.height(16.dp))
                            Text("Код подтверждения", style = MaterialTheme.typography.titleMedium)
                            Text(code, style = MaterialTheme.typography.headlineMedium)
                            OutlinedButton(
                                onClick = { openVerificationPage(verifyUrl) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Открыть страницу Яндекса") }
                            Text("Введи этот код на странице Яндекса. Не отправляй его никому.")
                        }

                        if (musicToken.value.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    musicToken.value = ""
                                    tracks.value = emptyList()
                                    userCode.value = ""
                                    status.value = "Подключение сброшено."
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Отключить Яндекс Музыку") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(currentStatus, style = MaterialTheme.typography.bodyMedium)
                        if (likedTracks.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text("Понравившиеся треки", style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                items(likedTracks) { track ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                        Text(track.title, style = MaterialTheme.typography.bodyLarge)
                                        Text(track.artists, style = MaterialTheme.typography.bodySmall)
                                    }
                                    HorizontalDivider()
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Text("Подтверждение проходит на странице Яндекса. Пароль приложение не запрашивает. Токен хранится только в памяти до закрытия приложения.")
                        }
                    }
                }
            }
        }
    }

    private fun startMusicAuthorization() {
        if (busy.value) return
        busy.value = true
        status.value = "Запрашиваю одноразовый код у Яндекса…"
        userCode.value = ""
        verificationUrl.value = ""
        tracks.value = emptyList()

        lifecycleScope.launch {
            try {
                val device = withContext(Dispatchers.IO) { requestDeviceCode() }
                userCode.value = device.userCode
                verificationUrl.value = device.verificationUrl
                status.value = "Открой страницу Яндекса и подтверди вход кодом ниже. Ожидаю подтверждения…"
                openVerificationPage(device.verificationUrl)

                val token = withContext(Dispatchers.IO) { waitForDeviceToken(device) }
                musicToken.value = token
                status.value = "Подключение подтверждено. Проверяю доступ к лайкам…"
                val loaded = withContext(Dispatchers.IO) { loadLiked(token) }
                tracks.value = loaded
                status.value = if (loaded.isEmpty()) {
                    "Яндекс Музыка подключена. Понравившихся треков не найдено."
                } else {
                    "Яндекс Музыка подключена. Загружено треков: ${loaded.size}."
                }
                userCode.value = ""
            } catch (e: Exception) {
                status.value = "Не удалось подключить Яндекс Музыку: ${e.message ?: "неизвестная ошибка"}"
            } finally {
                busy.value = false
            }
        }
    }

    private fun openVerificationPage(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            status.value = "Не удалось открыть страницу автоматически. Нажми ссылку ещё раз."
        }
    }

    private fun requestDeviceCode(): DeviceAuthCode {
        val form = FormBody.Builder()
            .add("client_id", musicClientId)
            .add("device_id", java.util.UUID.randomUUID().toString().replace("-", "").take(10))
            .add("device_name", "YandexMusicUncensoredAndroid")
            .build()
        val request = Request.Builder().url("https://oauth.yandex.ru/device/code").post(form).build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("OAuth HTTP ${response.code}: ${errorText(body)}")
            val json = JSONObject(body)
            return DeviceAuthCode(
                deviceCode = json.getString("device_code"),
                userCode = json.getString("user_code"),
                verificationUrl = json.optString("verification_url", "https://oauth.yandex.ru/device"),
                interval = json.optLong("interval", 5L).coerceAtLeast(2L),
                expiresIn = json.optLong("expires_in", 600L)
            )
        }
    }

    private fun waitForDeviceToken(device: DeviceAuthCode): String {
        val deadline = System.currentTimeMillis() + device.expiresIn * 1000L
        while (System.currentTimeMillis() < deadline) {
            val form = FormBody.Builder()
                .add("grant_type", "device_code")
                .add("code", device.deviceCode)
                .add("client_id", musicClientId)
                .add("client_secret", musicClientSecret)
                .build()
            val request = Request.Builder().url("https://oauth.yandex.ru/token").post(form).build()
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val token = json.optString("access_token")
                    if (token.isNotBlank()) return token
                    throw IllegalStateException("Яндекс не вернул токен.")
                }
                val error = errorText(body)
                if (!error.contains("authorization_pending", ignoreCase = true)) {
                    throw IllegalStateException("OAuth HTTP ${response.code}: $error")
                }
            }
            Thread.sleep(device.interval * 1000L)
        }
        throw IllegalStateException("Время действия кода истекло. Попробуй подключиться ещё раз.")
    }

    private fun errorText(body: String): String {
        return try {
            val json = JSONObject(body)
            json.optString("error_description").ifBlank { json.optString("error").ifBlank { body.take(180) } }
        } catch (_: Exception) {
            body.take(180)
        }
    }

    private fun api(path: String, token: String): JSONObject {
        val request = Request.Builder()
            .url("https://api.music.yandex.net$path")
            .header("Authorization", "OAuth $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("Яндекс Музыка HTTP ${response.code}: ${errorText(body)}")
            return JSONObject(body)
        }
    }

    private fun loadLiked(token: String): List<MusicTrack> {
        val account = api("/account/status", token)
        val uid = account.getJSONObject("result").getJSONObject("account").getLong("uid")
        val likes = api("/users/$uid/likes/tracks", token)
        val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
        if (entries.length() == 0) return emptyList()
        val ids = (0 until minOf(entries.length(), 100)).map { entries.getJSONObject(it).getString("id") }
        val encoded = URLEncoder.encode(ids.joinToString(","), "UTF-8")
        val full = api("/tracks?track-ids=$encoded", token).getJSONArray("result")
        return (0 until full.length()).map { i ->
            val track = full.getJSONObject(i)
            val artists = track.optJSONArray("artists")
            val names = if (artists == null) "" else (0 until artists.length())
                .mapNotNull { artists.optJSONObject(it)?.optString("name") }
                .joinToString(", ")
            MusicTrack(track.optString("id"), track.optString("title", "Без названия"), names)
        }
    }
}
