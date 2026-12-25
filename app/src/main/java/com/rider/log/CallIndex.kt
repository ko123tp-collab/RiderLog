package com.rider.log

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 지사 콜지수 (2026-12-25 마스터, 12/26부터 배포용도 — 주소·키를 넣은 사람만): 수집 Worker(worker/callindex.js)가 3분마다 모은 숫자를 운행 중에만 읽어
 * 상단바 아이콘 = 지수, 알림을 내리면 지수·운행 인원. 하루치는 개인용만 riderlog-data index/날짜.json 으로(Sync).
 */
object CallIndex {
    private const val PREFS = "callidx"
    const val STALE_MS = 10 * 60_000L        // 이보다 오래된 숫자는 지금 값처럼 보이지 않게 '–'
    private const val POLL_MS = 55_000L

    class Now(val ts: Long, val idx: Int, val riders: Int, val prev: Int?)

    @Volatile private var last: Now? = null
    @Volatile private var polledAt = 0L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun on(ctx: Context) = !prefs(ctx).getString("url", "").isNullOrBlank() && !prefs(ctx).getString("key", "").isNullOrBlank()

    fun stateJson(ctx: Context): String = JSONObject()
        .put("url", prefs(ctx).getString("url", "")).put("hasKey", !prefs(ctx).getString("key", "").isNullOrBlank()).toString()

    /** https 주소만 받음(키가 암호화 없이 나가지 않게). 키 칸이 비면 기존 키 유지. 저장했으면 true */
    fun set(ctx: Context, url: String, key: String): Boolean {
        val u = url.trim().trimEnd('/')
        if (u.isNotEmpty() && !u.startsWith("https://")) return false
        val e = prefs(ctx).edit().putString("url", u)
        if (key.isNotBlank()) e.putString("key", key.trim())
        e.apply(); last = null; polledAt = 0L
        return true
    }

    fun parse(body: String): Now? {
        val o = JSONObject(body).optJSONObject("latest") ?: return null
        return Now(o.getLong("ts"), o.getInt("idx"), o.getInt("riders"), if (o.isNull("prev")) null else o.getInt("prev"))
    }

    fun fresh(n: Now?, now: Long): Now? = n?.takeIf { now - it.ts <= STALE_MS }

    /** 운행 인원으로 본 콜지수 신뢰도 (20↑ 믿을만, 10~19 참고, 10미만 사람 적음) */
    private fun tag(riders: Int): String = when { riders < 10 -> "사람 적음"; riders < 20 -> "참고"; else -> "믿을만함" }

    /** 알림을 내렸을 때 한 줄. 화살표는 15분 전보다 3점 넘게 달라졌을 때만 */
    fun line(n: Now?, now: Long): String {
        val f = fresh(n, now) ?: return "콜지수 – · 새 숫자를 못 받고 있어요"
        val arrow = when { f.prev == null -> ""; f.idx - f.prev >= 3 -> " ↑"; f.idx - f.prev <= -3 -> " ↓"; else -> "" }
        return "콜지수 ${f.idx}$arrow · 운행 ${f.riders}명 · ${tag(f.riders)}"
    }

    /** 백그라운드 스레드에서 부를 것. 실패하면 이전 값을 두고, 10분이 지나면 저절로 '–' */
    fun poll(ctx: Context, now: Long = System.currentTimeMillis()): Now? {
        if (!on(ctx)) return null
        // 운행 시작 순간은 메인 스레드에서 알림을 만들므로 통신은 건너뜀(다음 갱신에서 읽음)
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper() && now - polledAt >= POLL_MS) {
            polledAt = now
            try { parse(get(ctx, "/latest"))?.let { last = it } } catch (e: Exception) {}
        }
        return last
    }

    private fun get(ctx: Context, path: String): String {
        val c = (URL(prefs(ctx).getString("url", "") + path).openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer " + prefs(ctx).getString("key", ""))
            instanceFollowRedirects = false; connectTimeout = 5000; readTimeout = 5000
        }
        try {
            if (c.responseCode != 200) throw Exception("콜지수 응답 ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** 상단바 아이콘: 신뢰도 글자+숫자(상단바는 색을 무시하니 글자로). 20↑ T, 10~19 N, 10미만/끊김 – */
    fun icon(n: Now?, now: Long): Icon {
        val f = fresh(n, now)
        val s = when {
            f == null -> "–"                 // 끊김(새 숫자 못 받음) 전용
            f.riders < 10 -> "L${f.idx}"      // 사람 적어 신뢰 낮음(Low) — 숫자는 보여줌
            f.riders < 20 -> "N${f.idx}"
            else -> "T${f.idx}"
        }
        val px = 96
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 88f }
        val w = p.measureText(s)
        if (w > px) p.textSize = p.textSize * px / w
        val fm = p.fontMetrics
        Canvas(bmp).drawText(s, px / 2f, px / 2f - (fm.ascent + fm.descent) / 2f, p)
        return Icon.createWithBitmap(bmp)
    }

    /** 최근 근무일의 하루치를 올림. 끝난 날은 한 번만. 콜지수 때문에 본 동기화가 실패하면 안 되니 부르는 쪽에서 감쌈 */
    fun export(ctx: Context, now: Long, put: (String, ByteArray) -> Boolean): Int {
        if (BuildConfig.SHARE || !on(ctx)) return 0
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)
        val done = HashSet(prefs(ctx).getStringSet("done", emptySet()) ?: emptySet())
        var n = 0
        for (back in 0..13) {
            val day = fmt.format(Date(now - 6 * 3600_000L - back * 86400_000L))
            if (day in done) continue
            val rows = JSONObject(get(ctx, "/day/$day")).optJSONArray("rows") ?: JSONArray()
            if (rows.length() > 0 && put("index/$day.json", JSONObject().put("date", day).put("rows", rows).toString().toByteArray())) n++
            if (back > 0) done.add(day)
        }
        prefs(ctx).edit().putStringSet("done", done.sortedDescending().take(30).toSet()).apply()
        return n
    }
}
