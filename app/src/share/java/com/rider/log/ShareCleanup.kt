package com.rider.log

import android.content.Context
import org.json.JSONObject

/**
 * 지인용(S) 재정 기록 정리 (명세 2.10). 지인용 설치 파일에만 들어간다.
 * 지금은 꺼 둠(ENABLED=false): 마스터가 지인용 앱으로 확인한 뒤 켠다.
 * 차감률 고정값(feeFrozen)이 저장되기 전에는 실행하지 않는다.
 */
object ShareCleanup {
    const val ENABLED = false

    private val TABLES = listOf("bank_tx", "pot_log", "plans", "party_map", "loans", "vault", "tickets")
    private val MONEY_KEYS = listOf("wish", "saveLog", "passExpect", "lastCheck", "checks", "consumed")
    private val SETTING_KEYS = listOf("potApps", "extraPots", "bankName", "parkName")

    /** 화면용 상태: {enabled, done, ready} */
    @JvmStatic
    fun state(ctx: Context): String {
        val p = ctx.getSharedPreferences(Money.PREFS, Context.MODE_PRIVATE)
        val ready = Money.settings(ctx).has("feeFrozen")
        return JSONObject().put("enabled", ENABLED && BuildConfig.SHARE).put("done", p.contains("financeCleanup")).put("ready", ready).toString()
    }

    /** 사용자가 안내 창에서 [확인]을 눌렀을 때만 부름. 성공하면 "ok" */
    @JvmStatic
    fun run(ctx: Context): String {
        if (!ENABLED || !BuildConfig.SHARE) return "off"
        val p = ctx.getSharedPreferences(Money.PREFS, Context.MODE_PRIVATE)
        if (p.contains("financeCleanup")) return "done"
        if (!Money.settings(ctx).has("feeFrozen")) return "not_ready"
        val d = Db.get(ctx).writableDatabase
        val counts = JSONObject()
        d.beginTransaction()
        try {
            for (t in TABLES) {
                val exists = d.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(t)).use { it.moveToFirst() }
                if (!exists) continue
                counts.put(t, d.rawQuery("SELECT COUNT(*) FROM $t", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L })
                d.delete(t, null, null)
            }
            d.execSQL("UPDATE bill_paid SET tx_id = NULL, log_id = NULL")
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        val e = p.edit()
        for (k in MONEY_KEYS) e.remove(k)
        e.putString("financeCleanupCounts", counts.toString()).apply()
        val s = try { JSONObject(p.getString("settings", "{}")) } catch (x: Exception) { JSONObject() }
        for (k in SETTING_KEYS) s.remove(k)
        p.edit().putString("settings", s.toString()).putLong("financeCleanup", System.currentTimeMillis()).apply()
        return "ok"
    }
}
