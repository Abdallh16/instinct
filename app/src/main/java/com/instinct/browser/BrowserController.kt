package com.instinct.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONTokener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class BrowserController(private val webView: WebView, private val onRendererGone: ((String) -> Unit)? = null) {
    @Volatile private var pageLoading = false
    @Volatile private var desktopMode = false
    @Volatile private var lastUrl = ""
    private val pendingReads = mutableListOf<(String) -> Unit>()
    private val pendingLoads = mutableListOf<(String) -> Unit>()
    private var mobileUserAgent: String? = null

    init { configure() }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.settings.setSupportZoom(true)
        webView.settings.builtInZoomControls = true
        webView.settings.displayZoomControls = false
        webView.settings.javaScriptCanOpenWindowsAutomatically = false
        webView.settings.setGeolocationEnabled(false)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                pageLoading = true
                if (!url.isNullOrBlank()) lastUrl = url
            }

            override fun onPageFinished(view: WebView, url: String?) {
                pageLoading = false
                if (!url.isNullOrBlank()) lastUrl = url
                val loads = synchronized(pendingLoads) { pendingLoads.toList().also { pendingLoads.clear() } }
                loads.forEach { it(url ?: lastUrl) }
                val reads = synchronized(pendingReads) { pendingReads.toList().also { pendingReads.clear() } }
                reads.forEach { extractPageText(it) }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                pageLoading = false
                val reads = synchronized(pendingReads) { pendingReads.toList().also { pendingReads.clear() } }
                reads.forEach { it("تعطل محرك عرض الصفحة. أعد تحميل الصفحة وحاول مرة أخرى.") }
                val loads = synchronized(pendingLoads) { pendingLoads.toList().also { pendingLoads.clear() } }
                loads.forEach { it(lastUrl) }
                onRendererGone?.invoke(lastUrl)
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val safe = BrowserUrlPolicy.normalize(request.url.toString()) ?: return true
                if (safe != request.url.toString()) {
                    view.loadUrl(safe)
                    return true
                }
                return false
            }
        }
    }

    fun navigate(rawUrl: String): Boolean {
        val safe = BrowserUrlPolicy.normalize(rawUrl) ?: return false
        webView.post {
            pageLoading = true
            synchronized(pendingLoads) { pendingLoads.clear() }
            webView.loadUrl(safe)
        }
        return true
    }

    fun navigateAndWait(rawUrl: String, timeoutSeconds: Long = 55): String {
        val safe = BrowserUrlPolicy.normalize(rawUrl) ?: return "الرابط مرفوض. المسموح HTTP وHTTPS فقط."
        val latch = CountDownLatch(1)
        var loadedUrl = safe
        webView.post {
            synchronized(pendingLoads) {
                pendingLoads.add { url -> loadedUrl = url; latch.countDown() }
            }
            pageLoading = true
            webView.loadUrl(safe)
        }
        return if (latch.await(timeoutSeconds, TimeUnit.SECONDS)) {
            "تم تحميل الصفحة: $loadedUrl"
        } else {
            "انتهت مهلة تحميل الصفحة بعد $timeoutSeconds ثانية. الصفحة الحالية: ${currentUrl()}. استخدم الانتظار أو اقرأ الصفحة مرة أخرى؛ لا تترك المهمة فورًا."
        }
    }

    fun readPage(callback: (String) -> Unit) {
        webView.post {
            if (pageLoading) synchronized(pendingReads) { pendingReads.add(callback) }
            else extractPageText(callback)
        }
    }

    fun readPageBlocking(timeoutSeconds: Long = 35): String {
        val latch = CountDownLatch(1)
        var page = ""
        readPage { page = it; latch.countDown() }
        return if (latch.await(timeoutSeconds, TimeUnit.SECONDS)) page
        else "مهلة القراءة انتهت بينما الصفحة ما زالت تتحمل. انتظر قليلًا ثم اقرأها مرة أخرى."
    }

    fun executeJavaScript(script: String, timeoutSeconds: Long = 15): String {
        val latch = CountDownLatch(1)
        var result = "لم يصل رد من الصفحة."
        webView.post {
            try {
                webView.evaluateJavascript(script) { encoded ->
                    result = try { JSONTokener(encoded ?: "null").nextValue()?.toString().orEmpty() }
                    catch (_: Exception) { encoded.orEmpty() }
                    latch.countDown()
                }
            } catch (e: Exception) {
                result = "تعذر تنفيذ الإجراء: ${e.message}"
                latch.countDown()
            }
        }
        return if (latch.await(timeoutSeconds, TimeUnit.SECONDS)) result else "انتهت مهلة تنفيذ إجراء المتصفح."
    }

    fun click(target: String): String {
        val arg = org.json.JSONObject.quote(target)
        val script = """(function(){var q=$arg;var els=Array.from(document.querySelectorAll('button,a,label,select,input[type=button],input[type=submit],input[type=checkbox],input[type=radio],[role=button],[role=link]'));var el=q.startsWith('css:')?document.querySelector(q.slice(4)):null;var exact=els.find(e=>(e.innerText||e.value||e.getAttribute('aria-label')||e.title||'').trim().toLowerCase()===q.toLowerCase());el=el||exact||els.find(e=>(e.innerText||e.value||e.getAttribute('aria-label')||e.title||'').trim().toLowerCase().includes(q.toLowerCase()));if(!el)return 'لم أجد زرًا أو رابطًا مطابقًا لـ '+q;el.scrollIntoView({block:'center'});el.click();return 'تم الضغط على: '+(el.innerText||el.value||el.getAttribute('aria-label')||el.href||q);})()"""
        return executeJavaScript(script)
    }

    fun typeText(target: String, value: String): String {
        val q = org.json.JSONObject.quote(target)
        val v = org.json.JSONObject.quote(value)
        val script = """(function(){var q=$q;var v=$v;var els=Array.from(document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true],[role=textbox]'));var el=q.startsWith('css:')?document.querySelector(q.slice(4)):null;el=el||els.find(e=>(e.name||e.id||e.placeholder||e.getAttribute('aria-label')||e.getAttribute('role')||'').toLowerCase()===q.toLowerCase())||els.find(e=>(e.name||e.id||e.placeholder||e.getAttribute('aria-label')||'').toLowerCase().includes(q.toLowerCase()));if(!el)return 'لم أجد خانة كتابة باسم '+q;el.scrollIntoView({block:'center'});el.focus();if(el.isContentEditable){el.textContent=v;}else{var setter=Object.getOwnPropertyDescriptor(el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value').set;setter.call(el,v);}el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));return 'تم إدخال النص في '+(el.name||el.id||el.placeholder||q);})()"""
        return executeJavaScript(script)
    }

    fun selectOption(target: String, value: String): String {
        val q = org.json.JSONObject.quote(target)
        val v = org.json.JSONObject.quote(value)
        val script = """(function(){var q=$q;var v=$v;var els=Array.from(document.querySelectorAll('select'));var el=q.startsWith('css:')?document.querySelector(q.slice(4)):els.find(e=>(e.name||e.id||e.getAttribute('aria-label')||'').toLowerCase().includes(q.toLowerCase()));if(!el||el.tagName!=='SELECT')return 'لم أجد قائمة اختيار باسم '+q;var o=Array.from(el.options).find(x=>x.value.toLowerCase()===v.toLowerCase()||x.text.trim().toLowerCase()===v.trim().toLowerCase());if(!o)return 'القيمة المطلوبة غير موجودة في القائمة: '+v;el.value=o.value;el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));return 'تم اختيار '+o.text;})()"""
        return executeJavaScript(script)
    }

    fun pressEnter(target: String): String {
        val q = org.json.JSONObject.quote(target)
        val script = """(function(){var q=$q;var els=Array.from(document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true],[role=textbox]'));var el=q.startsWith('css:')?document.querySelector(q.slice(4)):els.find(e=>(e.name||e.id||e.placeholder||e.getAttribute('aria-label')||'').toLowerCase().includes(q.toLowerCase()));if(!el)return 'لم أجد خانة الكتابة';el.focus();['keydown','keypress','keyup'].forEach(t=>el.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true})));return 'تم إرسال Enter للخانة';})()"""
        return executeJavaScript(script)
    }

    fun scrollPage(direction: String, amount: Int = 650): String {
        val y = if (direction.equals("up", true)) -amount.coerceIn(100, 1800) else amount.coerceIn(100, 1800)
        return executeJavaScript("window.scrollBy({top:$y,behavior:'instant'});'تم تمرير الصفحة';")
    }

    fun inspectPage(): String = executeJavaScript("""(function(){return JSON.stringify({title:document.title,url:location.href,buttons:Array.from(document.querySelectorAll('button,[role=button],input[type=submit]')).slice(0,35).map(e=>(e.innerText||e.value||e.getAttribute('aria-label')||e.title||'').trim()).filter(Boolean),links:Array.from(document.querySelectorAll('a')).slice(0,35).map(e=>({text:(e.innerText||e.getAttribute('aria-label')||'').trim(),href:e.href})).filter(e=>e.text),fields:Array.from(document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true]')).slice(0,20).map(e=>({name:e.name,id:e.id,placeholder:e.placeholder,aria:e.getAttribute('aria-label'),type:e.type})),text:(document.body?.innerText||'').slice(0,6500)})})()""")
    fun currentUrl(): String = lastUrl.ifBlank { webView.url.orEmpty() }

    fun setDesktopMode(enabled: Boolean): String {
        if (desktopMode == enabled) return if (enabled) "وضع سطح المكتب مفعّل بالفعل." else "وضع الهاتف مفعّل بالفعل."
        desktopMode = enabled
        webView.post {
            if (mobileUserAgent == null) mobileUserAgent = webView.settings.userAgentString
            webView.settings.userAgentString = if (enabled) {
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            } else mobileUserAgent
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            val url = currentUrl()
            if (url.isNotBlank()) webView.loadUrl(url)
        }
        return if (enabled) "تم تفعيل وضع سطح المكتب وسيتم إعادة تحميل الصفحة." else "تم الرجوع لوضع الهاتف وسيتم إعادة تحميل الصفحة."
    }

    fun reload(): Boolean {
        webView.post { webView.reload() }
        return true
    }

    fun goBack() {
        webView.post { if (webView.canGoBack()) { pageLoading = true; webView.goBack() } }
    }

    private fun extractPageText(callback: (String) -> Unit) {
        webView.evaluateJavascript("(function(){return document.body ? document.body.innerText : '';})()") { encoded ->
            val decoded = try { JSONTokener(encoded ?: "null").nextValue()?.toString().orEmpty() }
            catch (_: Exception) { "" }
            callback(decoded.take(18000))
        }
    }
}
