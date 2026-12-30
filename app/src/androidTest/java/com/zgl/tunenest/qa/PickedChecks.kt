package com.zgl.tunenest.qa

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.zgl.tunenest.NestApplication
import com.zgl.tunenest.prepareOwnAac
import com.zgl.tunenest.preparePickedAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.abs

/** API 29+ emulator. Private content:// documents only, no library grant, MediaStore or network. */
internal suspend fun pickedChecks(app: NestApplication, out: Bundle) = withContext(Dispatchers.IO) {
    val dir = Files.createTempDirectory(app.cacheDir.toPath(), "qa-picked-").toFile()
    try {
        val source = File(dir, "自制测试.mp4")
        val silentVideo = File(dir, "无音轨.mp4")
        makeSample(source, withAudio = true)
        makeSample(silentVideo, withAudio = false)
        val original = source.readBytes()
        val videoOnly = silentVideo.readBytes()
        val frames = readAac(source, expectVideo = true)
        check(frames.size == 64 && !frames.first().contentEquals(frames.last()))
        val provider = PickedProvider(listOf(source, silentVideo).associateBy { it.name })
        val resolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(app) {
            override fun getCacheDir() = dir
            override fun getContentResolver() = resolver
        }
        val cache = File(dir, "picked")
        for (mode in listOf("file", "pipe")) {
            val uri = Uri.Builder().scheme("content").authority("qa.local").appendPath(mode)
                .appendPath(source.name).build()
            val picked = preparePickedAudio(context, uri)
            try {
                check(picked.file.parentFile == cache && picked.file.extension == "m4a" && picked.name == source.name)
                check(cache.listFiles()!!.single() == picked.file)
                val actual = readAac(picked.file, expectVideo = false)
                check(actual.size == frames.size && actual.indices.all { frames[it].contentEquals(actual[it]) })
                // 64 AAC-LC frames × 1024 samples / 32 kHz. Video deliberately lasts longer.
                check(abs(picked.duration - 2048L) <= 32L)
                check(source.readBytes().contentEquals(original))
                check(provider.opens[uri] == 1)
                out.putLong("pickedDurationMs_$mode", picked.duration)
            } finally { picked.file.delete() }
            val bad = uri.buildUpon().path("/$mode/${silentVideo.name}").build()
            val failure = runCatching { preparePickedAudio(context, bad) }.exceptionOrNull()
            check(failure is IllegalStateException && failure.message.orEmpty().contains("AAC"))
            check(provider.opens[bad] == 1 && silentVideo.readBytes().contentEquals(videoOnly))
            check(cache.listFiles()!!.isEmpty()) // Neither a partial M4A nor a copied MP4 survives.
        }
        // A broken provider can end a pipe normally despite promising a larger document.
        val short = Uri.parse("content://qa.local/short").buildUpon().appendPath(source.name).build()
        val failure = runCatching { preparePickedAudio(context, short) }.exceptionOrNull()
        check(failure is IllegalStateException && failure.message.orEmpty().contains("不完整"))
        check(provider.opens[short] == 1 && source.readBytes().contentEquals(original))
        check(cache.listFiles()!!.isEmpty())
        out.putBoolean("pickedShortPipeRejected", true)
        ownAacChecks(context, out)
        out.putBoolean("pickedOriginalAacOnly", true)
        out.putBoolean("pickedFileAndPipeCleanup", true)
    } finally { dir.deleteRecursively() }
}

private suspend fun ownAacChecks(context: Context, out: Bundle) {
    val dir = context.cacheDir
    val cache = File(dir, "picked")
    val input = File(dir, "自制录音.m4s")
    makeSample(input, withAudio = true, withVideo = false)
    val original = input.readBytes()
    val frames = readAac(input, expectVideo = false)
    check(frames.size == 64)
    val copy = prepareOwnAac(context, input, 2048L)
    try {
        check(copy.name == input.name && copy.file.extension == "m4a" && copy.file.parentFile == cache)
        check(cache.listFiles()!!.single() == copy.file && abs(copy.duration - 2048L) <= 32L)
        val result = readAac(copy.file, expectVideo = false)
        check(result.size == frames.size && frames.indices.all { frames[it].contentEquals(result[it]) })
        check(input.readBytes().contentEquals(original))
        out.putBoolean("ownAacPreservesSamplesAndSource", true)
    } finally { copy.file.delete() }

    suspend fun reject(file: File, expected: Long, reason: String) {
        val before = file.readBytes()
        val error = runCatching { prepareOwnAac(context, file, expected) }.exceptionOrNull()
        check(error is IllegalArgumentException && reason in error.message.orEmpty()) {
            "Expected $reason for ${file.name}, got $error"
        }
        check(file.readBytes().contentEquals(before) && cache.listFiles()!!.isEmpty())
    }
    reject(input, 0L, "时长") // Unknown original duration.
    reject(input, 5100L, "时长") // A valid remux must still be discarded after a duration mismatch.
    val damaged = File(dir, "断流.m4s")
    damaged.writeBytes(original.copyOf(original.size - 1))
    reject(damaged, 2048L, "不完整")
    // A playable prefix with a trailing fragment header but no payload can pass a duration check.
    damaged.writeBytes(original + byteArrayOf(0, 0, 0, 8) + "moof".toByteArray())
    reject(damaged, 2048L, "不完整")
    check(input.readBytes().contentEquals(original))
    out.putBoolean("ownAacRejectsIncompleteAndCleansUp", true)
}

/** A read-only, in-process picker. Use Android's pipe helper to exercise the non-seekable branch. */
private class PickedProvider(val documents: Map<String, File>) : ContentProvider() {
    val opens = mutableMapOf<Uri, Int>()
    override fun onCreate() = true
    override fun getType(uri: Uri) = "video/mp4"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { newRow().add(uri.lastPathSegment) }
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        val size = if (uri.pathSegments.first() == "short") {
            documents.getValue(requireNotNull(uri.lastPathSegment)).length()
        } else AssetFileDescriptor.UNKNOWN_LENGTH
        return AssetFileDescriptor(openFile(uri, mode), 0L, size)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        check(mode == "r")
        val file = documents.getValue(requireNotNull(uri.lastPathSegment))
        opens[uri] = (opens[uri] ?: 0) + 1
        if (uri.pathSegments.first() == "file") return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return openPipeHelper(uri, "video/mp4", null, file) { fd, _, _, _, _ ->
            ParcelFileDescriptor.AutoCloseOutputStream(fd).use { output ->
                if (uri.pathSegments.first() == "short") output.write(file.readBytes(), 0, file.length().toInt() / 2)
                else file.inputStream().use { it.copyTo(output) }
            }
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri = error("read only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
}

private fun readAac(file: File, expectVideo: Boolean): List<ByteArray> {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.path)
        val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
        check(tracks.size == (if (expectVideo) 2 else 1) && (MediaFormat.MIMETYPE_VIDEO_AVC in tracks) == expectVideo)
        val index = tracks.indices.single { tracks[it] == MediaFormat.MIMETYPE_AUDIO_AAC }
        val format = extractor.getTrackFormat(index)
        check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 32000 && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
        extractor.selectTrack(index)
        val buf = ByteBuffer.allocate(4096)
        return buildList {
            while (extractor.sampleTrackIndex == index) {
                buf.clear()
                val count = extractor.readSampleData(buf, 0)
                check(count > 0 && abs(extractor.sampleTime - size * 32000L) <= 1000L)
                add(buf.array().copyOf(count))
                if (!extractor.advance()) break
            }
        }
    } finally { extractor.release() }
}

internal fun syntheticAacBytes(dir: File): ByteArray {
    val sample = File.createTempFile("synthetic-", ".m4a", dir)
    return try {
        makeSample(sample, withAudio = true, withVideo = false)
        sample.readBytes()
    } finally { sample.delete() }
}

// Tiny elementary samples generated locally with FFmpeg lavfi: black 64x64 baseline AVC,
// mono AAC-LC 32 kHz silence and a 1 kHz oscillator. No external audio, video or codec required.
private fun makeSample(file: File, withAudio: Boolean, withVideo: Boolean = true) {
    fun packet(hex: String) = ByteBuffer.wrap(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
    val black = packet("00000001658884057fffff0f45000142df2727275d75d75d75d75d75d780")
    val quiet = packet("01182007")
    val beep = packet("00e82d11764431144c2254fffc13ffff71a2d25dc00c0c0c0c0c0c0c0c0c0ce2533b6c2f110065ac351af00a65d4946067b4242424242424242424242426efd1e79e79e79efa3cf3cf7d39de79e79e79e79ee0")
    val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
        val video = if (withVideo) muxer.addTrack(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 64, 64).apply {
            setByteBuffer("csd-0", packet("000000016742c00ad90426c044000003000400000300083c489920"))
            setByteBuffer("csd-1", packet("0000000168cb83cb20"))
        }) else -1
        val audio = if (withAudio) muxer.addTrack(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 32000, 1).apply {
            setByteBuffer("csd-0", packet("1288"))
        }) else -1
        muxer.start()
        fun write(track: Int, timeUs: Long, data: ByteBuffer) {
            muxer.writeSampleData(track, data.duplicate(), MediaCodec.BufferInfo().apply {
                set(0, data.remaining(), timeUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            })
        }
        if (withVideo) repeat(3) { second -> write(video, second * 1_000_000L, black) }
        if (withAudio) repeat(64) { i -> write(audio, i * 32000L, if (i < 32) quiet else beep) }
        muxer.stop()
    } finally { muxer.release() }
}
