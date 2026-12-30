package com.zgl.tunenest

import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun AccountDialog(vm: NestModel, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Do not persist credentials in savedInstanceState or show the stored value.
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val updating = vm.loggedIn
    fun replace(value: String) {
        input = value.takeIf { it.length <= 32768 }.orEmpty()
        problem = if (value.length > 32768) "内容过长，请只复制 MUSIC_U 这一项" else null
    }
    AlertDialog(
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy,
            securePolicy = if (input.isEmpty()) SecureFlagPolicy.SecureOff else SecureFlagPolicy.SecureOn),
        onDismissRequest = close,
        title = { Text(if (updating) "网易云音乐账号" else "登录网易云音乐") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (updating) "粘贴新的 Cookie，验证成功后替换当前登录。" else "支持整段 Cookie，也可以只填 MUSIC_U=…")
                OutlinedTextField(value = input, onValueChange = ::replace, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 5, isError = problem != null,
                    label = { Text("Cookie") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    trailingIcon = {
                        TextButton(enabled = !busy, onClick = {
                            if (input.isNotEmpty()) replace("") else {
                                val text = runCatching {
                                    context.getSystemService(ClipboardManager::class.java)?.primaryClip
                                        ?.getItemAt(0)?.text?.toString()
                                }.getOrNull()
                                if (text.isNullOrBlank()) problem = "剪贴板中没有文字，请先复制 Cookie"
                                else replace(text)
                            }
                        }) { Text(if (input.isEmpty()) "粘贴" else "清空") }
                    })
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("登录信息加密保存在本机，仅发送给网易云音乐。", style = MaterialTheme.typography.bodySmall)
                if (updating) {
                    TextButton(enabled = !busy, onClick = { close(); vm.logout() }) {
                        Text("退出账号", color = MaterialTheme.colorScheme.error)
                    }
                } else TextButton(enabled = !busy, onClick = { close(); vm.login() }) { Text("网页登录") }
            }
        },
        confirmButton = {
            Button(enabled = !busy && input.isNotBlank(), onClick = {
                if (busy) return@Button
                busy = true
                problem = null
                scope.launch {
                    try {
                        vm.loginCookie(input)
                        input = ""
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        problem = e.safeText()
                    } finally { busy = false }
                }
            }) { Text(if (busy) "验证中…" else if (updating) "验证并更新" else "验证并登录") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } }
    )
}
