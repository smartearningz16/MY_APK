package arafat.lite

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var etMasterPassword: EditText
    private lateinit var btnStartAll: Button
    private lateinit var btnExt: Button
    private lateinit var btnCopyAll: Button
    private lateinit var btnClearAll: Button
    private lateinit var hiddenExtBgHost: FrameLayout
    private lateinit var gridRow1: LinearLayout
    private lateinit var gridRow2: LinearLayout

    private lateinit var lensAssistant: PerTabGoogleLensAssistant
    private val tabs = mutableListOf<MiniTab>()
    private var zoomedTabIndex: Int = -1
    private var isMasterRunning: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val masterPrefs by lazy {
        getSharedPreferences("arafat_lite_master_prefs", Context.MODE_PRIVATE)
    }

    private class MiniTab(
        val index: Int,
        val tabId: String,
        val slotView: LinearLayout,
        val container: FrameLayout,
        val tvStatus: TextView,
        val btnReload: TextView,
        val btnZoom: TextView,
        val webView: WebView,
        val executor: ExecutorService
    )

    private val extPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) {
                WebViewExtensionManager.importExtensions(this, uris, hiddenExtBgHost) { imported, failed ->
                    updateExtBadge()
                    val msg = if (failed == 0) "Imported $imported extension(s)" else "Imported $imported, failed $failed"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    tabs.forEach { t ->
                        WebViewExtensionManager.registerTabExtensionScripts(this, t.tabId, t.webView, t.webView.url ?: "https://meta.ai/")
                        t.webView.reload()
                    }
                }
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback == null) return@registerForActivityResult

            if (result.resultCode == RESULT_OK) {
                val data = result.data
                val uris: Array<Uri>? = when {
                    data == null -> null
                    data.clipData != null -> {
                        val clip = data.clipData!!
                        Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                    }
                    data.data != null -> arrayOf(data.data!!)
                    else -> null
                }
                callback.onReceiveValue(uris)
            } else {
                callback.onReceiveValue(null)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etMasterPassword = findViewById(R.id.etMasterPassword)
        btnStartAll = findViewById(R.id.btnStartAll)
        btnExt = findViewById(R.id.btnExt)
        btnCopyAll = findViewById(R.id.btnCopyAll)
        btnClearAll = findViewById(R.id.btnClearAll)
        hiddenExtBgHost = findViewById(R.id.hiddenExtBgHost)
        gridRow1 = findViewById(R.id.gridRow1)
        gridRow2 = findViewById(R.id.gridRow2)

        etMasterPassword.setText(masterPrefs.getString("master_pw", "") ?: "")
        etMasterPassword.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                masterPrefs.edit().putString("master_pw", s?.toString() ?: "").apply()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        WebViewExtensionManager.syncBackgroundEngines(this, hiddenExtBgHost)
        updateExtBadge()
        updateCopyBadge()

        lensAssistant = PerTabGoogleLensAssistant(this)

        val slotIds = intArrayOf(R.id.tabSlot1, R.id.tabSlot2, R.id.tabSlot3, R.id.tabSlot4)
        val containerIds = intArrayOf(R.id.tabContainer1, R.id.tabContainer2, R.id.tabContainer3, R.id.tabContainer4)
        val statusIds = intArrayOf(R.id.tvStatus1, R.id.tvStatus2, R.id.tvStatus3, R.id.tvStatus4)
        val reloadIds = intArrayOf(R.id.btnReload1, R.id.btnReload2, R.id.btnReload3, R.id.btnReload4)
        val zoomIds = intArrayOf(R.id.btnZoom1, R.id.btnZoom2, R.id.btnZoom3, R.id.btnZoom4)

        for (i in 0 until 4) {
            val tabIndex = i + 1
            val tabId = "tab_$tabIndex"
            val slot = findViewById<LinearLayout>(slotIds[i])
            val container = findViewById<FrameLayout>(containerIds[i])
            val tvStatus = findViewById<TextView>(statusIds[i])
            val btnRel = findViewById<TextView>(reloadIds[i])
            val btnZoom = findViewById<TextView>(zoomIds[i])

            val wv = createTabWebView(tabIndex, tabId, tvStatus)
            val miniTab = MiniTab(
                index = tabIndex,
                tabId = tabId,
                slotView = slot,
                container = container,
                tvStatus = tvStatus,
                btnReload = btnRel,
                btnZoom = btnZoom,
                webView = wv,
                executor = Executors.newSingleThreadExecutor()
            )
            tabs.add(miniTab)

            container.clipChildren = true
            container.clipToPadding = true
            container.addView(
                wv,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
                    applyMiniTabScale(miniTab, newW, newH)
                }
            }

            WebViewExtensionManager.registerTabExtensionScripts(this, tabId, wv, "https://meta.ai/")
            lensAssistant.attachTab(wv, container) { imageUrl ->
                if (imageUrl.isNotBlank()) wv.loadUrl(imageUrl)
            }

            btnRel.setOnClickListener { wv.reload() }
            btnZoom.setOnClickListener { toggleZoomTab(i) }

            wv.loadUrl("https://meta.ai/")
        }

        btnStartAll.setOnClickListener {
            if (!isMasterRunning) {
                val pw = etMasterPassword.text.toString().trim()
                if (pw.length < 6) {
                    Toast.makeText(this, "কমপক্ষে ৬ অক্ষরের পাসওয়ার্ড দিন!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                masterPrefs.edit().putString("master_pw", pw).apply()
                startAllFourTabs()
            } else {
                stopAllFourTabs()
            }
        }

        btnExt.setOnClickListener {
            WebViewExtensionManager.showExtensionManagerDialog(
                activity = this,
                bgHost = hiddenExtBgHost,
                onRequestUpload = { extPickerLauncher.launch(arrayOf("*/*")) },
                onStateChanged = {
                    updateExtBadge()
                    tabs.forEach { t ->
                        WebViewExtensionManager.registerTabExtensionScripts(
                            this,
                            t.tabId,
                            t.webView,
                            t.webView.url ?: "https://meta.ai/"
                        )
                    }
                }
            )
        }

        btnCopyAll.setOnClickListener {
            val list = getMasterBatchList()
            if (list.length() == 0) {
                Toast.makeText(this, "এখনো কোনো অ্যাকাউন্ট তৈরি হয়নি", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val sb = StringBuilder()
            for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                if (i > 0) sb.append("\n")
                sb.append(o.optString("number")).append("\t")
                    .append(o.optString("password")).append("\t")
                    .append(o.optString("secretKey"))
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MetaAccounts", sb.toString()))
            Toast.makeText(this, "Copied ${list.length()} account(s)!", Toast.LENGTH_SHORT).show()
        }

        btnClearAll.setOnClickListener {
            stopAllFourTabs()
            tabs.forEach { t ->
                lensAssistant.closeInlineLens(t.webView)
                clearTabDataNative(t.index, t.webView)
                t.tvStatus.text = "T${t.index}: Cleared"
                t.webView.loadUrl("https://meta.ai/")
            }
            Toast.makeText(this, "All 4 Tabs Cleared", Toast.LENGTH_SHORT).show()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (lensAssistant.handleBackPressed()) return
                if (zoomedTabIndex >= 0) {
                    toggleZoomTab(zoomedTabIndex)
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    private fun startAllFourTabs() {
        isMasterRunning = true
        btnStartAll.text = "⏹ Stop"
        btnStartAll.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#EF4444"))

        tabs.forEach { t ->
            t.tvStatus.text = "T${t.index}: Starting..."
            val tabPrefs = getSharedPreferences("arafat_lite_meta_prefs_tab_${t.index}", Context.MODE_PRIVATE)
            val startState = JSONObject().apply {
                put("running", true)
                put("stepDone", "Started...")
            }.toString()
            tabPrefs.edit().putString("__META_AUTO_STATE_V16__", startState).apply()

            t.webView.evaluateJavascript("if(window.__META_MASTER_START__) window.__META_MASTER_START__();", null)
            t.webView.loadUrl("https://meta.ai/")
        }
    }

    private fun stopAllFourTabs() {
        isMasterRunning = false
        btnStartAll.text = "▶ Start"
        btnStartAll.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#2563EB"))

        tabs.forEach { t ->
            val tabPrefs = getSharedPreferences("arafat_lite_meta_prefs_tab_${t.index}", Context.MODE_PRIVATE)
            val raw = tabPrefs.getString("__META_AUTO_STATE_V16__", "{}") ?: "{}"
            val st = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
            st.put("running", false)
            st.put("stepDone", "Stopped")
            tabPrefs.edit().putString("__META_AUTO_STATE_V16__", st.toString()).apply()

            t.tvStatus.text = "T${t.index}: Stopped"
            t.webView.evaluateJavascript("if(window.__META_MASTER_STOP__) window.__META_MASTER_STOP__();", null)
        }
    }

    private fun toggleZoomTab(tabArrayIdx: Int) {
        if (zoomedTabIndex == tabArrayIdx) {
            zoomedTabIndex = -1
            gridRow1.visibility = View.VISIBLE
            gridRow2.visibility = View.VISIBLE
            tabs.forEach {
                it.slotView.visibility = View.VISIBLE
                it.btnZoom.text = "⤢"
            }
        } else {
            zoomedTabIndex = tabArrayIdx
            gridRow1.visibility = if (tabArrayIdx < 2) View.VISIBLE else View.GONE
            gridRow2.visibility = if (tabArrayIdx >= 2) View.VISIBLE else View.GONE
            tabs.forEachIndexed { idx, tab ->
                tab.slotView.visibility = if (idx == tabArrayIdx) View.VISIBLE else View.GONE
                tab.btnZoom.text = if (idx == tabArrayIdx) "⤡" else "⤢"
            }
        }
    }

    private fun applyMiniTabScale(tab: MiniTab, hostW: Int, hostH: Int) {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val virtualW = (360f * density).roundToInt()
        val threshold = (310f * density).roundToInt()

        if (hostW < threshold) {
            val scale = hostW.toFloat() / virtualW.toFloat()
            val virtualH = max(hostH, (hostH / scale).roundToInt())
            val lp = tab.webView.layoutParams
            if (lp.width != virtualW || lp.height != virtualH) {
                tab.webView.layoutParams = FrameLayout.LayoutParams(virtualW, virtualH)
            }
            tab.webView.pivotX = 0f
            tab.webView.pivotY = 0f
            tab.webView.scaleX = scale
            tab.webView.scaleY = scale
        } else {
            val lp = tab.webView.layoutParams
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                tab.webView.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            tab.webView.scaleX = 1f
            tab.webView.scaleY = 1f
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTabWebView(tabIndex: Int, tabId: String, tvStatus: TextView): WebView {
        val wv = WebView(this)
        tryAttachIsolatedWebViewProfile(wv, "arafat_tab_profile_$tabIndex")

        val settings = wv.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.userAgentString = MOBILE_CHROME_UA

        val cm = getCookieManagerForTab(wv)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        wv.addJavascriptInterface(TabAndroidBridge(tabIndex, wv, tvStatus), "AndroidBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString()
                val intercepted = WebViewExtensionManager.interceptExtensionAssetRequest(this@MainActivity, url)
                if (intercepted != null) return intercepted
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://"))
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrEmpty() && view != null) {
                    WebViewExtensionManager.updateTabUrl(tabId, url)
                    WebViewExtensionManager.injectFallbackOnPageFinished(this@MainActivity, tabId, view, url)
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrEmpty()) {
                    WebViewExtensionManager.updateTabUrl(tabId, url)
                }
                if (view != null) {
                    if (shouldInjectScript(url)) {
                        injectAutomationScript(view)
                    }
                    WebViewExtensionManager.injectFallbackOnPageStarted(this@MainActivity, tabId, view, url)
                    lensAssistant.onPageStarted(view, url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrEmpty()) {
                    WebViewExtensionManager.updateTabUrl(tabId, url)
                }
                if (view != null) {
                    if (shouldInjectScript(url)) {
                        injectAutomationScript(view)
                    }
                    WebViewExtensionManager.injectFallbackOnPageFinished(this@MainActivity, tabId, view, url)
                    lensAssistant.onPageFinished(view, url)
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = null

                val autoUri = tryCopyAssetPhotoToUri()
                if (autoUri != null && filePathCallback != null) {
                    filePathCallback.onReceiveValue(arrayOf(autoUri))
                    return true
                }

                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        return wv
    }

    private fun tryAttachIsolatedWebViewProfile(webView: WebView, profileName: String) {
        try {
            val featureCls = Class.forName("androidx.webkit.WebViewFeature")
            val isSupported = featureCls.getMethod("isFeatureSupported", String::class.java)
                .invoke(null, "MULTI_PROFILE") as? Boolean ?: false
            if (isSupported) {
                val compatCls = Class.forName("androidx.webkit.WebViewCompat")
                compatCls.getMethod("setProfile", WebView::class.java, String::class.java)
                    .invoke(null, webView, profileName)
            }
        } catch (_: Exception) {}
    }

    private fun getCookieManagerForTab(webView: WebView): CookieManager {
        return try {
            val compatCls = Class.forName("androidx.webkit.WebViewCompat")
            val profile = compatCls.getMethod("getProfile", WebView::class.java).invoke(null, webView)
            val cm = profile?.javaClass?.getMethod("getCookieManager")?.invoke(profile) as? CookieManager
            cm ?: CookieManager.getInstance()
        } catch (_: Exception) {
            CookieManager.getInstance()
        }
    }

    private fun clearTabDataNative(tabIndex: Int, webView: WebView) {
        try {
            val cm = getCookieManagerForTab(webView)
            cm.removeAllCookies(null)
            cm.flush()
            try {
                val compatCls = Class.forName("androidx.webkit.WebViewCompat")
                val profile = compatCls.getMethod("getProfile", WebView::class.java).invoke(null, webView)
                val ws = profile?.javaClass?.getMethod("getWebStorage")?.invoke(profile) as? WebStorage
                (ws ?: WebStorage.getInstance()).deleteAllData()
            } catch (_: Exception) {
                WebStorage.getInstance().deleteAllData()
            }
            runOnUiThread {
                webView.clearCache(true)
                webView.clearFormData()
                webView.clearHistory()
            }
        } catch (_: Exception) {}
    }

    private fun getMasterBatchList(): JSONArray {
        val raw = masterPrefs.getString("master_batch_accounts", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun addMasterBatchAccount(number: String, password: String, secretKey: String) {
        if (number.isBlank() || secretKey.isBlank()) return
        synchronized(masterPrefs) {
            val arr = getMasterBatchList()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("number") == number && o.optString("secretKey") == secretKey) return
            }
            arr.put(JSONObject().apply {
                put("number", number)
                put("password", password)
                put("secretKey", secretKey)
            })
            masterPrefs.edit().putString("master_batch_accounts", arr.toString()).apply()
        }
        runOnUiThread { updateCopyBadge() }
    }

    private fun updateCopyBadge() {
        val cnt = getMasterBatchList().length()
        btnCopyAll.text = "Copy($cnt)"
    }

    private fun updateExtBadge() {
        val count = WebViewExtensionManager.getActiveExtensionCount(this)
        btnExt.text = if (count > 0) "Ext($count)" else "Ext"
    }

    private fun tryCopyAssetPhotoToUri(): Uri? {
        return try {
            val outDir = File(cacheDir, "shared_images").apply { mkdirs() }
            val outFile = File(outDir, "photo.png")
            assets.open("photo.png").use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (outFile.exists() && outFile.length() > 0L) {
                CacheFileProvider.getUriForFile(this, "${packageName}.fileprovider", outFile)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun shouldInjectScript(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val u = url.lowercase()
        return u.contains("meta.ai") ||
            u.contains("meta.com") ||
            u.contains("muse.ai") ||
            u.contains("instagram.com") ||
            u.contains("facebook.com")
    }

    private fun injectAutomationScript(view: WebView?) {
        view?.evaluateJavascript(AUTOMATION_JS, null)
    }

    override fun onDestroy() {
        tabs.forEach { t ->
            WebViewExtensionManager.unregisterTabWebView(t.tabId)
            lensAssistant.cleanupTab(t.webView)
            t.executor.shutdownNow()
            try { t.webView.destroy() } catch (_: Exception) {}
        }
        tabs.clear()
        super.onDestroy()
    }

    inner class TabAndroidBridge(
        private val tabIndex: Int,
        private val tabWebView: WebView,
        private val tvStatus: TextView
    ) {
        private val prefs by lazy {
            getSharedPreferences("arafat_lite_meta_prefs_tab_$tabIndex", Context.MODE_PRIVATE)
        }

        @JavascriptInterface
        fun isMultiTabMode(): Boolean = true

        @JavascriptInterface
        fun getMasterPassword(): String {
            return masterPrefs.getString("master_pw", "") ?: ""
        }

        @JavascriptInterface
        fun reportStatus(status: String) {
            runOnUiThread {
                tvStatus.text = "T$tabIndex: $status"
            }
        }

        @JavascriptInterface
        fun addBatchAccount(number: String, password: String, secretKey: String) {
            addMasterBatchAccount(number, password, secretKey)
        }

        @JavascriptInterface
        fun getValue(key: String): String {
            return prefs.getString(key, "") ?: ""
        }

        @JavascriptInterface
        fun setValue(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }

        @JavascriptInterface
        fun clearWebData() {
            clearTabDataNative(tabIndex, tabWebView)
        }

        @JavascriptInterface
        fun nativeTapCss(cssX: Float, cssY: Float, vvWidth: Float, vvOffsetLeft: Float, vvOffsetTop: Float) {
            runOnUiThread {
                try {
                    val safeVvW = if (vvWidth > 1f) vvWidth else 360f
                    val scale = tabWebView.width.toFloat() / safeVvW
                    val viewX = ((cssX - vvOffsetLeft) * scale).coerceIn(2f, (tabWebView.width - 2).toFloat().coerceAtLeast(2f))
                    val viewY = ((cssY - vvOffsetTop) * scale).coerceIn(2f, (tabWebView.height - 2).toFloat().coerceAtLeast(2f))
                    val downTime = SystemClock.uptimeMillis()
                    val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, viewX, viewY, 0)
                    val upEvent = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, viewX, viewY, 0)
                    tabWebView.dispatchTouchEvent(downEvent)
                    tabWebView.postDelayed({
                        tabWebView.dispatchTouchEvent(upEvent)
                        downEvent.recycle()
                        upEvent.recycle()
                    }, 45L)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun copyToClipboard(text: String) {
            runOnUiThread {
                try {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("MetaAccounts", text))
                    Toast.makeText(this@MainActivity, "Copied to Clipboard!", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun httpGet(urlString: String): String {
            val resJson = JSONObject()
            var conn: HttpURLConnection? = null
            return try {
                val url = URL(urlString)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12000
                    readTimeout = 12000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", MOBILE_CHROME_UA)
                }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val body = if (stream != null) {
                    BufferedReader(InputStreamReader(stream)).use { it.readText() }
                } else {
                    ""
                }
                resJson.put("ok", true)
                resJson.put("status", status)
                resJson.put("body", body)
                resJson.toString()
            } catch (e: Exception) {
                resJson.put("ok", false)
                resJson.put("error", e.message ?: "Network error")
                resJson.toString()
            } finally {
                conn?.disconnect()
            }
        }
    }

    companion object {
        const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"

        private val AUTOMATION_JS = """
(function () {
    'use strict';

    if (window.__ARAFAT_META_AUTO_BOOTED__) return;
    window.__ARAFAT_META_AUTO_BOOTED__ = true;

    function GM_getValue(key, defVal) {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.getValue === 'function') {
                const v = window.AndroidBridge.getValue(String(key));
                if (v !== null && v !== undefined && v !== '') return v;
            }
        } catch (e) {}
        return defVal !== undefined ? defVal : '';
    }

    function GM_setValue(key, val) {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.setValue === 'function') {
                window.AndroidBridge.setValue(String(key), String(val === undefined || val === null ? '' : val));
            }
        } catch (e) {}
    }

    function GM_xmlhttpRequest(details) {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.httpGet === 'function') {
                const raw = window.AndroidBridge.httpGet(String(details.url || ''));
                const parsed = JSON.parse(raw);
                if (parsed && parsed.ok) {
                    if (typeof details.onload === 'function') {
                        details.onload({ status: parsed.status || 200, responseText: parsed.body || '' });
                    }
                } else {
                    if (typeof details.onerror === 'function') {
                        details.onerror(new Error((parsed && parsed.error) || 'Bridge HTTP error'));
                    }
                }
                return;
            }
        } catch (e) {
            if (typeof details.onerror === 'function') details.onerror(e);
            return;
        }
        fetch(details.url, { method: details.method || 'GET', cache: 'no-store' })
            .then(async (r) => {
                const text = await r.text();
                if (typeof details.onload === 'function') {
                    details.onload({ status: r.status, responseText: text });
                }
            })
            .catch((err) => {
                if (typeof details.onerror === 'function') details.onerror(err);
            });
    }

    const TWO_FACTOR_URL = 'https://accountscenter.meta.com/password_and_security/two_factor';
    const CONTACT_POINTS_URL = 'https://accountscenter.meta.com/youraccount/contact_points/';
    const AUTH_HOME_URL = 'https://auth.meta.com/';
    const META_HOME_URL = 'https://meta.ai/';
    const META_SETTINGS_URL = 'https://meta.ai/settings';
    const MUSE_HOME_URL = 'https://muse.ai/';
    const MUSE_BUSINESS_URL = 'https://muse.ai/business';

    const LOOP_INTERVAL_MS = 300;
    const PW_CONTINUE_DELAY_MS = 1000;
    const OTP_POLL_INTERVAL_MS = 2000;
    const SECOND_REFRESH_WAIT_MS = 2000;
    const POST_REFRESH_SETTLE_MS = 900;
    const REDIRECT_RETRY_MS = 4000;
    const TWO_FA_OPEN_TIMEOUT_MS = 18000;
    const TWO_FA_MAX_STUCK_MS = 35000;
    const MAX_TWO_FA_OPEN_ATTEMPTS = 3;
    const MUSE_POST_OTP_CLEAR_WAIT_MS = 2000;

    const STATE_KEY = '__META_AUTO_STATE_V16__';
    const PW_KEY = '__META_AUTO_SAVED_PW__';
    const BATCH_ACCOUNTS_KEY = '__META_AUTO_BATCH_ACCOUNTS_V1__';
    const LAST_TEMP_MAIL_KEY = '__META_AUTO_LAST_TEMP_MAIL__';
    const LAST_SID_KEY = '__META_AUTO_LAST_SID__';
    const LAST_BD_PHONE_KEY = '__META_AUTO_LAST_BD_PHONE__';
    const LAST_TOTP_SECRET_KEY = '__META_AUTO_LAST_TOTP_SECRET__';

    const GUERRILLA_ENDPOINT = 'https://api.guerrillamail.com/ajax.php';
    const GUERRILLA_DOMAINS = [
        'sharklasers.com',
        'grr.la',
        'guerrillamailblock.com',
        'guerrillamail.com',
        'pokemail.net',
        'spam4.me'
    ];

    const BLOCKED_OTP_CODES = new Set([
        '141823', '141822', '141824', '141821', '141825',
        '141818', '141819', '141820', '141826', '141827',
        '000000', '111111', '222222', '123456', '999999', '123123',
        '00000', '0000', '94025'
    ]);

    const scriptBootAt = Date.now();
    let pageReadyAt = 0;
    let readyAt = 0;
    let lastClickAt = 0;
    let lastInboxCheckAt = 0;
    let lastRedirectAt = 0;
    let isGeneratingTempMail = false;
    let isCheckingInbox = false;
    let isReloadingPage = false;
    let isGeneratingTotp = false;
    let isClearingData = false;
    let domObserverStarted = false;
    let recaptchaContinueClickedOnPage = false;
    const fetchedMailCache = new Map();

    function getStorageVal(key) {
        try {
            if (typeof GM_getValue === 'function') {
                const val = GM_getValue(key, '');
                if (val) return val;
            }
        } catch (e) {}
        try {
            return localStorage.getItem(key) || '';
        } catch (e) {}
        return '';
    }

    function setStorageVal(key, val) {
        try {
            if (typeof GM_setValue === 'function') {
                GM_setValue(key, val);
            }
        } catch (e) {}
        try {
            localStorage.setItem(key, val);
        } catch (e) {}
    }

    function getSavedPassword() {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.getMasterPassword === 'function') {
                const mp = window.AndroidBridge.getMasterPassword();
                if (mp) return mp;
            }
        } catch (e) {}
        return getStorageVal(PW_KEY);
    }

    function setSavedPassword(pw) {
        setStorageVal(PW_KEY, pw);
    }

    function getSavedTempMail() {
        return getStorageVal(LAST_TEMP_MAIL_KEY);
    }

    function setSavedTempMail(email) {
        setStorageVal(LAST_TEMP_MAIL_KEY, email);
    }

    function getSavedSidToken() {
        return getStorageVal(LAST_SID_KEY);
    }

    function setSavedSidToken(sid) {
        setStorageVal(LAST_SID_KEY, sid);
    }

    function getSavedBdPhone() {
        return getStorageVal(LAST_BD_PHONE_KEY);
    }

    function setSavedBdPhone(phone) {
        setStorageVal(LAST_BD_PHONE_KEY, phone);
    }

    function getSavedTotpSecret() {
        return getStorageVal(LAST_TOTP_SECRET_KEY);
    }

    function setSavedTotpSecret(secret) {
        setStorageVal(LAST_TOTP_SECRET_KEY, secret);
    }

    function getBatchAccounts() {
        try {
            const raw = getStorageVal(BATCH_ACCOUNTS_KEY);
            if (!raw) return [];
            const parsed = JSON.parse(raw);
            return Array.isArray(parsed) ? parsed : [];
        } catch (e) {
            return [];
        }
    }

    function saveBatchAccounts(list) {
        try {
            setStorageVal(BATCH_ACCOUNTS_KEY, JSON.stringify(Array.isArray(list) ? list : []));
        } catch (e) {}
    }

    function recordCompletedAccountToBatch(st) {
        const rawPhone = st.bdPhone || getSavedBdPhone();
        const formattedPhone = formatBdPhoneWithCountryCode(rawPhone);
        const pw = getSavedPassword().trim();
        const rawSecret = st.totpSecretKey || getSavedTotpSecret();
        const cleanSecret = String(rawSecret || '').replace(/\s+/g, '');

        if (!formattedPhone || !cleanSecret) return;

        const list = getBatchAccounts();
        const alreadyExists = list.some((item) => item.number === formattedPhone && item.secretKey === cleanSecret);
        if (!alreadyExists) {
            list.push({
                number: formattedPhone,
                password: pw,
                secretKey: cleanSecret
            });
            saveBatchAccounts(list);
        }
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.addBatchAccount === 'function') {
                window.AndroidBridge.addBatchAccount(formattedPhone, pw, cleanSecret);
            }
        } catch (e) {}
    }

    function formatBdPhoneWithCountryCode(phone) {
        const digits = String(phone || '').replace(/\D/g, '');
        if (!digits) return '';
        if (digits.startsWith('880')) return digits;
        if (digits.startsWith('0')) return '88' + digits;
        if (digits.length === 10 && digits.startsWith('1')) return '880' + digits;
        return digits;
    }

    function extractEmailFromPageText(text) {
        if (!text) return '';
        const m = String(text).match(/[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/);
        return m ? m[0].trim() : '';
    }

    function copyTextReliable(text) {
        if (!text) return false;
        let copied = false;
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.copyToClipboard === 'function') {
                window.AndroidBridge.copyToClipboard(text);
                copied = true;
            }
        } catch (e) {}
        try {
            const ta = document.createElement('textarea');
            ta.value = text;
            ta.setAttribute('readonly', '');
            Object.assign(ta.style, {
                position: 'fixed',
                top: '-9999px',
                left: '-9999px',
                opacity: '0'
            });
            (document.body || document.documentElement).appendChild(ta);
            ta.focus();
            ta.select();
            ta.setSelectionRange(0, ta.value.length);
            if (document.execCommand('copy')) copied = true;
            ta.remove();
        } catch (e) {}

        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            navigator.clipboard.writeText(text).catch(() => {});
            copied = true;
        }
        return copied;
    }

    async function wipeAllCookiesForCurrentDomain() {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.clearWebData === 'function') {
                window.AndroidBridge.clearWebData();
            }
        } catch (e) {}

        const cookieNames = new Set();

        try {
            const cookies = document.cookie ? document.cookie.split(';') : [];
            for (const c of cookies) {
                const eqPos = c.indexOf('=');
                const name = (eqPos > -1 ? c.substr(0, eqPos) : c).trim();
                if (name) cookieNames.add(name);
            }
        } catch (e) {}

        try {
            if (window.cookieStore && typeof window.cookieStore.getAll === 'function') {
                const storeCookies = await window.cookieStore.getAll();
                if (Array.isArray(storeCookies)) {
                    for (const sc of storeCookies) {
                        if (!sc || !sc.name) continue;
                        cookieNames.add(sc.name);
                        try {
                            await window.cookieStore.delete({
                                name: sc.name,
                                domain: sc.domain || undefined,
                                path: sc.path || '/',
                                partitioned: Boolean(sc.partitioned)
                            });
                        } catch (_) {}
                        try {
                            await window.cookieStore.delete({
                                name: sc.name,
                                domain: sc.domain || undefined,
                                path: sc.path || '/',
                                partitioned: true
                            });
                        } catch (_) {}
                        try {
                            await window.cookieStore.delete(sc.name);
                        } catch (_) {}
                    }
                }
            }
        } catch (e) {}

        try {
            const hostParts = location.hostname.split('.');
            const domains = [''];
            for (let i = 0; i < hostParts.length - 1; i++) {
                domains.push('.' + hostParts.slice(i).join('.'));
                domains.push(hostParts.slice(i).join('.'));
            }

            const pathSet = new Set(['/', location.pathname, '/business', '/password_and_security', '/youraccount', '/youraccount/contact_points', '/settings', '/login', '/auth', '/api']);
            const pathParts = (location.pathname || '/').split('/').filter(Boolean);
            let accPath = '';
            for (const seg of pathParts) {
                accPath += '/' + seg;
                pathSet.add(accPath);
            }
            const paths = Array.from(pathSet);

            for (const name of cookieNames) {
                if (name.startsWith('__Host-')) {
                    document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=/; Secure; SameSite=None`;
                    document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=/; Secure; SameSite=None; Partitioned`;
                }
                for (const d of domains) {
                    const domPart = d ? `; domain=${'$'}{d}` : '';
                    for (const p of paths) {
                        document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=${'$'}{p}${'$'}{domPart}`;
                        document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=${'$'}{p}${'$'}{domPart}; SameSite=Lax`;
                        document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=${'$'}{p}${'$'}{domPart}; Secure; SameSite=None`;
                        document.cookie = `${'$'}{name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; max-age=0; path=${'$'}{p}${'$'}{domPart}; Secure; SameSite=None; Partitioned`;
                    }
                }
            }
        } catch (e) {}
    }

    async function wipeOriginStorageDeep() {
        try {
            localStorage.clear();
        } catch (e) {}
        try {
            sessionStorage.clear();
        } catch (e) {}

        try {
            if (navigator.storage && typeof navigator.storage.getDirectory === 'function') {
                const rootDir = await navigator.storage.getDirectory();
                if (rootDir && typeof rootDir.entries === 'function') {
                    for await (const [entryName] of rootDir.entries()) {
                        try {
                            await rootDir.removeEntry(entryName, { recursive: true });
                        } catch (_) {}
                    }
                }
            }
        } catch (e) {}

        try {
            if (window.indexedDB && typeof window.indexedDB.databases === 'function') {
                const dbs = await window.indexedDB.databases();
                for (const db of dbs) {
                    if (db && db.name) {
                        await new Promise((resolve) => {
                            let done = false;
                            const finish = () => { if (!done) { done = true; resolve(); } };
                            setTimeout(finish, 700);
                            try {
                                const req = window.indexedDB.deleteDatabase(db.name);
                                req.onsuccess = finish;
                                req.onerror = finish;
                                req.onblocked = finish;
                            } catch (_) {
                                finish();
                            }
                        });
                    }
                }
            }
        } catch (e) {}

        try {
            if (window.caches && typeof window.caches.keys === 'function') {
                const keys = await window.caches.keys();
                for (const k of keys) {
                    try {
                        await window.caches.delete(k);
                    } catch (_) {}
                }
            }
        } catch (e) {}

        try {
            if (navigator.serviceWorker && typeof navigator.serviceWorker.getRegistrations === 'function') {
                const regs = await navigator.serviceWorker.getRegistrations();
                for (const reg of regs) {
                    try {
                        await reg.unregister();
                    } catch (_) {}
                }
            }
        } catch (e) {}
    }

    async function clearCurrentOriginData(options) {
        if (isClearingData) return;
        isClearingData = true;

        const preserveTempMail = Boolean(options && options.preserveTempMail);

        try {
            const preservedPw = getSavedPassword();
            const preservedBatch = getBatchAccounts();
            const preservedStateRaw = getStorageVal(STATE_KEY);
            const preservedMail = preserveTempMail ? getSavedTempMail() : '';
            const preservedSid = preserveTempMail ? getSavedSidToken() : '';

            await wipeOriginStorageDeep();
            await wipeAllCookiesForCurrentDomain();

            if (preservedStateRaw) setStorageVal(STATE_KEY, preservedStateRaw);
            if (preservedPw) setSavedPassword(preservedPw);
            saveBatchAccounts(preservedBatch);

            if (preserveTempMail) {
                if (preservedMail) setSavedTempMail(preservedMail);
                if (preservedSid) setSavedSidToken(preservedSid);
            } else {
                setSavedTempMail('');
                setSavedSidToken('');
                setSavedBdPhone('');
                setSavedTotpSecret('');
            }
        } finally {
            isClearingData = false;
        }
    }

    function getDefaultState() {
        return {
            running: false,
            stepDone: '',
            email: '',
            targetYear: '',
            randomName: '',
            gmailSubmitted: false,
            editingEmail: false,
            tempEmail: '',
            tempMailSubmitted: false,
            sidToken: '',
            loginOtp: '',
            otpSubmitted: false,
            otpSubmittedAt: 0,
            postOtpDetectedAt: 0,
            museBusinessPhase: false,
            pendingBusinessClear: false,
            businessEmailSubmitted: false,
            businessUsePwClicked: false,
            businessPwSubmitted: false,
            businessPwSubmittedAt: 0,
            refreshCount: 0,
            selfieUploadClicked: false,
            selfieUploadClickedAt: 0,
            savedProfileReloaded: false,
            clickedSavedAccount: false,
            clickedEnterPassword: false,
            clickedFinalLogin: false,
            smsOptionSelected: false,
            bdPhone: '',
            bdPhoneNextClickedAt: 0,
            bdPhoneTransitionedAt: 0,
            contactPhoneNextClickedAt: 0,
            contactPhoneTransitionedAt: 0,
            secondTwoFactorRound: false,
            totpSecretKey: '',
            totpEnterCodeClicked: false,
            deviceNameFilled: '',
            deviceNameSubmitted: false,
            totpCodeSubmitted: false,
            totpNextClickedAt: 0,
            totpTransitionedAt: 0,
            thirdRoundDeleteEmail: false,
            emailRowClicked: false,
            deleteEmailMenuClicked: false,
            deleteConfirmClicked: false,
            deletePwSubmitted: false,
            twoFactorOpenAttempts: 0,
            twoFactorOpeningStartedAt: 0,
            pendingMetaClear: false
        };
    }

    function getState() {
        try {
            if (typeof GM_getValue === 'function') {
                const raw = GM_getValue(STATE_KEY, '');
                if (raw) return Object.assign(getDefaultState(), JSON.parse(raw));
            }
        } catch (e) {}
        try {
            const localRaw = localStorage.getItem(STATE_KEY);
            if (localRaw) return Object.assign(getDefaultState(), JSON.parse(localRaw));
        } catch (e) {}
        try {
            if (window.name && window.name.startsWith(STATE_KEY)) {
                return Object.assign(getDefaultState(), JSON.parse(window.name.slice(STATE_KEY.length)));
            }
        } catch (e) {}
        return getDefaultState();
    }

    function setState(patch) {
        const next = Object.assign(getState(), patch);
        const serialized = JSON.stringify(next);
        try {
            if (typeof GM_setValue === 'function') {
                GM_setValue(STATE_KEY, serialized);
            }
        } catch (e) {}
        try {
            localStorage.setItem(STATE_KEY, serialized);
        } catch (e) {}
        try {
            window.name = STATE_KEY + serialized;
        } catch (e) {}
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.reportStatus === 'function') {
                window.AndroidBridge.reportStatus(next.stepDone || (next.running ? 'Running...' : 'Ready'));
            }
        } catch (e) {}
        updateUI();
        return next;
    }

    function resetTwoFactorAttemptsIfActive(st) {
        if (Number(st.twoFactorOpenAttempts || 0) > 0 || Number(st.twoFactorOpeningStartedAt || 0) > 0) {
            setState({
                twoFactorOpenAttempts: 0,
                twoFactorOpeningStartedAt: 0
            });
        }
    }

    function navigateToUrl(targetUrl, statusLabel, extraPatch, customCooldownMs) {
        const now = Date.now();
        const cooldown = customCooldownMs || REDIRECT_RETRY_MS;
        if (now - lastRedirectAt < cooldown) return false;
        lastRedirectAt = now;
        setState(Object.assign({ stepDone: statusLabel }, extraPatch || {}));
        setTimeout(() => {
            try {
                window.location.assign(targetUrl);
            } catch (e) {
                window.location.href = targetUrl;
            }
        }, 350);
        return true;
    }

    function handleTwoFactorNavigation(statusLabel, extraPatch, forceFreshAttempt) {
        const st = getState();
        const now = Date.now();
        const attempts = Number(st.twoFactorOpenAttempts || 0);
        const startedAt = Number(st.twoFactorOpeningStartedAt || 0);

        if (forceFreshAttempt || attempts === 0) {
            const label = statusLabel || `Opening 2FA (1/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`;
            navigateToUrl(
                TWO_FACTOR_URL,
                label,
                Object.assign({
                    twoFactorOpenAttempts: 1,
                    twoFactorOpeningStartedAt: now
                }, extraPatch || {}),
                TWO_FA_OPEN_TIMEOUT_MS
            );
            return;
        }

        const elapsed = startedAt > 0 ? (now - startedAt) : 0;
        if (elapsed < TWO_FA_OPEN_TIMEOUT_MS) {
            const waitLabel = attempts > 1
                ? `Loading 2FA (${'$'}{attempts}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`
                : `Loading 2FA (1/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`;
            if (st.stepDone !== waitLabel) {
                setState({ stepDone: waitLabel });
            }
            return;
        }

        if (attempts < MAX_TWO_FA_OPEN_ATTEMPTS) {
            const nextAttempt = attempts + 1;
            lastRedirectAt = 0;
            navigateToUrl(
                TWO_FACTOR_URL,
                `Retry 2FA (${'$'}{nextAttempt}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`,
                Object.assign({
                    twoFactorOpenAttempts: nextAttempt,
                    twoFactorOpeningStartedAt: now
                }, extraPatch || {}),
                TWO_FA_OPEN_TIMEOUT_MS
            );
        } else {
            startMultiOriginDataCleanup(false);
        }
    }

    function hasCardVerificationBlock(bodyLower) {
        return (
            bodyLower.includes("confirm that it's you with a card") ||
            bodyLower.includes("confirm that it\u2019s you with a card") ||
            bodyLower.includes('add a credit or debit card') ||
            bodyLower.includes("i've added my card") ||
            bodyLower.includes("i\u2019ve added my card") ||
            bodyLower.includes('add card') ||
            bodyLower.includes('verify the card')
        );
    }

    function hasCodeEntryCaptcha(bodyLower, visibleInputs) {
        if (
            bodyLower.includes("can't read this text") ||
            bodyLower.includes("can\u2019t read this text") ||
            bodyLower.includes('hear this code') ||
            bodyLower.includes('get a new code')
        ) {
            return true;
        }

        const hasHumanText = bodyLower.includes("confirm that you're human") ||
                             bodyLower.includes('confirm that you are human') ||
                             bodyLower.includes("confirm that you\u2019re human") ||
                             bodyLower.includes("confirm you're human") ||
                             bodyLower.includes('confirm you are human') ||
                             bodyLower.includes("confirm you\u2019re human");
        if (!hasHumanText) return false;

        const inputs = Array.isArray(visibleInputs) ? visibleInputs : getAllVisibleTextInputs();
        for (const inp of inputs) {
            const hint = (
                (inp.getAttribute('placeholder') || '') + ' ' +
                (inp.getAttribute('aria-label') || '') + ' ' +
                (inp.getAttribute('name') || '')
            ).toLowerCase();
            if (hint.includes('code')) {
                return true;
            }
        }
        return false;
    }

    function findCodeCaptchaInput(visibleInputs) {
        const inputs = Array.isArray(visibleInputs) ? visibleInputs : getAllVisibleTextInputs();
        for (const inp of inputs) {
            const hint = (
                (inp.getAttribute('placeholder') || '') + ' ' +
                (inp.getAttribute('aria-label') || '') + ' ' +
                (inp.getAttribute('name') || '') + ' ' +
                (inp.parentElement ? inp.parentElement.innerText : '')
            ).toLowerCase();
            if (hint.includes('code')) {
                return inp;
            }
        }
        return inputs[0] || null;
    }

    function isRecaptchaSolved() {
        const tokenFields = document.querySelectorAll('textarea[name="g-recaptcha-response"], input[name="g-recaptcha-response"], textarea[id^="g-recaptcha-response"]');
        for (const field of tokenFields) {
            if (field && typeof field.value === 'string' && field.value.trim().length > 20) {
                return true;
            }
        }
        return false;
    }

    function isElementRendered(el) {
        if (!el || !el.isConnected) return false;
        const rect = el.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return false;

        let cur = el;
        while (cur && cur !== document.body && cur !== document.documentElement) {
            const st = window.getComputedStyle(cur);
            if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) < 0.05) {
                return false;
            }
            cur = cur.parentElement;
        }
        return true;
    }

    function isElementDisabled(el) {
        if (!el) return true;
        if (el.disabled || el.getAttribute('aria-disabled') === 'true' || el.closest('[aria-disabled="true"]')) {
            return true;
        }
        const st = window.getComputedStyle(el);
        if (st.pointerEvents === 'none' || st.cursor === 'not-allowed') {
            return true;
        }
        return false;
    }

    function ensureInViewport(el) {
        if (!el) return;
        const rect = el.getBoundingClientRect();
        const vh = window.innerHeight || document.documentElement.clientHeight;
        if (rect.top < 10 || rect.bottom > vh - 10) {
            try {
                el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
            } catch (e) {
                try { el.scrollIntoView(true); } catch (_) {}
            }
        }
    }

    function generateRandomGmail() {
        const firstNames = [
            'arafat', 'rafi', 'sami', 'tanvir', 'nadim', 'sakib', 'hasan', 'ripon',
            'tariq', 'mahmud', 'fahim', 'nabil', 'zahid', 'imran', 'kamrul', 'sumon',
            'shanto', 'akash', 'hridoy', 'sabbir', 'naim', 'sohel', 'rasel', 'jubayer'
        ];
        const lastNames = [
            'ahmed', 'islam', 'hossain', 'khan', 'rahman', 'hasan', 'ali',
            'chowdhury', 'sarker', 'alam', 'sheikh', 'talukder', 'kabir', 'bhuiyan'
        ];
        const fn = firstNames[Math.floor(Math.random() * firstNames.length)];
        const ln = lastNames[Math.floor(Math.random() * lastNames.length)];
        const num = Math.floor(1000 + Math.random() * 9000);
        return `${'$'}{fn}${'$'}{ln}${'$'}{num}@gmail.com`;
    }

    function generateRandomFullName() {
        const firstNames = [
            'Arafat', 'Rafi', 'Sami', 'Tanvir', 'Nadim', 'Sakib', 'Hasan', 'Ripon',
            'Tariq', 'Mahmud', 'Fahim', 'Nabil', 'Zahid', 'Imran', 'Kamrul', 'Sumon',
            'Shanto', 'Akash', 'Hridoy', 'Sabbir', 'Naim', 'Sohel', 'Rasel', 'Jubayer'
        ];
        const lastNames = [
            'Ahmed', 'Islam', 'Hossain', 'Khan', 'Rahman', 'Hasan', 'Ali',
            'Chowdhury', 'Sarker', 'Alam', 'Sheikh', 'Talukder', 'Kabir', 'Bhuiyan'
        ];
        const fn = firstNames[Math.floor(Math.random() * firstNames.length)];
        const ln = lastNames[Math.floor(Math.random() * lastNames.length)];
        return `${'$'}{fn} ${'$'}{ln}`;
    }

    function generateRandomDeviceName() {
        const names = [
            'Arafat', 'Rafi', 'Sami', 'Tanvir', 'Nadim', 'Sakib', 'Hasan', 'Ripon',
            'Tariq', 'Mahmud', 'Fahim', 'Nabil', 'Zahid', 'Imran', 'Kamrul', 'Sumon',
            'Shanto', 'Akash', 'Hridoy', 'Sabbir', 'Naim', 'Sohel', 'Rasel', 'Jubayer'
        ];
        const n = names[Math.floor(Math.random() * names.length)];
        const num = Math.floor(10 + Math.random() * 89);
        return `${'$'}{n}${'$'}{num}`;
    }

    function generateRandomAdultYear() {
        const minYear = 1995;
        const maxYear = 2007;
        return String(Math.floor(minYear + Math.random() * (maxYear - minYear + 1)));
    }

    function generateRandomBdPhone(excludePhone) {
        const prefixes = ['013', '014', '015', '016', '017', '018', '019'];
        let generated = '';
        for (let i = 0; i < 10; i++) {
            const prefix = prefixes[Math.floor(Math.random() * prefixes.length)];
            const rest = String(Math.floor(10000000 + Math.random() * 90000000));
            generated = prefix + rest;
            if (generated !== excludePhone) break;
        }
        return generated;
    }

    function hasPhoneInputError(bodyLower) {
        return (
            bodyLower.includes('enter a valid') ||
            bodyLower.includes('valid phone') ||
            bodyLower.includes('valid mobile') ||
            bodyLower.includes('invalid phone') ||
            bodyLower.includes('invalid number') ||
            bodyLower.includes('try another number') ||
            bodyLower.includes('different phone number') ||
            bodyLower.includes('unable to add') ||
            bodyLower.includes('cannot be used') ||
            bodyLower.includes("couldn't add") ||
            bodyLower.includes('something went wrong') ||
            bodyLower.includes('check your phone')
        );
    }

    function base32ToBytes(base32) {
        const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
        const clean = String(base32 || '').toUpperCase().replace(/[^A-Z2-7]/g, '');
        let bits = 0;
        let value = 0;
        const bytes = [];
        for (let i = 0; i < clean.length; i++) {
            const idx = alphabet.indexOf(clean[i]);
            if (idx === -1) continue;
            value = (value << 5) | idx;
            bits += 5;
            if (bits >= 8) {
                bytes.push((value >>> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return new Uint8Array(bytes);
    }

    async function generateTotpCode(secretBase32) {
        const keyBytes = base32ToBytes(secretBase32);
        if (!keyBytes || keyBytes.length < 8) return '';

        const epochSeconds = Math.floor(Date.now() / 1000);
        const counter = Math.floor(epochSeconds / 30);

        const counterBuf = new ArrayBuffer(8);
        const view = new DataView(counterBuf);
        view.setUint32(0, Math.floor(counter / 0x100000000), false);
        view.setUint32(4, counter >>> 0, false);

        const cryptoKey = await crypto.subtle.importKey(
            'raw',
            keyBytes,
            { name: 'HMAC', hash: { name: 'SHA-1' } },
            false,
            ['sign']
        );
        const sig = await crypto.subtle.sign('HMAC', cryptoKey, counterBuf);
        const hmac = new Uint8Array(sig);
        const offset = hmac[hmac.length - 1] & 0x0f;
        const binary =
            ((hmac[offset] & 0x7f) << 24) |
            ((hmac[offset + 1] & 0xff) << 16) |
            ((hmac[offset + 2] & 0xff) << 8) |
            (hmac[offset + 3] & 0xff);

        return String(binary % 1000000).padStart(6, '0');
    }

    function extractLoadedTotpSecret() {
        const elements = document.querySelectorAll('span, div, p, strong, b, code, pre');
        for (const el of elements) {
            if (el.closest('#meta-auto-float-box')) continue;
            if (!isElementRendered(el)) continue;

            const raw = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
            if (!raw || raw.length < 16 || raw.length > 48) continue;

            if (/^[A-Z2-7]{4}(?:\s+[A-Z2-7]{4}){3,7}${'$'}/.test(raw)) {
                return raw;
            }
            if (/^[A-Z2-7]{16,32}${'$'}/.test(raw) && /[2-7]/.test(raw)) {
                return raw;
            }
        }
        return '';
    }

    function isLoadingSpinnerVisible() {
        const elements = document.querySelectorAll('span, div, p');
        for (const el of elements) {
            if (el.closest('#meta-auto-float-box')) continue;
            if (!isElementRendered(el)) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if (txt === 'loading...' || txt === 'loading') {
                return true;
            }
        }
        return false;
    }

    function gmGetJson(url) {
        return new Promise((resolve, reject) => {
            if (typeof GM_xmlhttpRequest === 'function') {
                GM_xmlhttpRequest({
                    method: 'GET',
                    url: url,
                    headers: { 'Accept': 'application/json' },
                    timeout: 12000,
                    onload: function (res) {
                        if (res.status >= 200 && res.status < 300) {
                            try {
                                resolve(JSON.parse(res.responseText));
                            } catch (e) {
                                reject(new Error('JSON parse failed'));
                            }
                        } else {
                            reject(new Error('HTTP ' + res.status));
                        }
                    },
                    onerror: function () {
                        reject(new Error('GM network error'));
                    },
                    ontimeout: function () {
                        reject(new Error('GM timeout'));
                    }
                });
            } else {
                fetch(url, { method: 'GET', cache: 'no-store' })
                    .then((r) => {
                        if (!r.ok) throw new Error('HTTP ' + r.status);
                        return r.json();
                    })
                    .then(resolve)
                    .catch(reject);
            }
        });
    }

    function stripHtmlToPlain(html) {
        if (!html) return '';
        return String(html)
            .replace(/<head[\s\S]*?<\/head>/gi, ' ')
            .replace(/<style[\s\S]*?<\/style>/gi, ' ')
            .replace(/<script[\s\S]*?<\/script>/gi, ' ')
            .replace(/<[^>]+>/g, ' ')
            .replace(/&nbsp;/gi, ' ')
            .replace(/\s+/g, ' ')
            .trim();
    }

    function matchFirst(text, patterns) {
        for (const re of patterns) {
            const m = text.match(re);
            if (m && m[1] && !BLOCKED_OTP_CODES.has(m[1])) return m[1];
        }
        return '';
    }

    function extractLoginOtp(subject, bodyText, bodyHtml) {
        const plain = stripHtmlToPlain(bodyHtml);
        const text = [subject || '', bodyText || '', plain || ''].join('\n');
        const lower = text.toLowerCase();

        const loginCode = matchFirst(text, [
            /login\s+code\s*(?:is|:|-)?\s*(\d{6})\b/i,
            /log\s*in\s+code\s*(?:is|:|-)?\s*(\d{6})\b/i,
            /sign\s*-?\s*in\s+code\s*(?:is|:|-)?\s*(\d{6})\b/i,
            /use\s+(?:this\s+)?code\s+(\d{6})\s+to\s+(?:log\s*in|sign\s*-?\s*in)/i,
            /code\s+to\s+(?:log\s*in|sign\s*-?\s*in)\s*(?:is|:|-)?\s*(\d{6})\b/i,
            /(\d{6})\s+is\s+your\s+(?:log\s*in|login|sign\s*-?\s*in)\s+code/i,
            /entering\s+(?:the\s+)?(?:following\s+)?(?:log\s*in|login)\s+code[:\s-]*(\d{6})\b/i,
            /following\s+code[.\s]+login\s+code\s+(\d{6})\b/i
        ]);
        if (loginCode) return loginCode;

        const isCreateConfirmOnly = /confirmation\s+code|confirm\s+your\s+email\s+address/i.test(text) &&
                                    !lower.includes('login') &&
                                    !lower.includes('log in') &&
                                    !lower.includes('muse');
        if (isCreateConfirmOnly) {
            return '';
        }

        const m6 = text.match(/\b(\d{6})\b/g);
        if (m6) {
            for (const c of m6) {
                if (!BLOCKED_OTP_CODES.has(c)) return c;
            }
        }
        return '';
    }

    async function fetchNewTempEmail() {
        if (isGeneratingTempMail) return;
        isGeneratingTempMail = true;
        setState({ stepDone: 'Gen TempMail...' });

        try {
            const url = GUERRILLA_ENDPOINT + '?f=get_email_address&lang=en&_=' + Date.now();
            const data = await gmGetJson(url);
            const rawEmail = String(data.email_addr || '').trim();
            const sidToken = String(data.sid_token || '').trim();
            if (!rawEmail || !sidToken) throw new Error('Invalid response');

            const userPart = rawEmail.split('@')[0];
            const chosenDomain = GUERRILLA_DOMAINS[0];
            const fullEmail = userPart + '@' + chosenDomain;

            setSavedTempMail(fullEmail);
            setSavedSidToken(sidToken);
            fetchedMailCache.clear();
            setState({
                tempEmail: fullEmail,
                tempMailSubmitted: false,
                sidToken: sidToken,
                loginOtp: '',
                otpSubmitted: false,
                otpSubmittedAt: 0,
                postOtpDetectedAt: 0,
                museBusinessPhase: false,
                pendingBusinessClear: false,
                businessEmailSubmitted: false,
                businessUsePwClicked: false,
                businessPwSubmitted: false,
                businessPwSubmittedAt: 0,
                refreshCount: 0,
                selfieUploadClicked: false,
                selfieUploadClickedAt: 0,
                savedProfileReloaded: false,
                clickedSavedAccount: false,
                clickedEnterPassword: false,
                clickedFinalLogin: false,
                stepDone: 'Got TempMail'
            });
        } catch (err) {
            setState({ stepDone: 'Mail Err, Retry...' });
        } finally {
            isGeneratingTempMail = false;
        }
    }

    async function pollLoginOtpFromInbox() {
        const st = getState();
        const sidToken = st.sidToken || getSavedSidToken();
        if (!sidToken) {
            if (st.stepDone !== 'No Mail SID!') {
                setState({ stepDone: 'No Mail SID!' });
            }
            return;
        }

        const now = Date.now();
        if (isCheckingInbox || now - lastInboxCheckAt < OTP_POLL_INTERVAL_MS) return;

        isCheckingInbox = true;
        lastInboxCheckAt = now;
        if (!st.loginOtp && st.stepDone !== 'Wait Login OTP...') {
            setState({ stepDone: 'Wait Login OTP...' });
        }

        try {
            const listUrl = GUERRILLA_ENDPOINT + '?f=get_email_list&offset=0&sid_token=' + encodeURIComponent(sidToken) + '&_=' + Date.now();
            const data = await gmGetJson(listUrl);
            const list = (data && Array.isArray(data.list)) ? data.list : [];

            list.sort((a, b) => Number(b.mail_id || 0) - Number(a.mail_id || 0));

            for (const item of list) {
                const msgId = String(item.mail_id || '');
                if (!msgId) continue;
                if (msgId === '1' && String(item.mail_from || '').toLowerCase().includes('guerrillamail.com')) {
                    continue;
                }

                const cacheKey = sidToken + ':' + msgId;
                let full = fetchedMailCache.get(cacheKey);
                if (!full) {
                    try {
                        const fetchUrl = GUERRILLA_ENDPOINT + '?f=fetch_email&email_id=' + encodeURIComponent(msgId) + '&sid_token=' + encodeURIComponent(sidToken);
                        full = await gmGetJson(fetchUrl);
                        fetchedMailCache.set(cacheKey, full);
                    } catch (_) {}
                }

                const src = full || item;
                const subject = String(src.mail_subject || item.mail_subject || '');
                const rawBody = String(src.mail_body || src.mail_excerpt || item.mail_excerpt || '');
                const hasHtml = /<[a-z][\s\S]*>/i.test(rawBody);
                const bodyHtml = hasHtml ? rawBody : '';
                const bodyText = hasHtml ? stripHtmlToPlain(rawBody) : rawBody;

                const code = extractLoginOtp(subject, bodyText, bodyHtml);
                if (code && code.length === 6) {
                    setState({
                        loginOtp: code,
                        stepDone: 'Got OTP: ' + code
                    });
                    break;
                }
            }
        } catch (err) {
        } finally {
            isCheckingInbox = false;
        }
    }

    function fillReactInput(input, value) {
        if (!input) return false;
        ensureInViewport(input);
        input.focus();

        const lastVal = input.value;
        const nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
        nativeSetter.call(input, value);

        const tracker = input._valueTracker;
        if (tracker) {
            tracker.setValue(lastVal === value ? '' : lastVal);
        }

        input.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: value }));
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new Event('change', { bubbles: true }));
        if (value) {
            input.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: value.slice(-1) }));
        }
        return true;
    }

    function fillSixDigitOtpInputs(code) {
        if (!code || code.length !== 6) return false;

        const allInputs = Array.from(document.querySelectorAll('input')).filter((inp) => {
            if (inp.closest('#meta-auto-float-box')) return false;
            const type = (inp.type || 'text').toLowerCase();
            if (type === 'hidden' || type === 'checkbox' || type === 'radio' || type === 'submit' || type === 'button' || type === 'file') {
                return false;
            }
            return !inp.disabled;
        });

        const singleOtpInput = allInputs.find((inp) => {
            const ac = (inp.getAttribute('autocomplete') || '').toLowerCase();
            return ac === 'one-time-code' || inp.maxLength === 6;
        });

        if (singleOtpInput && allInputs.length === 1) {
            fillReactInput(singleOtpInput, code);
            singleOtpInput.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: code[5] }));
            return singleOtpInput.value === code;
        }

        const visibleOtpBoxes = allInputs.filter((inp) => isElementRendered(inp));
        if (visibleOtpBoxes.length >= 6) {
            const boxes = visibleOtpBoxes.slice(0, 6);
            for (let i = 0; i < 6; i++) {
                const digit = code[i];
                const box = boxes[i];
                if (box.value !== digit) {
                    fillReactInput(box, digit);
                    box.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, key: digit }));
                    box.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: digit }));
                }
            }
            return boxes.every((box, idx) => box.value === code[idx]);
        }

        return false;
    }

    function dispatchAllClickEvents(target, cx, cy) {
        if (!target) return;
        const pointerOpts = {
            bubbles: true,
            cancelable: true,
            view: window,
            clientX: cx,
            clientY: cy,
            pointerId: 1,
            pointerType: 'touch',
            isPrimary: true,
            button: 0,
            buttons: 1
        };
        const mouseOpts = {
            bubbles: true,
            cancelable: true,
            view: window,
            clientX: cx,
            clientY: cy,
            button: 0,
            buttons: 1
        };

        try {
            if (typeof Touch !== 'undefined' && typeof TouchEvent !== 'undefined') {
                const t = new Touch({
                    identifier: Date.now(),
                    target: target,
                    clientX: cx,
                    clientY: cy,
                    pageX: cx + window.scrollX,
                    pageY: cy + window.scrollY
                });
                target.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, touches: [t], targetTouches: [t], changedTouches: [t] }));
                target.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [t] }));
            }
        } catch (e) {}

        try {
            target.dispatchEvent(new PointerEvent('pointerdown', pointerOpts));
            target.dispatchEvent(new MouseEvent('mousedown', mouseOpts));
            target.dispatchEvent(new PointerEvent('pointerup', pointerOpts));
            target.dispatchEvent(new MouseEvent('mouseup', mouseOpts));
        } catch (e) {}

        if (typeof target.click === 'function') {
            target.click();
        }
    }

    function smartClick(el) {
        if (!el || !isElementRendered(el)) return false;

        if (isElementDisabled(el)) {
            return false;
        }

        if (document.activeElement && document.activeElement.tagName === 'INPUT') {
            document.activeElement.blur();
        }

        ensureInViewport(el);

        const rect = el.getBoundingClientRect();
        const cx = rect.left + rect.width / 2;
        const cy = rect.top + rect.height / 2;

        if (panel) panel.style.pointerEvents = 'none';
        try {
            dispatchAllClickEvents(el, cx, cy);

            const hitEl = document.elementFromPoint(cx, cy);
            if (hitEl && hitEl !== el && !hitEl.closest('#meta-auto-float-box')) {
                const wrapper = hitEl.closest('[role="button"], [role="link"], [role="radio"], [role="menuitem"], label, button, a, [tabindex]') || hitEl;
                if (wrapper !== el) {
                    dispatchAllClickEvents(wrapper, cx, cy);
                }
            }
        } finally {
            if (panel) panel.style.pointerEvents = 'auto';
        }
        return true;
    }

    function triggerSelfieUploadImageClick() {
        const uploadLabel = findClickableByText('upload image') || findClickableByText('upload photo');
        const fileInput = document.querySelector('input[type="file"]');
        let clicked = false;

        if (uploadLabel) {
            ensureInViewport(uploadLabel);
            const r = uploadLabel.getBoundingClientRect();
            const cx = r.left + r.width / 2;
            const cy = r.top + r.height / 2;
            const vv = window.visualViewport;
            const vvW = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 360);
            const vvL = (vv && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
            const vvT = (vv && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;

            try {
                if (window.AndroidBridge && typeof window.AndroidBridge.nativeTapCss === 'function') {
                    window.AndroidBridge.nativeTapCss(cx, cy, vvW, vvL, vvT);
                    clicked = true;
                }
            } catch (e) {}

            if (!clicked && smartClick(uploadLabel)) {
                clicked = true;
            }
        }

        if (!clicked && fileInput && !fileInput.disabled) {
            try {
                fileInput.click();
                clicked = true;
            } catch (e) {}
        }

        return clicked;
    }

    function clickRandomEmailRowOnContactInfo() {
        const emailRegex = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}${'$'}/;
        const candidates = document.querySelectorAll('span, div, p, a, button, [role="button"], [role="link"]');
        let emailLeaf = null;

        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            if (!isElementRendered(el)) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
            if (emailRegex.test(txt)) {
                emailLeaf = el;
            }
        }

        if (!emailLeaf) return false;

        const rowContainer = emailLeaf.closest('[role="button"], [role="link"], button, a, [tabindex]') ||
                             (emailLeaf.parentElement ? emailLeaf.parentElement.parentElement : emailLeaf);

        if (document.activeElement && document.activeElement.tagName === 'INPUT') {
            document.activeElement.blur();
        }

        ensureInViewport(rowContainer);

        const rowRect = rowContainer.getBoundingClientRect();
        const rightArrowX = Math.min(rowRect.right - 22, rowRect.left + rowRect.width * 0.88);
        const centerX = rowRect.left + rowRect.width * 0.45;
        const rowY = rowRect.top + rowRect.height / 2;

        if (panel) panel.style.pointerEvents = 'none';
        try {
            dispatchAllClickEvents(emailLeaf, centerX, rowY);
            dispatchAllClickEvents(rowContainer, rightArrowX, rowY);

            const hitRight = document.elementFromPoint(rightArrowX, rowY);
            if (hitRight && !hitRight.closest('#meta-auto-float-box')) {
                dispatchAllClickEvents(hitRight, rightArrowX, rowY);
                const hitWrapper = hitRight.closest('[role="button"], [role="link"], button, a, [tabindex]');
                if (hitWrapper && hitWrapper !== hitRight) {
                    dispatchAllClickEvents(hitWrapper, rightArrowX, rowY);
                }
            }
        } finally {
            if (panel) panel.style.pointerEvents = 'auto';
        }
        return true;
    }

    function selectSmsOrWhatsappOption() {
        const candidates = document.querySelectorAll('span, div, p, label, [role="radio"], [role="button"]');
        let labelMatch = null;
        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if (txt === 'sms or whatsapp' && isElementRendered(el)) {
                labelMatch = el;
            }
        }
        if (!labelMatch) return false;

        const rowContainer = labelMatch.closest('[role="radio"], label, [role="button"], [tabindex]') ||
                             (labelMatch.parentElement ? labelMatch.parentElement.parentElement : labelMatch);

        ensureInViewport(rowContainer);

        const rowRect = rowContainer.getBoundingClientRect();
        const rightRadioX = rowRect.right - 26;
        const centerX = rowRect.left + rowRect.width * 0.4;
        const rowY = rowRect.top + rowRect.height / 2;

        if (panel) panel.style.pointerEvents = 'none';
        try {
            dispatchAllClickEvents(labelMatch, centerX, rowY);
            dispatchAllClickEvents(rowContainer, rightRadioX, rowY);

            const hitRadio = document.elementFromPoint(rightRadioX, rowY);
            if (hitRadio && !hitRadio.closest('#meta-auto-float-box')) {
                dispatchAllClickEvents(hitRadio, rightRadioX, rowY);
            }

            const radioInput = rowContainer.querySelector('input[type="radio"]');
            if (radioInput) {
                dispatchAllClickEvents(radioInput, rightRadioX, rowY);
            }
        } finally {
            if (panel) panel.style.pointerEvents = 'auto';
        }
        return true;
    }

    function isSmsOrWhatsappChecked() {
        const radios = document.querySelectorAll('[role="radio"], input[type="radio"]');
        for (const r of radios) {
            if (r.closest('#meta-auto-float-box')) continue;
            const container = r.closest('[role="radio"], label, div') || r.parentElement;
            const txt = container ? (container.innerText || container.textContent || '').toLowerCase() : '';
            if (txt.includes('sms or whatsapp')) {
                if (r.getAttribute('aria-checked') === 'true' || r.checked === true) {
                    return true;
                }
            }
        }
        return false;
    }

    function clickSavedProfileCardArrow() {
        const useAnotherBtn = findClickableByText('use another profile') || findClickableByText('use another account');
        if (!useAnotherBtn) return false;

        ensureInViewport(useAnotherBtn);
        const btnRect = useAnotherBtn.getBoundingClientRect();
        if (btnRect.top <= 60) return false;

        let targetCard = null;
        let bestScore = -1;

        const candidates = document.querySelectorAll('[role="button"], button, a, [tabindex], div');
        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            if (el === useAnotherBtn || el.contains(useAnotherBtn) || useAnotherBtn.contains(el)) continue;
            if (!isElementRendered(el)) continue;

            const r = el.getBoundingClientRect();
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
            const lower = txt.toLowerCase();

            if (r.bottom > btnRect.top + 4) continue;
            if (btnRect.top - r.bottom > 110) continue;
            if (r.width < 200 || r.height < 40 || r.height > 140) continue;
            if (lower.includes('welcome to muse') || lower.includes('log in with your meta account')) continue;
            if (lower.includes('use another')) continue;
            if (!txt) continue;

            const isInteractive = el.getAttribute('role') === 'button' || el.tagName === 'BUTTON' || el.tagName === 'A' || el.hasAttribute('tabindex');
            const score = (isInteractive ? 1000 : 0) + r.width - Math.abs(r.height - 68);
            if (score > bestScore) {
                bestScore = score;
                targetCard = el;
            }
        }

        if (document.activeElement && document.activeElement.tagName === 'INPUT') {
            document.activeElement.blur();
        }

        const cardRect = targetCard ? targetCard.getBoundingClientRect() : {
            left: btnRect.left,
            right: btnRect.right,
            width: btnRect.width,
            top: btnRect.top - 78,
            height: 64
        };

        const arrowX = Math.min(cardRect.right - 24, cardRect.left + cardRect.width * 0.88);
        const centerX = cardRect.left + cardRect.width * 0.45;
        const cardY = cardRect.top + cardRect.height / 2;

        if (panel) panel.style.pointerEvents = 'none';
        try {
            const hitAtArrow = document.elementFromPoint(arrowX, cardY);
            if (hitAtArrow && !hitAtArrow.closest('#meta-auto-float-box')) {
                dispatchAllClickEvents(hitAtArrow, arrowX, cardY);
                const hitWrapper = hitAtArrow.closest('[role="button"], [role="link"], button, a, [tabindex]');
                if (hitWrapper && hitWrapper !== hitAtArrow) {
                    dispatchAllClickEvents(hitWrapper, arrowX, cardY);
                }
            }

            if (targetCard) {
                dispatchAllClickEvents(targetCard, arrowX, cardY);
                dispatchAllClickEvents(targetCard, centerX, cardY);
            }
        } finally {
            if (panel) panel.style.pointerEvents = 'auto';
        }

        return true;
    }

    function clickEditEmailLink() {
        const candidates = document.querySelectorAll('a, span, div, button, [role="button"], [role="link"]');
        let innerMatch = null;

        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if ((txt === 'edit mobile number or email address' || txt === 'edit mobile number or email' || (txt.startsWith('edit mobile number') && txt.length < 45)) && isElementRendered(el)) {
                innerMatch = el;
            }
        }

        if (!innerMatch) return false;

        if (document.activeElement && document.activeElement.tagName === 'INPUT') {
            document.activeElement.blur();
        }

        ensureInViewport(innerMatch);

        const rects = Array.from(innerMatch.getClientRects()).filter((r) => r.width > 5 && r.height > 5);
        let targetRect = innerMatch.getBoundingClientRect();
        if (rects.length > 0) {
            targetRect = rects[0];
        }

        const cx = targetRect.left + Math.min(targetRect.width / 2, 30);
        const cy = targetRect.top + targetRect.height / 2;

        if (panel) panel.style.pointerEvents = 'none';
        try {
            dispatchAllClickEvents(innerMatch, cx, cy);

            const hitEl = document.elementFromPoint(cx, cy);
            if (hitEl && hitEl !== innerMatch && !hitEl.closest('#meta-auto-float-box')) {
                dispatchAllClickEvents(hitEl, cx, cy);
            }

            const wrapper = innerMatch.closest('a, [role="button"], [role="link"], button, [tabindex]');
            if (wrapper && wrapper !== innerMatch) {
                dispatchAllClickEvents(wrapper, cx, cy);
            }
        } finally {
            if (panel) panel.style.pointerEvents = 'auto';
        }

        return true;
    }

    function findClickableByText(textLower) {
        const candidates = document.querySelectorAll('button, a, [role="button"], [role="link"], [role="option"], [role="menuitem"], span, div, p');
        let bestMatch = null;
        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if (txt === textLower && isElementRendered(el)) {
                bestMatch = el;
            }
        }
        if (!bestMatch) return null;
        return bestMatch.closest('button, a, [role="button"], [role="link"], [role="option"], [role="menuitem"], [tabindex]') || bestMatch;
    }

    function getAllVisibleTextInputs() {
        const inputs = document.querySelectorAll('input[type="text"], input[type="email"], input[type="tel"], input[type="number"], input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="file"])');
        const list = [];
        for (const inp of inputs) {
            if (inp.closest('#meta-auto-float-box')) continue;
            if (!inp.disabled && isElementRendered(inp)) {
                list.push(inp);
            }
        }
        return list;
    }

    function findNameOptionalInput() {
        const visibleInputs = getAllVisibleTextInputs();
        for (const inp of visibleInputs) {
            const labelInfo = (
                (inp.getAttribute('aria-label') || '') + ' ' +
                (inp.getAttribute('placeholder') || '') + ' ' +
                (inp.parentElement ? inp.parentElement.innerText : '')
            ).toLowerCase();

            if (labelInfo.includes('name') && !labelInfo.includes('username')) {
                return inp;
            }
        }
        if (visibleInputs.length >= 2) {
            return visibleInputs[1];
        }
        return null;
    }

    function findVisiblePasswordInput() {
        const inputs = document.querySelectorAll('input[type="password"]');
        for (const inp of inputs) {
            if (inp.closest('#meta-auto-float-box')) continue;
            if (!inp.disabled && isElementRendered(inp)) {
                return inp;
            }
        }
        return null;
    }

    function findYearTrigger() {
        const all = document.querySelectorAll('[role="button"], [role="combobox"], button, div, span');
        let best = null;
        for (const el of all) {
            if (el.closest('#meta-auto-float-box')) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if ((txt === 'year 2026' || txt === '2026') && isElementRendered(el)) {
                best = el;
            }
        }
        if (!best) return null;
        return best.closest('[role="button"], [role="combobox"], button, [tabindex]') || best;
    }

    function findYearOption(yearStr) {
        const all = document.querySelectorAll('[role="option"], [role="menuitem"], [role="button"], li, div, span');
        let match = null;
        for (const el of all) {
            if (el.closest('#meta-auto-float-box')) continue;
            const txt = (el.innerText || el.textContent || '').trim();
            if (txt === yearStr && isElementRendered(el)) {
                match = el;
            }
        }
        if (!match) return null;
        return match.closest('[role="option"], [role="menuitem"], [role="button"], li, [tabindex]') || match;
    }

    function isPageContentReady() {
        if (document.readyState !== 'complete') return false;
        const body = document.body;
        if (!body) return false;
        const text = (body.innerText || '').replace(/\s+/g, ' ').trim();
        if (text.length < 15) return false;
        if (pageReadyAt === 0) {
            pageReadyAt = Date.now();
        }
        return true;
    }

    function triggerNextRefresh(nextCount) {
        if (isReloadingPage) return;
        isReloadingPage = true;
        setState({
            refreshCount: nextCount,
            stepDone: `Refresh ${'$'}{nextCount}/2...`
        });
        setTimeout(() => {
            window.location.reload();
        }, 500);
    }

    async function handleTotpCodeFillAndNext(codeInput, secretKey) {
        if (isGeneratingTotp) return;
        isGeneratingTotp = true;
        try {
            const cleanSecret = String(secretKey || '').replace(/\s+/g, '');
            const code = await generateTotpCode(cleanSecret);
            if (!code || code.length !== 6) {
                setState({ stepDone: 'Bad 2FA Key!' });
                return;
            }

            if (codeInput.value !== code) {
                fillReactInput(codeInput, code);
                codeInput.blur();
                readyAt = Date.now();
                setState({ stepDone: '2FA Code: ' + code });
                return;
            }

            const now = Date.now();
            if (readyAt === 0) {
                readyAt = now;
                return;
            }
            if (now - readyAt < 550) {
                return;
            }

            const nextBtn = findClickableByText('next');
            if (nextBtn && now - lastClickAt > 1600) {
                if (smartClick(nextBtn)) {
                    lastClickAt = now;
                    setState({
                        totpCodeSubmitted: true,
                        totpNextClickedAt: now,
                        totpTransitionedAt: 0,
                        stepDone: 'Verifying 2FA...'
                    });
                }
            }
        } finally {
            isGeneratingTotp = false;
        }
    }

    async function startMultiOriginDataCleanup(saveCompleted) {
        const st = getState();
        if (st.pendingMetaClear || isClearingData) return;

        if (saveCompleted) {
            recordCompletedAccountToBatch(st);
        }

        setState(Object.assign(getDefaultState(), {
            running: true,
            pendingMetaClear: true,
            stepDone: 'Clearing Web...'
        }));

        await clearCurrentOriginData({ preserveTempMail: false });

        try {
            window.location.replace(META_HOME_URL);
        } catch (e) {
            window.location.href = META_HOME_URL;
        }
    }

    async function startBusinessRedirectWithCleanup() {
        const st = getState();
        if (st.pendingBusinessClear || st.pendingMetaClear || isClearingData) return;

        const savedMail = st.tempEmail || getSavedTempMail();
        const savedSid = st.sidToken || getSavedSidToken();
        if (savedMail) setSavedTempMail(savedMail);
        if (savedSid) setSavedSidToken(savedSid);

        setState(Object.assign(getDefaultState(), {
            running: true,
            pendingBusinessClear: true,
            museBusinessPhase: true,
            tempEmail: savedMail,
            sidToken: savedSid,
            stepDone: 'Clearing -> Biz...'
        }));

        await clearCurrentOriginData({ preserveTempMail: true });

        try {
            window.location.replace(MUSE_BUSINESS_URL);
        } catch (e) {
            window.location.href = MUSE_BUSINESS_URL;
        }
    }

    let panel, toggleBtn, statusText, pwInput, batchBox, totalCountLine, copyBatchBtn;
    let savedRight = '14px';
    let savedBottom = '135px';

    function enforcePanelVisibilityStyles(el) {
        if (!el) return;
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.isMultiTabMode === 'function' && window.AndroidBridge.isMultiTabMode()) {
                el.style.setProperty('display', 'none', 'important');
                return;
            }
        } catch (e) {}
        el.style.setProperty('position', 'fixed', 'important');
        el.style.setProperty('bottom', savedBottom, 'important');
        el.style.setProperty('right', savedRight, 'important');
        el.style.setProperty('z-index', '2147483647', 'important');
        el.style.setProperty('display', 'flex', 'important');
        el.style.setProperty('visibility', 'visible', 'important');
        el.style.setProperty('opacity', '1', 'important');
        el.style.setProperty('pointer-events', 'auto', 'important');
    }

    function setupPersistenceObservers() {
        if (domObserverStarted) return;
        const root = document.documentElement || document;
        if (!root || typeof MutationObserver !== 'function') return;

        domObserverStarted = true;
        const observer = new MutationObserver(() => {
            const existing = document.getElementById('meta-auto-float-box');
            if (!existing || !existing.isConnected) {
                createFloatingUI();
            } else {
                enforcePanelVisibilityStyles(existing);
            }
        });

        try {
            observer.observe(root, { childList: true, subtree: true });
        } catch (e) {
            domObserverStarted = false;
        }
    }

    function createFloatingUI() {
        setupPersistenceObservers();

        const mountTarget = document.documentElement || document.body;
        if (!mountTarget) return;

        const existing = document.getElementById('meta-auto-float-box');
        if (existing) {
            if (!existing.isConnected) {
                existing.remove();
            } else {
                if (document.documentElement && existing.parentElement !== document.documentElement) {
                    document.documentElement.appendChild(existing);
                }
                enforcePanelVisibilityStyles(existing);
                updateUI();
                return;
            }
        }

        panel = document.createElement('div');
        panel.id = 'meta-auto-float-box';
        Object.assign(panel.style, {
            background: 'rgba(17, 24, 39, 0.96)',
            color: '#fff',
            padding: '8px 10px',
            borderRadius: '14px',
            boxShadow: '0 6px 20px rgba(0,0,0,0.45)',
            border: '1px solid rgba(255,255,255,0.18)',
            fontFamily: 'system-ui, -apple-system, sans-serif',
            fontSize: '12px',
            flexDirection: 'column',
            gap: '6px',
            userSelect: 'none',
            touchAction: 'none',
            minWidth: '185px',
            maxWidth: '240px',
            boxSizing: 'border-box'
        });
        enforcePanelVisibilityStyles(panel);

        const topRow = document.createElement('div');
        Object.assign(topRow.style, {
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: '8px'
        });

        toggleBtn = document.createElement('button');
        Object.assign(toggleBtn.style, {
            border: 'none',
            borderRadius: '8px',
            padding: '5px 10px',
            fontWeight: '700',
            fontSize: '12px',
            color: '#fff',
            cursor: 'pointer',
            flexShrink: '0'
        });

        toggleBtn.addEventListener('click', async (e) => {
            e.stopPropagation();
            readyAt = 0;
            lastClickAt = 0;
            lastInboxCheckAt = 0;
            lastRedirectAt = 0;
            pageReadyAt = 0;
            isGeneratingTempMail = false;
            isCheckingInbox = false;
            isReloadingPage = false;
            isGeneratingTotp = false;
            isClearingData = false;
            recaptchaContinueClickedOnPage = false;

            const cur = getState();
            if (cur.running) {
                const total = getBatchAccounts().length;
                setState({
                    running: false,
                    stepDone: total > 0 ? `Stopped (${'$'}{total})` : 'Stopped'
                });
            } else {
                const host = location.hostname;
                const path = location.pathname;
                const isMetaLoginHome = (host.includes('meta.ai') && !host.includes('auth.meta.com')) &&
                                        Boolean(findClickableByText('log in'));

                if (isMetaLoginHome) {
                    saveBatchAccounts([]);
                    await clearCurrentOriginData({ preserveTempMail: false });
                    setState(Object.assign(getDefaultState(), {
                        running: true,
                        stepDone: 'Batch Started...'
                    }));
                } else {
                    const isBizUrl = host.includes('muse.ai') && path.includes('/business');
                    setState({
                        running: true,
                        pendingMetaClear: false,
                        pendingBusinessClear: false,
                        twoFactorOpenAttempts: 0,
                        twoFactorOpeningStartedAt: 0,
                        postOtpDetectedAt: 0,
                        businessEmailSubmitted: false,
                        businessUsePwClicked: false,
                        businessPwSubmitted: false,
                        businessPwSubmittedAt: 0,
                        refreshCount: 0,
                        museBusinessPhase: isBizUrl ? true : cur.museBusinessPhase,
                        stepDone: 'Resuming...'
                    });
                }
            }
        });

        statusText = document.createElement('span');
        Object.assign(statusText.style, {
            fontSize: '11px',
            color: '#93c5fd',
            fontWeight: '500',
            whiteSpace: 'nowrap'
        });

        pwInput = document.createElement('input');
        pwInput.type = 'text';
        pwInput.placeholder = 'Set Password...';
        pwInput.value = getSavedPassword();
        Object.assign(pwInput.style, {
            width: '100%',
            boxSizing: 'border-box',
            padding: '5px 8px',
            borderRadius: '7px',
            border: '1px solid rgba(255,255,255,0.22)',
            background: 'rgba(255,255,255,0.1)',
            color: '#fff',
            fontSize: '11px',
            outline: 'none',
            userSelect: 'text',
            touchAction: 'auto'
        });

        pwInput.addEventListener('input', (e) => {
            e.stopPropagation();
            setSavedPassword(pwInput.value);
        });
        pwInput.addEventListener('click', (e) => e.stopPropagation());
        pwInput.addEventListener('touchstart', (e) => e.stopPropagation(), { passive: true });

        batchBox = document.createElement('div');
        Object.assign(batchBox.style, {
            display: 'none',
            flexDirection: 'column',
            gap: '5px',
            fontSize: '11px',
            color: '#e5e7eb',
            background: 'rgba(34, 197, 94, 0.14)',
            border: '1px solid rgba(34, 197, 94, 0.38)',
            borderRadius: '8px',
            padding: '6px 8px'
        });

        totalCountLine = document.createElement('div');
        Object.assign(totalCountLine.style, {
            color: '#86efac',
            fontWeight: '700',
            fontSize: '11.5px',
            textAlign: 'center'
        });

        copyBatchBtn = document.createElement('button');
        copyBatchBtn.textContent = '📋 Copy All';
        Object.assign(copyBatchBtn.style, {
            border: 'none',
            borderRadius: '6px',
            padding: '6px 8px',
            background: '#16a34a',
            color: '#fff',
            fontWeight: '700',
            fontSize: '11px',
            cursor: 'pointer',
            width: '100%'
        });

        copyBatchBtn.addEventListener('click', (e) => {
            e.stopPropagation();
            const list = getBatchAccounts();
            if (!list.length) return;

            const sheetPayload = list
                .map((acc) => `${'$'}{acc.number}\t${'$'}{acc.password}\t${'$'}{acc.secretKey}`)
                .join('\n');

            if (copyTextReliable(sheetPayload)) {
                copyBatchBtn.textContent = `✅ Copied (${'$'}{list.length})!`;
                copyBatchBtn.style.background = '#0284c7';
                setTimeout(() => {
                    if (copyBatchBtn) {
                        const latestCount = getBatchAccounts().length;
                        copyBatchBtn.textContent = `📋 Copy All (${'$'}{latestCount})`;
                        copyBatchBtn.style.background = '#16a34a';
                    }
                }, 1500);
            }
        });
        copyBatchBtn.addEventListener('touchstart', (e) => e.stopPropagation(), { passive: true });

        batchBox.appendChild(totalCountLine);
        batchBox.appendChild(copyBatchBtn);

        topRow.appendChild(toggleBtn);
        topRow.appendChild(statusText);
        panel.appendChild(topRow);
        panel.appendChild(pwInput);
        panel.appendChild(batchBox);
        mountTarget.appendChild(panel);

        let dragging = false, startX = 0, startY = 0, origRight = 14, origBottom = 135;
        panel.addEventListener('touchstart', (e) => {
            if (e.target === toggleBtn || e.target === pwInput || e.target === copyBatchBtn) return;
            dragging = true;
            startX = e.touches[0].clientX;
            startY = e.touches[0].clientY;
            origRight = parseInt(savedRight, 10) || 14;
            origBottom = parseInt(savedBottom, 10) || 135;
        }, { passive: true });

        panel.addEventListener('touchmove', (e) => {
            if (!dragging) return;
            const dx = startX - e.touches[0].clientX;
            const dy = startY - e.touches[0].clientY;
            savedRight = Math.max(6, origRight + dx) + 'px';
            savedBottom = Math.max(6, origBottom + dy) + 'px';
            panel.style.setProperty('right', savedRight, 'important');
            panel.style.setProperty('bottom', savedBottom, 'important');
        }, { passive: true });

        panel.addEventListener('touchend', () => { dragging = false; });

        updateUI();
    }

    function updateUI() {
        const box = document.getElementById('meta-auto-float-box') || panel;
        if (!box) return;
        const btn = toggleBtn || box.querySelector('button');
        const stSpan = statusText || box.querySelector('span');
        const inp = pwInput || box.querySelector('input');
        if (!btn || !stSpan) return;

        const st = getState();
        const batchList = getBatchAccounts();
        const totalDone = batchList.length;

        if (st.running) {
            btn.textContent = '⏹ Stop';
            btn.style.background = '#ef4444';
            const stepLabel = st.stepDone ? st.stepDone : 'Running...';
            stSpan.textContent = totalDone > 0 ? `[${'$'}{totalDone}] ${'$'}{stepLabel}` : stepLabel;

            if (batchBox) {
                batchBox.style.display = 'none';
            }
        } else {
            btn.textContent = '▶ Start';
            btn.style.background = '#2563eb';
            stSpan.textContent = st.stepDone ? st.stepDone : 'Ready';

            if (batchBox && totalCountLine && copyBatchBtn) {
                if (totalDone > 0) {
                    batchBox.style.display = 'flex';
                    totalCountLine.textContent = `Total Created: ${'$'}{totalDone}`;
                    if (!copyBatchBtn.textContent.startsWith('✅')) {
                        copyBatchBtn.textContent = `📋 Copy All (${'$'}{totalDone})`;
                    }
                } else {
                    batchBox.style.display = 'none';
                }
            }
        }

        if (inp && document.activeElement !== inp) {
            const saved = getSavedPassword();
            if (inp.value !== saved) {
                inp.value = saved;
            }
        }
    }

    let autoSelfieTappedOnce = false;
    function runAutomation() {
        createFloatingUI();
        const st = getState();
        if (st.pendingMetaClear || st.pendingBusinessClear || isClearingData) return;

        if (!st.running) {
            const bTxt = document.body ? (document.body.innerText || '').toLowerCase() : '';
            if (isPageContentReady() && bTxt.includes('upload a verification selfie') && !autoSelfieTappedOnce) {
                const fi = document.querySelector('input[type="file"]');
                const hasF = Boolean(fi && fi.files && fi.files.length > 0);
                if (!hasF && Date.now() - pageReadyAt >= 600) {
                    if (triggerSelfieUploadImageClick()) {
                        autoSelfieTappedOnce = true;
                    }
                }
            }
            return;
        }

        const host = location.hostname;
        const path = location.pathname;
        const body = document.body;
        const bodyText = body ? (body.innerText || '') : '';
        const bodyLower = bodyText.toLowerCase();

        if (!isPageContentReady()) {
            if (bodyText.trim().length >= 15) {
                if (bodyLower.includes('access denied') || bodyLower.includes('not allowed to access this page')) {
                    startMultiOriginDataCleanup(false);
                    return;
                }
                if (hasCardVerificationBlock(bodyLower)) {
                    startMultiOriginDataCleanup(false);
                    return;
                }
                if (hasCodeEntryCaptcha(bodyLower)) {
                    resetTwoFactorAttemptsIfActive(st);
                    if (st.stepDone !== 'Captcha: Enter Code') {
                        setState({ stepDone: 'Captcha: Enter Code' });
                    }
                    return;
                }
                if (host.includes('accountscenter.meta.com') && (
                    bodyLower.includes("this page isn't available") ||
                    bodyLower.includes("page isn't available") ||
                    bodyLower.includes("can't make this change at the moment")
                )) {
                    startMultiOriginDataCleanup(false);
                    return;
                }
            }

            if (host.includes('accountscenter.meta.com') && Number(st.twoFactorOpenAttempts || 0) > 0) {
                const now = Date.now();
                const startedAt = Number(st.twoFactorOpeningStartedAt || scriptBootAt);
                const stuckElapsed = Math.max(now - startedAt, now - scriptBootAt);
                const attempts = Number(st.twoFactorOpenAttempts || 1);
                if (stuckElapsed >= TWO_FA_MAX_STUCK_MS) {
                    if (attempts < MAX_TWO_FA_OPEN_ATTEMPTS) {
                        const nextAttempt = attempts + 1;
                        lastRedirectAt = 0;
                        navigateToUrl(TWO_FACTOR_URL, `Retry 2FA (${'$'}{nextAttempt}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`, {
                            twoFactorOpenAttempts: nextAttempt,
                            twoFactorOpeningStartedAt: now
                        }, TWO_FA_OPEN_TIMEOUT_MS);
                    } else {
                        startMultiOriginDataCleanup(false);
                    }
                } else {
                    const loadLabel = `Loading 2FA (${'$'}{attempts}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`;
                    if (st.stepDone !== loadLabel) {
                        setState({ stepDone: loadLabel });
                    }
                }
            }
            return;
        }

        const allowCookiesBtn = findClickableByText('allow all cookies');
        if (allowCookiesBtn) {
            const now = Date.now();
            if (now - lastClickAt > 1200) {
                if (smartClick(allowCookiesBtn)) {
                    lastClickAt = now;
                    setState({ stepDone: 'Allowed Cookies' });
                }
            }
            return;
        }

        if (bodyLower.includes('save your login info') || bodyLower.includes("we'll save the login info")) {
            const notNowBtn = findClickableByText('not now');
            if (notNowBtn) {
                const now = Date.now();
                if (now - lastClickAt > 1200) {
                    if (smartClick(notNowBtn)) {
                        lastClickAt = now;
                        setState({ stepDone: 'Clicked Not Now' });
                    }
                }
                return;
            }
        }

        if (
            bodyLower.includes('access denied') ||
            bodyLower.includes('not allowed to access this page')
        ) {
            startMultiOriginDataCleanup(false);
            return;
        }

        if (hasCardVerificationBlock(bodyLower)) {
            startMultiOriginDataCleanup(false);
            return;
        }

        const isMuseOtpScreenNow = bodyText.includes('Enter your code to sign up') ||
                                   bodyText.includes('Enter your code') ||
                                   bodyText.includes('6-digit code');
        const visiblePasswordNow = findVisiblePasswordInput();
        const visibleTextInputsNow = getAllVisibleTextInputs();
        const continueBtnNow = findClickableByText('continue');
        const isMuseLoginInputNow = host.includes('muse.ai') && Boolean(
            visibleTextInputsNow[0] && (continueBtnNow || bodyLower.includes('log in or create an account') || bodyLower.includes('continue with email'))
        );
        const isCheckEmailsLoginNow = bodyLower.includes('enter password instead');
        const isSavedAccountNow = bodyLower.includes('use another profile') ||
                                  bodyLower.includes('use another account') ||
                                  bodyLower.includes('welcome to muse') ||
                                  bodyLower.includes('log in with your meta account');
        const isHumanCheckpointPage = bodyLower.includes("confirm that you're human") ||
                                      bodyLower.includes('confirm that you are human') ||
                                      bodyLower.includes("confirm that you\u2019re human") ||
                                      bodyLower.includes("confirm you're human") ||
                                      bodyLower.includes('confirm you are human') ||
                                      bodyLower.includes("confirm you\u2019re human");
        const isCodeCaptchaNow = hasCodeEntryCaptcha(bodyLower, visibleTextInputsNow);
        const isSelfiePageNow = bodyLower.includes('upload a verification selfie');

        if (isCodeCaptchaNow) {
            resetTwoFactorAttemptsIfActive(st);
            readyAt = 0;
            if (st.stepDone !== 'Captcha: Enter Code') {
                setState({ stepDone: 'Captcha: Enter Code' });
            }
            return;
        }

        if (
            !st.museBusinessPhase &&
            st.otpSubmitted &&
            !host.includes('accountscenter.meta.com') &&
            !path.includes('/business') &&
            !isMuseOtpScreenNow &&
            !isMuseLoginInputNow &&
            !visiblePasswordNow &&
            !isCheckEmailsLoginNow &&
            !isSavedAccountNow &&
            !isHumanCheckpointPage &&
            !isCodeCaptchaNow &&
            !isSelfiePageNow &&
            !isLoadingSpinnerVisible()
        ) {
            const now = Date.now();
            if (!st.postOtpDetectedAt) {
                setState({
                    postOtpDetectedAt: now,
                    twoFactorOpenAttempts: 0,
                    twoFactorOpeningStartedAt: 0,
                    stepDone: 'OTP Done! Wait...'
                });
                return;
            }
            if (now - st.postOtpDetectedAt >= MUSE_POST_OTP_CLEAR_WAIT_MS) {
                startBusinessRedirectWithCleanup();
            }
            return;
        }

        const isHumanAccountContinuePage = isHumanCheckpointPage && (
            bodyLower.includes("human to use your account") ||
            bodyLower.includes("use your account")
        );
        if (isHumanAccountContinuePage) {
            resetTwoFactorAttemptsIfActive(st);
            const refreshCount = Number(st.refreshCount || 0);
            if (refreshCount < 1) {
                if (Date.now() - pageReadyAt >= 800) {
                    if (!isReloadingPage) {
                        isReloadingPage = true;
                        setState({
                            refreshCount: 1,
                            stepDone: 'Auto Reload...'
                        });
                        setTimeout(() => {
                            window.location.reload();
                        }, 400);
                    }
                }
                return;
            }
            const continueBtn = findClickableByText('continue');
            if (continueBtn && !isElementDisabled(continueBtn)) {
                const now = Date.now();
                if (now - lastClickAt > 1500) {
                    let tapped = false;
                    try {
                        if (window.AndroidBridge && typeof window.AndroidBridge.nativeTapCss === 'function') {
                            ensureInViewport(continueBtn);
                            const r = continueBtn.getBoundingClientRect();
                            const vv = window.visualViewport;
                            const vvW = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 360);
                            const vvL = (vv && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
                            const vvT = (vv && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;
                            window.AndroidBridge.nativeTapCss(r.left + r.width / 2, r.top + r.height / 2, vvW, vvL, vvT);
                            tapped = true;
                        }
                    } catch (e) {}
                    if (smartClick(continueBtn) || tapped) {
                        lastClickAt = now;
                        setState({ stepDone: 'Human Continue' });
                    }
                }
            }
            return;
        }

        const isRecaptchaPage = isHumanCheckpointPage && (
            bodyLower.includes('recaptcha') ||
            Boolean(document.querySelector('iframe[src*="recaptcha"], textarea[name="g-recaptcha-response"], input[name="g-recaptcha-response"]'))
        );
        if (isRecaptchaPage) {
            resetTwoFactorAttemptsIfActive(st);
            const continueBtn = findClickableByText('continue');
            const solved = isRecaptchaSolved() || Boolean(continueBtn && !isElementDisabled(continueBtn));
            if (solved && continueBtn && !isElementDisabled(continueBtn) && !recaptchaContinueClickedOnPage) {
                const now = Date.now();
                if (now - lastClickAt > 1200) {
                    if (smartClick(continueBtn)) {
                        lastClickAt = now;
                        recaptchaContinueClickedOnPage = true;
                        setState({ stepDone: 'Captcha Continue' });
                    }
                }
            } else if (st.stepDone !== 'Human Check' && st.stepDone !== 'Captcha Continue') {
                setState({ stepDone: 'Human Check' });
            }
            return;
        }

        if (isHumanCheckpointPage) {
            resetTwoFactorAttemptsIfActive(st);
            const refreshCount = Number(st.refreshCount || 0);
            if (!st.clickedFinalLogin && refreshCount < 2) {
                if (Date.now() - pageReadyAt >= (refreshCount === 1 ? SECOND_REFRESH_WAIT_MS : 1000)) {
                    triggerNextRefresh(refreshCount + 1);
                }
            } else if (st.stepDone !== 'Human Check') {
                setState({ stepDone: 'Human Check' });
            }
            return;
        }

        const isMetaQuestAccountPage = !host.includes('meta.ai') &&
                                       !host.includes('accountscenter.meta.com') &&
                                       (bodyLower.includes('password, security, personal details') ||
                                        bodyLower.includes('cross-profile experiences'));
        const isMuseWaitlistOrAgePage = !host.includes('accountscenter.meta.com') && (
            bodyLower.includes('join the waitlist for muse') ||
            bodyLower.includes("isn't available in your country") ||
            bodyLower.includes('confirm your age') ||
            bodyLower.includes('choose a secure way to confirm your age') ||
            isMetaQuestAccountPage
        );
        if (isMuseWaitlistOrAgePage) {
            handleTwoFactorNavigation(`Opening 2FA (1/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`);
            return;
        }

        if (host.includes('accountscenter.meta.com')) {
            const has2faError = bodyLower.includes("this page isn't available") ||
                                bodyLower.includes("page isn't available") ||
                                bodyLower.includes("can't make this change at the moment");
            if (has2faError) {
                startMultiOriginDataCleanup(false);
                return;
            }

            if (isLoadingSpinnerVisible()) {
                const now = Date.now();
                const startedAt = Number(st.twoFactorOpeningStartedAt || scriptBootAt);
                const attempts = Number(st.twoFactorOpenAttempts || 1);
                if (Number(st.twoFactorOpenAttempts || 0) > 0 && now - startedAt >= TWO_FA_MAX_STUCK_MS) {
                    if (attempts < MAX_TWO_FA_OPEN_ATTEMPTS) {
                        const nextAttempt = attempts + 1;
                        lastRedirectAt = 0;
                        navigateToUrl(TWO_FACTOR_URL, `Retry 2FA (${'$'}{nextAttempt}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`, {
                            twoFactorOpenAttempts: nextAttempt,
                            twoFactorOpeningStartedAt: now
                        }, TWO_FA_OPEN_TIMEOUT_MS);
                    } else {
                        startMultiOriginDataCleanup(false);
                    }
                    return;
                }
                if (!st.stepDone.startsWith('Loading')) {
                    setState({ stepDone: 'Loading 2FA...' });
                }
                return;
            }

            const visibleInputs = visibleTextInputsNow;

            const returnedHomeAfterDelete = st.thirdRoundDeleteEmail &&
                                            (st.deleteConfirmClicked || st.deletePwSubmitted) &&
                                            (path === '/' || bodyLower.includes('manage your settings across your profiles')) &&
                                            !bodyLower.includes('delete email address');
            if (bodyLower.includes('email address deleted') || returnedHomeAfterDelete) {
                startMultiOriginDataCleanup(true);
                return;
            }

            if (st.thirdRoundDeleteEmail) {
                resetTwoFactorAttemptsIfActive(st);
                const pwField = visiblePasswordNow;
                if (pwField) {
                    const savedPw = getSavedPassword().trim();
                    if (savedPw.length < 6) {
                        if (st.stepDone !== 'Set PW (6+)!') {
                            setState({ stepDone: 'Set PW (6+)!' });
                        }
                        return;
                    }

                    if (pwField.value !== savedPw) {
                        if (fillReactInput(pwField, savedPw)) {
                            pwField.blur();
                            readyAt = Date.now();
                            setState({ stepDone: 'Filled Del PW' });
                        }
                        return;
                    }

                    const now = Date.now();
                    if (readyAt === 0) {
                        readyAt = now;
                        return;
                    }
                    if (now - readyAt < 550) {
                        return;
                    }

                    const continueBtn = findClickableByText('continue') || findClickableByText('next') || findClickableByText('submit');
                    if (continueBtn && (!st.deletePwSubmitted || now - lastClickAt > 1800)) {
                        if (smartClick(continueBtn)) {
                            lastClickAt = now;
                            setState({
                                deletePwSubmitted: true,
                                stepDone: 'Clicked PW Continue'
                            });
                        }
                    }
                    return;
                }

                if (bodyLower.includes('delete email address?')) {
                    const now = Date.now();
                    const deleteBtn = findClickableByText('delete');
                    if (deleteBtn && (!st.deleteConfirmClicked || now - lastClickAt > 1600)) {
                        if (smartClick(deleteBtn)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({
                                deleteConfirmClicked: true,
                                stepDone: 'Clicked Delete'
                            });
                        }
                    }
                    return;
                }

                if (bodyLower.includes('delete email address') && !bodyLower.includes('delete email address?')) {
                    const now = Date.now();
                    const delEmailOpt = findClickableByText('delete email address');
                    if (delEmailOpt && (!st.deleteEmailMenuClicked || now - lastClickAt > 1600)) {
                        if (smartClick(delEmailOpt)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({
                                deleteEmailMenuClicked: true,
                                stepDone: 'Clicked Delete Email'
                            });
                        }
                    }
                    return;
                }

                const isContactInfoList = path.includes('/youraccount/contact_points') ||
                                          bodyLower.includes('add new contact info');
                if (isContactInfoList) {
                    const now = Date.now();
                    if (!st.emailRowClicked || now - lastClickAt > 1600) {
                        if (clickRandomEmailRowOnContactInfo()) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({
                                emailRowClicked: true,
                                stepDone: 'Clicked Random Email'
                            });
                        }
                    }
                    return;
                }
            }

            if (bodyLower.includes('get your code from your authentication app')) {
                resetTwoFactorAttemptsIfActive(st);
                if (st.totpNextClickedAt > 0 && Date.now() - st.totpNextClickedAt < 4500) {
                    return;
                }

                const codeInput = visibleInputs[0] || null;
                const savedSecret = st.totpSecretKey || getSavedTotpSecret();
                if (codeInput && savedSecret) {
                    handleTotpCodeFillAndNext(codeInput, savedSecret);
                } else if (!savedSecret && st.stepDone !== 'Missing 2FA Key!') {
                    setState({ stepDone: 'Missing 2FA Key!' });
                }
                return;
            }

            if (st.totpCodeSubmitted && !st.thirdRoundDeleteEmail) {
                resetTwoFactorAttemptsIfActive(st);
                const now = Date.now();
                if (!st.totpTransitionedAt) {
                    setState({
                        totpTransitionedAt: now,
                        stepDone: '2FA Added! Wait...'
                    });
                    return;
                }
                if (now - st.totpTransitionedAt >= 1200) {
                    navigateToUrl(CONTACT_POINTS_URL, 'Opening Contact Info...', {
                        thirdRoundDeleteEmail: true,
                        emailRowClicked: false,
                        deleteEmailMenuClicked: false,
                        deleteConfirmClicked: false,
                        deletePwSubmitted: false
                    });
                }
                return;
            }

            if (bodyLower.includes('connect device')) {
                resetTwoFactorAttemptsIfActive(st);
                const nameInput = visibleInputs[0] || null;
                const chosenDeviceName = st.deviceNameFilled || generateRandomDeviceName();

                if (nameInput) {
                    if (nameInput.value !== chosenDeviceName) {
                        if (fillReactInput(nameInput, chosenDeviceName)) {
                            nameInput.blur();
                            readyAt = Date.now();
                            setState({
                                deviceNameFilled: chosenDeviceName,
                                stepDone: 'Filled Device Name'
                            });
                        }
                        return;
                    }

                    const now = Date.now();
                    if (readyAt === 0) {
                        readyAt = now;
                        return;
                    }
                    if (now - readyAt < 500) {
                        return;
                    }

                    const nextBtn = findClickableByText('next');
                    if (nextBtn && (!st.deviceNameSubmitted || now - lastClickAt > 1500)) {
                        if (smartClick(nextBtn)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({
                                deviceNameFilled: chosenDeviceName,
                                deviceNameSubmitted: true,
                                stepDone: 'Clicked Device Next'
                            });
                        }
                    }
                }
                return;
            }

            if (bodyLower.includes('instructions for setup') || bodyLower.includes('scan this barcode/qr code')) {
                resetTwoFactorAttemptsIfActive(st);

                const extractedKey = extractLoadedTotpSecret() || st.totpSecretKey || getSavedTotpSecret();
                if (!extractedKey) {
                    if (st.stepDone !== 'Waiting 2FA Key...') {
                        setState({ stepDone: 'Waiting 2FA Key...' });
                    }
                    return;
                }

                setSavedTotpSecret(extractedKey);
                if (st.totpSecretKey !== extractedKey) {
                    readyAt = Date.now();
                    setState({
                        totpSecretKey: extractedKey,
                        stepDone: 'Key Loaded!'
                    });
                    return;
                }

                const now = Date.now();
                if (now - readyAt < 450) {
                    return;
                }

                const enterCodeBtn = findClickableByText('enter code');
                if (enterCodeBtn && (!st.totpEnterCodeClicked || now - lastClickAt > 1500)) {
                    if (smartClick(enterCodeBtn)) {
                        lastClickAt = now;
                        readyAt = now;
                        setState({
                            totpSecretKey: extractedKey,
                            totpEnterCodeClicked: true,
                            stepDone: 'Clicked Enter Code'
                        });
                    }
                }
                return;
            }

            const isAddMobileModal = bodyLower.includes('add mobile number') &&
                                     visibleInputs.length > 0 &&
                                     !bodyLower.includes('add phone number');
            if (isAddMobileModal && !st.secondTwoFactorRound && !st.thirdRoundDeleteEmail) {
                resetTwoFactorAttemptsIfActive(st);
                const now = Date.now();
                if (st.contactPhoneNextClickedAt > 0 && now - st.contactPhoneNextClickedAt < 4500) {
                    return;
                }

                const phoneInput = visibleInputs[0];
                const samePhone = st.bdPhone || getSavedBdPhone() || generateRandomBdPhone();
                setSavedBdPhone(samePhone);

                if (phoneInput.value !== samePhone) {
                    if (fillReactInput(phoneInput, samePhone)) {
                        phoneInput.blur();
                        readyAt = Date.now();
                        setState({
                            bdPhone: samePhone,
                            stepDone: 'Filled Same Phone'
                        });
                    }
                    return;
                }

                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt < 700) {
                    return;
                }

                const nextBtn = findClickableByText('next');
                if (nextBtn && now - lastClickAt > 1600) {
                    if (smartClick(nextBtn)) {
                        lastClickAt = now;
                        setState({
                            bdPhone: samePhone,
                            contactPhoneNextClickedAt: now,
                            contactPhoneTransitionedAt: 0,
                            stepDone: 'Saving Contact...'
                        });
                    }
                }
                return;
            }

            if (st.contactPhoneNextClickedAt > 0 && !st.secondTwoFactorRound && !st.thirdRoundDeleteEmail) {
                const now = Date.now();
                if (!st.contactPhoneTransitionedAt) {
                    setState({
                        contactPhoneTransitionedAt: now,
                        stepDone: 'Contact Saved! Wait...'
                    });
                    return;
                }
                if (now - st.contactPhoneTransitionedAt >= 1200) {
                    handleTwoFactorNavigation('Opening 2FA App...', {
                        contactPhoneNextClickedAt: 0,
                        contactPhoneTransitionedAt: 0,
                        bdPhoneNextClickedAt: 0,
                        bdPhoneTransitionedAt: 0,
                        secondTwoFactorRound: true,
                        totpSecretKey: '',
                        totpEnterCodeClicked: false,
                        deviceNameFilled: '',
                        deviceNameSubmitted: false,
                        totpCodeSubmitted: false,
                        totpNextClickedAt: 0,
                        totpTransitionedAt: 0
                    }, true);
                }
                return;
            }

            const isContactPointsScreen = path.includes('/youraccount/contact_points') ||
                                          bodyLower.includes('add new contact info');
            if (isContactPointsScreen && !st.secondTwoFactorRound && !st.thirdRoundDeleteEmail) {
                resetTwoFactorAttemptsIfActive(st);
                if (st.bdPhoneNextClickedAt > 0) {
                    setState({ bdPhoneNextClickedAt: 0, bdPhoneTransitionedAt: 0 });
                    return;
                }

                const now = Date.now();
                const addMobileOpt = findClickableByText('add mobile number');
                if (addMobileOpt) {
                    if (st.stepDone !== 'Clicked Add Mobile' || now - lastClickAt > 1400) {
                        if (smartClick(addMobileOpt)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({ stepDone: 'Clicked Add Mobile' });
                        }
                    }
                    return;
                }

                const addNewContactBtn = findClickableByText('add new contact info');
                if (addNewContactBtn) {
                    if (st.stepDone !== 'Clicked Add Contact' || now - lastClickAt > 1500) {
                        if (smartClick(addNewContactBtn)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({ stepDone: 'Clicked Add Contact' });
                        }
                    }
                    return;
                }

                if (st.stepDone !== 'Contact Points Ready') {
                    setState({ stepDone: 'Contact Points Ready' });
                }
                return;
            }

            const getStartedBtn = findClickableByText('get started');
            if (getStartedBtn && bodyLower.includes('set up extra protection')) {
                resetTwoFactorAttemptsIfActive(st);
                const now = Date.now();
                if (now - lastClickAt > 1500) {
                    if (smartClick(getStartedBtn)) {
                        lastClickAt = now;
                        readyAt = now;
                        setState({ stepDone: 'Clicked Get started' });
                    }
                }
                return;
            }

            if (bodyLower.includes('sms or whatsapp') && bodyLower.includes('authentication app')) {
                resetTwoFactorAttemptsIfActive(st);
                const now = Date.now();

                if (st.secondTwoFactorRound) {
                    const continueBtn = findClickableByText('continue');
                    if (continueBtn && now - lastClickAt > 1500) {
                        if (smartClick(continueBtn)) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({ stepDone: 'Clicked Auth Continue' });
                        }
                    }
                    return;
                }

                const alreadyChecked = isSmsOrWhatsappChecked() || st.smsOptionSelected;
                if (!alreadyChecked) {
                    if (now - lastClickAt > 1200) {
                        if (selectSmsOrWhatsappOption()) {
                            lastClickAt = now;
                            readyAt = now;
                            setState({
                                smsOptionSelected: true,
                                stepDone: 'Selected SMS/WA'
                            });
                        }
                    }
                    return;
                }

                if (now - readyAt < 500) {
                    return;
                }

                const continueBtn = findClickableByText('continue');
                if (continueBtn && now - lastClickAt > 1500) {
                    if (smartClick(continueBtn)) {
                        lastClickAt = now;
                        readyAt = now;
                        setState({ stepDone: 'Clicked 2FA Continue' });
                    }
                }
                return;
            }

            if (bodyLower.includes('add phone number') && !st.secondTwoFactorRound && !st.thirdRoundDeleteEmail) {
                resetTwoFactorAttemptsIfActive(st);
                const now = Date.now();
                const phoneInput = visibleInputs[0] || null;

                if (st.bdPhoneNextClickedAt > 0) {
                    const phoneFailed = hasPhoneInputError(bodyLower) || (now - st.bdPhoneNextClickedAt >= 4500);
                    if (phoneFailed) {
                        const replacementPhone = generateRandomBdPhone(st.bdPhone);
                        setSavedBdPhone(replacementPhone);
                        readyAt = now;
                        setState({
                            bdPhone: replacementPhone,
                            bdPhoneNextClickedAt: 0,
                            bdPhoneTransitionedAt: 0,
                            stepDone: 'Replaced Bad Phone'
                        });
                        return;
                    }
                    return;
                }

                const chosenPhone = st.bdPhone || getSavedBdPhone() || generateRandomBdPhone();
                setSavedBdPhone(chosenPhone);

                if (phoneInput) {
                    if (phoneInput.value !== chosenPhone) {
                        if (fillReactInput(phoneInput, chosenPhone)) {
                            phoneInput.blur();
                            readyAt = Date.now();
                            setState({
                                bdPhone: chosenPhone,
                                stepDone: 'Filled BD Phone'
                            });
                        }
                        return;
                    }

                    if (readyAt === 0) {
                        readyAt = now;
                        return;
                    }
                    if (now - readyAt < 700) {
                        return;
                    }

                    const nextBtn = findClickableByText('next');
                    if (nextBtn && now - lastClickAt > 1600) {
                        if (smartClick(nextBtn)) {
                            lastClickAt = now;
                            setState({
                                bdPhone: chosenPhone,
                                bdPhoneNextClickedAt: now,
                                bdPhoneTransitionedAt: 0,
                                stepDone: 'Adding 2FA Phone...'
                            });
                        }
                    }
                }
                return;
            }

            if (st.bdPhoneNextClickedAt > 0 && !st.secondTwoFactorRound && !st.thirdRoundDeleteEmail) {
                const now = Date.now();
                if (!st.bdPhoneTransitionedAt) {
                    setState({
                        bdPhoneTransitionedAt: now,
                        stepDone: 'Phone Added! Wait...'
                    });
                    return;
                }
                if (now - st.bdPhoneTransitionedAt >= 1200) {
                    navigateToUrl(CONTACT_POINTS_URL, 'Opening Contact Points...', {
                        bdPhoneNextClickedAt: 0,
                        bdPhoneTransitionedAt: 0
                    });
                }
                return;
            }

            const now = Date.now();
            const attempts = Number(st.twoFactorOpenAttempts || 0);
            if (attempts === 0) {
                setState({
                    twoFactorOpenAttempts: 1,
                    twoFactorOpeningStartedAt: now,
                    stepDone: `Loading 2FA (1/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`
                });
                return;
            }

            const openStartedAt = Number(st.twoFactorOpeningStartedAt || pageReadyAt || now);
            if (now - openStartedAt >= TWO_FA_OPEN_TIMEOUT_MS) {
                if (attempts < MAX_TWO_FA_OPEN_ATTEMPTS) {
                    const nextAttempt = attempts + 1;
                    lastRedirectAt = 0;
                    navigateToUrl(TWO_FACTOR_URL, `Retry 2FA (${'$'}{nextAttempt}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`, {
                        twoFactorOpenAttempts: nextAttempt,
                        twoFactorOpeningStartedAt: now
                    }, TWO_FA_OPEN_TIMEOUT_MS);
                } else {
                    startMultiOriginDataCleanup(false);
                }
                return;
            }

            const readyLabel = attempts > 1
                ? `Loading 2FA (${'$'}{attempts}/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`
                : `Loading 2FA (1/${'$'}{MAX_TWO_FA_OPEN_ATTEMPTS})...`;
            if (st.stepDone !== readyLabel) {
                setState({ stepDone: readyLabel });
            }
            return;
        }

        if (isSelfiePageNow) {
            resetTwoFactorAttemptsIfActive(st);
            const now = Date.now();
            const fileInput = document.querySelector('input[type="file"]');
            const continueBtn = findClickableByText('continue');
            const hasSelectedFile = Boolean(fileInput && fileInput.files && fileInput.files.length > 0);
            const isContinueEnabled = Boolean(continueBtn && !isElementDisabled(continueBtn));

            if (hasSelectedFile || isContinueEnabled) {
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt >= 600 && continueBtn && now - lastClickAt > 1600) {
                    if (smartClick(continueBtn)) {
                        lastClickAt = now;
                        setState({ stepDone: 'Selfie Continue' });
                    }
                }
                return;
            }

            if (!st.selfieUploadClicked || now - (st.selfieUploadClickedAt || 0) > 8000) {
                if (now - lastClickAt > 1200) {
                    if (triggerSelfieUploadImageClick()) {
                        lastClickAt = now;
                        readyAt = 0;
                        setState({
                            selfieUploadClicked: true,
                            selfieUploadClickedAt: now,
                            stepDone: 'Clicked Upload Image'
                        });
                    }
                }
            }
            return;
        }

        if (isSavedAccountNow) {
            resetTwoFactorAttemptsIfActive(st);
            if (Date.now() - pageReadyAt < POST_REFRESH_SETTLE_MS) {
                return;
            }

            if (!st.savedProfileReloaded) {
                if (!isReloadingPage) {
                    isReloadingPage = true;
                    setState({
                        savedProfileReloaded: true,
                        clickedSavedAccount: false,
                        stepDone: 'Reloading Profile...'
                    });
                    setTimeout(() => {
                        window.location.reload();
                    }, 400);
                }
                return;
            }

            const now = Date.now();
            if (!st.clickedSavedAccount || now - lastClickAt > 1600) {
                if (clickSavedProfileCardArrow()) {
                    lastClickAt = now;
                    setState({
                        clickedSavedAccount: true,
                        stepDone: 'Clicked Profile >'
                    });
                }
            }
            return;
        }

        if (isCheckEmailsLoginNow) {
            resetTwoFactorAttemptsIfActive(st);
            const now = Date.now();
            if (!st.clickedEnterPassword || now - lastClickAt > 1600) {
                const enterPwBtn = findClickableByText('enter password instead');
                if (enterPwBtn && smartClick(enterPwBtn)) {
                    lastClickAt = now;
                    readyAt = now;
                    setState({
                        clickedEnterPassword: true,
                        stepDone: 'Clicked Enter PW'
                    });
                }
            }
            return;
        }

        if (host.includes('muse.ai')) {
            resetTwoFactorAttemptsIfActive(st);

            const isBusinessPage = st.museBusinessPhase || path.includes('/business');

            if (visiblePasswordNow) {
                const savedPw = getSavedPassword().trim();
                if (savedPw.length < 6) {
                    if (st.stepDone !== 'Set PW (6+)!') {
                        setState({ stepDone: 'Set PW (6+)!' });
                    }
                    return;
                }

                if (visiblePasswordNow.value !== savedPw) {
                    if (fillReactInput(visiblePasswordNow, savedPw)) {
                        visiblePasswordNow.blur();
                        readyAt = Date.now();
                        setState({
                            museBusinessPhase: true,
                            stepDone: 'Filled Biz PW'
                        });
                    }
                    return;
                }

                const now = Date.now();
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt < 550) {
                    return;
                }

                if (isLoadingSpinnerVisible()) {
                    return;
                }

                const nextBtn = findClickableByText('next') || findClickableByText('continue') || findClickableByText('log in');
                if (nextBtn && !isElementDisabled(nextBtn) && (!st.businessPwSubmitted || now - lastClickAt > 4500)) {
                    if (smartClick(nextBtn)) {
                        lastClickAt = now;
                        setState({
                            museBusinessPhase: true,
                            businessPwSubmitted: true,
                            businessPwSubmittedAt: now,
                            refreshCount: 0,
                            stepDone: 'Biz Login Next...'
                        });
                    }
                }
                return;
            }

            if (isMuseOtpScreenNow) {
                const pageMail = extractEmailFromPageText(bodyText);
                if (pageMail && !st.tempEmail && !getSavedTempMail()) {
                    setSavedTempMail(pageMail);
                    setState({ tempEmail: pageMail });
                }

                if (isBusinessPage) {
                    const usePwBtn = findClickableByText('use password instead');
                    if (usePwBtn) {
                        const now = Date.now();
                        if (!st.businessUsePwClicked || now - lastClickAt > 1600) {
                            if (smartClick(usePwBtn)) {
                                lastClickAt = now;
                                readyAt = now;
                                setState({
                                    museBusinessPhase: true,
                                    businessUsePwClicked: true,
                                    stepDone: 'Clicked Use PW'
                                });
                            }
                        }
                    }
                    return;
                }

                if (!st.loginOtp) {
                    pollLoginOtpFromInbox();
                    return;
                }

                if (fillSixDigitOtpInputs(st.loginOtp)) {
                    const now = Date.now();
                    if (!st.otpSubmitted) {
                        setState({
                            otpSubmitted: true,
                            otpSubmittedAt: now,
                            postOtpDetectedAt: 0,
                            stepDone: 'OTP: ' + st.loginOtp
                        });
                        return;
                    }
                    if (now - Number(st.otpSubmittedAt || 0) >= 800 && now - lastClickAt > 1800) {
                        const confirmBtn = findClickableByText('confirm');
                        if (confirmBtn && !isElementDisabled(confirmBtn)) {
                            if (smartClick(confirmBtn)) {
                                lastClickAt = now;
                                setState({ stepDone: 'OTP Confirm...' });
                            }
                        }
                    }
                }
                return;
            }

            if (isMuseLoginInputNow && (!st.otpSubmitted || isBusinessPage)) {
                const targetMail = st.tempEmail || getSavedTempMail();
                if (!targetMail) {
                    if (st.stepDone !== 'No TempMail!') {
                        setState({ stepDone: 'No TempMail!' });
                    }
                    return;
                }

                const emailInput = visibleTextInputsNow[0];
                if (emailInput.value !== targetMail) {
                    if (fillReactInput(emailInput, targetMail)) {
                        emailInput.blur();
                        readyAt = Date.now();
                        setState({
                            museBusinessPhase: isBusinessPage ? true : st.museBusinessPhase,
                            stepDone: isBusinessPage ? 'Filled Biz Mail' : 'Filled Muse Mail'
                        });
                    }
                    return;
                }

                const now = Date.now();
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt < 450) {
                    return;
                }

                const submittedFlag = isBusinessPage ? st.businessEmailSubmitted : (st.stepDone === 'Muse Continue');
                if (continueBtnNow && !isElementDisabled(continueBtnNow) && (!submittedFlag || now - lastClickAt > 2500)) {
                    if (smartClick(continueBtnNow)) {
                        lastClickAt = now;
                        setState({
                            museBusinessPhase: isBusinessPage ? true : st.museBusinessPhase,
                            businessEmailSubmitted: isBusinessPage ? true : st.businessEmailSubmitted,
                            stepDone: isBusinessPage ? 'Biz Continue' : 'Muse Continue'
                        });
                    }
                }
                return;
            }

            if (st.businessPwSubmitted && st.stepDone !== 'Biz Logging in...') {
                setState({ stepDone: 'Biz Logging in...' });
            }
            return;
        }

        if (host.includes('meta.ai') && !host.includes('auth.meta.com')) {
            resetTwoFactorAttemptsIfActive(st);
            if (st.stepDone !== 'Clicked Log in') {
                const loginBtn = findClickableByText('log in');
                if (loginBtn && smartClick(loginBtn)) {
                    setState({ stepDone: 'Clicked Log in' });
                }
            }
            return;
        }

        if (host.includes('auth.meta.com')) {
            resetTwoFactorAttemptsIfActive(st);

            const isConfirmAccountPage = bodyText.includes('Confirm your account') ||
                                         (bodyLower.includes('edit mobile number or email address') || bodyLower.includes('edit mobile number or email'));
            const isDetailsPage = bodyText.includes('Edit your Meta AI details') || bodyText.includes('By tapping Confirm');
            const isDobPage = bodyText.includes('Date of birth');
            const isEmailPage = bodyText.includes("What's your mobile number or email address") ||
                                bodyText.includes('Enter your mobile number or email address') ||
                                bodyText.includes('Enter a mobile number or email address');
            const passwordInput = visiblePasswordNow;

            if (isConfirmAccountPage) {
                if (st.tempEmail && st.tempMailSubmitted) {
                    setSavedTempMail(st.tempEmail);
                    if (st.sidToken) setSavedSidToken(st.sidToken);
                    navigateToUrl(MUSE_HOME_URL, 'Opening Muse...', {
                        museBusinessPhase: false,
                        pendingBusinessClear: false,
                        otpSubmitted: false,
                        otpSubmittedAt: 0,
                        postOtpDetectedAt: 0,
                        businessEmailSubmitted: false,
                        businessUsePwClicked: false,
                        businessPwSubmitted: false,
                        businessPwSubmittedAt: 0
                    });
                    return;
                }

                const now = Date.now();
                if (!st.editingEmail || now - lastClickAt > 1400) {
                    if (clickEditEmailLink()) {
                        lastClickAt = now;
                        setState({
                            editingEmail: true,
                            tempEmail: '',
                            tempMailSubmitted: false,
                            sidToken: '',
                            loginOtp: '',
                            otpSubmitted: false,
                            otpSubmittedAt: 0,
                            postOtpDetectedAt: 0,
                            museBusinessPhase: false,
                            pendingBusinessClear: false,
                            businessEmailSubmitted: false,
                            businessUsePwClicked: false,
                            businessPwSubmitted: false,
                            businessPwSubmittedAt: 0,
                            refreshCount: 0,
                            selfieUploadClicked: false,
                            selfieUploadClickedAt: 0,
                            savedProfileReloaded: false,
                            clickedSavedAccount: false,
                            clickedEnterPassword: false,
                            clickedFinalLogin: false,
                            stepDone: 'Clicked Edit Email'
                        });
                    }
                }
                return;
            }

            if (isDetailsPage) {
                const nameInput = findNameOptionalInput();
                const chosenName = st.randomName || generateRandomFullName();

                if (nameInput && nameInput.value !== chosenName) {
                    if (fillReactInput(nameInput, chosenName)) {
                        nameInput.blur();
                        readyAt = Date.now();
                        setState({ stepDone: 'Filled Name', randomName: chosenName });
                    }
                    return;
                }

                const now = Date.now();
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt < 450) {
                    return;
                }

                if (st.stepDone !== 'Clicked Confirm' || now - lastClickAt > 1800) {
                    const confirmBtn = findClickableByText('confirm');
                    if (confirmBtn && smartClick(confirmBtn)) {
                        lastClickAt = now;
                        setState({ stepDone: 'Clicked Confirm', randomName: chosenName });
                    }
                }
                return;
            }

            if (isDobPage) {
                const yearTrigger2026 = findYearTrigger();
                if (yearTrigger2026) {
                    const chosenYear = st.targetYear || generateRandomAdultYear();
                    const yearOpt = findYearOption(chosenYear);
                    if (yearOpt) {
                        ensureInViewport(yearOpt);
                        if (smartClick(yearOpt)) {
                            readyAt = Date.now();
                            setState({ stepDone: `Year: ${'$'}{chosenYear}`, targetYear: chosenYear });
                        }
                        return;
                    }
                    if (smartClick(yearTrigger2026)) {
                        setState({ stepDone: 'Opening Year...', targetYear: chosenYear });
                    }
                    return;
                }
            }

            if (passwordInput) {
                const savedPw = getSavedPassword().trim();
                if (savedPw.length < 6) {
                    if (st.stepDone !== 'Set PW (6+)!') {
                        setState({ stepDone: 'Set PW (6+)!' });
                    }
                    return;
                }

                if (passwordInput.value !== savedPw) {
                    if (fillReactInput(passwordInput, savedPw)) {
                        passwordInput.blur();
                        readyAt = Date.now();
                        setState({ stepDone: 'Filled PW...' });
                    }
                    return;
                }

                const now = Date.now();
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }

                const loginBtn = findClickableByText('log in');
                const isReLoginPwStep = Boolean(loginBtn) || st.clickedSavedAccount || st.clickedEnterPassword || st.otpSubmitted;
                const waitTime = isReLoginPwStep ? 550 : PW_CONTINUE_DELAY_MS;
                if (now - readyAt < waitTime) {
                    return;
                }

                if (loginBtn) {
                    if (!st.clickedFinalLogin || now - lastClickAt > 1800) {
                        if (smartClick(loginBtn)) {
                            lastClickAt = now;
                            setState({
                                clickedFinalLogin: true,
                                stepDone: 'Clicked Final Login'
                            });
                        }
                    }
                    return;
                }

                if (st.stepDone !== 'Clicked PW Continue' || now - lastClickAt > 1800) {
                    const continueBtn = findClickableByText('continue');
                    if (continueBtn && smartClick(continueBtn)) {
                        lastClickAt = now;
                        setState({
                            clickedFinalLogin: isReLoginPwStep ? true : st.clickedFinalLogin,
                            stepDone: 'Clicked PW Continue'
                        });
                    }
                }
                return;
            }

            if (isDobPage && !passwordInput) {
                const now = Date.now();
                if (readyAt === 0) {
                    readyAt = now;
                    return;
                }
                if (now - readyAt < 550) {
                    return;
                }
                if (st.stepDone !== 'Clicked DOB Continue' || now - lastClickAt > 1800) {
                    const continueBtn = findClickableByText('continue');
                    if (continueBtn && smartClick(continueBtn)) {
                        lastClickAt = now;
                        setState({ stepDone: 'Clicked DOB Continue' });
                    }
                }
                return;
            }

            if (isEmailPage) {
                const emailInput = visibleTextInputsNow[0] || null;
                const currentVal = emailInput ? (emailInput.value || '').trim() : '';

                const isEditStage = st.editingEmail || st.gmailSubmitted ||
                                    (currentVal.endsWith('@gmail.com') && st.stepDone !== 'Filled Email');

                if (isEditStage) {
                    if (!st.tempEmail) {
                        fetchNewTempEmail();
                        return;
                    }

                    if (emailInput) {
                        if (emailInput.value !== st.tempEmail) {
                            if (fillReactInput(emailInput, st.tempEmail)) {
                                emailInput.blur();
                                readyAt = Date.now();
                                setState({ editingEmail: true, stepDone: 'Filled TempMail' });
                            }
                            return;
                        }

                        const now = Date.now();
                        if (readyAt === 0) {
                            readyAt = now;
                            return;
                        }
                        if (now - readyAt < 450) {
                            return;
                        }

                        if (!st.tempMailSubmitted || now - lastClickAt > 1800) {
                            const continueBtn = findClickableByText('continue');
                            if (continueBtn && smartClick(continueBtn)) {
                                lastClickAt = now;
                                setState({
                                    tempMailSubmitted: true,
                                    stepDone: 'Clicked Temp Continue'
                                });
                            }
                        }
                    }
                    return;
                }

                if (emailInput) {
                    if (st.stepDone !== 'Filled Email' && st.stepDone !== 'Clicked Continue') {
                        const rndEmail = generateRandomGmail();
                        if (fillReactInput(emailInput, rndEmail)) {
                            readyAt = Date.now();
                            setState({ stepDone: 'Filled Email', email: rndEmail });
                        }
                        return;
                    }

                    if (st.stepDone === 'Filled Email') {
                        if (!emailInput.value && st.email) {
                            fillReactInput(emailInput, st.email);
                            return;
                        }
                        const continueBtn = findClickableByText('continue');
                        if (continueBtn && smartClick(continueBtn)) {
                            lastClickAt = Date.now();
                            setState({ gmailSubmitted: true, stepDone: 'Clicked Continue' });
                        }
                        return;
                    }
                }
                return;
            }

            const now = Date.now();
            if (st.stepDone !== 'Clicked Email/Mobile' || now - lastClickAt > 1600) {
                const emailOptBtn = findClickableByText('use mobile number or email address') || findClickableByText('use mobile number or email');
                if (emailOptBtn && smartClick(emailOptBtn)) {
                    lastClickAt = now;
                    setState({ stepDone: 'Clicked Email/Mobile' });
                }
            }
            return;
        }

        if (Number(st.twoFactorOpenAttempts || 0) > 0) {
            handleTwoFactorNavigation();
        }
    }

    const bootState = getState();
    if (bootState.running && bootState.pendingMetaClear) {
        (async () => {
            await clearCurrentOriginData({ preserveTempMail: false });
            if (location.hostname.includes('meta.ai') && !location.hostname.includes('auth.meta.com')) {
                setState({
                    pendingMetaClear: false,
                    stepDone: 'Web Cleared!'
                });
                try {
                    window.location.replace(META_HOME_URL);
                } catch (_) {
                    window.location.reload();
                }
            } else {
                try {
                    window.location.replace(META_HOME_URL);
                } catch (_) {
                    window.location.href = META_HOME_URL;
                }
            }
        })();
    } else if (bootState.running && bootState.pendingBusinessClear) {
        (async () => {
            await clearCurrentOriginData({ preserveTempMail: true });
            if (location.hostname.includes('muse.ai') && location.pathname.includes('/business')) {
                setState({
                    pendingBusinessClear: false,
                    museBusinessPhase: true,
                    stepDone: 'Biz Cleared!'
                });
                try {
                    window.location.replace(MUSE_BUSINESS_URL);
                } catch (_) {
                    window.location.reload();
                }
            } else {
                try {
                    window.location.replace(MUSE_BUSINESS_URL);
                } catch (_) {
                    window.location.href = MUSE_BUSINESS_URL;
                }
            }
        })();
    }

    createFloatingUI();
    document.addEventListener('readystatechange', createFloatingUI);
    document.addEventListener('DOMContentLoaded', createFloatingUI);
    window.addEventListener('load', createFloatingUI);
    window.addEventListener('pageshow', () => {
        pageReadyAt = Date.now();
        recaptchaContinueClickedOnPage = false;
        createFloatingUI();
    });
    window.addEventListener('popstate', () => {
        pageReadyAt = Date.now();
        recaptchaContinueClickedOnPage = false;
        createFloatingUI();
    });
    window.addEventListener('hashchange', createFloatingUI);
    document.addEventListener('visibilitychange', () => {
        if (!document.hidden) createFloatingUI();
    });

    window.__META_MASTER_START__ = function () {
        readyAt = 0;
        lastClickAt = 0;
        lastInboxCheckAt = 0;
        lastRedirectAt = 0;
        pageReadyAt = 0;
        isGeneratingTempMail = false;
        isCheckingInbox = false;
        isReloadingPage = false;
        isGeneratingTotp = false;
        isClearingData = false;
        recaptchaContinueClickedOnPage = false;
        setState(Object.assign(getDefaultState(), {
            running: true,
            stepDone: 'Started...'
        }));
    };

    window.__META_MASTER_STOP__ = function () {
        setState({
            running: false,
            stepDone: 'Stopped'
        });
    };

    setInterval(createFloatingUI, 200);
    setInterval(runAutomation, LOOP_INTERVAL_MS);
})();
        """.trimIndent()
    }
}


class PerTabGoogleLensAssistant(private val activity: Activity) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabStates = LinkedHashMap<WebView, TabLensState>()
    private val tabsById = HashMap<String, TabLensState>()
    private var nextTabSeq = 1

    private class TabLensState(
        val tabId: String,
        val webView: WebView,
        val container: FrameLayout,
        val onOpenNewTab: ((String) -> Unit)?
    ) {
        var lastTouchX: Float = -1f
        var lastTouchY: Float = -1f
        var activeCapKey: String = ""
        val autoOpenedCapKeys = HashSet<String>()
        val dismissedCapKeys = HashSet<String>()
        var pendingAutoOpenRunnable: Runnable? = null

        var searchPillView: View? = null
        var codeChipView: TextView? = null
        var detectedCode: String = ""

        var lensPanelRoot: LinearLayout? = null
        var lensWebViewHost: FrameLayout? = null
        var lensWebView: WebView? = null
        var isExpanded: Boolean = false
        var lastUploadedBitmap: Bitmap? = null

        var isLensPageLoading: Boolean = true
        var lensLoadProgress: Int = 0
        var lensResultsReady: Boolean = false
        var pendingAutoFillRunnable: Runnable? = null
        val autoFilledCapKeys = HashSet<String>()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachTab(
        webView: WebView,
        container: FrameLayout,
        onOpenNewTab: ((String) -> Unit)? = null
    ) {
        if (tabStates.containsKey(webView)) return
        val tabId = "tab_${nextTabSeq++}"
        val state = TabLensState(tabId, webView, container, onOpenNewTab)
        tabStates[webView] = state
        tabsById[tabId] = state

        webView.addJavascriptInterface(TabCaptchaBridge(), "LensBridge")

        webView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                state.lastTouchX = event.x
                state.lastTouchY = event.y
            }
            false
        }

        webView.setOnLongClickListener {
            handleLongPressImage(state)
        }
    }

    fun onPageStarted(webView: WebView, url: String?) {
        val state = tabStates[webView] ?: return
        injectCaptchaDetector(state)
    }

    fun onPageFinished(webView: WebView, url: String?) {
        val state = tabStates[webView] ?: return
        injectCaptchaDetector(state)
    }

    private fun injectCaptchaDetector(state: TabLensState) {
        val js = CAPTCHA_DETECTOR_JS.replace("__TAB_ID_PLACEHOLDER__", state.tabId)
        state.webView.evaluateJavascript(js, null)
    }

    fun closeInlineLens(webView: WebView) {
        val state = tabStates[webView] ?: return
        mainHandler.post { destroyLensPanelOnly(state) }
    }

    fun cleanupTab(webView: WebView) {
        val state = tabStates.remove(webView) ?: return
        tabsById.remove(state.tabId)
        mainHandler.post {
            cancelPendingAutoOpen(state)
            cancelPendingAutoFill(state)
            removeSearchPill(state)
            removeCodeChip(state)
            destroyLensPanelOnly(state)
            state.lastUploadedBitmap?.recycle()
            state.lastUploadedBitmap = null
        }
    }

    fun handleBackPressed(): Boolean {
        val openTabs = tabStates.values.reversed()
        for (state in openTabs) {
            val lWv = state.lensWebView
            if (state.lensPanelRoot != null && lWv != null) {
                if (lWv.canGoBack()) {
                    lWv.goBack()
                } else {
                    destroyLensPanelOnly(state)
                }
                return true
            }
        }
        return false
    }

    private fun cancelPendingAutoOpen(state: TabLensState) {
        state.pendingAutoOpenRunnable?.let { mainHandler.removeCallbacks(it) }
        state.pendingAutoOpenRunnable = null
    }

    private fun cancelPendingAutoFill(state: TabLensState) {
        state.pendingAutoFillRunnable?.let { mainHandler.removeCallbacks(it) }
        state.pendingAutoFillRunnable = null
    }

    // --- 2. Auto Captcha Detection & Per-Tab "Search Google" Floating Pill ---
    private inner class TabCaptchaBridge {
        @JavascriptInterface
        fun onCaptchaImageDetected(tabId: String, capKey: String) {
            mainHandler.post {
                val state = tabsById[tabId] ?: return@post
                if (state.dismissedCapKeys.contains(capKey)) return@post

                state.activeCapKey = capKey
                showSearchGooglePill(state, capKey)

                if (!state.autoOpenedCapKeys.contains(capKey)) {
                    state.autoOpenedCapKeys.add(capKey)
                    cancelPendingAutoOpen(state)
                    val runnable = Runnable {
                        if (tabsById[tabId] == state &&
                            state.activeCapKey == capKey &&
                            !state.dismissedCapKeys.contains(capKey)
                        ) {
                            captureAndOpenLens(state, -1f, -1f)
                        }
                    }
                    state.pendingAutoOpenRunnable = runnable
                    mainHandler.postDelayed(runnable, 300L)
                }
            }
        }

        @JavascriptInterface
        fun onCaptchaPageLeft(tabId: String) {
            mainHandler.post {
                val state = tabsById[tabId] ?: return@post
                cancelPendingAutoOpen(state)
                cancelPendingAutoFill(state)
                state.activeCapKey = ""
                state.detectedCode = ""
                removeSearchPill(state)
                removeCodeChip(state)
                destroyLensPanelOnly(state)
            }
        }
    }

    private fun showSearchGooglePill(state: TabLensState, capKey: String) {
        removeSearchPill(state)

        val pill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(3), dp(4), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111827"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
            }
            elevation = dp(6).toFloat()
        }

        val tvSearch = TextView(activity).apply {
            text = "Search Google"
            setTextColor(Color.WHITE)
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, dp(8), 0)
            setOnClickListener {
                captureAndOpenLens(state, -1f, -1f)
            }
        }

        val tvClose = TextView(activity).apply {
            text = "✕"
            setTextColor(Color.parseColor("#D1D5DB"))
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setOnClickListener {
                state.dismissedCapKeys.add(capKey)
                cancelPendingAutoOpen(state)
                removeSearchPill(state)
                removeCodeChip(state)
                destroyLensPanelOnly(state)
            }
        }

        pill.addView(tvSearch)
        pill.addView(tvClose)

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ).apply {
            topMargin = dp(8)
            marginStart = dp(8)
        }

        state.searchPillView = pill
        state.container.addView(pill, lp)
    }

    private fun removeSearchPill(state: TabLensState) {
        state.searchPillView?.let { v ->
            (v.parent as? ViewGroup)?.removeView(v)
        }
        state.searchPillView = null
    }

    // --- 1. Exact Image-Only Capture (Offscreen Canvas -> PixelCopy Fallback) ---
    private fun captureAndOpenLens(state: TabLensState, cssX: Float, cssY: Float) {
        captureExactImageBitmap(state, cssX, cssY) { bitmap, _ ->
            if (bitmap == null) {
                Toast.makeText(activity, "Could not capture image", Toast.LENGTH_SHORT).show()
                return@captureExactImageBitmap
            }
            val prepared = prepareBitmapForLens(bitmap)
            if (prepared !== bitmap) bitmap.recycle()
            state.lastUploadedBitmap?.recycle()
            state.lastUploadedBitmap = prepared
            openInlineLensPanel(state, prepared)
        }
    }

    private fun captureExactImageBitmap(
        state: TabLensState,
        cssX: Float,
        cssY: Float,
        callback: (Bitmap?, String) -> Unit
    ) {
        val jsCall = "window.__LENS_CAPTURE_CAPTCHA__($cssX, $cssY);"
        state.webView.evaluateJavascript(jsCall) { rawResult ->
            try {
                val unquoted = unquoteJsString(rawResult)
                if (unquoted.isNullOrBlank()) {
                    callback(null, "")
                    return@evaluateJavascript
                }
                val json = JSONObject(unquoted)
                if (!json.optBoolean("ok", false)) {
                    callback(null, "")
                    return@evaluateJavascript
                }

                val imgSrc = json.optString("src", "")
                val dataUrl = json.optString("dataUrl", "")
                if (dataUrl.startsWith("data:image")) {
                    val comma = dataUrl.indexOf(',')
                    if (comma > 0) {
                        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                            callback(bmp, imgSrc)
                            return@evaluateJavascript
                        }
                    }
                }

                // Fallback to PixelCopy with uniform cssToScreen scale clamped to tab container bounds
                val cssLeft = json.optDouble("left", 0.0).toFloat()
                val cssTop = json.optDouble("top", 0.0).toFloat()
                val cssWidth = json.optDouble("width", 0.0).toFloat()
                val cssHeight = json.optDouble("height", 0.0).toFloat()
                val vvWidth = json.optDouble("vvWidth", 360.0).toFloat().coerceAtLeast(1f)
                val vvOffsetLeft = json.optDouble("vvOffsetLeft", 0.0).toFloat()
                val vvOffsetTop = json.optDouble("vvOffsetTop", 0.0).toFloat()

                if (cssWidth <= 1f || cssHeight <= 1f) {
                    callback(null, imgSrc)
                    return@evaluateJavascript
                }

                captureViaPixelCopy(
                    state = state,
                    cssLeft = cssLeft,
                    cssTop = cssTop,
                    cssWidth = cssWidth,
                    cssHeight = cssHeight,
                    vvWidth = vvWidth,
                    vvOffsetLeft = vvOffsetLeft,
                    vvOffsetTop = vvOffsetTop
                ) { bmp ->
                    callback(bmp, imgSrc)
                }
            } catch (e: Exception) {
                callback(null, "")
            }
        }
    }

    private fun captureViaPixelCopy(
        state: TabLensState,
        cssLeft: Float,
        cssTop: Float,
        cssWidth: Float,
        cssHeight: Float,
        vvWidth: Float,
        vvOffsetLeft: Float,
        vvOffsetTop: Float,
        onDone: (Bitmap?) -> Unit
    ) {
        val wv = state.webView
        val parentView = (wv.parent as? View) ?: state.container

        val cssToScreen = (wv.width * wv.scaleX) / vvWidth
        if (cssToScreen <= 0f) {
            onDone(null)
            return
        }

        val wvLoc = IntArray(2)
        wv.getLocationInWindow(wvLoc)

        val pLoc = IntArray(2)
        parentView.getLocationInWindow(pLoc)
        val parentRect = Rect(
            pLoc[0],
            pLoc[1],
            pLoc[0] + (parentView.width * parentView.scaleX).roundToInt(),
            pLoc[1] + (parentView.height * parentView.scaleY).roundToInt()
        )

        val decor = activity.window.decorView
        val windowRect = Rect(0, 0, decor.width, decor.height)
        val clampRect = Rect(parentRect)
        if (!clampRect.intersect(windowRect)) {
            onDone(null)
            return
        }

        val rawLeft = wvLoc[0] + ((cssLeft - vvOffsetLeft) * cssToScreen).roundToInt()
        val rawTop = wvLoc[1] + ((cssTop - vvOffsetTop) * cssToScreen).roundToInt()
        val rawRight = rawLeft + (cssWidth * cssToScreen).roundToInt()
        val rawBottom = rawTop + (cssHeight * cssToScreen).roundToInt()

        val srcRect = Rect(
            max(clampRect.left, rawLeft),
            max(clampRect.top, rawTop),
            min(clampRect.right, rawRight),
            min(clampRect.bottom, rawBottom)
        )

        if (srcRect.width() < 4 || srcRect.height() < 4) {
            onDone(null)
            return
        }

        val destBitmap = Bitmap.createBitmap(srcRect.width(), srcRect.height(), Bitmap.Config.ARGB_8888)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PixelCopy.request(
                    activity.window,
                    srcRect,
                    destBitmap,
                    { copyResult ->
                        if (copyResult == PixelCopy.SUCCESS) {
                            onDone(destBitmap)
                        } else {
                            destBitmap.recycle()
                            onDone(null)
                        }
                    },
                    mainHandler
                )
            } catch (_: Exception) {
                destBitmap.recycle()
                onDone(null)
            }
        } else {
            try {
                val c = Canvas(destBitmap)
                c.drawColor(Color.WHITE)
                c.translate(-(srcRect.left - wvLoc[0]).toFloat(), -(srcRect.top - wvLoc[1]).toFloat())
                wv.draw(c)
                onDone(destBitmap)
            } catch (_: Exception) {
                destBitmap.recycle()
                onDone(null)
            }
        }
    }

    private fun prepareBitmapForLens(src: Bitmap): Bitmap {
        val minWidth = 640
        val pad = 28
        val scale = if (src.width < minWidth) minWidth.toFloat() / src.width.toFloat() else 1f
        val targetW = max(1, (src.width * scale).roundToInt())
        val targetH = max(1, (src.height * scale).roundToInt())

        val out = Bitmap.createBitmap(targetW + pad * 2, targetH + pad * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dstRect = Rect(pad, pad, pad + targetW, pad + targetH)
        canvas.drawBitmap(src, null, dstRect, paint)
        return out
    }

    // --- 3. Per-Tab Inline Google Lens WebView ---
    @SuppressLint("SetJavaScriptEnabled")
    private fun openInlineLensPanel(state: TabLensState, bitmap: Bitmap) {
        destroyLensPanelOnly(state)
        removeCodeChip(state)

        val hostH = state.container.height.takeIf { it > 0 } ?: dp(500)
        state.isExpanded = false
        state.isLensPageLoading = true
        state.lensLoadProgress = 0
        state.lensResultsReady = false
        state.detectedCode = ""
        cancelPendingAutoFill(state)

        val panelRoot = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            elevation = dp(10).toFloat()
        }

        val headerHeight = dp(34)
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1F2937"))
            setPadding(dp(8), 0, dp(6), 0)
        }

        val tvTitle = TextView(activity).apply {
            text = "Google Lens"
            setTextColor(Color.WHITE)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnReload = makeHeaderBtn("↻") {
            state.lastUploadedBitmap?.let { bmp ->
                uploadBitmapToLensWebView(state.lensWebView, bmp)
            } ?: state.lensWebView?.reload()
        }

        val btnExpand = makeHeaderBtn("⤢") {
            state.isExpanded = !state.isExpanded
            applyLensPanelHeightAndScale(state, headerHeight)
        }

        val btnClose = makeHeaderBtn("✕") {
            if (state.activeCapKey.isNotEmpty()) {
                state.dismissedCapKeys.add(state.activeCapKey)
            }
            destroyLensPanelOnly(state)
        }

        header.addView(tvTitle)
        header.addView(btnReload)
        header.addView(btnExpand)
        header.addView(btnClose)

        val wvHost = FrameLayout(activity).apply {
            setBackgroundColor(Color.WHITE)
            clipChildren = true
            clipToPadding = true
        }

        val lensWv = WebView(activity).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = MainActivity.MOBILE_CHROME_UA
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(LensResultBridge(), "LensResultBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    state.isLensPageLoading = true
                    state.lensResultsReady = false
                    cancelPendingAutoFill(state)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url != null) {
                        val u = url.lowercase()
                        val isResultPage = (u.contains("google.com/search") || u.contains("lens.google.com/search") || (u.contains("google.com") && u.contains("vsrid")))
                        if (isResultPage || (u.contains("google.com") && !u.endsWith("lens.google.com/") && !u.contains("/v3/upload"))) {
                            state.isLensPageLoading = false
                            state.lensResultsReady = true
                            val watcher = LENS_RESULT_WATCHER_JS.replace("__TAB_ID_PLACEHOLDER__", state.tabId)
                            view.evaluateJavascript(watcher, null)
                            maybeScheduleAutoFill(state)
                        } else if (u.contains("google.com") || u.contains("lens.google")) {
                            val watcher = LENS_RESULT_WATCHER_JS.replace("__TAB_ID_PLACEHOLDER__", state.tabId)
                            view.evaluateJavascript(watcher, null)
                        }
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    state.lensLoadProgress = newProgress
                    if (newProgress < 100) {
                        state.isLensPageLoading = true
                        cancelPendingAutoFill(state)
                    } else if (state.lensResultsReady) {
                        state.isLensPageLoading = false
                        maybeScheduleAutoFill(state)
                    }
                }
            }
        }

        wvHost.addView(
            lensWv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        panelRoot.addView(
            header,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeight)
        )
        panelRoot.addView(
            wvHost,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        val panelLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (hostH * 0.26f).roundToInt(),
            Gravity.BOTTOM
        )

        state.lensPanelRoot = panelRoot
        state.lensWebViewHost = wvHost
        state.lensWebView = lensWv
        state.container.addView(panelRoot, panelLp)

        applyLensPanelHeightAndScale(state, headerHeight)
        uploadBitmapToLensWebView(lensWv, bitmap)
    }

    private fun applyLensPanelHeightAndScale(state: TabLensState, headerHeight: Int) {
        val panelRoot = state.lensPanelRoot ?: return
        val lensWv = state.lensWebView ?: return
        val hostW = state.container.width.takeIf { it > 0 } ?: dp(360)
        val hostH = state.container.height.takeIf { it > 0 } ?: dp(500)

        val targetPanelH = (hostH * (if (state.isExpanded) 0.85f else 0.26f)).roundToInt()
        val lp = (panelRoot.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetPanelH, Gravity.BOTTOM)
        lp.height = targetPanelH
        lp.gravity = Gravity.BOTTOM
        panelRoot.layoutParams = lp

        val bodyH = max(dp(100), targetPanelH - headerHeight)
        val narrowThresholdPx = dp(310)
        val virtualWidthPx = dp(360)

        if (hostW < narrowThresholdPx) {
            val scale = hostW.toFloat() / virtualWidthPx.toFloat()
            val virtualHeightPx = max(bodyH, (bodyH / scale).roundToInt())
            lensWv.layoutParams = FrameLayout.LayoutParams(virtualWidthPx, virtualHeightPx)
            lensWv.pivotX = 0f
            lensWv.pivotY = 0f
            lensWv.scaleX = scale
            lensWv.scaleY = scale
        } else {
            lensWv.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            lensWv.scaleX = 1f
            lensWv.scaleY = 1f
        }
    }

    private fun uploadBitmapToLensWebView(lensWv: WebView?, bitmap: Bitmap) {
        if (lensWv == null) return
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 96, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        val w = bitmap.width
        val h = bitmap.height

        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1.0" />
              <style>
                body { font-family: sans-serif; display:flex; align-items:center; justify-content:center; height:100vh; margin:0; background:#fff; color:#374151; font-size:13px; }
              </style>
            </head>
            <body>
              <div>Searching Google Lens...</div>
              <form id="f" method="POST" enctype="multipart/form-data" action="https://lens.google.com/v3/upload">
                <input id="img" type="file" name="encoded_image" style="display:none" />
                <input type="hidden" name="processed_image_dimensions" value="$w,$h" />
              </form>
              <script>
                (function() {
                  try {
                    var b64 = "$b64";
                    var bin = atob(b64);
                    var arr = new Uint8Array(bin.length);
                    for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                    var file = new File([arr], "captcha.jpg", { type: "image/jpeg" });
                    var dt = new DataTransfer();
                    dt.items.add(file);
                    document.getElementById("img").files = dt.files;
                    document.getElementById("f").submit();
                  } catch (e) {
                    document.body.innerText = "Upload error: " + e;
                  }
                })();
              </script>
            </body>
            </html>
        """.trimIndent()

        lensWv.loadDataWithBaseURL("https://lens.google.com/", html, "text/html", "UTF-8", null)
    }

    private fun destroyLensPanelOnly(state: TabLensState) {
        cancelPendingAutoFill(state)
        state.isLensPageLoading = true
        state.lensLoadProgress = 0
        state.lensResultsReady = false
        state.lensWebView?.let { lwv ->
            try {
                lwv.stopLoading()
                lwv.loadUrl("about:blank")
                (lwv.parent as? ViewGroup)?.removeView(lwv)
                lwv.destroy()
            } catch (_: Exception) {}
        }
        state.lensPanelRoot?.let { root ->
            (root.parent as? ViewGroup)?.removeView(root)
        }
        state.lensWebView = null
        state.lensWebViewHost = null
        state.lensPanelRoot = null
    }

    private fun makeHeaderBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(activity).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { onClick() }
        }
    }

    // --- 4. Auto-Fill Code Chip (Waits Until Lens Page Finishes Loading -> Auto Fill -> Auto Continue) ---
    private inner class LensResultBridge {
        @JavascriptInterface
        fun onCodeDetected(tabId: String, code: String) {
            val clean = code.trim()
            if (clean.length < 4 || clean.length > 10) return
            mainHandler.post {
                val state = tabsById[tabId] ?: return@post
                if (state.lensPanelRoot == null) return@post
                state.detectedCode = clean
                showTranslucentCodeChip(state, clean)
                maybeScheduleAutoFill(state)
            }
        }
    }

    private fun maybeScheduleAutoFill(state: TabLensState) {
        if (state.lensPanelRoot == null) return
        if (state.isLensPageLoading || !state.lensResultsReady || state.lensLoadProgress < 100) return
        val code = state.detectedCode
        if (code.isBlank()) return
        if (state.activeCapKey.isNotEmpty() && state.autoFilledCapKeys.contains(state.activeCapKey)) return

        cancelPendingAutoFill(state)
        val runnable = Runnable {
            if (state.lensPanelRoot == null) return@Runnable
            if (state.isLensPageLoading || !state.lensResultsReady || state.lensLoadProgress < 100) return@Runnable
            val latestCode = state.detectedCode
            if (latestCode.isBlank()) return@Runnable
            if (state.activeCapKey.isNotEmpty()) {
                state.autoFilledCapKeys.add(state.activeCapKey)
            }
            val chip = state.codeChipView
            if (chip != null) {
                chip.performClick()
            } else {
                executeFillAndContinue(state, latestCode)
            }
        }
        state.pendingAutoFillRunnable = runnable
        mainHandler.postDelayed(runnable, 500L)
    }

    private fun executeFillAndContinue(state: TabLensState, code: String) {
        cancelPendingAutoFill(state)
        copyTextToClipboard(code)
        val escaped = JSONObject.quote(code)
        state.webView.evaluateJavascript("window.__LENS_FILL_CODE_AND_CONTINUE__($escaped);", null)
        removeCodeChip(state)
        destroyLensPanelOnly(state)
        Toast.makeText(activity, "Auto-Filled: $code", Toast.LENGTH_SHORT).show()
    }

    private fun showTranslucentCodeChip(state: TabLensState, code: String) {
        removeCodeChip(state)
        val chip = TextView(activity).apply {
            text = "Fill: $code"
            setTextColor(Color.WHITE)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            alpha = 0.78f
            setPadding(dp(7), dp(4), dp(7), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#8060A5FA"))
            }
            elevation = dp(12).toFloat()
            setOnClickListener {
                if (state.activeCapKey.isNotEmpty()) {
                    state.autoFilledCapKeys.add(state.activeCapKey)
                }
                executeFillAndContinue(state, code)
            }
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = dp(8)
            marginEnd = dp(8)
        }

        state.codeChipView = chip
        state.container.addView(chip, lp)
    }

    private fun removeCodeChip(state: TabLensState) {
        state.codeChipView?.let { v ->
            (v.parent as? ViewGroup)?.removeView(v)
        }
        state.codeChipView = null
    }

    // --- 5. Long-Press Image Menu ---
    private fun handleLongPressImage(state: TabLensState): Boolean {
        val hit = state.webView.hitTestResult
        val isHitImg = hit != null && (
            hit.type == WebView.HitTestResult.IMAGE_TYPE ||
            hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        )
        val hitSrc = if (isHitImg) (hit.extra ?: "") else ""

        val density = activity.resources.displayMetrics.density.coerceAtLeast(1f)
        val scaleX = state.webView.scaleX.takeIf { it > 0.05f } ?: 1f
        val scaleY = state.webView.scaleY.takeIf { it > 0.05f } ?: 1f
        val cssX = if (state.lastTouchX >= 0f) (state.lastTouchX / (density * scaleX)) else -1f
        val cssY = if (state.lastTouchY >= 0f) (state.lastTouchY / (density * scaleY)) else -1f

        if (isHitImg) {
            showImageActionMenu(state, hitSrc, cssX, cssY)
            return true
        }

        if (cssX >= 0f && cssY >= 0f) {
            state.webView.evaluateJavascript("window.__LENS_HIT_IMAGE_AT__($cssX, $cssY);") { raw ->
                try {
                    val unquoted = unquoteJsString(raw)
                    if (!unquoted.isNullOrBlank()) {
                        val obj = JSONObject(unquoted)
                        if (obj.optBoolean("found", false)) {
                            val src = obj.optString("src", "")
                            showImageActionMenu(state, src, cssX, cssY)
                        }
                    }
                } catch (_: Exception) {}
            }
        }
        return false
    }

    private fun showImageActionMenu(state: TabLensState, imgUrl: String, cssX: Float, cssY: Float) {
        val items = arrayOf(
            "Open image in new tab",
            "Picture Mode",
            "Copy image",
            "Save Image",
            "Search Google for this image",
            "Share..."
        )
        AlertDialog.Builder(activity)
            .setTitle("Image Actions")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        if (imgUrl.isNotBlank()) {
                            state.onOpenNewTab?.invoke(imgUrl) ?: state.webView.loadUrl(imgUrl)
                        } else {
                            Toast.makeText(activity, "No direct image URL", Toast.LENGTH_SHORT).show()
                        }
                    }
                    1 -> {
                        captureExactImageBitmap(state, cssX, cssY) { bmp, _ ->
                            if (bmp != null) showPictureModeDialog(bmp)
                        }
                    }
                    2 -> {
                        captureExactImageBitmap(state, cssX, cssY) { bmp, _ ->
                            if (bmp != null) {
                                val uri = writeBitmapToCacheUri(bmp, "copied_image.jpg")
                                bmp.recycle()
                                if (uri != null) {
                                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newUri(activity.contentResolver, "Image", uri))
                                    Toast.makeText(activity, "Image copied", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    3 -> {
                        captureExactImageBitmap(state, cssX, cssY) { bmp, _ ->
                            if (bmp != null) {
                                val saved = saveBitmapToGallery(bmp)
                                bmp.recycle()
                                Toast.makeText(
                                    activity,
                                    if (saved) "Image saved" else "Save failed",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    4 -> captureAndOpenLens(state, cssX, cssY)
                    5 -> {
                        captureExactImageBitmap(state, cssX, cssY) { bmp, _ ->
                            if (bmp != null) {
                                val uri = writeBitmapToCacheUri(bmp, "share_image.jpg")
                                bmp.recycle()
                                if (uri != null) {
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/jpeg"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    activity.startActivity(Intent.createChooser(share, "Share image"))
                                }
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun showPictureModeDialog(bitmap: Bitmap) {
        val dlg = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.parseColor("#E6000000"))
        }
        val iv = ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { dlg.dismiss() }
        }
        root.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dlg.setContentView(root)
        dlg.setOnDismissListener { if (!bitmap.isRecycled) bitmap.recycle() }
        dlg.show()
    }

    private fun writeBitmapToCacheUri(bitmap: Bitmap, fileName: String): Uri? {
        return try {
            val dir = File(activity.cacheDir, "shared_images").apply { mkdirs() }
            val file = File(dir, fileName)
            FileOutputStream(file).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, fos)
            }
            CacheFileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap): Boolean {
        return try {
            val fileName = "arafat_img_${System.currentTimeMillis()}.jpg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ArafatLite")
                }
                val uri = activity.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                activity.contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
                }
                true
            } else {
                val dir = File(activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "ArafatLite").apply { mkdirs() }
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun copyTextToClipboard(text: String) {
        try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CaptchaCode", text))
        } catch (_: Exception) {}
    }

    private fun unquoteJsString(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return try {
            JSONObject("{\"v\":$raw}").getString("v")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun dp(value: Int): Int {
        return (value * activity.resources.displayMetrics.density).roundToInt()
    }

    companion object {
        private val CAPTCHA_DETECTOR_JS = """

(function () {
    'use strict';
    const TAB_ID = '__TAB_ID_PLACEHOLDER__';

    function isVisibleEl(el) {
        if (!el || !el.isConnected) return false;
        const r = el.getBoundingClientRect();
        if (r.width < 20 || r.height < 16) return false;
        let cur = el;
        while (cur && cur !== document.body && cur !== document.documentElement) {
            const st = window.getComputedStyle(cur);
            if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) < 0.05) return false;
            cur = cur.parentElement;
        }
        return true;
    }

    function getVisibleInputs() {
        const list = [];
        const all = document.querySelectorAll('input');
        for (const inp of all) {
            if (inp.closest('#meta-auto-float-box')) continue;
            const t = (inp.type || 'text').toLowerCase();
            if (t === 'hidden' || t === 'checkbox' || t === 'radio' || t === 'submit' || t === 'button' || t === 'file' || t === 'password') continue;
            if (!inp.disabled && isVisibleEl(inp)) list.push(inp);
        }
        return list;
    }

    function findVisibleCodeInput() {
        const inputs = getVisibleInputs();
        for (const inp of inputs) {
            const hint = (
                (inp.getAttribute('placeholder') || '') + ' ' +
                (inp.getAttribute('aria-label') || '') + ' ' +
                (inp.getAttribute('name') || '') + ' ' +
                (inp.parentElement ? (inp.parentElement.innerText || '') : '')
            ).toLowerCase();
            if (hint.includes('code') || hint.includes('text') || hint.includes('captcha') || hint.includes('characters')) {
                return inp;
            }
        }
        return inputs[0] || null;
    }

    function isCaptchaPageActive() {
        const body = document.body;
        if (!body) return false;
        const lower = (body.innerText || '').toLowerCase();
        if (
            lower.includes("can't read this text") ||
            lower.includes("can\u2019t read this text") ||
            lower.includes('hear this code') ||
            lower.includes('get a new code') ||
            lower.includes('enter the code') ||
            lower.includes('type the characters')
        ) {
            return true;
        }
        const hasHuman = lower.includes("confirm that you're human") ||
                         lower.includes('confirm that you are human') ||
                         lower.includes("confirm that you\u2019re human") ||
                         lower.includes("confirm you're human") ||
                         lower.includes('confirm you are human') ||
                         lower.includes("confirm you\u2019re human");
        if (hasHuman && findVisibleCodeInput()) return true;
        return false;
    }

    function isMediaLoaded(el) {
        if (!el) return false;
        const tag = el.tagName.toUpperCase();
        if (tag === 'IMG') {
            return Boolean(el.complete && el.naturalWidth > 0 && el.naturalHeight > 0);
        }
        if (tag === 'CANVAS') {
            return Boolean(el.width > 0 && el.height > 0);
        }
        return false;
    }

    function findCaptchaMediaElement() {
        const codeInput = findVisibleCodeInput();
        const inputRect = codeInput ? codeInput.getBoundingClientRect() : null;
        const candidates = document.querySelectorAll('img, canvas');
        let best = null;
        let bestScore = -1e9;

        for (const el of candidates) {
            if (el.closest('#meta-auto-float-box')) continue;
            if (!isVisibleEl(el)) continue;
            const r = el.getBoundingClientRect();
            if (r.width < 50 || r.height < 20) continue;
            if (r.width > window.innerWidth * 0.98 && r.height > window.innerHeight * 0.75) continue;

            const src = (el.getAttribute('src') || '').toLowerCase();
            const alt = (el.getAttribute('alt') || '').toLowerCase();
            const cls = (el.className && typeof el.className === 'string' ? el.className : '').toLowerCase();

            let score = 0;
            if (src.includes('captcha') || alt.includes('captcha') || cls.includes('captcha') || src.includes('tfbimage')) score += 500;
            if (r.width >= 90 && r.width <= 420 && r.height >= 30 && r.height <= 220) score += 200;
            if (el.tagName.toUpperCase() === 'CANVAS') score += 40;
            if (inputRect) {
                const dy = inputRect.top - r.bottom;
                if (dy >= -20 && dy <= 280) score += 300 - Math.abs(dy);
                const dx = Math.abs((r.left + r.width / 2) - (inputRect.left + inputRect.width / 2));
                score -= dx * 0.4;
            }
            if (!isMediaLoaded(el)) score -= 400;

            if (score > bestScore) {
                bestScore = score;
                best = el;
            }
        }
        return best;
    }

    function findMediaAtPoint(cssX, cssY) {
        if (typeof cssX !== 'number' || typeof cssY !== 'number' || cssX < 0 || cssY < 0) return null;
        try {
            const els = document.elementsFromPoint ? document.elementsFromPoint(cssX, cssY) : [document.elementFromPoint(cssX, cssY)];
            for (const el of els) {
                if (!el || el.closest('#meta-auto-float-box')) continue;
                const tag = el.tagName ? el.tagName.toUpperCase() : '';
                if (tag === 'IMG' || tag === 'CANVAS') {
                    if (isVisibleEl(el)) return el;
                }
                const nested = el.querySelector ? el.querySelector('img, canvas') : null;
                if (nested && isVisibleEl(nested)) return nested;
            }
        } catch (e) {}
        return null;
    }

    window.__LENS_HIT_IMAGE_AT__ = function (cssX, cssY) {
        const el = findMediaAtPoint(cssX, cssY);
        if (!el) return JSON.stringify({ found: false });
        const r = el.getBoundingClientRect();
        const tag = el.tagName.toUpperCase();
        return JSON.stringify({
            found: true,
            tag: tag,
            src: tag === 'IMG' ? (el.currentSrc || el.src || '') : '',
            left: r.left,
            top: r.top,
            width: r.width,
            height: r.height
        });
    };

    window.__LENS_CAPTURE_CAPTCHA__ = function (targetX, targetY) {
        try {
            let el = null;
            if (typeof targetX === 'number' && typeof targetY === 'number' && targetX >= 0 && targetY >= 0) {
                el = findMediaAtPoint(targetX, targetY);
            }
            if (!el) {
                el = findCaptchaMediaElement();
            }
            if (!el) {
                return JSON.stringify({ ok: false, error: 'No captcha image found' });
            }

            const rect = el.getBoundingClientRect();
            const vv = window.visualViewport;
            const vvWidth = (vv && vv.width > 0) ? vv.width : (window.innerWidth || document.documentElement.clientWidth || 360);
            const vvOffsetLeft = (vv && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
            const vvOffsetTop = (vv && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;

            let dataUrl = '';
            let tainted = false;
            try {
                const tag = el.tagName.toUpperCase();
                const w = Math.max(1, Math.round(tag === 'IMG' ? (el.naturalWidth || rect.width) : (el.width || rect.width)));
                const h = Math.max(1, Math.round(tag === 'IMG' ? (el.naturalHeight || rect.height) : (el.height || rect.height)));
                const c = document.createElement('canvas');
                c.width = w;
                c.height = h;
                const ctx = c.getContext('2d');
                ctx.fillStyle = '#ffffff';
                ctx.fillRect(0, 0, w, h);
                ctx.drawImage(el, 0, 0, w, h);
                dataUrl = c.toDataURL('image/jpeg', 0.96);
            } catch (err) {
                tainted = true;
                dataUrl = '';
            }

            return JSON.stringify({
                ok: true,
                dataUrl: dataUrl,
                tainted: tainted,
                src: el.tagName.toUpperCase() === 'IMG' ? (el.currentSrc || el.src || '') : '',
                left: rect.left,
                top: rect.top,
                width: rect.width,
                height: rect.height,
                vvWidth: vvWidth,
                vvOffsetLeft: vvOffsetLeft,
                vvOffsetTop: vvOffsetTop
            });
        } catch (e) {
            return JSON.stringify({ ok: false, error: String(e) });
        }
    };

    window.__LENS_FILL_CODE__ = function (codeVal) {
        try {
            const inp = findVisibleCodeInput();
            if (!inp) return 'NO_INPUT';
            inp.scrollIntoView({ behavior: 'instant', block: 'center' });
            inp.focus();
            const lastVal = inp.value;
            const nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
            nativeSetter.call(inp, String(codeVal || ''));
            const tracker = inp._valueTracker;
            if (tracker) {
                tracker.setValue(lastVal === codeVal ? '' : lastVal);
            }
            inp.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: String(codeVal || '') }));
            inp.dispatchEvent(new Event('input', { bubbles: true }));
            inp.dispatchEvent(new Event('change', { bubbles: true }));
            if (codeVal) {
                inp.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: String(codeVal).slice(-1) }));
            }
            inp.blur();
            return 'OK';
        } catch (e) {
            return 'ERR:' + String(e);
        }
    };

    window.__LENS_FILL_CODE_AND_CONTINUE__ = function (codeVal) {
        const res = window.__LENS_FILL_CODE__(codeVal);
        if (res !== 'OK') return res;

        function clickContinueBtn(el) {
            if (!el) return false;
            const r = el.getBoundingClientRect();
            const cx = r.left + r.width / 2;
            const cy = r.top + r.height / 2;
            const pOpts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, pointerId: 1, pointerType: 'touch', isPrimary: true, button: 0, buttons: 1 };
            const mOpts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1 };
            try {
                if (typeof Touch !== 'undefined' && typeof TouchEvent !== 'undefined') {
                    const t = new Touch({ identifier: Date.now(), target: el, clientX: cx, clientY: cy, pageX: cx + window.scrollX, pageY: cy + window.scrollY });
                    el.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, touches: [t], targetTouches: [t], changedTouches: [t] }));
                    el.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [t] }));
                }
            } catch (e) {}
            try {
                el.dispatchEvent(new PointerEvent('pointerdown', pOpts));
                el.dispatchEvent(new MouseEvent('mousedown', mOpts));
                el.dispatchEvent(new PointerEvent('pointerup', pOpts));
                el.dispatchEvent(new MouseEvent('mouseup', mOpts));
            } catch (e) {}
            if (typeof el.click === 'function') el.click();
            return true;
        }

        function findEnabledContinue() {
            const all = document.querySelectorAll('button, a, [role="button"], span, div');
            let match = null;
            for (const el of all) {
                if (el.closest('#meta-auto-float-box')) continue;
                const txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (txt === 'continue' && isVisibleEl(el)) {
                    match = el;
                }
            }
            if (!match) return null;
            const btn = match.closest('button, a, [role="button"], [tabindex]') || match;
            if (btn.disabled || btn.getAttribute('aria-disabled') === 'true' || btn.closest('[aria-disabled="true"]')) return null;
            const st = window.getComputedStyle(btn);
            if (st.pointerEvents === 'none' || st.cursor === 'not-allowed') return null;
            return btn;
        }

        let tries = 0;
        const timer = setInterval(() => {
            tries++;
            const btn = findEnabledContinue();
            if (btn) {
                clearInterval(timer);
                btn.scrollIntoView({ behavior: 'instant', block: 'center' });
                clickContinueBtn(btn);
            } else if (tries >= 15) {
                clearInterval(timer);
            }
        }, 350);
        return 'OK_SCHEDULED_CONTINUE';
    };

    if (window.__LENS_OBSERVER_ATTACHED__) return;
    window.__LENS_OBSERVER_ATTACHED__ = true;

    let lastActive = false;
    let lastCapKey = '';

    function checkCaptchaState() {
        try {
            const active = isCaptchaPageActive();
            if (!active) {
                if (lastActive) {
                    lastActive = false;
                    lastCapKey = '';
                    if (window.LensBridge && typeof window.LensBridge.onCaptchaPageLeft === 'function') {
                        window.LensBridge.onCaptchaPageLeft(TAB_ID);
                    }
                }
                return;
            }

            const media = findCaptchaMediaElement();
            if (!media) return;

            if (media.tagName.toUpperCase() === 'IMG' && !media.__lensLoadBound) {
                media.__lensLoadBound = true;
                media.addEventListener('load', () => setTimeout(checkCaptchaState, 80));
            }

            if (!isMediaLoaded(media)) return;

            const r = media.getBoundingClientRect();
            const srcKey = media.tagName.toUpperCase() === 'IMG'
                ? (media.currentSrc || media.src || '').slice(0, 140)
                : ('canvas:' + media.width + 'x' + media.height);
            const capKey = location.pathname + '|' + srcKey + '|' + Math.round(r.width) + 'x' + Math.round(r.height);

            lastActive = true;
            if (capKey !== lastCapKey) {
                lastCapKey = capKey;
                if (window.LensBridge && typeof window.LensBridge.onCaptchaImageDetected === 'function') {
                    window.LensBridge.onCaptchaImageDetected(TAB_ID, capKey);
                }
            }
        } catch (e) {}
    }

    const mo = new MutationObserver(() => checkCaptchaState());
    const root = document.documentElement || document.body;
    if (root) {
        try { mo.observe(root, { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'style', 'class'] }); } catch (e) {}
    }
    window.addEventListener('load', checkCaptchaState);
    setInterval(checkCaptchaState, 700);
    checkCaptchaState();
})();

        """.trimIndent()

        private val LENS_RESULT_WATCHER_JS = """

(function () {
    'use strict';
    const TAB_ID = '__TAB_ID_PLACEHOLDER__';
    if (window.__LENS_RESULT_WATCHER_BOOTED__) return;
    window.__LENS_RESULT_WATCHER_BOOTED__ = true;

    const STOP_WORDS = new Set([
        'google', 'search', 'images', 'image', 'visual', 'matches', 'translate', 'homework',
        'about', 'results', 'result', 'signin', 'privacy', 'terms', 'captcha', 'human',
        'continue', 'reload', 'camera', 'upload', 'overview', 'feedback', 'listen', 'share',
        'learn', 'more', 'english', 'bangla', 'bengali', 'select', 'text', 'copy', 'copied',
        'source', 'sources', 'lens', 'filter', 'filters', 'products', 'shopping', 'exact',
        'all', 'web', 'news', 'videos', 'books', 'maps', 'flights', 'finance', 'tools',
        'settings', 'help', 'send', 'view', 'show', 'hide', 'open', 'close', 'back', 'next',
        'previous', 'page', 'menu', 'account', 'profile', 'login', 'logout', 'create',
        'submit', 'confirm', 'verify', 'verification', 'code', 'characters', 'letters',
        'numbers', 'reads', 'says', 'shows', 'appears', 'written', 'contains', 'displayed',
        'distorted', 'security', 'check', 'challenge', 'enter', 'type', 'below', 'above'
    ]);

    let lastSentCode = '';

    function emitCandidate(raw) {
        if (!raw) return;
        const cleaned = String(raw).replace(/\s+/g, '').trim();
        if (cleaned.length < 4 || cleaned.length > 10) return;
        if (!/^[A-Za-z0-9]+${'$'}/.test(cleaned)) return;
        if (STOP_WORDS.has(cleaned.toLowerCase())) return;
        if (cleaned === lastSentCode) return;
        lastSentCode = cleaned;
        try {
            if (window.LensResultBridge && typeof window.LensResultBridge.onCodeDetected === 'function') {
                window.LensResultBridge.onCodeDetected(TAB_ID, cleaned);
            }
        } catch (e) {}
    }

    try {
        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            const origWrite = navigator.clipboard.writeText.bind(navigator.clipboard);
            navigator.clipboard.writeText = function (text) {
                emitCandidate(text);
                return origWrite(text);
            };
        }
    } catch (e) {}

    function scanDomForCode() {
        try {
            if (document.readyState !== 'complete') return;
            const bodyText = document.body ? (document.body.innerText || '') : '';
            if (!bodyText || bodyText.length < 4) return;

            const patterns = [
                /(?:reads|says|shows|text is|code is|characters are|written as|appears to be|সম্ভবত|সংখ্যাটি|কোডটি)\s*[:\-"'\u201c\u2018`]*\s*([A-Za-z0-9]{4,10})\b/i,
                /["'\u201c\u2018`]([A-Za-z0-9]{4,10})["'\u201d\u2019`]/
            ];
            for (const re of patterns) {
                const m = bodyText.match(re);
                if (m && m[1]) {
                    const tok = m[1].trim();
                    if (!STOP_WORDS.has(tok.toLowerCase()) && (/\d/.test(tok) || /[A-Z]/.test(tok))) {
                        emitCandidate(tok);
                        return;
                    }
                }
            }

            const nodes = document.querySelectorAll('strong, b, code, mark, [data-attrid] span, h2, h3');
            for (const el of nodes) {
                const txt = (el.innerText || el.textContent || '').trim();
                if (!txt || txt.length > 14) continue;
                const compact = txt.replace(/\s+/g, '');
                if (/^[A-Za-z0-9]{4,10}${'$'}/.test(compact) && !STOP_WORDS.has(compact.toLowerCase())) {
                    const hasMix = (/[A-Za-z]/.test(compact) && /\d/.test(compact)) ||
                                   (/[A-Z]/.test(compact) && /[a-z]/.test(compact)) ||
                                   /^[A-Z0-9]{5,8}${'$'}/.test(compact);
                    if (hasMix) {
                        emitCandidate(compact);
                        return;
                    }
                }
            }
        } catch (e) {}
    }

    const mo = new MutationObserver(() => scanDomForCode());
    const root = document.documentElement || document.body;
    if (root) {
        try { mo.observe(root, { childList: true, subtree: true, characterData: true }); } catch (e) {}
    }
    setInterval(scanDomForCode, 1000);
    setTimeout(scanDomForCode, 600);
})();

        """.trimIndent()
    }
}

/**
 * Self-contained FileProvider-style ContentProvider for cache image URIs
 * (requires no extra res/xml file).
 */
class CacheFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String =
        if (uri.lastPathSegment?.lowercase()?.endsWith(".png") == true) "image/png" else "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolveFile(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val file = resolveFile(uri) ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun resolveFile(uri: Uri): File? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        val dir = File(ctx.cacheDir, "shared_images")
        val target = File(dir, name)
        return if (target.canonicalPath.startsWith(dir.canonicalPath) && target.exists()) target else null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        fun getUriForFile(context: Context, authority: String, file: File): Uri {
            return Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath("shared_images")
                .appendPath(file.name)
                .build()
        }
    }
}
/**
 * Complete Chrome-compatible Browser Extension Runtime (MV2 & MV3) for Android WebView tabs.
 */

object WebViewExtensionManager {

    private const val PREFS_META = "arafat_ext_metadata_v1"
    private const val KEY_EXT_LIST = "installed_extensions_json"
    private const val EXT_ORIGIN_HOST = "ext-assets.local"
    private const val EXT_BASE_URL = "https://$EXT_ORIGIN_HOST/"
    private val BLOCKED_EXTENSIONS = setOf(".dex", ".jar", ".so", ".apk", ".sh", ".exe", ".bat", ".elf", ".bin")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newCachedThreadPool()

    private val bgWebViews = ConcurrentHashMap<String, WebView>()
    private val bgReadySet = ConcurrentHashMap.newKeySet<String>()
    private val pendingBgQueue = ConcurrentHashMap<String, MutableList<String>>()
    private val activeTabs = ConcurrentHashMap<String, TabEntry>()
    private val popupWebViews = ConcurrentHashMap<String, MutableList<WebView>>()
    private val extLogs = ConcurrentHashMap<String, MutableList<String>>()
    private val alarmRunnables = ConcurrentHashMap<String, MutableMap<String, Runnable>>()
    private val sessionStorage = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val replyTargets = ConcurrentHashMap<String, Pair<String, String>>()
    private val portRoutes = ConcurrentHashMap<String, Pair<String, String>>()

    private class TabEntry(
        val tabId: String,
        val webView: WebView,
        @Volatile var currentUrl: String
    )

    data class ContentScriptRule(
        val matches: List<String>,
        val excludeMatches: List<String>,
        val includeGlobs: List<String>,
        val excludeGlobs: List<String>,
        val jsFiles: List<String>,
        val cssFiles: List<String>,
        val runAt: String,
        val allFrames: Boolean
    )

    data class ExtensionMeta(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val manifestVersion: Int,
        val scriptCount: Int,
        val cssCount: Int,
        var enabled: Boolean,
        val dirPath: String,
        val popupPath: String,
        val optionsPath: String,
        val hasBackground: Boolean
    )

    fun getInstalledExtensions(context: Context): MutableList<ExtensionMeta> {
        val prefs = context.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_EXT_LIST, "[]") ?: "[]"
        val list = mutableListOf<ExtensionMeta>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val dirPath = o.optString("dirPath", "")
                if (dirPath.isNotBlank() && File(dirPath).exists()) {
                    list.add(
                        ExtensionMeta(
                            id = o.optString("id"),
                            name = o.optString("name", "Extension"),
                            version = o.optString("version", "1.0"),
                            description = o.optString("description", ""),
                            manifestVersion = o.optInt("manifestVersion", 3),
                            scriptCount = o.optInt("scriptCount", 0),
                            cssCount = o.optInt("cssCount", 0),
                            enabled = o.optBoolean("enabled", true),
                            dirPath = dirPath,
                            popupPath = o.optString("popupPath", ""),
                            optionsPath = o.optString("optionsPath", ""),
                            hasBackground = o.optBoolean("hasBackground", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return list
    }

    private fun saveInstalledExtensions(context: Context, list: List<ExtensionMeta>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("name", e.name)
                put("version", e.version)
                put("description", e.description)
                put("manifestVersion", e.manifestVersion)
                put("scriptCount", e.scriptCount)
                put("cssCount", e.cssCount)
                put("enabled", e.enabled)
                put("dirPath", e.dirPath)
                put("popupPath", e.popupPath)
                put("optionsPath", e.optionsPath)
                put("hasBackground", e.hasBackground)
            })
        }
        context.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_EXT_LIST, arr.toString())
            .apply()
    }

    fun getActiveExtensionCount(context: Context): Int {
        return getInstalledExtensions(context).count { it.enabled }
    }

    private fun appendLog(extId: String, level: String, msg: String) {
        val list = extLogs.getOrPut(extId) { mutableListOf() }
        synchronized(list) {
            list.add("[$level] $msg")
            if (list.size > 150) list.removeAt(0)
        }
    }

    fun importExtensions(
        context: Context,
        uris: List<Uri>,
        bgHost: FrameLayout,
        onComplete: (imported: Int, failed: Int) -> Unit
    ) {
        ioExecutor.execute {
            var okCount = 0
            var failCount = 0
            val existing = getInstalledExtensions(context)

            for (uri in uris) {
                try {
                    val displayName = resolveDisplayName(context, uri)
                    val meta = if (displayName.lowercase().endsWith(".js")) {
                        importStandaloneJs(context, uri, displayName)
                    } else {
                        importZipArchive(context, uri, displayName)
                    }
                    if (meta != null) {
                        existing.add(meta)
                        okCount++
                        appendLog(meta.id, "INFO", "Installed ${meta.name} v${meta.version} (MV${meta.manifestVersion})")
                    } else {
                        failCount++
                    }
                } catch (_: Exception) {
                    failCount++
                }
            }

            saveInstalledExtensions(context, existing)
            mainHandler.post {
                syncBackgroundEngines(context, bgHost)
                onComplete(okCount, failCount)
            }
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx) ?: "extension.zip"
                }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment ?: "extension.zip"
    }

    private fun importStandaloneJs(context: Context, uri: Uri, fileName: String): ExtensionMeta? {
        val extId = "ext_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val extDir = File(File(context.filesDir, "webview_extensions"), extId).apply { mkdirs() }
        val jsText = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return null

        val safeJsName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        File(extDir, safeJsName).writeText(jsText, Charsets.UTF_8)

        val cleanTitle = safeJsName.removeSuffix(".js")
        val manifest = JSONObject().apply {
            put("manifest_version", 3)
            put("name", cleanTitle)
            put("version", "1.0.0")
            put("description", "Standalone JS userscript/extension")
            put("content_scripts", JSONArray().apply {
                put(JSONObject().apply {
                    put("matches", JSONArray().put("<all_urls>"))
                    put("js", JSONArray().put(safeJsName))
                    put("run_at", "document_idle")
                    put("all_frames", false)
                })
            })
        }
        File(extDir, "manifest.json").writeText(manifest.toString(2), Charsets.UTF_8)

        return ExtensionMeta(
            id = extId,
            name = cleanTitle,
            version = "1.0.0",
            description = "Standalone JS extension",
            manifestVersion = 3,
            scriptCount = 1,
            cssCount = 0,
            enabled = true,
            dirPath = extDir.absolutePath,
            popupPath = "",
            optionsPath = "",
            hasBackground = false
        )
    }

    private fun importZipArchive(context: Context, uri: Uri, fileName: String): ExtensionMeta? {
        val extId = "ext_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val extDir = File(File(context.filesDir, "webview_extensions"), extId).apply { mkdirs() }
        val canonicalRoot = extDir.canonicalPath + File.separator

        val input: InputStream = context.contentResolver.openInputStream(uri) ?: return null
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryName = entry.name.replace("\\", "/")
                val lower = entryName.lowercase()
                val isBlocked = BLOCKED_EXTENSIONS.any { lower.endsWith(it) }
                if (!isBlocked && !entryName.contains("__MACOSX")) {
                    val outFile = File(extDir, entryName)
                    val canonicalOut = outFile.canonicalPath
                    if (canonicalOut.startsWith(canonicalRoot)) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                zis.copyTo(fos)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestFile = findManifestFile(extDir) ?: run {
            extDir.deleteRecursively()
            return null
        }
        val actualRootDir = manifestFile.parentFile ?: extDir
        val manifestJson = JSONObject(manifestFile.readText(Charsets.UTF_8))

        val mv = manifestJson.optInt("manifest_version", 3)
        val rawName = manifestJson.optString("name", fileName.removeSuffix(".zip"))
        val name = resolveI18nPlaceholder(actualRootDir, rawName)
        val version = manifestJson.optString("version", "1.0")
        val rawDesc = manifestJson.optString("description", "")
        val desc = resolveI18nPlaceholder(actualRootDir, rawDesc)

        var jsCount = 0
        var cssCount = 0
        val csArr = manifestJson.optJSONArray("content_scripts")
        if (csArr != null) {
            for (i in 0 until csArr.length()) {
                val item = csArr.optJSONObject(i) ?: continue
                jsCount += item.optJSONArray("js")?.length() ?: 0
                cssCount += item.optJSONArray("css")?.length() ?: 0
            }
        }

        val popupPath = manifestJson.optJSONObject("action")?.optString("default_popup", "")
            ?.takeIf { it.isNotBlank() }
            ?: manifestJson.optJSONObject("browser_action")?.optString("default_popup", "")
                ?.takeIf { it.isNotBlank() }
            ?: manifestJson.optJSONObject("page_action")?.optString("default_popup", "")
                ?.takeIf { it.isNotBlank() }
            ?: ""

        val optionsPath = manifestJson.optString("options_page", "").takeIf { it.isNotBlank() }
            ?: manifestJson.optJSONObject("options_ui")?.optString("page", "")?.takeIf { it.isNotBlank() }
            ?: ""

        val bgObj = manifestJson.optJSONObject("background")
        val hasBg = bgObj != null && (
            bgObj.optString("service_worker", "").isNotBlank() ||
            bgObj.optString("page", "").isNotBlank() ||
            (bgObj.optJSONArray("scripts")?.length() ?: 0) > 0
        )

        return ExtensionMeta(
            id = extId,
            name = name.ifBlank { "Extension" },
            version = version,
            description = desc,
            manifestVersion = mv,
            scriptCount = jsCount,
            cssCount = cssCount,
            enabled = true,
            dirPath = actualRootDir.absolutePath,
            popupPath = popupPath.trimStart('/'),
            optionsPath = optionsPath.trimStart('/'),
            hasBackground = hasBg
        )
    }

    private fun findManifestFile(root: File): File? {
        val direct = File(root, "manifest.json")
        if (direct.exists() && direct.isFile) return direct
        root.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val nested = File(child, "manifest.json")
                if (nested.exists() && nested.isFile) return nested
            }
        }
        return null
    }

    private fun resolveI18nPlaceholder(extDir: File, value: String): String {
        if (!value.startsWith("__MSG_") || !value.endsWith("__")) return value
        val key = value.removePrefix("__MSG_").removeSuffix("__")
        val msg = readI18nMessage(extDir, key)
        return msg.ifBlank { value }
    }

    private fun readI18nMessage(extDir: File, key: String): String {
        val candidates = listOf(
            File(extDir, "_locales/en/messages.json"),
            File(extDir, "_locales/en_US/messages.json")
        )
        for (f in candidates) {
            if (f.exists()) {
                try {
                    val json = JSONObject(f.readText(Charsets.UTF_8))
                    val entry = json.optJSONObject(key)
                    if (entry != null) return entry.optString("message", "")
                } catch (_: Exception) {}
            }
        }
        return ""
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun syncBackgroundEngines(context: Context, hostContainer: FrameLayout) {
        mainHandler.post {
            val installed = getInstalledExtensions(context)
            val enabledBgIds = installed.filter { it.enabled && it.hasBackground }.map { it.id }.toSet()

            val toRemove = bgWebViews.keys.filter { !enabledBgIds.contains(it) }
            for (extId in toRemove) {
                destroyBackgroundEngine(extId)
            }

            for (ext in installed) {
                if (ext.enabled && ext.hasBackground && !bgWebViews.containsKey(ext.id)) {
                    startBackgroundEngine(context, hostContainer, ext)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startBackgroundEngine(context: Context, hostContainer: FrameLayout, ext: ExtensionMeta) {
        try {
            bgReadySet.remove(ext.id)
            val wv = WebView(context).apply {
                layoutParams = FrameLayout.LayoutParams(2, 2)
                alpha = 0.01f
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.allowFileAccess = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                settings.userAgentString = MainActivity.MOBILE_CHROME_UA
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    settings.offscreenPreRaster = true
                }
                addJavascriptInterface(AndroidCustomExtBridge(context, ext.id, "bg", ""), "AndroidCustomExtBridge")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        return interceptExtensionAssetRequest(context, request?.url?.toString())
                            ?: super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        bgReadySet.add(ext.id)
                        appendLog(ext.id, "BG", "Background engine ready")
                        flushPendingBgQueue(ext.id)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                        if (cm != null) {
                            appendLog(ext.id, cm.messageLevel().name, cm.message() ?: "")
                        }
                        return true
                    }
                }
            }

            hostContainer.addView(wv)
            wv.onResume()
            wv.resumeTimers()
            bgWebViews[ext.id] = wv
            wv.loadUrl("${EXT_BASE_URL}${ext.id}/__bg.html")
        } catch (e: Exception) {
            appendLog(ext.id, "ERR", "BG start failed: ${e.message}")
        }
    }

    private fun destroyBackgroundEngine(extId: String) {
        bgReadySet.remove(extId)
        pendingBgQueue.remove(extId)
        alarmRunnables.remove(extId)?.values?.forEach { mainHandler.removeCallbacks(it) }
        bgWebViews.remove(extId)?.let { wv ->
            try {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            } catch (_: Exception) {}
        }
    }

    private fun dispatchToBackground(extId: String, eventJson: String) {
        mainHandler.post {
            val wv = bgWebViews[extId]
            if (wv == null || !bgReadySet.contains(extId)) {
                val q = pendingBgQueue.getOrPut(extId) { mutableListOf() }
                synchronized(q) { q.add(eventJson) }
                return@post
            }
            val quoted = JSONObject.quote(eventJson)
            wv.evaluateJavascript("if(window.__EXT_DISPATCH_EVENT__) window.__EXT_DISPATCH_EVENT__($quoted, '${extId}');", null)
        }
    }

    private fun flushPendingBgQueue(extId: String) {
        val q = pendingBgQueue.remove(extId) ?: return
        val wv = bgWebViews[extId] ?: return
        synchronized(q) {
            for (ev in q) {
                val quoted = JSONObject.quote(ev)
                wv.evaluateJavascript("if(window.__EXT_DISPATCH_EVENT__) window.__EXT_DISPATCH_EVENT__($quoted, '${extId}');", null)
            }
        }
    }

    fun interceptExtensionAssetRequest(context: Context, urlString: String?): WebResourceResponse? {
        if (urlString.isNullOrBlank()) return null
        val uri = try { Uri.parse(urlString) } catch (_: Exception) { return null }
        if (!EXT_ORIGIN_HOST.equals(uri.host, ignoreCase = true)) return null

        val segs = uri.pathSegments ?: return null
        if (segs.isEmpty()) return null
        val extId = segs[0]
        val relPath = segs.drop(1).joinToString("/")

        val ext = getInstalledExtensions(context).find { it.id == extId } ?: return null
        val extDir = File(ext.dirPath)

        val corsHeaders = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers" to "*"
        )

        if (relPath == "__bg.html") {
            val html = synthesizeBackgroundHtml(ext, extDir)
            return WebResourceResponse("text/html", "UTF-8", 200, "OK", corsHeaders, ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
        }

        val targetFile = File(extDir, relPath)
        val canonicalRoot = extDir.canonicalPath + File.separator
        if (!targetFile.exists() || !targetFile.isFile || !targetFile.canonicalPath.startsWith(canonicalRoot)) {
            return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", corsHeaders, ByteArrayInputStream(ByteArray(0)))
        }

        val mime = guessMimeType(relPath)
        if (mime == "text/html") {
            val rawHtml = targetFile.readText(Charsets.UTF_8)
            val polyfillTag = "<script>${buildPolyfillJs(extId, "popup", "")}</script>"
            val patched = if (rawHtml.contains("<head>", ignoreCase = true)) {
                rawHtml.replaceFirst(Regex("(?i)<head>"), "<head>$polyfillTag")
            } else {
                polyfillTag + rawHtml
            }
            return WebResourceResponse("text/html", "UTF-8", 200, "OK", corsHeaders, ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8)))
        }

        return WebResourceResponse(mime, "UTF-8", 200, "OK", corsHeaders, FileInputStream(targetFile))
    }

    private fun synthesizeBackgroundHtml(ext: ExtensionMeta, extDir: File): String {
        val manifestFile = File(extDir, "manifest.json")
        val manifest = if (manifestFile.exists()) JSONObject(manifestFile.readText(Charsets.UTF_8)) else JSONObject()
        val bg = manifest.optJSONObject("background") ?: JSONObject()

        val polyfill = buildPolyfillJs(ext.id, "bg", "")
        val scriptTags = StringBuilder()

        val sw = bg.optString("service_worker", "")
        val bgType = bg.optString("type", "")
        val bgPage = bg.optString("page", "")
        val scriptsArr = bg.optJSONArray("scripts")

        if (bgPage.isNotBlank()) {
            val pageFile = File(extDir, bgPage.trimStart('/'))
            if (pageFile.exists()) {
                val raw = pageFile.readText(Charsets.UTF_8)
                val tag = "<script>$polyfill</script>"
                return if (raw.contains("<head>", ignoreCase = true)) {
                    raw.replaceFirst(Regex("(?i)<head>"), "<head>$tag")
                } else {
                    tag + raw
                }
            }
        }

        if (sw.isNotBlank()) {
            val cleanSw = sw.trimStart('/')
            if (bgType.equals("module", ignoreCase = true)) {
                scriptTags.append("<script type=\"module\" src=\"${EXT_BASE_URL}${ext.id}/$cleanSw\"></script>\n")
            } else {
                scriptTags.append("<script src=\"${EXT_BASE_URL}${ext.id}/$cleanSw\"></script>\n")
            }
        }

        if (scriptsArr != null) {
            for (i in 0 until scriptsArr.length()) {
                val s = scriptsArr.optString(i, "").trimStart('/')
                if (s.isNotBlank()) {
                    scriptTags.append("<script src=\"${EXT_BASE_URL}${ext.id}/$s\"></script>\n")
                }
            }
        }

        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <script>$polyfill</script>
            </head>
            <body>
              $scriptTags
            </body>
            </html>
        """.trimIndent()
    }

    private fun guessMimeType(path: String): String {
        val p = path.lowercase()
        return when {
            p.endsWith(".html") || p.endsWith(".htm") -> "text/html"
            p.endsWith(".js") || p.endsWith(".mjs") -> "application/javascript"
            p.endsWith(".css") -> "text/css"
            p.endsWith(".json") -> "application/json"
            p.endsWith(".wasm") -> "application/wasm"
            p.endsWith(".png") -> "image/png"
            p.endsWith(".jpg") || p.endsWith(".jpeg") -> "image/jpeg"
            p.endsWith(".svg") -> "image/svg+xml"
            p.endsWith(".webp") -> "image/webp"
            p.endsWith(".gif") -> "image/gif"
            p.endsWith(".woff2") -> "font/woff2"
            else -> "application/octet-stream"
        }
    }

    private fun buildPolyfillJs(extId: String, ctxType: String, tabId: String): String {
        return CHROME_POLYFILL_JS
            .replace("__EXT_ID__", extId)
            .replace("__CTX_TYPE__", ctxType)
            .replace("__TAB_ID__", tabId)
    }

    fun registerTabExtensionScripts(context: Context, tabId: String, webView: WebView, initialUrl: String) {
        activeTabs[tabId] = TabEntry(tabId, webView, initialUrl)
        try {
            webView.addJavascriptInterface(AndroidCustomExtBridge(context, "tab_bridge", "tab", tabId), "AndroidCustomExtBridge")
        } catch (_: Exception) {}

        val docStartBundle = buildTabBootstrapBundle(context, tabId, "document_start")
        if (docStartBundle.isNotBlank()) {
            tryAddDocumentStartScriptCompat(webView, docStartBundle)
        }
    }

    private fun tryAddDocumentStartScriptCompat(webView: WebView, script: String) {
        try {
            val featureCls = Class.forName("androidx.webkit.WebViewFeature")
            val isSupported = featureCls.getMethod("isFeatureSupported", String::class.java)
                .invoke(null, "DOCUMENT_START_SCRIPT") as? Boolean ?: false
            if (isSupported) {
                val compatCls = Class.forName("androidx.webkit.WebViewCompat")
                compatCls.getMethod("addDocumentStartJavaScript", WebView::class.java, String::class.java, Set::class.java)
                    .invoke(null, webView, script, setOf("*"))
            }
        } catch (_: Exception) {}
    }

    fun updateTabUrl(tabId: String, url: String) {
        activeTabs[tabId]?.currentUrl = url
    }

    fun unregisterTabWebView(tabId: String) {
        activeTabs.remove(tabId)
    }

    fun injectFallbackOnPageStarted(context: Context, tabId: String, webView: WebView, url: String?) {
        if (url.isNullOrBlank()) return
        injectMatchingExtensionsForPhase(context, tabId, webView, url, "document_start")
    }

    fun injectFallbackOnPageFinished(context: Context, tabId: String, webView: WebView, url: String?) {
        if (url.isNullOrBlank()) return
        injectMatchingExtensionsForPhase(context, tabId, webView, url, "document_end")
        injectMatchingExtensionsForPhase(context, tabId, webView, url, "document_idle")
    }

    private fun parseContentScripts(ext: ExtensionMeta): List<ContentScriptRule> {
        val manifestFile = File(ext.dirPath, "manifest.json")
        if (!manifestFile.exists()) return emptyList()
        val rules = mutableListOf<ContentScriptRule>()
        try {
            val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
            val arr = manifest.optJSONArray("content_scripts") ?: return emptyList()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                rules.add(
                    ContentScriptRule(
                        matches = jsonArrayToList(o.optJSONArray("matches")),
                        excludeMatches = jsonArrayToList(o.optJSONArray("exclude_matches")),
                        includeGlobs = jsonArrayToList(o.optJSONArray("include_globs")),
                        excludeGlobs = jsonArrayToList(o.optJSONArray("exclude_globs")),
                        jsFiles = jsonArrayToList(o.optJSONArray("js")),
                        cssFiles = jsonArrayToList(o.optJSONArray("css")),
                        runAt = o.optString("run_at", "document_idle"),
                        allFrames = o.optBoolean("all_frames", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return rules
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "")
            if (v.isNotBlank()) out.add(v)
        }
        return out
    }

    private fun buildTabBootstrapBundle(context: Context, tabId: String, phase: String): String {
        val enabled = getInstalledExtensions(context).filter { it.enabled }
        if (enabled.isEmpty()) return ""
        val sb = StringBuilder()
        for (ext in enabled) {
            val rules = parseContentScripts(ext).filter { it.runAt == phase }
            if (rules.isEmpty()) continue
            sb.append(buildPolyfillJs(ext.id, "tab", tabId)).append("\n")
        }
        return sb.toString()
    }

    private fun injectMatchingExtensionsForPhase(
        context: Context,
        tabId: String,
        webView: WebView,
        url: String,
        phase: String
    ) {
        val enabled = getInstalledExtensions(context).filter { it.enabled }
        for (ext in enabled) {
            val rules = parseContentScripts(ext).filter { it.runAt == phase && urlMatchesRule(url, it) }
            if (rules.isEmpty()) continue

            val polyfill = buildPolyfillJs(ext.id, "tab", tabId)
            webView.evaluateJavascript(polyfill, null)

            for (rule in rules) {
                for (cssRel in rule.cssFiles) {
                    val cssFile = File(ext.dirPath, cssRel.trimStart('/'))
                    if (cssFile.exists()) {
                        val cssQuoted = JSONObject.quote(cssFile.readText(Charsets.UTF_8))
                        val cssJs = "(function(){var s=document.createElement('style');s.textContent=$cssQuoted;(document.head||document.documentElement).appendChild(s);})();"
                        webView.evaluateJavascript(cssJs, null)
                    }
                }
                for (jsRel in rule.jsFiles) {
                    val jsFile = File(ext.dirPath, jsRel.trimStart('/'))
                    if (jsFile.exists()) {
                        val guardKey = "__EXT_INJ_${ext.id}_${jsRel.hashCode()}__"
                        val code = jsFile.readText(Charsets.UTF_8)
                        val wrapped = "(function(){var k='$guardKey'+location.href;if(window[k])return;window[k]=true;try{\n$code\n}catch(e){console.error('[EXT:${ext.name}]',e);}})();"
                        webView.evaluateJavascript(wrapped, null)
                    }
                }
            }
        }
    }

    private fun urlMatchesRule(url: String, rule: ContentScriptRule): Boolean {
        if (rule.matches.isEmpty()) return false
        val matched = rule.matches.any { matchPattern(url, it) }
        if (!matched) return false
        if (rule.excludeMatches.any { matchPattern(url, it) }) return false
        if (rule.includeGlobs.isNotEmpty() && rule.includeGlobs.none { matchGlob(url, it) }) return false
        if (rule.excludeGlobs.any { matchGlob(url, it) }) return false
        return true
    }

    private fun wildcardToRegex(pattern: String, supportQuestion: Boolean): String {
        val sb = StringBuilder("^")
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append(if (supportQuestion) "." else "\\?")
                '.', '+', '^', '$', '(', ')', '[', ']', '{', '}', '|', '\\' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        sb.append("$")
        return sb.toString()
    }

    private fun matchPattern(url: String, pattern: String): Boolean {
        val p = pattern.trim()
        if (p == "<all_urls>" || p == "*://*/*" || p == "http://*/*" || p == "https://*/*") {
            return url.startsWith("http://") || url.startsWith("https://")
        }
        val variants = mutableListOf(p)
        if (p.contains("://*.")) {
            variants.add(p.replace("://*.", "://"))
        }
        for (v in variants) {
            val regexStr = wildcardToRegex(v, false)
            try {
                if (Regex(regexStr, RegexOption.IGNORE_CASE).matches(url)) return true
            } catch (_: Exception) {}
        }
        return false
    }

    private fun matchGlob(url: String, glob: String): Boolean {
        val regexStr = wildcardToRegex(glob.trim(), true)
        return try {
            Regex(regexStr, RegexOption.IGNORE_CASE).matches(url)
        } catch (_: Exception) {
            false
        }
    }

    class AndroidCustomExtBridge(
        private val context: Context,
        private val defaultExtId: String,
        private val ctxType: String,
        private val tabId: String
    ) {
        private fun storagePrefs(extId: String, area: String) =
            context.getSharedPreferences("ext_store_${extId}_$area", Context.MODE_PRIVATE)

        @JavascriptInterface
        fun getManifestJson(extId: String): String {
            val ext = getInstalledExtensions(context).find { it.id == extId } ?: return "{}"
            val f = File(ext.dirPath, "manifest.json")
            return if (f.exists()) f.readText(Charsets.UTF_8) else "{}"
        }

        @JavascriptInterface
        fun readExtensionAssetText(extId: String, relPath: String): String {
            val ext = getInstalledExtensions(context).find { it.id == extId } ?: return ""
            val f = File(ext.dirPath, relPath.trimStart('/'))
            val root = File(ext.dirPath).canonicalPath + File.separator
            return if (f.exists() && f.isFile && f.canonicalPath.startsWith(root)) {
                f.readText(Charsets.UTF_8)
            } else ""
        }

        @JavascriptInterface
        fun readExtensionAssetBase64(extId: String, relPath: String): String {
            val ext = getInstalledExtensions(context).find { it.id == extId } ?: return ""
            val f = File(ext.dirPath, relPath.trimStart('/'))
            val root = File(ext.dirPath).canonicalPath + File.separator
            return if (f.exists() && f.isFile && f.canonicalPath.startsWith(root)) {
                Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
            } else ""
        }

        @JavascriptInterface
        fun runtimeSendMessage(extId: String, fromCtx: String, fromTabId: String, msgId: String, payloadJson: String) {
            val targetId = if (fromCtx == "tab") fromTabId else extId
            replyTargets[msgId] = Pair(fromCtx, targetId)
            val sender = JSONObject().apply {
                put("id", extId)
                if (fromTabId.isNotBlank()) {
                    put("tab", JSONObject().apply {
                        put("id", fromTabId)
                        put("url", activeTabs[fromTabId]?.currentUrl ?: "")
                    })
                }
            }
            val ev = JSONObject().apply {
                put("type", "runtime_message")
                put("msgId", msgId)
                put("sender", sender)
                put("payload", parseAnyJson(payloadJson))
            }.toString()

            if (fromCtx != "bg") {
                dispatchToBackground(extId, ev)
            } else {
                broadcastToPopups(extId, ev)
                for (tab in activeTabs.values) {
                    evalDispatch(tab.webView, ev)
                }
            }
        }

        @JavascriptInterface
        fun tabsSendMessage(extId: String, targetTabId: String, msgId: String, payloadJson: String) {
            replyTargets[msgId] = Pair(ctxType, if (ctxType == "tab") tabId else extId)
            val tab = activeTabs[targetTabId] ?: activeTabs.values.firstOrNull() ?: return
            val ev = JSONObject().apply {
                put("type", "runtime_message")
                put("msgId", msgId)
                put("sender", JSONObject().put("id", extId))
                put("payload", parseAnyJson(payloadJson))
            }.toString()
            evalDispatch(tab.webView, ev)
        }

        @JavascriptInterface
        fun sendMessageReply(extId: String, msgId: String, respJson: String) {
            val target = replyTargets.remove(msgId) ?: return
            val ev = JSONObject().apply {
                put("type", "runtime_reply")
                put("msgId", msgId)
                put("payload", parseAnyJson(respJson))
            }.toString()
            when (target.first) {
                "bg" -> dispatchToBackground(target.second, ev)
                "popup" -> broadcastToPopups(target.second, ev)
                "tab" -> activeTabs[target.second]?.let { evalDispatch(it.webView, ev) }
            }
        }

        @JavascriptInterface
        fun portConnect(extId: String, fromCtx: String, fromTabId: String, portId: String, name: String) {
            portRoutes[portId] = Pair(extId, fromTabId)
            val ev = JSONObject().apply {
                put("type", "port_connect")
                put("portId", portId)
                put("name", name)
                put("sender", JSONObject().put("id", extId))
            }.toString()
            if (fromCtx != "bg") {
                dispatchToBackground(extId, ev)
            } else {
                activeTabs[fromTabId]?.let { evalDispatch(it.webView, ev) }
            }
        }

        @JavascriptInterface
        fun portPostMessage(extId: String, fromCtx: String, fromTabId: String, portId: String, payloadJson: String) {
            val route = portRoutes[portId] ?: Pair(extId, fromTabId)
            val ev = JSONObject().apply {
                put("type", "port_message")
                put("portId", portId)
                put("payload", parseAnyJson(payloadJson))
            }.toString()
            if (fromCtx != "bg") {
                dispatchToBackground(route.first, ev)
            } else {
                if (route.second.isNotBlank()) {
                    activeTabs[route.second]?.let { evalDispatch(it.webView, ev) }
                } else {
                    broadcastToPopups(route.first, ev)
                }
            }
        }

        @JavascriptInterface
        fun portDisconnect(extId: String, fromCtx: String, fromTabId: String, portId: String) {
            val route = portRoutes.remove(portId) ?: Pair(extId, fromTabId)
            val ev = JSONObject().apply {
                put("type", "port_disconnect")
                put("portId", portId)
            }.toString()
            if (fromCtx != "bg") {
                dispatchToBackground(route.first, ev)
            } else {
                if (route.second.isNotBlank()) {
                    activeTabs[route.second]?.let { evalDispatch(it.webView, ev) }
                } else {
                    broadcastToPopups(route.first, ev)
                }
            }
        }

        @JavascriptInterface
        fun tabsQuery(queryJson: String): String {
            val arr = JSONArray()
            var idx = 1
            for (t in activeTabs.values) {
                arr.put(JSONObject().apply {
                    put("id", t.tabId)
                    put("index", idx++)
                    put("active", true)
                    put("url", t.currentUrl)
                    put("status", "complete")
                })
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun storageGet(extId: String, area: String, keysJson: String): String {
            val result = JSONObject()
            val allMap: Map<String, String> = if (area == "session") {
                sessionStorage.getOrPut(extId) { ConcurrentHashMap() }
            } else {
                storagePrefs(extId, area).all.mapValues { it.value?.toString() ?: "" }
            }

            if (keysJson.isBlank()) {
                for ((k, v) in allMap) result.put(k, parseAnyJson(v))
                return result.toString()
            }
            try {
                val parsed = parseAnyJson(keysJson)
                when (parsed) {
                    is String -> {
                        if (allMap.containsKey(parsed)) result.put(parsed, parseAnyJson(allMap[parsed]!!))
                    }
                    is JSONArray -> {
                        for (i in 0 until parsed.length()) {
                            val k = parsed.optString(i)
                            if (allMap.containsKey(k)) result.put(k, parseAnyJson(allMap[k]!!))
                        }
                    }
                    is JSONObject -> {
                        val it = parsed.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            if (allMap.containsKey(k)) {
                                result.put(k, parseAnyJson(allMap[k]!!))
                            } else {
                                result.put(k, parsed.opt(k))
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            return result.toString()
        }

        @JavascriptInterface
        fun storageSet(extId: String, area: String, itemsJson: String) {
            val changes = JSONObject()
            try {
                val obj = JSONObject(itemsJson)
                val keys = obj.keys()
                if (area == "session") {
                    val map = sessionStorage.getOrPut(extId) { ConcurrentHashMap() }
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val newVal = obj.opt(k)
                        val oldRaw = map[k]
                        map[k] = JSONObject.wrap(newVal)?.toString() ?: newVal.toString()
                        changes.put(k, JSONObject().apply {
                            if (oldRaw != null) put("oldValue", parseAnyJson(oldRaw))
                            put("newValue", newVal)
                        })
                    }
                } else {
                    val prefs = storagePrefs(extId, area)
                    val editor = prefs.edit()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val newVal = obj.opt(k)
                        val oldRaw = prefs.getString(k, null)
                        val encoded = when (newVal) {
                            is String -> JSONObject.quote(newVal)
                            else -> newVal?.toString() ?: "null"
                        }
                        editor.putString(k, encoded)
                        changes.put(k, JSONObject().apply {
                            if (oldRaw != null) put("oldValue", parseAnyJson(oldRaw))
                            put("newValue", newVal)
                        })
                    }
                    editor.apply()
                }
                broadcastStorageChanged(extId, area, changes)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun storageRemove(extId: String, area: String, keysArrJson: String) {
            val changes = JSONObject()
            try {
                val arr = JSONArray(keysArrJson)
                if (area == "session") {
                    val map = sessionStorage.getOrPut(extId) { ConcurrentHashMap() }
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i)
                        val oldRaw = map.remove(k)
                        if (oldRaw != null) changes.put(k, JSONObject().put("oldValue", parseAnyJson(oldRaw)))
                    }
                } else {
                    val prefs = storagePrefs(extId, area)
                    val editor = prefs.edit()
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i)
                        val oldRaw = prefs.getString(k, null)
                        if (oldRaw != null) {
                            editor.remove(k)
                            changes.put(k, JSONObject().put("oldValue", parseAnyJson(oldRaw)))
                        }
                    }
                    editor.apply()
                }
                if (changes.length() > 0) broadcastStorageChanged(extId, area, changes)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun storageClear(extId: String, area: String) {
            if (area == "session") {
                sessionStorage.remove(extId)
            } else {
                storagePrefs(extId, area).edit().clear().apply()
            }
            broadcastStorageChanged(extId, area, JSONObject())
        }

        @JavascriptInterface
        fun nativeHttpRequest(urlString: String, method: String, headersJson: String, body: String): String {
            val res = JSONObject()
            var conn: HttpURLConnection? = null
            return try {
                val url = URL(urlString)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 15000
                    readTimeout = 15000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", MainActivity.MOBILE_CHROME_UA)
                    val hdrs = try { JSONObject(headersJson) } catch (_: Exception) { JSONObject() }
                    val it = hdrs.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        setRequestProperty(k, hdrs.optString(k, ""))
                    }
                    if (body.isNotEmpty() && method != "GET" && method != "HEAD") {
                        doOutput = true
                        outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    }
                }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                val outHdrs = JSONObject()
                conn.headerFields?.forEach { (k, v) ->
                    if (k != null && !v.isNullOrEmpty()) outHdrs.put(k, v.joinToString(", "))
                }
                res.put("ok", true)
                res.put("status", status)
                res.put("headers", outHdrs)
                res.put("bodyBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                res.toString()
            } catch (e: Exception) {
                res.put("ok", false)
                res.put("error", e.message ?: "HTTP failed")
                res.toString()
            } finally {
                conn?.disconnect()
            }
        }

        @JavascriptInterface
        fun scriptingExecuteScript(extId: String, targetTabId: String, code: String): String {
            val tab = activeTabs[targetTabId] ?: activeTabs.values.firstOrNull() ?: return "null"
            mainHandler.post {
                tab.webView.evaluateJavascript(code, null)
            }
            return "true"
        }

        @JavascriptInterface
        fun scriptingInsertCSS(extId: String, targetTabId: String, css: String) {
            val tab = activeTabs[targetTabId] ?: activeTabs.values.firstOrNull() ?: return
            val quoted = JSONObject.quote(css)
            val js = "(function(){var s=document.createElement('style');s.textContent=$quoted;(document.head||document.documentElement).appendChild(s);})();"
            mainHandler.post { tab.webView.evaluateJavascript(js, null) }
        }

        @JavascriptInterface
        fun captureVisibleTab(targetTabId: String): String {
            val tab = activeTabs[targetTabId] ?: activeTabs.values.firstOrNull() ?: return ""
            var dataUrl = ""
            val latch = java.util.concurrent.CountDownLatch(1)
            mainHandler.post {
                try {
                    val wv = tab.webView
                    if (wv.width > 0 && wv.height > 0) {
                        val bmp = Bitmap.createBitmap(wv.width, wv.height, Bitmap.Config.ARGB_8888)
                        val c = Canvas(bmp)
                        wv.draw(c)
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                        bmp.recycle()
                        dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    }
                } catch (_: Exception) {}
                latch.countDown()
            }
            try { latch.await(3, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            return dataUrl
        }

        @JavascriptInterface
        fun alarmsCreate(extId: String, name: String, delayMs: Long, periodMs: Long) {
            val map = alarmRunnables.getOrPut(extId) { ConcurrentHashMap() }
            map.remove(name)?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    val ev = JSONObject().apply {
                        put("type", "alarm")
                        put("alarm", JSONObject().put("name", name).put("scheduledTime", System.currentTimeMillis()))
                    }.toString()
                    dispatchToBackground(extId, ev)
                    if (periodMs > 0) {
                        mainHandler.postDelayed(this, periodMs)
                    }
                }
            }
            map[name] = r
            mainHandler.postDelayed(r, delayMs)
        }

        @JavascriptInterface
        fun alarmsClear(extId: String, name: String) {
            alarmRunnables[extId]?.remove(name)?.let { mainHandler.removeCallbacks(it) }
        }

        @JavascriptInterface
        fun alarmsClearAll(extId: String) {
            alarmRunnables.remove(extId)?.values?.forEach { mainHandler.removeCallbacks(it) }
        }

        @JavascriptInterface
        fun i18nGetMessage(extId: String, key: String): String {
            val ext = getInstalledExtensions(context).find { it.id == extId } ?: return key
            return readI18nMessage(File(ext.dirPath), key).ifBlank { key }
        }

        @JavascriptInterface
        fun createOffscreenDocument(extId: String, relUrl: String) {
            if (relUrl.isBlank()) return
            mainHandler.post {
                val bgWv = bgWebViews[extId] ?: return@post
                val clean = relUrl.trimStart('/')
                val iframeJs = "(function(){if(document.getElementById('__mv3_offscreen__'))return;var f=document.createElement('iframe');f.id='__mv3_offscreen__';f.src='${EXT_BASE_URL}$extId/$clean';f.style.cssText='width:1px;height:1px;border:0;';document.body.appendChild(f);})();"
                bgWv.evaluateJavascript(iframeJs, null)
            }
        }

        @JavascriptInterface
        fun clipboardWrite(text: String) {
            mainHandler.post {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("ExtClipboard", text))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun clipboardRead(): String {
            var out = ""
            val latch = java.util.concurrent.CountDownLatch(1)
            mainHandler.post {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip
                    if (clip != null && clip.itemCount > 0) {
                        out = clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
                    }
                } catch (_: Exception) {}
                latch.countDown()
            }
            try { latch.await(1, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            return out
        }
    }

    private fun parseAnyJson(raw: String): Any {
        return try {
            JSONObject("{\"v\":$raw}").get("v")
        } catch (_: Exception) {
            raw
        }
    }

    private fun evalDispatch(wv: WebView, eventJson: String, extId: String = "") {
        mainHandler.post {
            val quoted = JSONObject.quote(eventJson)
            val idArg = if (extId.isNotBlank()) ", '$extId'" else ""
            wv.evaluateJavascript("if(window.__EXT_DISPATCH_EVENT__) window.__EXT_DISPATCH_EVENT__($quoted$idArg);", null)
        }
    }

    private fun broadcastToPopups(extId: String, eventJson: String) {
        popupWebViews[extId]?.forEach { wv -> evalDispatch(wv, eventJson) }
    }

    private fun broadcastStorageChanged(extId: String, area: String, changes: JSONObject) {
        val ev = JSONObject().apply {
            put("type", "storage_changed")
            put("area", area)
            put("changes", changes)
        }.toString()
        dispatchToBackground(extId, ev)
        broadcastToPopups(extId, ev)
        for (tab in activeTabs.values) {
            evalDispatch(tab.webView, ev)
        }
    }

    fun showExtensionManagerDialog(
        activity: Activity,
        bgHost: FrameLayout,
        onRequestUpload: () -> Unit,
        onStateChanged: () -> Unit
    ) {
        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).roundToInt() }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvHeader = TextView(activity).apply {
            text = "Extensions Manager"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCloseDlg = Button(activity).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#374151"))
            setOnClickListener { dlg.dismiss() }
        }
        titleRow.addView(tvHeader)
        titleRow.addView(btnCloseDlg, LinearLayout.LayoutParams(dp(40), dp(36)))
        root.addView(titleRow)

        val actionBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val btnUpload = Button(activity).apply {
            text = "+ Upload (.zip/.js)"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setOnClickListener {
                dlg.dismiss()
                onRequestUpload()
            }
        }
        val btnEnableAll = Button(activity).apply {
            text = "Enable All"
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#16A34A"))
        }
        val btnDisableAll = Button(activity).apply {
            text = "Disable All"
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DC2626"))
        }
        actionBar.addView(btnUpload, LinearLayout.LayoutParams(0, dp(38), 1.4f))
        actionBar.addView(btnEnableAll, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(4) })
        actionBar.addView(btnDisableAll, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(4) })
        root.addView(actionBar)

        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(activity).apply {
            addView(listContainer)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380)))

        fun renderList() {
            listContainer.removeAllViews()
            val exts = getInstalledExtensions(activity)
            if (exts.isEmpty()) {
                val empty = TextView(activity).apply {
                    text = "No extensions installed.\nTap '+ Upload (.zip/.js)' to add unlimited extensions."
                    setTextColor(Color.parseColor("#9CA3AF"))
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(24), dp(12), dp(24))
                }
                listContainer.addView(empty)
                return
            }

            for (ext in exts) {
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1F2937"))
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), Color.parseColor("#374151"))
                    }
                }

                val topLine = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val cb = CheckBox(activity).apply {
                    isChecked = ext.enabled
                    setOnCheckedChangeListener { _, checked ->
                        val all = getInstalledExtensions(activity)
                        all.find { it.id == ext.id }?.enabled = checked
                        saveInstalledExtensions(activity, all)
                        syncBackgroundEngines(activity, bgHost)
                        onStateChanged()
                        renderList()
                    }
                }
                val isBgRunning = ext.enabled && ext.hasBackground && bgWebViews.containsKey(ext.id)
                val statusTag = if (isBgRunning) " • BG Running" else if (ext.enabled) " • Active" else " • Off"
                val tvInfo = TextView(activity).apply {
                    text = "${ext.name} v${ext.version} (MV${ext.manifestVersion})$statusTag\nJS: ${ext.scriptCount} | CSS: ${ext.cssCount}"
                    setTextColor(if (isBgRunning) Color.parseColor("#86EFAC") else Color.WHITE)
                    textSize = 11.5f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                topLine.addView(cb)
                topLine.addView(tvInfo)
                card.addView(topLine)

                val btnRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(6), 0, 0)
                }
                if (ext.popupPath.isNotBlank()) {
                    val bPopup = makeSmallBtn(activity, "Popup", "#2563EB") {
                        openExtensionPageModal(activity, ext, ext.popupPath, "Popup: ${ext.name}")
                    }
                    btnRow.addView(bPopup, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(4) })
                }
                if (ext.optionsPath.isNotBlank()) {
                    val bOpt = makeSmallBtn(activity, "Options", "#0284C7") {
                        openExtensionPageModal(activity, ext, ext.optionsPath, "Options: ${ext.name}")
                    }
                    btnRow.addView(bOpt, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(4) })
                }
                val bLogs = makeSmallBtn(activity, "Logs", "#4B5563") {
                    showLogsDialog(activity, ext)
                }
                val bDel = makeSmallBtn(activity, "Delete", "#DC2626") {
                    val all = getInstalledExtensions(activity)
                    all.removeAll { it.id == ext.id }
                    saveInstalledExtensions(activity, all)
                    destroyBackgroundEngine(ext.id)
                    try { File(ext.dirPath).deleteRecursively() } catch (_: Exception) {}
                    onStateChanged()
                    renderList()
                }
                btnRow.addView(bLogs, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(4) })
                btnRow.addView(bDel, LinearLayout.LayoutParams(0, dp(32), 1f))
                card.addView(btnRow)

                listContainer.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                })
            }
        }

        btnEnableAll.setOnClickListener {
            val all = getInstalledExtensions(activity)
            all.forEach { it.enabled = true }
            saveInstalledExtensions(activity, all)
            syncBackgroundEngines(activity, bgHost)
            onStateChanged()
            renderList()
        }

        btnDisableAll.setOnClickListener {
            val all = getInstalledExtensions(activity)
            all.forEach { it.enabled = false }
            saveInstalledExtensions(activity, all)
            syncBackgroundEngines(activity, bgHost)
            onStateChanged()
            renderList()
        }

        renderList()
        dlg.setContentView(root)
        dlg.window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.94f).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dlg.show()
    }

    private fun makeSmallBtn(activity: Activity, label: String, colorHex: String, onClick: () -> Unit): Button {
        return Button(activity).apply {
            text = label
            isAllCaps = false
            textSize = 10.5f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(colorHex))
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openExtensionPageModal(activity: Activity, ext: ExtensionMeta, relPath: String, title: String) {
        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).roundToInt() }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
        }
        val hdr = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(6), dp(6))
            setBackgroundColor(Color.parseColor("#1F2937"))
        }
        val tv = TextView(activity).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnX = TextView(activity).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { dlg.dismiss() }
        }
        hdr.addView(tv)
        hdr.addView(btnX)
        root.addView(hdr)

        val wv = WebView(activity).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = MainActivity.MOBILE_CHROME_UA
            addJavascriptInterface(AndroidCustomExtBridge(activity, ext.id, "popup", ""), "AndroidCustomExtBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    return interceptExtensionAssetRequest(activity, request?.url?.toString())
                        ?: super.shouldInterceptRequest(view, request)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                    if (cm != null) appendLog(ext.id, "UI:" + cm.messageLevel().name, cm.message() ?: "")
                    return true
                }
            }
        }
        popupWebViews.getOrPut(ext.id) { mutableListOf() }.add(wv)
        root.addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(460)))

        dlg.setOnDismissListener {
            popupWebViews[ext.id]?.remove(wv)
            try {
                wv.stopLoading()
                wv.destroy()
            } catch (_: Exception) {}
        }
        dlg.setContentView(root)
        dlg.window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        wv.loadUrl("${EXT_BASE_URL}${ext.id}/${relPath.trimStart('/')}")
        dlg.show()
    }

    private fun showLogsDialog(activity: Activity, ext: ExtensionMeta) {
        val logs = extLogs[ext.id]?.joinToString("\n") ?: "No logs captured yet."
        AlertDialog.Builder(activity)
            .setTitle("Logs: ${ext.name}")
            .setMessage(logs)
            .setPositiveButton("OK", null)
            .setNeutralButton("Clear") { _, _ -> extLogs[ext.id]?.clear() }
            .show()
    }

    private val CHROME_POLYFILL_JS = """

(function () {
    'use strict';
    const EXT_ID = '__EXT_ID__';
    const CTX_TYPE = '__CTX_TYPE__';
    const TAB_ID = '__TAB_ID__';
    const BASE_ORIGIN = 'https://ext-assets.local/' + EXT_ID + '/';

    if (window.__EXT_POLYFILL_INSTALLED__ === EXT_ID + ':' + CTX_TYPE) return;
    window.__EXT_POLYFILL_INSTALLED__ = EXT_ID + ':' + CTX_TYPE;

    const B = window.AndroidCustomExtBridge;
    if (!B) return;

    const onMessageListeners = [];
    const onConnectListeners = [];
    const onStorageChangedListeners = [];
    const onAlarmListeners = [];
    const activePorts = new Map();
    const pendingReplies = new Map();
    let seq = 1;

    function safeJsonParse(s, fallback) {
        try { return JSON.parse(s); } catch (e) { return fallback; }
    }

    function createPort(portId, name, sender) {
        const msgLs = [];
        const discLs = [];
        let disconnected = false;
        const port = {
            name: name || '',
            sender: sender || { id: EXT_ID },
            postMessage: function (msg) {
                if (disconnected) return;
                try {
                    B.portPostMessage(EXT_ID, CTX_TYPE, TAB_ID, portId, JSON.stringify(msg === undefined ? null : msg));
                } catch (e) {}
            },
            disconnect: function () {
                if (disconnected) return;
                disconnected = true;
                activePorts.delete(portId);
                try { B.portDisconnect(EXT_ID, CTX_TYPE, TAB_ID, portId); } catch (e) {}
            },
            onMessage: {
                addListener: function (fn) { if (typeof fn === 'function') msgLs.push(fn); },
                removeListener: function (fn) { const i = msgLs.indexOf(fn); if (i >= 0) msgLs.splice(i, 1); },
                hasListener: function (fn) { return msgLs.indexOf(fn) >= 0; }
            },
            onDisconnect: {
                addListener: function (fn) { if (typeof fn === 'function') discLs.push(fn); },
                removeListener: function (fn) { const i = discLs.indexOf(fn); if (i >= 0) discLs.splice(i, 1); },
                hasListener: function (fn) { return discLs.indexOf(fn) >= 0; }
            },
            _dispatchMessage: function (payload) {
                for (const fn of msgLs.slice()) {
                    try { fn(payload, port); } catch (e) { console.error(e); }
                }
            },
            _dispatchDisconnect: function () {
                if (disconnected) return;
                disconnected = true;
                activePorts.delete(portId);
                for (const fn of discLs.slice()) {
                    try { fn(port); } catch (e) { console.error(e); }
                }
            }
        };
        activePorts.set(portId, port);
        return port;
    }

    window.__EXT_DISPATCH_MAP__ = window.__EXT_DISPATCH_MAP__ || {};
    const __dispatchFn = function (eventJson) {
        const ev = safeJsonParse(eventJson, null);
        if (!ev || !ev.type) return;

        if (ev.type === 'runtime_message') {
            let responded = false;
            const sendResponse = function (resp) {
                if (responded) return;
                responded = true;
                if (ev.msgId) {
                    try {
                        B.sendMessageReply(EXT_ID, ev.msgId, JSON.stringify(resp === undefined ? null : resp));
                    } catch (e) {}
                }
            };
            let keepOpen = false;
            for (const fn of onMessageListeners.slice()) {
                try {
                    const ret = fn(ev.payload, ev.sender || { id: EXT_ID }, sendResponse);
                    if (ret === true) keepOpen = true;
                    if (ret && typeof ret.then === 'function') {
                        keepOpen = true;
                        ret.then(sendResponse).catch(() => sendResponse(null));
                    }
                } catch (e) { console.error(e); }
            }
            if (!keepOpen && !responded && ev.msgId) {
                sendResponse(undefined);
            }
        } else if (ev.type === 'runtime_reply') {
            const resolver = pendingReplies.get(ev.msgId);
            if (resolver) {
                pendingReplies.delete(ev.msgId);
                resolver(ev.payload);
            }
        } else if (ev.type === 'port_connect') {
            const port = createPort(ev.portId, ev.name, ev.sender);
            for (const fn of onConnectListeners.slice()) {
                try { fn(port); } catch (e) { console.error(e); }
            }
        } else if (ev.type === 'port_message') {
            const port = activePorts.get(ev.portId);
            if (port) port._dispatchMessage(ev.payload);
        } else if (ev.type === 'port_disconnect') {
            const port = activePorts.get(ev.portId);
            if (port) port._dispatchDisconnect();
        } else if (ev.type === 'storage_changed') {
            for (const fn of onStorageChangedListeners.slice()) {
                try { fn(ev.changes || {}, ev.area || 'local'); } catch (e) { console.error(e); }
            }
        } else if (ev.type === 'alarm') {
            for (const fn of onAlarmListeners.slice()) {
                try { fn(ev.alarm || { name: '' }); } catch (e) { console.error(e); }
            }
        }
    };
    window.__EXT_DISPATCH_MAP__[EXT_ID] = __dispatchFn;
    window.__EXT_DISPATCH_EVENT__ = function (eventJson, targetExtId) {
        if (targetExtId && window.__EXT_DISPATCH_MAP__[targetExtId]) {
            window.__EXT_DISPATCH_MAP__[targetExtId](eventJson);
            return;
        }
        for (const k in window.__EXT_DISPATCH_MAP__) {
            try { window.__EXT_DISPATCH_MAP__[k](eventJson); } catch (e) {}
        }
    };

    function makeStorageArea(areaName) {
        return {
            get: function (keys, cb) {
                return new Promise((resolve) => {
                    try {
                        const raw = B.storageGet(EXT_ID, areaName, keys === undefined || keys === null ? '' : JSON.stringify(keys));
                        const obj = safeJsonParse(raw, {});
                        if (typeof cb === 'function') cb(obj);
                        resolve(obj);
                    } catch (e) {
                        if (typeof cb === 'function') cb({});
                        resolve({});
                    }
                });
            },
            set: function (items, cb) {
                return new Promise((resolve) => {
                    try { B.storageSet(EXT_ID, areaName, JSON.stringify(items || {})); } catch (e) {}
                    if (typeof cb === 'function') cb();
                    resolve();
                });
            },
            remove: function (keys, cb) {
                return new Promise((resolve) => {
                    try {
                        const arr = Array.isArray(keys) ? keys : [String(keys)];
                        B.storageRemove(EXT_ID, areaName, JSON.stringify(arr));
                    } catch (e) {}
                    if (typeof cb === 'function') cb();
                    resolve();
                });
            },
            clear: function (cb) {
                return new Promise((resolve) => {
                    try { B.storageClear(EXT_ID, areaName); } catch (e) {}
                    if (typeof cb === 'function') cb();
                    resolve();
                });
            }
        };
    }

    const runtimeObj = {
        id: EXT_ID,
        lastError: null,
        getURL: function (path) {
            const clean = String(path || '').replace(/^\/+/, '');
            return BASE_ORIGIN + clean;
        },
        getManifest: function () {
            try { return safeJsonParse(B.getManifestJson(EXT_ID), { manifest_version: 3, name: EXT_ID, version: '1.0' }); } catch (e) { return {}; }
        },
        sendMessage: function (extIdOrMsg, msgOrCb, maybeCb) {
            let message = extIdOrMsg;
            let cb = msgOrCb;
            if (typeof extIdOrMsg === 'string' && arguments.length >= 2 && typeof msgOrCb !== 'function') {
                message = msgOrCb;
                cb = maybeCb;
            }
            const msgId = EXT_ID + '_' + Date.now() + '_' + (seq++);
            return new Promise((resolve) => {
                pendingReplies.set(msgId, (resp) => {
                    if (typeof cb === 'function') { try { cb(resp); } catch (e) {} }
                    resolve(resp);
                });
                setTimeout(() => {
                    if (pendingReplies.has(msgId)) {
                        pendingReplies.delete(msgId);
                        if (typeof cb === 'function') { try { cb(undefined); } catch (e) {} }
                        resolve(undefined);
                    }
                }, 15000);
                try {
                    B.runtimeSendMessage(EXT_ID, CTX_TYPE, TAB_ID, msgId, JSON.stringify(message === undefined ? null : message));
                } catch (e) {}
            });
        },
        connect: function (connectInfo) {
            const name = (connectInfo && connectInfo.name) ? String(connectInfo.name) : '';
            const portId = 'port_' + EXT_ID + '_' + Date.now() + '_' + (seq++);
            const port = createPort(portId, name, { id: EXT_ID });
            try { B.portConnect(EXT_ID, CTX_TYPE, TAB_ID, portId, name); } catch (e) {}
            return port;
        },
        onMessage: {
            addListener: function (fn) { if (typeof fn === 'function') onMessageListeners.push(fn); },
            removeListener: function (fn) { const i = onMessageListeners.indexOf(fn); if (i >= 0) onMessageListeners.splice(i, 1); },
            hasListener: function (fn) { return onMessageListeners.indexOf(fn) >= 0; }
        },
        onConnect: {
            addListener: function (fn) { if (typeof fn === 'function') onConnectListeners.push(fn); },
            removeListener: function (fn) { const i = onConnectListeners.indexOf(fn); if (i >= 0) onConnectListeners.splice(i, 1); },
            hasListener: function (fn) { return onConnectListeners.indexOf(fn) >= 0; }
        },
        onInstalled: { addListener: function (fn) { try { setTimeout(() => fn({ reason: 'install' }), 50); } catch (e) {} } },
        onStartup: { addListener: function (fn) { try { setTimeout(() => fn(), 50); } catch (e) {} } }
    };

    const tabsObj = {
        query: function (queryInfo, cb) {
            return new Promise((resolve) => {
                const raw = B.tabsQuery(JSON.stringify(queryInfo || {}));
                const list = safeJsonParse(raw, []);
                if (typeof cb === 'function') cb(list);
                resolve(list);
            });
        },
        sendMessage: function (tabId, message, cb) {
            const msgId = EXT_ID + '_tab_' + Date.now() + '_' + (seq++);
            return new Promise((resolve) => {
                pendingReplies.set(msgId, (resp) => {
                    if (typeof cb === 'function') { try { cb(resp); } catch (e) {} }
                    resolve(resp);
                });
                setTimeout(() => {
                    if (pendingReplies.has(msgId)) {
                        pendingReplies.delete(msgId);
                        if (typeof cb === 'function') { try { cb(undefined); } catch (e) {} }
                        resolve(undefined);
                    }
                }, 15000);
                try {
                    B.tabsSendMessage(EXT_ID, String(tabId), msgId, JSON.stringify(message === undefined ? null : message));
                } catch (e) {}
            });
        },
        captureVisibleTab: function (windowIdOrOpts, maybeOptsOrCb, maybeCb) {
            let cb = typeof windowIdOrOpts === 'function' ? windowIdOrOpts : (typeof maybeOptsOrCb === 'function' ? maybeOptsOrCb : maybeCb);
            return new Promise((resolve) => {
                try {
                    const dataUrl = B.captureVisibleTab(TAB_ID) || '';
                    if (typeof cb === 'function') cb(dataUrl);
                    resolve(dataUrl);
                } catch (e) {
                    if (typeof cb === 'function') cb('');
                    resolve('');
                }
            });
        },
        onUpdated: { addListener: function () {} },
        onActivated: { addListener: function () {} },
        onRemoved: { addListener: function () {} }
    };

    const scriptingObj = {
        executeScript: function (injection, cb) {
            return new Promise((resolve) => {
                try {
                    const tId = (injection && injection.target && injection.target.tabId) ? String(injection.target.tabId) : '';
                    let code = '';
                    if (injection && typeof injection.func === 'function') {
                        const argsJson = JSON.stringify(injection.args || []);
                        code = '(' + injection.func.toString() + ').apply(null, ' + argsJson + ');';
                    } else if (injection && Array.isArray(injection.files) && injection.files.length > 0) {
                        code = B.readExtensionAssetText(EXT_ID, String(injection.files[0])) || '';
                    }
                    const res = B.scriptingExecuteScript(EXT_ID, tId, code);
                    const arr = [{ result: safeJsonParse(res, res) }];
                    if (typeof cb === 'function') cb(arr);
                    resolve(arr);
                } catch (e) {
                    if (typeof cb === 'function') cb([]);
                    resolve([]);
                }
            });
        },
        insertCSS: function (injection, cb) {
            return new Promise((resolve) => {
                try {
                    const tId = (injection && injection.target && injection.target.tabId) ? String(injection.target.tabId) : '';
                    let css = (injection && injection.css) ? String(injection.css) : '';
                    if (!css && injection && Array.isArray(injection.files) && injection.files.length > 0) {
                        css = B.readExtensionAssetText(EXT_ID, String(injection.files[0])) || '';
                    }
                    B.scriptingInsertCSS(EXT_ID, tId, css);
                } catch (e) {}
                if (typeof cb === 'function') cb();
                resolve();
            });
        }
    };

    const alarmsObj = {
        create: function (nameOrInfo, maybeInfo) {
            let name = typeof nameOrInfo === 'string' ? nameOrInfo : '';
            let info = typeof nameOrInfo === 'object' ? nameOrInfo : (maybeInfo || {});
            const delayMs = Math.max(1000, Math.round(((info.delayInMinutes || info.periodInMinutes || 0.05) * 60000)));
            const periodMs = info.periodInMinutes ? Math.max(1000, Math.round(info.periodInMinutes * 60000)) : 0;
            try { B.alarmsCreate(EXT_ID, name, delayMs, periodMs); } catch (e) {}
        },
        clear: function (name, cb) {
            try { B.alarmsClear(EXT_ID, String(name || '')); } catch (e) {}
            if (typeof cb === 'function') cb(true);
            return Promise.resolve(true);
        },
        clearAll: function (cb) {
            try { B.alarmsClearAll(EXT_ID); } catch (e) {}
            if (typeof cb === 'function') cb(true);
            return Promise.resolve(true);
        },
        onAlarm: {
            addListener: function (fn) { if (typeof fn === 'function') onAlarmListeners.push(fn); },
            removeListener: function (fn) { const i = onAlarmListeners.indexOf(fn); if (i >= 0) onAlarmListeners.splice(i, 1); }
        }
    };

    const i18nObj = {
        getMessage: function (key) {
            try { return B.i18nGetMessage(EXT_ID, String(key || '')) || String(key || ''); } catch (e) { return String(key || ''); }
        },
        getUILanguage: function () { return navigator.language || 'en'; }
    };

    const actionObj = {
        setBadgeText: function () {},
        setBadgeBackgroundColor: function () {},
        setIcon: function () {},
        onClicked: { addListener: function () {} }
    };

    const chromePolyfill = {
        runtime: runtimeObj,
        storage: {
            local: makeStorageArea('local'),
            sync: makeStorageArea('sync'),
            session: makeStorageArea('session'),
            onChanged: {
                addListener: function (fn) { if (typeof fn === 'function') onStorageChangedListeners.push(fn); },
                removeListener: function (fn) { const i = onStorageChangedListeners.indexOf(fn); if (i >= 0) onStorageChangedListeners.splice(i, 1); }
            }
        },
        tabs: tabsObj,
        scripting: scriptingObj,
        alarms: alarmsObj,
        i18n: i18nObj,
        action: actionObj,
        browserAction: actionObj,
        offscreen: {
            createDocument: function (opts) {
                try { B.createOffscreenDocument(EXT_ID, String((opts && opts.url) || '')); } catch (e) {}
                return Promise.resolve();
            },
            hasDocument: function () { return Promise.resolve(true); },
            closeDocument: function () { return Promise.resolve(); }
        },
        clipboard: {
            writeText: function (txt) {
                try { B.clipboardWrite(String(txt || '')); } catch (e) {}
                return Promise.resolve();
            },
            readText: function () {
                try { return Promise.resolve(B.clipboardRead() || ''); } catch (e) { return Promise.resolve(''); }
            }
        }
    };

    chromePolyfill.webRequest = {
        onBeforeRequest: { addListener: function () {}, removeListener: function () {} },
        onBeforeSendHeaders: { addListener: function () {}, removeListener: function () {} },
        onHeadersReceived: { addListener: function () {}, removeListener: function () {} },
        onCompleted: { addListener: function () {}, removeListener: function () {} }
    };
    chromePolyfill.declarativeNetRequest = {
        updateDynamicRules: function () { return Promise.resolve(); },
        getDynamicRules: function () { return Promise.resolve([]); },
        updateEnabledRulesets: function () { return Promise.resolve(); }
    };
    chromePolyfill.contextMenus = {
        create: function () {},
        removeAll: function (cb) { if (typeof cb === 'function') cb(); },
        onClicked: { addListener: function () {} }
    };
    chromePolyfill.notifications = {
        create: function (id, opts, cb) { if (typeof cb === 'function') cb(id || 'n1'); },
        clear: function (id, cb) { if (typeof cb === 'function') cb(true); }
    };
    chromePolyfill.permissions = {
        contains: function (p, cb) { if (typeof cb === 'function') cb(true); return Promise.resolve(true); },
        request: function (p, cb) { if (typeof cb === 'function') cb(true); return Promise.resolve(true); }
    };
    window.chrome = Object.assign(window.chrome || {}, chromePolyfill);
    window.browser = window.chrome;
    try {
        if (CTX_TYPE === 'bg') {
            window.clients = {
                matchAll: function () { return Promise.resolve([]); },
                claim: function () { return Promise.resolve(); }
            };
            window.skipWaiting = function () { return Promise.resolve(); };
        }
    } catch (e) {}

    if (CTX_TYPE === 'bg' || CTX_TYPE === 'popup') {
        const origFetch = window.fetch ? window.fetch.bind(window) : null;
        window.fetch = function (input, init) {
            const url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
            if (url.startsWith(BASE_ORIGIN)) {
                const rel = url.slice(BASE_ORIGIN.length);
                const b64 = B.readExtensionAssetBase64(EXT_ID, rel);
                if (b64) {
                    const bin = atob(b64);
                    const arr = new Uint8Array(bin.length);
                    for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                    const mime = rel.endsWith('.wasm') ? 'application/wasm' : (rel.endsWith('.json') ? 'application/json' : 'application/octet-stream');
                    return Promise.resolve(new Response(arr.buffer, { status: 200, headers: { 'Content-Type': mime } }));
                }
            }
            if (url.startsWith('http://') || url.startsWith('https://')) {
                return new Promise((resolve, reject) => {
                    try {
                        const method = (init && init.method) ? String(init.method).toUpperCase() : 'GET';
                        const headersObj = {};
                        if (init && init.headers) {
                            if (init.headers instanceof Headers) {
                                init.headers.forEach((v, k) => { headersObj[k] = v; });
                            } else if (typeof init.headers === 'object') {
                                Object.assign(headersObj, init.headers);
                            }
                        }
                        const bodyStr = (init && init.body !== undefined && init.body !== null) ? String(init.body) : '';
                        const raw = B.nativeHttpRequest(url, method, JSON.stringify(headersObj), bodyStr);
                        const parsed = safeJsonParse(raw, null);
                        if (!parsed || !parsed.ok) {
                            reject(new Error((parsed && parsed.error) || 'Native fetch error'));
                            return;
                        }
                        const respBytes = parsed.bodyBase64 ? Uint8Array.from(atob(parsed.bodyBase64), c => c.charCodeAt(0)) : new Uint8Array(0);
                        resolve(new Response(respBytes, {
                            status: parsed.status || 200,
                            headers: parsed.headers || {}
                        }));
                    } catch (e) {
                        if (origFetch) origFetch(input, init).then(resolve, reject);
                        else reject(e);
                    }
                });
            }
            return origFetch ? origFetch(input, init) : Promise.reject(new Error('Unsupported fetch'));
        };

        const OrigXHR = window.XMLHttpRequest;
        window.XMLHttpRequest = function () {
            const xhr = new OrigXHR();
            let _method = 'GET', _url = '', _headers = {};
            const origOpen = xhr.open.bind(xhr);
            const origSetHeader = xhr.setRequestHeader.bind(xhr);
            const origSend = xhr.send.bind(xhr);
            xhr.open = function (m, u, a) {
                _method = String(m || 'GET').toUpperCase();
                _url = String(u || '');
                return origOpen(m, u, a !== false);
            };
            xhr.setRequestHeader = function (k, v) {
                _headers[k] = v;
                try { origSetHeader(k, v); } catch (e) {}
            };
            xhr.send = function (body) {
                if ((_url.startsWith('http://') || _url.startsWith('https://')) && !_url.startsWith(BASE_ORIGIN)) {
                    setTimeout(() => {
                        try {
                            const raw = B.nativeHttpRequest(_url, _method, JSON.stringify(_headers), body ? String(body) : '');
                            const parsed = safeJsonParse(raw, null);
                            if (parsed && parsed.ok) {
                                const text = parsed.bodyBase64 ? decodeURIComponent(escape(atob(parsed.bodyBase64))) : '';
                                Object.defineProperty(xhr, 'readyState', { configurable: true, value: 4 });
                                Object.defineProperty(xhr, 'status', { configurable: true, value: parsed.status || 200 });
                                Object.defineProperty(xhr, 'responseText', { configurable: true, value: text });
                                Object.defineProperty(xhr, 'response', { configurable: true, value: text });
                                if (typeof xhr.onreadystatechange === 'function') xhr.onreadystatechange();
                                if (typeof xhr.onload === 'function') xhr.onload();
                                xhr.dispatchEvent(new Event('load'));
                            } else {
                                if (typeof xhr.onerror === 'function') xhr.onerror(new Error('XHR error'));
                            }
                        } catch (e) {
                            if (typeof xhr.onerror === 'function') xhr.onerror(e);
                        }
                    }, 0);
                    return;
                }
                return origSend(body);
            };
            return xhr;
        };

        if (window.WebAssembly) {
            window.WebAssembly.instantiateStreaming = async function (source, importObject) {
                const resp = await source;
                const buf = await resp.arrayBuffer();
                return window.WebAssembly.instantiate(buf, importObject);
            };
        }

        window.importScripts = function () {
            for (let i = 0; i < arguments.length; i++) {
                const p = String(arguments[i] || '').replace(/^\/+/, '');
                const code = B.readExtensionAssetText(EXT_ID, p);
                if (code) {
                    (0, eval)(code);
                }
            }
        };
    }
})();

    """.trimIndent()
}