package ru.ymuncensored

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.yandex.authsdk.YandexAuthLoginOptions
import com.yandex.authsdk.YandexAuthOptions
import com.yandex.authsdk.YandexAuthResult
import com.yandex.authsdk.YandexAuthSdk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class MusicTrack(val id: String, val title: String, val artists: String)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
    private val oauthToken = mutableStateOf("")
    private val authMessage = mutableStateOf("Войди через Яндекс, чтобы продолжить.")
    private lateinit var yandexLauncher: ActivityResultLauncher<YandexAuthLoginOptions>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val yandexSdk = YandexAuthSdk.create(YandexAuthOptions(this))
        yandexLauncher = registerForActivityResult(yandexSdk.contract) { result ->
            when (result) {
                is YandexAuthResult.Success -> {
                    // Токен хранится только в памяти приложения.
                    oauthToken.value = result.token.value
                    authMessage.value = "Вход через Яндекс выполнен. Проверяю доступ к Яндекс Музыке…"
                }
                is YandexAuthResult.Failure -> {
                    authMessage.value = "Не удалось войти: ${result.exception.message ?: "ошибка авторизации"}"
                }
                YandexAuthResult.Cancelled -> {
                    authMessage.value = "Вход отменён. Нажми кнопку, когда будешь готов."
                }
            }
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8B5CF6))) {
                val token by oauthToken
                val status by authMessage
                var busy by remember { mutableStateOf(false) }
                var tracks by remember { mutableStateOf(listOf<MusicTrack>()) }

                LaunchedEffect(token) {
                    authMessage.value = authMessage.value
                    if (token.isNotBlank()) {
                        busy = true
                        val result = withContext(Dispatchers.IO) { loadLiked(token) }
                        busy = false
                        if (result.first != null) {
                            tracks = result.first!!
                            authMessage.value = "Загружено треков: ${tracks.size}"
                        } else {
                            authMessage.value = "Вход в Яндекс ID успешен, но доступ к API Музыки не подтверждён. ${result.second ?: ""} OAuth Яндекс ID сам по себе не гарантирует доступ к лайкам."
                        }
                    } else {
                        tracks = emptyList()
                    }
                }

                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("Yandex Music Uncensored", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text("Лайки · поиск совпадений · стиль Яндекс Музыки")
                        Spacer(Modifier.height(22.dp))
                        Button(
                            enabled = !busy,
                            onClick = {
                                authMessage.value = "Открываю официальную авторизацию Яндекса…"
                                yandexLauncher.launch(YandexAuthLoginOptions())
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Проверяю доступ…" else "Войти через Яндекс") }

                        if (token.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    oauthToken.value = ""
                                    authMessage.value = "Выход выполнен."
                                    tracks = emptyList()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Выйти из аккаунта") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                        if (tracks.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text("Понравившиеся треки", style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                items(tracks) { track ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                        Text(track.title, style = MaterialTheme.typography.bodyLarge)
                                        Text(track.artists, style = MaterialTheme.typography.bodySmall)
                                    }
                                    HorizontalDivider()
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Text("Авторизация проходит на стороне Яндекса. Пароль приложение не видит и не запрашивает. Токен не отправляй никому.")
                        }
                    }
                }
            }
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
            if (!response.isSuccessful) throw IllegalStateException("Яндекс Музыка ответила HTTP ${response.code}.")
            return JSONObject(body)
        }
    }

    private fun loadLiked(token: String): Pair<List<MusicTrack>?, String?> {
        return try {
            val account = api("/account/status", token)
            val uid = account.getJSONObject("result").getJSONObject("account").getLong("uid")
            val likes = api("/users/$uid/likes/tracks", token)
            val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
            if (entries.length() == 0) return Pair(emptyList(), "В аккаунте пока нет понравившихся треков.")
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
            Pair(result, null)
        } catch (e: Exception) {
            Pair(null, e.message ?: "Не удалось получить понравившиеся треки.")
        }
    }
}
