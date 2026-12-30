package com.zgl.tunenest

import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** One pending import per screen. Never put a preview URI into a playlist or MediaSession. */
class AudioImports internal constructor(
    private val app: NestApplication,
    private val scope: CoroutineScope,
    private val pauseQueue: () -> Unit,
    private val publish: suspend (Song, Hit?, PickedAudio) -> Boolean
) {
    internal var preview by mutableStateOf<AudioPreview?>(null); private set
    internal var busy by mutableStateOf(false); private set
    internal var problem by mutableStateOf<String?>(null); private set
    internal var preparing by mutableStateOf(false); private set
    internal var foreground = false
    private var personal = false
    private var task: Job? = null

    internal fun pick(song: Song, video: Hit?, uri: Uri, listen: Boolean) =
        prepare(song, video, listen, false) { preparePickedAudio(app, uri) }

    internal fun personal(song: Song, approval: PersonalRecording, listen: Boolean) =
        prepare(song, approval.hit, listen, true) { approval.read(app) }

    private fun prepare(song: Song, video: Hit?, listen: Boolean, own: Boolean, load: suspend () -> PickedAudio) {
        if (busy || preview != null) return
        personal = own
        preparing = true
        runTask {
            var prepared: PickedAudio? = null
            try {
                // Keep ownership even if cancellation wins the dispatcher handoff.
                withContext(Dispatchers.IO) { prepared = load() }
                preparing = false
                val audio = checkNotNull(prepared)
                if (listen) {
                    val session = AudioPreview(app, song, audio, video)
                    try { if (foreground) { pauseQueue(); session.start() } }
                    catch (e: Exception) { session.release(); throw e }
                    preview = session
                    prepared = null
                } else publish(song, video, audio)
            } finally { prepared?.file?.delete() }
        }
    }

    internal fun save() {
        val selected = preview ?: return
        if (busy) return
        selected.pause()
        runTask { if (publish(selected.song, selected.video, selected.audio)) close() }
    }
    private fun runTask(block: suspend () -> Unit) {
        busy = true
        problem = null
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive) problem = e.safeText() }
            finally {
                if (task === coroutineContext.job) {
                    preparing = false
                    busy = false
                    task = null
                    if (preview == null) personal = false
                }
            }
        }
        task = next
        next.start()
    }
    internal fun dismissProblem() { problem = null }
    internal fun close() {
        preview?.let { it.release(); it.audio.file.delete() }
        preview = null
        personal = false
    }
    internal fun accountChanged() { if (personal) release() }
    internal fun release() {
        val old = task
        task = null
        old?.cancel()
        preparing = false
        busy = false
        // Do not delete the source out from under a file copy already in progress.
        val session = preview
        if (session != null && old != null) {
            session.release()
            preview = null
            old.invokeOnCompletion { session.audio.file.delete() }
        }
        close()
        problem = null
    }
}
