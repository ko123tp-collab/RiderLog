package com.rider.log

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamBeepTest {
    @Test
    fun 제한속도_3킬로를_넘는_동안만_되풀이() {
        assertTrue(CamBeep.should(50, 54.0, 10f, 5000, 1500))
        assertFalse(CamBeep.should(50, 53.0, 10f, 5000, 1500)) // 줄이면 멈춤
        assertFalse(CamBeep.should(50, 60.0, 10f, 5000, 900)) // 간격 전
        assertFalse(CamBeep.should(50, 60.0, 10f, 2000, 9000)) // 음성이 나오는 중
        assertFalse(CamBeep.should(0, 80.0, 10f, 5000, 9000)) // 제한속도 모름
    }

    @Test
    fun 단속_방향에서_벗어나면_멈춤() {
        assertFalse(CamBeep.should(50, 60.0, 90f, 5000, 9000))
        assertTrue(CamBeep.should(50, 60.0, null, 5000, 9000))
    }

    @Test
    fun GPS는_카메라_근처에서_달릴_때만_자주() {
        assertTrue(CamBeep.fast(false, 290.0, 0))
        assertFalse(CamBeep.fast(false, 350.0, 0))
        assertTrue(CamBeep.fast(true, 350.0, 0)) // 경계에서 왔다 갔다 하지 않게
        assertFalse(CamBeep.fast(true, 410.0, 0))
        assertFalse(CamBeep.fast(true, 50.0, 31_000)) // 카메라 옆에서 오래 서 있음
    }
}
