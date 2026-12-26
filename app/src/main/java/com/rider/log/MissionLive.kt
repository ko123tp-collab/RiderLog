package com.rider.log

import android.content.Context
import org.json.JSONObject

/**
 * 운행 중 상단바용 미션 진행 (2026-12-26 마스터): 앱 화면을 안 열어도 센다.
 * 규칙은 화면(JS) missionCount()·missionState()와 같다 — 미션 시간대 안에 '수락'한 건이 완료되면 1건.
 * 건별 짝짓기는 records.js buildTrips()의 규칙을 옮긴 것이라, 그쪽을 바꾸면 같이 바꾼다. 읽기만 하고 아무것도 저장하지 않는다.
 */
object MissionLive {
    class E(val ts: Long, val type: String, val store: String?, val note: String?, val app: String?, val amount: Int?)

    class Trip(var store: String?, var code: String?) {
        val ev = HashMap<String, E>()
        var offer: E? = null
        fun last() = ev.filterKeys { it != "DELIVER" }.values.maxOfOrNull { it.ts } ?: 0L
        val start: Long get() = (ev["ACCEPT"] ?: ev["ARRIVE"] ?: ev["PICKUP"] ?: ev["DELIVER"])?.ts ?: 0L
    }

    private val CODE = Regex("^([A-Z0-9]{4}|(?=[0-9A-Z]*\\d)[0-9A-Z]{6})(?: · 추정)?$")
    private val BUNDLE = Regex(" · 묶음:(.+)$")
    private const val H = 3600_000L
    private val STEPS = setOf("ARRIVE", "READY", "PICKUP", "DELIVER")

    private fun code(e: E): String? = e.note?.let { CODE.find(it)?.groupValues?.get(1) }
    private fun nameOf(e: E): String? = e.store ?: if ((e.type == "ACCEPT" || e.type == "OFFER") && e.note != null) e.note.split(" · ")[0].ifEmpty { null } else null

    private class Bundle(val accept: E, val stores: List<String>, val used: ArrayList<String?>)

    internal fun trips(evs: List<E>): List<Trip> {
        val trips = ArrayList<Trip>()
        val open = ArrayList<Trip>()
        val bundles = ArrayList<Bundle>()
        var lastOffer: E? = null
        fun laterDeliver(i: Int, c: String) = (i + 1 until evs.size).any { evs[it].type == "DELIVER" && code(evs[it]) == c }
        for ((i, e) in evs.withIndex()) {
            when (e.type) {
                "OFFER" -> { lastOffer = e; continue }
                "REJECT" -> { lastOffer = null; continue }
                "ACCEPT" -> {
                    val off = lastOffer?.takeIf { e.ts - it.ts < 90_000L }
                    val t = Trip(nameOf(e) ?: off?.let { nameOf(it) }, null)
                    t.ev["ACCEPT"] = e; t.offer = off
                    e.note?.let { BUNDLE.find(it) }?.let { bundles.add(Bundle(e, it.groupValues[1].split("|"), arrayListOf(t.store))) }
                    trips.add(t); open.add(t); lastOffer = null; continue
                }
            }
            if (e.type !in STEPS) continue
            val c = code(e)
            val nm = nameOf(e)
            open.removeAll { val lt = it.last(); lt > 0 && e.ts - lt > 3 * H }
            val same = if (nm != null) open.filter { e.type !in it.ev && it.store == nm } else emptyList()
            var t: Trip?
            if (c != null && c.length == 6) {
                t = open.firstOrNull { it.code == c } ?: same.firstOrNull { it.code == null }
                if (t == null) {
                    t = Trip(nm, null); trips.add(t); open.add(t)
                    val b = if (nm != null) bundles.firstOrNull { nm in it.stores && nm !in it.used && e.ts - it.accept.ts < 3 * H } else null
                    if (b != null) { t.ev["ACCEPT"] = b.accept; b.used.add(nm) }
                }
            } else {
                t = (if (c != null) open.firstOrNull { it.code == c } else null)
                    ?: (if (e.type == "DELIVER") same.firstOrNull { "PICKUP" in it.ev } else null)
                    ?: same.firstOrNull { it.code == null || c == null }
                    ?: open.firstOrNull { e.type !in it.ev && (it.code == null || c == null) }
                if (t == null && e.type == "DELIVER")
                    t = open.filter { o -> "PICKUP" in o.ev && "DELIVER" !in o.ev && !(o.code?.let { laterDeliver(i, it) } ?: false) }.minByOrNull { it.ev["PICKUP"]!!.ts }
                if (t == null) { t = Trip(nm, null); trips.add(t); open.add(t) }
            }
            val tr: Trip = t
            tr.ev[e.type] = e
            if (tr.code == null && c != null) tr.code = c
            if (tr.store == null && nm != null) tr.store = nm
            if (e.type == "DELIVER") open.remove(tr)
        }
        return trips.filter { it.start > 0 }
    }

    /** 그 건의 수락 시각. 수락 기록이 없으면 60분 안의 같은 금액 콜, 그것도 없으면 첫 기록 시각 */
    private fun acceptTs(t: Trip, evs: List<E>): Long {
        t.ev["ACCEPT"]?.let { return it.ts }
        val s0 = t.start
        val fare = t.ev["DELIVER"]?.amount ?: return s0
        return evs.lastOrNull { it.ts <= s0 && it.type == "OFFER" && it.amount == fare && s0 - it.ts < H }?.ts ?: s0
    }

    /** (완료한 건수, 미션 시간에 수락해서 아직 들고 있는 건수) */
    internal fun count(evs: List<E>, from: Long, to: Long, app: String?, now: Long): Pair<Int, Int> {
        var done = 0
        var held = 0
        for (t in trips(evs)) {
            val at = acceptTs(t, evs)
            if (at < from || at >= to) continue
            val d = t.ev["DELIVER"]
            if (d != null) { if (app.isNullOrEmpty() || d.app == null || d.app == app) done++; continue }
            if (!app.isNullOrEmpty() && t.ev.values.any { it.app != null && it.app != app }) continue
            // 배차 취소를 따로 인식하지 못하므로 오래된 것은 뺌 (Hand와 같은 기준)
            val pk = t.ev["PICKUP"]
            if (if (pk != null) now - pk.ts < Hand.CARRY_MS else now - at < Hand.HOLD_MS) held++
        }
        return Pair(done, held)
    }

    class View(val lines: List<String>, val next: String?)

    /** 미션 한 개의 한 줄. 지금 보여 줄 게 없으면 null */
    internal fun line(m: JSONObject, own: Int, held: Int, now: Long, hide: Boolean): String? {
        val from = m.optLong("from"); val to = m.optLong("to")
        if (now < from) return null
        val off = if (m.has("prog")) m.optInt("prog") else null
        val n = if (off == null) own else if (m.optLong("progTs") >= to) off else maxOf(off, own)
        val a = m.optJSONArray("tiers") ?: return null
        val tiers = (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { Pair(it.optInt(0), it.optLong(1)) } }.sortedBy { it.first }
        if (tiers.isEmpty()) return null
        val got = tiers.lastOrNull { n >= it.first }
        val next = tiers.firstOrNull { n < it.first }
        val reward = if (hide || got == null) "" else " +" + "%,d".format(Math.round(got.second * (1 - Missions.TAX))) + "원"
        if (next == null) return if (now < to + 10 * 60_000L) "🎯 미션 완료!$reward" else null
        val left = next.first - n
        val word = if (got != null) "다음 단계까지 ${left}건" else "미션 ${left}건 남음"
        val h = minOf(held, left)
        if (now >= to) return if (h >= left) "🎯 $word · 들고 있는 것까지 인정돼요" else null // 못 깼으면 조용히 사라짐
        val hold = if (h <= 0) "" else if (h >= left) " · 들고 있는 것만 끝내면 돼요" else " (${h}건은 들고 있음, ${left - h}건 더)"
        return "🎯 $word$hold · ${TimeGoal.clock(to)}까지 (${TimeGoal.dur((to - now + 59_999L) / 60_000L)})"
    }

    fun view(ctx: Context, now: Long, hide: Boolean): View {
        val ds = Game.dayStart(now)
        val arr = Missions.between(ctx, ds - 24 * H, ds + 24 * H)
        val ms = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.sortedBy { it.optLong("from") }
        if (ms.isEmpty()) return View(emptyList(), null)
        val live = ms.filter { it.optLong("from") <= now && now < it.optLong("to") + 90 * 60_000L }
        val out = ArrayList<String>()
        if (live.isNotEmpty()) {
            // 화면은 그 미션이 있는 근무일 기록으로 센다
            for (m in live) {
                val f = Game.dayStart(m.optLong("from"))
                val (own, held) = count(events(ctx, f, f + 24 * H), m.optLong("from"), m.optLong("to"), m.optString("app"), now)
                line(m, own, held, now, hide)?.let { out.add(it) }
            }
        }
        val nx = ms.firstOrNull { it.optLong("from") > now }?.optLong("from")
        return View(out, nx?.let { "⏭ 다음 미션 ${TimeGoal.clock(it)} 시작 (${TimeGoal.dur((it - now + 59_999L) / 60_000L)} 뒤)" })
    }

    private fun events(ctx: Context, from: Long, to: Long): List<E> {
        val db = Db.get(ctx)
        val out = ArrayList<E>()
        val app = if (db.appReady) "e.app" else "NULL"
        db.readableDatabase.rawQuery(
            "SELECT e.ts, e.type, s.name, e.note, $app, e.amount FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<? AND e.type IN ('OFFER','REJECT','ACCEPT','ARRIVE','READY','PICKUP','DELIVER') ORDER BY e.ts, e.id",
            arrayOf(from.toString(), to.toString())
        ).use { c -> while (c.moveToNext()) out.add(E(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), if (c.isNull(5)) null else c.getInt(5))) }
        return out
    }
}
