package com.rider.log

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Calendar

/**
 * 배포용: 기록 공유를 켠 사람의 '내 리포트'.
 * 매일 아침 리포트 페이지가 다운로드 사이트의 비밀 주소(앱 고유번호로 만든 해시)에 올라오고,
 * 앱은 하루 한 번(8시) list.json을 확인해서 새 리포트가 있으면 알림을 띄운다.
 * 리포트 내용이 바뀌어도 앱 업데이트는 필요 없음.
 */
object Report {
    private const val SITE = "https://ko123tp-collab.github.io/riderlog-download/r/"
    private const val CHANNEL = "report"
    private const val PREFS = "report"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun available(ctx: Context) = BuildConfig.SHARE && Share.enabled(ctx)

    /** 이 기기의 리포트 폴더 주소 */
    fun base(ctx: Context): String {
        val h = MessageDigest.getInstance("SHA-256").digest(("riderlog-report:" + Share.deviceId(ctx)).toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)
        return "$SITE$h/"
    }

    fun notifyOn(ctx: Context) = prefs(ctx).getBoolean("notify", true)

    fun setNotify(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("notify", on).apply()
        schedule(ctx)
    }

    fun infoJson(ctx: Context): String {
        val p = prefs(ctx)
        val o = JSONObject().put("available", available(ctx)).put("notify", notifyOn(ctx))
            .put("seen", p.getString("seen", "")).put("fetched", p.getLong("fetched", 0L))
        if (available(ctx)) o.put("base", base(ctx))
        o.put("list", try { JSONArray(p.getString("list", "[]")) } catch (e: Exception) { JSONArray() })
        return o.toString()
    }

    fun setSeen(ctx: Context, date: String) {
        prefs(ctx).edit().putString("seen", date).putString("notified", maxOf(date, prefs(ctx).getString("notified", "") ?: "")).apply()
        try { ctx.getSystemService(NotificationManager::class.java)?.cancel(7801) } catch (e: Exception) {}
    }

    /** 앱 안에서 여는 비공개 리포트 주소(MainActivity가 가로채서 보안 수신함에서 받아 옴) */
    const val LOCAL = "https://ko123tp-collab.github.io/__report/"

    /** 기기 키가 승인됐으면 보안 수신함에서 목록을 받는다. 실패하면 null(공개 주소로 넘어감). */
    private fun fetchSecure(ctx: Context): Boolean? {
        if (!Auth.approved(ctx)) return null
        val r = try { Auth.signed(ctx, "GET", "/report/list") } catch (e: Exception) { return null }
        if (r.code !in 200..299) return null
        val arr = try { JSONObject(String(r.bytes)).optJSONArray("reports") ?: JSONArray() } catch (e: Exception) { return null }
        val out = JSONArray()
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optString("date").length == 10 }
            .sortedByDescending { it.optString("date") }
            .forEach { out.put(JSONObject().put("date", it.optString("date")).put("title", it.optString("title")).put("url", LOCAL + it.optString("date"))) }
        prefs(ctx).edit().putString("list", out.toString()).putLong("fetched", System.currentTimeMillis()).apply()
        return true
    }

    /** 리포트 원본 HTML (앱 안 보기용). 없거나 실패하면 null */
    fun secureHtml(ctx: Context, date: String): ByteArray? {
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(date) || !Auth.approved(ctx)) return null
        val r = try { Auth.signed(ctx, "GET", "/report/$date") } catch (e: Exception) { return null }
        return if (r.code in 200..299) r.bytes else null
    }

    /** 외부 브라우저용 10분 링크 */
    fun secureLink(ctx: Context, date: String): String? {
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(date) || !Auth.approved(ctx)) return null
        val r = try { Auth.signed(ctx, "POST", "/report/link", JSONObject().put("date", date).toString().toByteArray()) } catch (e: Exception) { return null }
        if (r.code !in 200..299) return null
        val u = try { JSONObject(String(r.bytes)).optString("url") } catch (e: Exception) { "" }
        return if (u.startsWith(Auth.ORIGIN + "/v/")) u else null
    }

    /** list.json 받아서 저장 (날짜 내림차순). 실패하면 이전 목록 유지 */
    fun fetch(ctx: Context): Boolean {
        if (!available(ctx)) return false
        fetchSecure(ctx)?.let { return it }
        return try {
            val c = (URL(base(ctx) + "list.json?t=" + System.currentTimeMillis()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 20000; useCaches = false
            }
            val code = c.responseCode
            if (code == 404) { c.disconnect(); prefs(ctx).edit().putString("list", "[]").putLong("fetched", System.currentTimeMillis()).apply(); return true }
            if (code !in 200..299) { c.disconnect(); return false }
            val txt = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            val arr = JSONObject(txt).optJSONArray("reports") ?: JSONArray()
            val items = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optString("date").length == 10 }
                .sortedByDescending { it.optString("date") }
            val out = JSONArray()
            for (r in items) {
                val u = r.optString("url", r.optString("date") + "/")
                out.put(JSONObject().put("date", r.optString("date")).put("title", r.optString("title")).put("url", if (u.startsWith("http")) u else base(ctx) + u))
            }
            prefs(ctx).edit().putString("list", out.toString()).putLong("fetched", System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) { false }
    }

    fun fetchAsync(ctx: Context, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread { fetch(app); done?.invoke() }.start()
    }

    /** 새 리포트가 있고 아직 알리지 않았으면 알림 */
    fun notifyIfNew(ctx: Context) {
        if (!available(ctx) || !notifyOn(ctx)) return
        val p = prefs(ctx)
        val list = try { JSONArray(p.getString("list", "[]")) } catch (e: Exception) { return }
        if (list.length() == 0) return
        val top = list.getJSONObject(0)
        val d = top.optString("date")
        if (d <= (p.getString("seen", "") ?: "") || d <= (p.getString("notified", "") ?: "")) return
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "내 리포트", NotificationManager.IMPORTANCE_DEFAULT))
            val i = Intent(ctx, MainActivity::class.java).putExtra("tab", "home").putExtra("report", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(ctx, 78, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val md = d.substring(5).replace("-", "/").trimStart('0').replace("/0", "/")
            val n = android.app.Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_r)
                .setContentTitle("📊 새 리포트가 왔어요!")
                .setContentText("$md 운행 리포트를 확인해 보세요" + (top.optString("title").let { if (it.isBlank()) "" else " · $it" }))
                .setStyle(android.app.Notification.BigTextStyle().bigText("$md 운행 리포트를 확인해 보세요\n" + top.optString("title")))
                .setContentIntent(pi).setAutoCancel(true).build()
            nm.notify(7801, n)
            p.edit().putString("notified", d).apply()
        } catch (e: Exception) {}
    }

    /** 매일 아침 8시(조금 늦어도 됨) 확인 예약 */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, 79, Intent(ctx, ReportReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (!available(ctx) || !notifyOn(ctx)) { am.cancel(pi); return }
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 8); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= System.currentTimeMillis() + 60_000) c.add(Calendar.DAY_OF_MONTH, 1)
        try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi) } catch (e: Exception) { am.set(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi) }
    }
}

class ReportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) { Report.schedule(ctx); return }
        val pr = goAsync()
        Thread {
            try {
                // 아직 안 올라왔을 수 있어서 못 찾으면 30분 뒤 한 번 더
                Report.fetch(ctx)
                Report.notifyIfNew(ctx)
                val p = Report.prefs(ctx)
                val list = p.getString("list", "[]") ?: "[]"
                val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.KOREA).format(java.util.Date(System.currentTimeMillis() - 86400000L))
                if (!list.contains(today) && !p.getBoolean("retried", false)) {
                    p.edit().putBoolean("retried", true).apply()
                    val am = ctx.getSystemService(AlarmManager::class.java)
                    val pi = PendingIntent.getBroadcast(ctx, 79, Intent(ctx, ReportReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    am?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 30 * 60_000L, pi)
                } else {
                    p.edit().putBoolean("retried", false).apply()
                    Report.schedule(ctx)
                }
            } finally { pr.finish() }
        }.start()
    }
}
