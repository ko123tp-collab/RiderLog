package com.rider.log

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * '🍯 꿀존 길찾기' (2026-12-19 마스터): 운행 알림의 버튼 → 후보 창(A·B·C 칸마다 따로 나뉜 버튼, 하나여도 띄움) →
 * 고르면 카카오맵 길찾기. 앱 테마(설정 › 화면: 시스템/밝게/어둡게)를 따라 어두운 창. 15초 동안 안 고르면 닫힘.
 * 후보는 Honey.candidates, 글은 Honey.parts.
 */
class HoneyNavActivity : Activity() {
    private var dlg: Dialog? = null
    private val h = Handler(Looper.getMainLooper())

    private class Pal(val bg: Int, val card: Int, val line: Int, val text: Int, val sub: Int, val accent: Int, val press: Int)
    private val dark = Pal(0xFF1C1C1E.toInt(), 0xFF2C2C2E.toInt(), 0xFF3A3A3C.toInt(), Color.WHITE, 0xFFAEAEB2.toInt(), 0xFFFF7A2A.toInt(), 0x33FFFFFF)
    private val light = Pal(Color.WHITE, 0xFFF4F4F6.toInt(), 0xFFE2E2E6.toInt(), 0xFF111111.toInt(), 0xFF6B6B70.toInt(), 0xFFE8590C.toInt(), 0x22000000)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { show() } catch (e: Exception) { done("꿀존 길찾기를 못 열었어요") }
    }

    private fun isDark(): Boolean = when (getSharedPreferences("app", MODE_PRIVATE).getString("theme", "system")) {
        "dark" -> true
        "light" -> false
        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun show() {
        val now = System.currentTimeMillis()
        val pos = Experiment.lastPos(this, now) ?: return done("지금 위치를 아직 못 받았어요")
        val list = Honey.candidates(Experiment.honeyRaw(this), pos[0], pos[1], now, Experiment.speedMps(this, now))
        if (list.isEmpty()) return done("지금 시각 꿀존이 아직 없어요")
        val p = if (isDark()) dark else light

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(10))
            background = round(p.bg, 20)
        }
        box.addView(TextView(this).apply {
            text = if (list.any { it.inside }) "🍯 지금 꿀존 안이에요" else "🍯 어느 꿀존으로 갈까요?"
            setTextColor(p.text); textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), 0, 0, dp(12))
        })
        list.forEachIndexed { i, d ->
            val (name, sub, info) = Honey.parts(d)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = RippleDrawable(ColorStateList.valueOf(p.press), round(p.card, 14, p.line), null)
                isClickable = true
                setOnClickListener { go(d) }
            }
            row.addView(TextView(this).apply {
                text = "ABC".getOrElse(i) { '•' }.toString()
                setTextColor(Color.WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = round(if (d.lv >= Honey.CORE_LV || d.lv == 0) p.accent else p.sub, 18)
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(12) }
            })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
            col.addView(TextView(this).apply { text = name; setTextColor(p.text); textSize = 17f; setTypeface(typeface, Typeface.BOLD) })
            if (sub.isNotEmpty()) col.addView(TextView(this).apply { text = sub; setTextColor(p.sub); textSize = 13f; setPadding(0, dp(2), 0, 0) })
            col.addView(TextView(this).apply { text = info; setTextColor(p.text); textSize = 14f; setPadding(0, dp(4), 0, 0) })
            row.addView(col)
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        box.addView(TextView(this).apply {
            text = "닫기"; setTextColor(p.sub); textSize = 15f; gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { dlg?.dismiss() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        dlg = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(box)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout((resources.displayMetrics.widthPixels * 0.9).toInt(), WRAP_CONTENT)
            setOnDismissListener { finish() }
            show()
        }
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
        dlg?.dismiss()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun done(s: String) { toast(s); finish() }
    private fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()
}
