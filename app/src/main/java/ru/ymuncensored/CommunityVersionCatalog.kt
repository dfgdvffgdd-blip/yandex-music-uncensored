package ru.ymuncensored

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Reads the public F_ckCensor community index as metadata only.
 *
 * The index also advertises audio-file locations. KRYLOV deliberately does not
 * download, proxy, or play those files. It uses track IDs, titles, artists and
 * durations only to locate a corresponding version in Yandex's own catalog.
 */
data class CommunityTrackInfo(
    val id: String,
    val title: String,
    val artists: String,
    val durationMs: Long
)

class CommunityVersionCatalog(
    context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "community_version_catalog",
        Context.MODE_PRIVATE
    )

    @Synchronized
    fun find(trackId: String): CommunityTrackInfo? {
        if (trackId.isBlank()) return null
        val now = System.currentTimeMillis()
        var raw = preferences.getString("index_json", null)
        val lastFetch = preferences.getLong("last_successful_fetch", 0L)

        if (raw.isNullOrBlank() || now - lastFetch >= REFRESH_INTERVAL_MS) {
            val fresh = runCatching { downloadIndex() }.getOrNull()
            if (!fresh.isNullOrBlank()) {
                raw = fresh
                preferences.edit()
                    .putString("index_json", fresh)
                    .putLong("last_successful_fetch", now)
                    .apply()
            }
        }

        val indexJson = raw?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { parseIndex(indexJson).firstOrNull { it.id == trackId } }.getOrNull()
    }

    private fun downloadIndex(): String {
        val request = Request.Builder()
            .url(INDEX_URL)
            .header("Accept", "application/json")
            .header("User-Agent", "KRYLOV-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("База версий ответила HTTP ${response.code}")
            }
            return response.body?.string()
                ?.takeIf { it.isNotBlank() && it.length <= MAX_INDEX_CHARS }
                ?: throw IllegalStateException("База версий пуста или слишком велика.")
        }
    }

    private fun parseIndex(raw: String): List<CommunityTrackInfo> {
        val root = JSONObject(raw)
        val sources = root.optJSONArray("sources") ?: return emptyList()
        val result = linkedMapOf<String, CommunityTrackInfo>()

        for (sourceIndex in 0 until sources.length()) {
            val source = sources.optJSONObject(sourceIndex) ?: continue
            val durations = mutableMapOf<String, Long>()
            val storages = source.optJSONArray("tracksStorages") ?: org.json.JSONArray()
            for (storageIndex in 0 until storages.length()) {
                val storage = storages.optJSONObject(storageIndex) ?: continue
                val ids = storage.optJSONArray("trackIds") ?: continue
                for (idIndex in 0 until ids.length()) {
                    val item = ids.optJSONObject(idIndex) ?: continue
                    val id = item.optString("id")
                    val duration = item.optLong("durationMs", 0L)
                    if (id.isNotBlank() && duration > 0L) durations[id] = duration
                }
            }

            val tracks = source.optJSONObject("tracks") ?: continue
            val keys = tracks.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val track = tracks.optJSONObject(id) ?: continue
                val title = track.optString("title").trim()
                if (title.isBlank()) continue
                val artistsArray = track.optJSONArray("artists")
                val artists = if (artistsArray == null) "" else
                    (0 until artistsArray.length())
                        .mapNotNull { artistsArray.optJSONObject(it)?.optString("name") }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(", ")
                result[id] = CommunityTrackInfo(
                    id = id,
                    title = title,
                    artists = artists,
                    durationMs = durations[id] ?: 0L
                )
            }
        }
        return result.values.toList()
    }

    companion object {
        private const val INDEX_URL =
            "https://raw.githubusercontent.com/S4YN3X/FkCensorData/main/list_v2.json"
        private const val REFRESH_INTERVAL_MS = 10 * 60 * 1000L
        private const val MAX_INDEX_CHARS = 2_000_000
    }
}
