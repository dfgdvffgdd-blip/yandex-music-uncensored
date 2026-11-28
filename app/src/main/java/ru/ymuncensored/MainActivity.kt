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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val MUSIC_CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d"
private const val MUSIC_CLIENT_SECRET = "53bc75238f0c4d08a118e51fe9203300"
private const val OAUTH_BASE = "https://oauth.yandex.ru"

data class MusicTrack(val id: String, val title: String, val artists: String)
data class DeviceLogin(val deviceCode: String, val userCode: String, val verificationUrl: String, val interval: Int, val expiresIn: Int)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFFCC00))) {
                val scope = rememberCoroutineScope()
                var status by remember { mutableStateOf("Подключи Яндекс Музыку через безопасное подтверждение на сайте Яндекса.") }
                var busy by remember { mutableStateOf(false) }
                var login by remember { mutableStateOf<DeviceLogin?>(null) }
                var token by remember { mutableStateOf("") }
                var tracks by remember { mutableStateOf(listOf<MusicTrack>()) }

                fun openVerificationPage() {
                    val url = login?.verificationUrl ?: "https://oauth.yandex.ru/device"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }

                Surface(Modifier.fillMaxSize(), color = Color(0xFF101010)) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("Yandex Music Uncensored", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Text("Лайки · поиск совпадений · интерфейс в стиле Яндекс Музыки", color = Color.LightGray)
                        Spacer(Modifier.height(22.dp))
                        Button(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    login = null
                                    tracks = emptyList()
                                    token = ""
                                    status = "Запрашиваю код авторизации у Яндекса…"
                                    try {
                                        val code = withContext(Dispatchers.IO) { requestDeviceCode() }
                                        login = code
                                        status = "Открой страницу Яндекса, введи код ниже и подтверди доступ. После подтверждения приложение продолжит автоматически."
                                        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
                                        var received: String? = null
                                        while (System.currentTimeMillis() < deadline && received == null) {
                                            delay(code.interval.coerceAtLeast(5) * 1000L)
                                            received = withContext(Dispatchers.IO) { pollDeviceToken(code.deviceCode) }
                                        }
                                        val finalToken = received ?: throw IllegalStateException("Время действия кода истекло. Нажми «Подключить» и попробуй ещё раз.")
                                        token = finalToken
                                        login = null
                                        status = "Токен получен. Проверяю доступ к аккаунту и загружаю лайки…"
                                        val result = withContext(Dispatchers.IO) { loadLiked(finalToken) }
                                        tracks = result.first
                                        status = if (tracks.isEmpty()) result.second ?: "Лайки не найдены." else "Подключено. Загружено треков: ${tracks.size}"
                                    } catch (e: Exception) {
                                        status = e.message ?: "Не удалось подключиться к Яндекс Музыке."
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Ожидаю подтверждения…" else "Подключить Яндекс Музыку") }

                        login?.let { code ->
                            Spacer(Modifier.height(18.dp))
                            Text("Код подтверждения", color = Color.LightGray)
                            Text(code.userCode, style = MaterialTheme.typography.headlineLarge, color = Color(0xFFFFCC00))
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { openVerificationPage() }, modifier = Modifier.fillMaxWidth()) {
                                Text("Открыть страницу подтверждения")
                            }
                            Text("На странице Яндекса введи этот код и разреши доступ. Не отправляй код другим людям.", color = Color.LightGray)
                        }

                        if (token.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = {
                                token = ""
                                login = null
                                tracks = emptyList()
                                status = "Отключено."
                            }, modifier = Modifier.fillMaxWidth()) { Text("Отключить аккаунт") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(status, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        if (tracks.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text("Понравившиеся треки", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                items(tracks) { track ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                                        Text(track.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                        Text(track.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                    HorizontalDivider(color = Color.DarkGray)
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Text("Пароль Яндекса приложение не запрашивает. Токен используется только для запросов к api.music.yandex.net и не показывается на экране.", color = Color.Gray)
                        }
                    }
                }
            }
        }
    }

    private fun requestDeviceCode(): DeviceLogin {
        val body = FormBody.Builder()
            .add("client_id", MUSIC_CLIENT_ID)
            .add("device_id", UUID.randomUUID().toString())
            .add("device_name", "YandexMusicUncensored Android")
            .build()
        val request = Request.Builder().url("$OAUTH_BASE/device/code").post(body).build()
        try {
            http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("Яндекс OAuth (запрос кода): HTTP ${response.code}. $raw")
            val json = JSONObject(raw)
            return DeviceLogin(
                json.getString("device_code"),
                json.getString("user_code"),
                json.optString("verification_url", "$OAUTH_BASE/device"),
                json.optInt("interval", 5),
                json.optInt("expires_in", 300)
            )
            }
        } catch (e: SocketTimeoutException) {
            throw IllegalStateException("Тайм-аут при запросе кода у oauth.yandex.ru/device/code. Проверь соединение и повтори попытку.", e)
        }
    }

    private fun pollDeviceToken(deviceCode: String): String? {
        val body = FormBody.Builder()
            .add("grant_type", "device_code")
            .add("code", deviceCode)
            .add("client_id", MUSIC_CLIENT_ID)
            .add("client_secret", MUSIC_CLIENT_SECRET)
            .build()
        val request = Request.Builder().url("$OAUTH_BASE/token").post(body).build()
        try {
            http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (response.isSuccessful && json != null && json.has("access_token")) {
                return json.getString("access_token")
            }
            val error = json?.optString("error").orEmpty()
            if (error == "authorization_pending") return null
            if (error == "slow_down") return null
            val description = json?.optString("error_description").orEmpty()
            if (description.isNotBlank()) throw IllegalStateException("Авторизация Яндекса: $description ($error)")
            if (!response.isSuccessful) throw IllegalStateException("Ошибка OAuth HTTP ${response.code}: $raw")
            return null
            }
        } catch (e: SocketTimeoutException) {
            // A temporary timeout while polling must not abort the device authorization flow.
            // The caller will wait for the next polling interval and try again until the code expires.
            return null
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
            if (!response.isSuccessful) throw IllegalStateException("Токен получен, но API Музыки ответило HTTP ${response.code}: ${body.take(300)}")
            return JSONObject(body)
        }
    }

    private fun loadLiked(token: String): Pair<List<MusicTrack>, String?> {
        val account = api("/account/status", token)
        val uid = account.getJSONObject("result").getJSONObject("account").getLong("uid")
        val likes = api("/users/$uid/likes/tracks", token)
        val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
        if (entries.length() == 0) return Pair(emptyList(), "Аккаунт подключён, но список «Мне нравится» пуст.")
        val ids = (0 until minOf(entries.length(), 100)).map { entries.getJSONObject(it).getString("id") }
        val encoded = URLEncoder.encode(ids.joinToString(","), "UTF-8")
        val full = api("/tracks?track-ids=$encoded", token).getJSONArray("result")
        val result = (0 until full.length()).map { i ->
            val track = full.getJSONObject(i)
            val artists = track.optJSONArray("artists")
            val names = if (artists == null) "" else (0 until artists.length())
                .mapNotNull { artists.optJSONObject(it)?.optString("name") }
                .joinToString(", ")
            MusicTrack(track.optString("id"), track.optString("title", "Без названия"), names)
        }
        return Pair(result, null)
    }
}
