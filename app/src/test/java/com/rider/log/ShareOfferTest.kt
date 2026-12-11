package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 12/7 지인 앱 콜 제안: 도착 동·구와 가게 이름만 보내고 번지·건물·호수는 안 보냄 */
class ShareOfferTest {
    @Test
    fun 도착_동만() {
        val n = "버거킹 양재점 · 배민배달, 픽업지, 버거킹 양재점, 전달지, 서울 서초구 마방로2길 15-15 **** (양재동)"
        assertEquals(Triple("버거킹 양재점", "서초구", "양재동"), Share.offerPlace(n))
        val a = "옛날그맛명동칼국수 · 배민배달, 픽업지, 옛날그맛명동칼국수, 전달지, 서울 서초구 효령로 391 서초그랑자이아파트 106동 **** (서초동)"
        assertEquals("서초동", Share.offerPlace(a)!!.third)
    }

    @Test
    fun 전달지_없으면_안_보냄() {
        assertNull(Share.offerPlace("쿠팡 2건 · 1.2km"))
        assertNull(Share.offerPlace(""))
    }

    @Test
    fun 도착_동이_없어도_가게_이름은_보냄() {
        assertEquals(Triple("B마트 가짜점", null, null), Share.offerPlace("B마트 가짜점 · B마트, 픽업지, B마트 가짜점, 전달지, ? #바로"))
        assertEquals(listOf("회수", "배민스토어"), Share.offerTags("가짜 · x #회수 #배민스토어"))
    }

    @Test
    fun 배차_연구_표시만_꺼냄() {
        val n = "가짜피자 · 배민묶음, 전달지, 서울 강남구 테헤란로 1 **** (역삼동) #대기12초 #조리완료 #할증:기상 #묶음2 #31초"
        assertEquals(listOf("대기12초", "조리완료", "할증:기상", "묶음2", "31초"), Share.offerTags(n))
        assertEquals("역삼동", Share.offerPlace(n)!!.third)
        assertEquals(listOf("바로", "25초"), Share.offerTags("가짜치킨 · 배민1건 #바로 #25초"))
        assertEquals(emptyList<String>(), Share.offerTags("가짜치킨 · 배민배달, 픽업지, 가짜치킨"))
    }

    @Test
    fun 배너_메모는_정해진_모양만() {
        assertEquals("+12초", Share.notifyNote("+12초"))
        assertEquals("추정", Share.notifyNote("추정"))
        assertEquals(null, Share.notifyNote(""))
        assertEquals(null, Share.notifyNote("가짜로 12 +3초"))
    }

    /** 12/11 v125: 수락·거절·쿠팡 콜에 가게 이름 — 주소처럼 생긴 글자는 안 보냄 */
    @Test
    fun 결정_가게_이름() {
        assertEquals("프로티너 강남역점", Share.shopOf("프로티너 강남역점 · 거절"))
        assertEquals("서울깍두기 역삼점", Share.shopOf("서울깍두기 역삼점"))
        assertEquals("가짜국밥", Share.shopOf("가짜국밥|가짜면 · 쿠팡 2건 · 1.2km").let { it?.substringBefore("|") })
        assertNull(Share.shopOf("서울 서초구 강남대로 407 **** · 거절"))
        assertNull(Share.shopOf("효령로 391 · 거절"))
    }
}
