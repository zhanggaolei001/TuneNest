package com.zgl.tunenest

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@Composable internal fun PlaylistsScreen(ui: NestUi) {
    val vm = ui.vm
    val cloud = vm.cloud
    val local = vm.shelf.playlists
    val info = vm.shelf.playlistInfo
    val detail = cloud.selected
    val scroll = rememberLazyListState()
    var showLocal by rememberSaveable { mutableStateOf(true) }
    var previousSize by remember { mutableIntStateOf(local.size) }
    var showMine by rememberSaveable { mutableStateOf(true) }
    var showSaved by rememberSaveable { mutableStateOf(true) }
    var login by remember { mutableStateOf(false) }
    if (login) AccountDialog(vm) { login = false }
    if (detail != null) {
        CloudDetail(ui, detail)
        return
    }
    val online = networkAvailable()
    LaunchedEffect(local.size) {
        if (local.size > previousSize) {
            showLocal = true
            scroll.scrollToItem(local.size)
        }
        previousSize = local.size
    }
    LaunchedEffect(vm.loggedIn, online, login, cloud.lists == null) {
        if (online && !login && vm.loggedIn && cloud.lists == null && !cloud.loading) cloud.refresh()
    }
    val owner = cloud.owner
    val lists = cloud.lists.orEmpty()
    val (created, saved) = remember(lists, info, owner) {
        val linked = info.values.mapNotNullTo(hashSetOf()) { it.link?.takeIf { link -> link.owner == owner }?.remoteId }
        lists.filterNot { it.id in linked }.partition { it.mine }
    }
    Column(Modifier.fillMaxSize()) {
        Head("我的歌单", { ui.back() }) {
            if (vm.loggedIn && online && !cloud.loading) Action(ic.Refresh, "刷新歌单", click = cloud::refresh)
            Action(ic.Add, "新建歌单") { ui.playlistSong = null; ui.menu = "create" }
        }
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = 20.dp)) {
            if (local.isNotEmpty()) {
                item(key = "local") { PlaylistSection("本机 · ${local.size}", showLocal) { showLocal = !showLocal } }
                if (showLocal) items(local.keys.toList(), key = { "local:${info[it]?.id ?: it}" }) { name ->
                    val rows = local.getValue(name)
                    val count = remember(rows) { rows.count { it.offline } }
                    val label = if (vm.root.isNotBlank() && !vm.authorized) "${rows.size} 首" else "${rows.size} 首 · $count 首可离线听"
                    PlaylistRow(name, label, rows.firstOrNull()?.cover.orEmpty()) { ui.listName = name; ui.page = "歌单" }
                }
            } else if (!vm.loggedIn || !online) item {
                Hint(mirrored.QueueMusic, "还没有本机歌单", "点右上角的 ＋ 新建，或从歌曲菜单添加。")
            }
            if (!vm.loggedIn) {
                item { MenuItem(ic.AccountCircle, "登录网易云音乐", "查看网易云歌单") { login = true } }
            } else if (!online) {
                item { Subtitle("网易云 · 暂无网络") }
            } else {
                item { CloudStatus(cloud) { login = true } }
                if (cloud.lists?.isEmpty() == true && cloud.error.isBlank()) item { Hint(mirrored.QueueMusic, "还没有网易云歌单") }
                playlistGroup("网易云 · 我创建的", created, showMine, { showMine = !showMine }, cloud::open)
                playlistGroup("网易云 · 我收藏的", saved, showSaved, { showSaved = !showSaved }, cloud::open)
            }
        }
    }
}

@Composable private fun CloudStatus(cloud: CloudPlaylists, login: () -> Unit) {
    if (cloud.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp))
    if (cloud.error.isNotBlank()) {
        val expired = cloud.error.contains("登录") || cloud.error.contains("Cookie")
        Hint(ic.CloudOff, "网易云歌单加载失败", cloud.error, if (expired) "重新登录" else "重试") {
            if (expired) login() else cloud.refresh()
        }
    }
}

@Composable internal fun CloudDetail(ui: NestUi, detail: CloudPlaylist) {
    val vm = ui.vm
    val cloud = vm.cloud
    val scroll = rememberLazyListState()
    val tracks = cloud.songs
    var save by remember(detail.id) { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    if (login) AccountDialog(vm) { login = false }
    if (save && tracks != null) SavePlaylistDialog(vm, detail, tracks) { save = false }
    Column(Modifier.fillMaxSize()) {
        Head(detail.title, cloud::closeDetail) {
            if (!cloud.loading) {
                if (tracks != null && cloud.error.isBlank()) TextButton(onClick = { save = true }) { Text("保存歌单到手机") }
                Action(ic.Refresh, "刷新歌单", click = cloud::refresh)
            }
        }
        CloudStatus(cloud) { login = true }
        if (tracks == null) return@Column
        val rows = remember(tracks, vm.shelf) {
            val files = vm.shelf.songs.filter { it.offline }.associateBy { it.id }
            tracks.map { files[it.id] ?: it }
        }
        if (rows.isEmpty()) Hint(ic.MusicNote, "这个歌单还没有歌曲")
        else PlaylistTracks(ui, rows, scroll)
    }
}

@Composable private fun PlaylistSection(label: String, expanded: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).heightIn(min = 52.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Line(label, Modifier.weight(1f), size = 16, bold = true)
        Icon(if (expanded) ic.ExpandLess else ic.ExpandMore, if (expanded) "收起" else "展开", tint = ink)
    }
}

private fun LazyListScope.playlistGroup(name: String, lists: List<CloudPlaylist>, expanded: Boolean,
                                        toggle: () -> Unit, open: (CloudPlaylist) -> Unit) {
    if (lists.isEmpty()) return
    item(key = name) { PlaylistSection("$name · ${lists.size}", expanded, toggle) }
    if (expanded) items(lists, key = { "cloud:${it.id}" }) { list ->
        val subtitle = listOfNotNull(list.count.takeIf { it >= 0 }?.let { "$it 首" },
            list.creator.takeIf { it.isNotBlank() }?.let { "来自 $it" }).joinToString(" · ")
        PlaylistRow(list.title, subtitle, list.cover, if (list.liked) ic.Favorite else mirrored.QueueMusic) { open(list) }
    }
}

@Composable private fun PlaylistRow(title: String, subtitle: String, cover: String,
                                   icon: ImageVector = mirrored.QueueMusic, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Art(cover, Modifier.size(54.dp), icon = icon)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Line(title, bold = true)
            if (subtitle.isNotBlank()) Line(subtitle, size = 13, color = ink)
        }
        Icon(ic.ChevronRight, null, tint = ink)
    }
}
