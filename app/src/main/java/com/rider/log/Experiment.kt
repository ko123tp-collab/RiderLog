package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.random.Random

/**
 * 실험 퀘스트 (2026-12-17 명세 '실험 퀘스트 · 공략집', 개인용·지인용 같음)
 *
 * - 외곽 콜사: 운행 중(일시정지 아님), 들고 있는 배달 0건, 마지막 완료 뒤 5분 동안 새 수락이 없고, 그때 있는 동이 '외곽'.
 *   외곽/안쪽은 사람이 정한 목록이 아니라 analyze.py가 실험 시작 때 데이터로 만든 고정 목록(riderlog-data exp/current.json).
 * - 외곽 콜사마다 A(10분 안 가장 가까운 안쪽) / B(10분 안, 같은 요일 유형·시간대에 픽업이 가장 많던 안쪽)를 반반 무작위로 골라
 *   한 번만 음성 + 알림줄로 안내한다. 두 후보가 같은 곳이면 '단일 후보'(비교에서 뺌).
 * - 안내 뒤 10분 안에 목적지까지 거리가 절반 이상 줄거나 500m 안에 들면 '따름'.
 * - 기록은 events에 'EXP' 한 줄(메모 = JSON)만 남긴다. 배너·흘림·다음 콜·60분 수입·제외 사유 같은 측정은
 *   analyze.py --exp-report 가 원본 기록으로 계산한다(같은 계산을 두 곳에 두지 않음).
 * - 실험·공략집 파일: 개인용은 동기화 토큰으로 riderlog-data를 직접, 지인용은 보안 수신함 /report/list 안의 exp·playbook.
 */
object Experiment {
    const val START_MS = 5 * 60_000L          // 마지막 완료 뒤 5분 무수락
    const val MOVE_MAX_MIN = 10               // 10분 이내 목적지만
    const val FOLLOW_MS = 10 * 60_000L        // 안내 뒤 10분 안에
    const val FOLLOW_NEAR_M = 500.0
    const val DETOUR = 1.3                    // 직선 거리 × 1.3
    const val DEFAULT_MPS = 5.0               // GPS 평균 속도를 아직 모를 때 (시속 18km)
    const val XP_EPISODE = 1_000L
    const val XP_FOLLOW = 2_000L
    const val XP_JUDGED = 30_000L
    private const val PREFS = "experiment"
    private const val FETCH_MS = 30 * 60_000L
    private val JUDGED = setOf("확인됨", "틀림")
    private val ACTIVE = setOf("ACCEPT", "ARRIVE", "PICKUP")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------- 파일 받기 ----------------

    fun expJson(ctx: Context): JSONObject? = prefs(ctx).getString("exp", null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }
    /** 꿀존 (2026-12-18): 매일 06시 예약 작업이 만든 honey.json — 개인용은 riderlog-data, 지인용은 /report/list의 honey */
    fun honeyRaw(ctx: Context): String = prefs(ctx).getString("honey", null) ?: "{}"

    fun playbookJson(ctx: Context): JSONObject? = prefs(ctx).getString("playbook", null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }

    /** 30분에 한 번 (백그라운드 스레드에서 부를 것) */
    fun refresh(ctx: Context, force: Boolean = false) {
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() - p.getLong("fetched", 0L) < FETCH_MS) return
        p.edit().putLong("fetched", System.currentTimeMillis()).apply()
        try {
            var exp: String? = null
            var pb: String? = null
            var honey: String? = null
            if (BuildConfig.SHARE) {
                if (!Auth.approved(ctx)) return
                val r = Auth.signed(ctx, "GET", "/report/list")
                if (r.code !in 200..299) return
                val o = JSONObject(String(r.bytes))
                exp = o.optJSONObject("exp")?.toString()
                pb = o.optJSONObject("playbook")?.toString()
                honey = o.optJSONObject("honey")?.toString()
            } else {
                if (!Sync.configured(ctx)) return
                FriendReports.get(ctx, "exp/current.json").second?.let { exp = String(it) }
                FriendReports.get(ctx, "insights/playbook.json").second?.let { pb = String(it) }
                FriendReports.get(ctx, "honey/honey.json").second?.let { honey = String(it) }
            }
            val e = p.edit()
            exp?.let { if (JSONObject(it).has("id")) e.putString("exp", it) }
            pb?.let { if (JSONObject(it).has("items")) e.putString("playbook", it) }
            honey?.let { if (JSONObject(it).has("platforms")) e.putString("honey", it) }
            e.apply()
        } catch (e: Exception) {}
    }

    fun refreshAsync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        Thread { refresh(app, force) }.start()
    }

    // ---------------- 순수 계산 (시험 대상) ----------------

    class Cand(val lat: Double, val lng: Double, val dong: String, val label: String?, val wd: IntArray, val we: IntArray)
    class Pick(val cand: Cand, val min: Int)
    class Choice(val a: Pick?, val b: Pick?) {
        /** 두 후보가 같은 곳(또는 하나뿐)이면 비교에서 뺌 */
        val single: Boolean get() = a != null && b != null && a.cand === b.cand
    }

    fun cands(exp: JSONObject): List<Cand> {
        val arr = exp.optJSONArray("cand") ?: return emptyList()
        fun ints(a: JSONArray?) = IntArray(24) { a?.optInt(it) ?: 0 }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Cand(it.getDouble("lat"), it.getDouble("lng"), it.optString("dong"), it.optString("label", "").ifEmpty { null }, ints(it.optJSONArray("wd")), ints(it.optJSONArray("we")))
        }
    }

    /** 그 동이 외곽인가. 분류 대상 밖(목록에 없는 동, 강남·서초 격자 밖)은 외곽 */
    fun isOuter(exp: JSONObject, dong: String?): Boolean {
        if (dong == null) return true
        val d = exp.optJSONObject("dongs")?.optJSONObject(dong) ?: return true
        return d.optBoolean("outer", true)
    }

    fun travelMin(lat: Double, lng: Double, c: Cand, mps: Double): Int =
        Math.ceil(Db.dist(lat, lng, c.lat, c.lng) * DETOUR / mps.coerceAtLeast(1.0) / 60.0).toInt().coerceAtLeast(1)

    /** 같은 요일 유형(평일/주말)·시간대(지금 시 ±1시간) 픽업 수. 0이면 그 요일 유형 하루 전체, 그래도 0이면 둘 다 합 */
    fun score(c: Cand, weekend: Boolean, hour: Int): Int {
        val a = if (weekend) c.we else c.wd
        val w = (hour - 1..hour + 1).filter { it in 0..23 }.sumOf { a[it] }
        if (w > 0) return w * 10_000 + a.sum()
        if (a.sum() > 0) return a.sum()
        return 0
    }

    fun choose(cands: List<Cand>, lat: Double, lng: Double, mps: Double, weekend: Boolean, hour: Int): Choice {
        val near = cands.map { Pick(it, travelMin(lat, lng, it, mps)) }.filter { it.min <= MOVE_MAX_MIN }
        if (near.isEmpty()) return Choice(null, null)
        val a = near.sortedWith(compareBy<Pick> { it.min }.thenBy { Db.dist(lat, lng, it.cand.lat, it.cand.lng) }).first()
        val b = near.sortedWith(compareByDescending<Pick> { score(it.cand, weekend, hour) }
            .thenByDescending { it.cand.wd.sum() + it.cand.we.sum() }.thenBy { it.min }).first()
        return Choice(a, b)
    }

    /** 따름: 지금 거리가 처음의 절반 이하이거나 500m 안 */
    fun followed(d0: Double, dNow: Double): Boolean = dNow <= FOLLOW_NEAR_M || dNow <= d0 / 2

    class Ev(val id: Long, val ts: Long, val type: String, val store: String? = null, val note: String? = null)

    /**
     * 외곽 콜사 후보 시작: 마지막 완료(손이 빈 완료)와 콜사 시작 시각(완료와 지금 운행 시작 중 늦은 쪽 + 5분).
     * 조건이 안 되면 null. evs = 오늘 ACCEPT/ARRIVE/PICKUP/DELIVER 시간순, shiftStart = 열린 운행 시작
     */
    fun startOf(evs: List<Ev>, shiftStart: Long, now: Long): Pair<Ev, Long>? {
        val del = evs.lastOrNull { it.type == "DELIVER" } ?: return null
        if (evs.any { it.ts > del.ts && it.type in ACTIVE }) return null
        // 픽업한 묶음이 남았거나, 가는 길에 미리 수락해 둔 콜이 있으면 손이 빈 게 아님 (2026-12-23)
        if (Hand.holding(evs.map { Hand.E(it.ts, it.type, it.store, it.note) }, del.ts, now)) return null
        val st = maxOf(del.ts, shiftStart) + START_MS
        return if (now >= st) del to st else null
    }

    // ---------------- 20초마다 (TrackingService) ----------------

    /** 외곽 콜사를 실험으로 안내했는가 → 모험 기록의 13~18분 동네 안내를 건너뜀 (안쪽 콜사는 그대로) */
    fun outerFor(ctx: Context, lastDelId: Long): Boolean = prefs(ctx).getLong("outerDel", -1L) == lastDelId

    @Synchronized
    fun poll(ctx: Context, announce: (voice: String, line: String) -> Unit) {
        try { refresh(ctx) } catch (e: Exception) {}
        val db = Db.get(ctx)
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val shift = db.openShiftId()
        val shiftStart = db.openShiftStart()
        val evs = ArrayList<Ev>()
        db.readableDatabase.rawQuery(
            "SELECT e.id, e.ts, e.type, s.name, e.note FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<=? AND e.type IN ('ACCEPT','ARRIVE','PICKUP','DELIVER') ORDER BY e.ts, e.id",
            arrayOf((now - 12 * 3600_000L).toString(), now.toString())
        ).use { c -> while (c.moveToNext()) evs.add(Ev(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4))) }
        val pos = lastPos(ctx, now)

        // 진행 중인 에피소드: 따름 판정
        p.getString("cur", null)?.let { s ->
            val cur = try { JSONObject(s) } catch (e: Exception) { null }
            if (cur == null) { p.edit().remove("cur").apply(); return@let }
            val st = cur.getLong("st")
            val ended = shift == null || shift != cur.optLong("shift") || evs.any { it.type == "ACCEPT" && it.ts > cur.getLong("del") }
            if (!cur.has("ok") && cur.has("tlat")) {
                val dNow = pos?.let { Db.dist(it[0], it[1], cur.getDouble("tlat"), cur.getDouble("tlng")) }
                val ok = dNow != null && followed(cur.getDouble("d0"), dNow)
                if (ok || ended || now - cur.getLong("said") >= FOLLOW_MS) {
                    cur.put("ok", ok)
                    record(ctx, cur.optLong("shift"), now, pos, JSONObject().put("x", cur.getString("x")).put("k", "f").put("st", st).put("ok", if (ok) 1 else 0))
                }
            }
            if (ended || cur.has("ok") && now - st > 3 * 3600_000L) p.edit().remove("cur").apply()
            else p.edit().putString("cur", cur.toString()).apply()
            if (!ended) return
        }

        if (shift == null || shiftStart == null) return
        val (del, st) = startOf(evs, shiftStart, now) ?: return
        if (p.getLong("seenDel", -1L) == del.id) return
        p.edit().putLong("seenDel", del.id).apply()
        if (now - st > 2 * 60_000L) return // 앱이 늦게 켜져 이미 지난 콜사는 안 셈
        // 꿀존 안내 (2026-12-18, 끝난 외곽 실험 자리): 손 빈 지 5분, 거리까지 따져 가장 빨리 콜 받을 꿀존을 한 번
        if (pos != null) try {
            Honey.pick(honeyRaw(ctx), pos[0], pos[1], now, speedMps(ctx, now))?.let { h ->
                p.edit().putLong("outerDel", del.id).apply()   // 13~18분 동네 안내와 겹치지 않게
                announce(h.voice, h.line)
                return
            }
        } catch (e: Exception) {}
        val exp = expJson(ctx) ?: return
        if (pos == null) return
        val g = try { Atlas.grid(ctx) } catch (e: Exception) { return }
        val dong = g.cell(pos[0], pos[1])?.let { g.dong(it) }?.takeIf { it in g.names.indices }?.let { g.names[it] }
        if (!isOuter(exp, dong)) return // 안쪽 콜사: 기존 동네 안내 그대로

        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val weekend = cal.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
        val ch = choose(cands(exp), pos[0], pos[1], speedMps(ctx, now), weekend, cal.get(Calendar.HOUR_OF_DAY))
        val arm = when { ch.a == null -> "-"; ch.single -> "-"; Random.nextBoolean() -> "A"; else -> "B" }
        val pick = when (arm) { "A" -> ch.a; "B" -> ch.b; else -> ch.a }
        val note = JSONObject().put("x", exp.getString("id")).put("k", "s").put("st", st).put("arm", arm)
            .put("dong", dong ?: JSONObject.NULL).put("out", 1)
        if (ch.a == null) note.put("why", "none") else if (ch.single) note.put("why", "single")
        if (pick != null) note.put("to", pick.cand.dong).put("tlat", pick.cand.lat).put("tlng", pick.cand.lng).put("min", pick.min)
            .put("label", pick.cand.label ?: JSONObject.NULL)
        record(ctx, shift, now, pos, note)
        p.edit().putLong("outerDel", del.id).apply()
        if (pick == null) return // 10분 안 후보 없음: 안내 없이 기록만
        val d0 = Db.dist(pos[0], pos[1], pick.cand.lat, pick.cand.lng)
        val cur = JSONObject().put("x", exp.getString("id")).put("st", st).put("del", del.ts).put("shift", shift)
            .put("tlat", pick.cand.lat).put("tlng", pick.cand.lng).put("d0", d0).put("said", now)
        p.edit().putString("cur", cur.toString()).apply()
        val voice = "오늘 실험이에요. ${pick.cand.dong} 쪽으로 가 볼까요? ${pick.min}분 거리예요."
        val line = "🧪 실험 · ${pick.cand.dong} 쪽" + (pick.cand.label?.let { " ($it 근처)" } ?: "") + " · ${pick.min}분 거리"
        announce(voice, line)
    }

    private fun record(ctx: Context, shift: Long, ts: Long, pos: DoubleArray?, note: JSONObject) {
        Db.get(ctx).addAutoEvent(shift, ts, "EXP", pos?.get(0), pos?.get(1), null, null, note.toString())
    }

    fun lastPos(ctx: Context, now: Long): DoubleArray? {
        Db.get(ctx).readableDatabase.rawQuery("SELECT lat, lng FROM points WHERE ts<=? AND ts>=? ORDER BY ts DESC LIMIT 1",
            arrayOf(now.toString(), (now - 2 * 60_000L).toString())).use { c ->
            return if (c.moveToFirst()) doubleArrayOf(c.getDouble(0), c.getDouble(1)) else null
        }
    }

    /** 본인 GPS 평균 이동 속도(m/s): 최근 7일 점 사이 구간 중 시속 5~90km만. 하루 한 번 계산 */
    fun speedMps(ctx: Context, now: Long): Double {
        val p = prefs(ctx)
        val day = Money.dayKey(now)
        if (p.getString("spdDay", "") == day) return p.getFloat("spd", DEFAULT_MPS.toFloat()).toDouble()
        var dist = 0.0
        var ms = 0L
        var prev: DoubleArray? = null
        Db.get(ctx).readableDatabase.rawQuery("SELECT ts, lat, lng FROM points WHERE ts>=? ORDER BY ts", arrayOf((now - 7 * 86_400_000L).toString())).use { c ->
            while (c.moveToNext()) {
                val cur = doubleArrayOf(c.getLong(0).toDouble(), c.getDouble(1), c.getDouble(2))
                prev?.let { q ->
                    val dt = (cur[0] - q[0]).toLong()
                    if (dt in 1..60_000) {
                        val d = Db.dist(q[1], q[2], cur[1], cur[2])
                        val v = d / (dt / 1000.0)
                        if (v in 1.4..25.0) { dist += d; ms += dt }
                    }
                }
                prev = cur
            }
        }
        val v = if (ms >= 10 * 60_000L) dist / (ms / 1000.0) else DEFAULT_MPS
        p.edit().putString("spdDay", day).putFloat("spd", v.toFloat()).apply()
        return v
    }

    // ---------------- 경험치 · 화면 ----------------

    /** 실험 경험치: 외곽 콜사 기록마다 작은 XP, 따르면 추가, 공략집 항목이 판정되면 큰 XP(확인됨·틀림 같음) */
    fun xp(ctx: Context): Long {
        var s = 0L
        Db.get(ctx).readableDatabase.rawQuery("SELECT note FROM events WHERE type='EXP'", null).use { c ->
            while (c.moveToNext()) {
                val n = try { JSONObject(c.getString(0) ?: "{}") } catch (e: Exception) { continue }
                when (n.optString("k")) {
                    "s" -> s += XP_EPISODE
                    "f" -> if (n.optInt("ok") == 1) s += XP_FOLLOW
                }
            }
        }
        return s + judged(ctx).size * XP_JUDGED
    }

    /** 판정된 공략집 항목 id (한 번 판정되면 상태가 다시 바뀌어도 경험치는 그대로) */
    fun judged(ctx: Context): Set<String> {
        val p = prefs(ctx)
        val had = p.getStringSet("judged", emptySet()) ?: emptySet()
        val items = playbookJson(ctx)?.optJSONArray("items") ?: return had
        val now = HashSet(had)
        for (i in 0 until items.length()) {
            val x = items.optJSONObject(i) ?: continue
            val st = x.optString("status")
            if (st in JUDGED || (st == "판단 불가" && !x.isNull("exp") && x.optString("exp").isNotEmpty())) now.add(x.optString("id"))
        }
        if (now.size != had.size) p.edit().putStringSet("judged", now).apply()
        return now
    }

    /** 홈 실험 퀘스트 카드 */
    fun cardJson(ctx: Context): JSONObject {
        val o = JSONObject()
        val exp = expJson(ctx)
        val pb = playbookJson(ctx)
        if (exp == null) return o.put("ready", false)
        val id = exp.optString("id")
        o.put("ready", true).put("id", id).put("name", exp.optString("name")).put("target", exp.optInt("target", 15))
        var item: JSONObject? = null
        pb?.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optString("exp") == id }?.let { item = it } }
        val prog = item?.optJSONObject("progress")
        o.put("A", prog?.optInt("A") ?: 0).put("B", prog?.optInt("B") ?: 0).put("status", item?.optString("status") ?: "실험 중")
            .put("updated", pb?.optString("updated") ?: "")
        // 오늘 내 참여: 오늘 기록된 외곽 콜사 · 따른 횟수
        var n = 0; var f = 0
        Db.get(ctx).readableDatabase.rawQuery("SELECT note FROM events WHERE type='EXP' AND ts>=?", arrayOf(Game.dayStart(System.currentTimeMillis()).toString())).use { c ->
            while (c.moveToNext()) {
                val j = try { JSONObject(c.getString(0) ?: "{}") } catch (e: Exception) { continue }
                if (j.optString("x") != id) continue
                if (j.optString("k") == "s") n++ else if (j.optString("k") == "f" && j.optInt("ok") == 1) f++
            }
        }
        o.put("today", n).put("todayFollowed", f)
        o.put("xp", JSONObject().put("episode", XP_EPISODE).put("follow", XP_FOLLOW).put("judged", XP_JUDGED))
        return o
    }

    /** 도감 공략집: 공략집 + 이번 실험의 외곽·안쪽 목록 */
    fun playbookView(ctx: Context): String {
        val o = JSONObject()
        playbookJson(ctx)?.let { o.put("playbook", it) }
        expJson(ctx)?.let { e ->
            o.put("exp", JSONObject().put("id", e.optString("id")).put("name", e.optString("name")).put("started", e.optString("started"))
                .put("outer", e.optJSONArray("outer") ?: JSONArray()).put("inner", e.optJSONArray("inner") ?: JSONArray()))
        }
        return o.toString()
    }
}
