// SPDX-License-Identifier: GPL-3.0-or-later
// Offline scenarios adapted from AlgerBilibiliAuthChecks, AlgerMusicPlayer Android 7d4bcc1.
package com.zgl.tunenest.qa

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.zgl.tunenest.BiliAccount
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Independent temporary directory, synthetic sessions and an injected offline nav response only. */
internal fun biliAccountChecks(app: Context, out: Bundle) {
    val dir = File(app.cacheDir, "auth-check-${UUID.randomUUID()}").apply { check(mkdir()) }
    val context = object : ContextWrapper(app) { override fun getNoBackupFilesDir() = dir }
    val token = UUID.randomUUID().toString()
    val header = "SESSDATA=$token"
    val other = "SESSDATA=${UUID.randomUUID()}"
    var calls = 0
    var reply = JSONObject().put("code", 0).put("data", JSONObject().put("isLogin", true).put("uname", "测试用户"))
    val account = BiliAccount(context) { sent ->
        calls++
        check(sent == header || sent == other)
        reply
    }
    try {
        check(!account.status().configured && account.searchCookie() == null)
        for (input in listOf("MUSIC_U=x", "$header\r\nX-Fake: abc", "$header; $other", "SESSDATA=a b")) {
            check(runCatching { account.login(input) }.exceptionOrNull() is BiliAccount.Problem)
        }
        check(calls == 0)
        check(account.login("Cookie: MUSIC_U=x; $header; bili_jct=y; unknown=z").name == "测试用户")
        check(calls == 1)
        out.putBoolean("biliCookieIsolated", true)
        val file = dir.listFiles()!!.single()
        val disk = file.readBytes()
        check(!String(disk).contains(token) && !String(disk).contains("测试用户"))
        val reopened = BiliAccount(context) { error("no network") }
        check(reopened.searchCookie() == header && reopened.status().name == "测试用户")
        account.login("")
        check(!file.readBytes().contentEquals(disk))
        out.putBoolean("biliEncryptedReopen", true)
        for (code in listOf(-101, -352, -412, 0)) {
            reply = JSONObject().put("code", code).put("data", JSONObject().put("isLogin", false))
            check(runCatching { account.login(other) }.exceptionOrNull() is BiliAccount.Problem)
            check(reopened.searchCookie() == header)
        }
        reply = JSONObject().put("code", 0).put("data", JSONObject().put("isLogin", true).put("uname", "测试用户二"))
        account.login(other)
        check(reopened.searchCookie() == other && reopened.status().name == "测试用户二")
        out.putBoolean("biliVerifiedReplaceOnly", true)
        file.writeBytes(disk.apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        check(reopened.searchCookie() == null && reopened.status().configured && reopened.status().name == null)
        account.logout()
        check(!reopened.status().configured && !file.exists())
        out.putBoolean("biliCorruptRecoveryLogout", true)
    } finally { dir.deleteRecursively() }
}
