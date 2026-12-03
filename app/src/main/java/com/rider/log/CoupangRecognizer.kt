package com.rider.log

import java.util.Calendar

/**
 * 쿠팡이츠 배달 파트너(com.coupang.mobile.eats.courier) 화면 글자로 배달 단계를 자동 인식.
 * 2026-12-03 실제 운행 화면 기록(11:07~14:52, 완료 26건)으로 확인한 규칙:
 *  - 콜:   '주문 수락' 버튼 + '즉시배정'. '상세' 다음 = 가게 (묶음은 '주문 N건\n배달거리 Xkm' 다음에 가게 목록)
 *          콜 화면에는 배달료가 안 나옴 → 금액은 완료 때 기록
 *  - 수락: 같은 콜 화면에서 '주문 수락' 버튼만 사라짐, 또는 콜 가게가 픽업 화면에 나타남
 *  - 거절: '주문을 거절했습니다.' 안내, 또는 15분 안에 콜 가게가 픽업 화면에 안 나타남
 *  - 도착: 픽업 화면(주문번호 6자리) 버튼이 '매장 도착' → '밀어서 픽업 완료'
 *  - 픽업: 같은 주문번호가 '고객님께 배달중' 화면으로 바뀜
 *  - 완료: '<가게> 배달 완료\nN원' 안내. 안내를 놓쳤으면 (1) 내 수입 내역의 'N원\nHH:MM 완료 … 가게',
 *          (2) 인증 사진 뒤 주문이 사라졌는데 안내가 없으면, 메인 화면 '내수입 N￦' 이 늘어난 만큼을 그 배달 금액으로 보충
 */
class CoupangRecognizer {

    private class Offer(val key: String, val stores: List<String>, val note: String)
    private class Pending(val offer: Offer, val ts: Long)
    private class Done(val store: String?, val amount: Int?, val ts: Long, val code: String?)
    private class Unpaid(val code: String, val store: String?, val ts: Long)

    private var offer: Offer? = null
    private val pending = ArrayList<Pending>()

    private val phase = LinkedHashMap<String, String>()     // 주문번호 → GO(매장 가는 중) / AT(매장 도착) / DROP(배달 중)
    private val storeOf = HashMap<String, String>()   // 주문번호 → 가게
    private val codesOf = HashMap<String, MutableList<String>>() // 가게 → 진행 중 주문번호들 (같은 가게 여러 건)
    private val fired = HashSet<String>()             // "주문번호|종류" 한 번만
    private val delivered = ArrayList<Done>()

    // 완료 안내를 놓친 배달 보충용
    private var curDrop: String? = null
    private var photoCode: String? = null
    private var photoTs = 0L
    private val unpaid = ArrayList<Unpaid>()
    private var recorded = 0L        // 이 인식기가 기록한 완료 금액 합
    private var offset: Long? = null // 앱 '내수입' − recorded (운행 전 수입·프로모션 등)
    private val totalRe = Regex("^(?:내수입\\n)?([\\d,]+)￦$")

    private val codeRe = Regex("^(?=.*\\d)[0-9A-Z]{6}$")
    private val doneRe = Regex("^(.+?) 배달 완료(?:\\n([\\d,]+)원)?$")
    private val wonRe = Regex("^([\\d,]+)원$")
    private val distRe = Regex("배달거리 ([\\d.]+)\\s*km")
    private val multiRe = Regex("^주문 (\\d+)건")
    private val extraRe = Regex("([\\d,]+)원 할증")
    private val histRe = Regex("^([\\d,]+)원\\n(\\d{1,2}):(\\d{2}) 완료\\n.*?km\\n([^\\n]+)", RegexOption.DOT_MATCHES_ALL)
    private val skipAfterCode = setOf("[주소]", "복사", "배달목록", "신규 주문", "주문 번호", "매장 도착", "주소복사", "픽업", "고객님께 배달중")

    private fun num(s: String) = s.replace(",", "").toIntOrNull()

    private fun link(store: String, code: String) {
        val l = codesOf.getOrPut(store) { ArrayList() }
        if (code !in l) l.add(code)
    }

    /** 완료 안내에 번호가 없을 때: 그 가게로 배달 중인 번호가 하나면 그것, 여럿이면 지금 화면의 배달 중 번호, 모르면 null */
    private fun codeFor(store: String): String? {
        val dropping = codesOf[store].orEmpty().filter { phase[it] == "DROP" && delivered.none { d -> d.code == it } }
        if (dropping.size == 1) return dropping[0]
        val cd = curDrop
        if (dropping.size > 1 && cd != null && cd in dropping) return cd
        return null
    }

    /** 묶음 콜이면 ACCEPT 메모에 가게 목록을 남김 (콜 1번 = ACCEPT 1건) */
    private fun acceptNote(o: Offer): String? =
        if (o.stores.size > 1) o.note + " · 묶음:" + o.stores.joinToString("|") else null

    private fun deliver(sink: Recognizer.Sink, ts: Long, store: String?, amount: Int?, note: String?) {
        val code = Db.orderCode(note)
        delivered.add(Done(store, amount, ts, code))
        if (code != null) store?.let { codesOf[it]?.remove(code) }
        if (amount != null) recorded += amount
        if (store != null) unpaid.removeAll { it.store == store && kotlin.math.abs(it.ts - ts) < 3 * 60_000L }
        sink.autoEvent("DELIVER", ts, store, amount, note, null)
    }

    fun onScreen(nodes: List<Recognizer.N>, now: Long, sink: Recognizer.Sink) {
        val tx = nodes.map { it.t.trim() }.filter { it.isNotEmpty() }

        // ---------- 콜 ----------
        val isOffer = "주문 수락" in tx && ("즉시배정" in tx || tx.any { distRe.containsMatchIn(it) })
        if (isOffer) {
            val o = parseOffer(tx)
            val cur = offer
            if (o.stores.isNotEmpty() && (cur == null || cur.key != o.key)) {
                if (cur != null) pending.add(Pending(cur, now))
                offer = o
                sink.autoEvent("OFFER", now, o.stores.first(), null, o.note, null)
            }
            return
        }
        val rejectedMsg = tx.any { it.contains("주문을 거절했습니다") }
        offer?.let { o ->
            offer = null
            when {
                // 수락하면 같은 콜 화면에서 '주문 수락' 버튼만 사라짐
                "즉시배정" in tx && "상세" in tx -> sink.autoEvent("ACCEPT", now, o.stores.first(), null, acceptNote(o), null)
                rejectedMsg -> sink.autoEvent("REJECT", now, o.stores.first(), null, "거절", null)
                else -> pending.add(Pending(o, now))
            }
        }
        if (rejectedMsg && pending.isNotEmpty() && now - pending.last().ts < 60_000) {
            val p = pending.removeAt(pending.size - 1)
            sink.autoEvent("REJECT", p.ts, p.offer.stores.first(), null, "거절", null)
        }

        // ---------- 주문 진행 (주문번호 기준) ----------
        var hdr = tx.indexOf("고객님께 배달중")
        val drop = hdr >= 0
        if (!drop) hdr = tx.indexOf("픽업")
        if (hdr >= 0) {
            var ci = -1
            for (k in hdr + 1 until minOf(tx.size, hdr + 5)) if (codeRe.matches(tx[k])) { ci = k; break }
            if (ci >= 0) {
                val code = tx[ci]
                if (!drop) {
                    val s = tx.getOrNull(ci + 1)
                    if (s != null && s !in skipAfterCode && !codeRe.matches(s)) {
                        storeOf[code] = s
                        link(s, code)
                    }
                    val store = storeOf[code]
                    // 콜 가게가 픽업 화면에 나타나면 그 콜은 수락한 것
                    if (store != null) {
                        val iter = pending.iterator()
                        while (iter.hasNext()) {
                            val p = iter.next()
                            if (store in p.offer.stores) {
                                sink.autoEvent("ACCEPT", p.ts, p.offer.stores.first(), null, acceptNote(p.offer), null)
                                iter.remove()
                            }
                        }
                    }
                    val sub = when {
                        "밀어서 픽업 완료" in tx -> "AT"
                        "매장 도착" in tx -> "GO"
                        else -> null
                    }
                    if (sub != null) {
                        if (sub == "AT" && phase[code] == "GO" && fired.add("$code|ARRIVE")) {
                            sink.autoEvent("ARRIVE", now, store, null, code, null)
                        }
                        phase[code] = sub
                    }
                } else {
                    if (storeOf[code] == null) {
                        val oi = tx.indexOf("주문 내역")
                        tx.getOrNull(oi + 1)?.takeIf { oi >= 0 }?.let { storeOf[code] = it }
                    }
                    storeOf[code]?.let { link(it, code) }
                    curDrop = code
                    val prev = phase[code]
                    if ((prev == "GO" || prev == "AT") && fired.add("$code|PICKUP")) {
                        sink.autoEvent("PICKUP", now, storeOf[code], null, code, null)
                    }
                    phase[code] = "DROP"
                }
            }
        }

        // ---------- 인증 사진 → 주문이 목록에서 사라짐 = 완료 (안내를 놓쳤을 때 대비) ----------
        if ("배달 완료 사진" in tx) {
            if (photoCode == null) curDrop?.let { photoCode = it; photoTs = now }
        } else photoCode?.let { pc ->
            val dropNow = if (drop && hdr >= 0) tx.getOrNull(hdr + 1)?.let { a -> if (codeRe.matches(a)) a else tx.getOrNull(hdr + 2) } else null
            val gone = (drop && dropNow != null && dropNow != pc) || (!drop && hdr >= 0) ||
                "온라인 상태입니다" in tx || "가까운 주문을 찾는 중" in tx
            if (gone && now - photoTs > 1500) {
                val st = storeOf[pc]
                if (delivered.none { it.code == pc || (it.code == null && it.store == st && it.ts >= photoTs - 60_000L) } && unpaid.none { it.code == pc }) unpaid.add(Unpaid(pc, st, photoTs))
                photoCode = null
                if (curDrop == pc) curDrop = null
            } else if (now - photoTs > 10 * 60_000L) photoCode = null
        }

        // 오래 안 나타난 콜은 거절(또는 시간 초과)로 정리
        val old = pending.iterator()
        while (old.hasNext()) {
            val p = old.next()
            if (now - p.ts > 15 * 60_000L) {
                sink.autoEvent("REJECT", p.ts, p.offer.stores.first(), null, "거절", null)
                old.remove()
            }
        }

        // ---------- 배달 완료 ----------
        for ((i, t) in tx.withIndex()) {
            val m = doneRe.find(t) ?: continue
            val store = m.groupValues[1].trim()
            val amount = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { num(it) }
                ?: tx.getOrNull(i + 1)?.let { wonRe.find(it) }?.let { num(it.groupValues[1]) }
                ?: continue
            val code = codeFor(store)
            // 같은 번호는 한 번만. 번호를 모르면 같은 가게·금액이 90초 안에 다시 읽힌 것만 중복
            if (code != null && delivered.any { it.code == code }) continue
            if (code == null && delivered.any { it.code == null && it.store == store && it.amount == amount && now - it.ts < 90_000L }) continue
            deliver(sink, now, store, amount, code)
        }

        // 내 수입 내역: 완료 안내를 놓친 배달 보충
        for (t in tx) {
            val m = histRe.find(t) ?: continue
            val amount = num(m.groupValues[1]) ?: continue
            val store = m.groupValues[4].trim()
            val cal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, m.groupValues[2].toInt())
                set(Calendar.MINUTE, m.groupValues[3].toInt())
                set(Calendar.SECOND, 30)
                set(Calendar.MILLISECOND, 0)
            }
            var ts = cal.timeInMillis
            if (ts > now + 5 * 60_000L) ts -= 24 * 3600_000L
            if (delivered.any { it.store == store && it.amount == amount && kotlin.math.abs(it.ts - ts) < 15 * 60_000L }) continue
            deliver(sink, ts, store, amount, HISTORY)
        }

        // 메인 화면 '내수입' 이 늘어난 만큼 = 안내를 놓친 배달 금액
        for (t in tx) {
            val m = totalRe.find(t) ?: continue
            val total = num(m.groupValues[1])?.toLong() ?: continue
            val off = offset
            val gap = if (off == null) 0L else total - recorded - off
            if (off != null && gap >= 500 && unpaid.isNotEmpty()) {
                val list = unpaid.toList()
                unpaid.clear()
                val each = gap / list.size
                list.forEachIndexed { k, u ->
                    val a = if (k == list.size - 1) gap - each * (list.size - 1) else each
                    deliver(sink, u.ts, u.store, a.toInt(), u.code + " · 추정") // 내수입 차액을 나눈 금액
                }
            }
            offset = total - recorded
            break
        }
        // 금액을 끝내 못 찾은 완료는 20분 뒤 금액 없이 기록 (건수라도 남김)
        unpaid.filter { now - it.ts > 20 * 60_000L }.forEach { u ->
            unpaid.remove(u)
            sink.autoEvent("DELIVER", u.ts, u.store, null, u.code, null)
        }

        if (delivered.size > 300) delivered.subList(0, 100).clear()
        if (phase.size > 300) {
            // 오래된 주문부터 100개 정리 (진행 중인 주문 상태는 남김)
            val gone = phase.keys.take(100).toSet()
            gone.forEach { phase.remove(it); storeOf.remove(it) }
            codesOf.values.forEach { it.removeAll(gone) }
            fired.removeAll { f -> f.substringBefore("|") in gone }
        }
    }

    private fun parseOffer(tx: List<String>): Offer {
        val start = tx.indexOf("상세").let { if (it >= 0) it + 1 else 0 }
        val stores = ArrayList<String>()
        var dist: String? = null
        var n = 1
        var extra: String? = null
        for (k in start until tx.size) {
            val t = tx[k]
            if (t == "주문 수락" || t == "기상할증" || t.startsWith("조건에") || t.startsWith("진행한 미션")) break
            val d = distRe.find(t)
            if (d != null) dist = d.groupValues[1]
            val mm = multiRe.find(t)
            if (mm != null) n = mm.groupValues[1].toIntOrNull() ?: 1
            if (d != null || mm != null || t.contains("할증") || t.contains("지원금")) continue
            stores.add(t)
        }
        tx.forEach { t -> extraRe.find(t)?.let { extra = it.groupValues[1] } }
        val note = buildString {
            append("쿠팡")
            if (n > 1) append(" ${n}건")
            dist?.let { append(" · ${it}km") }
            extra?.let { append(" · 할증 ${it}원") }
        }
        return Offer(stores.joinToString("|"), stores, note)
    }

    companion object {
        /** 내 수입 내역으로 보충한 완료 표시 (TrackingService에서 중복 확인) */
        const val HISTORY = "내역"
    }
}
