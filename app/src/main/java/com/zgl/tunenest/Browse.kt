package com.zgl.tunenest

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*

@Composable private fun FolderPrompt(vm:NestModel) {
    val expired=vm.root.isNotBlank()&&!vm.authorized
    when {
        vm.scanning -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=22.dp))
        expired -> Hint(ic.FolderOff,"需要重新授权","选择原来的音乐文件夹，就能恢复访问。收藏仍然保留。","重新授权",vm::chooseFolder)
        !vm.authorized -> Hint(ic.FolderOpen,"选择音乐文件夹","扫描已有歌曲，保留原文件。","选择音乐文件夹",vm::chooseFolder)
        vm.shelf.songs.isEmpty() -> Hint(ic.FolderOpen,"这里还没有音乐","把音乐放入已选目录后刷新，或选择其他文件夹。","换个文件夹",vm::chooseFolder)
    }
}
@Composable internal fun HomeScreen(ui:NestUi) {
    val vm=ui.vm; val list=vm.shelf.likes
    val offline=remember(list){list.count { it.offline }}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=20.dp)) {
        item { Head("音栖") {
            Action(ic.Search,"搜索音乐"){ui.go(1)}
            Action(ic.Settings,"设置"){ui.page="设置"}
        } }
        item {
            Box(Modifier.padding(horizontal=18.dp,vertical=8.dp).fillMaxWidth().clip(rounded)
                .background(Brush.linearGradient(listOf(Color(0xFF153E38),Color(0xFF267863))))
                .clickable {ui.page="我喜欢"}) {
                Canvas(Modifier.matchParentSize()) {
                    val center=androidx.compose.ui.geometry.Offset(size.width*.87f,size.height*.58f)
                    drawCircle(Color(0xFF112F2A),size.height*.66f,center)
                    for(n in 4..15) drawCircle(Color.White.copy(alpha=.11f),size.height*(.15f+n*.035f),center, style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                    drawCircle(Color(0xFFEABD8C),size.height*.21f,center)
                    drawCircle(Color(0xFF16493D),size.height*.045f,center)
                }
                Column(Modifier.padding(22.dp)) {
                    Text("T U N E N E S T",color=Color(0xFFADDCCE),fontSize=11.sp,fontWeight=FontWeight.Bold)
                    Spacer(Modifier.height(20.dp)); Text("我喜欢",color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Bold)
                    Spacer(Modifier.height(6.dp)); Text(when {
                        list.isEmpty() -> "让喜欢的音乐有个归宿"
                        vm.root.isNotBlank()&&!vm.authorized -> "${list.size} 首收藏"
                        else -> "已离线 $offline / ${list.size} 首"
                    },color=Color(0xFFDAEEE6),fontSize=14.sp)
                }
            }
        }
        item {
            Row(Modifier.padding(horizontal=18.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf("本地音乐" to ic.LibraryMusic, "我的歌单" to mirrored.QueueMusic).forEachIndexed { i,(name,icon) ->
                    Row(Modifier.weight(1f).clip(rounded).background(panel).clickable { if(i==0)ui.go(2) else ui.page=name }
                        .padding(vertical=18.dp,horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Icon(icon,null,tint=pine);Line(name,size=15,bold=true)
                    }
                }
            }
        }
        if(!vm.authorized) item { FolderPrompt(vm) }
        if(vm.recent.isNotEmpty()) {
            item { Subtitle("最近播放","全部"){ui.page="最近播放"} }
            items(vm.recent.take(6)) { Track(ui,it,vm.recent) }
        }
        val saved=vm.downloads.filter { it.status=="已完成" }.map { it.song }.take(4)
        if(saved.isNotEmpty()) {
            item {Subtitle("最近下载","全部"){ui.go(3)}}
            songs(ui,saved)
        } else if(vm.recent.isEmpty() && vm.shelf.songs.isNotEmpty()) {
            item { Subtitle("本地音乐","查看全部"){ ui.go(2) } }
            items(vm.shelf.songs.take(6)) { Track(ui,it,vm.shelf.songs) }
        }
    }
}
@Composable internal fun SearchBox(q:String,placeholder:String,onEdit:(String)->Unit,go:()->Unit) {
    val focus=LocalFocusManager.current
    OutlinedTextField(q,onEdit,Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),shape=CircleShape,
        leadingIcon={Icon(ic.Search,null)},trailingIcon={ if(q.isNotBlank()) Action(ic.Cancel,"清空",ink){onEdit("")} },
        placeholder={Line(placeholder,size=15)},singleLine=true,
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search), keyboardActions=KeyboardActions(onSearch={focus.clearFocus();go()}))
}
@Composable internal fun SearchScreen(ui:NestUi) {
    val vm=ui.vm; val detail=ui.detail; val focus=LocalFocusManager.current
    var accountOpen by remember { mutableStateOf(false) }
    if (accountOpen) AccountDialog(vm) { accountOpen=false }
    var within by rememberSaveable(detail?.id) { mutableStateOf("") }
    val bili = ui.type == "B站"
    val list = key(ui.type,ui.submitted,detail?.id) { rememberLazyListState() }
    val artist = detail?.type == "歌手"
    val all = vm.results
    val songs = remember(artist,all,within) {
        if (!artist || within.isBlank()) all else all.filter { it.title.contains(within.trim(),true) || it.album.contains(within.trim(),true) }
    }
    LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=18.dp)) {
        if(detail!=null) {
            item { Head(detail.title,{vm.closeDetails();ui.detail=null}) }
            if(artist) {
                item { SearchBox(within,"在${detail.title}的歌曲中查歌名或专辑",{within=it},{}) }
                val count = when {
                    vm.searching -> "正在加载曲库 · 已显示 ${all.size} 首"
                    vm.searchError.isNotBlank() -> "已显示 ${all.size} 首"
                    detail.musicCount>=0 && detail.musicCount!=all.size -> "曲库返回 ${all.size} 首 · 网易搜索标注 ${detail.musicCount} 首"
                    else -> "全部歌曲 · ${all.size} 首"
                }
                item { Text(count,Modifier.padding(horizontal=22.dp,vertical=6.dp),color=ink,fontSize=13.sp) }
                if(vm.searching) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=22.dp)) }
            }
        }
        else {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp).heightIn(min=60.dp),
                    verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(!bili,{focus.clearFocus();ui.switchSource(false)},{Text("网易云音乐")},shape=CircleShape)
                    FilterChip(bili,{focus.clearFocus();ui.switchSource(true)},{Text("B 站")},shape=CircleShape)
                    Spacer(Modifier.weight(1f))
                    if (!bili) Action(ic.AccountCircle,if(vm.loggedIn)"网易云音乐账号" else "登录网易云音乐"){focus.clearFocus();accountOpen=true}
                    TextButton(onClick={focus.clearFocus();ui.search()},enabled=ui.query.isNotBlank()){Text("搜索")}
                }
            }
            item {SearchBox(ui.query,if (bili) "搜索 B 站视频" else "搜索网易云歌曲、歌手、专辑或歌单",{if(it.isEmpty()) ui.clearSearch() else ui.query=it},ui::search)}
            if (!bili) item { Chips(listOf("歌曲","歌手","专辑","歌单"),ui.type) {
                ui.type=it;ui.search()
            } }
        }
        when {
            ui.submitted.isBlank() && bili -> item { Hint(ic.MusicVideo,"在 B 站找音乐","输入歌名或歌手。选好视频后，可为手机里的音频匹配歌曲资料。") }
            ui.submitted.isBlank() -> item {Hint(mirrored.ManageSearch,"查找你喜欢的音乐","输入关键词，选择搜索类型。已有音乐可在本地查找。","搜索本地音乐",{ui.go(2)})}
            detail==null && vm.hits.isEmpty() && vm.searchError.isNotBlank() -> item { Hint(ic.CloudOff,"搜索未完成",vm.searchError,"重试") { ui.search() } }
            detail!=null -> {
                if(vm.searchError.isNotBlank()) item { Hint(ic.CloudOff,"加载未完成",vm.searchError,"重试") {vm.details(detail)} }
                if(songs.isNotEmpty()) { item {PlayBar(ui,songs)}; songs(ui,songs) }
                else if(!vm.searching && vm.searchError.isBlank()) item {Hint(ic.MusicOff,if(within.isBlank()) "暂无可显示的歌曲" else "曲库中未找到匹配歌曲")}
            }
            vm.hits.isNotEmpty() -> {
                val tracks=vm.hits.mapNotNull { it.song }
                items(vm.hits) { hit ->
                    val song=hit.song
                    if(hit.type=="B站") BiliRow(ui,hit)
                    else if(song!=null) Track(ui,song,tracks)
                    else Row(Modifier.fillMaxWidth().clickable { ui.detail=hit;vm.details(hit) }.padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        Art(hit.cover,Modifier.size(52.dp),if(hit.type=="歌手")26 else 10)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {Line(hit.title,bold=true);Line(hit.subtitle.ifBlank{hit.type},size=13,color=ink)}
                        Icon(ic.ChevronRight,null,tint=ink)
                    }
                }
                if(!vm.searching && vm.canSearchMore) item {
                    TextButton(onClick={vm.search(ui.submitted,ui.type,true)},modifier=Modifier.fillMaxWidth()) {
                        Text(if(vm.searchError.isBlank()) "加载更多" else "加载失败，点此重试")
                    }
                }
            }
            !vm.searching -> item {Hint(ic.SearchOff,if(bili) "没有找到相关视频" else "没有找到相关${ui.type}","换个歌名或歌手名再试试。")}
        }
        if(!artist && vm.searching && ui.submitted.isNotBlank())item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp)) }
    }
}
@Composable internal fun networkAvailable(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) } ?: return true
    var online by remember(manager) {
        mutableStateOf(manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
    }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
            override fun onLost(network: Network) { online = false }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    return online
}

private fun Song.canQueue(authorized: Boolean, online: Boolean) =
    available && (if (offline) authorized else online && source == "netease")

@Composable internal fun PlayBar(ui: NestUi, list: List<Song>) {
    val authorized = ui.vm.authorized
    val online = networkAvailable()
    val playable = remember(list, authorized, online) { list.filter { it.canQueue(authorized, online) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        PlayAction(ui.vm, playable, list.size, online)
        Spacer(Modifier.weight(1f)); Line("${list.size} 首", size = 13, color = ink)
    }
}

@Composable private fun PlayAction(vm: NestModel, playable: List<Song>, total: Int, online: Boolean) {
    TextButton(onClick = { playable.firstOrNull()?.let { vm.play(it, playable) } }, enabled = playable.isNotEmpty()) {
        Icon(ic.PlayCircle, null)
        Spacer(Modifier.width(6.dp))
        Text(when {
            playable.isEmpty() -> "暂无可播放歌曲"
            !online -> "播放本机 ${playable.size} 首"
            playable.size < total -> "播放可用的 ${playable.size} 首"
            else -> "播放全部"
        })
    }
}

@Composable internal fun LibraryScreen(ui:NestUi) {
    val vm=ui.vm;val all=vm.shelf.songs
    val visible=remember(all,ui.filter) { if(ui.filter.isBlank())all else all.filter { s -> listOf(s.title,s.artist,s.album).any { it.contains(ui.filter.trim(),true) } } }
    val groups=remember(visible,ui.section) { when(ui.section) {
        "歌手" -> visible.groupBy { it.artist.ifBlank { "—" } }
        "专辑" -> visible.groupBy { it.album.ifBlank { "—" } }
        else -> emptyMap()
    } }
    val group=ui.group
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=18.dp)) {
        if(group.isNotBlank()) {
            item { Head(group,{ui.group=""}) }
            val rows=groups[group].orEmpty(); item {PlayBar(ui,rows)}; songs(ui,rows)
        } else {
            item {Head("我的音乐") {
                if(vm.authorized) Action(ic.CleaningServices,"清理重复歌曲"){ui.page="清理重复歌曲"}
                if(vm.authorized)Action(ic.Refresh,"重新扫描"){vm.scan()}
                Action(ic.Settings,"设置"){ui.page="设置"}
            }}
            item {FolderPrompt(vm)}
            item { MenuItem(ic.Favorite,"我喜欢","${vm.shelf.likes.size} 首"){ui.page="我喜欢"} }
            item { MenuItem(mirrored.QueueMusic,"我的歌单","本地 ${vm.shelf.playlists.size} 个"){ui.page="我的歌单"} }
            if(all.isNotEmpty()) {
                item {SearchBox(ui.filter,"查找本地歌曲、歌手或专辑",{ui.filter=it},{})}
                item {Chips(listOf("歌曲","歌手","专辑"),ui.section){ui.section=it}}
                if(visible.isEmpty())item { Hint(ic.SearchOff,"未找到本地歌曲","试试其他关键词。") }
                else if(ui.section=="歌曲") {item { PlayBar(ui,visible) }; songs(ui,visible) }
                else items(groups.keys.toList()) { key -> MenuItem(if(ui.section=="歌手")ic.Person else ic.Album,key,"${groups[key]?.size} 首"){ui.group=key} }
            }
        }
    }
}

@Composable internal fun CollectionScreen(ui: NestUi) {
    val vm = ui.vm
    val shelf = vm.shelf
    val likes = ui.page == "我喜欢"
    val custom = ui.page == "歌单"
    val name = ui.listName
    val rows = when { likes -> shelf.likes; custom -> shelf.playlists[name].orEmpty(); else -> vm.recent }
    val scroll = rememberLazyListState()
    val detail = vm.cloud.selected
    if (custom && detail != null) {
        BackHandler(enabled = !ui.player && ui.menu.isEmpty()) { vm.cloud.closeDetail() }
        CloudDetail(ui, detail)
        return
    }
    val info = if (custom) shelf.playlistInfo[name] else null
    // Follow a successful rename by stable ID; a rejected edit leaves the user on the original list.
    var identity by rememberSaveable(name) { mutableStateOf(info?.id) }
    LaunchedEffect(name, shelf.playlistInfo) {
        if (info != null) identity = info.id
        else if (custom && identity != null) {
            shelf.playlistInfo.entries.firstOrNull { it.value.id == identity }?.let { ui.listName = it.key }
        }
    }
    val online = networkAvailable()
    val sending = info != null && vm.cloud.isSendingId(info.id)
    val pending = info?.pending != null
    val link = info?.link
    LaunchedEffect(link?.remoteId, vm.loggedIn, online, sending, vm.cloud.lists == null) {
        if (link != null && vm.loggedIn && online && !sending && vm.cloud.lists == null && !vm.cloud.loading) vm.cloud.refresh()
    }
    val source = if (link != null && vm.loggedIn && link.owner == vm.cloud.owner)
        vm.cloud.lists?.firstOrNull { it.id == link.remoteId } else null
    var login by remember { mutableStateOf(false) }
    if (login) AccountDialog(vm) { login = false }
    if (custom && ui.menu == "exchange" && vm.loggedIn) UploadDialog(vm, name, rows) { ui.menu = "" }
    if (custom && ui.menu == "playlist") PlaylistMenu(ui, rows, info, source, online) { login = true }
    Column(Modifier.fillMaxSize()) {
        Head(if (custom) name else ui.page, { ui.back() }) {
            if (custom) Action(ic.MoreHoriz, "歌单更多操作") { ui.menu = "playlist" }
        }
        PlaylistTracks(ui, rows, scroll, online) {
            if (source != null && online) item {
                Row(Modifier.fillMaxWidth().clickable { vm.cloud.open(source) }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Line("网易云 · ${source.title}", Modifier.weight(1f), size = 14, color = ink)
                    Line("查看原单", size = 14, color = pine)
                    Icon(ic.ChevronRight, null, tint = ink)
                }
            }
            if (sending) item { Line("正在更新歌单…", Modifier.padding(horizontal = 20.dp), size = 14, color = ink) }
            else if (pending && vm.loggedIn && online && (link == null || link.owner == vm.cloud.owner)) item {
                Subtitle("上次更新尚未确认", "继续核对") { ui.menu = "exchange" }
            }
        }
    }
}

@Composable internal fun PlaylistTracks(ui: NestUi, rows: List<Song>, scroll: LazyListState,
                                       online: Boolean = networkAvailable(), extra: LazyListScope.() -> Unit = {}) {
    val vm = ui.vm
    val context = LocalContext.current
    val authorized = vm.authorized
    val expired = vm.root.isNotBlank() && !authorized
    val likes = ui.page == "我喜欢"
    val offline = remember(rows, authorized) { if (authorized) rows.filter { it.offline }.distinctBy { it.id } else emptyList() }
    val playable = remember(rows, authorized, online) { if (online) rows.filter { it.canQueue(authorized, true) } else offline }
    val need = remember(rows) { rows.count { it.canFill() } }
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = 20.dp)) {
        extra()
        if (rows.isEmpty()) {
            item {
                Hint(if (likes) ic.FavoriteBorder else ic.MusicNote, if (likes) "还没有喜欢的歌曲" else "这里还没有歌曲",
                    when {
                        likes -> "点歌曲旁的爱心，就能在这里找到它。"
                        ui.page == "歌单" -> "在歌曲的更多菜单中选择「添加到歌单」。"
                        else -> "听过的歌会出现在这里。"
                    }, "查找音乐") { ui.go(1) }
            }
            return@LazyColumn
        }
        if (expired) item { FolderPrompt(vm) }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Line(if (expired) "${rows.size} 首" else "${rows.size} 首 · ${offline.size} 首可离线听", size = 14, color = ink)
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    PlayAction(vm, playable, rows.size, online)
                    if (online && offline.isNotEmpty() && offline.size < playable.size) {
                        TextButton(onClick = { vm.play(offline.first(), offline) }) { Text("只播本机") }
                    }
                    if (likes && online && need > 0 && !expired) TextButton(onClick = vm::fillMissing) { Text("下载缺少的 $need 首") }
                }
                if (!expired && playable.isEmpty()) Text(if (online) "请检查本机文件或选择其他版本。" else "没有可离线听的歌曲，联网后再试。", color = ink)
            }
        }
        items(rows) { song ->
            val canPlay = song.canQueue(authorized, online)
            Box {
                Track(ui, song, playable) {
                    when {
                        canPlay -> ui.play(song, playable)
                        song.offline && !authorized -> vm.chooseFolder()
                        else -> Toast.makeText(context, when {
                            !song.available -> "歌曲暂不可用，请检查文件或选择其他版本"
                            !online -> "这首歌还不能离线听"
                            else -> "请检查本机文件"
                        }, Toast.LENGTH_SHORT).show()
                    }
                }
                if (!canPlay || (song.offline && offline.size < rows.size)) {
                    Icon(if (canPlay) ic.DownloadDone else ic.Block, if (canPlay) "可离线听" else "暂不可播放",
                        Modifier.align(Alignment.BottomStart).padding(start = 53.dp, bottom = 6.dp).size(19.dp)
                            .background(panel, CircleShape).padding(2.dp), tint = if (canPlay) pine else ink)
                }
            }
        }
    }
}

internal fun Song.canFill() = !offline && source == "netease" && (available || title != "资料暂缺")

@Composable internal fun DownloadScreen(ui:NestUi) {
    val vm=ui.vm;var filter by rememberSaveable {mutableStateOf("全部")}
    val tasks=vm.downloads.filter {when(filter){ "全部"->true; "进行中" -> it.status !in listOf("已完成","失败");else -> it.status==filter } }
    val finished=tasks.filter {it.status=="已完成"}.map{it.song}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=18.dp)) {
        item {Head("下载"){Action(ic.Add,"添加音频链接"){ui.menu="url"}}}
        item { Chips(listOf("全部","进行中","已完成","失败"),filter){filter=it} }
        if(tasks.isEmpty())item {Hint(ic.DownloadForOffline,"暂无${if(filter=="全部")"" else filter}下载","可从歌曲菜单下载，或添加自己的音频链接。","添加音频链接"){ui.menu="url"}}
        items(tasks) { task ->
            Column(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp).clip(rounded).background(panel)) {
                if(task.status=="已完成") Track(ui,task.song,finished)
                else Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)) {
                    Line(task.song.title,bold=true);Line(task.song.credit(),size=13,color=ink)
                    if(task.status=="下载中")LinearProgressIndicator(progress={task.percent.coerceIn(0,100)/100f},modifier=Modifier.fillMaxWidth().padding(top=10.dp))
                    if(task.error.isNotBlank())Text(task.error,fontSize=13.sp,color=MaterialTheme.colorScheme.error)
                }
                Row(Modifier.padding(horizontal=14.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Line(task.status+if(task.status=="下载中" && task.percent>0)" ${task.percent}%" else "",Modifier.weight(1f),13,ink)
                    val actions=when(task.status){
                        "失败" -> listOf("重试","取消")
                        "已暂停" -> listOf("继续","取消")
                        "已完成" -> listOf("删除记录")
                        else -> listOf("暂停","取消")
                    }
                    actions.forEach { action->TextButton(onClick={vm.transfer(task,action)}){Text(action)} }
                }
            }
        }
    }
}
@Composable internal fun SettingsScreen(ui:NestUi) {
    var accountOpen by remember { mutableStateOf(false) }
    if(accountOpen) AccountDialog(ui.vm) { accountOpen=false }
    val vm=ui.vm
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=24.dp)) {
        item { Head("设置",{ui.page=""}) }
        item {MenuItem(ic.AccountCircle,if(vm.loggedIn)"网易云音乐 · ${vm.accountName}" else "登录网易云音乐",if(vm.loggedIn)"更新 Cookie 或退出账号" else "粘贴 Cookie 登录") { accountOpen=true } }
        item { BiliAccountSettings() }
        item { Subtitle("音质") }
        item { MenuItem(ic.GraphicEq,"在线播放音质",vm.playbackQuality.label) { ui.menu="playQuality" } }
        item { MenuItem(ic.Download,"下载音质",vm.downloadQuality.label) { ui.menu="saveQuality" } }
        item { Subtitle("我的音乐") }
        item { MenuItem(ic.FolderOpen,"音乐文件夹",when {
            vm.root.isBlank()->"选择本地音乐和下载目录"
            !vm.authorized->"重新授权原文件夹"
            else->android.net.Uri.decode(vm.root).substringAfterLast("/tree/").replaceFirst("primary:","内部存储 / ")
        },click=vm::chooseFolder) }
        if(vm.authorized)item{MenuItem(ic.Refresh,"重新扫描","刷新第三方修改的歌曲资料",click=vm::scan)}
        item { Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)){Text("喜欢时同时下载");Text("仅作用于新喜欢的歌曲",fontSize=13.sp,color=ink)}
            Switch(vm.autoSave,vm::enableAutoSave)
        } }
        if(vm.authorized) item { MenuItem(ic.CleaningServices,"清理重复歌曲","批量保留更好的版本") { ui.page="清理重复歌曲" } }
        item {Subtitle("数据管理")}
        item {MenuItem(ic.FileUpload,"导出收藏清单","迁移时请另行复制音乐文件夹",click=vm::exportLibrary)}
        item {MenuItem(ic.FileDownload,"导入收藏清单",click=vm::importLibrary)}
        item {MenuItem(ic.CleaningServices,"清理缓存","保留正式下载和本地文件",click=vm::clearCache)}
        item {Column(Modifier.fillMaxWidth().padding(top=32.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text("音栖  ${BuildConfig.VERSION_NAME}",color=pine,fontWeight=FontWeight.Bold);Text("让喜欢的音乐有个归宿",color=ink,fontSize=13.sp)
        }}
    }
}
