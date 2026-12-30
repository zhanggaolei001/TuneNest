package com.zgl.tunenest

import android.app.*
import android.content.*
import android.net.Uri
import android.os.*
import androidx.media3.common.*
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.*
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

internal const val OPEN_PLAYER = "com.zgl.tunenest.OPEN_PLAYER"

private class SourceRejected(val reason: String) : IOException("Playback resolution failed")

// A rejected request needs user action. Do not repeatedly request the same authorization.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PlaybackLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (info.exception is SourceRejected) C.TIME_UNSET else super.getRetryDelayMsFor(info)
}

class NestApplication : Application() {
    // MediaController can lose custom causes during IPC. Keep just the safe message for
    // the current queue entry on the main thread, never an exception or a media URL.
    internal var sourceFailure: Pair<String, String>? = null
    internal fun playbackMessage(token: String?, error: PlaybackException): String {
        sourceFailure?.takeIf { it.first == token }?.let { return it.second }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "网络连接失败，请检查网络后重试"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "播放连接超时，请点播放重试"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "音频地址不可用，请点播放重新获取"
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "音频输出失败，请检查播放设备后重试"
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "无法解码这首歌，请尝试其他版本"
            else -> if (token != null && tracks[token]?.offline == true) "文件不可读，请检查目录并刷新"
                else "播放失败（${error.errorCode}），请点播放重试或在更多中查看其他版本"
        }
    }
    val library by lazy { Library(this) }
    val sources by lazy { Sources(this) }
    val prefs by lazy { getSharedPreferences("nest", MODE_PRIVATE) }
    val transfers by lazy { Transfers(this) }
    val http by lazy { OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS).readTimeout(35,TimeUnit.SECONDS).followSslRedirects(false).build() }
    val tracks = ConcurrentHashMap<String, Song>()
    val audio by lazy { SimpleCache(File(cacheDir,"streams"), LeastRecentlyUsedCacheEvictor(256L*1024*1024), StandaloneDatabaseProvider(this)) }
    override fun onCreate() {
        super.onCreate()
        // Only files from a previous process; never delete an active preview on rotation.
        File(cacheDir, "picked").listFiles()?.forEach { if (it.isFile) it.delete() }
        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
    }
    fun key(s: Song, stream: Stream): String? {
        val digest = stream.checksum ?: return null
        if (stream.size <= 0 || s.source != "netease" || s.sourceId.isBlank()) return null
        return listOf("audio-v2", s.source, s.sourceId, stream.ext, stream.quality, stream.size,
            digest.algorithm, digest.hex).joinToString("|")
    }
    fun item(s: Song): MediaItem {
        val token = java.util.UUID.randomUUID().toString()
        tracks[token] = if (s.offline) s else s.copy(quality = "")
        val meta = MediaMetadata.Builder().setTitle(s.title.ifBlank { "—" }).setArtist(s.artist.ifBlank { "—" })
            .setAlbumTitle(s.album).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        if (s.duration > 0) meta.setDurationMs(s.duration)
        if (s.cover.isNotBlank()) meta.setArtworkUri(Uri.parse(s.cover))
        return MediaItem.Builder().setMediaId(token).setUri(if (s.offline) Uri.parse(s.uri) else Uri.parse("tunenest://song/$token"))
            .setMediaMetadata(meta.build()).build()
    }
}

// CacheDataSource normally falls back to the request URL when a key is absent. Bypass it
// entirely for sources without a checksum so a signed URL never becomes a persistent key.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class VerifiedCacheRoute(private val direct: DataSource, private val cached: DataSource) : DataSource {
    private var active = direct
    override fun addTransferListener(listener: TransferListener) {
        direct.addTransferListener(listener)
        cached.addTransferListener(listener)
    }
    override fun open(dataSpec: DataSpec): Long {
        active = if (dataSpec.key?.startsWith("audio-v2|") == true) cached else direct
        return active.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)
    override fun getUri(): Uri? = active.uri
    override fun getResponseHeaders() = active.responseHeaders
    override fun close() = active.close()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ListeningService : MediaSessionService() {
    private var session: MediaSession? = null
    private var bookmark: PlaybackBookmark? = null
    override fun onCreate() {
        super.onCreate()
        val app = application as NestApplication
        val upstream = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(app.http))
        val cached = CacheDataSource.Factory().setCache(app.audio).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val factory = DataSource.Factory {
            ResolvingDataSource(VerifiedCacheRoute(upstream.createDataSource(), cached.createDataSource()), object : ResolvingDataSource.Resolver {
                // A range reopen belongs to the same stream. Never switch its bitrate mid-file.
                private val quality by lazy { AudioQuality.saved(app.prefs, "playbackQuality") }
                override fun resolveDataSpec(spec: DataSpec): DataSpec {
                    if(spec.uri.scheme != "tunenest") return spec
                    val token = spec.uri.lastPathSegment.orEmpty()
                    val song = app.tracks[token] ?: throw SourceRejected("请重新选择歌曲")
                    val stream = try { app.sources.resolve(song, false, quality) } catch (e: IllegalStateException) {
                        throw SourceRejected(e.safeText())
                    }
                    if (!stream.url.startsWith("https://")) throw SourceRejected("音源地址不可用")
                    // Preloading the next entry must not change the playing entry's badge.
                    app.tracks.computeIfPresent(token) { _, track -> track.copy(quality = stream.quality) }
                    return spec.buildUpon().setUri(stream.url).setHttpRequestHeaders(stream.headers).setKey(app.key(song,stream)).build()
                }
            })
        }
        // Direct local reads bypass the playback cache: edits by a tag editor are visible on the next open.
        val routing = DataSource.Factory { DefaultDataSource(this, factory.createDataSource()) }
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this)
            .setChannelName(R.string.playback_channel).build().apply { setSmallIcon(R.drawable.ic_playback) })
        val player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(routing)
            .setLoadErrorHandlingPolicy(PlaybackLoadPolicy()))
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .setAudioAttributes(AudioAttributes.DEFAULT,true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL).build()
        player.addListener(object : Player.Listener {
            override fun onPlayerErrorChanged(error: PlaybackException?) {
                val token = player.currentMediaItem?.mediaId
                val rejected = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<SourceRejected>().firstOrNull()
                app.sourceFailure = if (token != null && rejected != null) token to rejected.reason else null
            }
        })
        val intent = Intent(this, MainActivity::class.java).setAction(OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this,player).setSessionActivity(pending).build()
        bookmark = PlaybackBookmark(app, player).also { it.attach() }
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        bookmark?.detach()
        bookmark = null
        session?.run { player.release(); release() }
        session=null
        super.onDestroy()
    }
}
