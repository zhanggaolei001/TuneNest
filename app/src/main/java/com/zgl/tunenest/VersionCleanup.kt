package com.zgl.tunenest

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale

/** A plan is a read-only snapshot. Never infer the recording from the extension. */
data class VersionFile(val song: Song, val path: String, val digest: String, val codec: String) {
    val lossless get() = codec in setOf("audio/flac", "audio/raw", "audio/alac")
    val lossy get() = codec in setOf("audio/mpeg", "audio/mp4a-latm", "audio/opus", "audio/vorbis")
    val bitrate get() = song.quality.substringBefore(" kbps").substringAfterLast(' ').toIntOrNull() ?: 0
    val tags get() = listOf(song.artist, song.album, song.cover, song.lyrics, song.year).count { it.isNotBlank() }
    fun preserves(other: VersionFile): Boolean = with(other.song) {
        (cover.isBlank() || song.cover.isNotBlank()) && (lyrics.isBlank() || song.lyrics.isNotBlank()) &&
            (album.isBlank() || album.equals(song.album, true)) && (year.isBlank() || year == song.year) &&
            (track == 0 || track == song.track)
    }
    fun beats(other: VersionFile): Boolean = preserves(other) && (digest == other.digest ||
        (lossless && other.lossy) || (lossy && codec == other.codec && other.bitrate > 0 && bitrate >= other.bitrate + 32))
}

data class VersionGroup(val files: List<VersionFile>) {
    val best get() = files.first()
    fun suggestions(includeSimilar: Boolean): List<VersionFile> = files.drop(1).filter { other ->
        val known = best.digest == other.digest || best.song.id == other.song.id
        val album = best.song.album.trim()
        val similar = includeSimilar && album.isNotEmpty() && album.equals(other.song.album.trim(), true)
        (known || similar) && best.beats(other)
    }
}

data class CleanupChoice(val keep: VersionFile, val remove: List<VersionFile>)
data class CleanupResult(val replaced: Map<String, Song>, val skipped: List<String>)

internal fun Context.audioCodec(uri: String): String {
    val reader = MediaExtractor()
    return try {
        reader.setDataSource(this, Uri.parse(uri), null)
        (0 until reader.trackCount).mapNotNull { reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            .singleOrNull { it.startsWith("audio/") }.orEmpty()
    } catch (_: Exception) { "" } finally { reader.release() }
}

internal fun candidateSets(files: List<IndexedAudio>): List<List<IndexedAudio>> {
    // Anchor at the shortest duration, not the previous item: 0/3/6 seconds is not one group.
    val matches = mutableListOf<List<IndexedAudio>>()
    val byName = files.filter { it.song.offline && it.song.duration > 0 && it.song.size > 0 }.groupBy {
        val s = it.song
        if (s.artist.isBlank() || s.title.isBlank() || s.artist.trim() in setOf("未知歌手","—","<unknown>"))
            "size:${s.size}" to ""
        else s.title.trim().lowercase(Locale.ROOT) to s.artist.trim().lowercase(Locale.ROOT)
    }
    for (rows in byName.values) {
        if (rows.size < 2) continue
        val sorted = rows.sortedBy { it.song.duration }
        var start = 0
        while (start < sorted.size) {
            var end = start + 1
            while (end < sorted.size && sorted[end].song.duration - sorted[start].song.duration <= 3000) end++
            if (end > start + 1) matches += sorted.subList(start,end)
            start = end
        }
    }
    return matches
}

internal fun sortedVersions(rows: List<VersionFile>) = VersionGroup(rows.sortedWith(
    compareByDescending<VersionFile> { it.lossless }.thenByDescending { it.lossy }
        .thenByDescending { if (it.lossy) it.bitrate else 0 }.thenByDescending { it.tags }.thenBy { it.path }))

internal fun Context.deleteAudio(uri: String) = DocumentsContract.deleteDocument(contentResolver, Uri.parse(uri))
