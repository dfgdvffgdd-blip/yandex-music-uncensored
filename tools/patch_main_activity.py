from pathlib import Path

path = Path("app/src/main/java/ru/ymuncensored/MainActivity.kt")
source = path.read_text(encoding="utf-8")

def replace_once(old: str, new: str, label: str) -> None:
    global source
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"Patch {label}: expected exactly one match, found {count}")
    source = source.replace(old, new, 1)

replace_once(
'''data class DeviceLogin(val deviceCode: String, val userCode: String, val verificationUrl: String, val interval: Int, val expiresIn: Int)

class MainActivity''',
'''data class DeviceLogin(val deviceCode: String, val userCode: String, val verificationUrl: String, val interval: Int, val expiresIn: Int)

private class OAuthSlowDownException : Exception()

class MainActivity''',
"slow-down exception"
)

replace_once(
'''                                        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
                                        var received: String? = null
                                        while (System.currentTimeMillis() < deadline && received == null) {
                                            delay(code.interval.coerceAtLeast(5) * 1000L)
                                            received = withContext(Dispatchers.IO) { pollDeviceToken(code.deviceCode) }
                                        }''',
'''                                        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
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
                                        }''',
"OAuth polling interval"
)

replace_once(
'''                                    tracks = emptyList()
                                    matches = emptyList()
                                    token = ""
                                    status = "Запрашиваю код авторизации у Яндекса…"''',
'''                                    tracks = emptyList()
                                    matches = emptyList()
                                    embeddedQuery = ""
                                    selectedSoundCloudUrl = ""
                                    queueIndex = 0
                                    getSharedPreferences("krylov_auth", MODE_PRIVATE).edit().remove("access_token").apply()
                                    token = ""
                                    status = "Запрашиваю код авторизации у Яндекса…"''',
"reset state on login"
)

replace_once(
'''                                tracks = emptyList()
                                status = "Отключено."''',
'''                                tracks = emptyList()
                                matches = emptyList()
                                embeddedQuery = ""
                                selectedSoundCloudUrl = ""
                                queueIndex = 0
                                status = "Отключено."''',
"reset state on logout"
)

replace_once(
'''                                            addJavascriptInterface(object {
                                                @JavascriptInterface fun onSoundCloudReady() {''',
'''                                            addJavascriptInterface(object {
                                                private var finishHandled = false

                                                @JavascriptInterface fun onSoundCloudReady() {''',
"finish guard property"
)

replace_once(
'''                                                    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
                                                    val host = uri.host.orEmpty()
                                                    val parts = uri.path.orEmpty().trim('/').split('/')
                                                    if (host !in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") || parts.size != 2) return
                                                    val trackUrl = uri.buildUpon().clearQuery().fragment(null).build().toString()
                                                    scope.launch {''',
'''                                                    val trackUrl = normalizedSoundCloudTrackUrl(url) ?: return
                                                    scope.launch {''',
"bridge URL validation"
)

replace_once(
'''                                                @JavascriptInterface fun onSoundCloudEnded() {
                                                    scope.launch {
                                                        if (queueIndex < tracks.lastIndex) {''',
'''                                                @JavascriptInterface fun onSoundCloudEnded() {
                                                    if (finishHandled) return
                                                    finishHandled = true
                                                    scope.launch {
                                                        if (queueIndex < tracks.lastIndex) {''',
"finish event guard"
)

replace_once(
'''                                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                                    val uri = request.url
                                                    val host = uri.host.orEmpty()
                                                    val path = uri.path.orEmpty()
                                                    val pathParts = path.trim('/').split('/').filter { it.isNotBlank() }
                                                    val isSoundCloudTrack = (host == "soundcloud.com" || host == "www.soundcloud.com" || host == "m.soundcloud.com") &&
                                                        pathParts.size == 2 && pathParts[0] != "search"
                                                    if (isSoundCloudTrack) {
                                                        val trackUrl = uri.buildUpon().clearQuery().fragment(null).build().toString()
                                                        selectedSoundCloudUrl = trackUrl''',
'''                                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                                    if (!request.isForMainFrame) return false
                                                    val trackUrl = normalizedSoundCloudTrackUrl(request.url.toString())
                                                    if (trackUrl != null) {
                                                        selectedSoundCloudUrl = trackUrl''',
"navigation URL validation"
)

replace_once(
'''    private fun requestDeviceCode(): DeviceLogin {
        val body = FormBody.Builder()
            .add("client_id", MUSIC_CLIENT_ID)
            .add("device_id", UUID.randomUUID().toString())''',
'''    private fun stableDeviceId(): String {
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
            .add("device_id", stableDeviceId())''',
"stable device ID and canonical URL validation"
)

replace_once(
'''            if (error == "authorization_pending") return null
            if (error == "slow_down") return null''',
'''            if (error == "authorization_pending") return null
            if (error == "slow_down") throw OAuthSlowDownException()''',
"OAuth slow_down response"
)

replace_once(
'''                            ) { Text("Закрыть плеер") }
                            key(embeddedQuery, selectedSoundCloudUrl) {''',
'''                            ) { Text("Закрыть плеер") }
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
                                        embeddedQuery = current?.let { "\${it.title} \${it.artists}" }.orEmpty()
                                        status = "Ищу другую версию. Выбери подходящий трек в результатах."
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Найти другую версию") }
                            }
                            key(embeddedQuery, selectedSoundCloudUrl) {''',
"replace saved SoundCloud version"
)

path.write_text(source, encoding="utf-8")
print("Applied 9 source hardening patches.")
