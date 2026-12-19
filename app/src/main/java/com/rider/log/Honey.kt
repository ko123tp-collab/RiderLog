package com.rider.log

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 꿀존 (2026-12-18 마스터 회의): 매일 06시 예약 작업이 만든 honey.json(요일×시각별 꿀존 최대 5곳 + v4 색칠 heat)에서
 * 지금 갈 꿀존을 골라 콜사 음성 안내(pick)와 '🍯 꿀존 길찾기' 버튼(target → navUri)에 씀. 지도 탭 그림은 JS(map-dex.js).
 *
 * 고치기 쉽게 (2026-12-19 마스터): 목적지 고르는 방식은 [MODE], 길찾기 앱은 [NAV_APP] 한 줄만 바꾸면 됨.
 */
object Honey {
    // ---------------- 바꾸기 쉬운 설정 ----------------
    enum class Mode { NEAREST_CORE, STAR }
    /** 목적지: NEAREST_CORE = 가장 가까운 진한 칸(3단계, 12/19 단계 채점에서 이 칸들만 빨랐음) / STAR = 가는 시간 + 평소 대기 최소(번호 꿀존) */
    val MODE = Mode.NEAREST_CORE
    /** 길찾기 앱: "kakao" (네이버지도는 나중에 navUri에 한 줄 추가) */
    const val NAV_APP = "kakao"
    const val CORE_LV = 3            // 진한 칸 = 3단계
    const val CORE_IN_M = 150.0      // 진한 칸 안이라고 볼 거리(칸 반쪽 대각선 + GPS 오차) → 안내·길찾기 안 함
    const val NEAR_M = 400.0         // STAR: 1번 꿀존 400m 안이면 안내 안 함
    const val FAR_M = 3000.0         // 3km 넘으면 안내 안 함 (길찾기 버튼은 거리 제한 없음)
    const val DETOUR = 1.3           // 가는 거리 = 직선 × 1.3

    class Pick(val voice: String, val line: String)

    /** 목적지. inside = 이미 진한 칸(또는 1번 꿀존) 안 */
    class Dest(val lat: Double, val lng: Double, val label: String, val distM: Double, val inside: Boolean)

    fun platform(raw: JSONObject): JSONObject? {
        val ps = raw.optJSONObject("platforms") ?: return null
        return ps.optJSONObject("baemin") ?: ps.keys().asSequence().firstOrNull()?.let { ps.optJSONObject(it) }
    }

    private fun slotKey(ts: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ts }
        val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // 월=0 … 일=6 (analyze와 같음)
        return "%d-%02d".format(dow, cal.get(Calendar.HOUR_OF_DAY))
    }

    private fun travelMin(distM: Double, mps: Double) = distM * DETOUR / mps.coerceAtLeast(1.0) / 60.0

    /** 그 시각 가장 가까운 진한 칸 → Dest (이름 = 그 칸에서 가장 가까운 번호 꿀존). heat 없으면 null */
    private fun nearestCore(m: JSONObject, key: String, lat: Double, lng: Double): Dest? {
        val heat = m.optJSONObject("heat") ?: return null
        val g = heat.optJSONArray("grid") ?: return null
        val cells = heat.optJSONObject("slots")?.optJSONArray(key) ?: return null
        val la0 = g.getDouble(0); val ln0 = g.getDouble(1); val dla = g.getDouble(2); val dln = g.getDouble(3)
        var bd = Double.MAX_VALUE; var bla = 0.0; var bln = 0.0
        for (i in 0 until cells.length()) {
            val c = cells.getJSONArray(i)
            if (c.getInt(2) < CORE_LV) continue
            val cla = la0 + c.getInt(0) * dla; val cln = ln0 + c.getInt(1) * dln
            val d = Db.dist(lat, lng, cla, cln)
            if (d < bd) { bd = d; bla = cla; bln = cln }
        }
        if (bd == Double.MAX_VALUE) return null
        return Dest(bla, bln, labelNear(m.optJSONObject("spots")?.optJSONArray(key), bla, bln), bd, bd <= CORE_IN_M)
    }

    private fun labelNear(spots: JSONArray?, la: Double, ln: Double): String {
        var label = ""; var ld = Double.MAX_VALUE
        if (spots != null) for (i in 0 until spots.length()) {
            val s = spots.getJSONObject(i)
            val d = Db.dist(la, ln, s.getDouble("lat"), s.getDouble("lng"))
            if (d < ld) { ld = d; label = s.optString("label") }
        }
        return label.ifEmpty { "꿀존 핵심" }
    }

    /** 번호 꿀존 중 가는 시간 + 평소 대기 최소 (옛 규칙, heat 없을 때도) */
    private fun star(m: JSONObject, key: String, lat: Double, lng: Double, mps: Double): Dest? {
        val arr = m.optJSONObject("spots")?.optJSONArray(key) ?: return null
        var best: Dest? = null
        var bestCost = Double.MAX_VALUE
        var first: Double? = null
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val d = Db.dist(lat, lng, s.getDouble("lat"), s.getDouble("lng"))
            if (i == 0) first = d
            if (d > FAR_M) continue
            val cost = travelMin(d, mps) + s.optDouble("wait", 6.0)
            if (cost < bestCost) { bestCost = cost; best = Dest(s.getDouble("lat"), s.getDouble("lng"), s.optString("label"), d, false) }
        }
        val b = best ?: return null
        val inside = (first ?: Double.MAX_VALUE) <= NEAR_M || b.distM <= NEAR_M
        return Dest(b.lat, b.lng, b.label, b.distM, inside)
    }

    private fun destAt(m: JSONObject, key: String, lat: Double, lng: Double, mps: Double): Dest? =
        when (MODE) {
            Mode.NEAREST_CORE -> nearestCore(m, key, lat, lng) ?: star(m, key, lat, lng, mps)
            Mode.STAR -> star(m, key, lat, lng, mps)
        }

    /**
     * 지금 갈 꿀존. 가는 동안 시각이 바뀌면(예: 21:55 출발, 10분 걸림) 도착 시각의 꿀존으로 다시 고름.
     * 길찾기 버튼과 음성 안내가 같은 함수를 씀.
     */
    fun target(raw: String, lat: Double, lng: Double, now: Long, mps: Double): Dest? {
        val m = platform(JSONObject(raw)) ?: return null
        val d0 = destAt(m, slotKey(now), lat, lng, mps) ?: return null
        if (d0.inside) return d0
        val arrive = now + (travelMin(d0.distM, mps) * 60_000).toLong()
        val k1 = slotKey(arrive)
        if (k1 == slotKey(now)) return d0
        return destAt(m, k1, lat, lng, mps) ?: d0
    }

    /** 콜사 음성 안내 (손 빈 지 5분). 이미 꿀존 안이거나 3km 넘으면 null */
    fun pick(raw: String, lat: Double, lng: Double, now: Long, mps: Double): Pick? {
        val d = target(raw, lat, lng, now, mps) ?: return null
        if (d.inside || d.distM > FAR_M) return null
        val km = "%.1f".format(d.distM / 1000.0)
        return Pick("콜이 뜸하네요. 가장 가까운 꿀존 핵심은 ${d.label}, ${km}킬로예요.", "🍯 꿀존 핵심: ${d.label} ${km}km · 알림 ▸ 꿀존 길찾기")
    }

    /** 길찾기 앱 주소. 카카오맵: 출발 = 현재 위치, 자동차 경로(카카오맵엔 이륜차 모드 없음, 카카오내비는 외부 호출 미지원 — 2026-12-19 확인) */
    fun navUri(d: Dest): String = when (NAV_APP) {
        else -> "kakaomap://route?ep=%.6f,%.6f&by=CAR".format(java.util.Locale.US, d.lat, d.lng)
    }

    /** 길찾기 앱이 없을 때 스토어 주소 */
    fun navStore(): String = when (NAV_APP) {
        else -> "market://details?id=net.daum.android.map"
    }
}
