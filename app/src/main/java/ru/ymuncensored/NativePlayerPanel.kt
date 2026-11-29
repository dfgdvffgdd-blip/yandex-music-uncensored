package ru.ymuncensored

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun NativePlayerPanel(
    tracks: List<MusicTrack>,
    token: String,
    initialIndex: Int,
    onClose: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember {
        ExoPlayer.Builder(context.applicationContext)
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true
                )
                setHandleAudioBecomingNoisy(true)
            }
    }

    var index by remember { mutableIntStateOf(initialIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))) }
    var loading by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var seekRequest by remember { mutableLongStateOf(-1L) }
    var requestGeneration by remember { mutableIntStateOf(0) }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    fun loadTrack(targetIndex: Int, autoPlay: Boolean = true) {
        if (targetIndex !in tracks.indices) return

        // Invalidate any older resolver request before changing the displayed track.
        requestGeneration += 1
        val thisRequest = requestGeneration
        loadJob?.cancel()
        loadJob = null

        index = targetIndex
        loading = true
        playing = false
        error = ""
        position = 0L
        duration = 0L
        seekRequest = -1L
        player.pause()
        player.stop()
        player.clearMediaItems()

        val track = tracks[targetIndex]
        onStatus("Получаю аудиопоток: ${track.title}…")
        loadJob = scope.launch {
            try {
                val source = withContext(Dispatchers.IO) {
                    YandexAudioSourceResolver({ token }).resolve(track.id)
                }
                if (thisRequest != requestGeneration) return@launch

                player.setMediaItem(MediaItem.fromUri(source.url))
                player.prepare()
                if (autoPlay) player.play()
                onStatus("Поток получен (${source.bitrateKbps} кбит/с): ${track.title}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (thisRequest != requestGeneration) return@launch
                val message = e.message ?: "Неизвестная ошибка источника"
                error = message
                onStatus("Не удалось запустить «${track.title}»: $message")
            } finally {
                if (thisRequest == requestGeneration) loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (tracks.isNotEmpty()) loadTrack(index)
        else onStatus("Список треков пуст.")
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    duration = player.duration.coerceAtLeast(0L)
                }
                if (state == Player.STATE_ENDED && !loading) {
                    if (index < tracks.lastIndex) {
                        loadTrack(index + 1)
                    } else {
                        playing = false
                        onStatus("Очередь лайков закончилась.")
                    }
                }
            }

            override fun onPlayerError(exception: PlaybackException) {
                playing = false
                error = exception.message ?: "Ошибка декодирования или сети."
                onStatus("Ошибка воспроизведения: $error")
            }
        }
        player.addListener(listener)
        onDispose {
            requestGeneration += 1
            loadJob?.cancel()
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player) {
        while (true) {
            if (player.isPlaying) position = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) duration = player.duration
            delay(350)
        }
    }

    val current = tracks.getOrNull(index)
    val sliderPosition = if (seekRequest >= 0L) seekRequest else position
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(
            "KRYLOV · НАТИВНЫЙ АУДИОДВИЖОК",
            color = Color(0xFFFFCC00),
            style = MaterialTheme.typography.labelSmall
        )
        Spacer(Modifier.height(8.dp))
        Text(current?.title ?: "Нет трека", color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(current?.artists.orEmpty(), color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
        Text("Очередь: ${if (tracks.isEmpty()) 0 else index + 1} / ${tracks.size}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Slider(
            value = sliderPosition.toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
            onValueChange = { seekRequest = it.toLong() },
            onValueChangeFinished = {
                if (seekRequest >= 0L && duration > 0L) {
                    player.seekTo(seekRequest.coerceIn(0L, duration))
                    position = seekRequest.coerceIn(0L, duration)
                }
                seekRequest = -1L
            },
            valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
            enabled = duration > 0L && !loading
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatPlayerTime(position), color = Color.Gray, fontSize = 11.sp)
            Text(formatPlayerTime(duration), color = Color.Gray, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = index > 0 && !loading,
                onClick = { loadTrack(index - 1) },
                modifier = Modifier.weight(1f)
            ) { Text("Назад") }
            Button(
                enabled = !loading && current != null,
                onClick = {
                    if (player.isPlaying) {
                        player.pause()
                    } else if (player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE) {
                        player.play()
                    } else {
                        loadTrack(index)
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text(if (loading) "Загрузка…" else if (playing) "Пауза" else "Играть") }
            OutlinedButton(
                enabled = index < tracks.lastIndex && !loading,
                onClick = { loadTrack(index + 1) },
                modifier = Modifier.weight(1f)
            ) { Text("Далее") }
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(error, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { loadTrack(index) }) { Text("Повторить") }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = {
                requestGeneration += 1
                loadJob?.cancel()
                player.stop()
                onClose()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Закрыть плеер") }
    }
}

private fun formatPlayerTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(seconds / 60L, seconds % 60L)
}
