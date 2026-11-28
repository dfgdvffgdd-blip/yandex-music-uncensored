package ru.ymuncensored

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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

data class MusicTrack(val id: String, val title: String, val artists: String, val available: Boolean = true)
data class TrackMatch(val original: MusicTrack, val replacement: MusicTrack?)
data class DeviceLogin(val deviceCode: String, val userCode: String, val verificationUrl: String, val interval: Int, val expiresIn: Int)

private class OAuthSlowDownException : Exception()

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
                var token by remember { mutableStateOf(getSharedPreferences("krylov_auth", MODE_PRIVATE).getString("access_token", "").orEmpty()) }
                var tracks by remember { mutableStateOf(listOf<MusicTrack>()) }
                var matches by remember { mutableStateOf(listOf<TrackMatch>()) }
                var matching by remember { mutableStateOf(false) }
                var embeddedQuery by remember { mutableStateOf("") }
                var queueIndex by remember { mutableIntStateOf(0) }
                var selectedSoundCloudUrl by remember { mutableStateOf("") }
                var savedSoundCloudUrls by remember {
                    mutableStateOf(runCatching {
                        val json = JSONObject(getSharedPreferences("krylov_soundcloud", MODE_PRIVATE).getString("selected_tracks", "{}").orEmpty())
                        json.keys().asSequence().associateWith { key -> json.getString(key) }
                    }.getOrDefault(emptyMap()))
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
                            getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().remove("access_token").apply()
                            token = ""
                        } finally {
                            busy = false
                        }
                    }
                }

                fun openVerificationPage() {
                    val url = login?.verificationUrl ?: "https://oauth.yandex.ru/device"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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
                                scope.launch {
                                    busy = true
                                    login = null
                                    tracks = emptyList()
                                    matches = emptyList()
                                    embeddedQuery = ""
                                    selectedSoundCloudUrl = ""
                                    queueIndex = 0
                                    getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().remove("access_token").apply()
                                    token = ""
                                    status = "Запрашиваю код авторизации у Яндекса…" 
                                    try {
                                        val code = withContext(Dispatchers.IO) { requestDeviceCode() }
                                        login = code
                                        status = "Открой страницу Яндекса, введи код ниже и подтверди доступ. После подтверждения приложение продолжит автоматически."
                                        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
                                        var received: String? = null
                                        var pollingInterval = code.interval.coerceAtLeast(5)
                                        while (System.currentTimeMillis() < deadline && received == null) {
                                            delay(pollingInterval * 1000L)
                                            received = try {
                                                withContext(Dispatchers.IO) { pollDeviceToken(code.deviceCode) }
                                            } catch (_: OAuthSlowDownException) {
                                                pollingInterval += 5
                                                null
                                            }
                                        }
                                        val finalToken = received ?: throw IllegalStateException("Время действия кода истекло. Нажми «Подключить» и попробуй ещё раз.")
                                        token = finalToken
                                        getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().putString("access_token", finalToken).apply()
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
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Код Яндекса", code.userCode))
                                    Toast.makeText(this@MainActivity, "Код скопирован", Toast.LENGTH_SHORT).show()
                                }, modifier = Modifier.weight(1f)) {
                                    Text("Скопировать код")
                                }
                                OutlinedButton(onClick = { openVerificationPage() }, modifier = Modifier.weight(1f)) {
                                    Text("Открыть Яндекс")
                                }
                            }
                            Text("Введи скопированный код на странице Яндекса и подтверди доступ. Код действует ограниченное время и предназначен только для этого входа.", color = Color.LightGray)
                        }

                        if (token.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = {
                                token = ""
                                getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().remove("access_token").apply()
                                login = null
                                tracks = emptyList()
                                matches = emptyList()
                                embeddedQuery = ""
                                selectedSoundCloudUrl = ""
                                queueIndex = 0
                                status = "Отключено."
                            }, modifier = Modifier.fillMaxWidth()) { Text("Отключить аккаунт") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(status, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        if (tracks.isNotEmpty() && embeddedQuery.isBlank() && selectedSoundCloudUrl.isBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Button(
                                enabled = !busy && !matching,
                                onClick = {
                                    queueIndex = 0
                                    val firstTrack = tracks.first()
                                    embeddedQuery = firstTrack.title + " " + firstTrack.artists
                                    selectedSoundCloudUrl = savedSoundCloudUrls[firstTrack.id].orEmpty()
                                    status = if (selectedSoundCloudUrl.isBlank()) "Ищу первую песню в SoundCloud. Выбери подходящую версию в результатах." else "Загружаю сохранённую первую песню…"
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Слушать лайки по порядку") }
                        }
                        if (embeddedQuery.isNotBlank() || selectedSoundCloudUrl.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text("SOUNDCLOUD · ВСТРОЕННОЕ ВОСПРОИЗВЕДЕНИЕ", color = Color(0xFFFFCC00), style = MaterialTheme.typography.labelSmall)
                            Text("Очередь: ${queueIndex + 1} / ${tracks.size} · ${tracks.getOrNull(queueIndex)?.title.orEmpty()}", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = queueIndex > 0, onClick = {
                                    queueIndex -= 1
                                    val track = tracks[queueIndex]
                                    embeddedQuery = "${track.title} ${track.artists}"
                                    selectedSoundCloudUrl = savedSoundCloudUrls[track.id].orEmpty()
                                    status = if (selectedSoundCloudUrl.isBlank()) "Выбери версию SoundCloud для предыдущего трека." else "Загружаю сохранённую версию…"
                                }, modifier = Modifier.weight(1f)) { Text("Предыдущий") }
                                OutlinedButton(enabled = queueIndex < tracks.lastIndex, onClick = {
                                    queueIndex += 1
                                    val track = tracks[queueIndex]
                                    embeddedQuery = "${track.title} ${track.artists}"
                                    selectedSoundCloudUrl = savedSoundCloudUrls[track.id].orEmpty()
                                    status = if (selectedSoundCloudUrl.isBlank()) "Выбери найденную версию SoundCloud для следующего трека." else "Загружаю сохранённую версию…"
                                }, modifier = Modifier.weight(1f)) { Text("Следующий") }
                            }
                            OutlinedButton(
                                onClick = {
                                    embeddedQuery = ""
                                    selectedSoundCloudUrl = ""
                                    status = "Плеер закрыт. Очередь сохранена."
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Закрыть плеер") }
                            if (selectedSoundCloudUrl.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        tracks.getOrNull(queueIndex)?.let { current ->
                                            val updated = savedSoundCloudUrls - current.id
                                            savedSoundCloudUrls = updated
                                            getSharedPreferences("krylov_soundcloud", MODE_PRIVATE).edit()
                                                .putString("selected_tracks", JSONObject(updated).toString()).apply()
                                        }
                                        selectedSoundCloudUrl = ""
                                        val current = tracks.getOrNull(queueIndex)
                                        embeddedQuery = current?.let { "${it.title} ${it.artists}" }.orEmpty()
                                        status = "Ищу другую версию. Выбери подходящий трек в результатах."
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Найти другую версию") }
                            }
                            key(embeddedQuery, selectedSoundCloudUrl) {
                                AndroidView(
                                    modifier = Modifier.fillMaxWidth().height(260.dp),
                                    factory = { context ->
                                        WebView(context).apply {
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.mediaPlaybackRequiresUserGesture = false
                                            settings.setSupportMultipleWindows(false)
                                            settings.javaScriptCanOpenWindowsAutomatically = false
                                            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                            webChromeClient = WebChromeClient()
                                            addJavascriptInterface(object {
                                                private var finishHandled = false

                                                @JavascriptInterface fun onSoundCloudReady() {
                                                    finishHandled = false
                                                    scope.launch { status = "Плеер SoundCloud готов к воспроизведению." }
                                                }
                                                @JavascriptInterface fun onSoundCloudPlay() {
                                                    scope.launch { status = "Воспроизводится выбранная версия SoundCloud." }
                                                }
                                                @JavascriptInterface fun onSoundCloudPause() {
                                                    scope.launch { status = "Воспроизведение приостановлено." }
                                                }
                                                @JavascriptInterface fun onSoundCloudError(message: String) {
                                                    scope.launch { status = "SoundCloud не смог загрузить трек: $message" }
                                                }
                                                @JavascriptInterface fun onSoundCloudSelected(url: String) {
                                                    val trackUrl = normalizedSoundCloudTrackUrl(url) ?: return
                                                    scope.launch {
                                                        selectedSoundCloudUrl = trackUrl
                                                        tracks.getOrNull(queueIndex)?.let { current ->
                                                            val updated = savedSoundCloudUrls + (current.id to trackUrl)
                                                            savedSoundCloudUrls = updated
                                                            getSharedPreferences("krylov_soundcloud", MODE_PRIVATE).edit()
                                                                .putString("selected_tracks", JSONObject(updated).toString()).apply()
                                                        }
                                                        status = "Версия SoundCloud выбрана и сохранена. Запускаю воспроизведение…"
                                                    }
                                                }
                                                @JavascriptInterface fun onSoundCloudEnded() {
                                                    if (finishHandled) return
                                                    finishHandled = true
                                                    scope.launch {
                                                        if (queueIndex < tracks.lastIndex) {
                                                            queueIndex += 1
                                                            val nextTrack = tracks[queueIndex]
                                                            embeddedQuery = "${nextTrack.title} ${nextTrack.artists}"
                                                            selectedSoundCloudUrl = savedSoundCloudUrls[nextTrack.id].orEmpty()
                                                            status = if (selectedSoundCloudUrl.isBlank()) "Трек закончился. Выбери версию SoundCloud для следующего лайка." else "Переключаюсь на следующий трек…"
                                                        } else {
                                                            status = "Очередь лайков закончилась."
                                                            selectedSoundCloudUrl = ""
                                                            embeddedQuery = ""
                                                        }
                                                    }
                                                }
                                            }, "Krylov")
                                            webViewClient = object : WebViewClient() {
                                                override fun onPageFinished(view: WebView, url: String) {
                                                    super.onPageFinished(view, url)
                                                    if (selectedSoundCloudUrl.isBlank()) {
                                                        view.evaluateJavascript("""
                                                            (function() {
                                                              if (window.__krylovSoundCloudHook) return;
                                                              window.__krylovSoundCloudHook = true;
                                                              document.addEventListener('click', function(event) {
                                                                var anchor = event.target && event.target.closest ? event.target.closest('a[href]') : null;
                                                                if (!anchor) return;
                                                                try {
                                                                  var target = new URL(anchor.href, location.href);
                                                                  var parts = target.pathname.split('/').filter(Boolean);
                                                                  if ((target.hostname === 'soundcloud.com' || target.hostname === 'www.soundcloud.com' || target.hostname === 'm.soundcloud.com') &&
                                                                      parts.length === 2 && parts[0] !== 'search' && window.Krylov) {
                                                                    event.preventDefault();
                                                                    event.stopPropagation();
                                                                    window.Krylov.onSoundCloudSelected(target.origin + target.pathname);
                                                                  }
                                                                } catch (e) {}
                                                              }, true);
                                                            })();
                                                        """.trimIndent(), null)
                                                    }
                                                }
                                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                                    if (!request.isForMainFrame) return false
                                                    val trackUrl = normalizedSoundCloudTrackUrl(request.url.toString())
                                                    if (trackUrl != null) {
                                                        selectedSoundCloudUrl = trackUrl
                                                        tracks.getOrNull(queueIndex)?.let { current ->
                                                            val updated = savedSoundCloudUrls + (current.id to trackUrl)
                                                            savedSoundCloudUrls = updated
                                                            getSharedPreferences("krylov_soundcloud", MODE_PRIVATE).edit()
                                                                .putString("selected_tracks", JSONObject(updated).toString()).apply()
                                                        }
                                                        status = "Версия SoundCloud выбрана и сохранена для этого лайка. Загружаю плеер…"
                                                        return true
                                                    }
                                                    return false
                                                }
                                            }
                                            if (selectedSoundCloudUrl.isNotBlank()) {
                                                loadDataWithBaseURL("https://w.soundcloud.com", SoundCloudEmbed.html(selectedSoundCloudUrl), "text/html", "UTF-8", null)
                                            } else {
                                                loadUrl("https://m.soundcloud.com/search/sounds?q=${Uri.encode(embeddedQuery)}")
                                            }
                                        }
                                    },
                                    update = { view ->
                                        val target = if (selectedSoundCloudUrl.isNotBlank()) "embed:${selectedSoundCloudUrl}" else "search:${embeddedQuery}"
                                        if (view.tag != target) {
                                            view.tag = target
                                            if (selectedSoundCloudUrl.isNotBlank()) {
                                                view.loadDataWithBaseURL("https://w.soundcloud.com", SoundCloudEmbed.html(selectedSoundCloudUrl), "text/html", "UTF-8", null)
                                            } else {
                                                view.loadUrl("https://m.soundcloud.com/search/sounds?q=${Uri.encode(embeddedQuery)}")
                                            }
                                        }
                                    },
                                    onRelease = { view ->
                                        view.stopLoading()
                                        view.loadUrl("about:blank")
                                        view.removeJavascriptInterface("Krylov")
                                        view.destroy()
                                    }                                )
                            }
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
                                            val found = withContext(Dispatchers.IO) {
                                                tracks.mapIndexed { index, track ->
                                                    val result = findReplacement(track, token)
                                                    withContext(Dispatchers.Main) {
                                                        status = "Проверено ${index + 1} из ${tracks.size} треков…"
                                                    }
                                                    delay(250)
                                                    TrackMatch(track, result)
                                                }
                                            }
                                            matches = found
                                            val count = found.count { it.replacement != null }
                                            status = "Поиск завершён. Найдено похожих версий: $count из ${found.size}. Цензура аудио автоматически не определяется."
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
                                            if (savedSoundCloudUrls.containsKey(track.id)) {
                                                Text("Версия SoundCloud сохранена", color = Color(0xFFFFCC00), style = MaterialTheme.typography.bodySmall)
                                            }
                                            TextButton(onClick = { queueIndex = index; embeddedQuery = "${track.title} ${track.artists}"; selectedSoundCloudUrl = savedSoundCloudUrls[track.id].orEmpty() }) { Text("Найти в SoundCloud") }
                                        }
                                        HorizontalDivider(color = Color.DarkGray)
                                    }
                                } else {
                                    items(matches) { item ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                                            Text(item.original.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                            Text(item.original.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { queueIndex = tracks.indexOfFirst { it.id == item.original.id }.coerceAtLeast(0); embeddedQuery = "${item.original.title} ${item.original.artists}"; selectedSoundCloudUrl = savedSoundCloudUrls[item.original.id].orEmpty() }) { Text("Найти версию в SoundCloud") }
                                            if (item.replacement == null && item.original.available) {
                                                Text("Трек доступен в Яндекс Музыке. Наличие цензуры API не сообщает.", color = Color(0xFF81C784), style = MaterialTheme.typography.bodySmall)
                                            } else if (item.replacement != null) {
                                                Text("Похожая версия (не проверена на цензуру): ${item.replacement.title}", color = Color(0xFFFFCC00), style = MaterialTheme.typography.bodyMedium)
                                                Text(item.replacement.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                TextButton(onClick = {
                                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.yandex.ru/track/${item.replacement.id}"))
                                                    startActivity(intent)
                                                }) { Text("Открыть замену в Яндекс Музыке") }
                                            } else {
                                                Text("Похожее совпадение в Яндекс Музыке не найдено", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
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

    private fun stableDeviceId(): String {
        val preferences = getSharedPreferences("krylov_auth", MODE_PRIVATE)
        val existing = preferences.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        preferences.edit().putString("device_id", created).apply()
        return created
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

    private fun requestDeviceCode(): DeviceLogin {
        val body = FormBody.Builder()
            .add("client_id", MUSIC_CLIENT_ID)
            .add("device_id", stableDeviceId())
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
            if (error == "slow_down") throw OAuthSlowDownException()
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
            if (!response.isSuccessful) throw IllegalStateException("Токен получен, но API Музыки ответило HTTP ${response.code} на запрос $path: ${body.take(300)}")
            return JSONObject(body)
        }
    }

    private fun findReplacement(original: MusicTrack, token: String): MusicTrack? {
        // Search all liked tracks; API availability does not identify lyric restrictions.
        val query = URLEncoder.encode("${original.title} ${original.artists}", "UTF-8")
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
                item.optBoolean("available", false)
            )
            if (!candidate.available || candidate.id.isBlank() || candidate.id == original.id) continue
            val titleScore = similarity(normalize(original.title), normalize(candidate.title))
            val originalArtistNames = original.artists.split(",").map { normalize(it) }.filter { it.isNotBlank() }
            val candidateArtistNames = candidate.artists.split(",").map { normalize(it) }.filter { it.isNotBlank() }
            val artistScore = originalArtistNames.maxOfOrNull { wanted ->
                candidateArtistNames.maxOfOrNull { actual -> similarity(wanted, actual) } ?: 0.0
            } ?: 0.0
            val score = titleScore * 0.75 + artistScore * 0.25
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
        val account = api("/account/status", token)
        val uid = account.getJSONObject("result").getJSONObject("account").getLong("uid")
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
                    tracksById[id] = MusicTrack(id, track.optString("title", "Без названия"), names, track.optBoolean("available", true))
                }
            }
        }
        val result = orderedIds.mapNotNull { id -> tracksById[id] }
        return Pair(result, null)
    }
}
