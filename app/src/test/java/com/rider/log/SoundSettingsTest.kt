package com.rider.log

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** PR 1: 소리 스위치 세 개가 서로 따로 저장되는지 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundSettingsTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun 기본값() {
        assertTrue(Alerter.gameChimeOn(ctx))
        assertTrue(TrackingService.camAlertEnabled(ctx))
        assertTrue(Alerter.speakOn(ctx) == !BuildConfig.SHARE)
    }

    @Test
    fun 음성을_꺼도_카메라_경고와_효과음은_그대로() {
        Alerter.setSpeakOn(ctx, false)
        assertFalse(Alerter.speakOn(ctx))
        assertTrue(TrackingService.camAlertEnabled(ctx))
        assertTrue(Alerter.gameChimeOn(ctx))
        Alerter.setGameChimeOn(ctx, false)
        assertFalse(Alerter.gameChimeOn(ctx))
        assertFalse(Alerter.speakOn(ctx))
        assertTrue(TrackingService.camAlertEnabled(ctx))
    }
}
