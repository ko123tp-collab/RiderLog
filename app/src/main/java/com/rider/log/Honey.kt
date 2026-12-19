package com.rider.log

import org.json.JSONObject
import java.util.Calendar

/**
 * 꿀존 (2026-12-18 마스터 회의): 매일 06시 예약 작업이 만든 honey.json(요일×시각별 꿀존 최대 5곳)에서
 * 지금 요일·시각의 꿀존을 골라 안내. v4 색칠(heat)이 있으면 가장 가까운 진한 칸(2026-12-19), 없으면 "가는 시간 + 평소 대기"가 가장 짧은 곳.
 * 화면(지도 탭)은 JS가 같은 규칙으로 그리고, 여기서는 콜사 음성 안내만.
 */
object Honey {
    const val NEAR_M = 400.0        // 이미 꿀존 안이면 안내 안 함
    const val FAR_M = 3000.0        // 3km 넘으면 안내 안 함
    const val DETOUR = 1.3

    class Pick(val voice: String, val line: String)

    fun platform(raw: JSONObject): JSONObject? {
        val ps = raw.optJSONObject("platforms") ?: return null
        return ps.optJSONObject("baemin") ?: ps.keys().asSequence().firstOrNull()?.let { ps.optJSONObject(it) }
    }

    /** 가장 진한 칸(3단계) 안이라고 볼 거리: 칸 반쪽 대각선 + GPS 오차 */
    const val CORE_IN_M = 150.0

    fun pick(raw: String, lat: Double, lng: Double, now: Long, mps: Double): Pick? {
        val m = platform(JSONObject(raw)) ?: return null
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // 월=0 … 일=6 (analyze와 같음)
        val key = "%d-%02d".format(dow, cal.get(Calendar.HOUR_OF_DAY))
        val arr = m.optJSONObject("spots")?.optJSONArray(key) ?: return null
        pickCore(m, key, arr, lat, lng)?.let { return if (it === SILENT) null else it }   // 진한 칸 안 = 안내 안 함
        var best: JSONObject? = null
        var bestCost = Double.MAX_VALUE
        var bestDist = 0.0
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val d = Db.dist(lat, lng, s.getDouble("lat"), s.getDouble("lng"))
            if (i == 0 && d <= NEAR_M) return null
            val travel = d * DETOUR / mps.coerceAtLeast(1.0) / 60.0
            val cost = travel + s.optDouble("wait", 6.0)
            if (d <= FAR_M && cost < bestCost) { best = s; bestCost = cost; bestDist = d }
        }
        val b = best ?: return null
        if (bestDist <= NEAR_M) return null
        val km = "%.1f".format(bestDist / 1000.0)
        val label = b.optString("label")
        return Pick("콜이 뜸하네요. 지금 꿀존은 ${label}, ${km}킬로예요.", "🍯 꿀존: $label ${km}km · 평소 ${Math.round(b.optDouble("wait", 6.0))}분")
    }

    /**
     * 색칠 지도(v4 heat) 기준 안내 (2026-12-19): 단계 채점에서 가장 진한 칸(그 시각 상위 12칸)만 빨랐고(4.4 vs 7.9분/건)
     * 나머지 칸은 평소와 같아서, 진한 칸끼리는 비슷하다고 보고 **가장 가까운 진한 칸**으로 안내. 이름은 그 칸에서 가장 가까운 번호 꿀존.
     * 이미 진한 칸 안이면 안내 안 함. heat가 없거나(옛 파일) 3km 안에 진한 칸이 없으면 null → 옛 규칙.
     * 반환 Pick, 또는 진한 칸 안이면 SILENT.
     */
    private fun pickCore(m: JSONObject, key: String, spots: org.json.JSONArray, lat: Double, lng: Double): Pick? {
        val heat = m.optJSONObject("heat") ?: return null
        val g = heat.optJSONArray("grid") ?: return null
        val cells = heat.optJSONObject("slots")?.optJSONArray(key) ?: return null
        val la0 = g.getDouble(0); val ln0 = g.getDouble(1); val dla = g.getDouble(2); val dln = g.getDouble(3)
        var bd = Double.MAX_VALUE; var bla = 0.0; var bln = 0.0
        for (i in 0 until cells.length()) {
            val c = cells.getJSONArray(i)
            if (c.getInt(2) < 3) continue
            val cla = la0 + c.getInt(0) * dla; val cln = ln0 + c.getInt(1) * dln
            val d = Db.dist(lat, lng, cla, cln)
            if (d < bd) { bd = d; bla = cla; bln = cln }
        }
        if (bd == Double.MAX_VALUE || bd > FAR_M) return null
        if (bd <= CORE_IN_M) return SILENT
        var label = ""; var ld = Double.MAX_VALUE
        for (i in 0 until spots.length()) {
            val s = spots.getJSONObject(i)
            val d = Db.dist(bla, bln, s.getDouble("lat"), s.getDouble("lng"))
            if (d < ld) { ld = d; label = s.optString("label") }
        }
        val km = "%.1f".format(bd / 1000.0)
        val name = if (label.isNotEmpty()) label else "가까운 꿀존"
        return Pick("콜이 뜸하네요. 가장 가까운 꿀존 핵심은 ${name}, ${km}킬로예요.", "🍯 꿀존 핵심: $name ${km}km")
    }

    private val SILENT = Pick("", "")
}
