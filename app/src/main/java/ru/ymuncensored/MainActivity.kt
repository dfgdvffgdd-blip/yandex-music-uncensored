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
                var embeddedSource by remember { mutableStateOf("YouTube") }
                var queueIndex by remember { mutableIntStateOf(0) }
                var playerVideoId by remember { mutableStateOf("") }
                var savedVideoIds by remember { mutableStateOf(mapOf<Int, String>()) }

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
                        Text("Лайки · поиск совпадений", color = Color.LightGray)
                        Spacer(Modifier.height(22.dp))
                        Button(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    login = null
                                    tracks = emptyList()
                                    matches = emptyList()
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
                                status = "Отключено."
                            }, modifier = Modifier.fillMaxWidth()) { Text("Отключить аккаунт") }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text(status, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        if (embeddedQuery.isNotBlank() || playerVideoId.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { embeddedSource = "YouTube" }) { Text("YouTube") }
                                OutlinedButton(onClick = { embeddedSource = "SoundCloud" }) { Text("SoundCloud") }
                                TextButton(onClick = { embeddedQuery = "" }) { Text("Закрыть") }
                            }
                            Text("Очередь: ${queueIndex + 1} / ${tracks.size} · ${tracks.getOrNull(queueIndex)?.title.orEmpty()}", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = queueIndex > 0, onClick = {
                                    queueIndex -= 1
                                    embeddedQuery = "${tracks[queueIndex].title} ${tracks[queueIndex].artists}"
                                    playerVideoId = savedVideoIds[queueIndex].orEmpty()
                                    embeddedSource = "YouTube"
                                }, modifier = Modifier.weight(1f)) { Text("Предыдущий") }
                                OutlinedButton(enabled = queueIndex < tracks.lastIndex, onClick = {
                                    queueIndex += 1
                                    embeddedQuery = "${tracks[queueIndex].title} ${tracks[queueIndex].artists}"
                                    playerVideoId = savedVideoIds[queueIndex].orEmpty()
                                    embeddedSource = "YouTube"
                                }, modifier = Modifier.weight(1f)) { Text("Следующий") }
                            }
                            key(embeddedSource, embeddedQuery, playerVideoId) {
                                AndroidView(
                                    modifier = Modifier.fillMaxWidth().height(440.dp),
                                    factory = { context ->
                                        WebView(context).apply {
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.mediaPlaybackRequiresUserGesture = false
                                            webChromeClient = WebChromeClient()
                                            addJavascriptInterface(object {
                                                @JavascriptInterface fun onTrackEnded() {
                                                    scope.launch {
                                                        if (queueIndex < tracks.lastIndex) {
                                                            val next = queueIndex + 1
                                                            queueIndex = next
                                                            embeddedQuery = "${tracks[next].title} ${tracks[next].artists}"
                                                            embeddedSource = "YouTube"
                                                            playerVideoId = savedVideoIds[next].orEmpty()
                                                            status = if (playerVideoId.isBlank()) "Ищу видео для следующего трека…" else "Играет следующий трек из твоих лайков."
                                                        } else {
                                                            status = "Очередь лайков закончилась."
                                                            playerVideoId = ""
                                                        }
                                                    }
                                                }

                                                @JavascriptInterface fun onVideoFound(id: String, title: String) {
                                                    if (id.isBlank()) return
                                                    scope.launch {
                                                        if (playerVideoId.isBlank()) {
                                                            savedVideoIds = savedVideoIds + (queueIndex to id)
                                                            playerVideoId = id
                                                            status = "Найдено видео «$title». Запускаю следующий трек."
                                                        }
                                                    }
                                                }

                                                @JavascriptInterface fun onVideoNotFound() {
                                                    scope.launch {
                                                        status = "Не удалось автоматически найти видео для этого трека. Можно выбрать его вручную."
                                                    }
                                                }
                                            }, "Krylov")
                                            webViewClient = object : WebViewClient() {
                                                override fun onPageFinished(view: WebView, url: String) {
                                                    super.onPageFinished(view, url)
                                                    if (embeddedSource == "YouTube" && playerVideoId.isBlank() && embeddedQuery.isNotBlank()) {
                                                        val queryJs = JSONObject.quote(embeddedQuery)
                                                        val script = """
                                                            (function() {
                                                              if (window.__krylovAutoPickStarted) return;
                                                              window.__krylovAutoPickStarted = true;
                                                              var wanted = $queryJs.toLowerCase();
                                                              var clean = function(v) { return (v || '').toLowerCase().replace(/[^a-zа-яё0-9]/gi, ''); };
                                                              var banned = ['remix','live','cover','karaoke','slowed','speedup','nightcore','реакция','ремикс','кавер','лайв','минус'];
                                                              var tries = 0;
                                                              function pick() {
                                                                if (window.KrylovAutoPicked) return;
                                                                var links = Array.from(document.querySelectorAll('a[href*="/watch?v="], a[href*="youtu.be/"]'));
                                                                var seen = {};
                                                                var candidates = [];
                                                                links.forEach(function(a) {
                                                                  var href = a.href || a.getAttribute('href') || '';
                                                                  var match = href.match(/[?&]v=([a-zA-Z0-9_-]{11})/) || href.match(/youtu\.be\/([a-zA-Z0-9_-]{11})/);
                                                                  if (!match || seen[match[1]]) return;
                                                                  seen[match[1]] = true;
                                                                  var parent = a.closest('ytd-video-renderer, ytm-video-with-context-renderer, ytd-compact-video-renderer') || a.parentElement;
                                                                  var title = ((a.getAttribute('title') || a.innerText || '') + ' ' + (parent ? parent.innerText : '')).trim();
                                                                  var normalized = clean(title);
                                                                  var words = wanted.split(/\s+/).filter(function(w){return w.length > 2;});
                                                                  var score = words.reduce(function(n,w){return n + (normalized.indexOf(clean(w)) >= 0 ? 1 : 0);},0);
                                                                  var bad = banned.some(function(w){return normalized.indexOf(w) >= 0;});
                                                                  candidates.push({id:match[1],title:title,score:score,bad:bad});
                                                                });
                                                                candidates.sort(function(a,b){return (b.score - (b.bad?100:0)) - (a.score - (a.bad?100:0));});
                                                                var best = candidates.find(function(c){return !c.bad && c.score > 0;});
                                                                if (best) {
                                                                  window.KrylovAutoPicked = true;
                                                                  window.Krylov.onVideoFound(best.id, best.title.substring(0,100));
                                                                  return;
                                                                }
                                                                tries++;
                                                                if (tries < 12) setTimeout(pick, 700);
                                                                else window.Krylov.onVideoNotFound();
                                                              }
                                                              setTimeout(pick, 700);
                                                            })();
                                                        """.trimIndent()
                                                        view.evaluateJavascript(script, null)
                                                    }
                                                }

                                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                                    val uri = request.url
                                                    if (embeddedSource == "YouTube" && (uri.host?.contains("youtube.com") == true || uri.host == "youtu.be")) {
                                                        val id = if (uri.host == "youtu.be") uri.lastPathSegment.orEmpty() else uri.getQueryParameter("v").orEmpty()
                                                        if (id.isNotBlank()) {
                                                            savedVideoIds = savedVideoIds + (queueIndex to id)
                                                            playerVideoId = id
                                                            status = "Версия сохранена для этого трека. После окончания перейду к следующему лайку."
                                                            return true
                                                        }
                                                    }
                                                    return false
                                                }
                                            }
                                            val url = if (embeddedSource == "YouTube" && playerVideoId.isNotBlank()) {
                                                "file:///android_asset/player.html"
                                            } else {
                                                val query = Uri.encode(embeddedQuery)
                                                if (embeddedSource == "YouTube") "https://m.youtube.com/results?search_query=$query"
                                                else "https://m.soundcloud.com/search/sounds?q=$query"
                                            }
                                            if (embeddedSource == "YouTube" && playerVideoId.isNotBlank()) {
                                                loadDataWithBaseURL("https://www.youtube.com", youtubePlayerHtml(playerVideoId), "text/html", "UTF-8", null)
                                            } else loadUrl(url)
                                        }
                                    },
                                    update = { view ->
                                        if (embeddedSource == "YouTube" && playerVideoId.isNotBlank()) {
                                            view.loadDataWithBaseURL("https://www.youtube.com", youtubePlayerHtml(playerVideoId), "text/html", "UTF-8", null)
                                        } else {
                                            val query = Uri.encode(embeddedQuery)
                                            val url = if (embeddedSource == "YouTube") "https://m.youtube.com/results?search_query=$query" else "https://m.soundcloud.com/search/sounds?q=$query"
                                            if (view.url != url) view.loadUrl(url)
                                        }
                                    }
                                )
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
                                            status = "Проверка завершена. Найдено похожих версий: $count из ${found.size} проверенных треков."
                                        } catch (e: Exception) {
                                            status = e.message ?: "Не удалось выполнить поиск замен."
                                        } finally {
                                            matching = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (matching) "Ищу совпадения…" else "Проверить версии треков") }
                            Spacer(Modifier.height(8.dp))
                            Text(if (matches.isEmpty()) "Твои лайки (${tracks.size})" else "Результаты проверки", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            LazyColumn(Modifier.weight(1f)) {
                                if (matches.isEmpty()) {
                                    itemsIndexed(tracks) { index, track ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                                            Text(track.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                            Text(track.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            Text(if (track.available) "Доступен" else "Недоступен — нужна замена", color = if (track.available) Color(0xFF81C784) else Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { queueIndex = index; embeddedQuery = "${track.title} ${track.artists}"; embeddedSource = "YouTube"; playerVideoId = savedVideoIds[index].orEmpty() }) { Text("Слушать по порядку") }
                                        }
                                        HorizontalDivider(color = Color.DarkGray)
                                    }
                                } else {
                                    items(matches) { item ->
                                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                                            Text(item.original.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                            Text(item.original.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { embeddedQuery = "${item.original.title} ${item.original.artists}"; embeddedSource = "YouTube" }) { Text("Найти оригинал и слушать") }
                                            if (item.replacement == null && item.original.available) {
                                                Text("Оригинал доступен", color = Color(0xFF81C784), style = MaterialTheme.typography.bodySmall)
                                            } else if (item.replacement != null) {
                                                Text("Возможная замена: ${item.replacement.title}", color = Color(0xFFFFCC00), style = MaterialTheme.typography.bodyMedium)
                                                Text(item.replacement.artists, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                TextButton(onClick = {
                                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.yandex.ru/track/${item.replacement.id}"))
                                                    startActivity(intent)
                                                }) { Text("Открыть замену в Яндекс Музыке") }
                                            } else {
                                                Text("Похожая доступная версия не найдена", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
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

    private fun youtubePlayerHtml(videoId: String): String = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body,#player{margin:0;width:100%;height:100%;background:#000}</style></head>
        <body><div id="player"></div><script>
        var tag=document.createElement('script');tag.src="https://www.youtube.com/iframe_api";
        document.head.appendChild(tag);var player;
        function onYouTubeIframeAPIReady(){player=new YT.Player('player',{width:'100%',height:'100%',
          videoId:'$videoId',playerVars:{playsinline:1,rel:0,autoplay:1},
          events:{'onStateChange':function(e){if(e.data===0){Krylov.onTrackEnded();}}}});}
        </script></body></html>
    """.trimIndent()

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
        val likes = api("/users/$uid/likes/tracks?page=0", token)
        val entries = likes.getJSONObject("result").getJSONObject("library").getJSONArray("tracks")
        if (entries.length() == 0) return Pair(emptyList(), "Аккаунт подключён, но список «Мне нравится» пуст.")
        val ids = (0 until minOf(entries.length(), 100)).map { entries.getJSONObject(it).getString("id") }
        val encoded = URLEncoder.encode(ids.joinToString(","), "UTF-8")
        val full = api("/tracks?track-ids=$encoded&page=0", token).getJSONArray("result")
        // The /tracks endpoint is not guaranteed to preserve the order of the IDs
        // supplied in the request. Rebuild the list using the original likes order.
        val tracksById = (0 until full.length()).mapNotNull { i ->
            val track = full.optJSONObject(i) ?: return@mapNotNull null
            val artists = track.optJSONArray("artists")
            val names = if (artists == null) "" else (0 until artists.length())
                .mapNotNull { artists.optJSONObject(it)?.optString("name") }
                .joinToString(", ")
            val id = track.optString("id")
            if (id.isBlank()) null else id to MusicTrack(id, track.optString("title", "Без названия"), names, track.optBoolean("available", true))
        }.toMap()
        val result = ids.mapNotNull { id -> tracksById[id] }
        return Pair(result, null)
    }
}
