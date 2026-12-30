package com.zgl.tunenest

import android.text.format.Formatter
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

@Composable internal fun CleanupScreen(ui: NestUi) {
    val vm = ui.vm
    val context = LocalContext.current
    val report = vm.cleaned
    var groups by remember { mutableStateOf<List<VersionGroup>?>(null) }
    var error by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val current = vm.current?.uri
    val choices = remember(groups, selected, current) {
        groups.orEmpty().mapNotNull { group ->
            val remove = group.files.filter { it.song.uri in selected && it.song.uri != current }
            if (remove.isEmpty()) null else CleanupChoice(group.files.first { it !in remove }, remove)
        }
    }
    val files = choices.flatMap { it.remove }
    val space = Formatter.formatShortFileSize(context, files.sumOf { it.song.size })
    fun select(similar: Boolean) {
        selected = groups.orEmpty().flatMap { it.suggestions(similar) }.map { it.song.uri }.toSet() - current.orEmpty()
    }
    fun reload() { vm.dismissCleanup(); generation++ }
    LaunchedEffect(generation,vm.root) {
        if (vm.cleaning || vm.cleaned != null) return@LaunchedEffect
        groups = null; selected = emptySet(); error = ""
        try { groups = vm.detectVersions(); select(false) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.safeText() }
    }
    LaunchedEffect(current) { if (current != null) selected = selected - current; confirm = false }
    Column(Modifier.fillMaxSize()) {
        Head("清理重复歌曲", { vm.dismissCleanup(); ui.page="" }) {
            if (!vm.cleaning && groups != null) Action(ic.Refresh,"重新检查",click=::reload)
        }
        when {
            vm.cleaning -> Hint(ic.CleaningServices,"正在清理所选文件")
            report != null -> LazyColumn {
                item { Hint(ic.CheckCircle,"已删除 ${report.replaced.size} 个文件",
                    if (report.skipped.isEmpty()) "收藏和歌单已关联保留版" else "${report.skipped.size} 个未删除", "重新检查", ::reload) }
                items(report.skipped) { Text(it,Modifier.padding(16.dp)) }
            }
            error.isNotEmpty() -> Hint(ic.FolderOff,"无法检查",error,"重试",::reload)
            groups == null -> Hint(ic.LibraryMusic,"正在比对本地音乐")
            groups.isNullOrEmpty() -> Hint(ic.CheckCircle,"未发现重复歌曲","只检查已授权的音乐文件夹。")
            else -> {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    FilledTonalButton(onClick={select(true)}) { Text("按音质批选") }
                    TextButton(onClick={select(false)}) { Text("仅确定重复") }
                    TextButton(onClick={selected=emptySet()}) { Text("清空选择") }
                }
                LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    item { Text("${groups.orEmpty().size} 组 · 勾选要删除的文件。按音质批选会包含同名、同歌手、同专辑且时长相近的版本，请核对录音。",color=ink,fontSize=14.sp) }
                    items(groups.orEmpty(),key={it.best.song.uri}) { group ->
                        val keep = group.files.first { it.song.uri !in selected || it.song.uri == current }
                        Column(Modifier.fillMaxWidth().background(panel,rounded).padding(12.dp)) {
                            Line(group.best.song.title,bold=true); Line(group.best.song.credit(),size=13,color=ink)
                            group.files.forEach { file ->
                                val song = file.song
                                val checked = song.uri in selected && song.uri != current
                                val enabled = song.uri != current && (checked || group.files.count { it.song.uri !in selected } > 1)
                                val change: () -> Unit = { selected = if (checked) selected - song.uri else selected + song.uri }
                                Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=change).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Checkbox(checked,onCheckedChange=null,enabled=enabled,modifier=Modifier.padding(end=12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(song.quality + " · " + timeLabel(song.duration) + " · " + Formatter.formatShortFileSize(context,song.size),fontSize=14.sp,fontWeight=FontWeight.Medium)
                                        Text(file.path, fontSize=13.sp,color=ink)
                                        val detail = listOfNotNull(song.album.takeIf { it.isNotBlank() }, if(song.cover.isNotBlank()) "有封面" else null,
                                            if(song.lyrics.isNotBlank()) "有歌词" else null, when {
                                                file == keep -> null
                                                file.digest == keep.digest -> "文件相同"
                                                song.id == keep.song.id -> "同一录音"
                                                else -> "需核对版本"
                                            }).joinToString(" · ")
                                        if(detail.isNotEmpty()) Text(detail,color=ink,fontSize=12.sp)
                                    }
                                    Text(when {checked -> "删除"; song.uri == current -> "当前曲目"; file == keep -> "首选"; else -> "保留"},
                                        Modifier.padding(start=6.dp),color=if(checked)MaterialTheme.colorScheme.error else pine,fontSize=13.sp)
                                }
                            }
                        }
                    }
                }
                Button(enabled=files.isNotEmpty(),onClick={confirm=true},modifier=Modifier.padding(12.dp).fillMaxWidth()) {
                    Text(if(files.isEmpty()) "请选择要删除的文件" else "删除所选 ${files.size} 个文件 · $space")
                }
            }
        }
    }
    if (confirm && files.isNotEmpty()) AlertDialog(onDismissRequest={confirm=false},title={Text("永久删除 ${files.size} 个文件？")},text={
        LazyColumn {
            item { Text("预计释放 $space。只删除勾选的音频，保留配套歌词和图片。无法撤销。",Modifier.padding(bottom=12.dp)) }
            items(choices) { choice ->
                Text("保留：${choice.keep.path}",color=pine)
                choice.remove.forEach { Text("删除：${it.path}",color=MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(12.dp))
            }
        }
    },confirmButton={TextButton(onClick={confirm=false;vm.cleanVersions(choices)}){Text("确认删除",color=MaterialTheme.colorScheme.error)}},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
}
