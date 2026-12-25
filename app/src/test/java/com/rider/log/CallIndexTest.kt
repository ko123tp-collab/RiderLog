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
        assertEquals("콜지수 63 ↓ · 운행 51명", CallIndex.line(n, t + 60_000))
        assertTrue(CallIndex.line(n, t + 11 * 60_000L).startsWith("콜지수 –"))
        assertNull(CallIndex.parse("""{"latest":null}"""))
        assertEquals("콜지수 63 · 운행 51명", CallIndex.line(CallIndex.parse("""{"latest":{"ts":$t,"idx":63,"riders":51,"prev":null}}"""), t))
        assertNotNull(CallIndex.icon(n, t))
    }

    @Test
    fun 설정_전엔_꺼져_있고_https만_받음() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(CallIndex.on(ctx))
        assertFalse(CallIndex.set(ctx, "http://a.b", "k"))
        assertTrue(CallIndex.set(ctx, "https://a.b/", "k"))
        assertEquals(!BuildConfig.SHARE, CallIndex.on(ctx))
        assertFalse(CallIndex.stateJson(ctx).contains("\"k\""))
    }
}
