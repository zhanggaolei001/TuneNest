package com.zgl.tunenest

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

/** name is the original display name. Use file.extension when publishing and delete file in finally. */
internal data class PickedAudio(val file: File, val name: String, val duration: Long)

private val videoExtensions = setOf("mp4", "m4v", "mov")
private val audioExtensions = setOf("flac", "mp3", "m4a", "ogg", "opus", "wav")

/** Runs in the caller's IO scope. Only open the user's document once, including for pipe-backed SAF. */
internal suspend fun preparePickedAudio(context: Context, uri: Uri): PickedAudio {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请从文件选择器选择本地音乐或视频" }
    val resolver = context.contentResolver
    currentCoroutineContext().ensureActive()
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }.orEmpty()
    val ext = name.substringAfterLast('.', "").lowercase()
    val video = ext in videoExtensions
    require(video || ext in audioExtensions) { "请选择音乐文件或带 AAC 音轨的 MP4、M4V、MOV 视频" }
    return prepareAudio(context, name, if (video) "m4a" else ext) { output ->
        val descriptor = resolver.openAssetFileDescriptor(uri, "r") ?: error("无法读取所选文件，请重新选择")
        descriptor.use { source ->
            if (!video) source.copyDocument(output)
            else if (OsConstants.S_ISREG(Os.fstat(source.fileDescriptor).st_mode) && source.length > 0L) {
                // Avoid a second full-size video on disk when Android provides a seekable descriptor.
                remuxAac(output) { setDataSource(source.fileDescriptor, source.startOffset, source.length) }
            } else {
                val staged = File.createTempFile("video-", ".$ext", output.parentFile)
                try {
                    source.copyDocument(staged)
                    remuxAac(output) { setDataSource(staged.absolutePath) }
                } finally { staged.delete() }
            }
        }
    }
}

/** The caller owns the cached personal recording. Never change or remove the source file. */
internal suspend fun prepareOwnAac(context: Context, input: File, expectedMs: Long): PickedAudio {
    require(expectedMs > 0) { "无法确认原音频时长" }
    val source = input.canonicalFile
    require(source.toPath().startsWith(context.cacheDir.canonicalFile.toPath()) && source.isFile) {
        "未找到缓存中的音频文件"
    }
    return prepareAudio(context, input.name, "m4a", expectedMs) { output ->
        RandomAccessFile(source, "r").use { file ->
            file.checkContainer()
            remuxAac(output) { setDataSource(file.fd) }
        }
    }
}

// MediaExtractor may silently report EOF for a truncated final fragment, even within 2 s of the end.
private suspend fun RandomAccessFile.checkContainer() {
    val scope = currentCoroutineContext()
    val end = length()
    var needsData = false
    var hasData = false
    while (filePointer < end) {
        scope.ensureActive()
        val start = filePointer
        require(end - start >= 8) { "音频文件不完整" }
        val size = readInt().toLong() and 0xffffffffL
        val kind = readInt()
        val bytes = when (size) {
            0L -> end - start
            1L -> readLong()
            else -> size
        }
        require(bytes in (filePointer - start)..(end - start)) { "音频文件不完整" }
        when (kind) {
            0x6d6f6f66 -> { // moof
                require(!needsData) { "音频片段不完整" }
                needsData = true
            }
            0x6d646174 -> { // mdat
                require(bytes > filePointer - start) { "音频片段为空" }
                needsData = false
                hasData = true
            }
        }
        seek(start + bytes)
    }
    require(hasData && !needsData) { "音频文件不完整" }
    seek(0)
}

private suspend fun prepareAudio(
    context: Context, name: String, extension: String, expectedMs: Long? = null,
    write: suspend (File) -> Unit
): PickedAudio {
    val cache = File(context.cacheDir, "picked")
    check(cache.isDirectory || cache.mkdirs() || cache.isDirectory) { "无法准备缓存目录，请检查可用空间" }
    val output = File.createTempFile("audio-", ".$extension", cache)
    try {
        currentCoroutineContext().ensureActive()
        write(output)
        currentCoroutineContext().ensureActive()
        val probe = MediaMetadataRetriever()
        val duration = try {
            probe.setDataSource(output.absolutePath)
            require(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") { "未找到可保存的音频" }
            probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally { probe.release() }
        require(duration > 0L) { "无法读取音频时长，请检查文件" }
        currentCoroutineContext().ensureActive()
        require(expectedMs == null || abs(duration - expectedMs) <= 2_000L) { "音频时长与原文件不符，可能未保存完整" }
        return PickedAudio(output, name, duration)
    } catch (failure: Throwable) {
        output.delete()
        throw failure
    }
}

private suspend fun AssetFileDescriptor.copyDocument(destination: File) {
    val expected = length
    val scope = currentCoroutineContext()
    createInputStream().use { input ->
        destination.outputStream().use { out ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                scope.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
        }
    }
    check(destination.length() > 0 && (expected < 0 || destination.length() == expected)) { "文件读取不完整，请重新选择" }
}

/** Android handles container parsing and writing. No decoding, transcoding, or track mixing. */
private suspend fun remuxAac(output: File, open: MediaExtractor.() -> Unit) {
    val scope = currentCoroutineContext()
    val extractor = MediaExtractor()
    try {
        extractor.open()
        require(extractor.drmInitData == null) { "这个音轨受保护，请选择其他文件" }
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } ?: error("这个视频没有 AAC 音轨，请选择其他文件")
        extractor.selectTrack(track)
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val index = muxer.addTrack(extractor.getTrackFormat(track))
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            val origin = extractor.sampleTime
            var written = false
            while (extractor.sampleTrackIndex == track) {
                scope.ensureActive()
                val flags = extractor.sampleFlags
                require(flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "这个音轨受保护，请选择其他文件" }
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                require(size > 0) { "音轨数据不完整，请选择其他文件" }
                val sync = if (flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, extractor.sampleTime - origin, sync)
                muxer.writeSampleData(index, buffer, info)
                written = true
                if (!extractor.advance()) break
            }
            check(written) { "视频中的音轨为空" }
            muxer.stop()
        } finally { runCatching { muxer.release() } }
    } finally { extractor.release() }
}
