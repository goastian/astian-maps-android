package org.astian.suite.maps.web

import android.content.Context
import android.net.Uri
import android.webkit.WebView
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.core.community.IncidentBox
import org.astian.suite.maps.core.traffic.LiveRoadAlerts
import javax.inject.Inject
import javax.inject.Singleton

/** A phone-local session. Never warmed before an explicit drive, never sent through the web app. */
@Singleton
class WebRoadAlertsFetcher @Inject constructor(@ApplicationContext context: Context) : HiddenWebView(context, "road-alerts", 90_000L) {
    private var query = ""
    private var documentReady = false
    internal val hasSession: Boolean get() = webView != null
    internal var pageLoads = 0
        private set
    internal var lastFetchMs = 0L
        private set
    internal var completedRequests = 0
        private set
    private val retryPrefs = context.getSharedPreferences("road_alert_retry", Context.MODE_PRIVATE)
    internal var lastHttpStatus: Int = retryPrefs.getInt("status", 0)
        private set
    val retryAtMs: Long get() = retryPrefs.getLong("after", 0)

    suspend fun cached(box: IncidentBox) = RoadAlertCache.read(context, box)

    suspend fun fetch(box: IncidentBox): List<Incident>? = session {
        if (!org.astian.suite.maps.ui.community.CommunityReports.driving.value ||
            !org.astian.suite.maps.ui.community.CommunityReports.enabled.value ||
            !org.astian.suite.maps.ui.community.CommunityReports.liveEnabled.value) return@session null
        if (org.astian.suite.maps.ui.GoogleFree.on.value) return@session null
        if (System.currentTimeMillis() < retryAtMs) {
            lastHttpStatus = retryPrefs.getInt("status", 0)
            return@session null
        }
        val cacheGeneration = RoadAlertCache.generation.get()
        val lat = (box.north + box.south) / 2
        val lng = (box.west + box.east) / 2
        val env = when {
            lat in 29.0..33.5 && lng in 34.0..36.0 -> "il"
            lat in 14.0..75.0 && lng in -170.0..-50.0 -> "na"
            else -> "row"
        }
        query = "https://www.waze.com/live-map/api/georss?top=${box.north}&bottom=${box.south}&left=${box.west}&right=${box.east}&env=$env&types=alerts,traffic"
        lastHttpStatus = 0
        val started = android.os.SystemClock.elapsedRealtime()
        val raw = request(25_000) { id ->
            withContext(Dispatchers.Main) {
                val view = webView
                if (documentReady && view != null) readAlerts(view, id) else {
                    pageLoads++
                    load("https://www.waze.com/live-map/", id)
                }
            }
        }
        lastFetchMs = android.os.SystemClock.elapsedRealtime() - started
        var retryAfter = 0L
        val result = if (raw.isNullOrBlank()) null else withContext(Dispatchers.Default) { runCatching {
            val result = org.json.JSONObject(raw)
            lastHttpStatus = result.optInt("status")
            retryAfter = org.astian.suite.maps.core.traffic.RoadAlertTiming.retryAfterMs(result.optString("retryAfter"), System.currentTimeMillis())
            if (lastHttpStatus in 200..299) LiveRoadAlerts.parse(result.getString("body")) else null
        }.onFailure {
            android.util.Log.w("AstianWeb","road-alerts: response parsing failed ${it.javaClass.simpleName}")
        }.getOrNull() }
        android.util.Log.d("AstianWeb","road-alerts: http=$lastHttpStatus duration=$lastFetchMs ms")
        val checkedAt = System.currentTimeMillis()
        if (result != null) {
            retryPrefs.edit().clear().apply()
            RoadAlertCache.write(context, org.astian.suite.maps.core.traffic.RoadAlertSnapshot(box, checkedAt, result), cacheGeneration)
        } else {
            val failures = (retryPrefs.getInt("failures", 0) + 1).coerceAtMost(4)
            val wait = maxOf(retryAfter, org.astian.suite.maps.core.traffic.RoadAlertTiming.intervalMs(failures, lastHttpStatus))
            retryPrefs.edit().putLong("after", checkedAt + wait).putInt("failures", failures).putInt("status", lastHttpStatus).apply()
        }
        completedRequests++
        result
    }

    suspend fun stop() = withContext(Dispatchers.Main) { reapNow() }

    override fun onReaped() { documentReady = false }

    override fun allowNavigation(url: Uri): Boolean = url.scheme == "https" && url.host == "www.waze.com"

    override fun configure(view: WebView) {
        org.astian.suite.maps.MainActivity.attachRoadAlertsView(view)
        val ua = android.webkit.WebSettings.getDefaultUserAgent(context).replace("; wv", "").replace("Version/4.0 ", "")
        view.settings.userAgentString = ua
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = true
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view,true)
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) {
            runCatching {
                val major = org.astian.suite.maps.core.data.google.BrowserHeaders.chromeMajor(ua) ?: return@runCatching
                val full = Regex("Chrome/([0-9.]+)").find(ua)?.groupValues?.get(1) ?: "$major.0.0.0"
                val brands = org.astian.suite.maps.core.data.google.BrowserHeaders.brands(
                    org.astian.suite.maps.core.data.google.BrowserHeaders.secChUaFor(major.toInt()),
                ).map { b -> androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand(b.name).setMajorVersion(b.major).setFullVersion(if (b.major == major) full else "${b.major}.0.0.0").build() }
                val arm = android.os.Build.SUPPORTED_ABIS.firstOrNull()?.contains("arm") == true
                val bits = if (android.os.Build.SUPPORTED_ABIS.firstOrNull()?.contains("64") == true) 64 else 32
                androidx.webkit.WebSettingsCompat.setUserAgentMetadata(view.settings,androidx.webkit.UserAgentMetadata.Builder()
                    .setBrandVersionList(brands).setFullVersion(full).setFormFactors(listOf("Mobile"))
                    .setPlatform("Android").setPlatformVersion(android.os.Build.VERSION.RELEASE)
                    .setArchitecture(if (arm) "arm" else "x86").setBitness(bits).setModel(android.os.Build.MODEL)
                    .setMobile(true).setWow64(false).build())
            }
        }
        view.settings.setGeolocationEnabled(false)
        // Provider console messages can contain the queried box. Keep those out of logcat.
        view.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean = true
        }
    }

    override fun onPageFinished(view: WebView, url: String?, requestId: String) {
        if (Uri.parse(url ?: "").host != "www.waze.com" || !isPending(requestId)) return
        documentReady = true
        readAlerts(view, requestId)
    }

    override fun onPageCommitVisible(view: WebView, url: String?, requestId: String) = onPageFinished(view, url, requestId)

    private fun readAlerts(view: WebView, requestId: String) {
        val endpoint = org.json.JSONObject.quote(query)
        val bridge = JsNames.bridge
        // The page owns its reCAPTCHA setup. Discover its public site key from the loaded script.
        view.evaluateJavascript("""
            (async function() {
              if (window._astianRoadRequest === '$requestId') return;
              window._astianRoadRequest = '$requestId';
              try {
                let runner, key;
                for (let i=0; i<40; i++) {
                  runner = window.grecaptcha && (window.grecaptcha.enterprise || window.grecaptcha);
                  const script = Array.from(document.scripts).find(s => /recaptcha\/(enterprise|api)\.js/.test(s.src));
                  key = script && new URL(script.src).searchParams.get('render');
                  if (runner && runner.execute && key && key !== 'explicit') break;
                  await new Promise(r => setTimeout(r, 250));
                }
                const headers = {'Accept':'application/json'};
                if (runner && runner.execute && key && key !== 'explicit') {
                  if (runner.ready) await new Promise(r => runner.ready(r));
                  headers['X-Recaptcha-Token'] = await runner.execute(key, {action:'api'});
                }
                const response = await fetch($endpoint, {headers, credentials:'include'});
                window.$bridge.onResult('$requestId', JSON.stringify({status:response.status,retryAfter:response.headers.get('Retry-After'),body:response.ok ? await response.text() : ''}));
              } catch (_) { window.$bridge.onResult('$requestId', JSON.stringify({status:-1,body:''})); }
            })();
        """.trimIndent(), null)
    }
}
