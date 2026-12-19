package com.rider.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar

/** 꿀존 음성 안내: 색칠(heat)이 있으면 가장 가까운 진한 칸, 없으면 옛 규칙 (2026-12-19) */
@RunWith(RobolectricTestRunner::class)
class HoneyTest {
    private val now: Long = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 19, 21, 30) }.timeInMillis
    private val key = "5-21"   // 토요일 21시

    private fun raw(heat: Boolean) = """{"platforms":{"baemin":{"spots":{"$key":[
      {"lat":37.5000,"lng":127.0300,"label":"강남역 근처","wait":5},
      {"lat":37.5000,"lng":127.0400,"label":"역삼역 근처","wait":4}]}""" +
        (if (heat) ""","heat":{"grid":[37.5,127.03,0.00135,0.0017],"slots":{"$key":[[0,0,2],[0,6,3]]}}""" else "") + "}}}"

    @Test fun nearestCoreCell() {
        // 진한 칸 = (0,6) → 37.5, 127.0402 (역삼역 근처 꿀존 바로 옆). 2단계 칸(강남역)은 무시
        val p = Honey.pick(raw(true), 37.5, 127.0300, now, 5.0)
        assertNotNull(p)
        assertTrue(p!!.voice, p.voice.contains("역삼역 근처"))
        assertTrue(p.line.startsWith("🍯 꿀존 핵심"))
    }

    @Test fun insideCoreIsSilent() {
        assertNull(Honey.pick(raw(true), 37.5005, 127.0402, now, 5.0))
    }

    @Test fun oldFileUsesOldRule() {
        val p = Honey.pick(raw(false), 37.49, 127.035, now, 5.0)
        assertNotNull(p)
        assertEquals(true, p!!.line.contains("강남역 근처") || p.line.contains("역삼역 근처"))
    }

    @Test fun targetAndNavUri() {
        val d = Honey.target(raw(true), 37.5, 127.0300, now, 5.0)
        assertNotNull(d)
        assertEquals(false, d!!.inside)
        assertTrue(Honey.navUri(d), Honey.navUri(d).startsWith("kakaomap://route?ep=37.500000,127.040"))
        assertTrue(Honey.navUri(d).endsWith("&by=CAR"))
    }

    @Test fun arrivalHourSwitch() {
        // 21:58 출발, 0.9km(시속 18km, 약 4분) → 22시 도착: 22시엔 진한 칸이 (0,0) 강남역 쪽이라 그쪽으로
        val late = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 19, 21, 58) }.timeInMillis
        val r = raw(true).replace("\"heat\":{\"grid\":[37.5,127.03,0.00135,0.0017],\"slots\":{\"$key\":[[0,0,2],[0,6,3]]}}",
            "\"heat\":{\"grid\":[37.5,127.03,0.00135,0.0017],\"slots\":{\"$key\":[[0,0,2],[0,6,3]],\"5-22\":[[0,1,3],[0,6,1]]}}")
        val d = Honey.target(r, 37.4995, 127.0300, late, 5.0)
        assertNotNull(d)
        assertTrue(Math.abs(d!!.lng - (127.03 + 0.0017)) < 1e-6)
    }

    private val blobRaw = """{"platforms":{"baemin":{"spots":{"$key":[{"lat":37.5,"lng":127.03,"label":"강남역 근처","wait":5}]},
      "heat":{"grid":[37.5,127.03,0.00135,0.0017],"slots":{"$key":[[0,0,3,0],[0,1,3,0],[0,10,3,1],[0,20,2,2]]},
      "blobs":{"$key":[{"lv":3,"name":"강남역 근처","dong":"역삼1동","store":"교촌치킨 역삼점","conf":2},
                     {"lv":3,"name":"역삼역 근처","dong":"역삼1동","store":null,"conf":0},
                     {"lv":2,"name":"선릉역 근처","dong":"역삼2동","store":"가게","conf":1}]}}}}}"""

    @Test fun candidatesCoreBlobsOnly() {
        val c = Honey.candidates(blobRaw, 37.5, 127.0285, now, 5.0)
        assertEquals(2, c.size)                      // 진한 칸 덩어리 2개, 연한 칸은 진한 칸이 3km 안에 있어 빠짐
        assertEquals("강남역 근처", c[0].label)
        assertTrue(Honey.describe(c[0]), Honey.describe(c[0]).contains("교촌치킨 역삼점 쪽") && Honey.describe(c[0]).contains("확신 높음"))
        assertTrue(Honey.describe(c[1]).contains("확신 낮음"))
    }

    @Test fun candidatesFallbackFaint() {
        val far = blobRaw.replace("[0,10,3,1]", "[0,10,2,1]").replace("[[0,0,3,0],[0,1,3,0],", "[")
            .replace("\"lv\":3,\"name\":\"역삼역", "\"lv\":2,\"name\":\"역삼역")
        val c = Honey.candidates(far, 37.5, 127.0285, now, 5.0)
        assertTrue(c.isNotEmpty() && c.all { it.lv == 2 })
        assertTrue(Honey.describe(c[0]).contains("연한 칸"))
    }

    @Test fun partsSplit() {
        val c = Honey.candidates(blobRaw, 37.5, 127.0285, now, 5.0)
        val (name, sub, info) = Honey.parts(c[1])
        assertEquals("역삼역 근처", name)
        assertEquals("역삼1동", sub)
        assertTrue(info, info.contains("km") && info.contains("확신 낮음"))
    }
}
