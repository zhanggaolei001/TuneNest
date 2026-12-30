package com.zgl.tunenest

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException

/** Port of Alger Android's catalogue association. A confirmed local recording wins on later searches. */
@Composable internal fun BiliRow(ui: NestUi, hit: Hit, original: Song? = null) {
    val local = ui.vm.linkedSong(hit)
    fun match() {
        if (original != null) ui.vm.pick(null)
        ui.video = hit
        if (original != null && local == null) {
            ui.song = original
            ui.menu = "attachOriginal"
        } else ui.menu = "catalogue"
    }
    Row(Modifier.fillMaxWidth().clickable { if(local == null) match() else {
            if (original != null) ui.vm.pick(null)
            ui.play(local, listOf(local))
        } }
        .padding(start=16.dp,end=6.dp,top=9.dp,bottom=9.dp), verticalAlignment=Alignment.CenterVertically) {
        Art(local?.cover ?: hit.cover,if(local==null) Modifier.size(92.dp,58.dp) else Modifier.size(54.dp),10,ic.MusicVideo)
        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
            Text(local?.title ?: hit.title, maxLines=2, overflow=TextOverflow.Ellipsis,
                fontSize=15.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium)
            Line(if(local!=null) "已入库 · ${local.credit()}" else (if(original==null) "匹配资料" else "按原曲入库") + " · ${hit.subtitle.ifBlank { "B 站" }}",size=13,color=ink)
        }
        if(local!=null) Action(ic.MoreVert,"管理关联",click=::match)
        else Action(mirrored.OpenInNew,"在 B 站打开") { ui.vm.pick(hit) }
    }
}

@Composable internal fun BiliMatchSheet(ui:NestUi, hit: Hit, close: () -> Unit) {
    val vm = ui.vm
    val local = vm.linkedSong(hit)
    var query by rememberSaveable(hit.id) { mutableStateOf(biliQuery(hit,ui.submitted)) }
    var provider by rememberSaveable(hit.id) { mutableStateOf("网易云音乐") }
    var submitted by rememberSaveable(hit.id) { mutableStateOf(query) }
    var retry by remember { mutableIntStateOf(0) }
    var data by remember(submitted,provider,retry) { mutableStateOf<List<Song>?>(null) }
    var failure by remember(submitted,provider,retry) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun submit() { focus.clearFocus(); submitted=query.trim(); retry++ }
    LaunchedEffect(hit.id,submitted,provider,retry,local?.id) {
        if(local==null && submitted.isNotBlank()) {
            try { data=vm.catalogueMatches(hit,submitted,provider=="QQ 音乐") }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { failure=e.safeText() }
        }
    }
    Sheet(close) {
        item { Subtitle(if(local!=null) "已关联本地歌曲" else "匹配歌曲资料","关闭",close) }
        if (local != null) {
            item { Track(ui,local,listOf(local),click={close();ui.play(local,listOf(local))}) }
            item { MenuItem(mirrored.OpenInNew,"在 B 站打开") {close();vm.pick(hit)} }
            item { MenuItem(ic.LinkOff,"取消关联","保留音乐文件和歌曲资料") {vm.linkSong(hit,null);close()} }
        } else {
            item { SearchBox(query,"歌名或歌手",{query=it},::submit) }
            item { Row(Modifier.fillMaxWidth().padding(end=12.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Chips(listOf("网易云音乐","QQ 音乐"),provider) {
                    provider=it;submit()
                } }
                TextButton(enabled=query.isNotBlank(),onClick=::submit){Text("搜索")}
            } }
            item {
                TextButton(onClick = {
                    ui.song = Song("import:bili:${hit.id}", query.trim(), source = "import", sourceId = "bili:${hit.id}")
                    ui.menu = "ownBili"
                }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("我的投稿 · 直接试听或下载") }
            }
            when {
                query.trim()!=submitted || submitted.isBlank() -> item { Text("输入歌名或歌手后点搜索",Modifier.padding(20.dp),color=ink) }
                failure.isNotEmpty() -> item { Hint(ic.CloudOff,"资料查询失败",failure,"重试",::submit) }
                data==null -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp)) }
                data.isNullOrEmpty() -> item { Hint(ic.SearchOff,"没有匹配的歌曲","可以修改搜索词，或换个资料来源。") }
                else -> {
                    item { Text("选择一首歌，为手机里的音频整理资料。",Modifier.padding(horizontal=20.dp,vertical=6.dp),color=ink,fontSize=13.sp) }
                    items(data.orEmpty()) { song ->
                        Row(Modifier.fillMaxWidth().clickable {
                            ui.song=song; ui.menu=if(song.offline) "linkBili" else "attachBili"
                        }.padding(horizontal=20.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                            Art(song.cover, Modifier.size(48.dp))
                            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                                Line(song.title,bold=true);Line(song.credit(),size=13,color=ink)
                            }
                            if(song.offline) Line("本地",size=13,color=pine)
                            else if(song.duration>0) Line(timeLabel(song.duration),size=13,color=ink)
                        }
                    }
                }
            }
        }
    }
}
