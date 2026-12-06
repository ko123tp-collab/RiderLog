package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 배달 미션 (배민 화면에서 자동으로 읽거나 목표 탭에서 직접 입력).
 * 규칙: 미션 시간대 안에 '수락'한 건이 완료되면 1건 (완료 시각은 상관없음). 건수는 화면(JS)이 기록으로 셈.
 * 보상은 보스·모험의 탑에만 더한다. 수입 합계·시급·정산표에는 넣지 않는다 (2026-12-06 마스터 결정).
 * 실수령으로 볼 때는 3.3%만 뗀다 (77원·고용보험은 안 뗌).
 */
object Missions {
    private const val PREFS = "missions"
    const val TAX = 0.033
    private const val KEEP_MS = 45L * 24 * 3600_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): JSONArray = try { JSONArray(prefs(ctx).getString("list", "[]")) } catch (e: Exception) { JSONArray() }

    private fun save(ctx: Context, arr: JSONArray) {
        val cut = System.currentTimeMillis() - KEEP_MS
        val out = JSONArray()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { if (it.optLong("to") >= cut) out.put(it) }
        prefs(ctx).edit().putString("list", out.toString()).apply()
    }

    @Synchronized
    fun upsert(ctx: Context, app: String, from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long, src: String) {
        if (to <= from) return
        val id = "$app|$from|$to"
        val arr = all(ctx)
        var idx = -1
        for (i in 0 until arr.length()) if (arr.optJSONObject(i)?.optString("id") == id) { idx = i; break }
        val o = if (idx >= 0) arr.getJSONObject(idx) else JSONObject().put("id", id).put("app", app).put("from", from).put("to", to).put("src", src)
        if (tiers.isNotEmpty()) o.put("tiers", JSONArray().apply { tiers.sortedBy { it.first }.forEach { put(JSONArray().put(it.first).put(it.second)) } })
        // 진행 건수는 줄지 않음 (옛 화면이 늦게 읽혀도 덮어쓰지 않게)
        if (prog != null && ts >= o.optLong("progTs") && prog >= o.optInt("prog", 0)) o.put("prog", prog).put("progTs", ts)
        if (idx >= 0) arr.put(idx, o) else arr.put(o)
        save(ctx, arr)
    }

    /** 목표 탭에서 직접 넣은 미션: {app, from, to, tiers:[[건수, 금액]]} */
    fun saveJson(ctx: Context, json: String) {
        val j = JSONObject(json)
        val t = j.optJSONArray("tiers") ?: JSONArray()
        val tiers = (0 until t.length()).mapNotNull { i -> t.optJSONArray(i)?.let { it.optInt(0) to it.optInt(1) } }.filter { it.first > 0 && it.second > 0 }
        if (tiers.isEmpty()) return
        upsert(ctx, j.optString("app", "baemin"), j.getLong("from"), j.getLong("to"), tiers, null, 0L, "manual")
    }

    @Synchronized
    fun delete(ctx: Context, id: String) {
        val arr = all(ctx)
        val out = JSONArray()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { if (it.optString("id") != id) out.put(it) }
        save(ctx, out)
    }

    /** 그 근무일 미션 목록 (서버로 보내는 하루 기록의 'missions'. 2026-12-06 승인, 없으면 항목 자체를 안 넣음) */
    fun between(ctx: Context, from: Long, to: Long): JSONArray {
        val out = JSONArray()
        val arr = all(ctx)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { if (it.optLong("from") in from until to) out.put(JSONObject(it.toString())) }
        return out
    }

    /** 화면(JS)이 기록으로 센 그날 보상 합계 (앱 금액 기준) */
    fun setBonus(ctx: Context, day: String, gross: Long) {
        prefs(ctx).edit().putLong("bonus_$day", maxOf(0L, gross)).apply()
    }

    /** 그날 미션 보상 (앱 금액). 화면이 센 값과 배민이 보여 준 진행 숫자로 달성한 값 중 큰 쪽 */
    fun bonusGross(ctx: Context, day: String): Long {
        var official = 0L
        val arr = all(ctx)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (Money.dayKey(o.optLong("from")) != day || !o.has("prog")) continue
            val prog = o.optInt("prog")
            val t = o.optJSONArray("tiers") ?: continue
            var best = 0L
            for (k in 0 until t.length()) t.optJSONArray(k)?.let { if (prog >= it.optInt(0)) best = maxOf(best, it.optLong(1)) }
            official += best
        }
        return maxOf(prefs(ctx).getLong("bonus_$day", 0L), official)
    }

    /** 보스·탑에 더하는 몫 (실수령 기준: 3.3%만 뗌) */
    fun bonusNet(ctx: Context, day: String): Long = Math.round(bonusGross(ctx, day) * (1 - TAX))
}
