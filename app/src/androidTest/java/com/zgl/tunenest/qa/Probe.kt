package com.zgl.tunenest.qa

import android.app.Instrumentation
import android.os.Bundle
import android.net.LocalServerSocket
import android.net.Uri
import com.zgl.tunenest.NestApplication
import java.io.File

/** Separate instrumentation APK. Only run on a disposable emulator with a synthetic library. */
class Probe : Instrumentation() {
    private var scenario=""
    private var testSocket=""
    override fun onCreate(arguments:Bundle) {
        super.onCreate(arguments)
        scenario=arguments.getString("scenario").orEmpty()
        testSocket=arguments.getString("socket").orEmpty()
        start()
    }
    override fun onStart(){
        val app=targetContext.applicationContext as NestApplication
        val result=Bundle()
        try {
            require(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
            if (scenario=="bili") {
                check(!app.sources.loggedIn())
                biliAccountChecks(app,result)
                biliSearchChecks(result)
                biliMatchChecks(result)
                kotlinx.coroutines.runBlocking { biliAccessChecks(result) }
            } else if (scenario=="personal") {
                kotlinx.coroutines.runBlocking { personalChecks(app, result) }
            } else if (scenario=="picked") {
                kotlinx.coroutines.runBlocking { pickedChecks(app, result) }
            } else if (scenario=="biliUi") {
                check(!app.sources.loggedIn())
                AccountChecks(this,app,result).biliUi()
            } else if (scenario=="artistUi") {
                check(!app.sources.loggedIn())
                AccountChecks(this,app,result).artistUi()
            } else if (scenario=="playlist") {
                check(!app.sources.loggedIn())
                playlistChecks(app, result)
                playlistStorageChecks(app, result)
                playlistSyncChecks(app, result)
            } else if (scenario=="playback") {
                check(!app.sources.loggedIn())
                playbackChecks(app, result)
            } else if (scenario=="cleanup") {
                check(!app.sources.loggedIn())
                cleanupChecks(app,result)
            } else if (scenario=="batch") {
                check(!app.sources.loggedIn())
                batchChecks(app, result)
            } else if (scenario=="transfer") {
                check(!app.sources.loggedIn())
                transferChecks(app, result)
            } else if (scenario=="releaseGrant") {
                val tree=Uri.parse(requireNotNull(app.prefs.getString("root",null)))
                require(android.provider.DocumentsContract.getTreeDocumentId(tree).endsWith("/TuneNestQA"))
                app.contentResolver.releasePersistableUriPermission(tree,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                result.putBoolean("revoked",app.contentResolver.persistedUriPermissions.none { it.uri==tree })
            } else if(testSocket.isNotEmpty()) {
                require(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
                check(!app.sources.loggedIn())
                val token = LocalServerSocket(testSocket).use { server -> server.accept().use { peer ->
                    peer.soTimeout=5000
                    peer.outputStream.write("ready\n".toByteArray())
                    peer.inputStream.bufferedReader().readLine()
                } }
                require(token.isNotBlank() && token.length<8192 && ';' !in token)
                AccountChecks(this, app, result).login(token)
            } else if (scenario=="authorityOnly") {
                // Opt-in, authenticated metadata check only. Never open or print the returned location.
                check(app.sources.loggedIn())
                startActivitySync(android.content.Intent(app, com.zgl.tunenest.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                val song = app.sources.search("王珏 明天", "歌曲", 0).single { it.id == "162610" }.song!!
                check(song.artist == "王珏" && song.title == "明天" && song.duration > 0)
                result.putBoolean("catalogueMatch",true)
                check(app.sources.resolve(song, download = false).size > 0)
                result.putBoolean("playbackMetadataAccepted",true)
            } else if (scenario=="accountRestart") {
                try { AccountChecks(this, app, result).restart() }
                finally { if (app.sources.loggedIn()) app.sources.logout() }
            } else if (scenario=="signedOut") {
                AccountChecks(this, app, result).signedOut()
            } else {
                val root=app.prefs.getString("root",null)!!
                require(Uri.decode(root).endsWith("/TuneNestQA"))
                val library=app.library
                val first=library.scan(root)
                val fixture=first.songs.single { it.title=="晨光" && it.album=="声场测试" }
                check(fixture.lyrics.isNotBlank() && fixture.cover.isNotBlank())
                val file=File(app.cacheDir,"test-source.flac")
                app.contentResolver.openInputStream(Uri.parse(fixture.uri))!!.use { src -> file.outputStream().use { src.copyTo(it) } }
                val test=fixture.copy(id="import:qa",source="import",sourceId="qa",title="入库校验",uri="")
                val added=library.save(root,test,file,"flac",null)
                check(added.offline && added.uri!=fixture.uri)
                val existing=library.save(root,test,file,"flac",null)
                check(existing.uri==added.uri)
                val saved=library.scan(root).songs.single { it.id==test.id }
                check(saved.title==test.title && saved.artist==test.artist && saved.album==test.album)
                check(saved.lyrics == test.lyrics.trimEnd('\r','\n') && saved.cover.isNotBlank())
                result.putBoolean("lyrics",true)
                result.putBoolean("art",saved.cover.isNotBlank())
                result.putBoolean("saveRescanAndDedup",true)
                libraryChecks(app, result)
            }
            finish(-1,result)
        } catch(e:Throwable) {
            result.putString("error",e.javaClass.simpleName+" at "+e.stackTrace.take(4).joinToString { it.className+":"+it.lineNumber })
            finish(0,result)
        }
    }
}
