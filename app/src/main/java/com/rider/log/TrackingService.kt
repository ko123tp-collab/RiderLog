package com.rider.log

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 운행 중에 돌아가는 서비스.
 * - GPS 경로를 5초마다 저장
 * - 화면 위에 오버레이 버튼(수락/거절/가게 도착/픽업 완료/배달 완료/되돌리기)을 띄움
 */
class TrackingService : Service(), LocationListener, Recognizer.Sink {

    companion object {
        /** 배차 연구 기록 종류 (2026-12-08): 콜 알림 배너 뜸·흘림·배차 켜기/끄기 */
        val RESEARCH_TYPES = setOf("NOTIFY", "LAPSE", "DISPATCH_ON", "DISPATCH_OFF")
        const val ACTION_START = "com.rider.log.START"
        const val ACTION_STOP = "com.rider.log.STOP"
        const val ACTION_OVERLAY = "com.rider.log.OVERLAY"
        const val ACTION_CAMERAS = "com.rider.log.CAMERAS"
        const val ACTION_STATUS = "com.rider.log.STATUS"

        fun camAlertEnabled(ctx: android.content.Context): Boolean =
            ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).getBoolean("camAlert", true)

        fun overlayEnabled(ctx: android.content.Context): Boolean =
            ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).getBoolean("overlay", false)
        private const val CHANNEL = "tracking"
        private const val STILL_ID = 3

        @Volatile
        var running = false

        @Volatile
        var instance: TrackingService? = null

        /** 이번 운행 중 배민 앱을 한 번이라도 켰는지 (안 켰으면 테스트 운행으로 보고 기록 안 남김) */
        @Volatile
        var baeminSeen = false

        fun markBaemin(ctx: android.content.Context) {
            if (baeminSeen) return
            baeminSeen = true
            val id = instance?.shiftId ?: return
            ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).edit().putLong("bmShift", id).apply()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val db by lazy { Db.get(this) }

    private var wm: WindowManager? = null
    private var bar: View? = null
    private var handleView: TextView? = null
    private var panel: View? = null
    private var panelTimeout: Runnable? = null
    private var pendingSkip: (() -> Unit)? = null

    private var shiftId = 0L
    private var lastLoc: Location? = null
    private var lastPointTs = 0L

    private val buttons = listOf(
        Triple("수락", "ACCEPT", 0xFF16A34A.toInt()),
        Triple("거절", "REJECT", 0xFFDC2626.toInt()),
        Triple("도착", "ARRIVE", 0xFF2563EB.toInt()),
        Triple("픽업", "PICKUP", 0xFF7C3AED.toInt()),
        Triple("완료", "DELIVER", 0xFFF2611D.toInt()),
        Triple("↶ 취소", "UNDO", 0xFF374151.toInt())
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finishShift()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STATUS) {
            // 알림창 '지금 상황' 버튼: 바로 읽어 줌
            if (running) Thread {
                val t = try { Secretary.status(this) } catch (e: Exception) { null }
                if (t != null) main.post { alerter?.speak(t) }
            }.start()
            return START_STICKY
        }
        if (intent?.action == ACTION_CAMERAS) {
            if (running) reloadCameras()
            return START_STICKY
        }
        if (intent?.action == ACTION_OVERLAY) {
            // 설정에서 오버레이를 켜고 끌 때
            if (running) {
                if (overlayEnabled(this)) {
                    if (bar == null) showBar()
                } else {
                    removeBar()
                }
            }
            return START_STICKY
        }
        val open = db.openShiftId()
        // 시스템이 서비스를 재시작했는데 진행 중인 운행이 없으면 그냥 종료
        if (intent == null && open == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startAsForeground()
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        shiftId = open ?: db.startShift(System.currentTimeMillis())
        try { TimeGoal.onStart(this, shiftId, db.openShiftStart() ?: System.currentTimeMillis(), open == null) } catch (e: Exception) {}
        if (!running) {
            running = true
            instance = this
            stillSince = System.currentTimeMillis(); stillAt = null; stillSentAt = 0L
            baeminSeen = getSharedPreferences("app", MODE_PRIVATE).getLong("bmShift", -1L) == shiftId
            db.purgeDropAddresses()
            alerter = Alerter(this)
            Thread { try { if (open == null) db.purgeTestShifts() } catch (e: Exception) {}; try { db.purgeDupDelivers() } catch (e: Exception) {} }.start()
            reloadCameras()
            startLocation()
            main.postDelayed(syncTick, 15 * 60_000L)
            main.postDelayed(gameTick, 60_000L)
            main.postDelayed(notifTick, 5_000L)
            main.postDelayed(secTick, 20_000L)
            if (open == null || intent != null) {
                Adventure.resetTrail()
                // 시작 인사는 출발 전이라 바로 말함 (GPS·정지 기다리지 않음)
                Thread {
                    val hi = try { Secretary.onStart(this) } catch (e: Exception) { null }
                    if (hi != null) main.postDelayed({ if (running) alerter?.speak(hi) }, 600)
                }.start()
            }
            if (overlayEnabled(this)) showBar()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacks(syncTick)
        main.removeCallbacks(gameTick)
        main.removeCallbacks(notifTick)
        alerter?.shutdown()
        alerter = null
        cleanup()
        running = false
        super.onDestroy()
    }

    /** 운행 중 15분마다 서버(GitHub)로 자동 업로드 */
    private val syncTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            Sync.runAsync(this@TrackingService)
            Share.runAsync(this@TrackingService)
            main.postDelayed(this, 15 * 60_000L)
        }
    }

    /** 테스트 운행인지: 배민을 한 번도 안 켰고, 배달 기록도 없고, 짧은 운행 */
    private fun isTestShift(): Boolean {
        val start = db.openShiftStart() ?: return false
        val dur = System.currentTimeMillis() - start
        if (dur > 2 * 3600_000L) return false // 2시간 넘게 켜 둔 건 일단 남김
        if (db.shiftActivity(shiftId) > 0) return false
        if (baeminSeen) return false
        // 화면 읽기(접근성)가 꺼져 있으면 배민을 켰는지 알 수 없으니 10분 미만만 테스트로 봄
        if (!ScreenReaderService.isEnabled(this) && dur > 10 * 60_000L) return false
        return true
    }

    private fun finishShift() {
        val test = try { isTestShift() } catch (e: Exception) { false }
        instance = null
        main.removeCallbacks(syncTick)
        main.removeCallbacks(gameTick)
        main.removeCallbacks(notifTick)
        main.removeCallbacks(secTick)
        if (!test) Sync.runAsync(this) // 운행 종료 시 마지막 업로드 (테스트 운행은 지운 뒤에 올림)
        if (!test) main.postDelayed({ Share.runAsync(applicationContext) }, 3000) // 운행 종료 기록 반영 뒤 공유
        alerter?.shutdown()
        alerter = null
        clearStill()
        try { TimeGoal.onStop(this) } catch (e: Exception) {} // 퇴근이면 금액 가리기가 풀려 마무리 인사에 금액이 나옴
        // 비서 마무리 인사 (따로 음성을 잠깐 띄워서 말하고 정리)
        try {
            val bye = if (test) (if (Secretary.level(this) > 0) "테스트 운행이라 기록은 안 남길게요, 마스터." else null) else Secretary.endLine(this)
            Secretary.clear()
            if (bye != null) {
                val a = Alerter(applicationContext)
                main.postDelayed({ a.speak(bye) }, 400)
                main.postDelayed({ a.shutdown() }, 20_000L)
            }
        } catch (e: Exception) {
        }
        db.endShift(System.currentTimeMillis())
        if (test) {
            try { db.deleteShift(shiftId) } catch (e: Exception) {}
            Sync.runAsync(this) // 혹시 이미 올라간 기록이 있으면 지운 상태로 다시 올림
        }
        baeminSeen = false
        cleanup()
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanup() {
        try {
            getSystemService(LocationManager::class.java)?.removeUpdates(this)
        } catch (e: Exception) {
        }
        pendingSkip?.invoke()
        removePanel()
        removeBar()
    }

    private fun removeBar() {
        bar?.let {
            try {
                wm?.removeView(it)
            } catch (e: Exception) {
            }
        }
        bar = null
    }

    /** 상단 알림: 오늘의 보스 진행 상황 (목표 전엔 페이즈, 처치 후엔 저축, 그 뒤엔 버닝 타임) */
    private fun buildNotif(pi: PendingIntent? = null): Notification {
        val intent = pi ?: PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val r = try { Money.raid(this) } catch (e: Exception) { null }
        // 이번 주 권 내 수락률·시간당 완료 (2026-12-09): 알림 머리줄에 늘 보이게
        val acc = try { AcceptRate.line(AcceptRate.live(this), !TimeGoal.isMode(this)) } catch (e: Exception) { "" }
        // 실험 퀘스트 안내 한 줄은 10분 동안 알림 본문 맨 위에
        val exp = expLine?.takeIf { System.currentTimeMillis() < expLineUntil }
        // 지사 콜지수 (2026-12-25 마스터): 상단바 아이콘 = 지수, 알림을 내리면 인원까지
        val ci = if (CallIndex.on(this)) CallIndex.poll(this) else null
        val ciLine = if (CallIndex.on(this)) CallIndex.line(ci, System.currentTimeMillis()) else ""
        val b = Notification.Builder(this, CHANNEL)
            .setContentTitle(r?.title ?: "Rider Log · 운행 중")
            .setContentText(exp ?: r?.text ?: "이동 경로와 배달 기록을 저장하고 있어요")
            .setSmallIcon(R.drawable.ic_stat_r)
            .setContentIntent(intent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (ciLine.isNotEmpty()) try { b.setSmallIcon(CallIndex.icon(ci, System.currentTimeMillis())) } catch (e: Exception) {}
        if (acc.isNotEmpty()) b.setSubText(acc)
        try {
            val st = PendingIntent.getService(
                this, 3, Intent(this, TrackingService::class.java).setAction(ACTION_STATUS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            b.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_r), "🔊 지금 상황", st).build())
            // 🍯 꿀존 길찾기 (2026-12-19 마스터): 가장 가까운 꿀존 핵심으로 카카오맵 길찾기
            val hn = PendingIntent.getActivity(
                this, 4, Intent(this, HoneyNavActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            b.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_r), "🍯 꿀존 길찾기", hn).build())
        } catch (e: Exception) {
        }
        if (r != null) {
            val big = (if (exp != null) exp + "\n" else "") + (if (ciLine.isNotEmpty()) ciLine + "\n" else "") + r.big
            b.setStyle(Notification.BigTextStyle().bigText(if (acc.isNotEmpty()) big + "\n" + acc else big))
            if (r.max > 0) b.setProgress(r.max, r.prog.coerceIn(0, r.max), false)
        } else if (ciLine.isNotEmpty()) b.setStyle(Notification.BigTextStyle().bigText(ciLine + (if (acc.isNotEmpty()) "\n" + acc else "")))
        return b.build()
    }

    @Volatile private var expLine: String? = null
    @Volatile private var expLineUntil = 0L

    fun refreshNow() = refreshNotif()

    // ---------------- 운행 끄는 걸 잊었을 때 (2026-12-26 마스터: 20분) ----------------
    // 20분 동안 100m 넘게 움직이지 않았고 배달 기록도 없으면 알림을 한 번. 자동으로 끄지는 않는다.
    @Volatile private var stillSince = 0L
    @Volatile private var stillAt: Location? = null
    @Volatile private var stillSentAt = 0L

    private fun onMoved(loc: Location) {
        if (loc.hasAccuracy() && loc.accuracy > 60) return
        val a = stillAt
        if (a != null && loc.distanceTo(a) <= 100f) return
        stillAt = loc
        if (a == null) return
        stillSince = System.currentTimeMillis()
        if (stillSentAt > 0) clearStill()
    }

    private fun clearStill() {
        stillSentAt = 0L
        try { getSystemService(NotificationManager::class.java)?.cancel(STILL_ID) } catch (e: Exception) {}
    }

    private fun stillCheck() {
        val now = System.currentTimeMillis()
        val lastEv = db.lastWorkEvent(shiftId)
        if (stillSentAt > 0) { if (lastEv > stillSentAt) clearStill(); return }
        if (now - maxOf(stillSince, lastEv) < TimeGoal.STILL_MS) return
        stillSentAt = now
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel("remind", "운행 알림", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(this, 8, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val t = "20분 동안 움직임도 배달 기록도 없어요. 쉬는 중이면 일시 정지를 눌러 주세요"
        nm.notify(STILL_ID, Notification.Builder(this, "remind").setSmallIcon(R.drawable.ic_stat_r).setContentTitle("아직 운행 중이세요?")
            .setContentText(t).setStyle(Notification.BigTextStyle().bigText(t)).setContentIntent(pi).setAutoCancel(true).build())
    }

    private fun refreshNotif() {
        if (!running) return
        Thread {
            try {
                val n = buildNotif()
                main.post { if (running) getSystemService(NotificationManager::class.java)?.notify(1, n) }
            } catch (e: Exception) {
            }
        }.start()
    }

    private val notifTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            refreshNotif()
            main.postDelayed(this, 60_000L)
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, "운행 기록", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = buildNotif(pi)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(1, n)
        }
    }

    // ---------------- GPS ----------------

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val lm = getSystemService(LocationManager::class.java) ?: return
        try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { lastLoc = it }
        } catch (e: Exception) {
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, CamBeep.GPS_SLOW_MS, 0f, this, Looper.getMainLooper())
            gpsFast = false
        } catch (e: Exception) {
        }
        try {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10000L, 0f, this, Looper.getMainLooper())
        } catch (e: Exception) {
        }
    }

    private var gpsFast = false
    private var gpsMoveTs = 0L

    /** 카메라 300m 안에서 달리는 동안만 GPS 를 1초마다 받음 (같은 수신기로 다시 요청하면 간격만 바뀜) */
    @SuppressLint("MissingPermission")
    private fun tuneGps(loc: Location) {
        val now = System.currentTimeMillis()
        if (!loc.hasSpeed() || loc.speed >= 2.0f) gpsMoveTs = now
        val nearest = if (cams.isEmpty() || !camAlertEnabled(this)) Double.MAX_VALUE else cams.minOf { Db.dist(loc.latitude, loc.longitude, it.lat, it.lng) }
        val want = CamBeep.fast(gpsFast, nearest, now - gpsMoveTs)
        if (want == gpsFast) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, if (want) CamBeep.GPS_FAST_MS else CamBeep.GPS_SLOW_MS, 0f, this, Looper.getMainLooper())
            gpsFast = want
        } catch (e: Exception) {
        }
    }

    override fun onLocationChanged(loc: Location) {
        val prev = lastLoc
        // GPS 값이 최근에 있으면 부정확한 네트워크 위치는 무시
        if (loc.provider == LocationManager.NETWORK_PROVIDER && prev != null &&
            prev.provider == LocationManager.GPS_PROVIDER && loc.time - prev.time < 15000
        ) return
        lastLoc = loc
        try { onMoved(loc) } catch (e: Exception) {}
        val now = System.currentTimeMillis()
        if (now - lastPointTs >= 4000) {
            lastPointTs = now
            db.addPoint(
                shiftId, now, loc.latitude, loc.longitude,
                if (loc.hasSpeed()) loc.speed else null,
                if (loc.hasAccuracy()) loc.accuracy else null
            )
        }
        if (loc.provider == LocationManager.GPS_PROVIDER) {
            checkCameras(loc)
            tuneGps(loc)
        }
        try { Adventure.onLocation(loc) } catch (e: Exception) {}
        try { Secretary.tick(this, loc) { t -> main.post { if (running) alerter?.speak(t) } } } catch (e: Exception) {}
    }

    /** 비서: 20초마다 상황(대기·빈 시간·금액 달성 등)을 살펴서 할 말을 줄 세움 */
    private val secTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            Thread {
                try { Adventure.poll(this@TrackingService) } catch (e: Exception) {}
                try { Secretary.poll(this@TrackingService) } catch (e: Exception) {}
                try { timeCheck() } catch (e: Exception) {}
                try { stillCheck() } catch (e: Exception) {}
                // 실험 퀘스트: 외곽 콜사 안내는 한 번만, 음성(음성 안내가 켜져 있을 때) + 알림줄 (2026-12-17)
                try {
                    Experiment.poll(this@TrackingService) { voice, line ->
                        main.post {
                            if (!running) return@post
                            expLine = line; expLineUntil = System.currentTimeMillis() + Experiment.FOLLOW_MS
                            alerter?.speak(voice)
                            refreshNotif()
                        }
                    }
                } catch (e: Exception) {}
            }.start()
            main.postDelayed(this, 20_000L)
        }
    }

    // ---------------- 배달 앱(배민·쿠팡이츠) 화면 자동 인식 결과 기록 ----------------

    override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) =
        autoEvent(type, ts, store, amount, note, addr, null)

    /** 인식기마다 배달 앱 이름을 붙여 기록하는 통로 ('baemin' / 'coupang') */
    fun sinkFor(app: String): Recognizer.Sink = object : Recognizer.Sink {
        override fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?) =
            this@TrackingService.autoEvent(type, ts, store, amount, note, addr, app)
        override fun autoEndShift() = this@TrackingService.autoEndShift()
        override fun mission(from: Long, to: Long, tiers: List<Pair<Int, Int>>, prog: Int?, ts: Long) {
            try { Missions.upsert(this@TrackingService, app, from, to, tiers, prog, ts, "auto") } catch (e: Exception) {}
        }
    }

    fun autoEvent(type: String, ts: Long, store: String?, amount: Int?, note: String?, addr: String?, app: String?) {
        main.post {
            if (!running) return@post
            // 오버레이 버튼으로 이미 누른 기록이 있으면 중복 저장 안 함
            val window = if (type == "OFFER" || type == "ACCEPT" || type == "REJECT") 8_000L else 60_000L
            // 배차 연구 기록(콜 알림·흘림·배차 켜기/끄기)은 1분 안에 여러 번 생길 수 있어 중복 검사 안 함 (2026-12-08)
            val research = type in RESEARCH_TYPES
            // 수락·거절은 같은 가게일 때만 중복으로 봄 (2026-12-11): 묶음 콜은 카드마다 같은 순간에 수락·거절이 나오는데
            // 8초 안 같은 종류면 다 버려서 첫 카드 것만 남았음(마스터 묶음 18번 중 17번, 벤리붕이 다수). 직접 누른 기록(source 없음)은 그대로 중복 처리
            val dupKey = if (type == "ACCEPT" || type == "REJECT") listOfNotNull(store, note).joinToString(" · ") else Db.orderCode(note)
            if (type != "OFFER" && type != "READY" && !research && db.hasNear(shiftId, type, ts, window, dupKey)) return@post
            if (type == "DELIVER" && db.isDupDeliver(shiftId, ts, amount, note)) return@post
            if (type == "DELIVER" && note == CoupangRecognizer.HISTORY) {
                // 쿠팡 내 수입 내역으로 보충한 완료: 이번 운행 것만, 같은 가게·금액 완료가 3분 안에 이미 있으면 건너뜀
                val start = db.openShiftStart() ?: return@post
                if (ts < start || ts > System.currentTimeMillis() + 60_000L) return@post
                if (db.hasDeliverLike(shiftId, ts, amount, store?.let { db.storeByName(it) }, 3 * 60_000L)) return@post
            }
            // 보류했다가 나중에 정한 수락·거절은 그때 위치를 모르니 비워 둠
            val loc = if ((type == "ACCEPT" || type == "REJECT") && System.currentTimeMillis() - ts > 60_000L) null else lastLoc
            var storeId: Long? = null
            if (store != null && (type == "ARRIVE" || type == "PICKUP" || type == "READY" || type == "DELIVER")) {
                storeId = db.storeByName(store)
                if (storeId == null && loc != null && (type == "ARRIVE" || type == "PICKUP")) {
                    storeId = db.addStore(store, loc.latitude, loc.longitude)
                }
            }
            val n = if (type == "OFFER" || type == "ACCEPT" || type == "REJECT") listOfNotNull(store, note).joinToString(" · ").ifEmpty { null } else note
            db.addAutoEvent(shiftId, ts, type, loc?.latitude, loc?.longitude, storeId, amount, n, addr, app)
            updateHandle()
            if (type != "OFFER" && !research) gameCheck()
        }
    }

    /** 시간 목표 음성: 비서가 켜져 있으면 멈췄을 때, 꺼져 있으면 바로 */
    private fun timeCheck() {
        val t = TimeGoal.check(this, Adventure.holdingNow(this)) ?: return
        refreshNotif()
        if (Secretary.level(this) > 0) Secretary.enqueueRaw(t) else main.post { if (running) alerter?.speak(t) }
    }

    /** 퀘스트·레벨 확인 후 달성하면 음성으로 축하 */
    private fun gameCheck() {
        Thread {
            try {
                val msgs = ArrayList(Game.update(this))
                try { Money.bossCheck(this)?.let { msgs.add(it) } } catch (e: Exception) {}
                refreshNotif()
                if (msgs.isNotEmpty()) {
                    if (Secretary.level(this) > 0) {
                        // 비서가 켜져 있으면 멈췄을 때 말하도록 줄에 넣음
                        if (Alerter.gameChimeOn(this)) main.post { alerter?.chime() }
                        Secretary.enqueueRaw(msgs.joinToString(" "))
                    } else main.post {
                        if (Alerter.gameChimeOn(this)) alerter?.chime()
                        main.postDelayed({ alerter?.speak(msgs.joinToString(" ")) }, 700)
                    }
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    private val gameTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            gameCheck() // 주행 거리·새 구역 퀘스트용
            main.postDelayed(this, 5 * 60_000L)
        }
    }

    override fun autoEndShift() {
        main.post {
            if (running) {
                Toast.makeText(applicationContext, "배민 운행 종료 · Rider Log 운행도 종료했어요", Toast.LENGTH_LONG).show()
                finishShift()
            }
        }
    }

    // ---------------- 후면 단속 카메라 알림 ----------------

    private var alerter: Alerter? = null
    private var cams: List<Db.Cam> = emptyList()

    /** 음성 알림 거리(m). 이 안에서 진행 방향(부채꼴)으로 갈 때만 울린다. 22일 시뮬레이션으로 정함(헛울림 절반, 약 120m 앞). */
    private val camLeadM = 150.0

    private class CamState {
        var alerted = false
        var minDist = Double.MAX_VALUE
        var lastExit = 0L
        var speedAtMin = 0f
        // 방향 학습용: 카메라 60m 안으로 들어왔다 나갈 때까지 가장 가까웠던 거리와 그때 방향
        var near = false
        var nearMin = Double.MAX_VALUE
        var nearHeading: Float? = null
    }
    private var camLearn: Map<Long, CamLearn.Learn> = emptyMap()

    private val camStates = HashMap<Long, CamState>()
    private var headingLoc: Location? = null
    private var heading: Float? = null
    private var headingTs = 0L
    private var lastSpeakTs = 0L
    private var lastChimeTs = 0L
    private var lastBeepTs = 0L

    /** "전방 50킬로, 후면 단속 카메라입니다." (제한속도를 넘고 있으면 "속도를 줄이세요") */
    private fun camMessage(limit: Int, kmh: Double): String {
        if (limit <= 0) return "전방에 후면 단속 카메라가 있습니다."
        val base = "전방 ${limit}킬로, 후면 단속 카메라입니다."
        return if (CamBeep.over(limit, kmh)) "$base 속도를 줄이세요." else base
    }

    private fun reloadCameras() {
        cams = db.cameras().filter { it.confirmed }
        camStates.keys.retainAll(cams.map { it.id }.toSet())
        camLearn = try { CamLearn.all(this) } catch (e: Exception) { emptyMap() }
    }

    /** 진행 방향: GPS가 주는 방향을 우선, 없으면 최근 이동으로 계산 */
    private fun updateHeading(loc: Location) {
        val now = System.currentTimeMillis()
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed >= 2.5f) {
            heading = loc.bearing
            headingTs = now
            headingLoc = loc
            return
        }
        val prev = headingLoc
        if (prev == null) {
            headingLoc = loc
            return
        }
        if (prev.distanceTo(loc) >= 12f) {
            heading = prev.bearingTo(loc)
            headingTs = now
            headingLoc = loc
        }
        if (now - headingTs > 15000) heading = null
    }

    private fun angleDiff(a: Float, b: Float): Float {
        var d = abs(a - b) % 360f
        if (d > 180f) d = 360f - d
        return d
    }

    /**
     * 진행 방향 앞쪽(좌우 ±35도) 150m 안, 이동선에서 옆으로 45m 이내에 카메라가 있으면 음성 안내.
     * 안내한 뒤에도 카메라를 지나갈 때까지 과속이면 줄일 때까지 경고음(CamBeep).
     * 카메라를 지나치거나(뒤쪽으로 넘어감) 멀어지면 '띠링'.
     */
    private fun checkCameras(loc: Location) {
        if (cams.isEmpty() || !camAlertEnabled(this)) return
        updateHeading(loc)
        val h = heading
        val moving = loc.hasSpeed() && loc.speed >= 2.0f || h != null
        val now = System.currentTimeMillis()
        for (c in cams) {
            val target = Location("cam").apply { latitude = c.lat; longitude = c.lng }
            val d = loc.distanceTo(target).toDouble()
            val st = camStates.getOrPut(c.id) { CamState() }
            // 방향 학습: 60m 안에 들어왔다가 90m 밖으로 나가면 한 번 지나간 걸로 기록
            if (d < 60 && h != null) {
                st.near = true
                if (d < st.nearMin) { st.nearMin = d; st.nearHeading = h }
            } else if (st.near && d > 90) {
                val nh = st.nearHeading
                if (nh != null && st.nearMin < 60) {
                    val md = st.nearMin
                    val cid = c.id
                    Thread {
                        try {
                            CamLearn.record(this, cid, nh, md)
                            camLearn = CamLearn.all(this)
                        } catch (e: Exception) {
                        }
                    }.start()
                }
                st.near = false; st.nearMin = Double.MAX_VALUE; st.nearHeading = null
            }
            if (!st.alerted) {
                if (d > camLeadM || h == null || !moving || now - st.lastExit < 60000) continue
                val diff = angleDiff(loc.bearingTo(target), h)
                if (diff > 35f) continue
                val rad = Math.toRadians(diff.toDouble())
                val along = d * cos(rad)
                val lateral = d * sin(rad)
                if (along < 25) continue
                val lr = camLearn[c.id]
                if (lr?.dir != null) {
                    // 단속 방향을 알고 있으면 그 방향으로 갈 때만
                    if (angleDiff(h, lr.dir) > 60f || lateral > 45) continue
                } else if (lr?.center == true) {
                    if (lateral > 45) continue // 도로 중앙에 찍힌 카메라: 양방향 다
                } else {
                    // 카메라(길가)와 가깝게 지나갈 때만: 멀리서는 GPS 오차를 감안해 조금 넉넉하게
                    if (along > camLeadM || lateral > 12 + along * 0.05) continue
                }
                st.alerted = true
                st.minDist = d
                if (now - lastSpeakTs > 8000) {
                    lastSpeakTs = now
                    val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
                    alerter?.speakAlert(camMessage(c.speed, kmh))
                }
            } else {
                if (d < st.minDist) {
                    st.minDist = d
                    st.speedAtMin = if (loc.hasSpeed()) loc.speed else 0f
                }
                val behind = h != null && angleDiff(loc.bearingTo(target), h) > 100f
                if ((behind && d > 20) || d > st.minDist + 80 || d > camLeadM + 150) {
                    st.alerted = false
                    st.lastExit = now
                    // 카메라 앞을 지날 때 속도가 제한속도 이내였는지 기록 (퀘스트용)
                    if (st.minDist < 60 && c.speed > 0) {
                        val kmh = st.speedAtMin * 3.6
                        db.addAutoEvent(shiftId, now, "CAMPASS", loc.latitude, loc.longitude, null, kmh.toInt(), if (kmh <= c.speed + 2) "safe" else "over")
                        gameCheck()
                    }
                    st.minDist = Double.MAX_VALUE
                    if (now - lastChimeTs > 3000) {
                        lastChimeTs = now
                        alerter?.chime()
                    }
                } else {
                    val dir = camLearn[c.id]?.dir
                    val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
                    if (h != null && CamBeep.should(c.speed, kmh, dir?.let { angleDiff(h, it) }, now - lastSpeakTs, now - lastBeepTs)) {
                        lastBeepTs = now
                        alerter?.overBeep()
                    }
                }
            }
        }
    }

    // 구형 안드로이드에서 필요한 메서드들
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    // ---------------- 오버레이 버튼 ----------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
        }

    private fun toast(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
    }

    private fun label(t: String): String = when (t) {
        "ACCEPT" -> "수락"
        "REJECT" -> "거절"
        "ARRIVE" -> "가게 도착"
        "PICKUP" -> "픽업 완료"
        "DELIVER" -> "배달 완료"
        else -> t
    }

    private fun showBar() {
        if (!Settings.canDrawOverlays(this)) {
            toast("오버레이 권한이 없어 버튼을 띄우지 못했어요")
            return
        }
        val w = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = w
        val prefs = getSharedPreferences("overlay", MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = rounded(0xD90B0F17.toInt(), 12)
        }
        val handle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(handle, LinearLayout.LayoutParams(dp(68), LinearLayout.LayoutParams.WRAP_CONTENT))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((text, type, color) in buttons) {
            val b = TextView(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = if (type == "UNDO") 11f else 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = rounded(color, 8)
                isClickable = true
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    v.alpha = 0.4f
                    main.postDelayed({ v.alpha = 1f }, 180)
                    onTap(type)
                }
            }
            val lp = LinearLayout.LayoutParams(dp(68), dp(if (type == "UNDO") 28 else 36))
            lp.topMargin = dp(3)
            box.addView(b, lp)
        }
        root.addView(box)

        var collapsed = prefs.getBoolean("collapsed", false)
        box.visibility = if (collapsed) View.GONE else View.VISIBLE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", dp(8))
            y = prefs.getInt("y", dp(160))
        }

        // 상단 손잡이: 끌면 이동, 탭하면 접기/펴기
        handle.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var ox = 0
            var oy = 0
            var moved = false

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - sx).toInt()
                        val dy = (e.rawY - sy).toInt()
                        if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                        if (moved) {
                            lp.x = ox + dx
                            lp.y = oy + dy
                            try {
                                w.updateViewLayout(root, lp)
                            } catch (ex: Exception) {
                            }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
                        } else {
                            collapsed = !collapsed
                            box.visibility = if (collapsed) View.GONE else View.VISIBLE
                            prefs.edit().putBoolean("collapsed", collapsed).apply()
                        }
                    }
                }
                return true
            }
        })

        w.addView(root, lp)
        bar = root
        handleView = handle
        updateHandle()
    }

    private fun updateHandle() {
        handleView?.text = "≡ ${db.countEvents(shiftId, "DELIVER")}건"
    }

    private fun onTap(type: String) {
        if (type == "UNDO") {
            val t = db.deleteLastEvent(shiftId)
            toast(if (t == null) "되돌릴 기록이 없어요" else "'${label(t)}' 기록을 지웠어요")
            updateHandle()
            return
        }
        val loc = lastLoc
        val id = db.addEvent(shiftId, System.currentTimeMillis(), type, loc?.latitude, loc?.longitude, ScreenReaderService.buttonApp(this))
        when (type) {
            "ARRIVE", "PICKUP" -> assignStore(id, type, loc)
            "DELIVER" -> {
                toast("배달 완료")
                askAmount(id)
                main.postDelayed({ gameCheck() }, 16000)
            }
            else -> toast(label(type))
        }
        updateHandle()
    }

    /** 가게 자동 인식: 저장된 가게 반경 60m 안이면 자동, 처음 온 곳이면 이름을 한 번 물어봄 */
    private fun assignStore(eventId: Long, type: String, loc: Location?) {
        if (loc != null) {
            val near = db.nearestStore(loc.latitude, loc.longitude)
            if (near != null) {
                db.setEventStore(eventId, near.first)
                toast("${label(type)} · ${near.second}")
                return
            }
        }
        if (type == "PICKUP") {
            // 가게 도착을 이미 눌렀다면 그 가게로 연결
            val s = db.recentArriveStore(shiftId, System.currentTimeMillis() - 3600_000L)
            if (s != null) {
                db.setEventStore(eventId, s)
                toast("픽업 완료")
                return
            }
        }
        if (loc == null) {
            toast("${label(type)} (GPS를 아직 못 잡아서 가게는 저장하지 못했어요)")
            return
        }
        askText(
            title = "처음 온 가게예요\n가게 이름을 적어 주세요",
            hint = "예: 교촌치킨 역삼점",
            numeric = false,
            skipLabel = "나중에",
            autoMs = null,
            onSave = { name ->
                val sid = db.addStore(name, loc.latitude, loc.longitude)
                db.setEventStore(eventId, sid)
                toast("'$name' 저장. 다음부터는 자동으로 인식해요")
            },
            onSkip = {
                val sid = db.addStore("이름 없음 ${db.unnamedCount() + 1}", loc.latitude, loc.longitude)
                db.setEventStore(eventId, sid)
            }
        )
    }

    private fun askAmount(eventId: Long) {
        askText(
            title = "이번 배달 금액 (원)",
            hint = "예: 3500  · 안 누르면 15초 뒤 닫혀요",
            numeric = true,
            skipLabel = "건너뛰기",
            autoMs = 15000L,
            onSave = { v ->
                val n = v.filter { it.isDigit() }.toIntOrNull()
                if (n != null) {
                    db.setAmount(eventId, n)
                    toast(String.format("%,d원 저장", n))
                }
            },
            onSkip = {}
        )
    }

    /** 화면 가운데 작은 입력창 (바깥 화면은 그대로 터치 가능) */
    private fun askText(
        title: String,
        hint: String,
        numeric: Boolean,
        skipLabel: String,
        autoMs: Long?,
        onSave: (String) -> Unit,
        onSkip: () -> Unit
    ) {
        val w = wm ?: return
        pendingSkip?.invoke()
        removePanel()

        var done = false
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
            background = rounded(Color.WHITE, 16)
            elevation = dp(8).toFloat()
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(0xFF222222.toInt())
            typeface = Typeface.DEFAULT_BOLD
        })
        val edit = EditText(this).apply {
            this.hint = hint
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            textSize = 18f
            setTextColor(0xFF111111.toInt())
        }
        box.addView(edit, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val skip = Button(this).apply { text = skipLabel }
        val save = Button(this).apply { text = "저장" }
        row.addView(skip)
        row.addView(save)
        box.addView(row)

        val timeout = Runnable {
            if (!done) {
                done = true
                onSkip()
            }
            removePanel()
        }
        pendingSkip = {
            if (!done) {
                done = true
                onSkip()
            }
        }
        skip.setOnClickListener {
            if (!done) {
                done = true
                onSkip()
            }
            removePanel()
        }
        save.setOnClickListener {
            val t = edit.text.toString().trim()
            if (t.isNotEmpty()) {
                if (!done) {
                    done = true
                    onSave(t)
                }
                removePanel()
            }
        }
        edit.setOnEditorActionListener { _, _, _ ->
            save.performClick()
            true
        }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                main.removeCallbacks(timeout) // 입력을 시작하면 자동 닫힘 취소
            }
        })

        val lp = WindowManager.LayoutParams(
            dp(290),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        try {
            w.addView(box, lp)
        } catch (e: Exception) {
            pendingSkip?.invoke()
            pendingSkip = null
            return
        }
        panel = box
        panelTimeout = timeout
        edit.requestFocus()
        main.postDelayed({
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
        if (autoMs != null) main.postDelayed(timeout, autoMs)
    }

    private fun removePanel() {
        panelTimeout?.let { main.removeCallbacks(it) }
        panelTimeout = null
        pendingSkip = null
        val p = panel ?: return
        panel = null
        try {
            wm?.removeView(p)
        } catch (e: Exception) {
        }
    }
}
