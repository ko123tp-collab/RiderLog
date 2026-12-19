package com.rider.log

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.Notification
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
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
        /** 배민은 운행 중인데 Rider Log 운행이 꺼져 있을 때 이만큼 지나면 알림 (2026-12-09 v115) */
        const val REMIND_AFTER_MS = 5 * 60_000L
        /** 알림을 보낸 뒤 다시 보내는 간격 */
        const val REMIND_GAP_MS = 30 * 60_000L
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

    /**
     * 배달 앱은 운행 중인데 Rider Log 운행이 꺼져 있으면 알림.
     * 2026-12-09 v115: 배민 id에는 'com.woowahan.bros:id/' 앞부분이 없어 id로 바로 찾지 못하던 문제 → 화면을 훑어 id 끝부분으로 찾음.
     * 배민은 운행 화면(배차 켜기·끄기 버튼)을 처음 본 뒤 5분이 지나도 Rider Log 운행이 꺼져 있으면 알림, 그 뒤 30분에 한 번.
     * 쿠팡이츠는 예전 그대로(보이면 바로, 30분에 한 번).
     */
    private var lastRemind = 0L
    private var lastCheck = 0L
    private var workSince = 0L
    private var workSeen = 0L
    private val remindRun = Runnable { remindLater() }

    private fun remindIfWorking(pkg: String) {
        val now = System.currentTimeMillis()
        if (now - lastCheck < 5_000L) return // 화면 훑기는 5초에 한 번만
        lastCheck = now
        val working = try {
            if (pkg == COUPANG) {
                val root = rootInActiveWindow ?: return
                root.packageName?.toString() == COUPANG &&
                    (root.findAccessibilityNodeInfosByText("온라인 상태입니다").isNotEmpty() || root.findAccessibilityNodeInfosByText("고객님께 배달중").isNotEmpty())
            } else {
                val root = findRoot(BAEMIN) ?: return
                hasId(root, setOf("신규배차_끄기버튼", "신규배차_켜기버튼"), 0)
            }
        } catch (e: Exception) {
            false
        }
        if (!working) return
        if (pkg == COUPANG) {
            if (now - lastRemind >= REMIND_GAP_MS) sendRemind(pkg)
            return
        }
        workSeen = now
        if (workSince == 0L) {
            workSince = now
            handler.removeCallbacks(remindRun)
            handler.postDelayed(remindRun, REMIND_AFTER_MS)
        } else if (now - workSince >= REMIND_AFTER_MS && now - lastRemind >= REMIND_GAP_MS) sendRemind(pkg)
    }

    /** 배민 운행 화면을 처음 본 지 5분: 그사이 Rider Log 운행을 켰거나 배민 운행 화면이 10분 넘게 안 보였으면 보내지 않음 */
    private fun remindLater() {
        val now = System.currentTimeMillis()
        if (TrackingService.running || workSince == 0L) { workSince = 0L; return }
        if (now - workSeen > 2 * REMIND_AFTER_MS) { workSince = 0L; return }
        if (now - lastRemind >= REMIND_GAP_MS) sendRemind(BAEMIN)
    }

    /** id 끝부분(':id/' 뒤)이 맞는 노드가 있는가 (배민은 앞부분 없이 오기도 함) */
    private fun hasId(node: AccessibilityNodeInfo, ids: Set<String>, depth: Int): Boolean {
        if (depth > MAX_DEPTH) return false
        node.viewIdResourceName?.let { if (it.substringAfter(":id/") in ids) return true }
        for (i in 0 until node.childCount) {
            val ch = try { node.getChild(i) } catch (e: Exception) { null } ?: continue
            if (hasId(ch, ids, depth + 1)) return true
        }
        return false
    }

    private fun sendRemind(pkg: String) {
        lastRemind = System.currentTimeMillis()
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

    // ---------- 흘림 판정 (2026-12-09 v113, v115 '[신규]' 알림): 1초 tick·배민 화면 떠남 ----------
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { recognizer.onAway() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try { registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF)) } catch (e: Exception) {}
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOff) } catch (e: Exception) {}
        handler.removeCallbacks(tickRun)
        handler.removeCallbacks(remindRun)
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString() ?: return
        // 배민을 떠나 다른 앱(Rider Log 포함)으로 넘어감 → 돌아와서 보이는 배너는 다시 판정 (알림창·키보드는 떠난 걸로 안 봄)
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
        if (!TrackingService.running) { // 화면 기록은 운행 중에만. 대신 배민이 운행 중이면 알려 줌
            if (isAuto(pkg) && ev.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                remindIfWorking(pkg)
                pausedRead(pkg) // 일시정지·운행 밖에도 수락·도착·픽업·완료·미션은 기록 (2026-12-19)
            }
            return
        }
        workSince = 0L

        val now = System.currentTimeMillis()
        when (ev.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                // 이벤트 글자는 비어 오므로 알림 객체의 제목·내용에서 읽음 (2026-12-09 v115). 가림 규칙 그대로
                val raw = ArrayList<String>()
                for (t in ev.text) if (t != null && t.isNotBlank()) raw.add(t.toString())
                val n = try { ev.parcelableData as? Notification } catch (e: Exception) { null }
                val o = JSONObject().put("ts", now).put("pkg", pkg).put("kind", "noti")
                if (n != null) try {
                    val x = n.extras
                    x?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("title", redact(it)); raw.add(it) }
                    (x?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x?.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("body", redact(it)); raw.add(it) }
                    if (raw.isEmpty()) n.tickerText?.toString()?.takeIf { it.isNotBlank() }?.let { raw.add(it) }
                } catch (e: Exception) {
                }
                val texts = JSONArray()
                for (t in ev.text) if (t != null) texts.put(redact(t.toString()))
                write(o.put("text", texts))
                // 배민커넥트 '[신규]' 알림 = 콜이 뜬 시각 (판정에는 시각만 씀)
                if (pkg == BAEMIN && raw.any { it.contains("[신규]") }) {
                    try { recognizer.onPush(now) } catch (e: Exception) {}
                }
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

    /**
     * 일시정지·운행 밖 (2026-12-19 마스터): "운행 기록은 모든 기록을 보관하려는 것" — 앱 패치하느라 일시정지한 동안
     * 배민에서 누른 수락·완료가 빠져 건수·금액이 안 맞던 문제. 운행을 다시 켜지는 않고(패치 중 켜지면 곤란),
     * 화면 기록 파일도 안 남기고, 인식만 해서 [PausedSink]로 가장 최근 운행에 원래 시각 그대로 넣음.
     */
    private var lastPausedRead = 0L
    private fun pausedRead(pkg: String) {
        val now = System.currentTimeMillis()
        if (now - lastPausedRead < READ_GAP_MS) return
        lastPausedRead = now
        try {
            val root = findRoot(pkg) ?: return
            val raw = ArrayList<Recognizer.N>()
            walk(root, 0, JSONArray(), StringBuilder(), raw, false)
            if (pkg == BAEMIN) recognizer.onScreen(raw, now, PausedSink(this, "baemin"))
            else if (pkg == COUPANG) coupang.onScreen(raw, now, PausedSink(this, "coupang"))
        } catch (e: Exception) {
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

    /** inBanner: 콜 알림 배너 아래는 이름 없는 노드까지 전부 화면 기록에 남김 (정확도 확인용, 2026-12-09) */
    private fun walk(node: AccessibilityNodeInfo, depth: Int, out: JSONArray, sig: StringBuilder, raw: ArrayList<Recognizer.N>, inBanner: Boolean) {
        if (out.length() >= MAX_NODES || depth > MAX_DEPTH) return
        val id = node.viewIdResourceName
        val banner = inBanner || id?.substringAfter(":id/") == "신규배차_주황색_토스트바"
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
