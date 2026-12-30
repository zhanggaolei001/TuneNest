package com.zgl.tunenest

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Main-thread only. The owning ViewModel keeps the preview across rotations and owns its file. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AudioPreview(app: NestApplication, val song: Song, val audio: PickedAudio, val video: Hit?) {
    var playing by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var released = false
    private val handler = Handler(Looper.getMainLooper())
    private val player = ExoPlayer.Builder(app)
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            position = if (player.playbackState == Player.STATE_ENDED) audio.duration
                else player.currentPosition.coerceIn(0L, audio.duration)
            if (player.isPlaying) handler.postDelayed(this, 250L)
        }
    }
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (released) return
            // An ended player keeps playWhenReady. Seeking after completion must not restart it by itself.
            if (player.playbackState == Player.STATE_ENDED && player.playWhenReady) player.pause()
            playing = player.playWhenReady && player.playbackState != Player.STATE_IDLE &&
                player.playbackState != Player.STATE_ENDED
            handler.removeCallbacks(tick)
            tick.run()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!released) this@AudioPreview.error = "无法试听，请点播放重试或换一个文件"
        }
    }

    init {
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(audio.file)))
    }

    fun start() {
        if (released) return
        error = null
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    fun pause() {
        if (!released) player.pause()
    }

    fun toggle() {
        if (playing) pause() else start()
    }

    fun seek(ms: Long) {
        if (released) return
        position = ms.coerceIn(0L, audio.duration)
        player.seekTo(position)
    }

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacks(tick)
        player.removeListener(listener)
        player.release()
        playing = false
    }
}

@Composable
internal fun PreviewDialog(preview: AudioPreview, saving: Boolean, onSave: () -> Unit, onClose: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    DisposableEffect(preview, lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) preview.pause()
        }
        lifecycle.addObserver(observer)
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) preview.pause()
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(preview, saving) { if (saving) preview.pause() }
    val close: () -> Unit = { if (!saving) { preview.pause(); onClose() } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("试听") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Art(preview.song.cover, Modifier.size(52.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Line(preview.song.title.ifBlank { "—" }, bold = true)
                        Line(preview.song.credit(), size = 13, color = ink)
                    }
                }
                Spacer(Modifier.height(8.dp))
                PreviewTimeline(preview, saving)
                preview.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !saving, onClick = { preview.pause(); onSave() }) {
                Text(if (saving) "正在保存…" else "保存到音乐库")
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("关闭") } }
    )
}

@Composable
private fun PreviewTimeline(preview: AudioPreview, saving: Boolean) {
    val duration = preview.audio.duration
    var dragging by remember(preview, saving) { mutableStateOf<Float?>(null) }
    val value = dragging ?: preview.position.toFloat()
    Slider(
        value = value, valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
        enabled = !saving && duration > 0,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            if (!saving) dragging?.let { preview.seek(it.toLong()) }
            dragging = null
        }
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Line(timeLabel(value.toLong()), size = 12, color = ink)
        FilledIconButton(enabled = !saving, onClick = preview::toggle, modifier = Modifier.size(48.dp)) {
            Icon(if (preview.playing) ic.Pause else ic.PlayArrow, if (preview.playing) "暂停" else "播放")
        }
        Line(timeLabel(duration), size = 12, color = ink)
    }
}
