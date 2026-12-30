package com.zgl.tunenest

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import com.zgl.musicformat.TagBridge
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.UUID

internal data class IndexedAudio(val key: String, val path: String, val song: Song)

/** SAF document IDs identify files, not recording versions. All calls run off the UI thread. */
internal class MusicDocuments(private val app: Context) {
    private val resolver get() = app.contentResolver
    private val pictureDir = File(app.filesDir, "local-covers")
    private val extensions = mapOf("mp3" to "audio/mpeg", "m4a" to "audio/mp4", "flac" to "audio/flac",
        "wav" to "audio/wav", "ogg" to "audio/ogg", "opus" to "audio/opus", "aac" to "audio/aac",
        "ape" to "audio/ape", "aiff" to "audio/aiff", "wma" to "audio/x-ms-wma", "wv" to "audio/wavpack")
    private data class Child(val uri: Uri, val name: String, val dir: Boolean, val size: Long) {
        val ext get() = name.substringAfterLast('.', "").lowercase()
        val stem get() = name.substringBeforeLast('.')
    }
    private fun checkRunning() {
        if (Thread.currentThread().isInterrupted) throw IOException("操作已取消")
    }
    fun identity(uri: Uri): String = "${uri.authority}:${Docs.getDocumentId(uri)}"
    fun belongsTo(tree: Uri, file: String): Boolean = runCatching {
        val uri = Uri.parse(file)
        tree.authority == uri.authority && Docs.getTreeDocumentId(tree) == Docs.getTreeDocumentId(uri)
    }.getOrDefault(false)
    fun readable(file: String): Boolean = runCatching {
        resolver.openFileDescriptor(Uri.parse(file), "r")?.use { it.statSize != 0L } == true
    }.getOrDefault(false)

    private fun children(tree: Uri, parent: Uri): List<Child> {
        val uri = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getDocumentId(parent))
        val fields = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE, Doc.COLUMN_SIZE)
        val rows = resolver.query(uri, fields, null, null, null) ?: throw IOException("无法读取音乐目录，请重新授权")
        return rows.use {
            if (it.extras.getBoolean(Docs.EXTRA_LOADING) || it.extras.getString(Docs.EXTRA_ERROR) != null)
                throw IOException("音乐目录尚未就绪，请稍后刷新")
            val id = it.getColumnIndexOrThrow(Doc.COLUMN_DOCUMENT_ID)
            val name = it.getColumnIndexOrThrow(Doc.COLUMN_DISPLAY_NAME)
            val mime = it.getColumnIndexOrThrow(Doc.COLUMN_MIME_TYPE)
            val size = it.getColumnIndex(Doc.COLUMN_SIZE)
            val result = mutableListOf<Child>()
            while (it.moveToNext()) {
                checkRunning()
                val docId = it.getString(id) ?: throw IOException("无法识别音乐目录中的文件")
                val label = it.getString(name) ?: throw IOException("文件夹未提供文件名")
                result.add(Child(Docs.buildDocumentUriUsingTree(tree, docId), label,
                    it.getString(mime) == Doc.MIME_TYPE_DIR, if (size < 0 || it.isNull(size)) -1L else it.getLong(size)))
            }
            result
        }
    }

    fun scan(tree: Uri): List<IndexedAudio> {
        require(tree.scheme == "content" && Docs.isTreeUri(tree)) { "请先选择音乐文件夹" }
        val pending = ArrayDeque<Pair<Uri,String>>()
        val visited = hashSetOf<String>()
        pending.add(Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree)) to "")
        val inventory = ArrayList<IndexedAudio>()
        while (pending.isNotEmpty()) {
            checkRunning()
            val (folder, prefix) = pending.removeFirst()
            if (!visited.add(identity(folder))) continue
            val entries = children(tree, folder)
            val byName = uniqueNames(entries)
            val stems = entries.filter { !it.dir && it.ext in extensions }.groupingBy { it.stem.lowercase() }.eachCount()
            for (file in entries) {
                checkRunning()
                if (file.dir && file.name == ".alger-library") continue
                if (file.dir) {
                    pending.add(file.uri to "$prefix${file.name}/")
                } else if (file.ext in extensions && visited.add(identity(file.uri))) {
                    val info = readSong(file, if (stems[file.stem.lowercase()] == 1) byName else emptyMap())
                    inventory.add(IndexedAudio(identity(file.uri), prefix + file.name, info))
                }
            }
        }
        return inventory
    }

    private fun uniqueNames(entries: List<Child>) = entries.filterNot { it.dir }.groupBy { it.name.lowercase() }
        .mapNotNull { (name, items) -> items.singleOrNull()?.let { name to it } }.toMap()

    private fun readSong(file: Child, byName: Map<String, Child>): Song {
        var fields = JSONObject()
        var picture: ByteArray? = null
        var duration = 0L
        var bitrate = 0L
        var year = ""
        var track = 0
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(app, file.uri)
            duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            bitrate = (metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L) / 1000
            year = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty()
            track = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0
            fields.put("TITLE", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE))
            fields.put("ARTIST", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
            fields.put("ALBUM", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))
            picture = metadata.embeddedPicture?.takeIf { it.size <= MAX_IMAGE }
        } catch (error: SecurityException) { throw error }
        catch (_: Exception) {
            // TagLib can still read metadata for some formats unsupported by the device decoder.
        } finally { runCatching { metadata.release() } }
        try {
            resolver.openFileDescriptor(file.uri, "r")?.use { fd ->
                val tags = JSONObject(TagBridge.libraryFields(fd.fd))
                for (key in tags.keys()) tags.optString(key).takeIf { it.isNotBlank() }?.let { fields.put(key, it) }
                if (picture == null) picture = TagBridge.embeddedPicture(fd.fd, MAX_IMAGE)
            }
        } catch (error: SecurityException) { throw error }
        catch (_: Exception) { /* Keep the platform result for read-only, unseekable or malformed media. */ }
        catch (_: LinkageError) { /* Unsupported ABI: the platform can still read this file. */ }
        val stem = file.stem.lowercase()
        val external = byName["$stem.lrc"] ?: byName["$stem.txt"]
        val lyrics = external?.let { sidecar -> runCatching {
            resolver.openInputStream(sidecar.uri)?.use { it.bounded(256 * 1024).toString(Charsets.UTF_8).removePrefix("\uFEFF") }
        }.getOrNull() }?.takeIf { it.isNotBlank() } ?: fields.optString("LYRICS").take(128 * 1024)
        val cover = picture?.let { artworkUri(it) } ?: listOf("$stem.jpg", "$stem.jpeg", "$stem.png", "cover.jpg", "folder.jpg")
            .firstNotNullOfOrNull { byName[it]?.uri?.toString() }.orEmpty()
        val quality = file.ext.uppercase() + if (bitrate > 0) " · $bitrate kbps" else ""
        return Song("local:${UUID.randomUUID()}", fields.optString("TITLE").ifBlank { file.stem }.take(2048),
            fields.optString("ARTIST").take(2048), fields.optString("ALBUM").take(2048), duration, cover, file.uri.toString(), lyrics,
            quality = quality, available = duration > 0 && file.size != 0L, size = file.size.coerceAtLeast(0), year = fields.optString("DATE", year).take(10), track = fields.optString("TRACKNUMBER").substringBefore('/').toIntOrNull() ?: track)
    }

    private fun artworkUri(data: ByteArray): String? = runCatching {
        pictureDir.mkdirs()
        val target = File(pictureDir, hash(data) + ".img")
        if (!target.isFile || target.length() != data.size.toLong()) {
            val temp = File.createTempFile("art-", ".tmp", pictureDir)
            try { temp.writeBytes(data); if (!temp.renameTo(target)) throw IOException("封面无法保存") }
            finally { temp.delete() }
        }
        Uri.fromFile(target).toString()
    }.getOrNull()

    private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).hex()

    fun sha256(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = resolver.openInputStream(Uri.parse(uri)) ?: throw IOException("无法读取音乐文件，请重新扫描")
        stream.use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                checkRunning()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun InputStream.bounded(maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = read(b)
            if (n < 0) break
            if (n + out.size() > maxBytes) throw IOException("歌词文件过大")
            out.write(b, 0, n)
        }
        return out.toByteArray()
    }

    // A SAF rename and a SQLite commit cannot be atomic together. Record the expected bytes before
    // renaming so a restarted worker (or a read-only rescan) can recognize an already published file.
    private fun journal(tree: Uri) = AtomicFile(File(app.noBackupFilesDir, "publish-${hash(tree.toString().toByteArray())}.json"))
    fun finish(tree: Uri) = journal(tree).delete()
    fun recover(tree: Uri): IndexedAudio? {
        val bytes = try { journal(tree).readFully() } catch (_: java.io.FileNotFoundException) { return null }
        val row = JSONObject(bytes.toString(Charsets.UTF_8))
        val directory = Uri.parse(row.getString("directory"))
        require(belongsTo(tree, directory.toString())) { "请重新选择原音乐文件夹" }
        val entries = try { children(tree, directory) } catch (_: java.io.FileNotFoundException) { return null }
        val file = entries.singleOrNull { !it.dir && it.name == row.getString("name") } ?: return null
        if (sha256(file.uri.toString()) != row.getString("digest")) return null
        val info = readSong(file, uniqueNames(entries)).copy(id = row.getString("id"),
            source = row.getString("source"), sourceId = row.getString("sourceId"))
        return IndexedAudio(identity(file.uri), row.getString("path"), info)
    }

    private fun verifyAudio(file: File, ext: String): Long {
        val probe = MediaMetadataRetriever()
        try {
            probe.setDataSource(file.path)
            val type = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.lowercase()
            val expected = when (ext) {
                "m4a" -> setOf("audio/mp4", "audio/x-m4a", "video/mp4")
                "wav" -> setOf("audio/wav", "audio/x-wav")
                "ogg", "opus" -> setOf("audio/ogg", "application/ogg", "audio/opus", "audio/vorbis")
                "flac" -> setOf("audio/flac", "audio/x-flac")
                else -> setOf(extensions.getValue(ext))
            }
            require(type in expected && probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") { "文件内容与音频格式不符，请核对来源" }
            return probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally { runCatching { probe.release() } }
    }

    /** Prepare on a private copy. Only documents created by this operation can be removed on failure. */
    fun publish(tree: Uri, song: Song, original: File, extension: String, artwork: ByteArray?,
                commit: (IndexedAudio) -> Unit): Song {
        val ext = extension.lowercase().removePrefix(".").let { if (it == "mp4") "m4a" else it }
        require(ext != "aac") { "裸 AAC 无法可靠写入标签，请选择 M4A 或其他音频格式" }
        require(ext in setOf("mp3", "m4a", "flac", "wav", "ogg", "opus")) { "不支持保存这种音频格式" }
        require(original.isFile && original.length() > 0L && song.title.isNotBlank()) { "音频不完整或缺少歌名" }
        require(song.lyrics.length <= 256 * 1024 && listOf(song.title, song.artist, song.album).all { it.length <= 2048 }) { "歌曲资料过长" }
        val staged = File.createTempFile("tag-", ".$ext", app.cacheDir)
        val created = mutableListOf<Uri>()
        var renamePending = false
        try {
            checkRunning()
            val coverMime = artwork?.takeIf { it.size <= MAX_IMAGE }?.let { bytes ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.outMimeType?.takeIf { it == "image/jpeg" || it == "image/png" }
            }
            val cover = artwork?.takeIf { coverMime != null }
            val basic = linkedMapOf("TITLE" to song.title, "ARTIST" to song.artist, "ALBUM" to song.album,
                "DATE" to song.year, "TRACKNUMBER" to song.track.takeIf { it > 0 }?.toString().orEmpty()).filterValues { it.isNotBlank() }
            val lyrics = song.lyrics.trim()
            require(lyrics.toByteArray().size <= 256 * 1024) { "歌词文件过大" }
            val full = if (lyrics.isBlank()) basic else basic + ("LYRICS" to lyrics)
            fun tag(fields: Map<String, String>, image: ByteArray?) {
                original.inputStream().use { input ->
                    staged.outputStream().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            checkRunning()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
                checkRunning()
                try {
                    TagBridge.applyFields(staged.path, fields.keys.toTypedArray(), fields.values.toTypedArray(), image, coverMime)
                } catch (error: LinkageError) { throw IOException("当前设备不支持写入歌曲资料", error) }
            }
            var separateCover = false
            try { tag(full, cover) }
            catch (_: IOException) {
                // Some containers cannot embed images or lyrics. Keep them alongside the verified audio.
                try { tag(basic, null) }
                catch (error: IOException) { throw IOException("歌曲资料写入失败，请重试", error) }
                separateCover = cover != null
            }
            val duration = verifyAudio(staged, ext)
            require(duration > 0 && (song.duration <= 0 || kotlin.math.abs(duration - song.duration) <= 3000)) { "音频长度与歌曲不符，请核对版本" }
            val folders = listOf(song.artist, song.album).map(::safeName).filter { it.isNotEmpty() }
            var directory = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
            for (folder in folders) {
                val matches = children(tree, directory).filter { it.name == folder }
                require(matches.size <= 1) { "存在重名目录，请先确认音乐目录" }
                val found = matches.singleOrNull()
                directory = when {
                    found == null -> {
                        val made = Docs.createDocument(resolver, directory, Doc.MIME_TYPE_DIR, folder)
                            ?: throw IOException("无法创建音乐子目录，请检查目录写入权限")
                        children(tree, directory).singleOrNull { it.dir && it.name == folder && identity(it.uri) == identity(made) }?.uri
                            ?: throw IOException("目录名称已被更改，请检查音乐文件夹")
                    }
                    found.dir -> found.uri
                    else -> throw IOException("同名文件占用了音乐目录")
                }
            }
            val existing = children(tree, directory)
            val occupied = existing.mapTo(hashSetOf()) { it.stem.lowercase() }
            val base = safeName(listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString(" - ")).ifEmpty { "歌曲" }
            var stem = base
            var index = 2
            while (stem.lowercase() in occupied) stem = "$base (${index++})"
            val createdIds = existing.mapTo(hashSetOf()) { identity(it.uri) }
            fun create(name: String, type: String): Uri {
                checkRunning()
                val uri = Docs.createDocument(resolver, directory, type, name) ?: throw IOException("无法在所选目录创建文件")
                if (!createdIds.add(identity(uri))) throw IOException("该目录中已有同名文件，已停止写入")
                val actual = children(tree, directory).singleOrNull { identity(it.uri) == identity(uri) }
                require(actual != null && !actual.dir && actual.size <= 0) { "未能确认新建文件，已停止写入" }
                created.add(uri)
                require(actual.name == name || name.startsWith(".tunenest-") && name.endsWith(".part") &&
                    actual.name.startsWith(name.trimStart('.')) && actual.ext !in extensions) { "目录更改了文件名，请更换音乐文件夹" }
                return uri
            }
            fun put(uri: Uri, input: InputStream): String {
                val originalHash = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(128 * 1024)
                input.use { source ->
                    val output = resolver.openOutputStream(uri, "w") ?: throw IOException("无法写入所选目录")
                    output.use {
                        while (true) {
                            checkRunning()
                            val n = source.read(buf)
                            if (n < 0) break
                            it.write(buf, 0, n)
                            originalHash.update(buf, 0, n)
                        }
                    }
                }
                val digest = originalHash.digest().hex()
                if (digest != sha256(uri.toString())) throw IOException("文件未完整保存，请检查可用空间")
                return digest
            }
            // Write the audio with a private temporary name so a crash cannot index partial bytes.
            val temp = create(".tunenest-${UUID.randomUUID()}.part", "application/octet-stream")
            val digest = put(temp, staged.inputStream())
            if (lyrics.isNotEmpty()) {
                val lyricExt = if (Regex("\\[\\d+:\\d{2}").containsMatchIn(lyrics)) "lrc" else "txt"
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(lyricExt) ?: "application/octet-stream"
                put(create("$stem.$lyricExt", mime), lyrics.byteInputStream())
            }
            if (separateCover && cover != null && coverMime != null) {
                val suffix = if (coverMime == "image/png") "png" else "jpg"
                val image = create("$stem.$suffix", coverMime)
                put(image, cover.inputStream())
            }
            checkRunning()
            val name = "$stem.$ext"
            val path = (folders + name).joinToString("/")
            val beforeRename = children(tree, directory)
            require(beforeRename.none { it.name.equals(name, ignoreCase = true) }) { "目录中已有同名文件，已停止写入" }
            val intent = JSONObject().put("directory", directory.toString()).put("name", name).put("path", path)
                .put("digest", digest).put("id", song.id).put("source", song.source).put("sourceId", song.sourceId)
            val log = journal(tree)
            val stream = log.startWrite()
            try { stream.write(intent.toString().toByteArray()); log.finishWrite(stream) }
            catch (failure: Throwable) { log.failWrite(stream); throw failure }
            renamePending = true
            checkRunning()
            val published = Docs.renameDocument(resolver, temp, name) ?: throw IOException("此目录不支持重命名，请更换音乐文件夹")
            renamePending = false
            created.remove(temp)
            if (identity(published) != identity(temp) && beforeRename.any { identity(it.uri) == identity(published) }) throw IOException("目标文件名冲突，已保留原件")
            created.add(published)
            val afterRename = children(tree, directory)
            val saved = afterRename.singleOrNull { identity(it.uri) == identity(published) }
                ?: throw IOException("保存的文件无法读取")
            require(saved.name == name && (saved.size < 0 || saved.size == staged.length())) { "目录更改了文件名或大小，请换一个目录" }
            // Use the same readback as a later scan: retain existing embedded tags on direct imports,
            // and never claim a downloaded picture or lyric that the provider did not expose.
            val result = readSong(saved, uniqueNames(afterRename)).copy(id = song.id, source = song.source,
                sourceId = song.sourceId, size = staged.length())
            require(result.offline) { "所选文件夹中的音频无法读取，请换一个音乐目录" }
            // A verified final file must survive index write failure. Recovery can adopt it next time.
            created.clear()
            commit(IndexedAudio(identity(published), path, result))
            finish(tree)
            return result
        } finally {
            if (renamePending) finish(tree)
            for (uri in created.asReversed()) runCatching { Docs.deleteDocument(resolver, uri) }
            staged.delete()
        }
    }

    private fun safeName(value: String): String {
        val clean = value.take(202).replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_").trim().trim('.')
        var end = if (clean.lastOrNull()?.isHighSurrogate() == true) clean.length - 1 else clean.length
        while (end > 0 && clean.substring(0, end).toByteArray().size > 200) end = clean.offsetByCodePoints(end, -1)
        return clean.take(end).trimEnd().trimEnd('.')
    }

    private companion object { const val MAX_IMAGE = 8 * 1024 * 1024 }
}
