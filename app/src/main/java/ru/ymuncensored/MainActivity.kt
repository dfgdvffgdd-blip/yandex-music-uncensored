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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

data class MusicTrack(val id: String, val title: String, val artists: String, val available: Boolean = true)
data class TrackMatch(val original: MusicTrack, val replacement: MusicTrack?)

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
                var embeddedQuery by remember { mutableStateOf("") }
                var queueIndex by remember { mutableIntStateOf(0) }
                var selectedSoundCloudUrl by remember { mutableStateOf("") }
                var savedSoundCloudUrls by remember {
                    mutableStateOf(runCatching {
                        val json = JSONObject(getSharedPreferences("krylov_soundcloud", MODE_PRIVATE).getString("selected_tracks", "{}").orEmpty())
                        json.keys().asSequence().associateWith { key -> json.getString(key) }
                    }.getOrDefault(emptyMap()))
                }

                val yandexAuthSdk = remember { YandexAuthSdk.create(YandexAuthOptions(this@MainActivity)) }
                val authLauncher = rememberLauncherForActivityResult(contract = yandexAuthSdk.contract) { result ->
                    when (result) {
                        is YandexAuthResult.Success -> {
                            val newToken = result.token.value
                            tracks = emptyList()
                            matches = emptyList()
                            embeddedQuery = ""
                            selectedSoundCloudUrl = ""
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
                                            setBackgroundColor(android.graphics.Color.rgb(16, 16, 16))
                                            webChromeClient = object : WebChromeClient() {
                                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                                    if (newProgress == 100) {
                                                        scope.launch {
                                                            if (status.startsWith("Ищу первую песню") || status.startsWith("Выбери") || status.startsWith("Загружаю")) {
                                                                status = "Страница SoundCloud загружена. Если список пуст, проверь подключение к интернету."
                                                            }
                                                        }
                                                    }
                                                }
                                            }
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
                                                override fun onReceivedError(
                                                    view: WebView,
                                                    request: WebResourceRequest,
                                                    error: android.webkit.WebResourceError
                                                ) {
                                                    super.onReceivedError(view, request, error)
                                                    if (request.isForMainFrame) {
                                                        val reason = error.description?.toString()?.take(120) ?: "ошибка сети"
                                                        scope.launch { status = "SoundCloud не открылся: $reason. Проверь интернет и нажми «Слушать» ещё раз." }
                                                        view.setBackgroundColor(android.graphics.Color.rgb(16, 16, 16))
                                                        view.loadDataWithBaseURL(
                                                            null,
                                                            """<!doctype html><html><meta name="viewport" content="width=device-width,initial-scale=1"><body style="margin:0;padding:24px;background:#101010;color:#ddd;font:16px sans-serif"><h3 style="color:#ffcc00">Не удалось загрузить SoundCloud</h3><p>$reason</p><p>Проверь подключение к интернету и попробуй открыть трек ещё раз.</p></body></html>""",
                                                            "text/html",
                                                            "UTF-8",
                                                            null
                                                        )
                                                    }
                                                }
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
                    tracksById[id] = MusicTrack(id, track.optString("title", "Без названия"), names, track.optBoolean("available", true))
                }
            }
        }
        val result = orderedIds.mapNotNull { id -> tracksById[id] }
        return Pair(result, null)
    }
}
