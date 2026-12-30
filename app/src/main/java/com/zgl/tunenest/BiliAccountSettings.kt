package com.zgl.tunenest

import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun BiliAccountSettings() {
    val context = LocalContext.current
    val account = remember(context) { BiliAccount(context) }
    var status by remember(account) { mutableStateOf<BiliAccount.Status?>(null) }
    var open by remember { mutableStateOf(false) }
    val revision by BiliAccount.revision.collectAsState()
    LaunchedEffect(account,revision) { status = withContext(Dispatchers.IO) { account.status() } }
    val current = status
    val saved = current?.configured == true
    val name = current?.name
    MenuItem(ic.LiveTv, when {
        current == null -> "B 站账号"
        name != null -> "B 站 · $name"
        saved -> "B 站 · 需要重新登录"
        else -> "登录 B 站"
    }, if (saved) "验证登录、更新 Cookie 或退出" else "可选，不登录也能搜索") { if (current != null) open = true }
    if (!open) return
    // Match the NetEase editor: never prefill the saved value or persist the draft on rotation.
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun replace(text: String) {
        draft = text.takeIf { it.length <= 32768 }.orEmpty()
        error = if (text.length > 32768) "内容过长，请只复制 SESSDATA 这一项" else null
    }
    fun submit(signOut: Boolean) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val input = draft
                status = withContext(Dispatchers.IO) { if (signOut) account.logout() else account.login(input) }
                draft = ""
                open = false
                android.widget.Toast.makeText(context, if (signOut) "已退出 B 站账号" else "B 站登录验证成功", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (e: BiliAccount.Problem) { error = e.reason }
            catch (_: Exception) { error = "操作失败，请稍后重试" }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy,
            securePolicy = if (draft.isBlank()) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn),
        title = { Text(if (saved) "B 站账号" else "登录 B 站") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (name != null) "上次验证：$name。粘贴新 Cookie 并验证成功后才会替换。" else "粘贴整段 Cookie，或只填 SESSDATA=…")
                OutlinedTextField(value = draft, onValueChange = ::replace, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 5, isError = error != null,
                    label = { Text("B 站 Cookie") }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    trailingIcon = {
                        TextButton(enabled = !busy, onClick = {
                            if (draft.isNotEmpty()) replace("") else {
                                val text = runCatching {
                                    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()
                                }.getOrNull()
                                if (text.isNullOrBlank()) error = "请先复制 B 站 Cookie" else replace(text)
                            }
                        }) { Text(if (draft.isEmpty()) "粘贴" else "清空") }
                    })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("加密保存在本机，仅用于 B 站账号验证、搜索和读取自己的投稿。外部页面使用自己的登录状态。", style = MaterialTheme.typography.bodySmall)
                if (saved) TextButton(enabled = !busy, onClick = { submit(true) }) { Text("退出 B 站账号", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && (draft.isNotBlank() || name != null), onClick = { submit(false) }) {
                Text(when { busy -> "处理中…"; draft.isBlank() && name != null -> "验证登录"; saved -> "验证并更新"; else -> "验证并登录" })
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("取消") } }
    )
}
