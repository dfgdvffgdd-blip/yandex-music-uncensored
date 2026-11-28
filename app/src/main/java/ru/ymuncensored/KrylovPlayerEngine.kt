package ru.ymuncensored

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Native KRYLOV playback engine.
 *
 * The queue accepts only direct media URLs that the provider explicitly permits
 * the app to play. Search-result webpages and YouTube/SoundCloud page URLs are
 * deliberately not treated as audio streams.
 */
data class KrylovPlayable(
    val trackId: String,
    val title: String,
    val artist: String,
    val mediaUri: String
)

class KrylovPlayerEngine(
    context: Context,
    private val onTrackChanged: (index: Int) -> Unit,
    private val onQueueEnded: () -> Unit,
    private val onPlaybackError: (String) -> Unit
) {
    private val player = ExoPlayer.Builder(context.applicationContext).build()
    private var queue: List<KrylovPlayable> = emptyList()

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                onTrackChanged(player.currentMediaItemIndex)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onQueueEnded()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                onPlaybackError(error.message ?: "Источник не смог воспроизвести аудио.")
            }
        })
    }

    fun setQueue(items: List<KrylovPlayable>, startIndex: Int = 0, autoplay: Boolean = true) {
        // Refuse webpages and unsupported schemes: ExoPlayer needs a playable media URI.
        val playable = items.filter {
            val scheme = runCatching { android.net.Uri.parse(it.mediaUri).scheme }.getOrNull()
            scheme == "https" || scheme == "http" || scheme == "file" || scheme == "content"
        }
        queue = playable
        if (playable.isEmpty()) {
            player.clearMediaItems()
            return
        }
        val mediaItems = playable.map { item ->
            MediaItem.Builder()
                .setMediaId(item.trackId)
                .setUri(item.mediaUri)
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(item.title)
                        .setArtist(item.artist)
                        .build()
                )
                .build()
        }
        player.setMediaItems(mediaItems, startIndex.coerceIn(0, mediaItems.lastIndex), 0L)
        player.prepare()
        player.playWhenReady = autoplay
    }

    fun play() = player.play()
    fun pause() = player.pause()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    fun next() = player.seekToNextMediaItem()
    fun previous() = player.seekToPreviousMediaItem()
    fun currentIndex(): Int = player.currentMediaItemIndex
    fun isPlaying(): Boolean = player.isPlaying
    fun positionMs(): Long = player.currentPosition
    fun durationMs(): Long = player.duration.coerceAtLeast(0L)
    fun release() = player.release()
}
