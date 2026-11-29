package ru.ymuncensored

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.net.URLEncoder

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SoundCloudPlayerPanel(
    tracks: List<MusicTrack>,
    initialIndex: Int = 0,
    onClose: () -> Unit,
    onStatus: (String) -> Unit
) {
    var index by remember { mutableIntStateOf(initialIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageState by remember { mutableStateOf("search") }
    var loadError by remember { mutableStateOf<String?>(null) }
    val latestPageState by rememberUpdatedState(pageState)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val current = tracks.getOrNull(index)

    fun searchCurrent() {
        val track = tracks.getOrNull(index) ?: return
        pageState = "search"
        loadError = null
        val query = URLEncoder.encode("${track.title} ${track.artists}", "UTF-8")
        webView?.loadUrl("https://soundcloud.com/search/sounds?q=$query")
        onStatus("Ищу «${track.title}» на SoundCloud…")
    }

    fun loadEmbed(url: String) {
        pageState = "player"
        loadError = null
        val encoded = URLEncoder.encode(url, "UTF-8")
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;min-height:100%;background:#101010;color:#fff;font-family:sans-serif}iframe{width:100%;border:0}</style>
            </head><body>
            <iframe id="sc-player" height="166" scrolling="no" allow="autoplay"
              src="https://w.soundcloud.com/player/?url=$encoded&auto_play=true&show_artwork=true&show_comments=false&visual=true"></iframe>
            <div style="padding:10px;color:#bbb">Источник: SoundCloud · Официальный плеер</div>
            <script src="https://w.soundcloud.com/player/api.js"></script>
            <script>
              const frame=document.getElementById('sc-player');
              function connectWidget(){
                if(!window.SC || !SC.Widget) { setTimeout(connectWidget,300); return; }
                const widget=SC.Widget(frame);
                widget.bind(SC.Widget.Events.FINISH,()=>AndroidBridge.trackFinished());
                widget.bind(SC.Widget.Events.ERROR,()=>AndroidBridge.playerError());
              }
              connectWidget();
            </script></body></html>
        """.trimIndent()
        webView?.loadDataWithBaseURL("https://soundcloud.com/", html, "text/html", "UTF-8", null)
        onStatus("Открываю выбранный трек в плеере SoundCloud.")
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("KRYLOV · SOUNDCLOUD", color = Color(0xFFFFCC00), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))
        Text(current?.title ?: "Список пуст", color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(current?.artists.orEmpty(), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        Text("Трек ${if (tracks.isEmpty()) 0 else index + 1} из ${tracks.size}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Text(
            if (pageState == "search") "Выбери подходящую версию в результатах поиска."
            else "Трек воспроизводится через официальный плеер SoundCloud.",
            color = Color.LightGray,
            style = MaterialTheme.typography.bodySmall
        )
        if (loadError != null) {
            Spacer(Modifier.height(6.dp))
            Text(loadError!!, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { searchCurrent() }) { Text("Повторить загрузку") }
        }
        Spacer(Modifier.height(8.dp))
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(510.dp),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(android.graphics.Color.rgb(16, 16, 16))
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = WebChromeClient()
                    addJavascriptInterface(object {
                        @JavascriptInterface fun trackFinished() {
                            mainHandler.post {
                                if (index < tracks.lastIndex) {
                                    index += 1
                                    searchCurrent()
                                } else {
                                    pageState = "finished"
                                    onStatus("Очередь SoundCloud закончилась.")
                                }
                            }
                        }
                        @JavascriptInterface fun playerError() {
                            mainHandler.post {
                                loadError = "SoundCloud не смог воспроизвести эту версию. Выбери другой результат."
                                onStatus(loadError!!)
                            }
                        }
                    }, "AndroidBridge")
                    webView = this
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                            loadError = null
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (url.startsWith("https://soundcloud.com/search/")) {
                                onStatus("Поиск SoundCloud загружен. Выбери нужную запись.")
                            }
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError
                        ) {
                            if (request.isForMainFrame) {
                                val message = "Не удалось загрузить SoundCloud: ${error.description}. Проверь интернет и обнови страницу."
                                loadError = message
                                onStatus(message)
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView,
                            request: WebResourceRequest,
                            errorResponse: android.webkit.WebResourceResponse
                        ) {
                            if (request.isForMainFrame && errorResponse.statusCode >= 400) {
                                val message = "SoundCloud вернул ошибку HTTP ${errorResponse.statusCode}. Попробуй позже."
                                loadError = message
                                onStatus(message)
                            }
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val uri = request.url
                            val host = uri.host?.lowercase().orEmpty()
                            val parts = uri.pathSegments.filter { it.isNotBlank() }
                            val isTrack = uri.scheme == "https" &&
                                host in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") &&
                                parts.size == 2 &&
                                parts[0].lowercase() !in setOf("search", "discover", "you", "stream", "charts", "sets")
                            if (latestPageState == "search" && isTrack) {
                                val clean = Uri.Builder().scheme("https").authority("soundcloud.com")
                                    .appendPath(parts[0]).appendPath(parts[1]).build().toString()
                                loadEmbed(clean)
                                return true
                            }
                            return false
                        }
                    }
                    val query = URLEncoder.encode("${current?.title.orEmpty()} ${current?.artists.orEmpty()}", "UTF-8")
                    loadUrl("https://soundcloud.com/search/sounds?q=$query")
                }
            },
            update = { webView = it }
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = index > 0, onClick = { index -= 1; searchCurrent() }, modifier = Modifier.weight(1f)) {
                Text("Предыдущий")
            }
            Button(enabled = current != null, onClick = { searchCurrent() }, modifier = Modifier.weight(1f)) {
                Text("Искать заново")
            }
            OutlinedButton(enabled = index < tracks.lastIndex, onClick = { index += 1; searchCurrent() }, modifier = Modifier.weight(1f)) {
                Text("Следующий")
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
            onClose()
        }, modifier = Modifier.fillMaxWidth()) { Text("Закрыть SoundCloud") }
    }
}
