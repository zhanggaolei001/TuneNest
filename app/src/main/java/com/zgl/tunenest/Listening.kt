package com.zgl.tunenest

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun timeLabel(ms:Long):String { val sec=ms.coerceAtLeast(0)/1000; return "${sec/60}:${(sec%60).toString().padStart(2,'0')}" }
@Composable internal fun MiniPlayer(ui:NestUi,s:Song) {
    val vm=ui.vm
    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp).clip(rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .clickable{ui.player=true}.padding(start=8.dp,end=4.dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Art(s.cover,Modifier.size(44.dp));Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)){Line(s.title,size=15,bold=true);Line(vm.playbackError ?: s.credit(),size=12,
            color=if(vm.playbackError==null) ink else MaterialTheme.colorScheme.error)}
        if(vm.playbackError!=null && !s.offline && s.source=="netease")
            Action(ic.MusicVideo,"找其他版本",pine){vm.fallback(s)}
        Action(if(vm.playing)ic.Pause else ic.PlayArrow,if(vm.playing)"暂停" else "播放",pine,vm::pauseResume)
        Action(mirrored.QueueMusic,"播放队列",pine){ui.menu="queue"}
    }
}
@Composable internal fun PlayerScreen(ui:NestUi,embedded:Boolean) {
    val vm=ui.vm;val s=vm.current?:return
    val lyrics=ui.lyrics
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha=.64f),MaterialTheme.colorScheme.surface)))) {
        val studio = !embedded && maxWidth>=800.dp && maxWidth>maxHeight && maxHeight>=560.dp && s.lyrics.isNotBlank()
        val horizontal = !embedded && maxWidth>=560.dp && maxWidth>maxHeight && !studio
        val controlsHeight=maxHeight*.60f
        val compact=maxHeight<560.dp
        Column(Modifier.align(Alignment.Center).widthIn(max=1280.dp).fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                if(embedded)Action(ic.OpenInFull,"全屏播放"){ui.player=true} else Action(ic.KeyboardArrowDown,"收起播放器"){ui.player=false}
                Spacer(Modifier.weight(1f))
                if (studio) Line("正在播放",size=16,bold=true) else {
                    TextButton(onClick={ui.lyrics=false}){Text("封面",color=if(!lyrics)pine else ink,fontWeight=if(!lyrics)FontWeight.Bold else FontWeight.Normal)}
                    TextButton(onClick={ui.lyrics=true}){Text("歌词",color=if(lyrics)pine else ink,fontWeight=if(lyrics)FontWeight.Bold else FontWeight.Normal)}
                }
                Spacer(Modifier.weight(1f)); Action(ic.MoreHoriz,"更多"){ui.show(s)}
            }
            val art:@Composable BoxScope.()->Unit={
                if(lyrics && !studio) key(s.id) { Lyrics(vm,s) } else Art(s.cover,Modifier.align(Alignment.Center).padding(if(compact)12.dp else 28.dp).sizeIn(maxWidth=450.dp,maxHeight=450.dp).aspectRatio(1f).clickable(enabled=!studio) {ui.lyrics=true},20,ic.Album)
            }
            if (studio) Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal=20.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Box(Modifier.fillMaxWidth().weight(1f),content=art)
                    Box(Modifier.heightIn(max=controlsHeight).verticalScroll(rememberScrollState())) { Controls(ui,s,compact) }
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(vertical=22.dp)) { key(s.id) { Lyrics(vm,s) } }
            } else if(horizontal) Row(Modifier.weight(1f).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight(),content=art)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Controls(ui,s,compact) }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f),content=art)
                Box(Modifier.widthIn(max=520.dp).fillMaxWidth().heightIn(max=controlsHeight).verticalScroll(rememberScrollState())) { Controls(ui,s,compact) }
            }
        }
    }
}
@Composable private fun Controls(ui:NestUi,s:Song,compact:Boolean) {
    val vm=ui.vm
    Column(Modifier.fillMaxWidth().padding(horizontal=if(compact)12.dp else 22.dp,vertical=if(compact)6.dp else 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Line(s.title,size=if(compact)19 else 24,bold=true);Line(s.credit(),size=15,color=ink)
                if(!s.offline && s.source=="netease") {
                    Row(Modifier.clickable { ui.menu="playQuality" }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                        Line(s.quality.ifBlank { "在线播放音质" },Modifier.weight(1f,fill=false),13,pine)
                        Icon(ic.ExpandMore,"切换音质",Modifier.size(18.dp),tint=pine)
                    }
                } else if(s.quality.isNotBlank())Line(s.quality,size=12,color=pine)
            }
            Heart(vm,s)
        }
        vm.playbackError?.let {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f).padding(horizontal=6.dp), color=MaterialTheme.colorScheme.error, style=MaterialTheme.typography.bodySmall)
                if(!s.offline && s.source=="netease") TextButton(onClick={vm.fallback(s)}) { Text("找其他版本") }
            }
        }
        Timeline(vm,s)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Action(when(vm.mode){"随机播放"->ic.Shuffle;"单曲循环"->ic.RepeatOne;else->ic.Repeat},vm.mode,ink,vm::changeMode)
            Action(ic.SkipPrevious,"上一首",click=vm::previous)
            FilledIconButton(onClick=vm::pauseResume,modifier=Modifier.size(if(compact)54.dp else 66.dp),shape=CircleShape) {
                Icon(if(vm.playing)ic.Pause else ic.PlayArrow,if(vm.playing)"暂停" else "播放",Modifier.size(34.dp))
            }
            Action(ic.SkipNext,"下一首",click=vm::next)
            Action(mirrored.QueueMusic,"播放队列",ink){ui.menu="queue"}
        }
    }
}
@Composable private fun Timeline(vm:NestModel,s:Song) {
    val duration=vm.duration.takeIf{it>0}?:s.duration.coerceAtLeast(0)
    var dragging by remember(s.id){mutableStateOf<Float?>(null)}
    val value=dragging?:vm.position.coerceIn(0L,duration).toFloat()
    Slider(value=value,onValueChange={dragging=it},valueRange=0f..duration.toFloat().coerceAtLeast(1f),enabled=duration>0,onValueChangeFinished={dragging?.let {vm.seek(it.toLong())};dragging=null})
    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp).padding(bottom=12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
        Line(timeLabel(value.toLong()),size=12,color=ink);Line(timeLabel(duration),size=12,color=ink)
    }
}
private data class Lyric(val time:Long,val words:String)
private val mark=Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val meta=Regex("""^\[[A-Za-z]+:.*]$""")
private fun lyricRows(raw:String):List<Lyric> {
    val synced=mutableListOf<Lyric>();val text=mutableListOf<Lyric>()
    raw.lineSequence().take(8000).forEach { value ->
        val line=value.trim().trimStart('\uFEFF')
        if(line.isEmpty()||line.startsWith('{')||line.startsWith("[{")||meta.matches(line))return@forEach
        val words=mark.replace(line,"").trim()
        if(words.isEmpty())return@forEach
        if(!mark.containsMatchIn(line))text+=Lyric(-1,words)
        else mark.findAll(line).forEach { m->
            val (min,sec,fraction)=m.destructured
            synced+=Lyric(min.toLong()*60000+sec.toLong()*1000+fraction.padEnd(3,'0').toLong(),words)
        }
    }
    return if(synced.isEmpty())text else synced.sortedBy{it.time}
}
@Composable private fun Lyrics(vm:NestModel,s:Song) {
    val rows by produceState(emptyList<Lyric>(),s.id,s.lyrics){ value=withContext(Dispatchers.Default) { lyricRows(s.lyrics) } }
    if(rows.isEmpty()) { Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("暂无歌词",color=ink)};return }
    val timed=rows.first().time>=0
    val highlighted by remember(rows,vm){derivedStateOf {
        if(!timed) -1 else rows.binarySearchBy(vm.position) { it.time }.let {if(it<0)-it-2 else it}
    }}
    val state=rememberLazyListState(); val dragging by state.interactionSource.collectIsDraggedAsState()
    var following by remember(s.id){mutableStateOf(true)}
    LaunchedEffect(dragging){if(dragging) following=false}
    LaunchedEffect(highlighted,following,s.id,rows){if(following && timed && !dragging)state.animateScrollToItem(highlighted.coerceAtLeast(0))}
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(),state,contentPadding=PaddingValues(horizontal=30.dp,vertical=if(timed) maxHeight*.39f else 12.dp)) {
            itemsIndexed(rows){i,row->
                val active=i==highlighted
                Text(row.words,Modifier.fillMaxWidth().clickable(enabled=timed){vm.seek(row.time);following=true}.padding(vertical=12.dp),
                    color=if(active)pine else ink,fontWeight=if(active)FontWeight.Bold else FontWeight.Normal,fontSize=20.sp,lineHeight=28.sp)
            }
        }
        if(timed && !following)FilledTonalButton(onClick={following=true},modifier=Modifier.align(Alignment.BottomCenter)){Text("回到当前句")}
    }
}

