package com.rider.log

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * '🍯 꿀존 길찾기' (2026-12-19 마스터): 운행 알림의 버튼 → 후보 팝업(A·B·C, 하나여도 띄움: 이름·거리·확신도) →
 * 고르면 카카오맵 길찾기. 15초 동안 안 고르면 닫힘. 후보는 Honey.candidates, 글은 Honey.describe.
 */
class HoneyNavActivity : Activity() {
    private var dlg: AlertDialog? = null
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { show() } catch (e: Exception) { toast("꿀존 길찾기를 못 열었어요"); finish() }
    }

    private fun show() {
        val now = System.currentTimeMillis()
        val pos = Experiment.lastPos(this, now) ?: return done("지금 위치를 아직 못 받았어요")
        val list = Honey.candidates(Experiment.honeyRaw(this), pos[0], pos[1], now, Experiment.speedMps(this, now))
        if (list.isEmpty()) return done("지금 시각 꿀존이 아직 없어요")
        val abc = "ABC"
        val items = list.mapIndexed { i, d -> "${abc.getOrElse(i) { ' ' }}. " + Honey.describe(d) }.toTypedArray()
        val title = if (list.any { it.inside }) "🍯 지금 꿀존 안이에요 · 다른 곳" else "🍯 어느 꿀존으로 갈까요?"
        dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title)
            .setItems(items) { _, i -> go(list[i]) }
            .setNegativeButton("닫기", null)
            .setOnDismissListener { finish() }
            .show()
        h.postDelayed({ try { dlg?.dismiss() } catch (e: Exception) {} }, 15_000)
    }

    private fun go(d: Honey.Dest) {
        if (d.inside) return toast("이미 ${d.label} 안이에요")
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(Honey.navUri(d))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (e: ActivityNotFoundException) {
            toast("카카오맵이 없어서 설치 화면을 열어요")
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Honey.navStore())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Exception) {}
        }
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun done(s: String) { toast(s); finish() }
    private fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()
}
