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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.douyin.linkexporter.databinding.ActivityMainBinding
import com.douyin.linkexporter.databinding.DialogEditAuthorBinding
import com.douyin.linkexporter.databinding.DialogPreviewBinding
import com.douyin.linkexporter.databinding.ItemHistoryRecordBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var historyStore: HistoryStore

    // Map of aweme_id -> WorkItem for the current session (full capture of current author)
    private val collectedItems = LinkedHashMap<String, WorkItem>()
    private var currentSessionId: String = newSessionId()
    private var currentAuthorUrl: String = ""
    private var currentAuthorSecUid: String = ""
    private var currentAuthorName: String = ""
    private var currentDouyinId: String = ""
    private var currentAuthorManuallyEdited: Boolean = false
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
        historyStore = HistoryStore(this)

        setupToolbar()
        setupWebView()
        setupListeners()
        setupBackNavigation()
        updateAuthorInfoDisplay()
        updateCounts()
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

    private fun newSessionId(): String = UUID.randomUUID().toString()

    private fun currentAuthorKey(): String =
        currentAuthorSecUid.ifBlank { currentAuthorUrl.ifBlank { binding.webView.url.orEmpty() } }

    private fun getPreviousSnapshot(): ScrapeSnapshot? =
        historyStore.getPreviousForSession(currentAuthorKey(), currentSessionId)

    private fun setupToolbar() {
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_history -> {
                    showHistoryDialog()
                    true
                }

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
                CookieManager.getInstance().flush()
                view?.evaluateJavascript(CollectorScript.INJECT_HOOKS_JS, null)
                view?.evaluateJavascript(CollectorScript.SCAN_PROFILE_JS, null)
                view?.postDelayed({
                    view.evaluateJavascript(CollectorScript.SCAN_PROFILE_JS, null)
                }, 1500)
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

        binding.btnCopyAllVideo.setOnClickListener {
            copyAllLinks(WorkType.VIDEO)
        }

        binding.btnCopyAllImage.setOnClickListener {
            copyAllLinks(WorkType.IMAGE)
        }

        binding.btnCopyNewVideo.setOnClickListener {
            copyNewLinks(WorkType.VIDEO)
        }

        binding.btnCopyNewImage.setOnClickListener {
            copyNewLinks(WorkType.IMAGE)
        }

        binding.btnEditAuthor.setOnClickListener {
            val key = currentAuthorKey()
            showEditAuthorDialog(
                title = "编辑当前作者信息",
                initialName = currentAuthorName,
                initialDouyinId = currentDouyinId
            ) { newName, newDouyinId ->
                currentAuthorName = newName
                currentDouyinId = newDouyinId
                currentAuthorManuallyEdited = true
                if (key.isNotBlank()) {
                    historyStore.updateAuthorMeta(key, newName, newDouyinId)
                }
                updateAuthorInfoDisplay()
                toast("已更新作者信息")
            }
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

    private fun copyToClipboard(label: String, links: List<String>) {
        val text = TxtExporter.formatPureLinks(links)
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun copyAllLinks(type: WorkType) {
        val list = if (type == WorkType.VIDEO) getVideoLinks() else getImageLinks()
        val label = if (type == WorkType.VIDEO) "视频链接" else "图文链接"
        if (list.isEmpty()) {
            toast("暂无可复制的$label")
            return
        }
        copyToClipboard("抖音本次全部$label", list)
        toast("已复制本次全部 ${list.size} 条$label（空格分隔）")
    }

    private fun copyNewLinks(type: WorkType) {
        val prev = getPreviousSnapshot()
        val allList = if (type == WorkType.VIDEO) getVideoLinks() else getImageLinks()
        val newList = if (type == WorkType.VIDEO) getNewVideoLinks() else getNewImageLinks()
        val label = if (type == WorkType.VIDEO) "视频链接" else "图文链接"

        if (newList.isEmpty()) {
            if (prev != null && allList.isNotEmpty()) {
                toast("本次相较于上一次没有新增$label")
            } else {
                toast("暂无可复制的新增$label")
            }
            return
        }

        copyToClipboard("抖音新增$label", newList)
        if (prev == null) {
            toast("暂无上次记录，已复制本次全部 ${newList.size} 条$label（空格分隔）")
        } else {
            toast("已复制较上次新增的 ${newList.size} 条$label（空格分隔）")
        }
    }

    private fun openAuthorPage() {
        val raw = binding.urlEditText.text?.toString().orEmpty()
        val extracted = UrlParser.extractFirstUrl(raw)
        if (extracted == null) {
            toast("未检测到有效链接，请粘贴抖音作者主页链接")
            return
        }

        clearResults()
        currentAuthorName = UrlParser.extractAuthorNameHint(raw)
        currentDouyinId = UrlParser.extractDouyinIdHint(raw)
        currentAuthorManuallyEdited = false
        updateAuthorInfoDisplay()
        updateStatus("正在解析主页链接...")

        lifecycleScope.launch {
            val resolved = UrlParser.resolveHomepageUrl(extracted)
            currentAuthorUrl = resolved
            binding.webView.loadUrl(resolved)
            updateStatus("正在打开：$resolved")
        }
    }

    private fun startCollecting() {
        isCollecting = true
        binding.btnToggleCollect.text = getString(R.string.btn_stop_collect)
        binding.webView.evaluateJavascript(CollectorScript.INJECT_HOOKS_JS, null)
        binding.webView.evaluateJavascript(CollectorScript.START_SCROLL_JS, null)
        updateStatus("正在自动滚动抓取当前作者全部作品...")
    }

    private fun stopCollecting() {
        isCollecting = false
        binding.btnToggleCollect.text = getString(R.string.btn_start_collect)
        binding.webView.evaluateJavascript(CollectorScript.STOP_SCROLL_JS, null)
        persistCurrentSession()
    }

    private fun clearResults() {
        stopCollecting()
        collectedItems.clear()
        currentSessionId = newSessionId()
        binding.webView.evaluateJavascript(CollectorScript.RESET_JS, null)
        updateCounts()
        val prev = getPreviousSnapshot()
        if (prev != null) {
            updateStatus("已重置本次结果（将与上次记录对比新增）")
        } else {
            updateStatus("已清空当前结果")
        }
    }

    private fun persistCurrentSession() {
        if (collectedItems.isNotEmpty()) {
            historyStore.saveSessionItems(
                authorKey = currentAuthorSecUid,
                authorUrl = currentAuthorUrl.ifBlank { binding.webView.url.orEmpty() },
                authorName = currentAuthorName,
                douyinId = currentDouyinId,
                sessionId = currentSessionId,
                items = collectedItems.values
            )
            if (currentAuthorManuallyEdited) {
                val key = currentAuthorKey()
                if (key.isNotBlank()) {
                    historyStore.updateAuthorMeta(key, currentAuthorName, currentDouyinId)
                }
            }
        }
    }

    private fun updateAuthorInfoDisplay() {
        val namePart = currentAuthorName.ifBlank { "未识别" }
        val idPart = if (currentDouyinId.isNotBlank()) " · 抖音号：$currentDouyinId" else " · 抖音号未填"
        binding.tvAuthorInfo.text = "作者：$namePart$idPart"
    }

    private fun showEditAuthorDialog(
        title: String,
        initialName: String,
        initialDouyinId: String,
        onSave: (String, String) -> Unit
    ) {
        val dialogBinding = DialogEditAuthorBinding.inflate(LayoutInflater.from(this))
        dialogBinding.etAuthorName.setText(initialName)
        dialogBinding.etDouyinId.setText(initialDouyinId)

        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(dialogBinding.root)
            .setPositiveButton("保存") { _, _ ->
                val newName = dialogBinding.etAuthorName.text?.toString().orEmpty().trim()
                val newDouyinId = dialogBinding.etDouyinId.text?.toString().orEmpty().trim()
                onSave(newName, newDouyinId)
            }
            .setNegativeButton("取消", null)
            .show()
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

    private fun getNewVideoLinks(): List<String> {
        val prevSet = getPreviousSnapshot()?.videoLinks?.toSet().orEmpty()
        return getVideoLinks().filterNot { it in prevSet }
    }

    private fun getNewImageLinks(): List<String> {
        val prevSet = getPreviousSnapshot()?.imageLinks?.toSet().orEmpty()
        return getImageLinks().filterNot { it in prevSet }
    }

    private fun updateCounts() {
        val videoLinks = getVideoLinks()
        val imageLinks = getImageLinks()
        val prev = getPreviousSnapshot()
        val newVideoCount = getNewVideoLinks().size
        val newImageCount = getNewImageLinks().size

        if (prev != null) {
            binding.tvVideoCount.text = "视频: ${videoLinks.size} (+$newVideoCount)"
            binding.tvImageCount.text = "图文: ${imageLinks.size} (+$newImageCount)"
            binding.btnCopyNewVideo.text = "新增视频 (+$newVideoCount)"
            binding.btnCopyNewImage.text = "新增图文 (+$newImageCount)"
        } else {
            binding.tvVideoCount.text = "视频: ${videoLinks.size}"
            binding.tvImageCount.text = "图文: ${imageLinks.size}"
            binding.btnCopyNewVideo.text = "新增视频 (${newVideoCount})"
            binding.btnCopyNewImage.text = "新增图文 (${newImageCount})"
        }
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
        val newVideoLinks = getNewVideoLinks()
        val newImageLinks = getNewImageLinks()

        if (videoLinks.isEmpty() && imageLinks.isEmpty()) {
            toast("暂无已抓取的链接")
            return
        }

        val tabs = listOf(
            Triple("全部视频 (${videoLinks.size})", "视频作品.txt", videoLinks),
            Triple("全部图文 (${imageLinks.size})", "图文作品.txt", imageLinks),
            Triple("新增视频 (${newVideoLinks.size})", "新增视频作品.txt", newVideoLinks),
            Triple("新增图文 (${newImageLinks.size})", "新增图文作品.txt", newImageLinks)
        )

        val dialogBinding = DialogPreviewBinding.inflate(LayoutInflater.from(this))
        dialogBinding.tabLayout.tabMode = TabLayout.MODE_SCROLLABLE
        tabs.forEach { (title, _, _) ->
            dialogBinding.tabLayout.addTab(dialogBinding.tabLayout.newTab().setText(title))
        }

        fun renderTab(position: Int) {
            val list = tabs.getOrNull(position)?.third.orEmpty()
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
            val pos = dialogBinding.tabLayout.selectedTabPosition
            val (title, _, list) = tabs.getOrNull(pos) ?: return@setOnClickListener
            if (list.isEmpty()) {
                toast("该分类暂无链接")
                return@setOnClickListener
            }
            copyToClipboard(title, list)
            toast("已复制 ${list.size} 条链接（空格分隔）")
        }

        dialogBinding.btnShareTab.setOnClickListener {
            val pos = dialogBinding.tabLayout.selectedTabPosition
            val (_, fileName, list) = tabs.getOrNull(pos) ?: return@setOnClickListener
            if (list.isEmpty()) {
                toast("该分类暂无链接")
                return@setOnClickListener
            }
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

    private fun showHistoryDialog() {
        val records = historyStore.getRecords()
        if (records.isEmpty()) {
            toast("暂无历史记录")
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val scrollView = ScrollView(this).apply { addView(container) }
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("历史记录（共 ${records.size} 位作者，保留最近2次）")
            .setView(scrollView)
            .setPositiveButton("关闭", null)
            .setNeutralButton("清空全部历史") { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("确认清空历史？")
                    .setMessage("清空后所有作者的本次与上一次历史记录都会被清除。")
                    .setPositiveButton("清空") { _, _ ->
                        historyStore.clearAll()
                        updateCounts()
                        toast("已清空全部历史记录")
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .create()

        records.forEach { record ->
            val itemBinding = ItemHistoryRecordBinding.inflate(LayoutInflater.from(this), container, false)
            var currentRec = record
            fun bindMeta() {
                itemBinding.tvHistoryTitle.text = currentRec.label
                itemBinding.tvHistoryDouyinId.text = if (currentRec.douyinId.isNotBlank()) {
                    "抖音号：${currentRec.douyinId}"
                } else {
                    "抖音号：未填写（点右侧“编辑”添加）"
                }
            }
            bindMeta()

            itemBinding.btnHistoryEdit.setOnClickListener {
                showEditAuthorDialog(
                    title = "编辑作者信息",
                    initialName = currentRec.label,
                    initialDouyinId = currentRec.douyinId
                ) { newName, newDouyinId ->
                    historyStore.updateAuthorMeta(currentRec.key, newName, newDouyinId)
                    currentRec = currentRec.copy(
                        label = newName.ifBlank { currentRec.label },
                        douyinId = newDouyinId,
                        isCustomLabel = true
                    )
                    bindMeta()
                    if (currentRec.key == currentAuthorKey()) {
                        currentAuthorName = currentRec.label
                        currentDouyinId = currentRec.douyinId
                        currentAuthorManuallyEdited = true
                        updateAuthorInfoDisplay()
                    }
                    toast("已保存作者名称与抖音号")
                }
            }

            val latestTime = if (record.latest.updatedAt > 0) sdf.format(Date(record.latest.updatedAt)) else ""
            val latestLine = "本次：视频 ${record.latest.videoLinks.size} · 图文 ${record.latest.imageLinks.size}（$latestTime）"
            val prevLine = if (record.previous != null) {
                val prevTime = if (record.previous.updatedAt > 0) sdf.format(Date(record.previous.updatedAt)) else ""
                "上次：视频 ${record.previous.videoLinks.size} · 图文 ${record.previous.imageLinks.size}（$prevTime）"
            } else {
                "上次：暂无记录（首次抓取）"
            }
            itemBinding.tvHistoryMeta.text = "$latestLine\n$prevLine"

            val newVideos = record.newVideoLinks()
            val newImages = record.newImageLinks()
            itemBinding.tvHistoryDiffMeta.text = if (record.previous != null) {
                "较上次新增：视频 +${newVideos.size} · 图文 +${newImages.size}"
            } else {
                "首次抓取（下次再抓将自动对比新增）"
            }

            itemBinding.btnHistoryCopyNewVideo.text =
                if (record.previous != null) "新增视频 (+${newVideos.size})" else "新增视频 (${newVideos.size})"
            itemBinding.btnHistoryCopyNewImage.text =
                if (record.previous != null) "新增图文 (+${newImages.size})" else "新增图文 (${newImages.size})"

            itemBinding.btnHistoryCopyAllVideo.setOnClickListener {
                if (record.latest.videoLinks.isEmpty()) {
                    toast("该记录本次无视频链接")
                    return@setOnClickListener
                }
                copyToClipboard("历史本次全部视频链接", record.latest.videoLinks)
                toast("已复制本次全部 ${record.latest.videoLinks.size} 条视频链接（空格分隔）")
            }

            itemBinding.btnHistoryCopyAllImage.setOnClickListener {
                if (record.latest.imageLinks.isEmpty()) {
                    toast("该记录本次无图文链接")
                    return@setOnClickListener
                }
                copyToClipboard("历史本次全部图文链接", record.latest.imageLinks)
                toast("已复制本次全部 ${record.latest.imageLinks.size} 条图文链接（空格分隔）")
            }

            itemBinding.btnHistoryCopyNewVideo.setOnClickListener {
                if (newVideos.isEmpty()) {
                    toast("本次相较于上一次没有新增视频链接")
                    return@setOnClickListener
                }
                copyToClipboard("历史新增视频链接", newVideos)
                if (record.previous == null) {
                    toast("暂无上次记录，已复制本次全部 ${newVideos.size} 条视频链接")
                } else {
                    toast("已复制较上次新增的 ${newVideos.size} 条视频链接（空格分隔）")
                }
            }

            itemBinding.btnHistoryCopyNewImage.setOnClickListener {
                if (newImages.isEmpty()) {
                    toast("本次相较于上一次没有新增图文链接")
                    return@setOnClickListener
                }
                copyToClipboard("历史新增图文链接", newImages)
                if (record.previous == null) {
                    toast("暂无上次记录，已复制本次全部 ${newImages.size} 条图文链接")
                } else {
                    toast("已复制较上次新增的 ${newImages.size} 条图文链接（空格分隔）")
                }
            }

            itemBinding.btnHistoryDelete.setOnClickListener {
                historyStore.deleteRecord(record.key)
                container.removeView(itemBinding.root)
                updateCounts()
                toast("已删除该条历史记录")
                if (container.childCount == 0) {
                    dialog.dismiss()
                }
            }

            container.addView(itemBinding.root)
        }

        dialog.show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        stopCollecting()
        binding.webView.destroy()
        super.onDestroy()
    }

    inner class DouyinJsBridge {
        @JavascriptInterface
        fun onAuthorChanged(secUid: String) {
            runOnUiThread {
                if (secUid.isNotBlank() && secUid != currentAuthorSecUid) {
                    persistCurrentSession()
                    currentAuthorSecUid = secUid
                    collectedItems.clear()
                    currentSessionId = newSessionId()

                    val existing = historyStore.getRecord(secUid)
                    if (existing != null) {
                        if (existing.isCustomLabel || (currentAuthorName.isBlank() && existing.label != "未命名作者")) {
                            currentAuthorName = existing.label
                            currentAuthorManuallyEdited = existing.isCustomLabel
                        }
                        if (existing.douyinId.isNotBlank()) {
                            currentDouyinId = existing.douyinId
                        }
                    } else {
                        currentAuthorManuallyEdited = false
                    }

                    updateAuthorInfoDisplay()
                    updateCounts()
                    val prev = getPreviousSnapshot()
                    if (prev != null) {
                        updateStatus("已检测到上次抓取记录，本次抓取将自动对比新增")
                    } else {
                        updateStatus("已切换到当前作者主页，旧结果已保存并重置")
                    }
                }
            }
        }

        @JavascriptInterface
        fun onAuthorProfile(secUid: String, nickname: String, douyinId: String) {
            runOnUiThread {
                val cleanName = nickname.trim()
                val cleanId = douyinId.trim()
                var changed = false

                if (!currentAuthorManuallyEdited && cleanName.isNotBlank() && cleanName != currentAuthorName) {
                    currentAuthorName = cleanName
                    changed = true
                }
                if (cleanId.isNotBlank() && currentDouyinId.isBlank()) {
                    currentDouyinId = cleanId
                    changed = true
                }

                val key = secUid.ifBlank { currentAuthorKey() }
                if (key.isNotBlank() && (cleanName.isNotBlank() || cleanId.isNotBlank())) {
                    historyStore.updateAutoDetectedMeta(key, cleanName, cleanId)
                }

                if (changed) {
                    updateAuthorInfoDisplay()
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
                        persistCurrentSession()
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
                persistCurrentSession()
                updateCounts()
                val prev = getPreviousSnapshot()
                val fullReason = if (prev != null) {
                    val nv = getNewVideoLinks().size
                    val ni = getNewImageLinks().size
                    "$reason（较上次新增 视频+$nv / 图文+$ni）"
                } else {
                    reason
                }
                updateStatus(fullReason)
                toast(fullReason)
            }
        }
    }
}
