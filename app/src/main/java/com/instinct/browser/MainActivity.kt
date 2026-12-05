package com.instinct.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** Frame that can swallow touches so a view is look-only (the agent's browser). Direct dispatch by the agent still works. */
private class ObserverFrame(ctx: android.content.Context) : android.widget.FrameLayout(ctx) {
    @Volatile var observerOnly = true
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent?) = observerOnly || super.onInterceptTouchEvent(ev)
}

private data class ChatMessage(val role: String, val content: String)

class MainActivity : Activity() {
    companion object {
        const val REQ_STORAGE = 4711

        @Volatile var instance: MainActivity? = null
    }
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var runToken = 0
    private var runThread: Thread? = null
    private var runner: AgentRunner? = null
    private var chromeTask = false
    private val python by lazy { PythonRunner(this) }
    private val schedules by lazy { ScheduleStore(prefs.getString("schedules", "") ?: "") { prefs.edit().putString("schedules", it).apply() } }

    /** Sets one alarm for the next scheduled task (and keeps the process alive while any are pending). */
    private fun armSchedules() {
        val am = getSystemService(android.app.AlarmManager::class.java)
        val pi = android.app.PendingIntent.getBroadcast(this, 3, android.content.Intent(this, ScheduleReceiver::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        val next = schedules.all().firstOrNull()
        if (next != null) { am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, maxOf(next.atMs, System.currentTimeMillis() + 2000), pi); if (!busy && manager.active().isEmpty()) try { AgentService.start(this, "مهام مجدولة منتظرة", idle = true) } catch (_: Exception) { } }
        else maybeStopService()
    }

    /** Starts every scheduled task whose time has come. */
    fun runDue() {
        val due = schedules.due(System.currentTimeMillis())
        for (d in due) {
            schedules.remove(d.id)
            val sid = if (sessions.containsKey(d.session)) d.session else currentSession
            val keep = currentSession; currentSession = sid
            val msg = spawnAgent("⏰ " + d.title, d.mode, d.task, 15)
            currentSession = keep
            sessions[sid]?.add(ChatMessage("assistant", "⏰ بدأت المهمة المجدولة \"${d.title}\": $msg")); saveSessions()
        }
        armSchedules()
        if (screen == "chat") showScreen("chat")
    }
    private var wsCache: Workspace? = null

    /**
     * The agent's folder. On his Android 10 J6 this is /sdcard/Download/AI agent (visible in a file
     * manager and in the Downloads app); see StorageRoot for the fallbacks on newer Android.
     */
    private val workspace: Workspace
        get() = wsCache ?: run {
            val dir = StorageRoot.pick(this)
            StorageRoot.ensureFolders(dir)
            StorageRoot.migrate(this, dir)
            Workspace(dir).also { wsCache = it }
        }

    private fun refreshWorkspace() {
        wsCache = null
        try { browser.workspace = workspace } catch (_: Exception) { }
    }
    private val credProvider = object : CredentialProvider {
        override fun names(): List<String> = (prefs.getString("cred_names", "") ?: "").split(",").filter { it.isNotBlank() }
        override fun get(name: String): Credential? {
            if (name !in names()) return null
            val secret = try { secrets.load("cred_$name") } catch (_: Exception) { "" }
            if (secret.isBlank()) return null
            return Credential(name, secret, prefs.getString("cred_scheme_$name", "Bearer") ?: "Bearer", prefs.getString("cred_host_$name", "") ?: "")
        }
    }
    private fun mcpServers(): List<Triple<String, String, String>> =
        (prefs.getString("mcp_names", "") ?: "").split(",").filter { it.isNotBlank() }.mapNotNull { n ->
            val u = prefs.getString("mcp_url_$n", "") ?: ""
            if (u.isBlank()) null else Triple(n, u, mcpToken(n))
        }

    /** A server's credential: the OAuth token when it was signed in, otherwise a pasted token. */
    private fun mcpToken(name: String): String =
        McpOAuth.accessToken(secrets, name).ifBlank { try { secrets.load("mcp_$name") } catch (_: Exception) { "" } }
    private fun registerMcp(registry: ToolRegistry, who: String): String =
        try { McpTools.register(registry, mcpServers()) { confirmBlocking("$who: $it") } } catch (_: Exception) { "" }
    private fun confirmBlocking(text: String): Boolean = askHumanBlocking("طلب بيغيّر حاجة بره:\n$text\nتوافق؟", true)?.startsWith("yes") == true
    private val manager = AgentManager(maxConcurrent = 3, maxBrowser = 1)
    private val lease = BrowserLease()
    private var canvasOpen = false
    private var canvasShown = false
    private var selectedAgent = 0
    private var savedComposer = ""
    private lateinit var tabStrip: LinearLayout
    private lateinit var canvasBtn: TextView
    private var agentLogView: TextView? = null
    private var agentInfoView: TextView? = null
    private var tabSig = ""
    private var thinkingSince = 0L
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var userView: WebView
    private lateinit var userHost: android.widget.FrameLayout
    private lateinit var userBrowser: BrowserController
    private val prefs by lazy { getSharedPreferences("instinct", MODE_PRIVATE) }
    private val secrets by lazy { SecretStore(prefs) }
    private val memory by lazy { MemoryStore(this) }
    private val sessions = linkedMapOf<String, MutableList<ChatMessage>>()
    private var currentSession = "chat-1"
    private var screen = "chat"
    private var apiKey = ""
    private var busy = false
    @Volatile private var stopRequested = false
    private var lastStatus = ""

    private lateinit var root: LinearLayout
    private lateinit var browserView: WebView
    private lateinit var browserHost: ObserverFrame
    private lateinit var browser: BrowserController
    private lateinit var endpointInput: EditText
    private lateinit var modelInput: AutoCompleteTextView
    private lateinit var providerStatus: TextView
    private lateinit var keyInput: EditText
    private lateinit var stepsInput: EditText
    private lateinit var addressInput: EditText
    private lateinit var composer: EditText
    private lateinit var sendButton: TextView
    private lateinit var messagesColumn: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var statusLabel: TextView

    private val bg = Color.rgb(15, 17, 23)
    private val panel = Color.rgb(25, 28, 37)
    private val panel2 = Color.rgb(34, 38, 49)
    private val accent = Color.rgb(151, 116, 255)
    private val white = Color.rgb(241, 242, 247)
    private val muted = Color.rgb(151, 157, 172)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(filesDir)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        apiKey = try { secrets.load("api_key") } catch (_: Exception) { "" }
        loadSessions()
        if (sessions.isEmpty()) sessions["chat-1"] = mutableListOf()
        currentSession = sessions.keys.last()
        // The agent's browser (background, look-only) and the user's own browser are separate WebViews.
        browserHost = ObserverFrame(this)
        browserView = WebView(this)
        browserHost.addView(browserView, ViewGroup.LayoutParams(-1, -1))
        browser = newController(browserView)
        browser.workspace = workspace
        browser.onDownload = { name, path, bytes -> announceFile("⬇️ نزّل", name, path, bytes) }
        userHost = android.widget.FrameLayout(this)
        userView = WebView(this)
        userHost.addView(userView, ViewGroup.LayoutParams(-1, -1))
        userBrowser = BrowserController(userView, null) { popup, opened ->
            runOnUiThread { if (opened) { popup.setBackgroundColor(Color.WHITE); userHost.addView(popup, ViewGroup.LayoutParams(-1, -1)) } else userHost.removeView(popup) }
        }
        AgentService.stopHook = { runOnUiThread { manager.stopAll(); stopRun("تم إيقاف المهمة.") } }
        showScreen("chat")
        ticker.postDelayed({ uiTick() }, 1000)
        instance = this
        askStoragePermission()
        handleOAuthRedirect(intent)
        runDue()
    }

    override fun onResume() { super.onResume(); runDue() }

    private fun newController(view: WebView) = BrowserController(view, { crashedUrl -> recoverBrowserRenderer(crashedUrl) }) { popup, opened ->
        runOnUiThread {
            if (opened) {
                popup.setBackgroundColor(Color.WHITE)
                browserHost.addView(popup, ViewGroup.LayoutParams(-1, -1))
            } else {
                browserHost.removeView(popup)
            }
        }
    }

    private fun recoverBrowserRenderer(url: String) {
        runOnUiThread {
            val old = browserView
            browserHost.removeView(old)
            try { old.destroy() } catch (_: Exception) { }
            val fresh = WebView(this)
            browserView = fresh
            fresh.setBackgroundColor(Color.WHITE)
            browserHost.addView(fresh, 0, ViewGroup.LayoutParams(-1, -1))
            browser = newController(fresh)
            browser.workspace = workspace
            if (::addressInput.isInitialized) addressInput.setText(url)
            Toast.makeText(this, "محرك المتصفح اتعطل وتمت إعادة تشغيله. جرّب إعادة تحميل الصفحة.", Toast.LENGTH_LONG).show()
        }
    }

    private fun attachBrowserHost(lp: LinearLayout.LayoutParams, observer: Boolean = true, label: Boolean = true) {
        (browserHost.parent as? ViewGroup)?.removeView(browserHost)
        browserHost.observerOnly = observer
        browserView.setBackgroundColor(Color.WHITE)
        if (observer && label) {
            val lbl = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            lbl.addView(text("🤖 متصفح الوكيل (للمشاهدة فقط)", 11f, accent, true).apply { setPadding(0, dp(4), 0, dp(2)) }, LinearLayout.LayoutParams(0, -2, 1f))
            lbl.addView(pillButton("⛶ ملء الشاشة") { showScreen("watch") }.apply { textSize = 10f; setPadding(dp(8), dp(3), dp(8), dp(3)) })
            lbl.addView(pillButton("افتح في أدواتي ↗") { openAgentPageInTools() }.apply { textSize = 10f; setPadding(dp(8), dp(3), dp(8), dp(3)) })
            root.addView(lbl)
        }
        root.addView(browserHost, lp)
    }

    /** Opens the page the agent is on in the user's own browser (cookies are shared, so logged-in pages open logged in). */
    private fun openAgentPageInTools() {
        val url = browser.currentUrl()
        if (url.isBlank()) { Toast.makeText(this, "الوكيل لسه مفتحش صفحة", Toast.LENGTH_SHORT).show(); return }
        userBrowser.navigate(url)
        if (::addressInput.isInitialized) try { addressInput.setText(url) } catch (_: Exception) { }
        showScreen("tools")
    }

    private fun attachUserHost(lp: LinearLayout.LayoutParams) {
        (userHost.parent as? ViewGroup)?.removeView(userHost)
        userView.setBackgroundColor(Color.WHITE)
        root.addView(userHost, lp)
    }

    private fun loadSessions() {
        val raw = prefs.getString("sessions", null) ?: return
        try {
            val all = JSONObject(raw)
            val keys = all.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val array = all.optJSONArray(id) ?: continue
                val list = mutableListOf<ChatMessage>()
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    list.add(ChatMessage(item.optString("role"), item.optString("content")))
                }
                sessions[id] = list
            }
        } catch (_: Exception) { sessions.clear() }
    }

    private fun saveSessions() {
        val all = JSONObject()
        sessions.forEach { (id, list) ->
            val array = JSONArray()
            list.forEach { array.put(JSONObject().put("role", it.role).put("content", it.content)) }
            all.put(id, array)
        }
        prefs.edit().putString("sessions", all.toString()).apply()
    }

    private fun fillTabs() {
        val jobs = manager.list()
        val sig = jobs.joinToString("|") { "${it.id}${it.status}" } + selectedAgent + screen
        if (sig == tabSig) return
        tabSig = sig
        tabStrip.removeAllViews()
        if (jobs.isEmpty()) return
        tabStrip.addView(pillButton(if (screen == "chat") "💬 الشات ✓" else "💬 الشات") { selectedAgent = 0; showScreen("chat") }.apply { textSize = 11f })
        jobs.takeLast(8).forEach { j ->
            val icon = when (j.status) { "running" -> "⏳"; "done" -> "✅"; "stopped" -> "⏹"; else -> "⚠️" }
            tabStrip.addView(pillButton("$icon #${j.id} ${j.title.take(12)}") { selectedAgent = j.id; showScreen("agent") }.apply { textSize = 11f })
        }
    }

    private fun buildAgentTab() {
        val j = manager.get(selectedAgent)
        root.addView(buildHeader("وكيل #$selectedAgent", j?.title))
        tabStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabStrip) })
        tabSig = ""; fillTabs()
        if (j == null) { root.addView(text("الوكيل ده مش موجود.", 13f, muted, false)); return }
        agentInfoView = text("", 12f, muted, false)
        root.addView(agentInfoView)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(pillButton("⏹ إيقاف") { manager.stop(j.id) }.apply { textSize = 11f })
        if (j.mode == "browser") row.addView(pillButton(if (canvasOpen) "🖥 إغلاق اللوحة" else "🖥 اللوحة") { canvasOpen = !canvasOpen; showScreen("agent") }.apply { textSize = 11f })
        if (j.mode == "browser") row.addView(pillButton("⛶ ملء الشاشة") { showScreen("watch") }.apply { textSize = 11f })
        root.addView(row)
        if (canvasOpen && j.mode == "browser" && lease.owner == "job${j.id}") {
            canvasShown = true
            attachBrowserHost(LinearLayout.LayoutParams(-1, dp(240)).apply { topMargin = dp(6) })
        }
        agentLogView = text("", 12f, white, false).apply { setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(panel, 14); setTextIsSelectable(true) }
        root.addView(ScrollView(this).apply { addView(agentLogView) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
        val cmd = EditText(this).apply { hint = "أمر أو رسالة لهذا الوكيل"; setTextColor(white); setHintTextColor(muted); textSize = 13f; setSingleLine(true); background = rounded(panel2, 12); setPadding(dp(10), 0, dp(10), 0) }
        val send = pillButton("إرسال") {
            val t = cmd.text.toString().trim()
            if (t.isNotEmpty() && j.running) { j.inbox.add(t); j.log("📨 منك: ${t.take(150)}"); cmd.setText("") }
        }
        val cr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cr.addView(cmd, LinearLayout.LayoutParams(0, dp(42), 1f)); cr.addView(send)
        root.addView(cr)
        refreshAgentTab()
    }

    private fun refreshAgentTab() {
        val j = manager.get(selectedAgent) ?: return
        agentInfoView?.text = manager.describe(j)
        val t = j.logText() + if (!j.running && j.result.isNotBlank()) "\n\nالنتيجة:\n${j.result}" else ""
        agentLogView?.let { if (it.text.toString() != t) it.text = t }
    }

    /** One UI tick per second: status text, tab strip, canvas button, agent log. */
    /**
     * On Android 10 the app needs the storage permission to own a visible folder under Download.
     * Newer Android ignores the legacy switch and needs nothing here.
     */
    private fun askStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT > 29) return
        val need = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!need) { if (!StorageRoot.isShared(workspace.root)) refreshWorkspace(); return }
        try {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.READ_EXTERNAL_STORAGE), REQ_STORAGE)
        } catch (_: Exception) { }
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        handleOAuthRedirect(intent)
    }

    /** The browser sends the sign-in back here through instinct://oauth. */
    private fun handleOAuthRedirect(intent: android.content.Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != McpOAuth.SCHEME || uri.host != McpOAuth.HOST) return
        val line = try { McpOAuth.complete(this, prefs, secrets, uri) } catch (e: Exception) { "Sign-in failed: ${e.message?.take(140)}" }
        runOnUiThread {
            val list = sessions[currentSession]
            appendMessage(line)
            Toast.makeText(this, line, Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_STORAGE) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        refreshWorkspace()
        val where = try { workspace.root.absolutePath } catch (_: Exception) { "?" }
        Toast.makeText(this, if (granted) "مجلد الوكيل: $where" else "من غير إذن التخزين هيفضل شغال في مجلد جوه التطبيق: $where", Toast.LENGTH_LONG).show()
    }

    private fun uiTick() {
        try {
            if (screen == "chat" && ::statusLabel.isInitialized) {
                if (busy) {
                    val secs = (android.os.SystemClock.uptimeMillis() - thinkingSince) / 1000
                    statusLabel.text = (if (lastStatus.isBlank()) "بيفكر" else lastStatus) + " • ${secs}ث"
                } else {
                    val n = manager.active().size
                    statusLabel.text = if (n > 0) "$n وكيل شغال في الخلفية • اضغط تشوفهم" else "متصل وجاهز"
                    statusLabel.setOnClickListener(if (n > 0) { _ ->
                        val j = manager.active().lastOrNull() ?: manager.list().lastOrNull()
                        if (j != null) { selectedAgent = j.id; showScreen("agent") }
                    } else null)
                }
                if (::canvasBtn.isInitialized) canvasBtn.visibility = if (lease.owner != null) View.VISIBLE else View.GONE
                if (::tabStrip.isInitialized) fillTabs()
                if (canvasShown != (canvasOpen && lease.owner != null)) showScreen("chat")
            } else if (screen == "agent") {
                if (::tabStrip.isInitialized) fillTabs()
                refreshAgentTab()
            }
        } catch (_: Exception) { }
        ticker.postDelayed({ uiTick() }, 1000)
    }

    private fun showScreen(target: String) {
        if (::composer.isInitialized && screen == "chat") try { savedComposer = composer.text.toString() } catch (_: Exception) { }
        agentLogView = null; agentInfoView = null; canvasShown = false
        screen = target
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(if (target == "tools") dp(5) else dp(16), if (target == "tools") dp(3) else dp(10), if (target == "tools") dp(5) else dp(16), if (target == "tools") dp(3) else dp(8))
        }
        setContentView(root)
        when (target) {
            "chat" -> buildChat()
            "history" -> buildHistory()
            "tools" -> buildTools()
            "files" -> buildFiles()
            "file" -> buildFileView()
            "edit" -> buildFileEdit()
            "settings" -> buildSettings()
            "takeover" -> buildTakeover()
            "agent" -> buildAgentTab()
            "watch" -> buildWatch()
        }
        if (target == "chat" && ::composer.isInitialized && savedComposer.isNotEmpty()) { composer.setText(savedComposer); composer.setSelection(composer.text.length) }
        if (target != "takeover") root.addView(bottomNav())
    }

    private fun buildHeader(title: String, subtitle: String? = null): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(14))
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        val heading = text(title, 22f, white, true)
        heading.setOnLongClickListener {
            val log = DebugLog.tail(12000).ifBlank { "(السجل فاضي)" }
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("agent.log", log))
            android.widget.Toast.makeText(this, "تم نسخ سجل الوكيل (${log.length} حرف). الصقه في الشات.", android.widget.Toast.LENGTH_LONG).show(); true }
        row.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val action = pillButton(if (screen == "chat") "＋" else "⋯") {
            if (screen == "chat") newChat() else showScreen("chat")
        }
        row.addView(action)
        box.addView(row)
        if (subtitle != null) box.addView(text(subtitle, 12f, muted, false))
        return box
    }

    private fun buildChat() {
        root.addView(buildHeader("AI agent", "مساعدك الذكي • المتصفح أداة من أدواته"))
        statusLabel = text(if (busy) "بيفكر..." else "متصل وجاهز", 11f, muted, false)
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusRow.addView(statusLabel, LinearLayout.LayoutParams(0, -2, 1f))
        canvasBtn = pillButton(if (canvasOpen) "🖥 إغلاق اللوحة" else "🖥 اللوحة") { canvasOpen = !canvasOpen; showScreen("chat") }.apply {
            textSize = 11f; setPadding(dp(10), dp(4), dp(10), dp(4)); visibility = if (lease.owner != null) View.VISIBLE else View.GONE }
        statusRow.addView(canvasBtn)
        root.addView(statusRow)
        tabStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabStrip) })
        tabSig = ""; fillTabs()
        chatScroll = ScrollView(this).apply { isFillViewport = true }
        messagesColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14), 0, dp(14))
        }
        chatScroll.addView(messagesColumn)
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        renderMessages()
        if (canvasOpen && lease.owner != null) {
            canvasShown = true
            attachBrowserHost(LinearLayout.LayoutParams(-1, dp(300)).apply { topMargin = dp(6); bottomMargin = dp(6) })
        }

        val composerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(panel, 22)
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        composer = EditText(this).apply {
            hint = "اكتب رسالتك إلى AI agent..."
            setHintTextColor(muted)
            setTextColor(white)
            textSize = 15f
            minLines = 1
            maxLines = 5
            gravity = Gravity.TOP
            background = null
            setPadding(dp(6), dp(7), dp(6), dp(7))
        }
        composerCard.addView(composer, LinearLayout.LayoutParams(-1, -2))
        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        val tool = text("أدوات  ·  المتصفح", 11f, muted, true).apply {
            setPadding(dp(8), dp(8), 0, dp(8))
            setOnClickListener { showScreen("tools") }
        }
        actions.addView(tool, LinearLayout.LayoutParams(0, -2, 1f))
        if (prefs.getBoolean("chrome_mode", false)) {
            val chip = text(if (chromeTask) "Chrome لهذه المهمة ✓" else "Chrome: لا", 11f, if (chromeTask) accent else muted, true).apply {
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    if (ChromeAccessibilityService.instance == null) {
                        Toast.makeText(this@MainActivity, "فعّل خدمة AI agent من إعدادات إمكانية الوصول الأول", Toast.LENGTH_LONG).show()
                        startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } else { chromeTask = !chromeTask; text = if (chromeTask) "Chrome لهذه المهمة ✓" else "Chrome: لا"; setTextColor(if (chromeTask) accent else muted) }
                }
            }
            actions.addView(chip, LinearLayout.LayoutParams(-2, -2))
        }
        sendButton = text(if (busy) "■" else "↑", 22f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = rounded(accent, 16)
            setOnClickListener { sendMessage() }
        }
        actions.addView(sendButton, LinearLayout.LayoutParams(dp(42), dp(42)))
        composerCard.addView(actions)
        root.addView(composerCard)
    }

    private fun renderMessages() {
        messagesColumn.removeAllViews()
        val list = sessions[currentSession] ?: mutableListOf()
        if (list.isEmpty()) {
            val welcome = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(34), dp(12), dp(24))
            }
            welcome.addView(text("أهلاً، أنا AI agent", 23f, white, true).apply { gravity = Gravity.CENTER })
            welcome.addView(text("اسألني أي حاجة، ولو احتجت أبحث على الويب هستخدم المتصفح كأداة.", 13f, muted, false).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(12), dp(8), 0)
            })
            messagesColumn.addView(welcome)
            val suggestions = listOf("ابحث عن آخر أخبار الذكاء الاصطناعي", "اشرح لي فكرة معقدة ببساطة", "افتح example.com واقرأ محتواه")
            suggestions.forEach { suggestion ->
                val chip = text(suggestion, 12f, white, false).apply {
                    background = rounded(panel, 16)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    setOnClickListener { composer.setText(suggestion); composer.setSelection(composer.text.length) }
                }
                val lp = LinearLayout.LayoutParams(-1, -2)
                lp.setMargins(0, dp(5), 0, dp(5))
                messagesColumn.addView(chip, lp)
            }
        } else {
            list.forEachIndexed { messageIndex, message ->
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = if (message.role == "user") Gravity.END else Gravity.START
                    setPadding(0, dp(4), 0, dp(7))
                }
                val bubble = TextView(this).apply {
                    text = message.content
                    textSize = 14f
                    setTextColor(white)
                    setLineSpacing(dp(3).toFloat(), 1f)
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    background = rounded(if (message.role == "user") Color.rgb(76, 61, 119) else panel, 18)
                    // Long-press to select a word or a range, then the system copy menu (was missing before).
                    setTextIsSelectable(true)
                }
                val params = LinearLayout.LayoutParams(-2, -2)
                params.width = (resources.displayMetrics.widthPixels * 0.82f).toInt()
                item.addView(bubble, params)
                val miniActions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = if (message.role == "user") Gravity.END else Gravity.START
                    setPadding(dp(4), dp(2), dp(4), 0)
                }
                miniActions.addView(miniAction("⧉", "نسخ") {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("AI agent message", message.content))
                    Toast.makeText(this, "اتنسخ الكلام", Toast.LENGTH_SHORT).show()
                })
                if (message.role == "user") {
                    miniActions.addView(miniAction("✎", "تعديل") {
                        composer.setText(message.content)
                        composer.setSelection(composer.text.length)
                        val current = sessions[currentSession] ?: return@miniAction
                        while (current.size > messageIndex) current.removeAt(current.lastIndex)
                        saveSessions()
                        renderMessages()
                        composer.requestFocus()
                    })
                } else if (message.content != "جاري التفكير..." && !message.content.startsWith("حصلت مشكلة:")) {
                    miniActions.addView(miniAction("↻", "إعادة") {
                        val current = sessions[currentSession] ?: return@miniAction
                        var userIndex = messageIndex - 1
                        while (userIndex >= 0 && current[userIndex].role != "user") userIndex--
                        if (userIndex >= 0) {
                            val previousPrompt = current[userIndex].content
                            while (current.size > userIndex) current.removeAt(current.lastIndex)
                            saveSessions()
                            composer.setText(previousPrompt)
                            composer.setSelection(composer.text.length)
                            sendMessage()
                        }
                    })
                }
                item.addView(miniActions, LinearLayout.LayoutParams(-2, -2))
                messagesColumn.addView(item)
            }
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun miniAction(symbol: String, description: String, action: () -> Unit): TextView =
        text(symbol, 17f, muted, true).apply {
            contentDescription = description
            gravity = Gravity.CENTER
            background = rounded(panel2, 9)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            setOnClickListener { action() }
            val lp = LinearLayout.LayoutParams(-2, dp(30))
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            layoutParams = lp
        }

    /** Stops the run right now: cancels the network call, wakes any dialog wait, frees the UI immediately. */
    private fun maybeStopService() { if (!busy && manager.active().isEmpty()) try { if (schedules.all().isNotEmpty()) AgentService.start(this, "مهام مجدولة منتظرة", idle = true) else AgentService.stop(this) } catch (_: Exception) { } }

    private fun stopRun(message: String) {
        if (!busy) return
        runToken++
        stopRequested = true
        AgentService.stopRequested = true
        try { runner?.cancel() } catch (_: Exception) { }
        humanLatch?.countDown(); takeoverLatch?.countDown()
        try { runThread?.interrupt() } catch (_: Exception) { }
        maybeStopService()
        chromeTask = false
        lease.release("chat")
        ChromeAccessibilityService.instance?.resetTask()
        val current = sessions[currentSession]
        if (current != null && current.isNotEmpty() && current.last().content == "جاري التفكير...") { current.removeAt(current.lastIndex); current.add(ChatMessage("assistant", message)) }
        busy = false
        maybeStopService()
        saveSessions()
        showScreen(if (screen == "takeover") "chat" else screen)
    }

    private fun sendMessage() {
        if (busy) { stopRun("تم إيقاف المهمة."); return }
        val prompt = composer.text.toString().trim()
        if (prompt.isBlank()) return
        if (apiKey.isBlank()) {
            Toast.makeText(this, "ضيف مفتاح API من الإعدادات الأول", Toast.LENGTH_LONG).show()
            showScreen("settings")
            return
        }
        val sessionId = currentSession
        val history = sessions.getOrPut(sessionId) { mutableListOf() }
        history.add(ChatMessage("user", prompt))
        history.add(ChatMessage("assistant", "جاري التفكير..."))
        if (history.size == 2) prefs.edit().putString("last_title", prompt.take(48)).apply()
        saveSessions()
        composer.setText("")
        busy = true
        showScreen("chat")
        lastStatus = ""
        statusLabel.text = "AI agent بيفكر..."
        sendButton.text = "■"
        val endpoint = prefs.getString("endpoint", "https://integrate.api.nvidia.com/v1") ?: "https://integrate.api.nvidia.com/v1"
        val model = prefs.getString("model", "nvidia/nemotron-3.5-super-vl-120b-a12b") ?: "nvidia/nemotron-3.5-super-vl-120b-a12b"
        val conversation = history.dropLast(1).map { it.role to it.content }
        val maxSteps = AgentLoopPolicy.parseBudget(prefs.getString("max_steps", null))
        stopRequested = false
        val token = ++runToken
        thinkingSince = android.os.SystemClock.uptimeMillis()
        try { AgentService.start(this, prompt.take(60)) } catch (_: Exception) { }
        val runId = try { memory.startRun(sessionId, prompt) } catch (_: Exception) { -1L }
        val profile = (try { MemoryProfile.summary(memory.facts(), recent = memory.recentSummaries()) } catch (_: Exception) { "" }) + "\n\n" + ORCHESTRATOR_NOTE
        val useChrome = chromeTask
        val filesBefore = workspaceSnapshot()
        val thisRunner = AgentRunner(); runner = thisRunner
        runThread = Thread {
            val result = try {
                val registry = buildRegistry(useChrome, token)
                val listener = object : AgentListener {
                    var cur = 0; var curTool = ""; var curArgs = ""
                    override fun onToolResult(tool: String, result: String) {
                        if (runId > 0) try { memory.logStep(runId, cur, tool, curArgs, result) } catch (_: Exception) { }
                    }
                    override fun onStep(step: Int, maxSteps: Int, tool: String, args: String) {
                        cur = step; curTool = tool; curArgs = args
                        lastStatus = "خطوة $step/$maxSteps: $tool"
                        thinkingSince = android.os.SystemClock.uptimeMillis()
                    }
                }
                thisRunner.runConversation(AgentConfig(endpoint, model, apiKey, maxSteps, profile), conversation, registry, listener) { token != runToken }
            } catch (e: Exception) {
                if (token != runToken) "تم إيقاف المهمة." else "حصلت مشكلة:\n" + describeProviderError(e)
            }
            if (token == runToken) {
                try { if (runId > 0) memory.finishRun(runId, result); memory.addSummary("chat", prompt, result) } catch (_: Exception) { }
                maybeStopService()
                val filesLine = changesSince(filesBefore)
                runOnUiThread {
                    if (token != runToken) return@runOnUiThread
                    val current = sessions[sessionId]
                    if (current != null && current.isNotEmpty()) {
                        if (current.last().content == "جاري التفكير...") current.removeAt(current.lastIndex)
                        current.add(ChatMessage("assistant", result + filesLine))
                    }
                    busy = false
                    maybeStopService()
                    chromeTask = false
                    lease.release("chat")
                    ChromeAccessibilityService.instance?.resetTask()
                    saveSessions()
                    if (screen == "chat") showScreen("chat")
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private var humanLatch: java.util.concurrent.CountDownLatch? = null
    private var takeoverLatch: java.util.concurrent.CountDownLatch? = null
    private var takeoverWhy = ""
    @Volatile private var takeoverOk = false

    private fun buildRegistry(useChrome: Boolean, token: Int): ToolRegistry {
        val registry = ToolRegistry()
        val vision = prefs.getBoolean("vision", true)
        BrowserTools.register(registry, vision, { browser }, { workspace },
            { text -> ClipboardTools.write(this, text) }, { ClipboardTools.read(this) },
            { ClipboardTools.Scope(this) })
        ClipboardTools.register(registry, workspace, { this }) { confirmBlocking(it) }
        if (useChrome && ChromeAccessibilityService.instance != null) { ChromeAccessibilityService.instance?.resetTask(); ChromeTools.register(registry) { workspace } }
        registry.guard("browser_") { if (lease.acquire("chat")) null else "The agent browser is in use by ${lease.owner}. Wait, or do something that needs no browser." }
        FileTools.register(registry, workspace) { browser }
        registry.register(python.tool())
        registry.register(python.scriptTool(workspace))
        registry.register(ShellTool.tool(workspace))
        ScheduleTools.register(registry, schedules, { armSchedules() }) { currentSession }
        registry.register(HttpTool.tool(workspace, credProvider, { confirmBlocking(it) }))
        registerMcpAdmin(registry)
        registerMcp(registry, "الشات")
        ManagerTools.register(registry, manager) { title, mode, task, maxSteps -> spawnAgent(title, mode, task, maxSteps) }
        registry.register(PlanTool())
        MemoryTools.register(registry, memory)
        registry.register(AgentTools.wait())
        val channel = object : HumanChannel {
            override fun ask(question: String, confirmOnly: Boolean): String? = askHumanBlocking(question, confirmOnly)
            override fun humanLogin(url: String?, why: String): Boolean {
                // The user decides: nothing opens by itself. The agent asks first and carries on only if he agrees.
                val consent = askHumanBlocking("محتاج تسجّل دخول بإيدك: $why\nتفتح شاشة تسجيل الدخول دلوقتي؟", true)
                if (token != runToken || consent?.startsWith("yes") != true) return false
                val latch = java.util.concurrent.CountDownLatch(1)
                takeoverLatch = latch; takeoverWhy = why; takeoverOk = false
                runOnUiThread { showScreen("takeover"); if (url != null) browser.navigate(url) }
                latch.await()
                runOnUiThread { if (screen == "takeover") showScreen("chat") }
                return takeoverOk && token == runToken
            }
        }
        registry.register(AgentTools.askHuman(channel))
        registry.register(AgentTools.askHumanLogin(channel))
        registry.register(AgentTools.terminate())
        return registry
    }

    private val ORCHESTRATOR_NOTE = "ORCHESTRATOR ROLE: you are the chat the user talks to, and you manage sub-agents. Do quick tasks yourself. When there are 2 or more independent tasks, or a long task, start sub-agents with spawn_agent (at most 3 at once, 1 with the browser), each with a complete self-contained task, then tell the user what you started and STOP: results arrive in the chat by themselves. Do not poll them in a loop. Use list_agents/check_agent only when the user asks, message_agent to give a running agent new instructions, stop_agent to stop one. The user talks only to you. TOOL CHOICE: when an mcp_* tool (a configured MCP server) covers the task, prefer it over the browser: it is faster and more precise. Use web_request for HTTP APIs with a saved credential. Use the browser only for things that have no API/MCP. Save work products in the app folder with file_write."

    /** Lets the chat agent add/list/remove MCP servers itself instead of sending the user to Settings. */
    private fun registerMcpAdmin(registry: ToolRegistry) {
        fun names(): List<String> = (prefs.getString("mcp_names", "") ?: "").split(",").filter { it.isNotBlank() }
        fun saveNames(l: List<String>) = prefs.edit().putString("mcp_names", l.distinct().joinToString(",")).apply()
        registry.register(FunctionTool("mcp_add_server",
            "Add an MCP (Model Context Protocol) server so its tools become available to you. name: short id such as notion. url: the server's MCP endpoint (https). token: optional bearer token. Its tools appear as mcp_<name>__<tool> from the user's NEXT message, because the tool list is built at the start of every run.",
            Schema.obj(listOf("name", "url"), "name" to Schema.str("short id, a-z 0-9 _ -"),
                "url" to Schema.str("https MCP endpoint"), "token" to Schema.str("optional bearer token"),
                "transport" to Schema.enum("auto", "http", "sse", description = "auto (default) tries streamable HTTP, then the older SSE stream"))) { a ->
            val n = a.optString("name").trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
            val u = a.optString("url").trim()
            val tok = a.optString("token").trim()
            val bad = HttpPolicy.checkUrl(u)
            when {
                n.isEmpty() -> ToolResult("Error: name is required.")
                bad != null -> ToolResult("Error: $bad")
                else -> {
                    secrets.save("mcp_$n", tok)
                    prefs.edit().putString("mcp_url_$n", u).apply()
                    saveNames(names() + n)
                    val tr = a.optString("transport", "auto").ifBlank { "auto" }
                    prefs.edit().putString("mcp_transport_$n", tr).apply()
                    val probe = try { "connected, ${McpClient(u, mcpToken(n), tr).listTools().size} tools" }
                    catch (e: McpOAuth.AuthRequired) { "needs sign-in: call mcp_authorize with name=$n and the user signs in in the browser" }
                    catch (e: Exception) { "saved, but the connection test failed: ${e.message?.take(140)}" }
                    ToolResult("MCP server '$n' saved ($u): $probe. Tell the user it is on, and that its tools show up from their next message.")
                }
            }
        })
        registry.register(FunctionTool("mcp_search",
            "Search the public MCP registry for a server that does what the user wants (notion, github, weather, ...). Returns each server with its transport and URL, and says which are remote (usable on this phone) and which are stdio-only (cannot run here). Then add the one you pick with mcp_add_server.",
            Schema.obj(emptyList(), "query" to Schema.str("what to look for, e.g. notion or calendar"), "limit" to Schema.int("default 12"))) { a ->
            ToolResult(McpRegistry.search(a.optString("query"), a.optInt("limit", 12)))
        })
        registry.register(FunctionTool("mcp_list_servers",
            "List the configured MCP servers and test each one now.", Schema.obj()) { _ ->
            val l = names()
            if (l.isEmpty()) ToolResult("No MCP servers configured. Add one with mcp_add_server.")
            else ToolResult(l.joinToString("\n") { n ->
                val u = prefs.getString("mcp_url_$n", "") ?: ""
                val r = try { "${McpClient(u, try { secrets.load("mcp_$n") } catch (_: Exception) { "" }).listTools().size} tools" }
                catch (e: Exception) { "failed: ${e.message?.take(100)}" }
                "- $n: $u -> $r"
            })
        })
        registry.register(FunctionTool("mcp_authorize",
            "Sign in to an OAuth-protected MCP server. The app finds the server's authorization server, registers itself when the server allows it, and opens the sign-in page in the real browser. The user approves, the app is called back, the tokens are kept, and then the server's tools appear. Use it when a server says it needs sign-in.",
            Schema.obj(listOf("name"), "name" to Schema.str("the server name you saved"),
                "client_id" to Schema.str("only if the server requires a client id you created by hand"),
                "client_secret" to Schema.str("with that client id"))) { a ->
            val n = a.optString("name").trim().lowercase()
            val u = prefs.getString("mcp_url_$n", "") ?: ""
            when {
                n !in names() -> ToolResult("No server named '$n'. Add it with mcp_add_server first.")
                u.isBlank() -> ToolResult("Server '$n' has no url saved.")
                else -> ToolResult(McpOAuth.start(this, prefs, n, u, a.optString("client_id"), a.optString("client_secret")))
            }
        })
        registry.register(FunctionTool("mcp_status",
            "Check which MCP servers are configured, whether each is signed in, and how many tools each gives you.",
            Schema.obj()) { _ ->
            val l = names()
            if (l.isEmpty()) ToolResult("No MCP servers yet. Search with mcp_search, then add one with mcp_add_server.")
            else ToolResult(l.joinToString("\n") { n ->
                val u = prefs.getString("mcp_url_$n", "") ?: ""
                val signed = if (McpOAuth.isSignedIn(secrets, n)) "signed in" else if (mcpToken(n).isNotBlank()) "token saved" else "no credential"
                val r = try { "${McpClient(u, mcpToken(n)).listTools().size} tools" }
                catch (e: McpOAuth.AuthRequired) { "needs sign-in (mcp_authorize $n)" }
                catch (e: Exception) { "failed: ${e.message?.take(90)}" }
                "- $n: $u -> $signed, $r"
            })
        })
        registry.register(FunctionTool("mcp_remove_server", "Remove an MCP server by name.",
            Schema.obj(listOf("name"), "name" to Schema.str())) { a ->
            val n = a.optString("name").trim().lowercase()
            if (n !in names()) ToolResult("No server named '$n'.")
            else { secrets.save("mcp_$n", ""); prefs.edit().remove("mcp_url_$n").apply(); saveNames(names() - n); ToolResult("Removed '$n'.") }
        })
    }

    private fun spawnAgent(title: String, mode: String, task: String, maxSteps: Int): String {
        if (task.isBlank()) return "Error: task is required."
        val endpoint = prefs.getString("endpoint", "https://integrate.api.nvidia.com/v1") ?: "https://integrate.api.nvidia.com/v1"
        val model = prefs.getString("model", "nvidia/nemotron-3.5-super-vl-120b-a12b") ?: "nvidia/nemotron-3.5-super-vl-120b-a12b"
        val sessionId = currentSession
        val profile = (try { MemoryProfile.summary(memory.facts(), recent = memory.recentSummaries()) } catch (_: Exception) { "" }) +
            "\n\nYou are a SUB-AGENT working for the chat orchestrator, not talking to the user. Do exactly your task, then answer with a short report (your final answer is delivered to the orchestrator and the user). If you need a login or a human decision you cannot get, stop and report that."
        val cfg = AgentConfig(endpoint, model, apiKey, maxSteps, profile)
        val filesBefore = workspaceSnapshot()
        val (job, msg) = manager.spawn(title, mode, task, maxSteps, cfg, { j -> buildSubRegistry(j) }) { j ->
            lease.release("job${j.id}")
            try { memory.addSummary("#${j.id} ${j.title}", j.task, j.result) } catch (_: Exception) { }
            runOnUiThread {
                val list = sessions[sessionId]
                if (list != null) {
                    val icon = if (j.status == "done") "✅" else if (j.status == "stopped") "⏹" else "⚠️"
                    if (currentSession == sessionId) appendMessage("$icon وكيل #${j.id} (${j.title}):\n${j.result}" + changesSince(filesBefore))
                    else {
                        list.add(ChatMessage("assistant", "$icon وكيل #${j.id} (${j.title}):\n${j.result}" + changesSince(filesBefore)))
                        saveSessions()
                    }
                }
                maybeStopService()
            }
        }
        if (job == null) return msg
        try { AgentService.start(this, "وكلاء شغالين في الخلفية") } catch (_: Exception) { }
        val startLine = "🚀 وكيل #${job.id} (${job.title}) بدأ: " + task.replace(Regex("\\s+"), " ").take(140)
        runOnUiThread {
            val list = sessions[sessionId]
            if (list != null) {
                val at = list.indexOfLast { it.role == "assistant" && it.content == "جاري التفكير..." }
                if (at >= 0) list.add(at, ChatMessage("assistant", startLine)) else list.add(ChatMessage("assistant", startLine))
                saveSessions()
                if (screen == "chat" && currentSession == sessionId) showScreen("chat")
            }
        }
        return "Started agent #${job.id} (${job.mode}, budget ${job.maxSteps} steps). The user can already see it in the chat; it reports there when done."
    }

    private fun buildSubRegistry(job: AgentJob): ToolRegistry {
        val registry = ToolRegistry()
        if (job.mode == "browser") {
            BrowserTools.register(registry, prefs.getBoolean("vision", true), { browser }, { workspace },
                { text -> ClipboardTools.write(this, text) }, { ClipboardTools.read(this) },
                { ClipboardTools.Scope(this) })
            ClipboardTools.register(registry, workspace, { this }) { confirmBlocking("وكيل #${job.id}: " + it) }
            registry.guard("browser_") { if (lease.acquire("job${job.id}")) null else "The agent browser is in use by ${lease.owner}. Wait a bit and retry, or finish with what you have." }
        }
        FileTools.register(registry, workspace, if (job.mode == "browser") ({ browser }) else null)
        registry.register(HttpTool.tool(workspace, credProvider, { confirmBlocking("وكيل #${job.id}: " + it) }))
        registry.register(python.tool())
        registry.register(python.scriptTool(workspace))
        registry.register(ShellTool.tool(workspace))
        registerMcp(registry, "وكيل #${job.id}")
        registry.register(PlanTool())
        MemoryTools.register(registry, memory)
        registry.register(AgentTools.wait())
        val channel = object : HumanChannel {
            override fun ask(question: String, confirmOnly: Boolean): String? = askHumanBlocking("وكيل #${job.id}: $question", true)
            override fun humanLogin(url: String?, why: String): Boolean = false
        }
        registry.register(AgentTools.askHuman(channel))
        registry.register(AgentTools.terminate())
        return registry
    }

    /** Shows a dialog on the UI thread and blocks the worker until the user answers or stops the run. */
    private fun askHumanBlocking(question: String, confirmOnly: Boolean): String? {
        val latch = java.util.concurrent.CountDownLatch(1)
        humanLatch = latch
        var answer: String? = null
        try { AgentService.start(this, "محتاج ردك: " + question.take(50)) } catch (_: Exception) { }
        runOnUiThread {
            val input = EditText(this).apply { hint = "اكتب ردك"; if (confirmOnly) visibility = View.GONE }
            val builder = AlertDialog.Builder(this).setTitle("AI agent يسأل").setMessage(question).setCancelable(false)
            if (!confirmOnly) builder.setView(input)
            builder.setPositiveButton(if (confirmOnly) "موافق" else "إرسال") { _, _ ->
                answer = if (confirmOnly) "yes (approved)" else input.text.toString().ifBlank { "(empty)" }; latch.countDown() }
            builder.setNegativeButton(if (confirmOnly) "لا" else "إلغاء") { _, _ ->
                answer = if (confirmOnly) "no (declined)" else null; latch.countDown() }
            builder.show()
        }
        latch.await()
        return if (stopRequested || AgentService.stopRequested) null else answer
    }

    private fun newChat() {
        val id = "chat-" + System.currentTimeMillis()
        sessions[id] = mutableListOf()
        currentSession = id
        saveSessions()
        showScreen("chat")
    }

    private fun buildHistory() {
        root.addView(buildHeader("المحادثات", "كل محادثاتك محفوظة على الجهاز"))
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sessions.entries.reversed().forEach { (id, messages) ->
            val title = messages.firstOrNull { it.role == "user" }?.content ?: "محادثة جديدة"
            val card = text(title.take(72), 14f, white, true).apply {
                background = rounded(if (id == currentSession) panel2 else panel, 16)
                setPadding(dp(15), dp(17), dp(15), dp(17))
                setOnClickListener { currentSession = id; showScreen("chat") }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity).setMessage("حذف المحادثة؟")
                        .setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف") { _, _ -> sessions.remove(id); if (currentSession == id) currentSession = sessions.keys.lastOrNull() ?: "chat-new"; if (sessions.isEmpty()) sessions[currentSession] = mutableListOf(); saveSessions(); showScreen("history") }.show()
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(5), 0, dp(5)); list.addView(card, lp)
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(pillButton("＋ محادثة جديدة") { newChat() })
    }

    private fun buildTools() {
        val desktopKey = "browser_desktop_mode"
        var desktop = prefs.getBoolean(desktopKey, false)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(3))
        }
        val addressRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val back = pillButton("‹") { userBrowser.goBackNow() }.apply { textSize = 20f; setPadding(dp(9), dp(5), dp(9), dp(5)) }
        addressRow.addView(back)
        addressInput = EditText(this).apply {
            hint = "ابحث في Google أو اكتب رابط"; setTextColor(white); setHintTextColor(muted); textSize = 12f
            setSingleLine(true); inputType = InputType.TYPE_TEXT_VARIATION_URI; imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background = rounded(panel2, 12); setPadding(dp(8), 0, dp(8), 0)
            setText(userBrowser.currentUrl())
            setOnEditorActionListener { v, _, _ ->
                val value = text.toString().trim()
                if (value.isNotBlank()) userBrowser.navigate(value)
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                true
            }
        }
        addressRow.addView(addressInput, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            marginStart = dp(4); marginEnd = dp(4)
        })
        addressRow.addView(pillButton("بحث") { userBrowser.navigate(addressInput.text.toString()); (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(addressInput.windowToken, 0) }.apply {
            setPadding(dp(10), dp(9), dp(10), dp(9))
        })
        top.addView(addressRow)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        controls.addView(pillButton("↻") { userBrowser.reload() }.apply { setPadding(dp(11), dp(6), dp(11), dp(6)) })
        val modeButton = pillButton(if (desktop) "سطح المكتب ✓" else "سطح المكتب") {
            desktop = !desktop
            prefs.edit().putBoolean(desktopKey, desktop).apply()
            userBrowser.setDesktopMode(desktop)
            this@MainActivity.showScreen("tools")
        }.apply { setPadding(dp(10), dp(7), dp(10), dp(7)); textSize = 11f }
        val modeParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5); marginEnd = dp(5) }
        controls.addView(modeButton, modeParams)
        controls.addView(pillButton("صفحة الوكيل") { openAgentPageInTools() }.apply { setPadding(dp(8), dp(7), dp(8), dp(7)); textSize = 11f })
        controls.addView(pillButton("📁 الملفات") { showScreen("files") }.apply { setPadding(dp(8), dp(7), dp(8), dp(7)); textSize = 11f })
        top.addView(controls)
        val agentUrl = text("", 10f, muted, false).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        agentUrl.text = "الوكيل على: " + browser.currentUrl().ifBlank { "لا شيء" }
        top.addView(agentUrl)
        root.addView(top)

        attachUserHost(LinearLayout.LayoutParams(-1, 0, 1f))
        if (userView.url.isNullOrBlank()) userBrowser.navigate(BrowserUrlPolicy.HOME)
    }

    /** File paths with their modified time, so a finished run can say what it actually created. */
    private fun workspaceSnapshot(): Map<String, Long> = try {
        val root = workspace.resolve(".") ?: return emptyMap()
        root.walkTopDown().filter { it.isFile && it.length() < 50_000_000 }.take(2000)
            .associate { workspace.rel(it) to it.lastModified() }
    } catch (_: Exception) { emptyMap() }

    private fun changesSince(before: Map<String, Long>): String {
        val now = workspaceSnapshot()
        val created = now.keys.filter { it !in before }
        val edited = now.keys.filter { before[it] != null && before[it] != now[it] }
        if (created.isEmpty() && edited.isEmpty()) return ""
        val sb = StringBuilder("\n\n📄 ")
        if (created.isNotEmpty()) {
            sb.append("ملفات جديدة: ").append(created.take(6).joinToString("، "))
            if (created.size > 6) sb.append(" و${created.size - 6} غيرها")
        }
        if (edited.isNotEmpty()) {
            if (created.isNotEmpty()) sb.append(" • ")
            sb.append("معدّلة: ").append(edited.take(6).joinToString("، "))
        }
        return sb.toString()
    }

    // ---- test hooks (instrumentation only) ----------------------------------------------------

    internal fun openForTest(target: String) { showScreen(target) }
    internal fun openFileForTest(path: String) { fileViewPath = path; showScreen("file") }
    internal fun workspaceForTest(): Workspace = workspace

    // ---- files: what the agent made, visible and editable by the user --------------------------

    private var filesPath = ""
    private var fileViewPath = ""

    private fun humanSize(n: Long): String = when {
        n >= 1024 * 1024 -> String.format("%.1f MB", n / 1048576.0)
        n >= 1024 -> String.format("%.1f KB", n / 1024.0)
        else -> "$n B"
    }

    private fun mimeOf(f: java.io.File): String = when (f.extension.lowercase()) {
        "json" -> "application/json"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "pdf" -> "application/pdf"
        else -> "text/plain"
    }

    private fun shareFile(f: java.io.File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "com.instinct.assistant.files", f)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType(mimeOf(f)).putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(android.content.Intent.createChooser(send, "مشاركة ${f.name}"))
        } catch (e: Exception) {
            Toast.makeText(this, "مش قادر أشارك الملف: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** A visible line in the chat whenever a file lands in the agent's folder, with tap to open it. */
    private fun announceFile(prefix: String, name: String, path: String, bytes: Long) {
        runOnUiThread {
            appendMessage("$prefix: $name (${humanSize(bytes)})\n📍 ${workspace.root.absolutePath}/$path")
        }
    }

    /**
     * Adds one line to the chat without rebuilding the screen. A rebuild detaches and re-attaches the
     * agent's WebView, which is exactly what made the live view flicker while the agent worked.
     */
    private fun appendMessage(line: String) {
        val list = sessions[currentSession]
        if (list != null) {
            val at = list.indexOfLast { it.role == "assistant" && it.content == "جاري التفكير..." }
            if (at >= 0) list.add(at, ChatMessage("assistant", line)) else list.add(ChatMessage("assistant", line))
            saveSessions()
        }
        if (screen == "chat" && ::messagesColumn.isInitialized) {
            messagesColumn.addView(simpleBubble(line))
            chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    /** The same look as a rendered chat bubble, without the per-message action row. */
    private fun simpleBubble(content: String): LinearLayout {
        val bubble = TextView(this).apply {
            text = content
            textSize = 14f
            setTextColor(white)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(panel, 18)
            setTextIsSelectable(true)
        }
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(0, dp(4), 0, dp(7))
            addView(bubble, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.82f).toInt(), -2))
        }
        return item
    }

    /** Opens a file in whatever app on the phone can read it. */
    private fun openFile(f: java.io.File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "com.instinct.assistant.files", f)
            val view = android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(uri, mimeOf(f))
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(android.content.Intent.createChooser(view, "افتح ${f.name} بـ"))
        } catch (e: Exception) {
            Toast.makeText(this, "مفيش تطبيق يفتح النوع ده: ${f.name}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openFolder() {
        val dir = workspace.root
        val i = StorageRoot.openIntent(this, dir)
        if (i != null) { try { startActivity(i); return } catch (_: Exception) { } }
        Toast.makeText(this, "المجلد: ${dir.absolutePath}", Toast.LENGTH_LONG).show()
    }

    /**
     * The agent's browser, full screen, live. It is the same WebView the agent is driving, so what he
     * sees is exactly what the agent does, not a screenshot that lags behind.
     */
    private fun buildWatch() {
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("⤡ رجوع للشات") { showScreen("chat") }.apply { textSize = 11f; setPadding(dp(9), dp(6), dp(9), dp(6)) })
        bar.addView(pillButton("افتح في أدواتي ↗") { openAgentPageInTools() }.apply { textSize = 11f; setPadding(dp(9), dp(6), dp(9), dp(6)) })
        bar.addView(pillButton("تحديث") { showScreen("watch") }.apply { textSize = 11f; setPadding(dp(9), dp(6), dp(9), dp(6)) })
        val url = text("", 10f, muted, false).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; text = browser.currentUrl().ifBlank { "الوكيل لسه مفتحش صفحة" } }
        bar.addView(url, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        canvasShown = true
        attachBrowserHost(LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) }, observer = true, label = false)
    }

    private fun buildFiles() {
        root.addView(buildHeader("الملفات", "مجلد الوكيل • اضغط ملف لعرضه، واضغط مطولاً للخيارات"))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("‹ فوق") {
            filesPath = if (filesPath.contains('/')) filesPath.substringBeforeLast('/') else ""
            showScreen("files")
        }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
        bar.addView(pillButton("الأدوات") { showScreen("tools") }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
        bar.addView(pillButton("الشات") { showScreen("chat") }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
        root.addView(bar)
        val rootPath = try { workspace.root.absolutePath } catch (_: Exception) { "?" }
        root.addView(text(rootPath + (if (filesPath.isBlank()) "" else "/" + filesPath), 10f, muted, false).apply { setPadding(0, dp(4), 0, dp(2)) })
        root.addView(pillButton("📂 افتح المجلد في الملفات") { openFolder() }.apply { textSize = 11f; setPadding(dp(9), dp(6), dp(9), dp(6)) })
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val dir = workspace.resolve(filesPath.ifBlank { "." })
        if (dir == null || !dir.isDirectory) { col.addView(text("المجلد غير موجود.", 13f, muted, false)); return }
        val items = (dir.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        if (items.isEmpty()) col.addView(text("(فاضي) الوكيل لسه ماعملش ملفات هنا.", 13f, muted, false))
        for (f in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11)); background = rounded(panel, 13)
            }
            row.addView(text((if (f.isDirectory) "📁 " else "📄 ") + f.name, 13f, white, false), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(text(if (f.isDirectory) "" else humanSize(f.length()), 11f, muted, false))
            row.setOnClickListener {
                if (f.isDirectory) { filesPath = workspace.rel(f); showScreen("files") }
                else { fileViewPath = workspace.rel(f); showScreen("file") }
            }
            row.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle(f.name).setItems(arrayOf("افتحه في تطبيق تاني", "مشاركة / حفظ على الموبايل", "نسخ المحتوى", "حذف")) { _, which ->
                    when (which) {
                        0 -> openFile(f)
                        1 -> shareFile(f)
                        2 -> {
                            if (f.length() > 500_000) Toast.makeText(this, "الملف كبير للنسخ", Toast.LENGTH_SHORT).show()
                            else {
                                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(f.name, f.readText()))
                                Toast.makeText(this, "اتنسخ", Toast.LENGTH_SHORT).show()
                            }
                        }
                        3 -> AlertDialog.Builder(this).setMessage("أحذف ${f.name}؟").setPositiveButton("احذف") { _, _ ->
                            workspace.delete(workspace.rel(f)); showScreen("files")
                        }.setNegativeButton("لا", null).show()
                    }
                }.show(); true
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
        }
    }

    private fun buildFileView() {
        val f = workspace.resolve(fileViewPath)
        root.addView(buildHeader(fileViewPath.substringAfterLast('/'), if (f != null && f.isFile) humanSize(f.length()) else null))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("‹ الملفات") { showScreen("files") }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
        if (f != null && f.isFile) {
            bar.addView(pillButton("تحرير") { showScreen("edit") }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
            bar.addView(pillButton("مشاركة") { shareFile(f) }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
            bar.addView(pillButton("افتح") { openFile(f) }.apply { textSize = 12f; setPadding(dp(10), dp(8), dp(10), dp(8)) })
        }
        root.addView(bar)
        val scroll = ScrollView(this)
        val body = text("", 11f, white, false).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(panel, 12)
            text = when {
                f == null || !f.isFile -> "الملف مش موجود"
                f.length() > 400_000 -> "(الملف كبير: ${humanSize(f.length())}) افتحه في المحرر أو شاركه"
                else -> f.readText()
            }
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun buildFileEdit() {
        val f = workspace.resolve(fileViewPath)
        root.addView(buildHeader("تحرير " + fileViewPath.substringAfterLast('/'), "التعديل بيتحفظ في ملف الوكيل فوراً"))
        val box = EditText(this).apply {
            setText(if (f != null && f.isFile && f.length() < 400_000) f.readText() else "")
            setTextColor(white); setBackgroundColor(panel); textSize = 11f; typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START; setPadding(dp(8), dp(8), dp(8), dp(8)); isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(pillButton("حفظ") {
            Toast.makeText(this, workspace.write(fileViewPath, box.text.toString(), false), Toast.LENGTH_LONG).show()
            showScreen("file")
        }.apply { background = rounded(accent, 14) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        row.addView(pillButton("إلغاء") { showScreen("file") }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)
        root.addView(box, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
    }

    private fun buildTakeover() {
        root.addView(text("AI agent محتاج مساعدتك", 17f, white, true).apply { setPadding(0, dp(4), 0, dp(4)) })
        root.addView(text(takeoverWhy.ifBlank { "سجّل الدخول في الصفحة، وبعدها اضغط تم." }, 13f, muted, false).apply { setPadding(0, 0, 0, dp(8)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pillButton("تم، كمّل") { takeoverOk = true; takeoverLatch?.countDown() }.apply { background = rounded(accent, 14) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        row.addView(pillButton("إلغاء") { takeoverOk = false; takeoverLatch?.countDown() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)
        attachBrowserHost(LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) }, observer = false)
    }

    private fun buildSettings() {
        root.addView(buildHeader("الإعدادات", "إعداد اتصال المزوّد والنماذج"))
        val scroll = ScrollView(this)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(text("Base URL", 13f, muted, true))
        endpointInput = settingField("https://integrate.api.nvidia.com/v1",
            prefs.getString("endpoint", "https://integrate.api.nvidia.com/v1") ?: "https://integrate.api.nvidia.com/v1")
        form.addView(endpointInput)
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("NVIDIA NIM" to "https://integrate.api.nvidia.com/v1", "OpenAI" to "https://api.openai.com/v1",
            "OpenRouter" to "https://openrouter.ai/api/v1", "Groq" to "https://api.groq.com/openai/v1").forEach { (label, url) ->
            presets.addView(pillButton(label) { endpointInput.setText(url) }.apply { textSize = 10f; setPadding(dp(6), dp(8), dp(6), dp(8)) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        }
        form.addView(presets, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        form.addView(text("النموذج", 13f, muted, true))
        modelInput = AutoCompleteTextView(this).apply {
            hint = "اختار نموذج أو اكتب اسمه"
            setText(prefs.getString("model", "nvidia/nemotron-3.5-super-vl-120b-a12b") ?: "nvidia/nemotron-3.5-super-vl-120b-a12b")
            setTextColor(white); setHintTextColor(muted); textSize = 14f
            threshold = 1
            setSingleLine(true)
            background = rounded(panel, 13)
            setPadding(dp(13), 0, dp(13), 0)
        }
        val modelParams = LinearLayout.LayoutParams(-1, dp(50))
        modelParams.setMargins(0, dp(7), 0, dp(12))
        form.addView(modelInput, modelParams)

        form.addView(text("أقصى عدد خطوات للمهمة (1-100)", 13f, muted, true))
        stepsInput = settingField("25", prefs.getString("max_steps", AgentLoopPolicy.DEFAULT_STEPS.toString()) ?: "25").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        form.addView(stepsInput)
        var visionOn = prefs.getBoolean("vision", true)
        val visionBtn = pillButton(if (visionOn) "لقطات الشاشة للنموذج: مفعّلة ✓" else "لقطات الشاشة للنموذج: متوقفة") { }
        visionBtn.setOnClickListener {
            visionOn = !visionOn
            prefs.edit().putBoolean("vision", visionOn).apply()
            visionBtn.text = if (visionOn) "لقطات الشاشة للنموذج: مفعّلة ✓" else "لقطات الشاشة للنموذج: متوقفة"
        }
        form.addView(visionBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        form.addView(text("التحكم في Chrome الحقيقي (إمكانية الوصول)", 13f, muted, true))
        form.addView(text("لما تفعّله، AI agent يقدر يقرأ شاشة Chrome فقط ويضغط ويكتب ويمرر بناءً على طلبك، علشان يستخدم حساباتك المسجلة. كلمات السر والأكواد وبيانات البطاقات بتتخفى ومش بيكتبها. تقدر توقفه من زر الإيقاف أو من إعدادات إمكانية الوصول في أي وقت.", 11f, muted, false).apply { setPadding(0, 0, 0, dp(6)) })
        val chromeStatus = text("", 12f, muted, false)
        fun refreshChrome() { chromeStatus.text = if (ChromeAccessibilityService.instance != null) "الخدمة: مفعّلة ✓" else "الخدمة: غير مفعّلة (فعّلها من إعدادات إمكانية الوصول)" }
        refreshChrome()
        var chromeOn = prefs.getBoolean("chrome_mode", false)
        val chromeBtn = pillButton(if (chromeOn) "وضع Chrome: مفعّل ✓" else "وضع Chrome: متوقف") { }
        chromeBtn.setOnClickListener {
            chromeOn = !chromeOn
            prefs.edit().putBoolean("chrome_mode", chromeOn).apply()
            chromeBtn.text = if (chromeOn) "وضع Chrome: مفعّل ✓" else "وضع Chrome: متوقف"
            refreshChrome()
        }
        form.addView(chromeBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        form.addView(pillButton("فتح إعدادات إمكانية الوصول") { startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        form.addView(chromeStatus, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        form.addView(text("تحتاج نموذج يفهم الصور. أوقفها لو النموذج نصي فقط.", 11f, muted, false).apply { setPadding(0, 0, 0, dp(12)) })
        form.addView(text("حسابات API للأدوات (GitHub, Notion...)", 13f, muted, true))
        form.addView(text("بتحفظ توكن مشفّر. الوكيل بيستخدمه بالاسم بس ومش بيشوفه، ومربوط بدومين واحد. أي طلب بيغيّر حاجة بيطلب موافقتك.", 11f, muted, false).apply { setPadding(0, 0, 0, dp(4)) })
        val credName = settingField("اسم الحساب مثلا github", "")
        val credHost = settingField("الدومين المسموح مثلا api.github.com", "")
        val credToken = settingField("التوكن", "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val credList = text("", 11f, muted, false)
        fun refreshCreds() { credList.text = "المحفوظ: " + (credProvider.names().joinToString("، ").ifBlank { "لا شيء" }) + "  (اكتب الاسم واضغط حذف لمسحه)" }
        refreshCreds()
        form.addView(credName); form.addView(credHost); form.addView(credToken)
        val cr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cr.addView(pillButton("حفظ الحساب") {
            val n = credName.text.toString().trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
            val h = credHost.text.toString().trim().lowercase()
            val t = credToken.text.toString().trim()
            if (n.isEmpty() || h.isEmpty() || t.isEmpty() || !h.contains('.')) { Toast.makeText(this, "الاسم والدومين والتوكن مطلوبين", Toast.LENGTH_SHORT).show(); return@pillButton }
            secrets.save("cred_$n", t)
            prefs.edit().putString("cred_host_$n", h).putString("cred_scheme_$n", "Bearer").putString("cred_names", (credProvider.names() + n).distinct().joinToString(",")).apply()
            credToken.setText(""); refreshCreds(); Toast.makeText(this, "اتحفظ مشفّر", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        cr.addView(pillButton("حذف") {
            val n = credName.text.toString().trim().lowercase()
            if (n in credProvider.names()) {
                secrets.save("cred_$n", "")
                prefs.edit().putString("cred_names", (credProvider.names() - n).joinToString(",")).apply(); refreshCreds()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        form.addView(cr)
        form.addView(credList, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        form.addView(text("خوادم MCP (خدمات جاهزة بأدوات)", 13f, muted, true))
        form.addView(text("خوادم عن بُعد فقط (HTTPS). التوكن بيتحفظ مشفّر. الوكيل بيفضّل أدوات MCP على المتصفح، وأي أداة بتغيّر حاجة بتطلب موافقتك.", 11f, muted, false).apply { setPadding(0, 0, 0, dp(4)) })
        val mcpName = settingField("اسم الخادم مثلا notion", "")
        val mcpUrl = settingField("رابط الخادم https://...", "")
        val mcpToken = settingField("التوكن (اختياري)", "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val mcpList = text("", 11f, muted, false)
        fun mcpNames() = (prefs.getString("mcp_names", "") ?: "").split(",").filter { it.isNotBlank() }
        fun refreshMcp() { mcpList.text = "المحفوظ: " + mcpNames().joinToString("، ").ifBlank { "لا شيء" } }
        refreshMcp()
        form.addView(mcpName); form.addView(mcpUrl); form.addView(mcpToken)
        val mr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        mr.addView(pillButton("حفظ الخادم") {
            val n = mcpName.text.toString().trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
            val u = mcpUrl.text.toString().trim()
            val err = HttpPolicy.checkUrl(u)
            if (n.isEmpty() || err != null) { Toast.makeText(this, err ?: "الاسم مطلوب", Toast.LENGTH_LONG).show(); return@pillButton }
            secrets.save("mcp_$n", mcpToken.text.toString().trim())
            prefs.edit().putString("mcp_url_$n", u).putString("mcp_names", (mcpNames() + n).distinct().joinToString(",")).apply()
            mcpToken.setText(""); refreshMcp(); Toast.makeText(this, "اتحفظ", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mr.addView(pillButton("اختبار") {
            val n = mcpName.text.toString().trim().lowercase()
            val srv = mcpServers().firstOrNull { it.first == n }
            if (srv == null) { Toast.makeText(this, "احفظ الخادم الأول", Toast.LENGTH_SHORT).show(); return@pillButton }
            worker.execute {
                val msg = try { "اتصل: ${McpClient(srv.second, srv.third).listTools().size} أداة" } catch (e: Exception) { "فشل: ${e.message?.take(100)}" }
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mr.addView(pillButton("دخول") {
            val n = mcpName.text.toString().trim().lowercase()
            val u = prefs.getString("mcp_url_$n", "") ?: ""
            if (u.isBlank()) { Toast.makeText(this, "احفظ الخادم الأول", Toast.LENGTH_SHORT).show(); return@pillButton }
            val msg = McpOAuth.start(this, prefs, n, u)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mr.addView(pillButton("حذف") {
            val n = mcpName.text.toString().trim().lowercase()
            if (n in mcpNames()) { secrets.save("mcp_$n", ""); prefs.edit().remove("mcp_url_$n").putString("mcp_names", (mcpNames() - n).joinToString(",")).apply(); refreshMcp() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        form.addView(mr)
        form.addView(mcpList, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        form.addView(text("مجلد الوكيل", 13f, muted, true))
        form.addView(text(try { workspace.root.absolutePath } catch (_: Exception) { "?" }, 11f, white, false).apply {
            setPadding(dp(4), dp(4), dp(4), dp(6)); setTextIsSelectable(true)
        })
        val stRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stRow.addView(pillButton("افتح المجلد") { openFolder() }, LinearLayout.LayoutParams(0, -2, 1f))
        stRow.addView(pillButton("إذن التخزين") { askStoragePermission() }, LinearLayout.LayoutParams(0, -2, 1f))
        form.addView(stRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        form.addView(text("كل حاجة الوكيل بيعملها (تنزيلات، ملفات، كود، ملاحظات) بتتخزن هنا، وتقدر تفتحها من أي تطبيق ملفات.", 11f, muted, false).apply { setPadding(dp(4), 0, dp(4), dp(12)) })
        form.addView(text("مفتاح API", 13f, muted, true))
        keyInput = settingField("API key", apiKey).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        form.addView(keyInput)
        form.addView(text("المفتاح بيتحفظ مشفّر على جهازك (Android Keystore) ومش بيتكتب في أي ملف أو كود.", 11f, muted, false))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val check = pillButton("فحص المفتاح والاتصال") { validateProvider() }
        actions.addView(check, LinearLayout.LayoutParams(0, -2, 1f))
        val fetch = pillButton("جلب النماذج") { fetchProviderModels() }
        val fetchParams = LinearLayout.LayoutParams(-2, -2); fetchParams.marginStart = dp(7)
        actions.addView(fetch, fetchParams)
        form.addView(actions)

        providerStatus = text("لم يتم فحص الاتصال بعد.", 12f, muted, false)
        providerStatus.setPadding(dp(3), dp(12), dp(3), dp(12))
        form.addView(providerStatus)
        form.addView(pillButton("مسح المفتاح المحفوظ") {
            apiKey = ""; keyInput.setText("")
            try { secrets.save("api_key", "") } catch (_: Exception) { }
            Toast.makeText(this, "اتمسح المفتاح", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        form.addView(pillButton("حفظ الإعدادات") {
            val endpoint = endpointInput.text.toString().trim()
            val model = modelInput.text.toString().trim()
            if (!endpoint.startsWith("https://")) {
                Toast.makeText(this, "لازم رابط المزوّد يبدأ بـ https://", Toast.LENGTH_LONG).show()
            } else if (model.isBlank()) {
                Toast.makeText(this, "اكتب أو اختار اسم النموذج", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putString("endpoint", endpoint).putString("model", model).putString("max_steps", AgentLoopPolicy.parseBudget(stepsInput.text.toString()).toString()).apply()
                apiKey = keyInput.text.toString().trim()
                try { secrets.save("api_key", apiKey) } catch (_: Exception) { Toast.makeText(this, "تعذر حفظ المفتاح بشكل آمن", Toast.LENGTH_LONG).show() }
                Toast.makeText(this, "اتحفظت الإعدادات", Toast.LENGTH_SHORT).show()
                providerStatus.text = "الإعدادات اتحفظت. اعمل فحص اتصال للتأكد من المفتاح."
            }
        })
        form.addView(text("معلومة مهمة", 16f, white, true).apply { setPadding(0, dp(24), 0, dp(8)) })
        form.addView(text("• فحص المفتاح بيستخدم طلب GET حقيقي إلى /v1/models بمفتاحك.\n• جلب النماذج بيعرض المعرفات التي يرجعها المزوّد لحسابك.\n• أخطاء HTTP ورسالة المزوّد بتظهر بالتفصيل.\n• إعادة المحاولة تلقائيًا للأخطاء المؤقتة فقط، وليس لأخطاء الإعدادات 4xx.\n• المفتاح مشفّر على الجهاز، وتقدر تمسحه بزر «مسح المفتاح».", 12f, muted, false))
        scroll.addView(form)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun describeProviderError(error: Throwable): String {
        if (error is ProviderHttpException) {
            val hint = when (error.statusCode) {
                400 -> "الطلب مرفوض: راجع النموذج والخصائص المدعومة."
                401 -> "المفتاح غير صحيح أو غير صالح لهذا المزوّد."
                403 -> "المفتاح لا يملك صلاحية الوصول لهذا النموذج أو الخدمة."
                404 -> "المسار أو النموذج غير موجود. راجع Base URL واسم النموذج."
                408 -> "انتهت مهلة الطلب."
                429 -> "تم تجاوز حد الاستخدام أو معدل الطلبات."
                in 500..599 -> "عطل مؤقت من خادم المزوّد."
                else -> "رد HTTP غير ناجح من المزوّد."
            }
            return "HTTP ${error.statusCode}: ${error.providerMessage}\n$hint\nرد الخادم: ${error.responseBody.take(1800)}"
        }
        return error.message ?: error.javaClass.simpleName
    }

    private fun validateProvider() {
        val endpoint = endpointInput.text.toString().trim()
        val key = keyInput.text.toString().trim()
        if (key.isBlank()) { providerStatus.text = "اكتب مفتاح API الأول."; return }
        providerStatus.text = "جاري فحص المفتاح والاتصال..."
        worker.execute {
            try {
                val result = ProviderApi().checkConnection(endpoint, key)
                runOnUiThread {
                    apiKey = key
                    providerStatus.text = "✓ $result"
                    providerStatus.setTextColor(Color.rgb(105, 210, 150))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    providerStatus.setTextColor(Color.rgb(255, 130, 130))
                    providerStatus.text = "فشل الفحص:\n${describeProviderError(e)}"
                }
            }
        }
    }

    private fun fetchProviderModels() {
        val endpoint = endpointInput.text.toString().trim()
        val key = keyInput.text.toString().trim()
        if (key.isBlank()) { providerStatus.text = "اكتب مفتاح API الأول."; return }
        providerStatus.text = "جاري طلب قائمة النماذج من المزوّد..."
        worker.execute {
            try {
                val models = ProviderApi().listModels(endpoint, key)
                runOnUiThread {
                    val ids = models.map { it.id }
                    modelInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, ids))
                    modelInput.showDropDown()
                    providerStatus.setTextColor(Color.rgb(105, 210, 150))
                    providerStatus.text = "تم جلب ${ids.size} نموذج. اختار النموذج من القائمة."
                    apiKey = key
                }
            } catch (e: Exception) {
                runOnUiThread {
                    providerStatus.setTextColor(Color.rgb(255, 130, 130))
                    providerStatus.text = "تعذر جلب النماذج:\n${describeProviderError(e)}"
                }
            }
        }
    }

    private fun settingField(hint: String, value: String) = EditText(this).apply {
        this.hint = hint; setText(value); setTextColor(white); setHintTextColor(muted); textSize = 14f
        setSingleLine(true); background = rounded(panel, 13); setPadding(dp(13), 0, dp(13), 0)
        val lp = LinearLayout.LayoutParams(-1, dp(50)); lp.setMargins(0, dp(7), 0, dp(15)); layoutParams = lp
    }

    private fun bottomNav(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(panel, 18)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        val items = listOf("chat" to "◉\nشات", "history" to "▤\nالمحادثات", "tools" to "⌘\nالأدوات", "settings" to "⚙\nالإعدادات")
        items.forEach { (id, label) ->
            val item = text(label, 10f, if (screen == id) accent else muted, screen == id).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener {
                    if (busy && id != "chat" && id != "tools") Toast.makeText(this@MainActivity, "المهمة شغالة. اضغط ■ للإيقاف الأول.", Toast.LENGTH_SHORT).show()
                    else if (screen != id) showScreen(id)
                }
            }
            bar.addView(item, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        val lp = LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(9)
        bar.layoutParams = lp
        return bar
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun pillButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; setTextColor(white); gravity = Gravity.CENTER
        background = rounded(panel2, 14); setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { action() }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        if (instance === this) instance = null
        manager.stopAll()
        worker.shutdownNow()
        browserView.destroy()
        super.onDestroy()
    }
}
