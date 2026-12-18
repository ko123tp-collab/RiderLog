package com.rider.log

import org.json.JSONObject
import java.util.Calendar

/**
 * 꿀존 (2026-12-18 마스터 회의): 매일 06시 예약 작업이 만든 honey.json(요일×시각별 꿀존 최대 5곳)에서
 * 지금 요일·시각의 꿀존을 골라, "가는 시간 + 거기서 평소 대기"가 가장 짧은 곳을 추천.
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

    fun pick(raw: String, lat: Double, lng: Double, now: Long, mps: Double): Pick? {
        val m = platform(JSONObject(raw)) ?: return null
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // 월=0 … 일=6 (analyze와 같음)
        val key = "%d-%02d".format(dow, cal.get(Calendar.HOUR_OF_DAY))
        val arr = m.optJSONObject("spots")?.optJSONArray(key) ?: return null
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
}
