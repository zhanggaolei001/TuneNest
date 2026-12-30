package com.zgl.tunenest.qa

import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.zgl.tunenest.MainActivity
import com.zgl.tunenest.NestApplication

/** Consume the shipped UI only. Never dump the tree or put a real credential on the clipboard. */
class AccountChecks(private val probe: Instrumentation, private val app: NestApplication, private val out: Bundle) {
    private fun find(node: Node?, match: (Node) -> Boolean): Node? {
        if (node == null) return null
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), match)?.let { return it }
        return null
    }
    private fun await(match: (Node) -> Boolean): Node {
        val deadline = SystemClock.elapsedRealtime() + 19000
        while (SystemClock.elapsedRealtime() < deadline) {
            find(probe.uiAutomation.rootInActiveWindow, match)?.let { return it }
            SystemClock.sleep(120)
        }
        error("Expected control missing")
    }
    private fun text(label: String) = await {
        !it.isPassword && (it.text?.toString()?.lines()?.contains(label) == true || it.contentDescription?.toString() == label)
    }
    private fun click(label: String) {
        val node = await { n ->
            if (n.isPassword || !(n.text?.toString()?.lines()?.contains(label) == true || n.contentDescription?.toString() == label)) false
            else generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }
        check(generateSequence(node) { it.parent }.first { it.isClickable }.performAction(Node.ACTION_CLICK))
        SystemClock.sleep(300)
    }
    private fun enter(value: String) {
        val field = await { it.isEditable && it.isEnabled }
        check(!field.isPassword)
        check(field.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        text("清空")
        SystemClock.sleep(600)
    }
    /** Guest, public catalogue only. Do not tap a track or open a video. */
    fun biliUi() {
        probe.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        click("搜索音乐")
        click("网易云音乐")
        enter("周杰伦 以父之名")
        click("B 站")
        text("在 B 站打开")
        fun openMatch() {
            val result=await { !it.isEditable && it.text?.contains("匹配资料 · ")==true }
            check(generateSequence(result) { it.parent }.first { it.isClickable }.performAction(Node.ACTION_CLICK))
            text("匹配歌曲资料")
        }
        fun dismissNotice() {
            text("无法确认投稿权限")
            check(find(probe.uiAutomation.rootInActiveWindow) {
                it.text?.toString() in setOf("选已有文件", "取消", "在 B 站打开", "试听", "下载到音乐库")
            } == null)
            click("知道了1")
            text("在 B 站打开")
        }
        openMatch()
        click("我的投稿 · 直接试听或下载")
        dismissNotice()
        openMatch()
        out.putBoolean("directOwnEntryWithoutCatalogueSelection", true)
        text("选择一首歌，为手机里的音频整理资料。")
        click("以父之名")
        text("用已有音频入库")
        text("选文件试听")
        click("从我的 B 站投稿读取")
        dismissNotice()
        out.putBoolean("guestNoticeClosesBothEntryPoints",true)
        openMatch()
        click("QQ 音乐")
        text("选择一首歌，为手机里的音频整理资料。")
        // Match the title, not the editable search term containing both artist and title.
        click("以父之名")
        text("用已有音频入库")
        click("取消")
        await { n -> n.text?.contains("QQ 音乐")==true && generateSequence(n) { it.parent }.any { it.isChecked || it.isSelected } }
        out.putBoolean("qqCatalogueCancelKeepsChoice",true)
        click("关闭")
        click("网易云音乐")
        text("歌手")
        out.putBoolean("guestBiliToCatalogueAndBack",true)
    }
    fun artistUi() {
        probe.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        click("搜索音乐")
        click("网易云音乐")
        enter("周杰伦以父之名")
        click("歌手")
        click("周杰伦")
        await { n -> n.text?.let { it.contains("曲库返回") || it.contains("全部歌曲 · ") } == true }
        out.putBoolean("catalogueLoaded",true)
        enter("以父之名")
        text("更多 · 以父之名")
        out.putBoolean("filtered",true)
        SystemClock.sleep(3500)
        click("更多 · 以父之名")
        click("在 B 站查看版本")
        text("用已有音频入库")
        text("去 B 站搜索")
        out.putBoolean("alternateOptions",true)
        click("去 B 站搜索")
        text("在 B 站打开")
        out.putBoolean("inAppFallback",true)
    }
    private fun settings() {
        probe.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        click("设置")
    }
    private fun checkWindows(secure: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        probe.waitForIdleSync()
        probe.runOnMainSync {
            val windows = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .filter { it.isShown }.mapNotNull { it.layoutParams as? android.view.WindowManager.LayoutParams }
            check(windows.isNotEmpty())
            check(windows.any { it.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 } == secure)
        }
    }
    private val manage = "更新 Cookie 或退出账号"
    fun login(token: String) {
        settings()
        click("登录网易云音乐")
        checkWindows(false)
        val board = requireNotNull(app.getSystemService(ClipboardManager::class.java))
        board.setPrimaryClip(ClipData.newPlainText("QA", "other=demo"))
        click("粘贴")
        await { it.isEditable && !it.isPassword && it.text?.contains("other=demo") == true }
        checkWindows(true)
        click("验证并登录")
        text("未找到 MUSIC_U，请复制登录后的 Cookie")
        check(!app.sources.loggedIn())
        out.putBoolean("paste",true)
        click("清空")
        text("粘贴")
        checkWindows(false)
        enter("Cookie: demo=not-saved; MUSIC_U=$token; extra=ignored")
        click("验证并登录")
        text(manage)
        check(app.sources.loggedIn())
        out.putBoolean("account",true)
        SystemClock.sleep(350)
        checkWindows(false)
        out.putBoolean("loginWindowScope",true)
        click(manage)
        enter("MUSIC_U=$token")
        click("验证并更新")
        text(manage)
        out.putBoolean("updated",true)
        click("返回")
        click("我的歌单")
        text("新建歌单")
        text("我喜欢的音乐")
        val heading = await { it.text?.contains("网易云 · 我创建的 · ") == true }
        val group = requireNotNull(heading.text).toString().lines().first { it.contains("网易云 · 我创建的 · ") }
        click(group)
        await { n -> n.text?.contains(group) == true &&
            find(probe.uiAutomation.rootInActiveWindow) { it.text?.toString()?.lines()?.contains("我喜欢的音乐") == true } == null }
        click(group)
        text("我喜欢的音乐")
        out.putBoolean("cloudLists", true)
        out.putBoolean("cloudGroups", true)
        val originalLists = app.library.shelf().playlistInfo
        if ("TN09-Test4" in originalLists) {
            click("TN09-Test4")
            click("歌单更多操作")
            click("保存到网易云")
            text("当前方向没有可交换的歌曲，已保留在本机。")
            check(find(probe.uiAutomation.rootInActiveWindow) { it.text?.toString() == "创建并保存" } == null)
            click("取消")
            click("返回")
            text("新建歌单")
            check(app.library.shelf().playlistInfo == originalLists)
            out.putBoolean("cloudLocalOnlyPreview", true)
        }
        click("我喜欢的音乐")
        checkCloudTracks()
        // Preview only. Do not import the account's playlists or open a write action.
        click("保存歌单到手机")
        text("保存")
        click("取消")
        text("保存歌单到手机")
        check(app.library.shelf().playlistInfo == originalLists)
        out.putBoolean("cloudDetail", true)
        click("返回")
        text("新建歌单")
        click("刷新歌单")
        text("我喜欢的音乐")
        text("刷新歌单")
        out.putBoolean("cloudBack", true)
        // Check a non-owner playlist and the scroll position without recording any private labels.
        fun bounds(n: Node) = android.graphics.Rect().also { n.getBoundsInScreen(it) }
        fun row(n: Node) = generateSequence(n) { it.parent }.firstOrNull { it.isClickable }
        fun isSaved(n: Node) = n.text?.contains("来自 ") == true && (row(n)?.let { bounds(it).height() } ?: 0) > 150
        // Local and cloud rows now share one list. Scroll to a fully visible saved row;
        // its exact offset depends on how many owned playlists the account has.
        var pages = 0
        while (pages < 20) {
            val list = await { it.isScrollable && bounds(it).height() > 500 }
            if (pages > 0 && find(list, ::isSaved) != null) break
            if (!list.actionList.contains(Node.AccessibilityAction.ACTION_SCROLL_FORWARD)) break
            check(list.performAction(Node.ACTION_SCROLL_FORWARD))
            SystemClock.sleep(350)
            probe.uiAutomation.waitForIdle(350, 6000)
            pages++
        }
        // Compose can merge title and subtitle into one node. A creator may own several
        // lists, so match the whole row (except for the count refreshed by opening it).
        fun identity(node: Node): List<String> = buildList {
            node.text?.toString()?.lines()?.forEach { line ->
                add(if (line.contains("来自 ")) line.substringAfter("来自 ") else line)
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { addAll(identity(it)) }
        }
        val saved = await(::isSaved)
        val original = bounds(requireNotNull(row(saved)))
        val marker = identity(requireNotNull(row(saved)))
        out.putInt("initialTop", original.top)
        check(requireNotNull(row(saved)).performAction(Node.ACTION_CLICK))
        checkCloudTracks()
        click("返回")
        text("新建歌单")
        SystemClock.sleep(600)
        val returned = await { n -> isSaved(n) && identity(requireNotNull(row(n))) == marker }
        val after = bounds(requireNotNull(row(returned)))
        out.putInt("cloudPositionDelta",after.top-original.top)
        check(kotlin.math.abs(after.top - original.top) < 8)
        out.putBoolean("cloudCollected",true)
    }
    private fun checkCloudTracks() {
        text("保存歌单到手机")
        await { node -> node.text?.toString()?.lines()?.any { line ->
            line == "播放全部" || line.startsWith("播放可用的 ") || line == "暂无可播放歌曲"
        } == true }
        await { it.contentDescription?.startsWith("更多 · ") == true }
    }
    private val localName = "TN-QA-离线歌单"
    fun restart() {
        check(app.sources.loggedIn())
        settings()
        click(manage)
        click("取消")
        click("返回")
        click("我的歌单")
        text("我喜欢的音乐")
        click("返回")
        click("设置")
        click(manage)
        out.putBoolean("restored",true)
        enter("MUSIC_U=invalid-qa-cookie")
        click("验证并更新")
        text("Cookie 已失效，请从网易云音乐重新复制")
        check(app.sources.loggedIn())
        out.putBoolean("retained",true)
        click("退出账号")
        text("粘贴 Cookie 登录")
        check(!app.sources.loggedIn())
        out.putBoolean("cleared",true)
        click("返回")
        click("我的歌单")
        text("新建歌单")
        out.putBoolean("cloudLocalDefault",true)
        check(localName !in app.library.shelf().playlists)
        click("新建歌单")
        val field = await { it.isEditable && it.isEnabled }
        check(field.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, localName)
        }))
        click("创建")
        text(localName)
        out.putBoolean("localCreated",true)
        text("登录网易云音乐")
        text("查看网易云歌单")
        check(find(probe.uiAutomation.rootInActiveWindow) { it.text?.contains("我喜欢的音乐") == true } == null)
        out.putBoolean("cloudCleared",true)
    }
    fun signedOut() {
        settings()
        text("粘贴 Cookie 登录")
        check(!app.sources.loggedIn())
        out.putBoolean("signedOut",true)
        click("返回")
        click("我的歌单")
        val shelf = app.library.shelf()
        check(shelf.playlists[localName]?.isEmpty() == true)
        val info = requireNotNull(shelf.playlistInfo[localName])
        check(info.link == null && info.pending == null)
        click(localName)
        text("这里还没有歌曲")
        click("歌单更多操作")
        click("删除本机歌单")
        text("删除「$localName」？")
        click("删除")
        text("新建歌单")
        check(localName !in app.library.shelf().playlists)
        out.putBoolean("localReopenedAndDeleted",true)
    }
}
