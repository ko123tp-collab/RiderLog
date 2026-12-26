package com.rider.log

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * 이번 주 권 내 수락률 — 운행 화면·알림줄에 실시간으로 (2026-12-09).
 * 배민은 2026-12-11부터 배민 화면 공식: 1 − 권 내 거절·취소 ÷ (완료 + 권 내 거절·취소). 거절 여유 = 완료 × 0.25 − 권 내 거절·취소.
 * 건수 프로모션을 받으려면 권 내 수락률(배민 80%)을 지켜야 해서, 다음 날 리포트가 아니라 지금 보여 준다.
 * 규칙은 tools/analyze.py 의 zone 계산과 같다:
 *  - 픽업지·도착지가 둘 다 권역 동 안이면 권 내, 하나라도 밖이면 권 외(거절해도 안 깎임), 모르면 판정 못 함
 *  - 배민 B마트·편의점·마트 콜은 제외
 *  - 배민은 00:00~05:59 콜 제외 (마스터 12/9. 쿠팡은 확인 전이라 그대로 셈)
 *  - 수락했는데 1시간 넘게 픽업·완료가 없으면 취소 의심 → 안 받은 것으로 셈
 *  - 주간 = 수요일 06:00부터
 * 픽업 동은 가게 좌표(가게 목록) → 강남·서초 격자, 없으면 가게 지점명. 도착 동은 콜 메모의 '(○○동)'.
 */
object AcceptRate {
    class Zone(val name: String, val platform: String, val dongs: Set<String>, val target: Double)

    /** 권역 목록 (riderlog-data config/zones.json 과 같게. 권역 이름은 법정동) */
    val ZONES = listOf(
        Zone("배민 강남A", "baemin", setOf("역삼동", "논현동", "삼성동", "신사동", "청담동", "압구정동"), 0.8),
        Zone("배민 서초A", "baemin", setOf("서초동", "방배동", "역삼동", "우면동", "양재동"), 0.8)
    )

    private const val WINDOW_MS = 120_000L
    private const val CANCEL_MS = 60 * 60_000L
    private val KST: TimeZone = TimeZone.getTimeZone("Asia/Seoul")
    private val EXEMPT = Regex("B마트|비마트|이마트|세븐일레븐|GS25|GS더프레시|지에스25|(^|\\s)CU(\\s|$)|씨유|미니스톱|홈플러스|롯데마트|마트")
    private val BMART = Regex("B마트|비마트")
    private val DROP = Regex("\\(([가-힣0-9]+동)\\)")
    private val BRANCH = mapOf(
        "양재" to "양재동", "대치" to "대치동", "한티" to "대치동", "역삼" to "역삼동", "논현" to "논현동", "압구정" to "압구정동",
        "청담" to "청담동", "삼성" to "삼성동", "신사" to "신사동", "도곡" to "도곡동", "개포" to "개포동", "서초" to "서초동",
        "방배" to "방배동", "반포" to "반포동", "잠원" to "잠원동", "우면" to "우면동", "일원" to "일원동", "수서" to "수서동"
    )
    private val BRANCH_RE = Regex("(?:강남|서울)?(" + BRANCH.keys.joinToString("|") + ")(?:\\d*동)?(?:역)?(?:본|직영|\\d+호)?점(?:\\s|$)")

    fun legal(n: String): String = n.replace(Regex("(\\d+|본)동$"), "동")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    /** 내 권역 (개인용 기본은 배민 강남A, 지인용은 설정에서 고름) */
    fun zone(ctx: Context): Zone? {
        val n = prefs(ctx).getString("zone", if (BuildConfig.SHARE) "" else "배민 강남A") ?: ""
        return ZONES.firstOrNull { it.name == n }
    }

    fun setZone(ctx: Context, name: String) { prefs(ctx).edit().putString("zone", name).apply() }

    /** 이번 주 시작 = 가장 최근 수요일 06:00 (KST) */
    fun weekStart(now: Long): Long {
        val c = Calendar.getInstance(KST)
        c.timeInMillis = now - 6 * 3600_000L
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val back = (c.get(Calendar.DAY_OF_WEEK) - Calendar.WEDNESDAY + 7) % 7
        c.add(Calendar.DAY_OF_MONTH, -back)
        return c.timeInMillis + 6 * 3600_000L
    }

    /** 오늘 근무일 시작 = 06:00 (새벽 6시 전이면 어제 06:00) */
    fun dayStart(now: Long): Long {
        val c = Calendar.getInstance(KST)
        c.timeInMillis = now - 6 * 3600_000L
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis + 6 * 3600_000L
    }

    private fun hourKst(ts: Long): Int { val c = Calendar.getInstance(KST); c.timeInMillis = ts; return c.get(Calendar.HOUR_OF_DAY) }

    internal class Ev(val ts: Long, val type: String, val name: String?, val note: String, val app: String?, val lat: Double? = null, val lng: Double? = null)

    internal fun events(d: SQLiteDatabase, from: Long, to: Long): List<Ev> {
        val sel = "SELECT e.ts, e.type, s.name, e.note, e.lat, e.lng%s FROM events e LEFT JOIN stores s ON s.id = e.store_id " +
            "WHERE e.ts >= ? AND e.ts < ? AND e.type IN ('OFFER','ACCEPT','REJECT','ARRIVE','PICKUP','DELIVER') ORDER BY e.ts"
        val out = ArrayList<Ev>()
        val c = try { d.rawQuery(sel.format(", e.app"), arrayOf(from.toString(), to.toString())) }
                catch (e: Exception) { d.rawQuery(sel.format(""), arrayOf(from.toString(), to.toString())) }
        c.use {
            while (it.moveToNext()) {
                val note = if (it.isNull(3)) "" else it.getString(3)
                val nm = if (!it.isNull(2)) it.getString(2) else note.substringBefore(" · ").trim().ifEmpty { null }
                out.add(Ev(it.getLong(0), it.getString(1), nm, note, if (it.columnCount > 6 && !it.isNull(6)) it.getString(6) else null,
                    if (it.isNull(4)) null else it.getDouble(4), if (it.isNull(5)) null else it.getDouble(5)))
            }
        }
        return out
    }

    private fun storeDongs(ctx: Context, d: SQLiteDatabase): Map<String, String> {
        val g = try { Atlas.grid(ctx) } catch (e: Exception) { return emptyMap() }
        val m = HashMap<String, String>()
        d.rawQuery("SELECT name, lat, lng FROM stores", null).use {
            while (it.moveToNext()) {
                val cell = g.cell(it.getDouble(1), it.getDouble(2)) ?: continue
                val k = g.dong(cell)
                if (k >= 0 && k < g.names.size) m.putIfAbsent(it.getString(0), legal(g.names[k]))
            }
        }
        return m
    }

    /** 결정: 같은 가게의 수락·거절이 2분 안 (묶음 콜은 가게마다 따로). OFFER를 시간순으로 돌며 부를 것 — 쓴 결정은 used에 넣음 */
    internal fun decision(evs: List<Ev>, i: Int, used: HashSet<Int>): Ev? {
        val o = evs[i]
        for (j in i + 1 until evs.size) {
            val x = evs[j]
            if (x.ts - o.ts > WINDOW_MS) break
            if ((x.type == "ACCEPT" || x.type == "REJECT") && j !in used && (x.name == null || o.name == null || x.name == o.name)) { used.add(j); return x }
        }
        return null
    }

    /** 수락률 제외 콜: B마트·배민스토어 표시 또는 가게 이름이 제외 규칙에 걸림 (지도 도착지 카드용) */
    internal fun exempt(store: String?, note: String): Boolean =
        EXEMPT.containsMatchIn(store ?: "") || note.contains("#B마트") || note.contains("#배민스토어")

    /** 콜 메모의 '(○○동)' → 법정동 */
    internal fun dropDong(note: String): String? = DROP.find(note)?.groupValues?.get(1)?.let { legal(it) }

    fun live(ctx: Context, now: Long = System.currentTimeMillis()): JSONObject {
        val z = zone(ctx)
        val out = JSONObject().put("zone", z?.name ?: JSONObject.NULL)
        val d = Db.get(ctx).readableDatabase
        // 오늘 시간당 완료 (근무일 06:00부터, 운행한 시간으로 나눔)
        val ds = dayStart(now)
        var workMs = 0L
        d.rawQuery("SELECT start_ts, end_ts FROM shifts WHERE (end_ts IS NULL OR end_ts > ?) AND start_ts < ?", arrayOf(ds.toString(), now.toString())).use {
            while (it.moveToNext()) workMs += maxOf(0L, (if (it.isNull(1)) now else minOf(now, it.getLong(1))) - maxOf(ds, it.getLong(0)))
        }
        var done = 0
        d.rawQuery("SELECT COUNT(*) FROM events WHERE type='DELIVER' AND ts >= ? AND ts < ?", arrayOf(ds.toString(), now.toString())).use { if (it.moveToFirst()) done = it.getInt(0) }
        out.put("todayDone", done).put("workMin", workMs / 60_000L)
        if (workMs >= 20 * 60_000L) out.put("perHour", Math.round(done * 3_600_000.0 / workMs * 10) / 10.0)
        if (z == null) return out

        val ws = weekStart(now)
        out.put("weekFrom", ws).put("target", Math.round(z.target * 100))
        val evs = events(d, ws, now + 1).filter { it.app == null || it.app == z.platform }
        val pickDong = storeDongs(ctx, d)
        val used = HashSet<Int>()
        var inA = 0; var inR = 0; var inC = 0; var outA = 0; var outR = 0; var unk = 0; var exempt = 0; var night = 0; var wait = 0
        // 콜 카드마다 (판정, 결정)을 구한 뒤, 같은 순간에 뜬 묶음 카드는 콜 하나로 합침 (2026-12-09 마스터: 묶음은 1건,
        // 한 곳이라도 권 외면 묶음 전체 권 외 — analyze.py zone_units와 같은 규칙, 앱엔 12/11 반영)
        class Card(val ts: Long, val cls: String, val kind: String)
        val cards = ArrayList<Card>()
        for ((i, o) in evs.withIndex()) {
            if (o.type != "OFFER") continue
            // 결정 기록이 없는 콜 (2026-12-11 마스터: 카드를 열었는데 수락·거절 없이 사라지면 배민은 거절로 셈 — '결정 없음'은 없음)
            // ① 같은 가게 카드가 90초 안에 또 뜬 것 = 같은 콜이 다시 그려진 것 → 안 셈 ② 그 가게 도착·픽업·완료가 있으면 수락(기록 누락)
            // ③ 인식기가 수락 확인을 기다리는 60분(Recognizer.PENDING_MS)이 지났으면 거절, 안 지났으면 결정 대기
            val dc0 = decision(evs, i, used)
            val inferred: String? = if (dc0 != null) null else when {
                o.name != null && evs.subList(0, i).any { it.type == "OFFER" && it.name == o.name && o.ts - it.ts in 1L..90_000L } -> continue
                o.name != null && evs.any { it.ts > o.ts && it.ts - o.ts < 3 * CANCEL_MS && (it.type == "PICKUP" || it.type == "DELIVER" || it.type == "ARRIVE") && it.name == o.name } -> "ACCEPT"
                now - o.ts < Recognizer.PENDING_MS -> { wait++; continue }
                else -> "REJECT"
            }
            val store = o.name ?: ""
            var kind = inferred ?: dc0!!.type
            val dts = dc0?.ts ?: o.ts
            if (kind == "ACCEPT" && now - dts > CANCEL_MS &&
                evs.none { it.ts > dts && it.ts - dts < 3 * CANCEL_MS && (it.type == "PICKUP" || it.type == "DELIVER" || it.type == "ARRIVE") && it.name == o.name && o.name != null }) kind = "CANCEL"
            val cls = if (z.platform == "baemin" && exempt(store, o.note)) "exempt" else {
                val pick = pickDong[store] ?: BRANCH_RE.find(store)?.groupValues?.get(1)?.let { BRANCH[it] }
                val drop = DROP.find(o.note)?.groupValues?.get(1)?.let { legal(it) }
                val a = pick?.let { it in z.dongs }
                val b = drop?.let { it in z.dongs }
                if (a == false || b == false) "out" else if (a == true && b == true) "in" else "unknown"
            }
            cards.add(Card(o.ts, cls, kind))
        }
        var k = 0
        while (k < cards.size) {
            var e = k + 1
            while (e < cards.size && cards[e].ts - cards[k].ts <= 2000) e++
            val u = cards.subList(k, e)
            k = e
            if (z.platform == "baemin" && hourKst(u[0].ts) < 6) { night++; continue }
            val cs = u.map { it.cls }
            val cls = when {
                "out" in cs -> "out"
                cs.all { it == "in" } -> "in"
                "exempt" in cs && cs.all { it == "in" || it == "exempt" } -> "exempt"
                else -> "unknown"
            }
            val kind = u.map { it.kind }.let { ks -> if ("ACCEPT" in ks) "ACCEPT" else if ("REJECT" in ks) "REJECT" else ks[0] }
            when {
                cls == "exempt" -> exempt++
                cls == "in" && kind == "ACCEPT" -> inA++
                cls == "in" && kind == "REJECT" -> inR++
                cls == "in" -> inC++
                cls == "out" && kind == "ACCEPT" -> outA++
                cls == "out" -> outR++
                else -> unk++
            }
        }
        val n = inA + inR + inC
        out.put("inAccept", inA).put("inReject", inR).put("inCancel", inC).put("outAccept", outA).put("outReject", outR)
            .put("unknown", unk).put("exempt", exempt).put("nightFree", night).put("waiting", wait)
        if (z.platform == "baemin") {
            // 배민 공식 (2026-12-11 배민 '거절률' 화면으로 확인): 거절률 = 권 내 거절·취소 ÷ (완료 + 권 내 거절·취소).
            // 완료는 권 외 완료·묶음 안 주문 하나하나까지 전부, B마트 완료·시간외(00~06시) 완료는 빠짐
            val done = evs.count { it.type == "DELIVER" && hourKst(it.ts) >= 6 && !BMART.containsMatchIn(it.name ?: "") }
            val bad = inR + inC
            out.put("done", done)
            if (done + bad > 0) {
                out.put("rate", Math.round((1 - bad.toDouble() / (done + bad)) * 1000) / 10.0)
                out.put("spare", Math.floor(done * (1 - z.target) / z.target + 1e-9).toInt() - bad)
            }
        } else if (n > 0) {
            out.put("rate", Math.round(inA * 1000.0 / n) / 10.0)
            out.put("spare", Math.floor(inA * (1 - z.target) / z.target + 1e-9).toInt() - inR - inC)
        }
        return out
    }

    /** 알림줄 한 줄: "권 내 수락 84% · 거절 여유 3 · 시간당 4.2건" */
    fun line(j: JSONObject, withPace: Boolean = true): String {
        val p = ArrayList<String>()
        if (j.has("rate")) p.add("권 내 수락 ${fmt(j.getDouble("rate"))}%" + (if (j.has("spare")) " · 거절 여유 ${j.getInt("spare")}" else ""))
        else if (!j.isNull("zone")) p.add("권 내 수락 아직 없음")
        if (withPace && j.has("perHour")) p.add("시간당 ${fmt(j.getDouble("perHour"))}건")
        return p.joinToString(" · ")
    }

    private fun fmt(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else String.format("%.1f", v)
}
