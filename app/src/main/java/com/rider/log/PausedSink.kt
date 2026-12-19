package com.rider.log

import android.content.Context

/**
 * 일시정지·운행 밖 배민·쿠팡 기록 (2026-12-19 마스터): 수락·가게 도착·조리 완료·픽업·완료와 미션 진행만
 * 가장 최근 운행에 원래 시각 그대로 넣음(위치 없음 — GPS가 꺼져 있어서). 콜 배너·거절·흘림 같은 배차 연구 기록은 안 넣음
 * (쉬는 동안 뜬 콜까지 넣으면 콜사·흘림 분석이 꼬임). 중복 검사는 TrackingService.autoEvent와 같은 규칙.
 */
class PausedSink(private val ctx: Context, private val app: String) : Recognizer.Sink {
    companion object {
        val KEEP = setOf("ACCEPT", "ARRIVE", "READY", "PICKUP", "DELIVER")
    }

    override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {
        if (type !in KEEP) return
        try {
            val db = Db.get(ctx)
            val shift = db.lastShiftId() ?: return
            val window = if (type == "ACCEPT") 8_000L else 60_000L
            val dupKey = if (type == "ACCEPT") listOfNotNull(store, note).joinToString(" · ") else Db.orderCode(note)
            if (type != "READY" && db.hasNear(shift, type, ts, window, dupKey)) return
            if (type == "DELIVER" && db.isDupDeliver(shift, ts, amount, note)) return
            if (type == "DELIVER" && note == CoupangRecognizer.HISTORY) return   // 쿠팡 수입 내역 보충은 운행 중에만
            val storeId = if (store != null && type != "ACCEPT") db.storeByName(store) else null
            val n = if (type == "ACCEPT") listOfNotNull(store, note).joinToString(" · ").ifEmpty { null } else note
            db.addAutoEvent(shift, ts, type, null, null, storeId, amount, n, addr, app)
        } catch (e: Exception) {
        }
    }

    override fun autoEndShift() {}

    override fun mission(from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long) {
        try { Missions.upsert(ctx, app, from, to, tiers, prog, ts, "auto") } catch (e: Exception) {}
    }
}
