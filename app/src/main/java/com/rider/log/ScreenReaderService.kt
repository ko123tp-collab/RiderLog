package com.rider.log

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1단계: 화면 구조 기록 모드.
 * 사용자가 고른 배달 앱의 화면 구조(글자, 버튼, 위치)를 운행 중에만 파일로 저장한다.
 * 이 파일을 보고 2단계에서 자동 인식 규칙을 만든다.
 * - 고르지 않은 앱은 읽지 않는다 (앱 이름 목록만 기억)
 * - 다른 앱을 대신 누르거나 조작하지 않는다
 * - 전화번호, 주소로 보이는 글자는 저장 전에 가린다
 */
class ScreenReaderService : AccessibilityService() {

    companion object {
        const val READ_GAP_MS = 200L
        /** 배너가 미끄러져 들어오는 동안 찍지 않게 잠깐 기다림 (12/9 실기기: 0.5초 넘게 움직임) */
        const val SHOT_DELAY_MS = 900L
        /** 다 내려온 배너 카드 높이(약 147px)의 하한 — 이보다 낮으면 아직 움직이는 중 */
        const val BANNER_MIN_H = 110
        /** 첫 촬영 뒤 다시 찍는 최대 횟수 */
        const val SHOT_TRIES = 3
        const val PREFS = "capture"
        const val BAEMIN = "com.woowahan.bros"
        const val COUPANG = "com.coupang.mobile.eats.courier"

        /** 자동 인식이 되는 앱 */
        fun isAuto(pkg: String) = pkg == BAEMIN || pkg == COUPANG

        /** 기록에 남기는 배달 앱 이름 */
        fun appOf(pkg: String): String? = when (pkg) { BAEMIN -> "baemin"; COUPANG -> "coupang"; else -> null }

        /**
         * 오버레이 버튼 기록의 배달 앱: 자동 인식이 켜져 있고, 인식 대상 앱(배민·쿠팡) 중 정확히 하나만
         * 골라져 있을 때만 그 앱. 그 밖에는 null(미확인)
         */
        fun buttonApp(ctx: Context): String? {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.getBoolean("on", false) || !isEnabled(ctx)) return null
            val sel = (p.getStringSet("apps", emptySet()) ?: emptySet()).filter { isAuto(it) }
            return if (sel.size == 1) appOf(sel[0]) else null
        }

        /** 계속 번갈아 바뀌는 안내 문구 — 같은 화면으로 취급 */
        private val ROTATING = setOf("새로운 대기배달을 0 배지로 알려드려요!", "현재 위치와 가까운 배차를 찾고 있어요")
        private const val MAX_NODES = 700
        private const val MAX_DEPTH = 45

        private val PHONE = Regex("0\\d{1,2}[-. ]?\\d{3,4}[-. ]?\\d{4}")
        private val ADDRESS = Regex(
            "(\\S+(로|길)\\s?\\d+)|(\\d+\\s?동\\s?\\d+\\s?호)|(\\d+\\s?층)|(\\d+\\s?호(?!점))|(아파트|오피스텔|빌라|맨션|타워|빌딩)|(\\S+(시|구)\\s\\S+(동|읍|면))"
        )

        /** 고객 요청사항 속 공동현관·문 비밀번호 */
        private val DOORCODE = Regex("(비번|비밀번호|현관|출입|도어|게이트|\\bpw\\b)", RegexOption.IGNORE_CASE)
        private val DIGITS = Regex("[#*]?\\d[\\d#*]{2,}")

        /** 마이페이지 '○○○ 라이더님' 실명 */
        private val NAME = Regex("\\S{1,10}\\s*(라이더님)")

        fun redact(s: String): String {
            var x = PHONE.replace(s, "[전화]")
            x = NAME.replace(x, "[이름] $1")
            if (DOORCODE.containsMatchIn(x)) x = DIGITS.replace(x, "[비번]")
            return if (ADDRESS.containsMatchIn(x)) "[주소]" else x
        }

        fun captureDir(ctx: Context): File = File(ctx.filesDir, "capture").also { it.mkdirs() }

        fun isEnabled(ctx: Context): Boolean {
            val list = android.provider.Settings.Secure.getString(
                ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return list.split(':').any { it.startsWith(ctx.packageName + "/") }
        }
    }

    private val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.KOREA)
    private val handler = Handler(Looper.getMainLooper())

    /** 화면을 읽은 마지막 시각 (0.5초 간격 제한용) */
    private var lastWalkTs = 0L
    private val recognizer = Recognizer()
    private val coupang = CoupangRecognizer()
    private var lastRemind = 0L

    /** 배달 앱은 운행 중인데 Rider Log 운행이 꺼져 있으면 알림 (30분에 한 번) */
    private fun remindIfWorking(pkg: String) {
        val now = System.currentTimeMillis()
        if (now - lastRemind < 30 * 60_000L) return
        val root = try { rootInActiveWindow } catch (e: Exception) { null } ?: return
        val working = try {
            if (pkg == COUPANG) root.packageName?.toString() == COUPANG &&
                (root.findAccessibilityNodeInfosByText("온라인 상태입니다").isNotEmpty() || root.findAccessibilityNodeInfosByText("고객님께 배달중").isNotEmpty())
            else root.findAccessibilityNodeInfosByViewId("$BAEMIN:id/신규배차_끄기버튼").isNotEmpty() ||
                root.findAccessibilityNodeInfosByViewId("$BAEMIN:id/신규배차_켜기버튼").isNotEmpty()
        } catch (e: Exception) {
            false
        }
        if (!working) return
        lastRemind = now
        val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
        nm.createNotificationChannel(android.app.NotificationChannel("remind", "운행 알림", android.app.NotificationManager.IMPORTANCE_HIGH))
        val pi = android.app.PendingIntent.getActivity(
            this, 7, android.content.Intent(this, MainActivity::class.java).putExtra("autostart", true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            2, android.app.Notification.Builder(this, "remind")
                .setSmallIcon(R.drawable.ic_stat_r)
                .setContentTitle(if (pkg == COUPANG) "쿠팡이츠는 운행 중이에요" else "배민은 운행 중이에요")
                .setContentText("눌러서 Rider Log 운행도 시작하세요")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
        )
    }
    private var lastSaveTs = 0L
    private var lastExactSig = 0
    private var lastNormSig = 0

    /** 0.2초 안에 또 바뀌면 바로 읽지 않고, 0.2초가 지난 시점에 마지막 화면을 한 번 더 읽음 (2026-12-08: 0.5초 → 0.2초, 콜 화면 변화 놓치지 않게) */
    private var pendingPkg: String? = null
    private val trailing = Runnable {
        val p = pendingPkg
        pendingPkg = null
        if (p != null) snapshot(p, "change")
    }

    override fun onInterrupt() {}

    // ---------- 흘림 판정 (2026-12-09 v113): 배너 게이지 촬영·1초 tick·배민 화면 떠남 ----------
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { recognizer.onAway() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 화면 촬영은 안드로이드 11(API 30)+. 그 아래는 onShot이 없어 인식기가 대체 규칙(처음 본 시각)을 씀
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) recognizer.onShot = { handler.postDelayed({ shoot(0) }, SHOT_DELAY_MS) }
        try { registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF)) } catch (e: Exception) {}
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOff) } catch (e: Exception) {}
        handler.removeCallbacks(tickRun)
        super.onDestroy()
    }

    private fun baeminSink() = TrackingService.instance?.sinkFor("baemin")

    private var ticking = false
    private val tickRun: Runnable = object : Runnable {
        override fun run() {
            ticking = false
            val sink = baeminSink() ?: return
            val now = System.currentTimeMillis()
            // 콜이 끝났는데 배너가 계속 떠 있으면(깜빡임 없이 다음 콜) 화면을 한 번 더 읽어 새 콜로 잡음
            if (try { recognizer.tick(now, sink) } catch (e: Exception) { false }) scheduleOrSnapshot(BAEMIN, now)
            ensureTick()
        }
    }

    /** 추적 중인 콜이 있을 때만 1초 tick */
    private fun ensureTick() {
        if (ticking || !recognizer.tracking()) return
        ticking = true
        handler.postDelayed(tickRun, 1000L)
    }

    /**
     * 배너 게이지 촬영 (API 30+). 2026-12-09 실기기: 배너는 위에서 미끄러져 내려오며 0.5초 넘게 움직임(처음엔 높이 0~55px, 다 뜨면 약 147px)
     * → 다 내려온 뒤(높이 110px 이상, 찍기 전후 위치가 같을 때)만 잼. 아니면 다시(최대 3번 더), 간격 제한도 1초 뒤 다시. 그 밖의 실패는 대체 규칙
     */
    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun shoot(tries: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return gauge(null, System.currentTimeMillis(), "sdk")
        fun again(why: String, wait: Long) {
            if (tries < SHOT_TRIES) handler.postDelayed({ shoot(tries + 1) }, wait) else gauge(null, System.currentTimeMillis(), why)
        }
        val b0 = bannerBounds() ?: return again("nobanner", 400L)
        if (b0.first.height() < BANNER_MIN_H) return again("short", 400L)
        val asked = System.currentTimeMillis()
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(res: AccessibilityService.ScreenshotResult) {
                    var sec: Double? = null
                    var info: JSONObject? = null
                    var why = "measure"
                    val shotTs = wallOf(res.timestamp, asked)
                    val hb = res.hardwareBuffer
                    try {
                        val b1 = bannerBounds()
                        val card = b0.first
                        if (b1 == null || kotlin.math.abs(b1.first.top - card.top) > 8 || kotlin.math.abs(b1.first.height() - card.height()) > 8) {
                            why = "moving"
                        } else {
                            // 하드웨어 비트맵은 바로 못 읽어서 소프트웨어로 복사, 쓰고 즉시 버림 (저장·전송 안 함)
                            val hw = Bitmap.wrapHardwareBuffer(hb, res.colorSpace)
                            val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            if (bmp == null) why = "bitmap"
                            else try {
                                val (m, dbg) = Gauge.measure(bmp, card, b0.second)
                                info = dbg
                                if (m != null) { sec = m.ratio * Recognizer.OFFER_WINDOW_MS / 1000.0; dbg.put("sec", sec) }
                            } finally { bmp.recycle() }
                        }
                    } catch (e: Exception) {
                        why = "error:" + e.javaClass.simpleName
                    } finally {
                        try { hb.close() } catch (e: Exception) {}
                    }
                    if (sec == null && why == "moving") return again("moving", 1000L)
                    gauge(sec, shotTs, if (sec == null) why else null, info)
                }

                override fun onFailure(code: Int) {
                    if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) again("code$code", 1000L)
                    else gauge(null, System.currentTimeMillis(), "code$code")
                }
            })
        } catch (e: Exception) {
            gauge(null, System.currentTimeMillis(), "error")
        }
    }

    /** 측정 결과를 인식기에 넘기고, 화면 기록에 측정값(전환 지점·폭·비율·지난 초)이나 실패 이유만 남김 */
    private fun gauge(sec: Double?, shotTs: Long, fail: String?, info: JSONObject? = null) {
        val sink = baeminSink()
        if (sink != null) try { recognizer.onGauge(sec, shotTs, sink) } catch (e: Exception) {}
        if (TrackingService.running) write((info ?: JSONObject()).put("ts", shotTs).put("pkg", BAEMIN).put("kind", "gauge").apply { if (fail != null) put("fail", fail) })
        ensureTick()
    }

    /** 촬영 시각(부팅 기준)을 벽시계로. 기준이 기기마다 달라 그럴듯한 쪽을 고르고, 아니면 결과 받은 시각 */
    private fun wallOf(t: Long, asked: Long): Long {
        val now = System.currentTimeMillis()
        val c = listOf(t to SystemClock.uptimeMillis(), t to SystemClock.elapsedRealtime(), t / 1_000_000 to SystemClock.elapsedRealtime(), t / 1_000_000 to SystemClock.uptimeMillis())
        for ((v, base) in c) { val w = now - (base - v); if (w in (asked - 300)..(now + 50)) return w }
        return now
    }

    /**
     * id로 노드 찾기. 배민 화면(React Native)의 id는 'com.woowahan.bros:id/…' 꼴이 아니라 이름만이라
     * findAccessibilityNodeInfosByViewId로는 못 찾음 (12/9 실기기: 배너가 보이는데 4번 모두 'nobanner') → 직접 훑음
     */
    private fun findId(node: AccessibilityNodeInfo, id: String, depth: Int): AccessibilityNodeInfo? {
        val v = node.viewIdResourceName
        if (v == id || v?.endsWith(":id/$id") == true) return node
        if (depth > MAX_DEPTH) return null
        for (i in 0 until node.childCount) {
            val c = try { node.getChild(i) } catch (e: Exception) { null } ?: continue
            findId(c, id, depth + 1)?.let { return it }
        }
        return null
    }

    /** 지금 배민 화면의 배너 카드 좌표와 오른쪽 아이콘 좌표 (배너는 화면 위·중간 등 위치가 바뀌므로 매번 노드에서) */
    private fun bannerBounds(): Pair<Rect, Rect?>? {
        val root = findRoot(BAEMIN) ?: return null
        fun rectOf(vid: String): Rect? {
            val n = try { findId(root, vid, 0) } catch (e: Exception) { null } ?: return null
            return Rect().also { n.getBoundsInScreen(it) }
        }
        val card = listOf("ai-mode-notification-card-0", "ai-mode-notification-item-0").firstNotNullOfOrNull { v -> rectOf(v)?.takeIf { it.width() > 50 } } ?: return null
        return card to rectOf("신규배차_주황색_토스트바_아이콘")?.takeIf { it.width() > 0 }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString() ?: return
        // 배민을 떠나 다른 앱(Rider Log 포함)으로 넘어감 → 돌아와서 보이는 배너는 다시 잰다 (알림창·키보드는 떠난 걸로 안 봄)
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != BAEMIN && pkg != "com.android.systemui") {
            val act = try { rootInActiveWindow?.packageName?.toString() } catch (e: Exception) { null }
            if (act != null && act != BAEMIN) recognizer.onAway()
        }
        if (pkg == packageName || pkg == "com.android.systemui") return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (isAuto(pkg) && TrackingService.running) TrackingService.markBaemin(this) // 테스트 운행 구분용 (배민·쿠팡이츠)

        // 어떤 앱이 쓰였는지 '이름'만 기억해서 설정 화면 목록에 보여 줌
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) rememberApp(pkg)

        if (!prefs.getBoolean("on", false)) return
        val selected = prefs.getStringSet("apps", emptySet()) ?: emptySet()
        if (pkg !in selected) return
        if (!TrackingService.running) { // 운행 중에만 기록. 대신 배민이 운행 중이면 알려 줌
            if (isAuto(pkg)) remindIfWorking(pkg)
            return
        }

        val now = System.currentTimeMillis()
        when (ev.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                val texts = JSONArray()
                for (t in ev.text) if (t != null) texts.put(redact(t.toString()))
                write(JSONObject().put("ts", now).put("pkg", pkg).put("kind", "noti").put("text", texts))
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                // 사용자가 배민에서 누른 버튼 (수락, 가게 도착, 픽업 완료 등) — 가장 확실한 신호
                val texts = JSONArray()
                for (t in ev.text) if (t != null) texts.put(redact(t.toString()))
                val o = JSONObject().put("ts", now).put("pkg", pkg).put("kind", "click").put("text", texts)
                ev.contentDescription?.let { o.put("cd", redact(it.toString())) }
                try {
                    ev.source?.viewIdResourceName?.let { o.put("id", it.substringAfter(":id/")) }
                } catch (e: Exception) {
                }
                write(o)
                scheduleOrSnapshot(pkg, now) // 누른 직후 바뀐 화면도 잡기
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                handler.removeCallbacks(trailing)
                pendingPkg = null
                snapshot(pkg, "window")
            }
            else -> scheduleOrSnapshot(pkg, now) // 내용 변경, 스크롤
        }
    }

    private fun scheduleOrSnapshot(pkg: String, now: Long) {
        val since = now - lastWalkTs
        if (since >= READ_GAP_MS) {
            handler.removeCallbacks(trailing)
            pendingPkg = null
            snapshot(pkg, "change")
        } else {
            pendingPkg = pkg
            handler.removeCallbacks(trailing)
            handler.postDelayed(trailing, READ_GAP_MS - since)
        }
    }

    private fun snapshot(pkg: String, kind: String) {
        val now = System.currentTimeMillis()
        lastWalkTs = now
        val root = findRoot(pkg) ?: return
        val nodes = JSONArray()
        val sig = StringBuilder()
        val raw = ArrayList<Recognizer.N>()
        walk(root, 0, nodes, sig, raw, false)
        try {
            if (pkg == BAEMIN) TrackingService.instance?.let { recognizer.onScreen(raw, now, it.sinkFor("baemin")); ensureTick() }
            else if (pkg == COUPANG) TrackingService.instance?.let { coupang.onScreen(raw, now, it.sinkFor("coupang")) }
        } catch (e: Exception) {
        }
        val exact = sig.toString().hashCode()
        val norm = sig.toString().replace(Regex("\\d"), "#").hashCode()
        if (exact == lastExactSig) return // 완전히 같은 화면
        // 숫자만 바뀐 경우(타이머 등)는 5초에 한 번만 저장
        if (norm == lastNormSig && now - lastSaveTs < 5000) return
        lastExactSig = exact
        lastNormSig = norm
        lastSaveTs = now
        write(
            JSONObject()
                .put("ts", now)
                .put("pkg", pkg)
                .put("kind", kind)
                .put("nodes", nodes)
        )
    }

    private fun findRoot(pkg: String): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (e: Exception) {
            null
        }
        if (active != null && active.packageName?.toString() == pkg) return active
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == pkg) return r
            }
        } catch (e: Exception) {
        }
        return null
    }

    private var doorNext = false

    /** inBanner: 콜 알림 배너 아래는 이름 없는 노드까지 전부 화면 기록에 남김 (게이지 노드 찾기·정확도 확인용, 2026-12-09) */
    private fun walk(node: AccessibilityNodeInfo, depth: Int, out: JSONArray, sig: StringBuilder, raw: ArrayList<Recognizer.N>, inBanner: Boolean) {
        if (out.length() >= MAX_NODES || depth > MAX_DEPTH) return
        val id = node.viewIdResourceName
        val banner = inBanner || id?.endsWith(":id/신규배차_주황색_토스트바") == true
        val idl = id?.lowercase() ?: ""
        // 로그인 화면(아이디·비밀번호)과 비밀번호 칸은 아예 읽지 않음
        val secret = node.isPassword || idl.contains("login") || idl.contains("password")
        var text = if (secret) null else node.text?.toString()
        val desc = if (secret) null else node.contentDescription?.toString()
        if (text != null && text in ROTATING) text = null
        raw.add(Recognizer.N(id?.substringAfter(":id/"), text ?: desc ?: ""))
        val clickable = node.isClickable
        if (!text.isNullOrBlank() || !desc.isNullOrBlank() || id != null || clickable || banner) {
            val j = JSONObject()
            j.put("d", depth)
            j.put("c", node.className?.toString()?.substringAfterLast('.') ?: "")
            if (id != null) j.put("id", id.substringAfter(":id/"))
            if (!text.isNullOrBlank()) {
                // '공동현관 비밀번호' 라벨과 번호가 따로 있는 화면: 라벨 바로 다음 글자의 숫자도 가림
                var t = redact(text)
                if (doorNext) t = DIGITS.replace(t, "[비번]")
                doorNext = text.length <= 20 && DOORCODE.containsMatchIn(text)
                j.put("t", t)
                sig.append(t).append('|')
            }
            if (!desc.isNullOrBlank()) {
                val d = redact(desc)
                j.put("cd", d)
                sig.append(d).append('|')
            }
            if (clickable) j.put("k", 1)
            if (!node.isEnabled) j.put("off", 1)
            val r = Rect()
            node.getBoundsInScreen(r)
            j.put("b", "${r.left},${r.top},${r.right},${r.bottom}")
            out.put(j)
        }
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (e: Exception) {
                null
            } ?: continue
            walk(child, depth + 1, out, sig, raw, banner)
        }
    }

    private fun rememberApp(pkg: String) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val raw = prefs.getString("seen", "") ?: ""
        val list = raw.split(',').filter { it.isNotBlank() && it != pkg }.toMutableList()
        list.add(0, pkg)
        prefs.edit().putString("seen", list.take(25).joinToString(",")).apply()
    }

    @Synchronized
    private fun write(o: JSONObject) {
        try {
            val f = File(captureDir(this), dayFmt.format(Date()) + ".jsonl")
            FileWriter(f, true).use { it.write(o.toString() + "\n") }
        } catch (e: Exception) {
        }
    }
}

/**
 * 콜 알림 배너 게이지 읽기 (2026-12-09 v113).
 * 배너 카드의 글자·아이콘이 없는 위·아래 가장자리 안쪽 가로줄을 왼쪽→오른쪽으로 훑어,
 * 진한 주황(왼쪽, 지난 시간)이 연한 주황(오른쪽)으로 바뀌는 지점 ÷ 카드 폭 = 지난 비율.
 * 배민은 다크 모드가 없지만 고정 색값 대신 '밝기가 확 바뀌는 지점'을 찾는다.
 */
object Gauge {
    class M(val x: Int, val width: Int, val ratio: Double)

    /** 한 줄 훑은 결과: 밝기 최저·최고, 모양 맞음 비율(fit), 자르는 점(k, 줄 안 위치) */
    class Scan(val lo: Double, val hi: Double, val fit: Double, val k: Int) {
        fun json(): JSONObject = JSONObject().put("lo", Math.round(lo)).put("hi", Math.round(hi)).put("fit", Math.round(fit * 100) / 100.0).put("k", k)
    }

    /** 한 줄 픽셀(ARGB, 카드 왼쪽 끝~오른쪽 끝)을 end(아이콘 앞)까지 훑음 */
    fun scan(row: IntArray, end: Int = row.size): Scan? {
        val w = row.size
        if (w < 40) return null
        val lum = DoubleArray(w) { val p = row[it]; 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255) }
        val m = maxOf(3, w / 25) // 둥근 모서리
        val a = m; val b = minOf(w - m, end)
        if (b - a < 20) return null
        val sm = DoubleArray(w)
        for (i in a until b) { var s = 0.0; var c = 0; for (k in maxOf(a, i - 2)..minOf(b - 1, i + 2)) { s += lum[k]; c++ }; sm[i] = s / c }
        var lo = Double.MAX_VALUE; var hi = -1.0
        for (i in a until b) { lo = minOf(lo, sm[i]); hi = maxOf(hi, sm[i]) }
        val thr = (lo + hi) / 2
        // 왼쪽은 진함(밝기 < thr), 오른쪽은 연함이 가장 잘 맞는 자르는 점
        val n = b - a
        var lightLeft = 0
        var darkRight = 0
        for (i in a until b) if (sm[i] < thr) darkRight++
        var best = -1; var bestK = a
        for (k in a..b) {
            val score = (k - a - lightLeft) + (n - (k - a) - darkRight)
            if (score > best) { best = score; bestK = k }
            if (k < b) { if (sm[k] < thr) darkRight-- else lightLeft++ }
        }
        return Scan(lo, hi, best.toDouble() / n, bestK)
    }

    /** 전환 비율. 대비가 약하거나 '왼쪽 진함·오른쪽 연함' 모양이 아니면 null */
    fun ratio(row: IntArray, end: Int = row.size): Double? {
        val s = scan(row, end) ?: return null
        if (s.hi - s.lo < 25 || s.fit < 0.9) return null
        return s.k.toDouble() / row.size
    }

    /** 카드 위·아래 가장자리 안쪽 두 줄, 아이콘 앞까지. 측정값(M)과 화면 기록용 숫자(픽셀 없음) */
    fun measure(bmp: Bitmap, card: Rect, icon: Rect?): Pair<M?, JSONObject> {
        val dbg = JSONObject().put("b", "${card.left},${card.top},${card.right},${card.bottom}")
        val l = maxOf(0, card.left); val r = minOf(bmp.width, card.right)
        val w = r - l
        if (w < 40) return null to dbg.put("why", "width")
        val end = if (icon != null && icon.left in (l + 1) until r) icon.left - l - 8 else w
        dbg.put("end", end)
        val inset = maxOf(3, card.height() / 8)
        val ys = listOf(card.top + inset, card.bottom - 1 - inset).filter { it in 0 until bmp.height }
        val rows = JSONArray()
        val got = ArrayList<Double>()
        for (y in ys) {
            val row = IntArray(w); bmp.getPixels(row, 0, w, l, y, w, 1)
            scan(row, end)?.let { rows.put(it.json().put("y", y)) }
            ratio(row, end)?.let { got.add(it) }
        }
        dbg.put("rows", rows)
        if (got.isEmpty()) return null to dbg.put("why", "shape")
        if (got.size == 2 && kotlin.math.abs(got[0] - got[1]) > 0.05) return null to dbg.put("why", "rows")
        val ratio = got.average()
        dbg.put("x", l + (ratio * w).toInt()).put("w", w).put("ratio", Math.round(ratio * 1000) / 1000.0)
        return M(l + (ratio * w).toInt(), w, ratio) to dbg
    }
}
