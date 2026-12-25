package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CallIndexTest {
    private val t = 1_800_000_000_000L

    @Test
    fun 한_줄과_오래된_숫자() {
        val n = CallIndex.parse("""{"latest":{"ts":$t,"idx":63,"riders":51,"prev":70}}""")
        assertEquals("콜지수 63 ↓ · 운행 51명 · 믿을만함", CallIndex.line(n, t + 60_000))
        assertTrue(CallIndex.line(n, t + 11 * 60_000L).startsWith("콜지수 –"))
        assertNull(CallIndex.parse("""{"latest":null}"""))
        assertEquals("콜지수 63 · 운행 51명 · 믿을만함", CallIndex.line(CallIndex.parse("""{"latest":{"ts":$t,"idx":63,"riders":51,"prev":null}}"""), t))
        assertNotNull(CallIndex.icon(n, t))
    }

    @Test
    fun 인원수로_신뢰도_등급() {
        fun line(r: Int) = CallIndex.line(CallIndex.parse("""{"latest":{"ts":$t,"idx":50,"riders":$r,"prev":null}}"""), t)
        assertTrue(line(25).endsWith("· 믿을만함"))   // 20명 이상
        assertTrue(line(15).endsWith("· 참고"))       // 10~19명
        assertTrue(line(7).endsWith("· 사람 적음"))    // 10명 미만
        // 아이콘 글자: 20↑ T50, 10~19 N50, 10미만 L50, 끊김만 –
        assertNotNull(CallIndex.icon(CallIndex.parse("""{"latest":{"ts":$t,"idx":50,"riders":7,"prev":null}}"""), t))
        assertNotNull(CallIndex.icon(null, t)) // 끊김
    }

    @Test
    fun 설정_전엔_꺼져_있고_https만_받음() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(CallIndex.on(ctx))
        assertFalse(CallIndex.set(ctx, "http://a.b", "k"))
        assertTrue(CallIndex.set(ctx, "https://a.b/", "k"))
        assertTrue(CallIndex.on(ctx)) // 배포용도 주소·키를 넣으면 켜짐
        if (BuildConfig.SHARE) assertEquals(0, CallIndex.export(ctx, t) { _, _ -> true }) // 하루치 업로드는 개인용만
        assertFalse(CallIndex.stateJson(ctx).contains("\"k\""))
    }
}
