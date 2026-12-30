@file:OptIn(ExperimentalMaterial3Api::class)
package com.zgl.tunenest

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage

private val light = lightColorScheme(primary=Color(0xff14604F), onPrimary=Color.White,
    primaryContainer=Color(0xffCFEDE2), onPrimaryContainer=Color(0xff103E34), secondaryContainer=Color(0xffD9EDE5),
    onSecondaryContainer=Color(0xff124A3B), background=Color(0xffF7F9F6), surface=Color(0xffF7F9F6),
    onBackground=Color(0xff152622), onSurface=Color(0xff152622), onSurfaceVariant=Color(0xff576962),
    surfaceVariant=Color(0xffE5EDE8), surfaceContainer=Color(0xffEDF2EE), surfaceContainerHigh=Color(0xffE4EDE7),
    surfaceContainerHighest=Color(0xffDBE7E1), surfaceContainerLow=Color.White, outline=Color(0xff778883))
private val dark = darkColorScheme(primary=Color(0xff8DDFBE), onPrimary=Color(0xff073329),
    primaryContainer=Color(0xff194D40),onPrimaryContainer=Color(0xffC4F9E9), secondaryContainer=Color(0xff245346),
    onSecondaryContainer=Color(0xffD6F7EA), background=Color(0xff101816),surface=Color(0xff101816),
    onBackground=Color(0xffF0F8F5),onSurface=Color(0xffF0F8F5), onSurfaceVariant=Color(0xffB0C5BD),
    surfaceVariant=Color(0xff253A32), surfaceContainer=Color(0xff172622),surfaceContainerLow=Color(0xff1B2B26),
    surfaceContainerHigh=Color(0xff24362F),surfaceContainerHighest=Color(0xff2C3F38))
internal val ink: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val pine: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val panel: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
internal val rose = Color(0xffE66170)
internal val rounded = RoundedCornerShape(20.dp)
internal val ic = Icons.Rounded
internal val mirrored = Icons.AutoMirrored.Rounded
private val tabs = listOf("首页" to ic.Home, "搜索" to ic.Search, "我的音乐" to ic.LibraryMusic, "下载" to ic.FileDownload)

internal class NestUi(val vm: NestModel) {
    var tab by mutableIntStateOf(0)
    var page by mutableStateOf("")
    var listName by mutableStateOf("")
    var dualPane = false
    var lyrics by mutableStateOf(false)
    var player by mutableStateOf(false)
    var menu by mutableStateOf("")
    var song by mutableStateOf<Song?>(null)
    var query by mutableStateOf("")
    var type by mutableStateOf(if(vm.searchBiliFirst) "B站" else "歌曲")
    var video by mutableStateOf<Hit?>(null)
    fun switchSource(bili: Boolean) {
        if ((type == "B站") == bili) return
        type = if (bili) "B站" else "歌曲"
        vm.saveSearchSource(bili)
        if (query.isBlank()) clearSearch() else search()
    }
    var submitted by mutableStateOf("")
    var detail by mutableStateOf<Hit?>(null)
    var filter by mutableStateOf("")
    var group by mutableStateOf("")
    var section by mutableStateOf("歌曲")
    var playlistSong by mutableStateOf<Song?>(null)
    fun go(i:Int) { if (detail!=null) vm.closeDetails(); if (vm.cloud.selected != null) vm.cloud.closeDetail(); tab=i; page=""; detail=null; group=""; menu="" }
    fun show(s:Song) { song=s; menu="song" }
    fun play(s:Song, items:List<Song>) { vm.play(s,items); if (tab==1 && !dualPane) player=true }
    fun search() { if(query.isNotBlank()) { submitted=query.trim();detail=null;vm.search(submitted,type) } }
    fun clearSearch() { submitted="";detail=null;query="";vm.search("",type) }
    fun back():Boolean {
        when {
            menu.isNotEmpty() -> menu=""
            player -> player=false
            page=="我的歌单" && vm.cloud.selected!=null -> vm.cloud.closeDetail()
            page.isNotEmpty() -> page=if(page=="歌单")"我的歌单" else ""
            detail!=null -> { vm.closeDetails(); detail=null }
            group.isNotEmpty() -> group=""
            tab!=0 -> go(0)
            else -> return false
        }; return true
    }
}

@Composable fun NestApp(vm:NestModel, openPlayer:Boolean, consumed:()->Unit) {
    val ui = rememberSaveable(vm, saver=androidx.compose.runtime.saveable.mapSaver(
        save={ u:NestUi -> mapOf("tab" to u.tab, "page" to u.page, "name" to u.listName,
            "lyrics" to u.lyrics,"player" to u.player,"query" to u.query,"type" to u.type,"submitted" to u.submitted,
            "detail" to u.detail?.id,"filter" to u.filter,"group" to u.group,"section" to u.section) },
        restore={ state -> NestUi(vm).apply {
            tab=state["tab"] as Int; page=state["page"] as String; listName=state["name"] as String
            lyrics=state["lyrics"] as? Boolean ?: false
            player=state["player"] as Boolean && vm.current!=null
            query=state["query"] as String; type=state["type"] as String; submitted=state["submitted"] as String
            detail=vm.hits.firstOrNull { it.id==state["detail"] }; filter=state["filter"] as String
            group=state["group"] as String; section=state["section"] as String
        } }
    )) { NestUi(vm) }
    // Observe the committed session independently of the dialog: rotation can cancel its UI job.
    val biliRevision by BiliAccount.revision.collectAsState()
    var seenRevision by rememberSaveable { mutableLongStateOf(biliRevision) }
    LaunchedEffect(biliRevision) {
        if (seenRevision != biliRevision) {
            vm.biliSessionChanged()
            if (ui.type == "B站") ui.submitted = ""
            seenRevision = biliRevision
        }
    }
    if (openPlayer) LaunchedEffect(vm.current != null) {
        if (vm.current != null) {
            ui.menu=""
            ui.player=true
            consumed()
        } else {
            // A fresh controller connects asynchronously. Do not carry a stale tap to a later song.
            kotlinx.coroutines.delay(4000)
            consumed()
        }
    }
    val activity = LocalContext.current as? Activity
    val liked = remember(vm.shelf.likes) { vm.shelf.likes.mapTo(hashSetOf()) { it.id } }
    BackHandler { if(!ui.back()) activity?.moveTaskToBack(true) }
    MaterialTheme(colorScheme=if(isSystemInDarkTheme()) dark else light) {
        CompositionLocalProvider(LocalLikes provides liked) {
            Surface(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                    val wide = maxWidth >= 600.dp
                    val navLabels = maxHeight >= 380.dp
                    val dualPane = maxWidth >= 940.dp && maxHeight >= 480.dp
                    SideEffect { ui.dualPane = dualPane }
                    val split = dualPane && vm.current != null && !ui.player
                    val paneWidth = (maxWidth * .43f).coerceIn(380.dp, 560.dp)
                    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                    if (!ui.player || vm.current==null) {
                        Row(Modifier.align(Alignment.Center).widthIn(max=1480.dp).fillMaxSize()) {
                            if(wide) NavigationRail(containerColor=MaterialTheme.colorScheme.surface, windowInsets=WindowInsets(0), modifier=Modifier.verticalScroll(rememberScrollState())) {
                                tabs.forEachIndexed { i,(name,icon) -> NavigationRailItem(ui.tab==i,{ui.go(i)},
                                    { Icon(icon,name) },label={ if(navLabels) Text(name) }) }
                            }
                            Column(Modifier.weight(1f).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                                Box(Modifier.weight(1f).widthIn(max=840.dp).fillMaxWidth()) {
                                    holder.SaveableStateProvider("${ui.tab}/${ui.page}/${if (ui.page=="歌单") ui.listName else ""}/${ui.group}/${ui.detail?.id}") {
                                        when {
                                            ui.page=="设置" -> SettingsScreen(ui)
                                            ui.page=="清理重复歌曲" -> CleanupScreen(ui)
                                            ui.page=="我的歌单" -> PlaylistsScreen(ui)
                                            ui.page.isNotBlank() -> CollectionScreen(ui)
                                            ui.tab==0 -> HomeScreen(ui)
                                            ui.tab==1 -> SearchScreen(ui)
                                            ui.tab==2 -> LibraryScreen(ui)
                                            else -> DownloadScreen(ui)
                                        }
                                    }
                                }
                                if(!split) vm.current?.let { MiniPlayer(ui,it) }
                                if(!wide) NavigationBar(containerColor=MaterialTheme.colorScheme.surface,windowInsets=WindowInsets(0)) {
                                    tabs.forEachIndexed { i,(name,icon) -> NavigationBarItem(ui.tab==i,{ui.go(i)},
                                        {Icon(icon,null)},label={Text(name,maxLines=1)}) }
                                }
                            }
                            if(split) Box(Modifier.padding(12.dp).width(paneWidth).fillMaxHeight().clip(rounded)) { PlayerScreen(ui,true) }
                        }
                    } else PlayerScreen(ui,false)
                    NestOverlays(ui)
                }
            }
        }
    }
}

internal val LocalLikes = staticCompositionLocalOf<Set<String>> { emptySet() }
@Composable internal fun Action(icon:ImageVector,label:String,tint:Color=LocalContentColor.current, click:()->Unit) {
    IconButton(onClick=click) { Icon(icon,label,tint=tint) }
}
@Composable internal fun Heart(vm:NestModel,s:Song) {
    val liked=s.id in LocalLikes.current
    Action(if(liked)ic.Favorite else ic.FavoriteBorder,if(liked)"取消喜欢" else "喜欢",if(liked)rose else ink) { vm.like(s) }
}
@Composable internal fun Line(value:String, m:Modifier=Modifier, size:Int=16, color:Color=LocalContentColor.current, bold:Boolean=false) {
    Text(value,m,color=color,fontSize=size.sp,lineHeight=(size+6).sp,fontWeight=if(bold)FontWeight.Bold else FontWeight.Normal,
        maxLines=1,overflow=TextOverflow.Ellipsis)
}
@Composable internal fun Art(cover:String,m:Modifier=Modifier,round:Int=12,icon:ImageVector=ic.MusicNote) {
    Box(m.clip(RoundedCornerShape(round.dp)).background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.surfaceVariant))), contentAlignment=Alignment.Center) {
        Icon(icon,null,Modifier.fillMaxSize(.44f), tint=pine.copy(alpha=.72f))
        if(cover.isNotBlank()) AsyncImage(cover,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}
@Composable internal fun Head(title:String, back:(()->Unit)?=null,actions:@Composable RowScope.()->Unit={}) {
    Row(Modifier.fillMaxWidth().padding(start=if(back==null)20.dp else 4.dp,end=8.dp).heightIn(min=66.dp),verticalAlignment=Alignment.CenterVertically) {
        if(back!=null) Action(mirrored.ArrowBack,"返回",click=back)
        Line(title,Modifier.weight(1f),if(back==null)26 else 21,bold=true)
        actions()
    }
}
@Composable internal fun Subtitle(title:String,action:String="",click:()->Unit={}) {
    Row(Modifier.fillMaxWidth().padding(start=20.dp,end=12.dp).heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
        Line(title,Modifier.weight(1f),18,bold=true)
        if(action.isNotBlank()) TextButton(onClick=click){ Text(action) }
    }
}
@Composable internal fun Hint(icon:ImageVector,title:String,hint:String="",button:String="",click:()->Unit={}) {
    Column(Modifier.fillMaxWidth().padding(horizontal=26.dp, vertical=22.dp), horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(9.dp)) {
        Icon(icon,null,Modifier.size(38.dp),tint=pine)
        Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
        if(hint.isNotBlank()) Text(hint,color=ink,fontSize=14.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        if(button.isNotBlank()) Button(onClick=click){ Text(button) }
    }
}
internal fun Song.credit()="${artist.ifBlank { "—" }} · ${album.ifBlank { "—" }}"
@Composable internal fun Track(ui:NestUi,s:Song,all:List<Song>,queue:Boolean=false,click:(()->Unit)?=null) {
    val active=ui.vm.current?.id==s.id
    Row(Modifier.fillMaxWidth().clickable { if(click!=null)click() else ui.play(s,all) }
        .padding(start=18.dp, end=6.dp, top=8.dp, bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Art(s.cover,Modifier.size(50.dp));Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Line(s.title.ifBlank { "—" }, color=if(active)pine else LocalContentColor.current,bold=active)
            Line(s.credit(),size=13,color=ink)
        }
        if(!queue) Heart(ui.vm,s)
        if(queue && active) Icon(ic.GraphicEq,"正在播放",tint=pine)
        if(!queue) Action(ic.MoreHoriz,"更多 · ${s.title}",ink){ ui.show(s) }
    }
}
internal fun LazyListScope.songs(ui:NestUi,all:List<Song>) { items(all) { Track(ui,it,all) } }
@Composable internal fun MenuItem(icon:ImageVector,title:String,subtitle:String="",danger:Boolean=false,click:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=click).padding(horizontal=20.dp,vertical=12.dp).heightIn(min=32.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Icon(icon,null,tint=if(danger)MaterialTheme.colorScheme.error else pine)
        Column(Modifier.weight(1f)) {
            Text(title,fontSize=16.sp,color=if(danger)MaterialTheme.colorScheme.error else LocalContentColor.current)
            if(subtitle.isNotBlank())Text(subtitle,fontSize=13.sp,color=ink)
        }
        Icon(ic.ChevronRight,null,tint=ink)
    }
}
@Composable internal fun Chips(names:List<String>,active:String,choose:(String)->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        names.forEach { name -> FilterChip(active==name,{choose(name)},{ Text(name) },shape=CircleShape) }
    }
}

