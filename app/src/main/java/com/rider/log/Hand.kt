package com.rider.log

/**
 * 손이 비었나: 완료를 눌렀어도 **가는 길에 미리 수락해 둔 콜**이 남아 있으면 빈손이 아니다 (2026-12-23).
 * 콜사 안내(Experiment·Adventure)·비서의 빈 시간 대사(Secretary)가 같이 쓴다.
 *
 * 수락과 픽업, 픽업과 완료를 가게 이름으로 짝지어 남은 것이 있는지 본다. 오래된 것은 취소로 보고 뺀다 —
 * 개수만 비교하면 취소 한 건 때문에 그날 내내 '들고 있음'이 된다(12/19 픽업 25 · 완료 24).
 */
object Hand {
    /** 수락했는데 이만큼 픽업이 없으면 취소로 보고 안 셈 (앱이 배차 취소를 따로 인식하지 못함) */
    const val HOLD_MS = 60 * 60_000L
    /** 픽업했는데 이만큼 완료가 없으면 취소·기록 누락으로 보고 안 셈 */
    const val CARRY_MS = 90 * 60_000L
    private const val LOOK_MS = 3 * 3600_000L
    private val BUNDLE = Regex(" · 묶음:(.+)$")

    /** note = 이벤트 메모(수락은 '가게 이름[ · 묶음:A|B]'), store = 가게 이름(픽업) */
    class E(val ts: Long, val type: String, val store: String? = null, val note: String? = null)

    private class A(val ts: Long, val name: String?, var picked: Boolean = false)

    /** 수락 한 건이 담은 가게 이름들. 이름을 모르면 [null] 한 건 */
    internal fun names(note: String?): List<String?> {
        val n = note ?: return listOf(null)
        BUNDLE.find(n)?.let { return it.groupValues[1].split("|") }
        return listOf(n.substringBefore(" · ").ifEmpty { null })
    }

    /** 완료(at) 뒤에도 들고 있는 게 있는가: 픽업한 배달이 남았거나, 미리 수락한 콜이 남았거나 */
    fun holding(evs: List<E>, at: Long, now: Long): Boolean = carrying(evs, at, now) || pendingAccept(evs, at, now)

    /** at 시각까지 픽업했지만 아직 완료하지 않은 배달이 있는가 */
    fun carrying(evs: List<E>, at: Long, now: Long): Boolean {
        val open = ArrayList<E>()
        for (e in evs.sortedBy { it.ts }) {
            if (e.ts > at) break
            if (e.ts < at - LOOK_MS) continue
            if (e.type == "PICKUP") open.add(e)
            else if (e.type == "DELIVER" && open.isNotEmpty())
                open.remove(open.firstOrNull { e.store != null && it.store == e.store } ?: open.first())
        }
        return open.any { now - it.ts < CARRY_MS }
    }

    /** at 시각까지 수락했지만 아직 픽업하지 않은 콜이 있는가. now = 그걸 묻는 시각(오래된 수락은 뺌) */
    fun pendingAccept(evs: List<E>, at: Long, now: Long): Boolean {
        val acc = ArrayList<A>()
        for (e in evs.sortedBy { it.ts }) {
            if (e.ts > at) break
            if (e.ts < at - LOOK_MS) continue
            when (e.type) {
                "ACCEPT" -> names(e.note).forEach { acc.add(A(e.ts, it)) }
                "PICKUP" -> {
                    val hit = acc.firstOrNull { !it.picked && e.store != null && it.name == e.store }
                        // 이름으로 못 찾으면 가장 오래된 수락. 단 같은 가게 수락이 이미 짝지어졌으면(한 가게 2건) 남의 콜을 지우지 않음
                        ?: if (e.store != null && acc.any { it.name == e.store }) null else acc.firstOrNull { !it.picked }
                    hit?.picked = true
                }
            }
        }
        return acc.any { !it.picked && now - it.ts < HOLD_MS }
    }
}
