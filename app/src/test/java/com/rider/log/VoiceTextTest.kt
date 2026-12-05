package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Test

/** 12/5 음성 패치: 시간·시각·돈 읽기와 조사 자동 맞춤 */
class VoiceTextTest {
    @Test
    fun 근무_시간() {
        assertEquals("여섯 시간 이십 분", Secretary.dur(6 * 3600_000L + 20 * 60_000L))
        assertEquals("한 시간", Secretary.dur(3600_000L))
        assertEquals("십오 분", Secretary.dur(15 * 60_000L))
        assertEquals("열두 시간 오 분", Secretary.dur(12 * 3600_000L + 5 * 60_000L))
    }

    @Test
    fun 시각() {
        assertEquals("열한 시", Secretary.hourName(23))
        assertEquals("열두 시", Secretary.hourName(0))
        assertEquals("두 시", Secretary.hourName(2))
    }

    @Test
    fun 돈_읽기() {
        assertEquals("만 8천 원", Secretary.tts("1만 8천 원"))
        assertEquals("11만 천 원", Secretary.tts("11만 1천 원"))
        assertEquals("10만 원", Secretary.tts("10만 원"))
    }

    @Test
    fun 조사와_시간_단위() {
        val v = mapOf("gross" to "8만 원", "store" to "양재동 김밥", "hours" to "여섯 시간 이십 분", "dong" to "역삼동")
        assertEquals("지금 8만 원이에요.", Secretary.fill("지금 {gross}예요.", v))
        assertEquals("양재동 김밥은 처음이에요.", Secretary.fill("{store}는 처음이에요.", v))
        assertEquals("벌써 여섯 시간 이십 분째예요.", Secretary.fill("벌써 {hours}시간째예요.", v))
        assertEquals("여섯 시간 이십 분 동안 타셨어요.", Secretary.fill("{hours} 동안 타셨어요.", v))
        assertEquals("역삼동으로 가 볼까요?", Secretary.fill("{dong}로 가 볼까요?", v))
        assertEquals("8만 원이나 벌었어요.", Secretary.fill("{gross}이나 벌었어요.", v))
    }
}
