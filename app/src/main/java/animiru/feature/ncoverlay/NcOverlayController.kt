package animiru.feature.ncoverlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import animiru.domain.player.service.PlayerPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.domain.track.interactor.GetTracks

data class NcVideo(val id: String, val title: String, val comments: Int)

/**
 * ニコニコのコメントを透明なWebView上のniconicommentsで描く。
 * 検索・取得ロジックは assets/ncoverlay/main.js (ncoverlay-web/) が持ち、通信だけをここで代行する。
 */
@SuppressLint("SetJavaScriptEnabled")
class NcOverlayController(
    // Activityを掴まないようApplicationのcontextでWebViewを作る
    private val appContext: Context,
    private val client: OkHttpClient,
    private val prefs: PlayerPreferences,
    private val getTracks: GetTracks,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pageReady = false
    private val pendingJs = mutableListOf<String>()
    private var episodeJob: Job? = null

    private var animeId = -1L
    private var durationSec = 0

    /** ニコニコの検索に使う作品名 (話数は含まない) */
    var title by mutableStateOf("")
    var episodeNumber by mutableStateOf("")
        private set
    var results by mutableStateOf<List<NcVideo>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set

    /** null: 未読み込み */
    var loadedComments by mutableStateOf<Int?>(null)
        private set
    var offsetSec by mutableStateOf(0)
        private set

    private var autoLoad = false

    private var _webView: WebView? = null

    /** 表示するときに初めて作る */
    val webView: WebView
        get() = _webView ?: WebView(appContext).apply {
            // AndroidViewの既定はWRAP_CONTENTで、それだとページの高さが0pxになる
            layoutParams =
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.TRANSPARENT)
            isFocusable = false
            isClickable = false
            settings.javaScriptEnabled = true
            addJavascriptInterface(Bridge(), "NcoBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    pageReady = true
                    pendingJs.forEach { view.evaluateJavascript(it, null) }
                    pendingJs.clear()
                }
            }
            loadUrl("file:///android_asset/ncoverlay/index.html")
            _webView = this
        }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** WebViewの生成・操作はメインスレッドに限る */
    private fun js(script: String) {
        mainHandler.post {
            if (pageReady) webView.evaluateJavascript(script, null) else pendingJs += script
        }
    }

    /**
     * 話が変わったときに1回だけ呼ぶ。作品名を決め、autoSearchなら見つかった動画をすべて読み込む。
     */
    fun onEpisode(animeId: Long, sourceTitle: String, episodeNumber: String, durationSec: Int, autoSearch: Boolean) {
        this.animeId = animeId
        this.durationSec = durationSec
        this.episodeNumber = episodeNumber
        results = emptyList()
        clear()
        pendingAutoSearch = !autoSearch
        episodeJob?.cancel()
        episodeJob = scope.launch {
            title = resolveTitle(animeId, sourceTitle)
            if (autoSearch) search(autoLoad = true)
        }
    }

    private var pendingAutoSearch = false

    /** 非表示のまま始まった話で表示をオンにしたら、その話の自動検索を1回だけ行う */
    fun onEnabled() {
        if (!pendingAutoSearch) return
        pendingAutoSearch = false
        val job = episodeJob
        scope.launch {
            job?.join()
            search(autoLoad = true)
        }
    }

    /** 保存済みの作品名 → AniListの日本語タイトル → ソースの作品名 の順に使う */
    private suspend fun resolveTitle(animeId: Long, sourceTitle: String): String {
        prefs.ncOverlayTitle(animeId).get().takeIf { it.isNotBlank() }?.let { return it }
        return try {
            fetchNativeTitle(animeId, sourceTitle)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        } ?: sourceTitle
    }

    private suspend fun fetchNativeTitle(animeId: Long, sourceTitle: String): String? {
        val anilistId = getTracks.await(animeId)
            .firstOrNull { it.trackerId == ANILIST_TRACKER_ID }?.remoteId
        val query = "query(\$id:Int,\$search:String){Media(id:\$id,search:\$search,type:ANIME){title{native}}}"
        val variables = JSONObject().apply {
            if (anilistId != null) put("id", anilistId) else put("search", sourceTitle)
        }
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        val request = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val json = client.newCall(request).execute().use { JSONObject(it.body.string()) }
        return json.optJSONObject("data")?.optJSONObject("Media")?.optJSONObject("title")
            ?.optString("native")?.takeIf { it.isNotBlank() }
    }

    /** 手で検索したときは作品名をこの作品用に保存する */
    fun searchManually() {
        if (animeId != -1L) prefs.ncOverlayTitle(animeId).set(title)
        search(autoLoad = false)
    }

    private fun search(autoLoad: Boolean) {
        this.autoLoad = autoLoad
        busy = true
        val query = listOf(title, episodeNumber.takeIf { it.isNotEmpty() }?.let { "#$it" })
            .filterNotNull()
            .joinToString(" ")
        js("nco.search(${JSONObject.quote(query)}, $durationSec)")
    }

    fun load(ids: List<String>) {
        busy = true
        js("nco.load(${JSONArray(ids)})")
    }

    private fun clear() {
        loadedComments = null
        if (_webView != null) js("nco.clear()")
    }

    /** 表示中だけ呼ぶ。非表示にするときはplaying=falseで描画ループを止める */
    fun sync(timeSec: Double, playing: Boolean, speed: Double) {
        if (_webView != null) js("nco.sync($timeSec, $playing, $speed)")
    }

    fun setOffset(sec: Int) {
        offsetSec = sec
        js("nco.setOffset($sec)")
    }

    fun destroy() {
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        _webView?.destroy()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun fetch(id: Int, url: String, method: String, headers: String, body: String?) {
            scope.launch {
                val (status, text) = runCatching { request(url, method, headers, body) }
                    .getOrElse { 0 to "" }
                js("__ncoResolve($id, $status, ${JSONObject.quote(text)})")
            }
        }

        @JavascriptInterface
        fun onSearchResult(json: String) {
            val array = JSONArray(json)
            results = (0 until array.length()).map {
                val o = array.getJSONObject(it)
                NcVideo(o.getString("id"), o.getString("title"), o.optInt("comments"))
            }
            busy = false
            if (autoLoad && results.isNotEmpty()) load(results.map { it.id })
        }

        @JavascriptInterface
        fun onLoaded(json: String) {
            loadedComments = JSONObject(json).optInt("comments")
            busy = false
        }
    }

    private fun request(url: String, method: String, headers: String, body: String?): Pair<Int, String> {
        val httpUrl = url.toHttpUrlOrNull()
        // JSからの通信をニコニコのAPIだけに限る
        require(httpUrl != null && httpUrl.isHttps && httpUrl.host.endsWith("nicovideo.jp")) { "blocked: $url" }
        val h = JSONObject(headers).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
        val request = Request.Builder()
            .url(httpUrl)
            .headers(h.toHeaders())
            .method(method, body?.toRequestBody("application/json".toMediaType()))
            .build()
        return client.newCall(request).execute().use { it.code to it.body.string() }
    }

    companion object {
        // TrackerManagerでAnilistに割り当てられたID
        private const val ANILIST_TRACKER_ID = 2L
    }
}
