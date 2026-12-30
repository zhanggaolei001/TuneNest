@file:OptIn(ExperimentalMaterial3Api::class)
package com.zgl.tunenest

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*

@Composable internal fun Sheet(close:()->Unit,content:LazyListScope.()->Unit) {
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),containerColor=MaterialTheme.colorScheme.surface) {
        LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(bottom=20.dp),content=content)
    }
}
@Composable internal fun AudioNotice(title: String, reason: String, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(reason) },
        confirmButton = { TextButton(onClick = close) { Text("知道了3") } })
}

@Composable internal fun NestOverlays(ui:NestUi) {
    val vm=ui.vm;val s=ui.song;val original=vm.original
    val video=ui.video
    val close={ui.menu="";ui.video=null}
    val backToMatch={if(ui.menu in setOf("attachBili", "linkBili", "ownBili")) ui.menu="catalogue" else close()}
    val review = vm.importReview
    val imports = vm.imports
    val preview = imports.preview
    val issue = imports.problem
    val notice = vm.playbackNotice
    fun attachEntry(song: Song): () -> Unit = {
        ui.song = song
        if (original != null) vm.pick(null)
        ui.menu = "attach"
    }
    // Keep the query, provider and scroll position when the user cancels a confirmation.
    if (video!=null && ui.menu in setOf("catalogue", "linkBili", "attachBili", "ownBili") && original==null) {
        BiliMatchSheet(ui, video, close)
    }
    when {
        notice != null -> AudioNotice("无法播放", notice, vm::dismissPlaybackNotice)
        review != null -> AlertDialog(
            onDismissRequest = { review.respond(false) },
            title = { Text("是同一首歌吗？") },
            text = { Text("${review.song.title} · ${review.song.artist}  ${timeLabel(review.song.duration)}\n" +
                "${review.name}  ${timeLabel(review.duration)}\n\nMV 可能多了片头或片尾。继续会按原曲资料另存，歌词时间可能有偏差。",
                Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { review.respond(true) }) { Text("继续入库") } },
            dismissButton = { TextButton(onClick = { review.respond(false) }) { Text("取消") } }
        )
        issue != null && preview == null -> AudioNotice("无法读取音频", issue, imports::dismissProblem)
        issue != null -> AlertDialog(onDismissRequest = imports::dismissProblem,
            title = { Text("音频未保存") }, text = { Text(issue) },
            confirmButton = { TextButton(onClick = imports::dismissProblem) { Text("返回试听") } })
        preview != null -> PreviewDialog(preview, imports.busy, {
            if (vm.authorized) imports.save() else vm.chooseFolder()
        }, imports::close)
        imports.busy && imports.preparing -> AlertDialog(onDismissRequest = imports::release,
            title = { Text("正在读取音频") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = imports::release) { Text("取消") } })
        ui.menu=="playQuality" || ui.menu=="saveQuality" -> QualityDialog(vm, ui.menu=="saveQuality", close)
        original!=null -> Sheet({vm.pick(null)}) {
            item { Subtitle("找其他版本","关闭"){vm.pick(null)} }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Art(original.cover,Modifier.size(52.dp))
                    Column(Modifier.weight(1f).padding(start=12.dp)) {
                        Line(original.title + if(original.duration>0) " · ${timeLabel(original.duration)}" else "",bold=true)
                        Line(original.credit(),size=13,color=ink)
                    }
                }
            }
            item { MenuItem(ic.AudioFile,"用已有音频入库","按网易原曲整理标签、封面和歌词",click=attachEntry(original)) }
            if(vm.candidates.isEmpty())item { Hint(ic.MusicVideo,"正在查找 B 站版本") }
            else if(vm.candidates.size>1) item { Text("B 站视频",Modifier.padding(horizontal=20.dp,vertical=8.dp),color=ink,fontSize=13.sp) }
            items(vm.candidates) { hit ->
                if (hit.id=="search") MenuItem(ic.Search,hit.title,hit.subtitle) {
                    vm.pick(null)
                    ui.go(1)
                    ui.player=false
                    ui.query=hit.subtitle.trim()
                    ui.type="B站"
                    ui.search()
                } else BiliRow(ui,hit,original)
            }
        }
        vm.versions.isNotEmpty() -> Sheet({vm.showVersions(null)}) {
            item {Subtitle("更换本地版本","关闭"){vm.showVersions(null)}}
            item {Text("确认是同一录音后，选择今后优先播放的文件。原文件会保留。",Modifier.padding(horizontal=20.dp),color=ink)}
            items(vm.versions) { v -> MenuItem(ic.AudioFile,v.title,listOf(v.credit(),v.quality,timeLabel(v.duration),if(v.size>0)"${v.size/1024} KB" else "",android.net.Uri.decode(v.uri).substringAfterLast('/')).filter { it.isNotBlank() }.joinToString(" · ")) { ui.song=v;vm.showVersions(null);ui.menu="confirmVersion" } }
        }
        ui.menu=="confirmVersion" && s!=null -> AlertDialog(onDismissRequest=close,title={Text("设为首选版本？")},text={Text("${s.title} · ${s.artist}\n${s.quality}\n不会删除原文件。")},
            confirmButton={ TextButton(onClick={close();vm.prefer(s)}){Text("设为首选")} },dismissButton={ TextButton(onClick=close){Text("取消")} })
        ui.menu=="queue" -> Sheet(close) {
            item { Subtitle("播放队列 · ${vm.queue.size} 首",vm.mode,vm::changeMode) }
            items(vm.queue) { q -> Track(ui,q,vm.queue,true){ vm.play(q,vm.queue);close() } }
        }
        ui.menu=="song" && s!=null -> Sheet(close) {
            val local=vm.shelf.songs.firstOrNull {it.id==s.id&&it.offline}?:s
            item { Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Art(local.cover,Modifier.size(58.dp))
                Column(Modifier.weight(1f).padding(horizontal=14.dp)){Text(local.title);Text(local.credit(),color=ink,fontSize=14.sp)}
                Heart(vm,local)
            } }
            item {MenuItem(ic.Info,"歌曲详情",listOf(timeLabel(local.duration),local.quality).filter { it.isNotBlank() }.joinToString(" · ")) {ui.menu="info"} }
            if(!local.offline && local.source=="netease") {
                item { MenuItem(ic.Download,"下载到手机",vm.downloadQuality.label){close();vm.download(local)} }
                item { MenuItem(ic.AudioFile,"用已有音频入库",click=attachEntry(local)) }
            }
            item { MenuItem(mirrored.PlaylistAdd,"添加到歌单"){ui.playlistSong=local;ui.menu="add"} }
            if(ui.page=="歌单" && vm.cloud.selected==null && !ui.player && vm.shelf.playlists[ui.listName]?.any {it.id==s.id}==true) item {MenuItem(ic.PlaylistRemove,"从歌单移除",ui.listName,true){vm.remove(ui.listName,s);close()} }
            if(!local.offline && local.source=="netease") item {MenuItem(ic.MusicVideo,"在 B 站查看版本"){close();vm.fallback(s)}}
            item {MenuItem(ic.SwapHoriz,"更换本地版本"){close();vm.showVersions(local)}}
        }
        ui.menu=="linkBili" && s!=null && video!=null -> AlertDialog(
            onDismissRequest=backToMatch,
            title={Text("关联本地歌曲？")},
            text={Text("${s.title} · ${s.artist}\n下次点这条结果时直接播放本地歌曲。可以随时解除关联，原文件不变。")},
            confirmButton={TextButton(onClick={vm.linkSong(video,s);close()}) { Text("关联") }},
            dismissButton={TextButton(onClick=backToMatch) { Text("取消") }}
        )
        ui.menu in setOf("attach", "attachBili", "attachOriginal", "ownBili") && s!=null ->
            AudioSourceDialog(vm, s, video.takeIf { ui.menu != "attach" }, backToMatch, close, direct = ui.menu == "ownBili")
        ui.menu=="info" && s!=null -> Sheet(close) {
            val song=vm.shelf.songs.firstOrNull {it.id==s.id&&it.offline}?:s
            item { Subtitle("歌曲详情","完成",close) }
            val fields=listOf("歌名" to song.title,"歌手" to song.artist,"专辑" to song.album,"年份" to song.year,"时长" to timeLabel(song.duration),"音质" to song.quality,
                "来源" to when(song.source){"local"->"本地音乐";"netease","wy"->"网易云音乐";"url"->"链接下载";"import"->"导入音频";else->song.source},
                "文件" to if(song.uri.startsWith("content:") || song.uri.startsWith("file:"))android.net.Uri.decode(song.uri).substringAfterLast("/document/") else "")
            if(!song.offline && song.source=="netease")item {MenuItem(ic.Download,"下载到手机"){close();vm.download(song)}}
            items(fields) { (title,value)-> Row(Modifier.padding(horizontal=20.dp,vertical=9.dp)) {Text(title,Modifier.width(64.dp),color=ink);Text(value.ifBlank{"—"})} }
        }
        ui.menu=="add" -> Sheet(close) {
            item {Subtitle("添加到歌单","新建"){ui.menu="create"} }
            if(vm.shelf.playlists.isEmpty())item {Hint(mirrored.PlaylistAdd,"还没有歌单",button="新建歌单"){ui.menu="create"}}
            items(vm.shelf.playlists.keys.toList()) { name ->
                val exists = vm.shelf.playlists[name].orEmpty().any { it.id == ui.playlistSong?.id }
                MenuItem(mirrored.QueueMusic, name, if (exists) "已在歌单中" else "") {
                    ui.playlistSong?.let { vm.add(name, it) }; close()
                }
            }
        }
        ui.menu=="create" || ui.menu=="rename" -> {
            val rename = ui.menu == "rename"
            val originalName = if (rename) ui.listName else ""
            var input by remember(originalName) { mutableStateOf(originalName) }
            val name = input.trim()
            val problem = when {
                name.length > 120 -> "歌单名称不能超过 120 个字符"
                name != originalName && name in vm.shelf.playlists -> "名称已存在"
                else -> null
            }
            AlertDialog(onDismissRequest = close, title = { Text(if (rename) "重命名歌单" else "新建歌单") }, text = {
                Column {
                    OutlinedTextField(input, { input = it }, label = { Text("歌单名称") }, isError = problem != null, singleLine = true)
                    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
                    else if (rename && vm.shelf.playlistInfo[originalName]?.link != null) Text("只修改本机名称，保留网易云关联。", color = ink)
                }
            }, confirmButton = {
                TextButton(onClick = {
                    if (rename) vm.renamePlaylist(originalName, name) else vm.createPlaylist(name, listOfNotNull(ui.playlistSong))
                    close()
                }, enabled = name.isNotBlank() && name != originalName && problem == null) { Text(if (rename) "保存" else "创建") }
            }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
        }
        ui.menu=="order" -> PlaylistOrder(ui, close)
        ui.menu=="unlink" || ui.menu=="discardUpdate" -> {
            val unlink = ui.menu == "unlink"
            val info = vm.shelf.playlistInfo[ui.listName]
            AlertDialog(onDismissRequest = close, title = { Text(if (unlink) "解除关联？" else "取消未完成的更新？") },
                text = { Text(if (unlink) "两边的歌单和歌曲都会保留，后续更新将停止。" else "保留已添加的歌曲和原有关联，不再继续本次更新。") },
                confirmButton = { TextButton(onClick = {
                    if (unlink) vm.unlinkPlaylist(ui.listName) else if (info != null) vm.cloud.discard(info)
                    close()
                }) { Text(if (unlink) "解除关联" else "停止更新") } },
                dismissButton = { TextButton(onClick = close) { Text("返回") } })
        }
        ui.menu=="delete" -> AlertDialog(onDismissRequest=close,title={Text("删除「${ui.listName}」？")},text={Text("只删除本地歌单，保留歌曲文件和网易云歌单。")},
            confirmButton={TextButton(onClick={ vm.deletePlaylist(ui.listName);ui.page="我的歌单";close() }){Text("删除",color=MaterialTheme.colorScheme.error)}},dismissButton={TextButton(onClick=close){Text("取消")}})
        ui.menu=="url" -> {
            var url by remember {mutableStateOf("")};var title by remember {mutableStateOf("")};var artist by remember {mutableStateOf("")}
            AlertDialog(onDismissRequest=close,title={Text("添加音频链接")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("输入自己的 HTTPS 音频直链。",color=ink)
                OutlinedTextField(url,{url=it},singleLine=true,label={Text("音频链接")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
                OutlinedTextField(title,{title=it},singleLine=true,label={Text("歌名（可选）")})
                OutlinedTextField(artist,{artist=it},singleLine=true,label={Text("歌手（可选）")})
            }},confirmButton={ if(!vm.authorized)TextButton(onClick=vm::chooseFolder){Text("选择音乐文件夹")} else TextButton(onClick={vm.importUrl(url.trim(),title.trim(),artist.trim());close()},enabled=url.trim().startsWith("https://",true)){Text("下载")} },dismissButton={ TextButton(onClick=close){Text("取消")} })
        }
    }
}


@Composable internal fun PlaylistMenu(ui: NestUi, rows: List<Song>, info: PlaylistInfo?, source: CloudPlaylist?,
                                     online: Boolean, login: () -> Unit) {
    val vm = ui.vm
    val name = ui.listName
    val link = info?.link
    val busy = info != null && vm.cloud.isSendingId(info.id)
    val pending = info?.pending != null
    val close = { ui.menu = "" }
    val need = remember(rows) { rows.count { it.canFill() } }
    Sheet(close) {
        item { Subtitle(name, "关闭", close) }
        if (online && need > 0 && (vm.authorized || vm.root.isBlank())) item {
            MenuItem(ic.Download, "下载缺少的 $need 首") { close(); vm.fillPlaylist(name) }
        }
        if (!busy && (rows.isNotEmpty() || link != null || pending)) item {
            when {
                !online -> MenuItem(ic.CloudOff, "网易云暂不可用", "联网后可更新歌单", click = close)
                !vm.loggedIn -> MenuItem(ic.AccountCircle, "登录网易云音乐") { close(); login() }
                link != null && vm.cloud.owner != null && link.owner != vm.cloud.owner ->
                    MenuItem(ic.AccountCircle, "切换网易云账号", "此歌单已关联其他账号") { close(); login() }
                else -> MenuItem(ic.CloudSync, when {
                    pending -> "继续核对"
                    link != null -> "更新歌单"
                    else -> "保存到网易云"
                }, when {
                    link == null || link.owner != vm.cloud.owner -> ""
                    link.writable -> "网易云 · ${source?.title ?: link.title}"
                    else -> "从网易云查看新增歌曲"
                }) { ui.menu = "exchange" }
            }
        }
        if (online && source != null) item {
            MenuItem(mirrored.OpenInNew, "查看网易云原单", source.title) { close(); vm.cloud.open(source) }
        }
        if (pending || busy) item { MenuItem(ic.Cancel, "取消未完成的更新") { ui.menu = "discardUpdate" } }
        if (!busy) {
            item { MenuItem(ic.Edit, "重命名歌单") { ui.menu = "rename" } }
            if (rows.size > 1) item { MenuItem(ic.SwapVert, "调整歌曲顺序") { ui.menu = "order" } }
        }
        if (link != null) item { MenuItem(ic.LinkOff, "解除关联") { ui.menu = "unlink" } }
        item { MenuItem(ic.DeleteOutline, "删除本机歌单", danger = true) { ui.menu = "delete" } }
    }
}

@Composable private fun PlaylistOrder(ui: NestUi, close: () -> Unit) {
    val name = ui.listName
    val rows = ui.vm.shelf.playlists[name].orEmpty()
    val current = remember(rows) { rows.map { it.id } }
    val initial = remember(name) { current }
    val draft = remember(name) { rows.toMutableStateList() }
    val changed = current != initial
    fun move(index: Int, to: Int) { draft.add(to, draft.removeAt(index)) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = close) { Text("取消") }
            Line("调整本机顺序", Modifier.weight(1f), bold = true)
            TextButton(enabled = !changed && draft.map { it.id } != initial, onClick = {
                ui.vm.reorderPlaylist(name, draft.map { it.id }); close()
            }) { Text("保存") }
        }
        if (changed) Hint(ic.Refresh, "歌单已变化，请重新打开排序")
        else LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 20.dp)) {
            itemsIndexed(draft, key = { _, s -> s.id }) { index, song ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Line("${index + 1}. ${song.title}")
                        Line(song.credit(), size = 13, color = ink)
                    }
                    IconButton(onClick = { move(index, 0) }, enabled = index > 1) { Icon(ic.VerticalAlignTop, "置顶 · ${song.title}") }
                    IconButton(onClick = { move(index, index - 1) }, enabled = index > 0) { Icon(ic.KeyboardArrowUp, "上移 · ${song.title}") }
                    IconButton(onClick = { move(index, index + 1) }, enabled = index < draft.lastIndex) { Icon(ic.KeyboardArrowDown, "下移 · ${song.title}") }
                }
            }
        }
    }
}

@Composable private fun QualityDialog(vm: NestModel, download: Boolean, close: () -> Unit) {
    val selected = if (download) vm.downloadQuality else vm.playbackQuality
    AlertDialog(onDismissRequest = close, title = { Text(if (download) "下载音质" else "在线播放音质") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            AudioQuality.entries.forEach { choice ->
                Row(Modifier.fillMaxWidth().clickable {
                    if (download) vm.chooseDownloadQuality(choice) else vm.choosePlaybackQuality(choice)
                    close()
                }.heightIn(min=52.dp), verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(choice == selected, onClick=null)
                    Text(choice.label,Modifier.padding(start=14.dp))
                }
            }
            Text(if(download) "只影响新建的网易云下载任务，已有文件保持原样。" else "切换时从当前进度继续。本地歌曲按文件原音质播放。",
                Modifier.padding(top=12.dp),color=ink)
            Text("实际音质以网易云提供的版本为准。",color=ink)
        }
    }, confirmButton={TextButton(onClick=close){Text("取消")}})
}
