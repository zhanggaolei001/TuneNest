// SPDX-License-Identifier: GPL-3.0-or-later
// AlgerMusicPlayer Android 7d4bcc1 BilibiliHttp.verify + BilibiliAuthStore, adapted for
// TuneNest 2026-12-17. Reuse the app's AndroidKeyStore and keep sessions in separate files.
package com.zgl.tunenest

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.util.AtomicFile
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Synchronous; always called on IO. Never stores or exposes a browser session. */
internal class BiliAccount(context: Context, private val verify: (String) -> JSONObject = ::biliNav) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "bili.session"))
    private class Session(val cookie: String, val label: String)
    class Problem(val reason: String) : Exception(reason)
    class Status(val configured: Boolean, val name: String? = null)

    private fun read(): Session? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val data = JSONObject(PrivateStore.open(file.readFully()))
        return Session(BilibiliCookiePolicy.requireAccountCookie(data.getString("bili")), data.getString("name"))
    }

    fun status(): Status = synchronized(lock) {
        try { read()?.let { Status(true, it.label) } ?: Status(false) }
        catch (_: Exception) { Status(true) } // Allow removing an unreadable account.
    }

    /** Only for api.bilibili.com; never forward to a file host or external player. */
    fun searchCookie(): String? = synchronized(lock) { runCatching { read()?.cookie }.getOrNull() }

    // If no new text was supplied, check the saved account without exposing it in the UI.
    fun login(input: String): Status {
        val generation = synchronized(lock) { changes.value }
        val cookie = if (input.isBlank()) searchCookie() ?: throw Problem("请重新粘贴 B 站 Cookie")
            else try { BilibiliCookiePolicy.requireAccountCookie(input) }
            catch (e: IOException) { throw Problem(e.message ?: "请重新复制 B 站 Cookie") }
        val result = try { verify(cookie) }
            catch (e: Problem) { throw e }
            catch (_: Exception) { throw Problem("暂时无法验证 B 站账号，请检查网络后重试") }
        val data = result.optJSONObject("data")
        val code = result.optInt("code", -999)
        when {
            code == -352 || code == -412 || !data?.optString("v_voucher").isNullOrBlank() -> throw Problem(VERIFY_REQUIRED)
            code == -101 || (code == 0 && data?.opt("isLogin") == false) -> throw Problem("Cookie 已失效，请在 B 站重新登录后复制")
            code != 0 || data == null || data.opt("isLogin") != true -> throw Problem("暂时无法确认 B 站登录状态，请稍后再试")
        }
        val label = checkNotNull(data).optString("uname").filterNot { it.isISOControl() }.trim().take(80)
            .takeUnless { it.isBlank() || it == "null" || it.contains(cookie.substringAfter('=')) } ?: "已登录"
        synchronized(lock) {
            if (generation != changes.value) throw Problem("账号已变更，请重新操作")
            try {
                val bytes = PrivateStore.seal(JSONObject().put("bili", cookie).put("name", label).toString())
                val stream = file.startWrite()
                try {
                    stream.write(bytes)
                    file.finishWrite(stream)
                } catch (e: Exception) { file.failWrite(stream); throw e }
                check(file.readFully().contentEquals(bytes))
                changes.value++
            } catch (_: Exception) { throw Problem("未能保存 B 站登录信息，请检查设备空间后重试") }
        }
        return Status(true, label)
    }

    fun logout(): Status = synchronized(lock) {
        changes.value++
        file.delete()
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw Problem("退出未完成，请重试")
        Status(false)
    }

    companion object {
        private val lock = Any()
        private val changes = MutableStateFlow(0L)
        val revision = changes.asStateFlow()
    }
}

private const val VERIFY_REQUIRED = "请在 B 站官网完成安全验证后重试"
private val biliNavClient by lazy {
    OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
}

private fun biliNav(cookie: String): JSONObject {
    val req = Request.Builder().url("https://api.bilibili.com/x/web-interface/nav")
        .header("Cookie", cookie).header("Referer", "https://www.bilibili.com/")
        .header("User-Agent", "TuneNest/1.0 (Android)").build()
    return biliNavClient.newCall(req).execute().use { response ->
        if (response.code == 412) throw BiliAccount.Problem(VERIFY_REQUIRED)
        check(response.code == 200)
        val source = checkNotNull(response.body).source()
        check(!source.request(1024L * 1024 + 1))
        JSONObject(source.readUtf8())
    }
}
