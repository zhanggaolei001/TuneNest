package com.zgl.tunenest

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException


@Composable internal fun SavePlaylistDialog(vm: NestModel, detail: CloudPlaylist, rows: List<Song>, close: () -> Unit) {
    var input by remember(detail.id) { mutableStateOf(detail.title) }
    val name = input.trim()
    val exists = name in vm.shelf.playlists
    val linked = vm.shelf.playlistInfo.entries.firstOrNull {
        it.value.link?.let { link -> link.owner == vm.cloud.owner && link.remoteId == detail.id } == true
    }?.key
    val missing = remember(rows) { rows.count { !it.available } }
    AlertDialog(onDismissRequest = close, title = { Text("保存歌单到手机") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (linked != null) Text("已保存为「$linked」，可在本机歌单中更新。")
            else {
                OutlinedTextField(input, { input = it }, label = { Text("本机歌单名称") }, singleLine = true, isError = exists)
                if (exists) Text("本机已有同名歌单，请换个名称。")
                Text("保留 ${rows.size} 首歌的资料和顺序。离线听需另行下载。")
                if (missing > 0) Text("其中 $missing 首资料暂缺，仍保留位置。")
            }
        }
    }, confirmButton = {
        if (linked == null) TextButton(onClick = { vm.cloud.save(name, detail, rows); close() },
            enabled = !exists && name.length in 1..120) { Text("保存") }
    }, dismissButton = { TextButton(onClick = close) { Text(if (linked == null) "取消" else "知道了2") } })
}

@Composable internal fun UploadDialog(vm: NestModel, title: String, rows: List<Song>, close: () -> Unit) {
    val info = vm.shelf.playlistInfo[title] ?: return
    val link = info.link
    val attempt = remember(info) { PlaylistAttempt.read(info) }
    var retry by remember { mutableIntStateOf(0) }
    var account by remember(info, retry) { mutableStateOf<Catalogue?>(null) }
    var problem by remember(info, retry) { mutableStateOf("") }
    LaunchedEffect(info, retry) {
        try {
            val fresh = vm.cloud.catalogue()
            check(listOfNotNull(link?.owner, attempt?.owner).all { it == fresh.owner }) { "请切换回原网易云账号" }
            account = fresh
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { problem = e.safeText() }
    }
    val used = remember(vm.shelf.playlistInfo, account) { vm.shelf.playlistInfo.values.filter { it.id != info.id }
        .mapNotNull { other ->
            other.link?.takeIf { it.owner == account?.owner }?.remoteId
                ?: PlaylistAttempt.read(other)?.takeIf { it.owner == account?.owner }?.target
        }.toSet() }
    val options = account?.lists.orEmpty().filter { it.mine && it.privateOwned && !it.liked && it.id !in used }
    var target by remember(info) { mutableStateOf(link?.remoteId ?: attempt?.target) }
    var choosing by remember(info) { mutableStateOf(attempt?.creating == true) }
    var input by remember(info) { mutableStateOf(attempt?.title ?: title) }
    val name = input.trim()
    val writable = options.any { it.id == target }
    var direction by remember(info, target, writable) { mutableStateOf(when {
        target == null -> Direction.CLOUD
        !writable -> Direction.PHONE
        attempt != null -> attempt.direction
        link?.writable == false -> Direction.PHONE
        else -> Direction.BOTH
    }) }
    var preview by remember(info, rows, name, target, account, choosing) { mutableStateOf<PlaylistReview?>(null) }
    var failure by remember(info, rows, name, target, account, choosing) { mutableStateOf("") }
    LaunchedEffect(info, rows, name, target, account, choosing) {
        val session = account ?: return@LaunchedEffect
        if (choosing || target == null && name.length !in 1..120) return@LaunchedEffect
        try {
            val result = vm.cloud.preview(info, rows, name, target, direction, session)
            check(result.plan.owner == session.owner) { "账号已变化，请重新核对" }
            preview = result
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.safeText() }
    }
    val original = preview
    var restore by remember(original, direction) { mutableStateOf(emptySet<String>()) }
    val ready = remember(original, direction, restore) { original?.select(direction, restore) }
    val error = problem.ifBlank { failure }
    AlertDialog(onDismissRequest = close, title = { Text(if (link == null) "保存到网易云" else "更新歌单") }, text = {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("网易云 · ${vm.accountName.orEmpty()}") }
            if (account != null && link == null && attempt?.target == null) {
                if (choosing) {
                    item { Text(if (attempt?.creating == true) "上次创建结果未确认，请核对并选择已创建的私密歌单。" else "选择已有私密歌单") }
                    if (options.isEmpty()) item { Text("暂无可选私密歌单，请刷新后重试。") }
                    items(options) { list ->
                        Text("${list.title} · ${list.count} 首\n编号 ${list.id}", Modifier.fillMaxWidth().clickable {
                            target = list.id; choosing = false
                        }.padding(vertical = 10.dp))
                    }
                } else if (target == null) item {
                    OutlinedTextField(input, { input = it }, label = { Text("新建私密歌单") }, singleLine = true)
                }
                if (!choosing) item { TextButton(onClick = { choosing = true }) { Text("选择已有私密歌单") } }
                if ((choosing || target != null) && attempt?.creating != true) item {
                    TextButton(onClick = { target = null; choosing = false }) { Text("改为新建私密歌单") }
                }
            }
            if (target != null && !choosing && account != null) {
                item { Text("${account?.lists?.find { it.id == target }?.title.orEmpty()} · 编号 $target") }
                if (!writable) item { Text("只补到手机", color = ink) }
                else item {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }) { Text("${direction.label}  ▾") }
                        DropdownMenu(expanded, { expanded = false }) {
                            for (option in Direction.entries) DropdownMenuItem(text = { Text(option.label) },
                                onClick = { direction = option; expanded = false })
                        }
                    }
                }
            }
            when {
                error.isNotEmpty() -> item { Text(error) }
                choosing && account != null -> Unit
                target == null && name.length !in 1..120 -> item { Text("名称需为 1 至 120 个字符") }
                ready == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else -> {
                    reviewRows(ready, rows)
                    if (original != null && original.info.link != null) {
                        val toggle: (String) -> Unit = { id -> restore = if (id in restore) restore - id else restore + id }
                        if (direction.receive) restoreGroup("找回到手机", original.remote, original.removed(true), restore, toggle)
                        if (direction.send) restoreGroup("补回网易云", rows, original.removed(false), restore, toggle)
                    }
                }
            }
        }
    }, confirmButton = {
        if (error.isNotEmpty() || choosing) TextButton(onClick = { retry++ }) { Text("刷新") }
        else if (ready?.canApply == true) TextButton(onClick = { vm.cloud.upload(title, ready); close() }) {
            Text(when { target == null -> "创建并保存"; direction == Direction.PHONE -> "补到手机"; else -> "确认更新" })
        }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

private fun LazyListScope.reviewRows(review: PlaylistReview, rows: List<Song>) {
    val plan = review.plan
    item {
        Text(if (!review.canApply) "当前方向没有可交换的歌曲，已保留在本机。" else
            "已有 ${plan.existing} 首相同。只补歌曲资料和编号，不传音频，不删除歌曲。", color = ink)
    }
    if (review.direction.receive) changeGroup("手机新增", review.incoming.toSet().let { ids -> review.remote.filter { it.sourceId in ids } })
    if (review.direction.send) changeGroup("网易云新增", review.outgoing.toSet().let { ids -> rows.filter { it.exchangeable() && it.sourceId in ids } })
    if (plan.skipped.isNotEmpty()) changeGroup("仅在本机", plan.skipped)
}

private fun LazyListScope.changeGroup(label: String, songs: List<Song>) {
    item {
        var expanded by remember(label, songs) { mutableStateOf(false) }
        if (songs.isEmpty()) Text("$label · 0 首") else {
            TextButton(onClick = { expanded = !expanded }) { Text("$label · ${songs.size} 首  ${if (expanded) "收起" else "查看"}") }
            if (expanded) LazyColumn(Modifier.heightIn(max = 180.dp)) {
                items(songs) { Line("${it.title} · ${it.artist.ifBlank { "—" }}", size = 14, color = ink) }
            }
        }
    }
}

private fun LazyListScope.restoreGroup(label: String, rows: List<Song>, ids: List<String>, selected: Set<String>, toggle: (String) -> Unit) {
    if (ids.isEmpty()) return
    val choices = ids.toHashSet()
    item(key = label) {
        var open by remember { mutableStateOf(false) }
        TextButton(onClick = { open = !open }) { Text("曾移除 ${ids.size} 首 · ${if (open) "收起" else label}") }
        if (open) LazyColumn(Modifier.heightIn(max = 200.dp)) {
            items(rows.filter { it.exchangeable() && it.sourceId in choices }) { song ->
                Row(Modifier.fillMaxWidth().clickable { toggle(song.sourceId) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(song.sourceId in selected, onCheckedChange = null)
                    Text("${song.title} · ${song.artist.ifBlank { "—" }}", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}
