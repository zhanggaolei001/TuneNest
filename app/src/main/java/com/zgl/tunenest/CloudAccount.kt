package com.zgl.tunenest

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Only a verified session can replace the last one. Never include its contents in diagnostics. */
internal class CloudAccount(context: Context) {
    class Session(val header: String, val label: String)
    private val file = AtomicFile(File(context.noBackupFilesDir, "cloud.session"))
    private var current: Session? = null

    @Synchronized fun saved(): Session? {
        current?.let { return it }
        if (!file.baseFile.exists()) return null
        return try {
            val json = JSONObject(PrivateStore.open(file.readFully()))
            Session(parse(json.getString("header")), json.getString("label")).also { current = it }
        } catch (_: Exception) {
            // An unavailable device key must not block access to local music.
            null
        }
    }

    @Synchronized fun accept(header: String, body: JSONObject): String {
        check((body.optJSONObject("account")?.optLong("id") ?: 0) > 0) {
            "Cookie 已失效，请从网易云音乐重新复制"
        }
        val label = body.optJSONObject("profile")?.optString("nickname")?.trim()
            ?.takeIf { it.isNotBlank() && it != "null" } ?: "已登录"
        val payload = JSONObject().put("header", header).put("label", label).toString()
        try {
            val data = PrivateStore.seal(payload)
            val stream = file.startWrite()
            try {
                stream.write(data)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            check(file.readFully().contentEquals(data))
        } catch (_: Exception) {
            error("无法保存登录信息，请检查设备空间后重试")
        }
        current = Session(header, label)
        return label
    }

    @Synchronized fun clear() {
        file.delete()
        check(!file.baseFile.exists()) { "退出未完成，请稍后重试" }
        current = null
    }

    companion object {
        fun parse(input: String): String {
            val raw = input.trim()
            require(raw.length <= 32768 && raw.none { it.isISOControl() }) { "请粘贴一行完整的 Cookie" }
            val fields = raw.replaceFirst(Regex("^Cookie:\\s*", RegexOption.IGNORE_CASE), "")
                .split(';').map { it.trim() }
            fun field(name: String): String? {
                val values = fields.filter { it.startsWith("$name=") }.map { it.substringAfter('=') }.distinct()
                require(values.size <= 1) { "请只粘贴一个账号的 Cookie" }
                return values.singleOrNull()?.takeIf { it.isNotBlank() }?.also { value ->
                    require(value.length <= 8192 && value.all { it in '!'..'~' && it !in "\"\\," }) {
                        "Cookie 格式不正确，请重新复制"
                    }
                }
            }
            val token = field("MUSIC_U") ?: error("未找到 MUSIC_U，请复制登录后的 Cookie")
            return "MUSIC_U=$token" + (field("__csrf")?.let { "; __csrf=$it" } ?: "")
        }
    }
}
