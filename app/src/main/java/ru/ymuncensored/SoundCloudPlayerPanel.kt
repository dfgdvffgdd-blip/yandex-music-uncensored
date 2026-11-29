package ru.ymuncensored

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.os.Handler
import android.os.Looper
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
    var selectedUrl by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageState by remember { mutableStateOf("search") }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val current = tracks.getOrNull(index)

    fun searchCurrent() {
        val track = tracks.getOrNull(index) ?: return
        selectedUrl = null
        pageState = "search"
        val query = URLEncoder.encode("${track.title} ${track.artists}", "UTF-8")
        webView?.loadUrl("https://soundcloud.com/search/sounds?q=$query")
        onStatus("Ищу «${track.title}» на SoundCloud. Выбери подходящую полную версию в результатах.")
    }

    fun loadEmbed(url: String) {
        selectedUrl = url
        pageState = "player"
        val encoded = URLEncoder.encode(url, "UTF-8")
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body{margin:0;background:#101010;color:#fff;font-family:sans-serif}iframe{width:100%;border:0}</style>
            </head><body>
            <iframe id="sc-player" height="166" scrolling="no" allow="autoplay"
              src="https://w.soundcloud.com/player/?url=$encoded&auto_play=true&show_artwork=true&show_comments=false&visual=true"></iframe>
            <div style="padding:10px;color:#bbb">Источник: SoundCloud · Оригинальный плеер</div>
            <script src="https://w.soundcloud.com/player/api.js"></script>
            <script>
              const frame=document.getElementById('sc-player');
              const widget=SC.Widget(frame);
              widget.bind(SC.Widget.Events.READY,()=>{});
              widget.bind(SC.Widget.Events.FINISH,()=>AndroidBridge.trackFinished());
              widget.bind(SC.Widget.Events.ERROR,()=>AndroidBridge.playerError());
            </script></body></html>
        """.trimIndent()
        webView?.loadDataWithBaseURL("https://soundcloud.com/", html, "text/html", "UTF-8", null)
        onStatus("Воспроизведение через официальный плеер SoundCloud: ${current?.title.orEmpty()}")
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("KRYLOV · SOUNDCLOUD", color = Color(0xFFFFCC00), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))
        Text(current?.title ?: "Список пуст", color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(current?.artists.orEmpty(), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        Text("Трек ${if (tracks.isEmpty()) 0 else index + 1} из ${tracks.size}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        if (pageState == "search") {
            Text("Найди нужную версию в результатах и нажми на неё. Затем она откроется во встроенном плеере.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Если это не та версия, вернись к поиску. После окончания трека откроется поиск следующей песни.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(510.dp),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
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
                            mainHandler.post { onStatus("SoundCloud не смог воспроизвести выбранный трек. Попробуй другую версию.") }
                        }
                    }, "AndroidBridge")
                    webView = this
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val uri = request.url
                            val host = uri.host?.lowercase().orEmpty()
                            val parts = uri.pathSegments.filter { it.isNotBlank() }
                            val isTrack = uri.scheme == "https" &&
                                host in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") &&
                                parts.size == 2 &&
                                parts[0].lowercase() !in setOf("search", "discover", "you", "stream", "charts", "sets")
                            if (pageState == "search" && isTrack) {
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
            OutlinedButton(
                enabled = index > 0,
                onClick = { index -= 1; searchCurrent() },
                modifier = Modifier.weight(1f)
            ) { Text("Предыдущий") }
            Button(
                enabled = current != null,
                onClick = { if (pageState == "player") searchCurrent() else searchCurrent() },
                modifier = Modifier.weight(1f)
            ) { Text("Искать заново") }
            OutlinedButton(
                enabled = index < tracks.lastIndex,
                onClick = { index += 1; searchCurrent() },
                modifier = Modifier.weight(1f)
            ) { Text("Следующий") }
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
