package com.zgl.tunenest

import android.app.*
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.work.*
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val ACTIVE="下载中"
private const val WAIT="等待中"
private const val PAUSED="已暂停"
private const val DONE="已完成"
private const val FAIL="失败"
private data class JobRow(val task:Transfer,val run:String,val root:String,val quality:AudioQuality? = null)
private val allowed=setOf("flac","mp3","m4a","wav","ogg","opus")

class Transfers(private val app:NestApplication) {
    private val store=app.getSharedPreferences("transfers",Context.MODE_PRIVATE)
    private val json=Gson()
    private val wm=WorkManager.getInstance(app)
    private val rows=store.all.values.mapNotNull { runCatching { json.fromJson(it as String,JobRow::class.java) }.getOrNull() }.associateByTo(linkedMapOf()) { it.task.id }
    val state=MutableStateFlow(rows.values.map { it.task })
    private val publishing=mutableSetOf<String>()
    private fun location(id:String,suffix:String)=File(app.noBackupFilesDir,"job-$id.$suffix")
    private fun update(row:JobRow){
        rows[row.task.id]=row
        store.edit().putString(row.task.id,json.toJson(row)).apply()
        state.value=rows.values.map { it.task }.reversed()
    }
    @Synchronized fun enqueue(songs:List<Song>){
        val quality = AudioQuality.saved(app.prefs, "downloadQuality")
        songs.forEach { song ->
            if(rows.values.none { it.task.song.id==song.id && it.task.status in setOf(ACTIVE,WAIT,PAUSED,FAIL) }){
                schedule(Transfer(UUID.randomUUID().toString(),song,WAIT), quality)
            }
        }
    }
    @Synchronized fun importUrl(raw:String,title:String,artist:String){
        val url=raw.toHttpUrlOrNull()
        require(url!=null && url.isHttps && url.username.isBlank() && url.password.isBlank()) { "请输入可直接访问的 HTTPS 音频链接" }
        val fileName=url.pathSegments.last()
        val ext=fileName.substringAfterLast('.',"").lowercase()
        require(ext.isNotBlank()){ "链接路径需包含音频扩展名，例如 .flac 或 .mp3" }
        require(ext in allowed){ "不支持这种音频格式，请选择 FLAC、MP3 或 M4A 等文件" }
        val id=UUID.randomUUID().toString()
        location(id,"link").writeBytes(PrivateStore.seal(url.toString()))
        schedule(Transfer(id,Song("import:$id",title.ifBlank { fileName.substringBeforeLast('.').ifBlank { "未命名" } },artist,source="import",sourceId=id),WAIT))
    }
    private fun schedule(task:Transfer, quality: AudioQuality = AudioQuality.BEST){
        val work=OneTimeWorkRequestBuilder<AudioWorker>().setInputData(workDataOf("task" to task.id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS).build()
        val root=app.prefs.getString("root",null).orEmpty()
        require(root.isNotBlank()){ "请先选择音乐文件夹" }
        update(JobRow(task.copy(status=WAIT,error=""),work.id.toString(),root,quality))
        wm.enqueueUniqueWork(task.id,ExistingWorkPolicy.REPLACE,work)
    }
    @Synchronized fun forgetRemoved(uris: Set<String>) {
        val removed = rows.values.filter { it.task.status == DONE && it.task.song.uri in uris }
        if (removed.isEmpty()) return
        val editor = store.edit()
        removed.forEach { rows.remove(it.task.id); editor.remove(it.task.id) }
        editor.apply()
        state.value = rows.values.map { it.task }.reversed()
    }
    @Synchronized fun action(task:Transfer,action:String){
        val row=rows[task.id] ?: return
        require(task.id !in publishing) { "文件即将写入完成" }
        when(action){
            "暂停" -> if(row.task.status in setOf(ACTIVE,WAIT)) {
                update(row.copy(task=row.task.copy(status=PAUSED),run=""));wm.cancelUniqueWork(task.id)
            }
            "继续","重试" -> if(row.task.status in setOf(PAUSED,FAIL)) schedule(row.task, row.quality ?: AudioQuality.BEST)
            "取消","删除记录" -> {
                rows.remove(task.id);store.edit().remove(task.id).apply()
                wm.cancelUniqueWork(task.id);clean(task.id);state.value=rows.values.map { it.task }.reversed()
            }
        }
    }
    private fun clean(id:String){ listOf("part","etag","link").forEach { location(id,it).delete() } }
    private fun current(id:String,run:String) = rows[id]?.takeIf { it.run==run && it.task.status in setOf(WAIT,ACTIVE) } ?: throw CancellationException()
    @Synchronized private fun change(id:String,run:String,status:String,percent:Int?=null,error:String=""):Transfer {
        val row=current(id,run)
        val next=row.task.copy(status=status,percent=percent ?: row.task.percent,error=error)
        if(row.task!=next) update(row.copy(task=next))
        return next
    }
    suspend fun execute(id:String,run:String,attempt:Int):Boolean {
        val song=change(id,run,ACTIVE).song
        try {
            val info=if(song.source=="netease") {
                val quality = synchronized(this) { current(id,run).quality } ?: AudioQuality.BEST
                app.sources.resolve(song,true,quality)
            } else {
                val url=PrivateStore.open(location(id,"link").readBytes())
                Stream(url,url.toHttpUrlOrNull()!!.pathSegments.last().substringAfterLast('.').lowercase())
            }
            check(info.ext in allowed && info.url.startsWith("https://")) { "不支持此音频格式" }
            val enriched=if(song.source=="netease") runCatching { app.sources.enrich(song) }.getOrDefault(song) else song
            val part=location(id,"part")
            val key=app.key(song,info)
            // Resolution above always checks download permission, including on a full cache hit.
            if (key == null || !copyVerifiedCache(id, run, part, info, key)) {
                fetch(id, run, part, info)
                if (!verified(part, info)) {
                    location(id,"etag").delete()
                    part.delete()
                    error("音频文件校验失败，请重新下载")
                }
            }
            val cover=app.loadCover(enriched)
            currentCoroutineContext().ensureActive()
            val root=synchronized(this){ current(id,run).root.also { publishing+=id } }
            check(root==app.prefs.getString("root",null)) { "音乐文件夹已更改，请确认后重试" }
            val result=app.library.save(root,enriched,part,info.ext,cover)
            synchronized(this){
                val row=current(id,run)
                update(row.copy(task=Transfer(id,result.copy(lyrics=""),DONE,100)));clean(id)
            }
            return true
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            currentCoroutineContext().ensureActive()
            if(e is IOException && attempt<2){change(id,run,WAIT);return false}
            change(id,run,FAIL,error=e.safeText());return true
        }finally { synchronized(this){ publishing-=id } }
    }
    private suspend fun verified(file: File, info: Stream): Boolean {
        if (file.length() <= 0 || (info.size > 0 && file.length() != info.size)) return false
        val expected = info.checksum ?: return true // Normal network transfer only; never a cache hit.
        val digest = MessageDigest.getInstance(expected.algorithm)
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expected.hex
    }

    private suspend fun copyVerifiedCache(id: String, run: String, part: File, info: Stream, key: String): Boolean {
        if (info.checksum == null || info.size <= 0 || !app.audio.isCached(key, 0, info.size)) return false
        // Never resume a partial cache copy with a validator from an earlier network transfer.
        location(id,"etag").delete()
        val cached = CacheDataSource.Factory().setCache(app.audio).setUpstreamDataSourceFactory(null).createDataSource()
        try {
            try {
                cached.open(DataSpec.Builder().setUri(info.url).setKey(key).setLength(info.size).build())
                part.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        synchronized(this) { current(id, run) }
                        val n = cached.read(buf, 0, buf.size)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            } finally { cached.close() }
            if (verified(part, info)) return true
            app.audio.removeResource(key)
        } catch (_: IOException) {
            // A cache span may have been evicted between isCached and open.
        }
        part.delete()
        currentCoroutineContext().ensureActive()
        synchronized(this) { current(id, run) }
        return false
    }

    private suspend fun fetch(id:String,run:String,part:File,info:Stream) {
        val marker=location(id,"etag")
        val validator=marker.takeIf { it.isFile }?.readText().orEmpty()
        val start=if(validator.isNotBlank()) part.length() else 0L
        val req=Request.Builder().url(info.url).header("Accept-Encoding","identity")
        info.headers.forEach { (name,value)->req.header(name,value) }
        if(start>0) req.header("Range","bytes=$start-").header("If-Range",validator)
        app.http.newCall(req.build()).execute().use { resp ->
            currentCoroutineContext().ensureActive()
            synchronized(this){ current(id,run) }
            if(resp.code==416 && start>0){ marker.delete(); throw IOException("请重新下载") }
            if(resp.code !in listOf(200,206)) throw IOException("下载未成功")
            val body=resp.body ?: throw IOException()
            val type=body.contentType()?.type
            require(type==null || type in listOf("audio","video","application","binary")){"链接没有返回音频"}
            val append=resp.code==206
            val tag=resp.header("ETag")?.takeIf { it.startsWith('"') } ?: resp.header("Last-Modified").orEmpty()
            val total=if(append){
                val range=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(resp.header("Content-Range").orEmpty())?.groupValues
                if(start==0L || range==null || range[1].toLong()!=start || range[2].toLong()+1!=range[3].toLong() || (tag.isNotBlank() && tag!=validator)){
                    marker.delete();throw IOException("下载版本已改变")
                }
                range[3].toLong()
            }else body.contentLength()
            var written=if(append) start else 0L
            var last=-1
            java.io.FileOutputStream(part,append).use { out ->
                if(!append) marker.writeText(tag)
                val buf=ByteArray(65536)
                val input=body.byteStream()
                while(true){
                    val n=input.read(buf)
                    if(n<0) break
                    currentCoroutineContext().ensureActive()
                    synchronized(this){ current(id,run) }
                    out.write(buf,0,n);written+=n
                    val pct=if(total>0) (written*100/total).toInt().coerceIn(0,99) else 0
                    if(pct!=last){change(id,run,ACTIVE,pct);last=pct}
                }
            }
            if(total>=0 && written!=total) throw IOException("文件不完整")
        }
    }
}

class AudioWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    companion object {
        private val slots=kotlinx.coroutines.sync.Semaphore(3)
        private val locks=Array(32) { kotlinx.coroutines.sync.Mutex() }
    }
    override suspend fun getForegroundInfo():ForegroundInfo {
        val channel="downloads"
        applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel,"音乐下载",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(applicationContext,channel).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("音栖正在下载音乐").setOngoing(true).build()
        val nid=id.hashCode().or(1)
        return if(Build.VERSION.SDK_INT>=29) ForegroundInfo(nid,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(nid,notification)
    }
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val task=inputData.getString("task") ?: return@withContext Result.failure()
        val lock=locks[task.hashCode() and 31]
        lock.lock()
        try {
            slots.acquire()
            try {
                try { setForeground(getForegroundInfo()) } catch(_:IllegalStateException) { /* WorkManager can still run a regular job. */ }
                if((applicationContext as NestApplication).transfers.execute(task,id.toString(),runAttemptCount)) Result.success() else Result.retry()
            } finally { slots.release() }
        } finally {lock.unlock()}
    }
}

internal fun NestApplication.loadCover(enriched:Song):ByteArray? = if(enriched.cover.startsWith("https://")) runCatching {
                http.newCall(Request.Builder().url(enriched.cover).build()).execute().use { response ->
                    // Chunked and compressed image responses may omit Content-Length.
                    val body = response.body ?: return@use null
                    val limit = 8L * 1024 * 1024
                    if (!response.isSuccessful || body.contentLength() > limit || body.source().request(limit + 1)) null
                    else body.bytes().takeIf { it.isNotEmpty() }
                }
            }.getOrNull() else null
