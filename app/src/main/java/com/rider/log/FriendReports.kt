package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 개인용: 지인들에게 보낸 데일리 리포트 사본 보기 (2026-12-06).
 * 07:23 지인 리포트 예약 작업이 riderlog-data의 reports/<날짜>/<id 앞 6자리>.html 과 reports/index.json 에 사본을 남긴다.
 * 개인용 앱의 동기화 토큰(riderlog-data 읽기·쓰기)으로 읽으니 새 토큰·서버 변경이 없다.
 */
object FriendReports {
    private const val PREFS = "freport"
    /** 앱 안에서 여는 주소 (MainActivity가 가로채서 GitHub에서 받아 옴) */
    const val LOCAL = "https://ko123tp-collab.github.io/__freport/"
    private val PATH = Regex("\\d{4}-\\d{2}-\\d{2}/[A-Za-z0-9_-]{1,40}\\.html")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun available(ctx: Context) = !BuildConfig.SHARE && Sync.configured(ctx)

    internal fun get(ctx: Context, path: String): Pair<Int, ByteArray?> {
        val p = Sync.prefs(ctx)
        val repo = p.getString("repo", "") ?: ""
        val token = p.getString("token", "") ?: ""
        val c = (URL("https://api.github.com/repos/$repo/contents/$path").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github.raw")
            connectTimeout = 15000; readTimeout = 30000; useCaches = false
        }
        return try {
            val code = c.responseCode
            if (code in 200..299) code to c.inputStream.use { it.readBytes() } else code to null
        } finally { c.disconnect() }
    }

    fun fetch(ctx: Context): Boolean {
        if (!available(ctx)) return false
        return try {
            val (code, b) = get(ctx, "reports/index.json")
            if (code == 404) { prefs(ctx).edit().putString("list", "[]").putLong("fetched", System.currentTimeMillis()).apply(); return true }
            if (b == null) return false
            val arr = JSONObject(String(b)).optJSONArray("reports") ?: JSONArray()
            val out = JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .filter { PATH.matches(it.optString("path")) }
                .sortedWith(compareByDescending<JSONObject> { it.optString("date") }.thenBy { it.optString("alias") })
                .forEach {
                    // rider: 홈 '내 브리핑' 카드가 rider 'master'로 마스터 브리핑을 고름 (v140에서 빠져 카드가 안 떴음, 2026-12-19)
                    out.put(JSONObject().put("date", it.optString("date")).put("alias", it.optString("alias")).put("rider", it.optString("rider"))
                        .put("title", it.optString("title")).put("url", LOCAL + it.optString("path")))
                }
            prefs(ctx).edit().putString("list", out.toString()).putLong("fetched", System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) { false }
    }

    fun fetchAsync(ctx: Context, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread { fetch(app); done?.invoke() }.start()
    }

    /** 리포트 원본 HTML. 없거나 실패하면 null */
    fun html(ctx: Context, path: String): ByteArray? {
        if (!available(ctx) || !PATH.matches(path)) return null
        return try { get(ctx, "reports/$path").second } catch (e: Exception) { null }
    }

    fun infoJson(ctx: Context): String {
        val p = prefs(ctx)
        return JSONObject().put("available", available(ctx)).put("seen", p.getString("seen", ""))
            .put("fetched", p.getLong("fetched", 0L))
            .put("list", try { JSONArray(p.getString("list", "[]")) } catch (e: Exception) { JSONArray() }).toString()
    }

    fun setSeen(ctx: Context, date: String) {
        if (date > (prefs(ctx).getString("seen", "") ?: "")) prefs(ctx).edit().putString("seen", date).apply()
    }
}
