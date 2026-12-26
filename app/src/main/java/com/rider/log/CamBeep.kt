package com.rider.log

/**
 * 후면 카메라 과속 경고음과 카메라 근처 GPS 간격의 판단만 모아 둔 곳 (2026-12-27 마스터 결정).
 * 첫 음성 안내 뒤 카메라를 지나갈 때까지, 제한속도 +3km/h 이하로 줄일 때까지 되풀이해서 울린다.
 */
object CamBeep {
    /** 과속으로 보는 여유(km/h). 음성 "속도를 줄이세요"와 같은 기준 */
    const val OVER = 3
    /** 경고음 사이 간격 */
    const val EVERY_MS = 1_500L
    /** 음성 안내가 끝날 때까지 기다리는 시간 */
    const val AFTER_VOICE_MS = 4_500L

    const val GPS_SLOW_MS = 2_000L
    const val GPS_FAST_MS = 1_000L
    private const val NEAR_M = 300.0
    private const val FAR_M = 400.0
    private const val STOP_MS = 30_000L

    fun over(limit: Int, kmh: Double): Boolean = limit > 0 && kmh > limit + OVER

    /** 지금 경고음을 울릴지. offDir: 단속 방향과 내 방향의 차이(°), 방향을 모르는 카메라면 null */
    fun should(limit: Int, kmh: Double, offDir: Float?, sinceVoice: Long, sinceBeep: Long): Boolean =
        over(limit, kmh) && (offDir == null || offDir <= 60f) && sinceVoice >= AFTER_VOICE_MS && sinceBeep >= EVERY_MS

    /** GPS 를 자주 받을지: 카메라 300m 안에서 달리는 동안만. 400m 밖이거나 30초 넘게 서 있으면 원래대로 */
    fun fast(now: Boolean, nearest: Double, sinceMove: Long): Boolean =
        sinceMove < STOP_MS && nearest <= (if (now) FAR_M else NEAR_M)
}
