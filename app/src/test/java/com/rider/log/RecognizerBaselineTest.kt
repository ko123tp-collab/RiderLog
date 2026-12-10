package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 배민 인식기 기준선. 규칙에 맞춰 만든 가짜 화면 글자를 순서대로 넣고 나온 기록을 비교한다.
 * (실제 화면 기록은 쓰지 않는다.) PR 3 이후에도 이 결과는 같아야 한다.
 */
class RecognizerBaselineTest {

    private class Rec : Recognizer.Sink {
        val out = ArrayList<String>()
        var t0 = 0L
        override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {
            out.add(listOf(type, (ts - t0).toString(), store, amount?.toString(), note, addr).joinToString("|"))
        }
        override fun autoEndShift() {
            out.add("END")
        }
    }

    private fun n(t: String) = Recognizer.N(null, t)
    private fun id(i: String, t: String = "") = Recognizer.N(i, t)

    private fun callCard(store: String, fare: String, sec: String, btn: String, drop: String?): List<Recognizer.N> {
        val l = arrayListOf(id("신규배차_카드"), n("배민1건"), n("픽업지"), n(store))
        if (drop != null) { l.add(n("전달지")); l.add(n(drop)) }
        l.addAll(listOf(n("배달료"), n(fare), n(sec), id("신규배차_수락버튼"), n(btn)))
        return l
    }

    private fun order(store: String, code: String, cta: List<Recognizer.N>, extra: List<Recognizer.N> = emptyList()) =
        listOf(n("가게명"), n(store), n("주문정보"), n(code), id("ai-mode-delivery-status-cta-button")) + cta + extra

    @Test
    fun 단건_수락부터_완료까지_그리고_시간초과_거절() {
        val r = Recognizer()
        val s = Rec()
        val t0 = 1_764_849_600_000L
        s.t0 = t0
        val seq: List<Pair<Long, List<Recognizer.N>>> = listOf(
            0L to callCard("가짜치킨", "3,500원", "25초", "수락", "가짜로 12"),
            3_000L to callCard("가짜치킨", "3,500원", "22초", "배차 수락됨", "가짜로 12"),
            60_000L to order("가짜치킨", "A1B2", listOf(n("가게 도착"))),
            180_000L to order("가짜치킨", "A1B2", listOf(n("픽업 완료")), listOf(n("조리완료"))),
            300_000L to order("가짜치킨", "A1B2", listOf(id("react-button-loading-progress-img"))),
            302_000L to order("가짜치킨", "A1B2", listOf(n("전달 완료"))),
            900_000L to listOf(n("배달완료"), n("배달료"), n("3,500원")),
            960_000L to callCard("가짜분식", "4,000원", "2초", "수락", null),
            975_000L to listOf(n("대기 중")),
            1_000_000L to listOf(id("운행종료팝업_확인버튼")),
            1_010_000L to listOf(id("start-work-button"))
        )
        for ((dt, nodes) in seq) r.onScreen(nodes, t0 + dt, s)

        val expected = listOf(
            "OFFER|0|가짜치킨|3500|배민1건 #바로 #25초|가짜로 12",
            "ACCEPT|3000|가짜치킨|3500|null|가짜로 12",
            "ARRIVE|180000|가짜치킨|null|A1B2|null",
            "READY|180000|가짜치킨|null|A1B2|null",
            "PICKUP|300000|가짜치킨|null|A1B2|null",
            "DELIVER|900000|가짜치킨|3500|A1B2|가짜로 12",
            "OFFER|960000|가짜분식|4000|배민1건 #바로 #2초|null",
            "REJECT|975000|가짜분식|null|시간초과|null",
            "END"
        )
        assertEquals(expected.joinToString("\n"), s.out.joinToString("\n"))
    }

    // ---------- 2026-12-06: 수락 표시 없이 카드가 사라지는 폰 ----------

    private fun run(seq: List<Pair<Long, List<Recognizer.N>>>): List<String> {
        val r = Recognizer()
        val s = Rec()
        val t0 = 1_764_849_600_000L
        s.t0 = t0
        for ((dt, nodes) in seq) r.onScreen(nodes, t0 + dt, s)
        return s.out
    }

    @Test
    fun 카드만_사라진_콜은_새_주문이_뜨면_사라진_시각으로_수락() {
        val out = run(listOf(
            0L to callCard("가짜국수", "5,000원", "38초", "배차수락", null),
            2_000L to listOf(n("대기 중")),
            660_000L to order("가짜국수", "Q1W2", listOf(n("가게 도착")))
        ))
        assertEquals(listOf("OFFER|0|가짜국수|5000|배민1건 #바로 #38초|null", "ACCEPT|2000|가짜국수|null|null|null").joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 한_시간_안에_주문이_안_뜨면_거절_그리고_거절됨은_바로_거절() {
        val out = run(listOf(
            0L to callCard("가짜국수", "5,000원", "38초", "배차수락", null),
            2_000L to listOf(n("대기 중")),
            100_000L to callCard("가짜떡집", "4,000원", "30초", "거절됨", null),
            101_000L to listOf(n("대기 중")),
            2_000L + Recognizer.PENDING_MS + 1_000L to listOf(n("대기 중"))
        ))
        assertEquals(listOf(
            "OFFER|0|가짜국수|5000|배민1건 #바로 #38초|null",
            "OFFER|100000|가짜떡집|4000|배민1건 #바로 #30초|null",
            "REJECT|101000|가짜떡집|null|거절|null",
            "REJECT|2000|가짜국수|null|거절|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    // ---------- 2026-12-08: 묶음 콜 카드(#신규묶음배차_카드)도 콜로 읽음 ----------
    private fun bundleCard(): List<Recognizer.N> = listOf(
        id("신규배차_끄기버튼"), n("신규배차"),
        id("신규묶음배차_카드"), n("배민배달"), n("조리완료"), n("픽업지"), n("가짜치킨"), n("전달지"), n("[주소]"), n("배달료"), n("5,540원"), n("프로모션"), n("기상"),
        id("신규묶음배차_카드"), n("배민배달"), n("픽업지"), n("가짜피자"), n("전달지"), n("[주소]"), n("배달료"), n("5,060원"),
        n("총 합계"), n("10,600원"), id("신규배차_모두거절버튼"), n("모두 거절"), id("신규배차_모두수락버튼"), n("2건 모두 수락"), n("31초")
    )

    @Test
    fun 묶음_콜_카드는_가게마다_콜로_남기고_새_주문이_뜨면_수락() {
        val out = run(listOf(
            0L to bundleCard(),
            // '모두 수락'을 누르면 카드가 접히며 첫 카드만 남음 (12/9 실기기) → 새 콜로 보지 않음
            1_000L to listOf(id("신규배차_끄기버튼"), id("신규묶음배차_카드"), n("배민배달"), n("픽업지"), n("가짜치킨"), n("전달지"), n("[주소]"), n("배달료"), n("5,540원"), id("신규묶음배차_카드")),
            2_000L to listOf(n("대기 중")),
            60_000L to order("가짜치킨", "C1C1", listOf(n("가게 도착"))),
            120_000L to order("가짜피자", "D2D2", listOf(n("가게 도착")))
        ))
        assertEquals(listOf(
            "DISPATCH_ON|0|null|null|null|null",
            "OFFER|0|가짜피자|5060|배민묶음, 전달지, [주소] #바로 #묶음2 #31초|[주소]",
            "OFFER|0|가짜치킨|5540|배민묶음, 전달지, [주소] #바로 #조리완료 #할증:기상 #묶음2 #31초|[주소]",
            "ACCEPT|2000|가짜치킨|null|null|[주소]",
            "ACCEPT|2000|가짜피자|null|null|[주소]"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    // ---------- 2026-12-08 배차 연구: 콜 알림 배너(흘리기)·배차 켜기/끄기 (2026-12-09 v113: 흘림은 콜 끝 시각으로, 메모 없음) ----------
    @Test
    fun 배너에서_연_콜은_대기시간을_남기고_안_연_배너는_흘림() {
        val out = run(listOf(
            0L to banner,
            5_000L to banner,
            12_000L to callCard("가짜국수", "5,000원", "30초", "배차수락", null),
            13_000L to callCard("가짜국수", "5,000원", "29초", "거절됨", null),
            14_000L to listOf(n("대기 중")),
            20_000L to banner, // 결정한 콜 뒤에 보인 배너 = 새 콜 (촬영 없음)
            30_000L to listOf(n("대기 중")),
            34_000L to listOf(n("대기 중")),
            40_000L to listOf(id("신규배차_켜기버튼"), n("대기 중")),
            50_000L to listOf(id("신규배차_끄기버튼"), n("대기 중")),
            62_500L to listOf(n("대기 중")) // 20초 + 40초가 지나도록 안 열림 → 끝 시각 60초에 흘림
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|null|null",
            "OFFER|12000|가짜국수|5000|배민1건 #대기12초 #30초|null",
            "REJECT|14000|가짜국수|null|거절|null",
            "NOTIFY|20000|null|1|null|null",
            "DISPATCH_OFF|40000|null|null|null|null",
            "DISPATCH_ON|50000|null|null|null|null",
            "LAPSE|60000|null|1|null|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    private val banner = listOf(id("신규배차_주황색_토스트바"), id("ai-mode-notification-card-0"), n("신규배달 1건을 수락해주세요"))

    /** '[신규]' 알림까지 흉내 내는 진행: 화면·자리 비움·알림·tick을 시각 순서대로 (2026-12-09 v115, 게이지 촬영 대신) */
    private sealed class Step(val dt: Long) {
        class Screen(dt: Long, val nodes: List<Recognizer.N>) : Step(dt)
        class Away(dt: Long) : Step(dt)
        class Push(dt: Long) : Step(dt)
        class Tick(dt: Long) : Step(dt)
    }

    private fun play(steps: List<Step>): List<String> {
        val r = Recognizer()
        val s = Rec()
        val t0 = 1_764_849_600_000L
        s.t0 = t0
        for (st in steps) when (st) {
            is Step.Screen -> r.onScreen(st.nodes, t0 + st.dt, s)
            is Step.Away -> r.onAway()
            is Step.Push -> r.onPush(t0 + st.dt)
            is Step.Tick -> r.tick(t0 + st.dt, s)
        }
        return s.out
    }

    @Test
    fun 다른_앱_갔다_와서_새_배너() {
        // 배민 보는 중 뜬 배너(메모 없음) → 다른 앱 → 17초에 새 '[신규]' 알림 → 20초에 돌아와 봄: 앞 콜은 알림 시각에 흘림, 새 콜
        val out = play(listOf(
            Step.Screen(0L, banner),
            Step.Away(5_000L),
            Step.Push(17_000L),
            Step.Screen(20_000L, banner),
            Step.Screen(25_000L, callCard("가짜국수", "5,000원", "32초", "배차수락", null))
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|null|null",
            "LAPSE|17000|null|1|null|null",
            "NOTIFY|20000|null|1|+3초|null",
            "OFFER|25000|가짜국수|5000|배민1건 #대기5초 #32초|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 같은_배너로_돌아와_열면_확인() {
        // 돌아왔는데 새 알림이 없으면 같은 콜
        val out = play(listOf(
            Step.Screen(0L, banner),
            Step.Away(5_000L),
            Step.Screen(15_000L, banner),
            Step.Screen(20_000L, callCard("가짜국수", "5,000원", "19초", "배차수락", null)),
            Step.Tick(60_000L)
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|null|null",
            "OFFER|20000|가짜국수|5000|배민1건 #대기20초 #19초|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 카드_남은_초로_앞_콜_흘림_새_콜() {
        // 알림 없음(푸시 꺼짐): 돌아왔을 때 같은 콜로 뒀지만, 카드 남은 초로 보면 30초에 뜬 다른 콜
        val out = play(listOf(
            Step.Screen(0L, banner),
            Step.Away(5_000L),
            Step.Screen(30_000L, banner),
            Step.Screen(32_000L, callCard("가짜국수", "5,000원", "38초", "배차수락", null))
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|null|null",
            "LAPSE|30000|null|1|null|null",
            "OFFER|32000|가짜국수|5000|배민1건 #바로 #38초|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 화면_변화_없이_타이머로_흘림_확정() {
        val out = play(listOf(
            Step.Push(-10_000L), Step.Away(-9_000L),
            Step.Screen(0L, banner), // 시작 -10초, 끝 30초
            Step.Tick(31_000L),
            Step.Tick(33_000L)
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|+10초|null",
            "LAPSE|30000|null|1|null|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    // ---------- 2026-12-09 v115: '[신규]' 알림 기준 ----------
    @Test
    fun 알림_뒤_30초에_본_배너는_알림부터_40초() {
        val out = play(listOf(
            Step.Away(-1_000L),
            Step.Push(0L), Step.Push(400L), Step.Push(900L), // 겹쳐 온 알림은 첫 알림 하나
            Step.Screen(30_000L, banner),
            Step.Tick(41_000L),
            Step.Tick(42_500L)
        ))
        assertEquals(listOf(
            "NOTIFY|30000|null|1|+30초|null",
            "LAPSE|40000|null|1|null|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 남은_3초_미만에_본_배너를_흘리면_늦게_봄() {
        val out = play(listOf(
            Step.Away(-1_000L),
            Step.Push(0L),
            Step.Screen(38_000L, banner),
            Step.Tick(42_500L)
        ))
        assertEquals(listOf(
            "NOTIFY|38000|null|1|+38초|null",
            "LAPSE|40000|null|1|늦게 봄|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 돌아왔는데_알림_없는_새_배너는_추정() {
        val out = play(listOf(
            Step.Away(0L),
            Step.Screen(10_000L, banner),
            Step.Tick(52_500L)
        ))
        assertEquals(listOf(
            "NOTIFY|10000|null|1|추정|null",
            "LAPSE|50000|null|1|null|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 배민_보는_중_뜬_배너는_메모_없음() {
        val out = play(listOf(
            Step.Screen(0L, banner),
            Step.Screen(3_000L, callCard("가짜국수", "5,000원", "37초", "배차수락", null))
        ))
        assertEquals(listOf(
            "NOTIFY|0|null|1|null|null",
            "OFFER|3000|가짜국수|5000|배민1건 #대기3초 #37초|null"
        ).joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 놓친_콜의_알림은_다음_콜에_안_쓰임() {
        // 0초 알림(배너 못 봄 = 놓침, 기록 없음) → 60초에 배민 보는 중 새 배너: 40초 지난 알림은 버림
        val out = play(listOf(
            Step.Away(-1_000L),
            Step.Push(0L),
            Step.Screen(50_000L, listOf(n("대기 중"))),
            Step.Screen(60_000L, banner)
        ))
        assertEquals(listOf("NOTIFY|60000|null|1|null|null").joinToString("\n"), out.joinToString("\n"))
    }

    @Test
    fun 진행_배달미션_카드를_읽는다() {
        val got = ArrayList<String>()
        val sink = object : Recognizer.Sink {
            override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {}
            override fun autoEndShift() {}
            override fun mission(from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long) {
                val c = java.util.Calendar.getInstance().apply { timeInMillis = from }
                got.add("${c.get(java.util.Calendar.HOUR_OF_DAY)}:${c.get(java.util.Calendar.MINUTE)}|${(to - from) / 60_000}|$tiers|$prog")
            }
        }
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 6, 18, 0, 0) }.timeInMillis
        val card = listOf("진행 배달미션", "완료 시 최대", "32,000원", "13건", "32,000원", "/13", "4", "오늘 17:30 ~ 20:30", "진행중 미션 전체보기").map { n(it) }
        val r = Recognizer()
        r.onScreen(card, now, sink)
        r.onScreen(card, now + 1_000L, sink) // 같은 내용이면 다시 알리지 않음
        assertEquals(listOf("17:30|180|[(13, 32000)]|4"), got)
    }

    @Test
    fun 미션_목록_자정_넘는_시간대와_잘린_항목() {
        val got = ArrayList<String>()
        val sink = object : Recognizer.Sink {
            override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) {}
            override fun autoEndShift() {}
            override fun mission(from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long) {
                val c = java.util.Calendar.getInstance().apply { timeInMillis = from }
                got.add("${c.get(java.util.Calendar.DAY_OF_MONTH)} ${c.get(java.util.Calendar.HOUR_OF_DAY)}:${c.get(java.util.Calendar.MINUTE)}|${(to - from) / 60_000}|$tiers|$prog")
            }
        }
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 6, 13, 44, 0) }.timeInMillis
        // 목록(종료 탭): 진행 숫자는 쓰지 않음, 시간대가 화면에 안 잡힌 항목(9건)은 다음 항목에 섞지 않음
        val list = listOf("배달미션", "예정", "진행", "보상", "종료", "9건", "5,000원", "/9", "0",
            "11건", "26,000원", "/11", "0", "12월 5일 23:30 ~ 12월 6일 02:30", "6건", "20,000원", "오늘 10:00 ~ 11:59").map { n(it) }
        Recognizer().onScreen(list, now, sink)
        assertEquals(listOf("5 23:30|180|[(11, 26000)]|null", "6 10:0|119|[(6, 20000)]|null"), got)
    }

    /** 12/11: B마트 단건 카드(맨 위가 'B마트')도 '배민배달' 카드처럼 메모에 전달지가 들어가고 #B마트 표시 */
    @Test
    fun B마트_단건_카드_전달지와_표시() {
        val r = Recognizer(); val s = Rec(); val t0 = 1_764_849_600_000L; s.t0 = t0
        val bm = listOf(id("신규배차_카드"), n("B마트"), n("픽업지"), n("B마트 가짜점"), n("전달지"), n("서울 서초구 가짜로 12 (서초동)"),
            n("배달료"), n("3,500원"), n("25초"), id("신규배차_수락버튼"), n("수락"))
        r.onScreen(bm, t0, s)
        assertEquals(listOf("OFFER|0|B마트 가짜점|3500|B마트, 픽업지, B마트 가짜점, 전달지, 서울 서초구 가짜로 12 (서초동) #바로 #B마트 #25초|서울 서초구 가짜로 12 (서초동)"), s.out)
        // 메모로 바꾼 모양(가게 · 메모)을 지인 앱이 그대로 읽음
        val note = "B마트 가짜점 · " + s.out[0].split("|")[4]
        assertEquals(Triple("B마트 가짜점", "서초구", "서초동"), Share.offerPlace(note))
        assertEquals(listOf("바로", "B마트", "25초"), Share.offerTags(note))
    }

    /** 12/11: 배민스토어 카드에 #배민스토어 (합쳐진 글자 모양 그대로 메모) */
    @Test
    fun 배민스토어_표시() {
        val r = Recognizer(); val s = Rec(); val t0 = 1_764_849_600_000L; s.t0 = t0
        val card = listOf(id("신규배차_카드"), n("배민스토어, 픽업지, 가짜스토어, 전달지, 서울 강남구 가짜로 3 (역삼동)"), n("픽업지"), n("가짜스토어"), n("전달지"), n("서울 강남구 가짜로 3 (역삼동)"),
            n("배달료"), n("4,000원"), n("30초"), id("신규배차_수락버튼"), n("수락"))
        r.onScreen(card, t0, s)
        assertEquals(listOf("OFFER|0|가짜스토어|4000|배민스토어, 픽업지, 가짜스토어, 전달지, 서울 강남구 가짜로 3 (역삼동) #바로 #배민스토어 #30초|서울 강남구 가짜로 3 (역삼동)"), s.out)
    }

    /** 12/11: 회수 콜(픽업지 = 고객 주소, 전달지 = 가게) → 가게 = 전달지 가게, #회수, 수락 뒤 그 가게 주문 화면이 뜨면 수락 확정 */
    @Test
    fun 회수_콜_수락_확정() {
        val r = Recognizer(); val s = Rec(); val t0 = 1_764_849_600_000L; s.t0 = t0
        val card = listOf(id("신규배차_카드"), n("배민배달"), n("픽업지"), n("서울 강남구 가짜로 7 (역삼동)"), n("전달지"), n("가짜타코 강남점"),
            n("배달료"), n("3,000원"), n("35초"), id("신규배차_수락버튼"), n("수락"))
        r.onScreen(card, t0, s)
        r.onScreen(listOf(n("대기 중")), t0 + 5_000L, s)   // 카드가 수락 표시 없이 닫힘 → 보류
        r.onScreen(order("가짜타코 강남점", "R1C2", listOf(n("가게 도착"))), t0 + 20_000L, s)
        assertEquals("OFFER|0|가짜타코 강남점|3000|배민배달, 픽업지, 가짜타코 강남점, 전달지, 서울 강남구 가짜로 7 (역삼동) #바로 #회수 #35초|서울 강남구 가짜로 7 (역삼동)", s.out[0])
        assertEquals(1, s.out.count { it.startsWith("ACCEPT|") && it.contains("|가짜타코 강남점|") })
        assertEquals(0, s.out.count { it.startsWith("REJECT|") })
    }
}
