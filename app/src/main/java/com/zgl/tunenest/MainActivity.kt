package com.zgl.tunenest

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.activity.*
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.*

class MainActivity: ComponentActivity() {
    private val vm: NestViewModel by viewModels()
    private val showPlayer = androidx.compose.runtime.mutableStateOf(false)
    private fun route(intent: Intent) {
        if (intent.action == OPEN_PLAYER) {
            showPlayer.value = true
            intent.action = null
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }
    private val directory = registerForActivityResult(OpenDocumentTree()) { uri ->
        if (uri != null) {
            val resolver = contentResolver
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
            runCatching { resolver.takePersistableUriPermission(uri,read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                .recoverCatching { resolver.takePersistableUriPermission(uri,read) }
                .onSuccess { vm.changeRoot(uri.toString()) }
                .onFailure { vm.note("无法保留授权，请重新选择音乐文件夹") }
        }
    }
    private val attach = registerForActivityResult(OpenDocument()) { vm.finishAttach(it) }
    private val save = registerForActivityResult(CreateDocument("application/json")) { it?.let { vm.export(it) } }
    private val open = registerForActivityResult(OpenDocument()) { it?.let { vm.restore(it) } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this){ moveTaskToBack(true) }
        vm.request = { cmd -> when(cmd) {
            "folder" -> directory.launch(vm.root.takeIf(String::isNotBlank)?.let(Uri::parse))
            "audio" -> attach.launch(arrayOf("audio/*", "video/mp4", "video/quicktime", "video/x-m4v"))
            "export" -> save.launch("TuneNest.json")
            "import" -> open.launch(arrayOf("application/json","text/plain","application/octet-stream"))
            "login" -> startActivity(Intent(this,LoginActivity::class.java))
            else -> if(cmd.startsWith("https://www.bilibili.com/video/") || cmd.startsWith("https://search.bilibili.com/all?keyword=")) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(cmd))) }.onFailure { vm.note("请先安装浏览器") }
            }
        } }
        route(intent)
        setContent { NestApp(vm, showPlayer.value) { showPlayer.value = false } }
    }
    override fun onStart() { super.onStart(); vm.imports.foreground = true }
    override fun onStop() { vm.imports.foreground = false; super.onStop() }
    override fun onResume() {
        super.onResume()
        // Only the credential dialog and the separate web login window are secure.
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        vm.resume()
    }
    override fun onDestroy() { vm.request = null; super.onDestroy() }
}

class LoginActivity : Activity() {
    private lateinit var browser: WebView
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.setOnApplyWindowInsetsListener { v,i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom); i
        }
        val done = Button(this).apply { text="网易云音乐官网 · 完成并返回"; setOnClickListener { finish() } }
        browser=WebView(this).apply {
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.useWideViewPort=true
            settings.loadWithOverviewMode=true
            settings.userAgentString="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
            webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host=request.url.host ?: return true
                    return request.url.scheme!="https" || !(host=="music.163.com" || host.endsWith(".music.163.com") || host=="dl.reg.163.com" || host=="reg.163.com")
                }
            }
            loadUrl(Sources.LOGIN_URL)
        }
        layout.addView(done)
        layout.addView(browser,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(layout)
    }
    override fun onPause() { CookieManager.getInstance().flush(); super.onPause() }
    override fun onDestroy() { browser.destroy(); super.onDestroy() }
}
