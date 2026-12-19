package com.rider.log

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * '🍯 꿀존 길찾기' (2026-12-19 마스터): 운행 알림의 버튼 → 지금 위치에서 가장 가까운 꿀존 핵심(Honey.target)으로
 * 카카오맵 길찾기를 바로 엶. 화면 없이 열렸다 닫힘(알림 버튼은 Android 12+에서 액티비티로만 다른 앱을 열 수 있음).
 */
class HoneyNavActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { go() } catch (e: Exception) { toast("꿀존 길찾기를 못 열었어요") }
        finish()
    }

    private fun go() {
        val now = System.currentTimeMillis()
        val pos = Experiment.lastPos(this, now) ?: return toast("지금 위치를 아직 못 받았어요")
        val raw = Experiment.honeyRaw(this)
        val d = Honey.target(raw, pos[0], pos[1], now, Experiment.speedMps(this, now))
            ?: return toast("지금 시각 꿀존이 아직 없어요")
        if (d.inside) return toast("이미 꿀존 핵심(${d.label}) 안이에요")
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(Honey.navUri(d))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
            toast("🍯 ${d.label} %.1fkm".format(d.distM / 1000.0))
        } catch (e: ActivityNotFoundException) {
            toast("카카오맵이 없어서 설치 화면을 열어요")
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Honey.navStore())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Exception) {}
        }
    }

    private fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()
}
