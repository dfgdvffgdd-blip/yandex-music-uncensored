package ru.ymuncensored

import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.yandex.authsdk.YandexAuthLoginOptions
import com.yandex.authsdk.YandexAuthOptions
import com.yandex.authsdk.YandexAuthResult
import com.yandex.authsdk.YandexAuthSdk

data class MusicTrack(val id: String, val title: String, val artists: String, val available: Boolean = true, val durationMs: Long = 0L)
data class TrackMatch(val original: MusicTrack, val replacement: MusicTrack?, val catalogTitle: String? = null, val catalogArtists: String? = null, val catalogDurationMs: Long = 0L)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFFCC00))) {
                val scope = rememberCoroutineScope()
                var status by remember { mutableStateOf("Подключи аккаунт Яндекса через официальный способ авторизации.") }
                var busy by remember { mutableStateOf(false) }
                var token by remember { mutableStateOf(readStoredToken()) }
                var tracks by remember { mutableStateOf(listOf<MusicTrack>()) }
                var matches by remember { mutableStateOf(listOf<TrackMatch>()) }
                var matching by remember { mutableStateOf(false) }
                var nativePlayerOpen by remember { mutableStateOf(false) }
                var soundCloudOpen by remember { mutableStateOf(false) }
                var queueIndex by remember { mutableIntStateOf(0) }
                var playerQueueTracks by remember { mutableStateOf<List<MusicTrack>?>(null) }

                val yandexAuthSdk = remember { YandexAuthSdk.create(YandexAuthOptions(this@MainActivity)) }
                val authLauncher = rememberLauncherForActivityResult(contract = yandexAuthSdk.contract) { result ->
                    when (result) {
                        is YandexAuthResult.Success -> {
                            val newToken = result.token.value
                            tracks = emptyList()
                            matches = emptyList()
                            playerQueueTracks = null
                            nativePlayerOpen = false
                            soundCloudOpen = false
                            queueIndex = 0
                            token = newToken
                            secureAuthPreferences().edit().putString("access_token", newToken).apply()
                            scope.launch {
                                status = "Авторизация подтверждена. Загружаю лайки…"
                                try {
                                    val loaded = withContext(Dispatchers.IO) { loadLiked(newToken) }
                                    tracks = loaded.first
                                    status = if (tracks.isEmpty()) loaded.second ?: "Лайки не найдены." else "Подключено. Загружено треков: ${tracks.size}"
                                } catch (e: Exception) {
                                    status = e.message ?: "Не удалось загрузить лайки."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                        is YandexAuthResult.Failure -> {
                            status = "Ошибка авторизации Яндекса: ${result.exception.message ?: "неизвестная ошибка"}"
                            busy = false
                        }
                        YandexAuthResult.Cancelled -> {
                            status = "Вход отменён."
                            busy = false
                        }
                    }
                }

                // Restore the Yandex session after the app process is recreated.
                LaunchedEffect(Unit) {
                    if (token.isNotBlank()) {
                        busy = true
                        status = "Восстанавливаю подключение к Яндекс Музыке…"
                        try {
                            val result = withContext(Dispatchers.IO) { loadLiked(token) }
                            tracks = result.first
                            status = if (tracks.isEmpty()) result.second ?: "Профиль подключён, лайки не найдены." else "Профиль восстановлен. Загружено треков: ${tracks.size}"
                        } catch (e: Exception) {
                            status = "Не удалось восстановить сессию: ${e.message ?: "токен мог истечь"}. Подключи Яндекс заново."
                            secureAuthPreferences().edit().remove("access_token").apply()
                            token = ""
                        } finally {
                            busy = false
                        }
                    }
                }

                Surface(Modifier.fillMaxSize(), color = Color(0xFF101010)) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("KRYLOV", style = MaterialTheme.typography.headlineLarge.copy(letterSpacing = 7.sp), color = Color.White)
                        Spacer(Modifier.height(6.dp))
                        Text("MUSIC TOOLS", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(18.dp))
                        Text("Лайки · поиск похожих версий", color = Color.LightGray)
                        Spacer(Modifier.height(22.dp))
                        Button(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                status = "Открываю безопасную авторизацию Яндекса…"
                                authLauncher.launch(YandexAuthLoginOptions())
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Подключение…" else "Подключить Яндекс Музыку") }

                        if (token.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = {
                                token = ""
                                secureAuthPreferences().edit().remove("access_token").apply()
                                tracks = emptyList()
                                matches = emptyList()
                                playerQueueTracks = null
                                nativePlayerOpen = false
                                soundCloudOpen = false
                                queueIndex = 0
                                status = "Отключено."
                            }, modifier = Modifier.fillMaxWidth()) { Text("Отключить аккаунт") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(status, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        if (tracks.isNotEmpty() && !nativePlayerOpen) {
                            Spacer(Modifier.height(12.dp))
                            Button(
                                enabled = !busy && !matching,
                                onClick = {
                                    queueIndex = 0
                                    playerQueueTracks = tracks
                                    nativePlayerOpen = true
                                    status = "Запускаю нативный плеер…"
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Слушать лайки по порядку") }
                        }
                        if (tracks.isNotEmpty() && !soundCloudOpen && !nativePlayerOpen) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                enabled = !busy && !matching,
                                onClick = {
                                    soundCloudOpen = true
                                    nativePlayerOpen = false
                                    status = "Открываю поиск SoundCloud…"
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Искать и слушать в SoundCloud") }
                        }
                        if (soundCloudOpen && tracks.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            SoundCloudPlayerPanel(
                                tracks = tracks,
                                initialIndex = queueIndex,
                                onClose = { soundCloudOpen = false },
                                onStatus = { status = it }
                            )
                        }
                        if (nativePlayerOpen && tracks.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            NativePlayerPanel(
                                tracks = playerQueueTracks ?: tracks,
                                token = token,
                                initialIndex = queueIndex,
                                onClose = { nativePlayerOpen = false; playerQueueTracks = null },
                                onStatus = { status = it }
                            )
                        }
                        if (tracks.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            Button(
                                enabled = !matching && !busy,
                                onClick = {
                                    scope.launch {
                                        matching = true
                                        matches = emptyList()
                                        try {
                                            val catalog = CommunityVersionCatalog(this@MainActivity, http)
                                            val found = coroutineScope {
                                                // Check up to ten liked tracks concurrently. Community data is metadata only.
                                                val parallelism = 10
                                                val semaphore = Semaphore(parallelism)
                                                val completed = AtomicInteger(0)
                                                tracks.map { track ->
                                                    async(Dispatchers.IO) {
                                                        semaphore.withPermit {
                                                            val communityInfo = catalog.find(track.id)
                                                            val result = findReplacement(track, token, communityInfo)
                                                            val count = completed.incrementAndGet()
                                                            withContext(Dispatchers.Main) {
                                                                status = "Проверено $count из ${tracks.size} треков (до $parallelism одновременно)…"
                                                            }
                                                            TrackMatch(track, result, communityInfo?.title, communityInfo?.artists, communityInfo?.durationMs ?: 0L)
                                                        }
                                                    }
                                                }.awaitAll()
                                            }
                                            matches = found
                                            val count = found.count { it.replacement != null }
                                            val indexed = found.count { !it.catalogTitle.isNullOrBlank() }
                                            status = "Проверка завершена. В базе сообщества есть метаданные для $indexed из ${found.size} треков; точные доступные совпадения в каталоге Яндекса: $count. Отсутствие цензуры не гарантируется."
                                        } catch (e: Exception) {
                                            status = e.message ?: "Не удалось выполнить поиск замен."
                                        } finally {
                                            matching = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (matching) "Ищу совпадения…" else "Найти похожие версии") }
                            Spacer(Modifier.height(8.dp))
                            Text(if (matches.isEmpty()) "Твои лайки (${tracks.size})" else "Результаты проверки", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                if (matches.isEmpty()) {
                                    itemsIndexed(tracks) { index, track ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                                            Text(track.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                            Text(track.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            Text(if (track.available) "Доступен" else "Недоступен — нужна замена", color = if (track.available) Color(0xFF81C784) else Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { playerQueueTracks = tracks; queueIndex = index; nativePlayerOpen = true }) { Text("Слушать") }
                                        }
                                        HorizontalDivider(color = Color.DarkGray)
                                    }
                                } else {
                                    items(matches) { item ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                                            Text(item.original.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                            Text(item.original.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { playerQueueTracks = tracks; queueIndex = tracks.indexOfFirst { it.id == item.original.id }.coerceAtLeast(0); nativePlayerOpen = true }) { Text("Слушать исходную") }
                                            if (!item.catalogTitle.isNullOrBlank()) {
                                                Text("Версия из базы сообщества: ${item.catalogTitle}", color = Color(0xFFFFCC00), style = MaterialTheme.typography.bodyMedium)
                                                if (!item.catalogArtists.isNullOrBlank()) Text(item.catalogArtists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            }
                                            if (item.replacement != null) {
                                                Text("Совпадение найдено в официальном каталоге Яндекса. Проверь версию перед прослушиванием:", color = Color(0xFF81C784), style = MaterialTheme.typography.bodySmall)
                                                Text("${item.replacement.title} — ${item.replacement.artists}", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                                                TextButton(onClick = {
                                                    playerQueueTracks = listOf(item.replacement)
                                                    queueIndex = 0
                                                    nativePlayerOpen = true
                                                }) { Text("Слушать найденную версию в KRYLOV") }
                                            } else if (!item.catalogTitle.isNullOrBlank()) {
                                                Text("В базе есть метаданные, но точная доступная версия в каталоге Яндекса не найдена. Исходный трек не подменён.", color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall)
                                            } else if (item.original.available) {
                                                Text("В базе сообщества совпадение не найдено. Оригинал доступен; наличие цензуры API не сообщает.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            } else {
                                                Text("Совпадение не найдено. Этот трек пока не заменён.", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        HorizontalDivider(color = Color.DarkGray)
                                    }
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

    private fun secureAuthPreferences() = EncryptedSharedPreferences.create(
        this,
        "krylov_auth_secure",
        MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun readStoredToken(): String {
        val secure = runCatching { secureAuthPreferences() }.getOrNull()
        val current = secure?.getString("access_token", null)
        if (!current.isNullOrBlank()) return current
        val legacy = getSharedPreferences("krylov_auth", MODE_PRIVATE).getString("access_token", null)
        if (!legacy.isNullOrBlank() && secure != null) {
            secure.edit().putString("access_token", legacy).apply()
            getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().remove("access_token").apply()
            return legacy
        }
        return ""
    }

    private fun normalizedSoundCloudTrackUrl(rawUrl: String): String? {
        return runCatching {
            val uri = Uri.parse(rawUrl)
            val host = uri.host?.lowercase().orEmpty()
            val parts = uri.pathSegments.filter { it.isNotBlank() }
            if (uri.scheme != "https" ||
                host !in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") ||
                uri.userInfo != null ||
                (uri.port != -1 && uri.port != 443) ||
                parts.size != 2 ||
                parts[0].equals("search", ignoreCase = true)
            ) return@runCatching null
            uri.buildUpon()
                .scheme("https")
                .encodedAuthority("soundcloud.com")
                .clearQuery()
                .fragment(null)
                .build()
                .toString()
        }.getOrNull()
    }

    private fun api(path: String, token: String): JSONObject {
        val request = Request.Builder()
            .url("https://api.music.yandex.net$path")
            .header("Authorization", "OAuth $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("Токен получен, но API Музыки ответило HTTP ${response.code} на запрос $path: ${body.take(300)}")
            return JSONObject(body)
        }
    }

    // Yandex Login ID exposes the numeric account ID independently of Music API settings.
    private fun loadYandexAccountUid(token: String): Long {
        val request = Request.Builder()
            .url("https://login.yandex.ru/info?format=json")
            .header("Authorization", "OAuth $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Не удалось получить ID аккаунта через Яндекс ID: HTTP ${response.code}: ${body.take(200)}")
            }
            return JSONObject(body).optString("id").toLongOrNull() ?: 0L
        }
    }

    private fun findReplacement(original: MusicTrack, token: String, communityInfo: CommunityTrackInfo?): MusicTrack? {
        // Community data is used as metadata only. Playback must resolve through Yandex's official catalog.
        val targetTitle = communityInfo?.title?.takeIf { it.isNotBlank() } ?: original.title
        val targetArtists = communityInfo?.artists?.takeIf { it.isNotBlank() } ?: original.artists
        val targetDurationMs = communityInfo?.durationMs?.takeIf { it > 0L } ?: original.durationMs
        val query = URLEncoder.encode("$targetTitle $targetArtists", "UTF-8")
        val response = api("/search?text=$query&type=track&page=0", token)
        val results = response.optJSONObject("result")
            ?.optJSONObject("tracks")
            ?.optJSONArray("results") ?: return null
        var best: MusicTrack? = null
        var bestScore = 0.0
        for (i in 0 until minOf(results.length(), 50)) {
            val item = results.optJSONObject(i) ?: continue
            val candidateArtists = item.optJSONArray("artists")
            val artistNames = if (candidateArtists == null) "" else (0 until candidateArtists.length())
                .mapNotNull { candidateArtists.optJSONObject(it)?.optString("name") }
                .joinToString(", ")
            val candidate = MusicTrack(
                item.optString("id"),
                item.optString("title", ""),
                artistNames,
                item.optBoolean("available", false),
                item.optLong("durationMs", 0L)
            )
            if (!candidate.available || candidate.id.isBlank() || candidate.id == original.id) continue
            val titleScore = similarity(normalize(targetTitle), normalize(candidate.title))
            val originalArtistNames = targetArtists.split(",").map { normalize(it) }.filter { it.isNotBlank() }
            val candidateArtistNames = candidate.artists.split(",").map { normalize(it) }.filter { it.isNotBlank() }
            val artistScore = originalArtistNames.maxOfOrNull { wanted ->
                candidateArtistNames.maxOfOrNull { actual -> similarity(wanted, actual) } ?: 0.0
            } ?: 0.0
            val durationScore = if (targetDurationMs > 0L && candidate.durationMs > 0L) {
                val difference = kotlin.math.abs(targetDurationMs - candidate.durationMs)
                val tolerance = maxOf(10_000L, (targetDurationMs * 0.08).toLong())
                if (difference > tolerance) continue
                1.0 - difference.toDouble() / tolerance.toDouble()
            } else 0.0
            val score = titleScore * 0.65 + artistScore * 0.25 + durationScore * 0.10
            if (titleScore >= 0.82 && artistScore >= 0.78 && score > bestScore) {
                best = candidate
                bestScore = score
            }
        }
        return best
    }

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in a.indices) {
            current[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + cost)
            }
            for (j in previous.indices) previous[j] = current[j]
        }
        return 1.0 - previous[b.length].toDouble() / maxOf(a.length, b.length)
    }

    private fun loadLiked(token: String): Pair<List<MusicTrack>, String?> {
        // Music API may omit the UID from account/status. Resolve the same account's
        // numeric ID through the official Yandex ID user-info endpoint instead.
        val account = api("/account/status", token)
        val statusResult = account.optJSONObject("result")
        val statusAccount = statusResult?.optJSONObject("account")
        var uid = statusAccount?.optLong("uid", 0L) ?: 0L
        if (uid <= 0L) {
            uid = loadYandexAccountUid(token)
        }
        if (uid <= 0L) {
            throw IllegalStateException(
                "Не удалось определить числовой ID аккаунта: его нет в /account/status и Яндекс ID не вернул поле id."
            )
        }
        // Read every liked-tracks page, stopping safely if the API repeats a page.
        val ids = mutableListOf<String>()
        val seenPages = mutableSetOf<String>()
        for (page in 0 until 100) {
            val likes = api("/users/$uid/likes/tracks?page=$page", token)
            val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
            if (entries.length() == 0) break
            val pageIds = (0 until entries.length()).mapNotNull { index ->
                entries.optJSONObject(index)?.optString("id")?.takeIf { it.isNotBlank() }
            }
            if (pageIds.isEmpty() || !seenPages.add(pageIds.joinToString(","))) break
            ids.addAll(pageIds)
        }
        val orderedIds = ids.distinct()
        if (orderedIds.isEmpty()) return Pair(emptyList(), "Аккаунт подключён, но список «Мне нравится» пуст.")

        // Fetch details in batches and reconstruct the original likes order.
        val tracksById = mutableMapOf<String, MusicTrack>()
        for (batch in orderedIds.chunked(50)) {
            val encoded = URLEncoder.encode(batch.joinToString(","), "UTF-8")
            val full = api("/tracks?track-ids=$encoded&page=0", token).getJSONArray("result")
            for (i in 0 until full.length()) {
                val track = full.optJSONObject(i) ?: continue
                val artists = track.optJSONArray("artists")
                val names = if (artists == null) "" else (0 until artists.length())
                    .mapNotNull { artists.optJSONObject(it)?.optString("name") }
                    .joinToString(", ")
                val id = track.optString("id")
                if (id.isNotBlank()) {
                    tracksById[id] = MusicTrack(id, track.optString("title", "Без названия"), names, track.optBoolean("available", true), track.optLong("durationMs", 0L))
                }
            }
        }
        val result = orderedIds.mapNotNull { id -> tracksById[id] }
        return Pair(result, null)
    }
}
