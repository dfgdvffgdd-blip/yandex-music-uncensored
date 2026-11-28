package ru.ymuncensored

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class MusicTrack(val id: String, val title: String, val artists: String)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private fun securePrefs() = EncryptedSharedPreferences.create(
        this,
        "ym_secure",
        MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = securePrefs()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF8B5CF6))) {
                var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
                var status by remember { mutableStateOf("Вставь OAuth-токен Яндекса, чтобы подключить аккаунт.") }
                var busy by remember { mutableStateOf(false) }
                var tracks by remember { mutableStateOf(listOf<MusicTrack>()) }
                var connected by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("Yandex Music Uncensored", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text("Лайки · поиск совпадений · стиль Яндекс Музыки")
                        Spacer(Modifier.height(18.dp))
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Токен Яндекс Музыки") },
                            placeholder = { Text("Вставь музыкальный токен") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            enabled = !busy && token.isNotBlank(),
                            onClick = {
                                busy = true
                                status = "Проверяю подключение…"
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { loadLiked(token.trim()) }
                                    busy = false
                                    if (result.first != null) {
                                        prefs.edit().putString("token", token.trim()).apply()
                                        connected = true
                                        tracks = result.first!!
                                        status = "Подключено. Загружено треков: ${tracks.size}"
                                    } else {
                                        connected = false
                                        status = result.second ?: "Не удалось подключиться."
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Подключаю…" else "Подключить и загрузить лайки") }

                        Spacer(Modifier.height(12.dp))
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                        if (connected) {
                            Spacer(Modifier.height(12.dp))
                            Text("Найденные понравившиеся треки", style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                items(tracks) { track ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                        Text(track.title, style = MaterialTheme.typography.bodyLarge)
                                        Text(track.artists, style = MaterialTheme.typography.bodySmall)
                                    }
                                    HorizontalDivider()
                                }
                            }
                            Text("Следующий этап: поиск точных нецензурированных совпадений. Автоматически менять лайки без проверки совпадений приложение пока не будет.")
                        } else {
                            Spacer(Modifier.weight(1f))
                            Text("Нужен именно токен Яндекс Музыки. Client ID и Client secret из Яндекс OAuth не подходят. Токен хранится на устройстве в зашифрованном хранилище — никому его не отправляй.")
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
            if (!response.isSuccessful) throw IllegalStateException("Яндекс вернул HTTP ${response.code}. Проверь токен и доступ аккаунта.")
            return JSONObject(body)
        }
    }

    private fun loadLiked(token: String): Pair<List<MusicTrack>?, String?> {
        return try {
            val account = api("/account/status", token)
            val uid = account.getJSONObject("result").getJSONObject("account").getLong("uid")
            val likes = api("/users/$uid/likes/tracks", token)
            val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
            if (entries.length() == 0) return Pair(emptyList(), "Подключено. В понравившихся пока нет треков.")
            val ids = (0 until minOf(entries.length(), 100)).map { entries.getJSONObject(it).getString("id") }
            val encoded = URLEncoder.encode(ids.joinToString(","), "UTF-8")
            val full = api("/tracks?track-ids=$encoded", token).getJSONArray("result")
            val result = (0 until full.length()).map { i ->
                val t = full.getJSONObject(i)
                val artists = t.optJSONArray("artists")
                val artistNames = if (artists == null) "" else (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name") }.joinToString(", ")
                MusicTrack(t.optString("id"), t.optString("title", "Без названия"), artistNames)
            }
            Pair(result, null)
        } catch (e: Exception) {
            Pair(null, e.message ?: "Ошибка подключения к Яндекс Музыке.")
        }
    }
}
