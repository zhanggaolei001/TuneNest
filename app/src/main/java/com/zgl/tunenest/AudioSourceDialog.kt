package com.zgl.tunenest

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun AudioSourceDialog(vm: NestModel, song: Song, video: Hit?, back: () -> Unit, close: () -> Unit, direct: Boolean = false) {
    val app = LocalContext.current.applicationContext
    val revision by BiliAccount.revision.collectAsState()
    var checking by remember(song.id, video?.id, revision) { mutableStateOf(direct && video != null) }
    var title by remember(song.id) { mutableStateOf(song.title) }
    var artist by remember(song.id) { mutableStateOf(song.artist) }
    val selected = if (direct) song.copy(title = title.trim(), artist = artist.trim()) else song
    val valid = selected.title.isNotBlank()
    var result by remember(song.id, video?.id, revision) { mutableStateOf<BiliAccess?>(null) }
    val status = result
    fun reset() { checking = false; result = null }
    val dismiss = { if (checking && !direct) reset() else back() }
    fun select(listen: Boolean) {
        if (vm.imports.busy || !valid) return
        if (status is BiliAccess.Own && video != null) {
            vm.imports.personal(selected, PersonalRecording(video, status), listen)
        } else vm.attachAudio(selected, video, listen)
        close()
    }
    if (checking && video != null) LaunchedEffect(video.id, revision) {
        result = withContext(Dispatchers.IO) { checkBiliAccess(app, video) }
    }
    val existing = vm.shelf.songs.firstOrNull { it.id == song.id && it.offline }
    val pending = checking && status == null
    val unavailable = status is BiliAccess.Blocked || status is BiliAccess.Unknown
    AlertDialog(onDismissRequest = dismiss, title = { Text(when {
        pending -> "正在核对投稿"
        status is BiliAccess.Blocked -> "B 站播放受限"
        status is BiliAccess.Unknown -> "无法确认投稿权限"
        status is BiliAccess.Own -> "使用我的原创音频"
        else -> "用已有音频入库"
    }) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (direct && !pending && !unavailable && existing == null) {
                OutlinedTextField(title, { title = it.take(160) }, label = { Text("歌名") }, singleLine = true)
                OutlinedTextField(artist, { artist = it.take(160) }, label = { Text("歌手（选填）") }, singleLine = true)
            } else Text("${song.title} · ${song.artist.ifBlank { "—" }}", style = MaterialTheme.typography.titleMedium)
            when (status) {
                is BiliAccess.Blocked -> Text(status.reason)
                is BiliAccess.Unknown -> Text(status.reason)
                is BiliAccess.Own -> Text("${video?.title} · ${timeLabel(status.durationMs)}\n\n选择试听或下载，即确认这是你本人创作并有权保存的音轨。")
                null -> if (pending) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                    Text("可选音乐文件，或带 AAC 音轨的 MP4、MOV、M4V 视频。按这首歌的资料另存，保留原件。")
                    if (video != null && existing == null) OutlinedButton(onClick = { checking = true }, Modifier.fillMaxWidth()) { Text("从我的 B 站投稿读取") }
                }
            }
            if (unavailable && video != null) {
                TextButton(onClick = { close(); vm.pick(video) }) { Text("在 B 站打开") }
            } else if (!pending && existing == null) {
                FilledTonalButton(enabled = valid, onClick = { select(true) }, modifier = Modifier.fillMaxWidth()) { Text(if (status is BiliAccess.Own) "试听" else "选文件试听") }
            }
        }
    }, confirmButton = {
        when {
            pending -> Unit
            existing != null -> TextButton(onClick = { close(); vm.play(existing, listOf(existing)) }) { Text("播放本地版本") }
            unavailable -> TextButton(onClick = { reset() }) { Text("选已有文件") }
            !vm.authorized -> TextButton(onClick = vm::chooseFolder) { Text("选择音乐文件夹") }
            else -> TextButton(enabled = valid, onClick = { select(false) }) { Text(if (status is BiliAccess.Own) "下载到音乐库" else "选文件直接入库") }
        }
    }, dismissButton = { TextButton(onClick = if (unavailable) back else dismiss) { Text("取消") } })
}
