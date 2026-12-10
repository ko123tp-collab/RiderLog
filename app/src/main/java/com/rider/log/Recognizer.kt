package com.rider.log

/**
 * 배민커넥트(com.woowahan.bros) 화면 글자로 배달 단계를 자동 인식.
 * 2026-11-28 실제 운행 화면 기록으로 확인한 규칙:
 *  - 콜:   #신규배차_카드, '픽업지' 다음 = 가게, '배달료' 다음 = 금액, 'NN초' = 남은 시간
 *  - 수락: #신규배차_수락버튼 글자가 '배차 수락됨' 또는 '배달리스트에 추가되었습니다'
 *  - 거절/시간초과: 수락 없이 콜 카드가 사라짐 (남은 시간 3초 이하였으면 시간초과, '거절됨'이 보였으면 거절)
 *  - 2026-12-06 추가: 폰에 따라 '수락됨' 화면이 기록되지 않고 카드만 사라짐 → 바로 거절로 정하지 않고 보류.
 *    60분 안에 그 가게의 새 주문번호가 주문 화면에 뜨면 카드가 사라진 시각으로 수락, 안 뜨면 거절.
 *  - 묶음 콜('2건 모두 수락'): 픽업지마다 콜·수락·거절을 따로 남김
 *    2026-12-08: 묶음 콜 카드는 #신규묶음배차_카드 + #신규배차_모두수락버튼 (11/28부터 이 카드를 못 읽고 있었음).
 *    수락하면 확인 문구 없이 카드만 사라짐 → 보류 후 새 주문번호로 수락 확정
 *  - 2026-12-08 배차 연구용: 콜 알림 배너('신규배달 N건을 수락해주세요') 뜸 NOTIFY / 배차 켜기·끄기 DISPATCH_ON/OFF,
 *    콜 메모 끝에 표시(#바로·#대기N초, #조리완료, #할증:기상, #묶음N, #N초).
 *  - 2026-12-09 v113 흘림 판정: 콜 하나 = 40초(배너·카드 한 시계). 카드 남은 초로 콜 시작 시각을 맞춰
 *    같은 콜/새 콜을 가르고, 끝날 때까지 카드가 안 열린 콜만 LAPSE. v115: 게이지 촬영(배민은 캡처 금지 화면이라 불가) 대신
 *    배민커넥트 '[신규]' 푸시 알림 시각을 콜 시작으로. NOTIFY 메모 '+N초' = 알림 뒤 N초 만에 봄, 없음 = 배민 보던 중 뜸,
 *    '추정' = 다른 화면에서 돌아와 봤는데 알림 없음. LAPSE 메모 '늦게 봄' = 처음 봤을 때 남은 시간 3초 미만
 *    묶음 콜은 카드마다 자기 전달지를 붙임
 *  - 미션: '진행 배달미션' 카드 / 마이페이지 배달미션 목록 → Sink.mission (건수·금액 단계, 시간대, 배민 진행 숫자)
 *  - 도착: #ai-mode-delivery-status-cta-button 글자가 '가게 도착' → '픽업 완료'로 바뀜
 *  - 조리완료: 가게 상태 '조리완료' 표시
 *  - 픽업: 같은 버튼이 '픽업 완료' → '전달 완료'로 바뀜 (또는 '픽업 완료 되었습니다')
 *  - 완료: '배달완료' 창 + '배달료' 다음 금액
 */
class Recognizer {

    data class N(val id: String?, val t: String)

    /** 인식 결과를 받아 기록하는 쪽 (TrackingService) */
    interface Sink {
        fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?)
        fun autoEndShift()
        /** 배달 미션 화면을 읽었을 때 (tiers: 건수→금액, prog: 배민이 보여 준 진행 건수) */
        fun mission(from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long) {}
    }

    /** 카드가 수락 표시 없이 사라진 콜 (수락인지 거절인지 보류) */
    private class Pending(val store: String, val ts: Long, val addr: String?)
    private val pending = ArrayList<Pending>()
    /** 수락이 확인된 가게: 처음 뜨는 새 주문번호는 이 수락 몫 (보류 건과 헷갈리지 않게) */
    private val confirmed = ArrayList<Pair<String, Long>>()
    private val seenCodes = HashSet<String>()
    private var offerExtra: List<Triple<String, Int?, String?>> = emptyList()

    // 배차 연구 (2026-12-08)
    private val bannerRe = Regex("신규배달\\s*(\\d+)\\s*건을\\s*수락해주세요")
    private val bundleNRe = Regex("(\\d+)\\s*건\\s*모두\\s*수락")
    /**
     * 콜 하나 (2026-12-09 v113): 배너와 콜 카드는 한 시계 — 시작 + OFFER_WINDOW_MS 에 끝난다.
     * seen = 배너를 처음 본 시각, start = 콜이 실제로 뜬 시각('[신규]' 알림·카드 남은 초로 맞춤),
     * est = 다른 화면에서 돌아와 봤는데 알림이 없어 처음 본 시각으로 둔 콜, closed = 카드를 열었다 닫음(결정함)
     */
    private class Call(var start: Long, val seen: Long, val n: Int, var est: Boolean) {
        var opened = false
        var closed = false
        var notified = false
        val end get() = start + OFFER_WINDOW_MS
    }
    private var call: Call? = null
    private var bannerVisible = false
    private var bannerGone = 0L
    private var away = false
    /** 떠났다가 돌아와 배너 없는 배민 화면을 처음 본 시각 */
    private var returnedAt = 0L
    /** 최근 '[신규]' 푸시 알림 시각 (40초 동안 기억) */
    private val pushes = ArrayList<Long>()
    private var dispatchOn: Boolean? = null
    private var offerRejected = false
    private var lastMissionSig = ""

    // 콜 상태
    private var offerKey: String? = null
    private var offerAccepted = false
    private var offerLastSec = 99
    private var offerAddr: String? = null
    private val pickAddr = HashMap<String, String>()
    private val dropAddr = HashMap<String, String>()

    // 주문 진행 상태 (주문번호 또는 가게 이름 기준)
    private val lastCta = HashMap<String, String>()
    private val done = HashMap<String, MutableSet<String>>()
    private var loadingTs = 0L
    private var curStore: String? = null
    private var curOrder: String? = null
    private var lastDeliverTs = 0L
    private var endPopupTs = 0L

    private val fareRe = Regex("^([\\d,]+)\\s*원$")
    private val secRe = Regex("^(\\d+)\\s*초$")
    private val codeRe = Regex("^[A-Z0-9]{4}$")

    private fun idx(nodes: List<N>, id: String): Int = nodes.indexOfFirst { it.id == id }

    /** id가 붙은 버튼 바로 다음 글자 (로딩 중이면 "LOADING") */
    private fun textAfterId(nodes: List<N>, id: String): String? {
        val i = idx(nodes, id)
        if (i < 0) return null
        for (k in i + 1 until minOf(nodes.size, i + 3)) {
            val n = nodes[k]
            if (n.id == "react-button-loading-progress-img") return "LOADING"
            if (n.t.isNotBlank()) return n.t.trim()
        }
        return null
    }

    /** 라벨 글자 다음에 나오는 첫 글자 */
    private fun after(nodes: List<N>, label: String): String? {
        return afterList(nodes, label, 1).firstOrNull()
    }

    /** 라벨 다음에 나오는 글자들 (라벨과 같은 글자는 건너뜀) */
    private fun afterList(nodes: List<N>, label: String, n: Int): List<String> {
        val i = nodes.indexOfFirst { it.t.trim() == label }
        if (i < 0) return emptyList()
        val out = ArrayList<String>()
        for (k in i + 1 until minOf(nodes.size, i + 8)) {
            val t = nodes[k].t.trim()
            if (t.isNotBlank() && t != label) out.add(t)
            if (out.size >= n) break
        }
        return out
    }

    private val addrHint = Regex("(로|길|동|읍|면|리)\\s?\\d|\\d+\\s?(번지|호|층)|\\[주소\\]|(시|구)\\s")
    private fun looksAddr(s: String?): String? = s?.takeIf { addrHint.containsMatchIn(it) && it.length >= 4 }

    private fun fare(s: String?): Int? = s?.let { fareRe.find(it.trim())?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() }

    private fun once(key: String, type: String): Boolean = done.getOrPut(key) { HashSet() }.add(type)

    /** 라벨 글자가 나올 때마다 그다음 글자 (묶음 콜의 픽업지·배달료). 픽업지 뒤 '조리완료' 같은 표시는 건너뜀 */
    private fun afterAll(nodes: List<N>, label: String): List<String?> {
        val out = ArrayList<String?>()
        for (i in nodes.indices) if (nodes[i].t.trim() == label) {
            var v: String? = null
            for (k in i + 1 until minOf(nodes.size, i + 8)) { val t = nodes[k].t.trim(); if (t.isNotBlank() && t != label && t !in BADGES) { v = t; break } }
            out.add(v)
        }
        return out
    }

    /** 콜 카드의 가게 이름 ('조리완료'·'깨지기 쉬움' 표시는 가게가 아님).
     *  주문 상세를 미리 열어 본 화면이 카드와 같이 잡히면 카드가 뒤쪽이라 마지막 '픽업지'를 씀 */
    private fun pickStore(nodes: List<N>): String? = afterAll(nodes, "픽업지").lastOrNull()

    /** 콜 카드 맨 위 글자 (조리완료 같은 표시는 건너뜀): '배민배달'·'B마트'·'배민스토어'… */
    private fun cardTop(nodes: List<N>): String {
        val a = nodes.indexOfFirst { it.id == "신규배차_카드" || it.id == "신규묶음배차_카드" }
        if (a < 0) return ""
        for (k in a until minOf(nodes.size, a + 6)) {
            val t = nodes[k].t.trim()
            if (t.isBlank() || t == "조리완료" || t.startsWith("조리완료,")) continue
            return t
        }
        return ""
    }

    /** 회수 콜: 카드에 '회수' 글자가 있거나, 픽업지 글자가 주소이고 전달지 글자는 주소가 아님 (12/11) */
    private fun isRecall(nodes: List<N>, texts: List<String>): Boolean {
        if (nodes.any { it.id == "신규묶음배차_카드" }) return false
        val pk = pickStore(nodes) ?: return false
        val dr = after(nodes, "전달지") ?: return false
        if (looksAddr(dr) != null) return false
        val a = nodes.indexOfFirst { it.id == "신규배차_카드" }
        if (a >= 0 && texts.drop(a).any { it.contains("회수") && it != pk && it != dr }) return true
        return looksAddr(pk) != null
    }

    private fun accept(store: String, ts: Long, amount: Int?, addr: String?, sink: Sink) {
        sink.autoEvent("ACCEPT", ts, store, amount, null, addr)
    }

    /** 주문 화면에 처음 보는 주문번호가 떴을 때: 보류 중인 같은 가게 콜이면 수락으로 확정 */
    private fun newOrder(store: String, now: Long, sink: Sink) {
        val ci = confirmed.indexOfFirst { it.first == store }
        if (ci >= 0) { confirmed.removeAt(ci); return }
        val cur = offerKey?.substringBefore("|")
        if (!offerAccepted && cur == store) {
            offerAccepted = true
            accept(store, now, null, offerAddr, sink)
            return
        }
        val pi = pending.indexOfFirst { it.store == store }
        if (pi >= 0) { val p = pending.removeAt(pi); accept(p.store, p.ts, null, p.addr, sink) }
    }

    /** 60분 지나도 주문이 안 뜬 보류 콜은 거절로 (거절 시각은 카드가 사라진 때) */
    private fun flushPending(now: Long, all: Boolean, sink: Sink) {
        val iter = pending.iterator()
        while (iter.hasNext()) {
            val p = iter.next()
            if (all || now - p.ts > PENDING_MS) { sink.autoEvent("REJECT", p.ts, p.store, null, "거절", null); iter.remove() }
        }
        confirmed.removeAll { now - it.second > PENDING_MS }
    }

    private val gunRe = Regex("^(\\d+)\\s*건$")
    private val slashRe = Regex("^/\\s*(\\d+)$")
    private val numRe = Regex("^(\\d+)$")
    // '오늘 17:30 ~ 20:30', '12월 5일 23:30 ~ 12월 6일 02:30'
    private val winRe = Regex("(오늘|내일|(\\d{1,2})월\\s*(\\d{1,2})일)\\s*(\\d{1,2}):(\\d{2})\\s*~\\s*(?:(\\d{1,2})월\\s*(\\d{1,2})일\\s*)?(\\d{1,2}):(\\d{2})")

    /** 미션 화면: [N건, 금액원]… [/N, 진행] 시간대 순서로 한 묶음씩 */
    private fun readMissions(texts: List<String>, now: Long, sink: Sink) {
        val start = texts.indexOfFirst { it.contains("배달미션") }
        if (start < 0) return
        val progOk = texts.any { it == "진행 배달미션" }
        var tiers = ArrayList<Pair<Int, Int>>()
        var prog: Int? = null
        var sawSlash = false
        val sig = StringBuilder()
        val found = ArrayList<() -> Unit>()
        var i = start + 1
        while (i < texts.size) {
            val t = texts[i]
            val g = gunRe.find(t)
            if (g != null && i + 1 < texts.size) {
                val w = fare(texts[i + 1])
                if (w != null) {
                    // 앞 미션의 시간대를 못 읽고 다음 미션이 시작되면(진행 숫자까지 본 뒤) 새로 셈
                    if (sawSlash) { tiers = ArrayList(); prog = null; sawSlash = false }
                    tiers.add(g.groupValues[1].toInt() to w); i += 2; continue
                }
            }
            if (slashRe.matches(t)) sawSlash = true
            if (progOk && slashRe.matches(t) && i + 1 < texts.size) {
                numRe.find(texts[i + 1])?.let { prog = it.groupValues[1].toInt() }
            }
            val m = winRe.find(t)
            if (m != null && tiers.isNotEmpty()) {
                val c = java.util.Calendar.getInstance()
                c.timeInMillis = now
                when {
                    m.groupValues[1] == "내일" -> c.add(java.util.Calendar.DAY_OF_MONTH, 1)
                    m.groupValues[2].isNotEmpty() -> {
                        c.set(java.util.Calendar.MONTH, m.groupValues[2].toInt() - 1)
                        c.set(java.util.Calendar.DAY_OF_MONTH, m.groupValues[3].toInt())
                        if (c.timeInMillis - now > 60L * 24 * 3600_000L) c.add(java.util.Calendar.YEAR, -1)
                    }
                }
                c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
                c.set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[4].toInt()); c.set(java.util.Calendar.MINUTE, m.groupValues[5].toInt())
                val from = c.timeInMillis
                if (m.groupValues[6].isNotEmpty()) {
                    c.set(java.util.Calendar.MONTH, m.groupValues[6].toInt() - 1)
                    c.set(java.util.Calendar.DAY_OF_MONTH, m.groupValues[7].toInt())
                    if (c.timeInMillis < from - 24 * 3600_000L) c.add(java.util.Calendar.YEAR, 1)
                }
                c.set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[8].toInt()); c.set(java.util.Calendar.MINUTE, m.groupValues[9].toInt())
                var to = c.timeInMillis
                if (to <= from) to += 24 * 3600_000L
                val ti = tiers.sortedBy { it.first }; val pr = prog
                sig.append(from).append(ti).append(pr).append(';')
                found.add { sink.mission(from, to, ti, pr, now) }
                tiers = ArrayList(); prog = null; sawSlash = false
            }
            i++
        }
        if (found.isEmpty() || sig.toString() == lastMissionSig) return
        lastMissionSig = sig.toString()
        found.forEach { it() }
    }

    fun onScreen(nodes: List<N>, now: Long, sink: Sink) {
        val ids = nodes.mapNotNull { it.id }.toHashSet()
        val texts = nodes.map { it.t.trim() }

        // ---------- 운행 종료 연동 ----------
        if ("운행종료팝업_확인버튼" in ids) endPopupTs = now
        if ("start-work-button" in ids && endPopupTs > 0 && now - endPopupTs < 120_000) {
            endPopupTs = 0
            finishOffer(texts, now, sink)
            flushPending(now, true, sink)
            sink.autoEndShift()
            return
        }

        flushPending(now, false, sink)
        readMissions(texts, now, sink)

        // ---------- 콜 ----------
        val card = "신규배차_카드" in ids || "신규묶음배차_카드" in ids

        // ---------- 배차 켜기·끄기, 콜 알림 배너(흘리기) — 배차 연구 2026-12-08 ----------
        val on = if ("신규배차_끄기버튼" in ids) true else if ("신규배차_켜기버튼" in ids) false else null
        if (on != null && on != dispatchOn) { sink.autoEvent(if (on) "DISPATCH_ON" else "DISPATCH_OFF", now, null, null, null, null); dispatchOn = on }
        trackBanner(texts.firstNotNullOfOrNull { bannerRe.find(it)?.groupValues?.get(1)?.toIntOrNull() }, card, now, sink)

        if (card) {
            // 회수 콜(오배달·주소 오류, 12/11): 픽업지 자리에 고객 주소, 전달지 자리에 가게 이름 → 가게 = 전달지 글자, 주소 = 픽업지 글자
            val recall = isRecall(nodes, texts)
            val store = if (recall) after(nodes, "전달지") else pickStore(nodes)
            val amount = fare(afterAll(nodes, "배달료").lastOrNull())
            val sec = texts.firstNotNullOfOrNull { secRe.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            val btn = textAfterId(nodes, "신규배차_수락버튼") ?: textAfterId(nodes, "신규배차_모두수락버튼") ?: ""
            (if (recall) looksAddr(pickStore(nodes)) else looksAddr(after(nodes, "전달지")))?.let { offerAddr = it }
            val key = (store ?: "?") + "|" + (amount ?: 0)
            // 수락 직후 화면은 금액 자리에 다른 글자가 나와서, 가게가 같으면 같은 콜로 봄.
            // 묶음 콜은 '모두 수락'을 누르면 카드가 접히며 첫 카드만 남아 마지막 픽업지가 바뀜 → 같은 묶음의 가게면 같은 콜 (2026-12-09 실기기)
            val same = offerKey != null && (offerKey?.substringBefore("|") == store || offerExtra.any { it.first == store })
            if (!same && store != null) {
                finishOffer(texts, now, sink)
                offerKey = key
                offerAccepted = false
                offerRejected = false
                // 카드 맨 위 글자가 '배민…'이 아니어도(B마트·조리완료 표시가 먼저 오는 카드) 전달지가 메모에 들어가게 (12/11)
                val kindRaw = texts.firstOrNull { it.startsWith("배민") && it.contains("전달지") }
                    ?: texts.firstOrNull { it.contains("픽업지") && it.contains("전달지") }
                    ?: texts.firstOrNull { it.startsWith("배민") } ?: ""
                // 묶음 콜('N건 모두 수락'): 카드마다 가게·배달료·전달지·표시를 따로 (마지막 카드가 대표)
                val bundleN = texts.firstNotNullOfOrNull { bundleNRe.find(it)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { n -> n > 0 } }
                val bundle = bundleN != null || texts.any { it.contains("모두 수락") }
                val cards = cardParts(nodes)
                val wait = openCall(sec, now, sink)
                val head = if (wait >= 0) "#대기${wait / 1000}초" else "#바로"
                val cardTop = cardTop(nodes)
                fun tags(c: CardPart?) = listOfNotNull(
                    head,
                    when { cardTop.startsWith("B마트") -> "#B마트"; cardTop.startsWith("배민스토어") -> "#배민스토어"; else -> null },
                    if (recall && !bundle) "#회수" else null,
                    if (c?.ready == true) "#조리완료" else null,
                    c?.surge?.let { "#할증:$it" },
                    if (bundle) "#묶음${bundleN ?: cards.size}" else null,
                    sec?.let { "#${it}초" }
                ).joinToString(" ")
                val last = cards.lastOrNull()
                offerAddr = if (bundle) last?.addr ?: looksAddr(after(nodes, "전달지")) else if (recall) looksAddr(pickStore(nodes)) else looksAddr(after(nodes, "전달지"))
                // '배민배달' 카드와 같은 모양('…, 전달지, 주소 (○○동)'): 전달지가 안 붙은 '배민'이 아닌 카드는 따로 만듦. 회수 콜은 전달지 = 고객 주소
                val kind = when {
                    recall && !bundle -> "${cardTop.substringBefore(",").trim().ifEmpty { "배민배달" }}, 픽업지, ${store ?: "?"}, 전달지, ${offerAddr ?: "?"}"
                    kindRaw.contains("전달지") || kindRaw.startsWith("배민") -> kindRaw
                    offerAddr != null -> "${cardTop.substringBefore(",").trim().ifEmpty { "배달" }}, 픽업지, ${store ?: "?"}, 전달지, $offerAddr"
                    else -> kindRaw
                }
                val note0 = if (bundle) "배민묶음, 전달지, ${offerAddr ?: "?"} ${tags(last)}" else "$kind ${tags(last)}".trim()
                sink.autoEvent("OFFER", now, store, amount, note0, offerAddr)
                val extraCards = if (!bundle) emptyList() else cards.dropLast(1).filter { it.store != null && it.store != store }
                offerExtra = extraCards.map { Triple(it.store!!, it.fare, it.addr) }
                for (c in extraCards) sink.autoEvent("OFFER", now, c.store, c.fare, "배민묶음, 전달지, ${c.addr ?: "?"} ${tags(c)}", c.addr)
            }
            if (sec != null) offerLastSec = sec
            if (!offerAccepted && texts.any { it == "거절됨" }) offerRejected = true
            if (!offerAccepted && (btn.contains("수락됨") || texts.any { it.contains("배달리스트에 추가되었습니다") })) {
                offerAccepted = true
                sink.autoEvent("ACCEPT", now, store, amount, null, offerAddr)
                if (store != null) confirmed.add(store to now)
                for ((s2, a2, d2) in offerExtra) { accept(s2, now, a2, d2, sink); confirmed.add(s2 to now) }
            }
        } else if (offerKey != null) {
            finishOffer(texts, now, sink)
        }

        // ---------- 주문 진행 ----------
        after(nodes, "가게명")?.let { curStore = it }
        val ci = texts.indexOf("주문정보")
        if (ci >= 0) {
            for (k in ci + 1 until minOf(texts.size, ci + 4)) if (codeRe.matches(texts[k])) { curOrder = texts[k]; break }
        }
        after(nodes, "주문번호")?.let { if (codeRe.matches(it)) curOrder = it }
        val key = curOrder ?: curStore

        // 이 화면에 주문번호와 가게명이 같이 보이면, 처음 보는 주문인지 확인 (보류 콜 수락 확정용)
        run {
            var code: String? = null
            if (ci >= 0) for (k in ci + 1 until minOf(texts.size, ci + 4)) if (codeRe.matches(texts[k])) { code = texts[k]; break }
            if (code == null) after(nodes, "주문번호")?.let { if (codeRe.matches(it)) code = it }
            val c = code
            // 콜을 받기 전에 주문 상세를 미리 열어 본 화면(카드나 '배차 수락' 버튼이 보임)은 빼고 셈
            val preview = card || texts.any { it == "배차 수락" || it == "배차수락" }
            val fs = after(nodes, "가게명")
            if (c != null && fs != null && !preview && seenCodes.add(c)) newOrder(fs, now, sink)
        }

        if (key != null) {
            // 가게 주소: '가게전화' 다음 = 가게 이름, 그다음 = 주소
            val pk = afterList(nodes, "가게전화", 2)
            if (pk.size == 2) looksAddr(pk[1])?.let { pickAddr[key] = it }
            // 전달지 주소: '고객연결' 다음, 또는 사진 화면의 주문번호 다음
            looksAddr(after(nodes, "고객연결"))?.let { dropAddr[key] = it }
            curOrder?.let { code -> looksAddr(after(nodes, code))?.let { if (texts.contains("주문번호")) dropAddr[key] = it } }
        }

        val cta = textAfterId(nodes, "ai-mode-delivery-status-cta-button")
        if (key != null && cta != null) {
            if (cta == "LOADING") {
                loadingTs = now
            } else {
                val prev = lastCta[key]
                val ts = if (now - loadingTs < 5000) loadingTs else now
                if (cta == "픽업 완료" && prev == "가게 도착" && once(key, "ARRIVE")) {
                    sink.autoEvent("ARRIVE", ts, curStore, null, curOrder, pickAddr[key])
                }
                if (cta == "전달 완료" && prev == "픽업 완료" && once(key, "PICKUP")) {
                    sink.autoEvent("PICKUP", ts, curStore, null, curOrder, pickAddr[key])
                }
                lastCta[key] = cta
            }
            if ((cta == "가게 도착" || cta == "픽업 완료") && texts.contains("조리완료") && once(key, "READY")) {
                sink.autoEvent("READY", now, curStore, null, curOrder, null)
            }
        }
        // '픽업 완료 되었습니다' 안내는 화면에 오래 남아서, 이 주문이 픽업 단계일 때만 인정
        if (key != null && lastCta[key] == "픽업 완료" && texts.any { it.contains("픽업 완료 되었습니다") } && once(key, "PICKUP")) {
            sink.autoEvent("PICKUP", now, curStore, null, curOrder, pickAddr[key])
            lastCta[key] = "전달 완료"
        }

        // ---------- 배달 완료 ----------
        if (texts.contains("배달완료") && now - lastDeliverTs > 20_000) {
            val amount = fare(after(nodes, "배달료"))
            if (amount != null) {
                lastDeliverTs = now
                if (key == null || once(key, "DELIVER")) sink.autoEvent("DELIVER", now, curStore, amount, curOrder, key?.let { dropAddr[it] } ?: offerAddr)
                curOrder = null
            }
        }
    }

    /** 콜 카드 한 장 (묶음이면 여러 장): 가게·배달료·전달지·조리완료·할증 표시 */
    private class CardPart(val store: String?, val fare: Int?, val addr: String?, val ready: Boolean, val surge: String?)

    private fun cardParts(nodes: List<N>): List<CardPart> {
        val starts = nodes.indices.filter { nodes[it].id == "신규배차_카드" || nodes[it].id == "신규묶음배차_카드" }
        return starts.mapIndexed { k, a ->
            val seg = nodes.subList(a, if (k + 1 < starts.size) starts[k + 1] else nodes.size)
            val t = seg.map { it.t.trim() }
            val pi = t.indexOf("프로모션")
            val surge = if (pi >= 0) t.drop(pi + 1).firstOrNull { it.isNotBlank() }?.takeIf { it.length <= 8 && fare(it) == null && it !in STOPS } else null
            CardPart(afterAll(seg, "픽업지").firstOrNull(), fare(afterAll(seg, "배달료").firstOrNull()), looksAddr(after(seg, "전달지")), t.any { it == "조리완료" }, surge)
        }
    }

    /**
     * 콜 알림 배너 (2026-12-09 v115: 게이지 촬영 대신 배민커넥트 '[신규]' 푸시 알림 시각).
     *  - 처음 본 배너 = 새 콜. 40초 안에 '[신규]' 알림이 있었으면 시작 = 알림 시각(메모 '+N초' = 알림 뒤 N초 만에 봄),
     *    없으면 시작 = 처음 본 시각(배민을 보던 중이면 메모 없음, 다른 화면에서 돌아와 봤으면 '추정')
     *  - 다른 앱·화면 꺼짐에서 돌아왔거나 3초 넘게 안 보이다 다시 보이면: 추적 중인 콜 시작보다 6초 넘게 뒤에 온 알림이 있으면 새 콜
     *    (앞 콜은 안 열었으면 그 알림 시각에 흘림), 없으면 같은 콜. 결정한(열고 닫은) 콜 뒤의 배너는 새 콜
     *  - 흘림(LAPSE)은 화면이 아니라 시계로: 콜 끝 + 2초가 지나도록 카드가 안 열렸으면 끝 시각으로 확정 (tick)
     */
    private fun trackBanner(n: Int?, card: Boolean, now: Long, sink: Sink) {
        tick(now, sink)
        // 돌아와 배민을 3초 넘게 보는 중 → 그 뒤에 뜬 배너는 '배민 보는 중 뜬 배너'
        if (away) {
            if (returnedAt == 0L) { if (n == null) returnedAt = now }
            else if (now - returnedAt >= GONE_MS) { away = false; bannerGone = returnedAt; returnedAt = 0L }
        }
        if (n == null) {
            if (bannerVisible) { bannerVisible = false; bannerGone = now }
            return
        }
        val c = call
        // 결정한(열고 닫은) 콜 뒤에 보이는 배너는 깜빡임 시간과 상관없이 다시 판정한다
        val back = away || (!bannerVisible && (c?.closed == true || (bannerGone > 0 && now - bannerGone >= GONE_MS)))
        val fromAway = away
        bannerVisible = true
        away = false
        returnedAt = 0L
        if (c == null) { newCall(now, n, fromAway, Long.MIN_VALUE, sink); return }
        if (!back) return
        val p = lastPush(c.start + SAME_MS, now)
        if (p != null) {
            // 다른 콜: 앞 콜은 (안 열었으면) 그 알림 시각에 흘림, 지금 배너는 새 콜
            if (!c.opened) lapse(c, minOf(c.end, maxOf(p, c.seen)), sink)
            newCall(now, n, fromAway, c.start + SAME_MS, sink)
        } else if (c.opened && c.closed) {
            newCall(now, n, fromAway, c.start + SAME_MS, sink)
        }
    }

    /** after보다 뒤, now 40초 안에 온 마지막 '[신규]' 알림 시각 */
    private fun lastPush(after: Long, now: Long): Long? =
        pushes.lastOrNull { it > after && it <= now && now - it <= OFFER_WINDOW_MS }

    private fun newCall(now: Long, n: Int, fromAway: Boolean, after: Long, sink: Sink) {
        val p = lastPush(after, now)
        val c = if (p != null) Call(p, now, n, false) else Call(now, now, n, fromAway)
        call = c
        notifyCall(c, when {
            p != null -> "+${maxOf(0L, (now - p + 500) / 1000)}초"
            fromAway -> "추정"
            else -> null
        }, sink)
    }

    /**
     * 배민커넥트 '[신규]' 푸시 알림이 온 시각 (서비스가 부름, 2026-12-09 v115). 1~2초 안에 겹쳐 오는 알림은 첫 알림 하나로 침.
     * 배너를 끝내 못 본 알림(놓침)은 기록하지 않고 40초 뒤 버린다.
     */
    fun onPush(ts: Long) {
        pushes.removeAll { ts - it > OFFER_WINDOW_MS + LAPSE_GRACE_MS }
        val last = pushes.lastOrNull()
        if (last != null && ts - last in 0..PUSH_DUP_MS) return
        pushes.add(ts)
    }

    private fun notifyCall(c: Call, memo: String?, sink: Sink) {
        if (c.notified) return
        c.notified = true
        sink.autoEvent("NOTIFY", c.seen, null, c.n, memo, null)
    }

    /** 흘림. 처음 봤을 때 남은 시간이 3초 미만이었으면 메모 '늦게 봄'(판단할 시간이 없었던 흘림) */
    private fun lapse(c: Call, ts: Long, sink: Sink) {
        notifyCall(c, null, sink)
        sink.autoEvent("LAPSE", ts, null, c.n, if (c.seen - c.start > LATE_MS) "늦게 봄" else null, null)
    }

    /** 카드 남은 초로 구한 시작 시각이 추적 중인 콜과 같은 콜인가. 추정 콜은 시작이 처음 본 시각보다 앞일 수 있음 */
    private fun sameCall(c: Call, start: Long): Boolean =
        if (c.est) start <= c.start + SAME_MS else kotlin.math.abs(start - c.start) <= SAME_MS

    /** 새 콜 카드가 열렸을 때: 추적 중인 콜이면 '확인'(배너 본 뒤 걸린 ms 반환), 아니면 앞 콜은 흘림·이 카드는 새 콜(-1 = #바로) */
    private fun openCall(sec: Int?, now: Long, sink: Sink): Long {
        tick(now, sink)
        val c = call
        if (sec == null) {
            if (c == null) return -1L
            notifyCall(c, null, sink)
            c.opened = true; c.closed = false
            return now - c.seen
        }
        val cs = now - (OFFER_WINDOW_MS - sec * 1000L)
        if (c != null && sameCall(c, cs)) {
            notifyCall(c, null, sink)
            c.start = cs; c.est = false; c.opened = true; c.closed = false
            return now - c.seen
        }
        if (c != null && !c.opened) lapse(c, minOf(c.end, maxOf(cs, c.seen)), sink)
        call = Call(cs, now, 0, false).also { it.opened = true; it.notified = true }
        return -1L
    }

    /** 1초마다(추적 중일 때만) + 화면 이벤트 때 따라잡기: 끝난 콜 정리, 안 열었으면 흘림. 끝난 콜이 있었으면 true */
    fun tick(now: Long, sink: Sink): Boolean {
        val c = call ?: return false
        if (now <= c.end + LAPSE_GRACE_MS) return false
        if (!c.opened) lapse(c, c.end, sink)
        call = null
        return true
    }

    /** 추적 중인 콜이 있음 (서비스가 1초 tick을 돌릴지) */
    fun tracking(): Boolean = call != null

    /** 배민 화면을 떠남(다른 앱·화면 꺼짐): 돌아와 배너가 보이면 같은 콜인지 다시 판정한다 */
    fun onAway() {
        away = true
        returnedAt = 0L
        if (bannerVisible) { bannerVisible = false; bannerGone = 0L }
    }

    private fun finishOffer(texts: List<String>, now: Long, sink: Sink) {
        if (offerKey == null) return
        call?.closed = true
        val store = offerKey?.substringBefore("|")
        val all = listOfNotNull(store?.takeIf { it != "?" }) + offerExtra.map { it.first }
        if (!offerAccepted) {
            if (texts.any { it.contains("배달리스트에 추가되었습니다") }) {
                sink.autoEvent("ACCEPT", now, store, null, null, offerAddr)
                for (s in offerExtra) accept(s.first, now, s.second, s.third, sink)
                all.forEach { confirmed.add(it to now) }
            } else if (offerLastSec <= 3 || offerRejected || all.isEmpty()) {
                sink.autoEvent("REJECT", now, store, null, if (offerLastSec <= 3) "시간초과" else "거절", null)
                for (s in offerExtra) sink.autoEvent("REJECT", now, s.first, null, if (offerLastSec <= 3) "시간초과" else "거절", null)
            } else {
                // 수락 표시 없이 사라짐: 주문 화면에 새 주문으로 뜨는지 보고 정함
                all.forEachIndexed { k, s -> pending.add(Pending(s, now, if (k == 0) offerAddr else offerExtra.getOrNull(k - 1)?.third)) }
            }
        }
        offerKey = null
        offerAccepted = false
        offerRejected = false
        offerExtra = emptyList()
        offerLastSec = 99
    }

    companion object {
        const val PENDING_MS = 60 * 60_000L
        /** 콜 하나의 유효 시간 — 배너·카드 공통 (화면 기록 실측 11/28~12/9: 배너 본 뒤 지난 초 + 카드 남은 초 중앙값 39.5초, 253건). 30초로 바꾸지 않음 */
        const val OFFER_WINDOW_MS = 40_000L
        /** 콜 끝 뒤 이만큼 더 기다렸다 흘림 확정 */
        const val LAPSE_GRACE_MS = 2_000L
        /** 같은 콜 판정 허용치 (알림·카드 초 반올림 여유) */
        const val SAME_MS = 6_000L
        /** 배너가 이만큼 안 보이다 다시 보이면 다시 잰다 (짧은 깜빡임은 무시) */
        const val GONE_MS = 3_000L
        /** 이만큼 안에 겹쳐 온 '[신규]' 알림은 한 번으로 (12/9: 0.4~0.5초 간격 3번) */
        const val PUSH_DUP_MS = 2_000L
        /** 처음 본 시각 − 시작이 이보다 크면(남은 3초 미만) 흘림 메모 '늦게 봄' (판단 2초 + 카드 여는 1초) */
        const val LATE_MS = 37_000L
        private val BADGES = setOf("조리완료", "깨지기 쉬움", "B마트", "배민배달")
        private val STOPS = setOf("배민배달", "총 합계", "거절", "모두 거절", "픽업지", "전달지", "배달료")
    }
}
