package com.douyin.linkexporter

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.douyin.linkexporter.databinding.ActivityMainBinding
import com.douyin.linkexporter.databinding.DialogPreviewBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.LinkedHashMap

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Map of aweme_id -> WorkItem, preserving discovery order
    private val collectedItems = LinkedHashMap<String, WorkItem>()
    private var isCollecting = false
    private var useDesktopUa = true

    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupWebView()
        setupListeners()
        setupBackNavigation()
        handleIncomingShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (sharedText.isNotBlank()) {
                binding.urlEditText.setText(sharedText)
                openAuthorPage()
            }
        }
    }

    private var currentAuthorSecUid: String = ""

    private fun setupToolbar() {
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_preview -> {
                    showPreviewDialog()
                    true
                }

                R.id.action_export_txt -> {
                    exportToTxt()
                    true
                }

                R.id.action_scan_now -> {
                    binding.webView.evaluateJavascript(CollectorScript.SCAN_DOM_JS, null)
                    updateStatus("已扫描当前作者作品列表")
                    true
                }

                R.id.action_toggle_ua -> {
                    useDesktopUa = !useDesktopUa
                    binding.webView.settings.userAgentString =
                        if (useDesktopUa) desktopUserAgent else mobileUserAgent
                    val label = if (useDesktopUa) "桌面版 UA" else "手机版 UA"
                    toast("已切换为 $label，正在刷新页面")
                    if (!binding.webView.url.isNullOrBlank()) {
                        binding.webView.reload()
                    }
                    true
                }

                R.id.action_clear -> {
                    clearResults()
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(binding.webView, true)

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = desktopUserAgent
        }

        binding.webView.addJavascriptInterface(DouyinJsBridge(), "DouyinBridge")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    binding.progressBar.visibility = View.VISIBLE
                    binding.progressBar.progress = newProgress
                } else {
                    binding.progressBar.visibility = View.GONE
                }
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // Inject early so fetch/XHR hooks catch the first aweme/post response
                view?.evaluateJavascript(CollectorScript.INJECT_HOOKS_JS, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(CollectorScript.INJECT_HOOKS_JS, null)
                if (!url.isNullOrBlank() && url != "about:blank") {
                    updateStatus("页面已加载，如需登录/验证请先操作，然后点“开始抓取”")
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.isBlank()) {
                toast("剪贴板为空")
            } else {
                binding.urlEditText.setText(text)
                binding.urlEditText.setSelection(text.length)
            }
        }

        binding.btnOpen.setOnClickListener {
            openAuthorPage()
        }

        binding.urlEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                openAuthorPage()
                true
            } else {
                false
            }
        }

        binding.btnToggleCollect.setOnClickListener {
            if (binding.webView.url.isNullOrBlank() || binding.webView.url == "about:blank") {
                toast("请先打开抖音作者主页")
                return@setOnClickListener
            }
            if (isCollecting) {
                stopCollecting()
            } else {
                startCollecting()
            }
        }

        binding.btnCopyVideo.setOnClickListener {
            copyLinks(WorkType.VIDEO)
        }

        binding.btnCopyImage.setOnClickListener {
            copyLinks(WorkType.IMAGE)
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun copyLinks(type: WorkType) {
        val list = if (type == WorkType.VIDEO) getVideoLinks() else getImageLinks()
        val label = if (type == WorkType.VIDEO) "视频链接" else "图文链接"
        if (list.isEmpty()) {
            toast("暂无可复制的$label")
            return
        }
        val text = TxtExporter.formatPureLinks(list)
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("抖音$label", text))
        toast("已复制 ${list.size} 条$label（空格分隔）")
    }

    private fun openAuthorPage() {
        val raw = binding.urlEditText.text?.toString().orEmpty()
        val extracted = UrlParser.extractFirstUrl(raw)
        if (extracted == null) {
            toast("未检测到有效链接，请粘贴抖音作者主页链接")
            return
        }

        clearResults()
        updateStatus("正在解析主页链接...")

        lifecycleScope.launch {
            val resolved = UrlParser.resolveHomepageUrl(extracted)
            binding.webView.loadUrl(resolved)
            updateStatus("正在打开：$resolved")
        }
    }

    private fun startCollecting() {
        isCollecting = true
        binding.btnToggleCollect.text = getString(R.string.btn_stop_collect)
        binding.webView.evaluateJavascript(CollectorScript.INJECT_HOOKS_JS, null)
        binding.webView.evaluateJavascript(CollectorScript.START_SCROLL_JS, null)
        updateStatus("正在自动滚动抓取作品...")
    }

    private fun stopCollecting() {
        isCollecting = false
        binding.btnToggleCollect.text = getString(R.string.btn_start_collect)
        binding.webView.evaluateJavascript(CollectorScript.STOP_SCROLL_JS, null)
    }

    private fun clearResults() {
        stopCollecting()
        collectedItems.clear()
        binding.webView.evaluateJavascript(CollectorScript.RESET_JS, null)
        updateCounts()
        updateStatus("已清空结果")
    }

    private fun getVideoLinks(): List<String> =
        collectedItems.values
            .filter { it.type == WorkType.VIDEO }
            .map { it.shareUrl }
            .distinct()

    private fun getImageLinks(): List<String> =
        collectedItems.values
            .filter { it.type == WorkType.IMAGE }
            .map { it.shareUrl }
            .distinct()

    private fun updateCounts() {
        val videoCount = collectedItems.values.count { it.type == WorkType.VIDEO }
        val imageCount = collectedItems.values.count { it.type == WorkType.IMAGE }
        binding.tvVideoCount.text = "视频: $videoCount"
        binding.tvImageCount.text = "图文: $imageCount"
    }

    private fun updateStatus(msg: String) {
        binding.tvStatus.text = msg
    }

    private fun exportToTxt() {
        val videoLinks = getVideoLinks()
        val imageLinks = getImageLinks()

        if (videoLinks.isEmpty() && imageLinks.isEmpty()) {
            toast("还没有抓到任何作品链接")
            return
        }

        try {
            val exported = TxtExporter.exportClassified(this, videoLinks, imageLinks)
            val summary = buildString {
                exported.forEachIndexed { index, info ->
                    if (index > 0) append("\n\n")
                    append("${info.displayName}（${info.count} 条）\n路径：${info.locationLabel}")
                }
                if (videoLinks.isEmpty()) {
                    append("\n\n提示：暂无视频作品，未生成视频 TXT。")
                }
                if (imageLinks.isEmpty()) {
                    append("\n\n提示：暂无图文作品，未生成图文 TXT。")
                }
            }

            MaterialAlertDialogBuilder(this)
                .setTitle("导出成功")
                .setMessage(summary)
                .setPositiveButton("确定", null)
                .setNeutralButton("查看链接") { _, _ -> showPreviewDialog() }
                .show()
        } catch (e: Exception) {
            toast("导出失败：${e.message}")
        }
    }

    private fun showPreviewDialog() {
        val videoLinks = getVideoLinks()
        val imageLinks = getImageLinks()

        if (videoLinks.isEmpty() && imageLinks.isEmpty()) {
            toast("暂无已抓取的链接")
            return
        }

        val dialogBinding = DialogPreviewBinding.inflate(LayoutInflater.from(this))
        dialogBinding.tabLayout.addTab(dialogBinding.tabLayout.newTab().setText("视频 (${videoLinks.size})"))
        dialogBinding.tabLayout.addTab(dialogBinding.tabLayout.newTab().setText("图文 (${imageLinks.size})"))

        fun renderTab(position: Int) {
            val list = if (position == 0) videoLinks else imageLinks
            dialogBinding.tvLinksPreview.text =
                if (list.isEmpty()) "（该分类暂无链接）" else TxtExporter.formatPureLinks(list)
        }

        renderTab(0)
        dialogBinding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = renderTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        dialogBinding.btnCopyTab.setOnClickListener {
            val isVideo = dialogBinding.tabLayout.selectedTabPosition == 0
            val list = if (isVideo) videoLinks else imageLinks
            if (list.isEmpty()) {
                toast("该分类暂无链接")
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val label = if (isVideo) "抖音视频链接" else "抖音图文链接"
            clipboard.setPrimaryClip(ClipData.newPlainText(label, TxtExporter.formatPureLinks(list)))
            toast("已复制 ${list.size} 条$label")
        }

        dialogBinding.btnShareTab.setOnClickListener {
            val isVideo = dialogBinding.tabLayout.selectedTabPosition == 0
            val list = if (isVideo) videoLinks else imageLinks
            if (list.isEmpty()) {
                toast("该分类暂无链接")
                return@setOnClickListener
            }
            val fileName = if (isVideo) "视频作品.txt" else "图文作品.txt"
            val uri = TxtExporter.createShareFile(this, fileName, list)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "分享 $fileName"))
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("已抓取链接（空格分隔）")
            .setView(dialogBinding.root)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        stopCollecting()
        binding.webView.destroy()
        super.onDestroy()
    }

    inner class DouyinJsBridge {
        @JavascriptInterface
        fun onAuthorChanged(secUid: String) {
            runOnUiThread {
                if (secUid.isNotBlank() && secUid != currentAuthorSecUid) {
                    currentAuthorSecUid = secUid
                    collectedItems.clear()
                    updateCounts()
                    updateStatus("已切换到当前作者主页，旧结果已自动清空")
                }
            }
        }

        @JavascriptInterface
        fun onItemsFound(jsonArrayString: String) {
            runOnUiThread {
                try {
                    val array = JSONArray(jsonArrayString)
                    var changed = false
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        if (id.isEmpty()) continue
                        val typeStr = obj.optString("type").trim()
                        val type = if (typeStr == "image") WorkType.IMAGE else WorkType.VIDEO
                        val url = UrlParser.cleanShareUrl(obj.optString("url"), id, type)

                        val existing = collectedItems[id]
                        if (existing == null || (existing.type == WorkType.VIDEO && type == WorkType.IMAGE)) {
                            collectedItems[id] = WorkItem(id = id, type = type, shareUrl = url)
                            changed = true
                        }
                    }
                    if (changed) {
                        updateCounts()
                    }
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun onStatusUpdate(message: String) {
            runOnUiThread {
                updateStatus(message)
            }
        }

        @JavascriptInterface
        fun onCollectionFinished(reason: String) {
            runOnUiThread {
                isCollecting = false
                binding.btnToggleCollect.text = getString(R.string.btn_start_collect)
                updateCounts()
                updateStatus(reason)
                toast(reason)
            }
        }
    }
}
