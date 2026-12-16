package com.rider.log

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.app.PendingIntent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.zip.GZIPOutputStream
import java.util.Date
import java.util.Locale

/** 앱 화면은 assets/index.html (WebView)로 그리고, 데이터는 Bridge로 주고받는다. */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    private val db by lazy { Db.get(this) }

    companion object {
        private const val REQ_PERM = 10
        private const val REQ_PERM_ONLY = 11
        private const val REQ_EXPORT = 20
        private const val REQ_EXPORT_CAPTURE = 30
        private const val REQ_REPLAY_REC = 40
        private const val REQ_REPLAY_PERM = 41
        // 업데이트는 공개 다운로드 저장소에서 (코드 저장소는 비공개). 앱마다 자기 APK 이름만 고름
        private const val REPO = "ko123tp-collab/riderlog-app"
        private const val ACTION_INSTALL_STATUS = "com.rider.log.INSTALL_STATUS"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        applyTheme(isDark())
        Thread { try { db.purgeDropAddresses() } catch (e: Exception) {} }.start()
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            // 게임 파일(/__rpg/...)은 폰에 저장된 파일로 응답
            override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                val u = request?.url ?: return null
                if (u.host == "ko123tp-collab.github.io" && (u.path ?: "").startsWith("/__rpg/")) return Rpg.intercept(this@MainActivity, u.path ?: "")
                // 배포용 비공개 리포트(/__report/날짜): 기기 키로 서명해 보안 수신함에서 받아 옴
                if (BuildConfig.SHARE && u.host == "ko123tp-collab.github.io" && (u.path ?: "").startsWith("/__report/")) {
                    val html = Report.secureHtml(this@MainActivity, (u.path ?: "").removePrefix("/__report/"))
                        ?: "<!doctype html><meta charset=utf-8><body style='font-family:sans-serif;padding:24px'>리포트를 불러오지 못했어요. 인터넷을 확인하고 다시 열어 주세요.</body>".toByteArray()
                    return android.webkit.WebResourceResponse("text/html", "utf-8", java.io.ByteArrayInputStream(html))
                }
                // 개인용: 지인 리포트 사본(/__freport/날짜/아이디.html) — riderlog-data에서 동기화 토큰으로 받아 옴
                if (!BuildConfig.SHARE && u.host == "ko123tp-collab.github.io" && (u.path ?: "").startsWith("/__freport/")) {
                    val html = FriendReports.html(this@MainActivity, (u.path ?: "").removePrefix("/__freport/"))
                        ?: "<!doctype html><meta charset=utf-8><body style='font-family:sans-serif;padding:24px'>리포트를 불러오지 못했어요. 인터넷과 동기화 설정을 확인해 주세요.</body>".toByteArray()
                    return android.webkit.WebResourceResponse("text/html", "utf-8", java.io.ByteArrayInputStream(html))
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        if (BuildConfig.SHARE) { Auth.pairAsync(this); Report.schedule(this); Report.fetchAsync(this) { runOnUiThread { refreshWeb() } } }
        else FriendReports.fetchAsync(this) { runOnUiThread { refreshWeb() } }
        setContentView(web)
        Replay.listener = { o -> onReplayState(o) }
        // 네이버 지도 인증이 https://ko123tp-collab.github.io 주소로 등록되어 있어서, 그 주소에서 연 화면으로 띄움
        val html = assets.open("index.html").bufferedReader().use { it.readText() }
        web.loadDataWithBaseURL("https://ko123tp-collab.github.io/", html, "text/html", "utf-8", null)
        if (intent?.getBooleanExtra("autostart", false) == true) main.postDelayed({ requestStart() }, 500)
        openTabFrom(intent, 900)
    }

    /** 알림을 눌러 들어오면 해당 탭(예: 가계부)을 연다 */
    private fun openTabFrom(i: Intent?, delay: Long) {
        val tab = i?.getStringExtra("tab") ?: return
        if (tab.any { !it.isLetter() }) return
        val rep = i.getBooleanExtra("report", false)
        main.postDelayed({ if (::web.isInitialized) web.evaluateJavascript("window.setTab && setTab('$tab')" + (if (rep) ";window.openLatestReport && openLatestReport()" else ""), null) }, delay)
    }

    // ---------------- 자동 업데이트 ----------------

    @Volatile
    private var latestApkUrl: String? = null

    @Suppress("DEPRECATION")
    private fun myVersion(): Long {
        val pi = packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    private fun sendToWeb(fn: String, json: JSONObject) {
        runOnUiThread {
            if (::web.isInitialized) web.evaluateJavascript("window.$fn && window.$fn($json)", null)
        }
    }

    /** GitHub 최신 릴리스를 확인해서 화면(JS)의 onUpdateInfo로 알려 줌 */
    private fun checkUpdate() {
        Thread {
            val res = JSONObject().put("current", myVersion())
            try {
                val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val body = c.inputStream.bufferedReader().use { it.readText() }
                val j = JSONObject(body)
                val latest = j.optString("tag_name").substringAfter("build-").toLongOrNull() ?: 0L
                var url: String? = null
                val assets = j.optJSONArray("assets") ?: JSONArray()
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name") == BuildConfig.APK_NAME) url = a.optString("browser_download_url")
                }
                latestApkUrl = url
                res.put("latest", latest).put("available", url != null && latest > myVersion())
            } catch (e: Exception) {
                res.put("error", e.message ?: "확인 실패")
            }
            sendToWeb("onUpdateInfo", res)
        }.start()
    }

    /** 새 APK를 받아서 안드로이드 설치 확인 화면을 띄움 (기록은 그대로 유지) */
    private fun installUpdate() {
        val url = latestApkUrl
        if (url == null) {
            toast("먼저 업데이트 확인을 해 주세요")
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            toast("'이 출처 허용'을 켠 뒤 다시 업데이트를 눌러 주세요")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        toast("새 버전 받는 중…")
        Thread {
            try {
                val installer = packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sid = installer.createSession(params)
                installer.openSession(sid).use { session ->
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.inputStream.use { input ->
                        session.openWrite("update.apk", 0, -1).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    val intent = Intent(this, MainActivity::class.java).setAction(ACTION_INSTALL_STATUS)
                    val flags = if (Build.VERSION.SDK_INT >= 31) {
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    val pending = PendingIntent.getActivity(this, 99, intent, flags)
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("업데이트 실패: ${e.message}") }
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("autostart", false)) {
            requestStart()
            return
        }
        if (intent.hasExtra("tab")) {
            openTabFrom(intent, 100)
            return
        }
        if (intent.action != ACTION_INSTALL_STATUS) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm: Intent? = intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> toast("업데이트 완료")
            else -> toast("업데이트 실패: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""))
        }
    }

    // ---------------- 테마 ----------------

    private fun themeMode(): String = getSharedPreferences("app", MODE_PRIVATE).getString("theme", "system") ?: "system"

    private fun systemDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun isDark(): Boolean = when (themeMode()) {
        "dark" -> true
        "light" -> false
        else -> systemDark()
    }

    /** 상태바·내비게이션바·배경색을 화면 테마에 맞춤 */
    @Suppress("DEPRECATION")
    private fun applyTheme(dark: Boolean) {
        val bg = if (dark) 0xFF0B0D12.toInt() else 0xFFF4F5F7.toInt()
        window.statusBarColor = bg
        window.navigationBarColor = bg
        var flags = window.decorView.systemUiVisibility
        flags = if (dark) {
            flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        } else {
            flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
        if (::web.isInitialized) web.setBackgroundColor(bg)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTheme(isDark())
        refreshWeb()
    }

    /** 배달 앱만 목록에 표시 (배민커넥트, 쿠팡이츠 배달 파트너) */
    private fun isDeliveryApp(pkg: String, label: String): Boolean {
        if (pkg == "com.woowahan.bros") return true
        if (label.contains("배민커넥트") || label.contains("배달 파트너") || label.contains("배달파트너")) return true
        val p = pkg.lowercase()
        if (p.contains("coupang") && p != "com.coupang.mobile.eats" &&
            listOf("courier", "partner", "rider", "delivery", "driver").any { p.contains(it) }
        ) return true
        return false
    }

    override fun onResume() {
        super.onResume()
        refreshWeb()
    }

    override fun onPause() {
        // 타임라인 영상 녹화 중에 앱을 벗어나면(화면 꺼짐·전화·홈) 녹화를 멈추고 임시 파일을 지움
        if (Replay.state == Replay.RECORDING) Replay.stop(this, false, "[]", "앱을 벗어나서 녹화를 멈췄어요")
        // 게임 화면이 열려 있으면 저장하고 멈춤 (소리도 끔)
        if (::web.isInitialized) web.evaluateJavascript("window.onAppPause && window.onAppPause()", null)
        super.onPause()
    }

    // 뒤로가기: 웹 화면(window.goBack)이 처리하면 끝, 홈에서 갈 곳이 없으면 2초 안에 두 번 눌러야 닫힘
    private var lastBackAt = 0L
    private var lastBackGen = ""

    @Deprecated("예측 뒤로가기를 켜지 않아 targetSdk 34에서도 불림")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!::web.isInitialized) { backAtHome("x"); return }
        web.evaluateJavascript(
            "(function(){try{return window.goBack&&window.goBack()===true?'T':'F'+(window.navGen||0)}catch(e){return 'E'}})()"
        ) { r ->
            val v = r?.trim('"') ?: ""
            if (v == "T") lastBackAt = 0L else backAtHome(v)
        }
    }

    @Suppress("DEPRECATION")
    private fun backAtHome(gen: String) {
        val now = System.currentTimeMillis()
        // 홈에서 한 번 누른 뒤 탭을 옮겼다 오면(navGen 바뀜) 처음부터 다시
        if (lastBackAt > 0 && now - lastBackAt < 2000 && gen == lastBackGen) {
            lastBackAt = 0L
            super.onBackPressed()
            return
        }
        lastBackAt = now
        lastBackGen = gen
        Toast.makeText(this, "한 번 더 누르면 닫혀요", Toast.LENGTH_SHORT).show()
    }

    private fun refreshWeb() {
        if (::web.isInitialized) web.evaluateJavascript("window.refresh && window.refresh()", null)
    }

    private var preview: Alerter? = null

    private fun previewAlerter(): Alerter = preview ?: Alerter(this).also { preview = it }

    override fun onDestroy() {
        preview?.shutdown()
        if (Replay.listener != null) Replay.listener = null
        if (Replay.state == Replay.RECORDING) Replay.stop(this, false, "[]")
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun hasLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 운행 시작: 오버레이 권한 → 위치/알림 권한 → 서비스 시작 */
    private fun requestStart() {
        if (TrackingService.overlayEnabled(this) && !Settings.canDrawOverlays(this)) {
            toast("'다른 앱 위에 표시'를 허용한 뒤 다시 운행 시작을 눌러 주세요")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val need = ArrayList<String>()
        if (!hasLocation()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("app", MODE_PRIVATE).getBoolean("askedNotif", false)
        ) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("askedNotif", true).apply()
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), REQ_PERM)
            return
        }
        startTracking()
    }

    private fun startTracking() {
        if (!hasLocation()) {
            toast("위치 권한이 있어야 기록할 수 있어요")
            return
        }
        startForegroundService(Intent(this, TrackingService::class.java).setAction(TrackingService.ACTION_START))
        main.postDelayed({ refreshWeb() }, 700)
    }

    private fun stopTracking() {
        if (TrackingService.running) {
            startService(Intent(this, TrackingService::class.java).setAction(TrackingService.ACTION_STOP))
        }
        db.endShift(System.currentTimeMillis())
        main.postDelayed({ refreshWeb() }, 500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) startTracking()
        if (requestCode == REQ_PERM_ONLY && ::web.isInitialized) web.evaluateJavascript("window.render && render()", null)
    }

    // ---------------- 타임라인 재생 영상 저장 (v130) ----------------

    /** 녹화 중: 상태바·내비바 숨김(찍히지 않게) + 화면 켜 둠 */
    @Suppress("DEPRECATION")
    private fun replayBars(hide: Boolean) {
        val f = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val v = window.decorView
        v.systemUiVisibility = if (hide) v.systemUiVisibility or f else v.systemUiVisibility and f.inv()
        if (hide) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun onReplayState(o: JSONObject) {
        val s = o.optString("state")
        if (s != "start" && s != "saving") replayBars(false)
        sendToWeb("onReplayRec", o)
        if (s == "saved") {
            val uri = Uri.parse(o.optString("uri"))
            try {
                val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(i, "타임라인 영상 공유"))
            } catch (e: Exception) {}
        }
    }

    private fun replayAsk() {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            Replay.state = Replay.IDLE
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_REPLAY_PERM)
            sendToWeb("onReplayRec", JSONObject().put("state", "denied").put("msg", "갤러리 저장 권한을 허용한 뒤 다시 눌러 주세요"))
            return
        }
        if (Replay.freeBytes(this) < 300_000_000L) {
            Replay.state = Replay.IDLE
            sendToWeb("onReplayRec", JSONObject().put("state", "fail").put("msg", "저장 공간이 부족해요 (300MB 이상 비워 주세요)"))
            return
        }
        replayBars(true)
        try {
            val mpm = getSystemService(android.media.projection.MediaProjectionManager::class.java)
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_REPLAY_REC)
        } catch (e: Exception) {
            Replay.state = Replay.IDLE; replayBars(false)
            sendToWeb("onReplayRec", JSONObject().put("state", "fail").put("msg", "화면 녹화를 쓸 수 없는 폰이에요"))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_REPLAY_REC) {
            if (resultCode == RESULT_OK && data != null) {
                try {
                    startForegroundService(Intent(this, ReplayRecService::class.java).setAction(ReplayRecService.START).putExtra("code", resultCode).putExtra("data", data))
                } catch (e: Exception) {
                    Replay.state = Replay.IDLE; replayBars(false)
                    sendToWeb("onReplayRec", JSONObject().put("state", "fail").put("msg", "녹화를 시작하지 못했어요"))
                }
            } else {
                Replay.state = Replay.IDLE; replayBars(false)
                sendToWeb("onReplayRec", JSONObject().put("state", "denied").put("msg", "화면 녹화를 허용하지 않아 저장하지 않았어요"))
            }
            return
        }
        val uri = data?.data
        if (requestCode == REQ_EXPORT_CAPTURE && resultCode == RESULT_OK && uri != null) {
            Thread {
                try {
                    contentResolver.openOutputStream(uri)?.use { raw ->
                        GZIPOutputStream(raw).use { gz ->
                            // 맨 앞에 버튼 기록(정답 시각)을 넣고, 이어서 화면 기록
                            gz.write(("{\"kind\":\"buttons\",\"data\":" + db.dataJson(0, Long.MAX_VALUE) + "}\n").toByteArray(Charsets.UTF_8))
                            val files = ScreenReaderService.captureDir(this).listFiles()?.sortedBy { it.name } ?: emptyList()
                            for (f in files) f.inputStream().use { it.copyTo(gz) }
                        }
                    }
                    runOnUiThread { toast("화면 기록 내보내기 완료") }
                } catch (e: Exception) {
                    runOnUiThread { toast("내보내기 실패: ${e.message}") }
                }
            }.start()
            return
        }
        if (requestCode == REQ_EXPORT && resultCode == RESULT_OK && uri != null) {
            Thread {
                try {
                    val json = db.exportJson()
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    runOnUiThread { toast("내보내기 완료") }
                } catch (e: Exception) {
                    runOnUiThread { toast("내보내기 실패: ${e.message}") }
                }
            }.start()
        }
    }

    inner class Bridge {
        /** 타임라인 재생: 효과음 (v130) */
        @JavascriptInterface
        fun replayCue(kind: String) = ReplaySound.play(kind)

        /** 타임라인 영상 저장 시작: {date, sound} → 동의 창 → onReplayRec({state:'start'}) */
        @JavascriptInterface
        fun replayRecStart(json: String) {
            if (Replay.state != Replay.IDLE) return
            val o = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
            Replay.date = o.optString("date").filter { it.isDigit() || it == '-' }.take(10)
            Replay.sound = o.optBoolean("sound", true)
            Replay.state = Replay.ASKING
            runOnUiThread { replayAsk() }
        }

        /** JS가 0/N에서 재생을 시작한 순간 (효과음 시각의 기준) */
        @JavascriptInterface
        fun replayRecMark() { Replay.mark = android.os.SystemClock.elapsedRealtime() }

        /** 끝까지 재생됨(ok) 또는 중지 */
        @JavascriptInterface
        fun replayRecStop(ok: Boolean, cues: String) {
            if (Replay.state == Replay.RECORDING) Replay.stop(this@MainActivity, ok, cues, if (ok) null else "녹화를 멈췄어요")
        }

        @JavascriptInterface
        fun isRunning(): Boolean = db.openShiftId() != null

        @JavascriptInterface
        fun shiftStart(): String = db.openShiftStart()?.toString() ?: ""

        @JavascriptInterface
        fun startShift() {
            runOnUiThread { requestStart() }
        }

        @JavascriptInterface
        fun endShift() {
            runOnUiThread { stopTracking() }
        }

        /** 일시 정지: 기록은 멈추지만 비서가 '퇴근' 인사 대신 '잠깐 쉬어요'라고 말함 */
        @JavascriptInterface
        fun pauseShift() {
            Secretary.markPause(this@MainActivity)
            runOnUiThread { stopTracking() }
        }

        @JavascriptInterface
        fun secState(): String = Secretary.state(this@MainActivity)

        @JavascriptInterface
        fun secLevel(v: String) = Secretary.setLevel(this@MainActivity, v.toIntOrNull() ?: 2)

        @JavascriptInterface
        fun secPreview() {
            Thread {
                val t = try { Secretary.preview(this@MainActivity) } catch (e: Exception) { "마스터, 오늘도 같이 달려요!" }
                runOnUiThread { previewAlerter().speak(t) }
            }.start()
        }

        @JavascriptInterface
        fun secFetch() = Secretary.fetchDaily(this@MainActivity)

        @JavascriptInterface
        fun getData(from: String, to: String): String = db.dataJson(from.toLong(), to.toLong())

        @JavascriptInterface
        fun getTrack(from: String, to: String): String = db.trackJson(from.toLong(), to.toLong())

        @JavascriptInterface
        fun renameStore(id: String, name: String) {
            if (name.isNotBlank()) db.renameStore(id.toLong(), name.trim())
        }

        @JavascriptInterface
        fun setAmount(id: String, amount: String) {
            db.setAmount(id.toLong(), amount.filter { it.isDigit() }.toIntOrNull())
            Atlas.invalidate(this@MainActivity)
        }

        @JavascriptInterface
        fun deleteEvent(id: String) {
            db.deleteEvent(id.toLong())
            Atlas.invalidate(this@MainActivity)
        }

        @JavascriptInterface
        fun dbInfo(): String {
            val j = JSONObject()
            j.put("version", try { db.readableDatabase.version } catch (e: Exception) { 0 })
            j.put("blocked", Db.blocked ?: JSONObject.NULL)
            val arr = JSONArray()
            Db.backups(this@MainActivity).forEach { arr.put(JSONObject().put("name", it.name).put("size", it.length())) }
            j.put("backups", arr)
            return j.toString()
        }

        @JavascriptInterface
        fun exportAll() {
            runOnUiThread {
                val name = "배달기록_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(Date()) + ".json"
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, name)
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_EXPORT)
            }
        }

        // ---------- 게임 ----------

        @JavascriptInterface
        fun getGame(): String = Game.stateJson(this@MainActivity)

        /** 모험 기록: 탑·시간 성적·콤보·콜사·20분 계약·칭호 */
        @JavascriptInterface
        fun advState(): String = Adventure.stateJson(this@MainActivity)

        @JavascriptInterface
        fun appInfo(): String {
            val pi = packageManager.getPackageInfo(packageName, 0)
            return JSONObject().put("share", BuildConfig.SHARE).put("pkg", packageName).put("version", myVersion())
                .put("fresh", pi.firstInstallTime == pi.lastUpdateTime).put("installed", pi.firstInstallTime).toString()
        }

        @JavascriptInterface
        fun getHome(): String = Adventure.homeJson(this@MainActivity).toString()

        /** 이번 주 권 내 수락률·오늘 시간당 완료 (2026-12-09) */
        @JavascriptInterface
        fun acceptLive(): String = try { AcceptRate.live(this@MainActivity).toString() } catch (e: Exception) { "{}" }

        @JavascriptInterface
        fun zones(): String = org.json.JSONArray(AcceptRate.ZONES.map { it.name }).toString()

        @JavascriptInterface
        fun getZone(): String = AcceptRate.zone(this@MainActivity)?.name ?: ""

        @JavascriptInterface
        fun setZone(name: String) = AcceptRate.setZone(this@MainActivity, name)

        @JavascriptInterface
        fun setHome(lat: String, lng: String) {
            val a = lat.toDoubleOrNull() ?: return; val b = lng.toDoubleOrNull() ?: return
            Adventure.setHome(this@MainActivity, a, b)
        }

        @JavascriptInterface
        fun speakOn(): Boolean = Alerter.speakOn(this@MainActivity)

        @JavascriptInterface
        fun setSpeakOn(on: Boolean) = Alerter.setSpeakOn(this@MainActivity, on)

        // ----- 사냥 게임 -----
        @JavascriptInterface
        fun rpgLoad(): String = Rpg.load(this@MainActivity)

        @JavascriptInterface
        fun rpgSave(json: String) = Rpg.save(this@MainActivity, json)

        @JavascriptInterface
        fun rpgInputs(since: String): String = Rpg.inputsJson(this@MainActivity, since.toLongOrNull() ?: System.currentTimeMillis())

        @JavascriptInterface
        fun rpgAssets(): String = Rpg.assetsJson(this@MainActivity)

        @JavascriptInterface
        fun rpgDownload() {
            Thread { sendToWeb("onRpgAssets", Rpg.download(this@MainActivity)) }.start()
        }

        @JavascriptInterface
        fun getCells(): String = Game.cellsJson(this@MainActivity)

        @JavascriptInterface
        fun getDex(): String = Game.dexJson(this@MainActivity)

        @JavascriptInterface
        fun vaultWithdraw(amount: String) {
            Game.withdraw(this@MainActivity, amount.filter { it.isDigit() }.toIntOrNull() ?: 0)
        }

        @JavascriptInterface
        fun vaultSpend(amount: String, note: String) {
            Game.withdraw(this@MainActivity, amount.filter { it.isDigit() }.toIntOrNull() ?: 0, note.ifBlank { "사용" })
        }

        // ----- 지도·도감 -----
        @JavascriptInterface
        fun getAtlas(): String = assets.open("atlas/atlas.json").bufferedReader().use { it.readText() }

        @JavascriptInterface
        fun getMap(): String = Atlas.mapJson(this@MainActivity)

        @JavascriptInterface
        fun getRegions(): String = Atlas.regionJson(this@MainActivity)

        @JavascriptInterface
        fun getStoreDex(): String = Atlas.storesJson(this@MainActivity)

        @JavascriptInterface
        fun getRecords(): String = Atlas.recordsJson(this@MainActivity)

        @JavascriptInterface
        fun getProfile(): String = Atlas.profileJson(this@MainActivity)

        @JavascriptInterface
        fun mergeStores(from: String, into: String) = Atlas.mergeStores(this@MainActivity, from.toLong(), into.toLong())

        @JavascriptInterface
        fun useTicket(id: String) {
            Game.useTicket(this@MainActivity, id.toLong())
        }

        /** 배달 결제에 배달권 쓰기 */
        @JavascriptInterface
        fun useTicketFor(id: String, txId: String) {
            Game.useTicket(this@MainActivity, id.toLong(), txId.toLongOrNull() ?: 0)
        }

        @JavascriptInterface
        fun gameGrant(kind: String, key: String): Boolean = Game.grantFrom(this@MainActivity, kind, key)

        @JavascriptInterface
        fun ticketNoop() {
        }

        // ---------- 가계부 ----------

        @JavascriptInterface
        fun moneyState(): String = Money.stateJson(this@MainActivity)

        @JavascriptInterface
        fun moneyListener(): Boolean = BuildConfig.SHARE || BankListener.isEnabled(this@MainActivity)

        @JavascriptInterface
        fun moneyOpenListener() {
            if (BuildConfig.SHARE) return
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (e: Exception) {
                    toast("설정 화면을 열 수 없어요")
                }
            }
        }

        @JavascriptInterface
        fun moneySettings(json: String) = Money.setSettings(this@MainActivity, json)

        @JavascriptInterface
        fun moneyBillSave(json: String): String = Money.saveBill(this@MainActivity, json).toString()

        @JavascriptInterface
        fun moneyBillDelete(id: String) = Money.deleteBill(this@MainActivity, id.toLong())

        @JavascriptInterface
        fun moneyBillPause(id: String, paused: Boolean) = Money.setPaused(this@MainActivity, id.toLong(), paused)

        @JavascriptInterface
        fun moneyBillPaid(id: String, due: String, fromPot: Boolean) = Money.billPaid(this@MainActivity, id.toLong(), due, fromPot)

        @JavascriptInterface
        fun moneyBillUnpaid(id: String, due: String) = Money.billUnpaid(this@MainActivity, id.toLong(), due)

        @JavascriptInterface
        fun moneyBillPay(id: String, due: String, source: String, amount: String) =
            Money.billPay(this@MainActivity, id.toLong(), due, source, amount.filter { it.isDigit() }.toIntOrNull())

        @JavascriptInterface
        fun moneyBillOver(id: String, due: String, amount: String, newDue: String) =
            Money.setOver(this@MainActivity, id.toLong(), due, amount.filter { it.isDigit() }.toIntOrNull(), newDue.ifBlank { null })

        @JavascriptInterface
        fun moneyBillOverClear(id: String, due: String) = Money.clearOver(this@MainActivity, id.toLong(), due)

        @JavascriptInterface
        fun moneyTransfer(from: String, to: String, amount: String, note: String) =
            Money.transfer(this@MainActivity, from, to, amount.filter { it.isDigit() }.toIntOrNull() ?: 0, note.ifBlank { "금고끼리 옮김" })

        @JavascriptInterface
        fun moneyLoan(from: String, to: String, amount: String, note: String) =
            Money.loan(this@MainActivity, from, to, amount.filter { it.isDigit() }.toIntOrNull() ?: 0, note)

        @JavascriptInterface
        fun moneyLoanDelete(id: String) = Money.deleteLoan(this@MainActivity, id.toLong())

        @JavascriptInterface
        fun moneyCheckDone() = Money.checkDone(this@MainActivity)

        @JavascriptInterface
        fun moneyOff(day: String, state: String) = Money.setOff(this@MainActivity, day, state)

        @JavascriptInterface
        fun moneyPot(pot: String, amount: String, note: String) {
            val n = amount.trim().toIntOrNull() ?: return
            Money.addPot(this@MainActivity, pot, n, note.ifBlank { "직접 기록" })
        }

        /** 생활비·휴무 용돈을 썼다고 기록 (새마을금고로 옮겨서 결제하면 그 입금은 '바로 나갈 돈'으로 자동 처리) */
        @JavascriptInterface
        fun moneyPotUse(pot: String, amount: String) {
            val n = amount.filter { it.isDigit() }.toIntOrNull() ?: return
            Money.potUse(this@MainActivity, pot, n)
        }

        @JavascriptInterface
        fun moneyPotSet(pot: String, balance: String) {
            Money.setPotBalance(this@MainActivity, pot, balance.filter { it.isDigit() }.toIntOrNull() ?: return)
        }

        @JavascriptInterface
        fun moneyPotLogDelete(id: String) = Money.deletePotLog(this@MainActivity, id.toLong())

        @JavascriptInterface
        fun moneyAssign(id: String, target: String, remember: Boolean) = Money.assign(this@MainActivity, id.toLong(), target, remember)

        @JavascriptInterface
        fun moneySavePlan(txId: String, json: String) = Money.savePlan(this@MainActivity, txId.toLong(), json)

        @JavascriptInterface
        fun moneyReplan(txId: String, json: String) = Money.replan(this@MainActivity, txId.toLong(), json)

        @JavascriptInterface
        fun moneyMoveDone(txId: String, idx: String) = Money.moveDone(this@MainActivity, txId.toLong(), idx.toInt())

        @JavascriptInterface
        fun moneyMoveSkip(txId: String, idx: String) = Money.moveSkip(this@MainActivity, txId.toLong(), idx.toInt())

        @JavascriptInterface
        fun moneyAtmDone(amount: String) = Money.atmDone(this@MainActivity, amount.toIntOrNull() ?: 0)

        @JavascriptInterface
        fun moneyAtmSpent() = Money.atmSpent(this@MainActivity)

        @JavascriptInterface
        fun moneyEnvSpend(pot: String, amount: String, note: String) = Money.envSpend(this@MainActivity, pot, amount.toIntOrNull() ?: 0, note)

        @JavascriptInterface
        fun moneySetWish(json: String) = Money.setWish(this@MainActivity, json)

        @JavascriptInterface
        fun moneySetBoss(json: String) = Money.setBoss(this@MainActivity, json)

        // ---------- 배달 미션 ----------

        // ---------- 지인 리포트 사본 (개인용) ----------

        @JavascriptInterface
        fun freportInfo(): String = FriendReports.infoJson(this@MainActivity)

        @JavascriptInterface
        fun freportFetch() { FriendReports.fetchAsync(this@MainActivity) { runOnUiThread { refreshWeb() } } }

        @JavascriptInterface
        fun freportSeen(date: String) = FriendReports.setSeen(this@MainActivity, date)

        @JavascriptInterface
        fun missions(): String = Missions.all(this@MainActivity).toString()

        @JavascriptInterface
        fun missionSave(json: String) = try { Missions.saveJson(this@MainActivity, json) } catch (e: Exception) {}

        @JavascriptInterface
        fun missionDelete(id: String) = Missions.delete(this@MainActivity, id)

        @JavascriptInterface
        fun missionBonus(day: String, gross: String) = Missions.setBonus(this@MainActivity, day, gross.toLongOrNull() ?: 0L)

        // ---------- AI 음성 (구글 클라우드 TTS) ----------

        @JavascriptInterface
        fun voiceState(): String = CloudVoice.state(this@MainActivity)

        @JavascriptInterface
        fun voiceSet(json: String) {
            CloudVoice.set(this@MainActivity, json)
            CloudVoice.prewarm(this@MainActivity)
        }

        @JavascriptInterface
        fun voiceClearCache() = CloudVoice.clearCache(this@MainActivity)

        @JavascriptInterface
        fun voicePreview(name: String, rate: String, text: String) {
            runOnUiThread {
                previewAlerter().preview(text.ifBlank { "전방 50킬로, 후면 단속 카메라입니다." }, name, rate.toFloatOrNull() ?: 1.05f) { r ->
                    val safe = JSONObject.quote(r)
                    if (::web.isInitialized) web.evaluateJavascript("window.voiceResult && voiceResult($safe)", null)
                }
            }
        }

        @JavascriptInterface
        fun moneySprint(target: String, minutes: String) = Money.startSprint(this@MainActivity, target.toIntOrNull() ?: 5000, minutes.toIntOrNull() ?: 30)

        /** 알림 문구를 직접 붙여 넣어 기록 (알림을 놓쳤을 때) */
        @JavascriptInterface
        fun moneyIngest(text: String): String {
            if (Money.parse(text) == null) return "fail"
            return if (Money.ingest(this@MainActivity, text) > 0) "ok" else "dup"
        }

        // ---------- 기록 공유 (배포용) ----------

        @JavascriptInterface
        fun captureUploadInfo(): String = CaptureUpload.infoJson(this@MainActivity)

        @JavascriptInterface
        fun captureUpload() {
            CaptureUpload.runAsync(this@MainActivity) { ok, msg -> runOnUiThread { toast(msg); refreshWeb() } }
        }

        @JavascriptInterface
        fun reportInfo(): String = Report.infoJson(this@MainActivity)

        @JavascriptInterface
        fun reportSeen(date: String) = Report.setSeen(this@MainActivity, date)

        @JavascriptInterface
        fun setReportNotify(on: Boolean) = Report.setNotify(this@MainActivity, on)

        @JavascriptInterface
        fun reportFetch() { Report.fetchAsync(this@MainActivity) { runOnUiThread { refreshWeb() } } }

        /** 비공개 리포트를 외부 브라우저로: 10분짜리 링크를 받아 연다 */
        @JavascriptInterface
        fun openReportLink(date: String) {
            Thread {
                val u = Report.secureLink(this@MainActivity, date)
                runOnUiThread {
                    if (u == null) toast("링크를 만들지 못했어요. 잠시 뒤 다시 해 주세요.")
                    else try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) } catch (e: Exception) {}
                }
            }.start()
        }

        @JavascriptInterface
        fun openExternal(url: String) {
            if (!url.startsWith("https://ko123tp-collab.github.io/")) return
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) {}
        }

        @JavascriptInterface
        fun getShare(): String = Share.statusJson(this@MainActivity)

        @JavascriptInterface
        fun setShare(on: Boolean, name: String, gps: Boolean) {
            Share.setConfig(this@MainActivity, on, name, gps)
        }

        @JavascriptInterface
        fun shareNow() {
            Share.runAsync(this@MainActivity) { ok, msg ->
                runOnUiThread {
                    toast(if (ok) "기록 공유 · $msg" else "기록 공유 $msg")
                    refreshWeb()
                }
            }
        }

        // ---------- 서버(GitHub) 동기화 ----------

        @JavascriptInterface
        fun getSync(): String = Sync.statusJson(this@MainActivity)

        @JavascriptInterface
        fun setSync(repo: String, token: String) {
            Sync.setConfig(this@MainActivity, repo, token.ifBlank { null })
        }

        @JavascriptInterface
        fun syncNow() {
            Sync.runAsync(this@MainActivity) { ok, msg ->
                runOnUiThread {
                    toast(if (ok) "동기화 완료 · $msg" else "동기화 $msg")
                    refreshWeb()
                }
            }
        }

        // ---------- 후면 단속 카메라 ----------

        private fun notifyCams() {
            Sync.runAsync(this@MainActivity)
            if (TrackingService.running) {
                startService(Intent(this@MainActivity, TrackingService::class.java).setAction(TrackingService.ACTION_CAMERAS))
            }
        }

        @JavascriptInterface
        fun getCameras(): String = CamLearn.annotate(this@MainActivity, db.camerasJson())

        @JavascriptInterface
        fun addCamera(lat: String, lng: String, speed: String): String {
            val id = db.addCamera("내가 추가한 카메라", lat.toDouble(), lng.toDouble(), speed.toIntOrNull() ?: 50)
            notifyCams()
            return id.toString()
        }

        @JavascriptInterface
        fun updateCamera(id: String, json: String) {
            db.updateCamera(id.toLong(), json)
            try { if (JSONObject(json).has("lat")) CamLearn.reset(this@MainActivity, id.toLong()) } catch (e: Exception) {}
            notifyCams()
        }

        @JavascriptInterface
        fun deleteCamera(id: String) {
            db.deleteCamera(id.toLong())
            notifyCams()
        }

        @JavascriptInterface
        fun getCamAlert(): Boolean = TrackingService.camAlertEnabled(this@MainActivity)

        @JavascriptInterface
        fun setCamAlert(on: Boolean) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("camAlert", on).apply()
        }

        @JavascriptInterface
        fun getGameChime(): Boolean = Alerter.gameChimeOn(this@MainActivity)

        @JavascriptInterface
        fun setGameChime(on: Boolean) = Alerter.setGameChimeOn(this@MainActivity, on)

        @JavascriptInterface
        fun testVoice() {
            // 카메라 경고 미리 듣기: 음성 안내가 꺼져 있어도 들려야 함
            runOnUiThread { previewAlerter().speakAlert("전방 50킬로, 후면 단속 카메라입니다.") }
        }

        @JavascriptInterface
        fun testChime() {
            runOnUiThread { previewAlerter().chime() }
        }

        /** 마지막으로 알려진 내 위치 [위도, 경도] (없으면 빈 문자열) */
        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun lastLocation(): String {
            if (!hasLocation()) return ""
            val lm = getSystemService(android.location.LocationManager::class.java) ?: return ""
            var best: android.location.Location? = null
            for (p in listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)) {
                try {
                    val l = lm.getLastKnownLocation(p) ?: continue
                    if (best == null || l.time > best.time) best = l
                } catch (e: Exception) {
                }
            }
            val b = best ?: return ""
            return "[${b.latitude},${b.longitude}]"
        }

        // ---------- 테마 · 오버레이 ----------

        @JavascriptInterface
        fun getTheme(): String = themeMode()

        @JavascriptInterface
        fun systemDark(): Boolean = this@MainActivity.systemDark()

        @JavascriptInterface
        fun setTheme(mode: String) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putString("theme", mode).apply()
            runOnUiThread { applyTheme(isDark()) }
        }

        @JavascriptInterface
        fun getOverlay(): Boolean = TrackingService.overlayEnabled(this@MainActivity)

        @JavascriptInterface
        fun setOverlay(on: Boolean) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("overlay", on).apply()
            if (on && !Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread {
                    toast("'다른 앱 위에 표시'를 허용해 주세요")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }
            if (TrackingService.running) {
                startService(Intent(this@MainActivity, TrackingService::class.java).setAction(TrackingService.ACTION_OVERLAY))
            }
        }

        // ---------- 업데이트 ----------

        @JavascriptInterface
        fun version(): String = myVersion().toString()

        @JavascriptInterface
        fun checkUpdate() {
            this@MainActivity.checkUpdate()
        }

        @JavascriptInterface
        fun installUpdate() {
            runOnUiThread { this@MainActivity.installUpdate() }
        }

        // ---------- 화면 구조 기록 모드 ----------

        @JavascriptInterface
        fun captureStatus(): String {
            val prefs = getSharedPreferences(ScreenReaderService.PREFS, MODE_PRIVATE)
            val selected = prefs.getStringSet("apps", emptySet()) ?: emptySet()
            val seen = (prefs.getString("seen", "") ?: "").split(',').filter { it.isNotBlank() }
            val all = LinkedHashSet<String>()
            all.addAll(selected)
            // 폰에 깔린 배달 앱도 바로 보여 줌 (열어 본 적 없어도)
            val installed = HashSet<String>()
            try {
                for (ai in packageManager.getInstalledApplications(0)) {
                    val p = ai.packageName
                    val lp = p.lowercase()
                    if (p == "com.woowahan.bros" || lp.contains("coupang")) {
                        val lb = try { packageManager.getApplicationLabel(ai).toString() } catch (e: Exception) { "" }
                        if (isDeliveryApp(p, lb)) { installed.add(p); all.add(p) }
                    }
                }
            } catch (e: Exception) {}
            all.addAll(seen)
            val apps = JSONArray()
            for (p in all) {
                val label = try {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString()
                } catch (e: Exception) {
                    ""
                }
                if (!isDeliveryApp(p, label)) continue
                apps.put(JSONObject().put("pkg", p).put("label", label).put("on", p in selected).put("auto", ScreenReaderService.isAuto(p)))
            }
            val files = ScreenReaderService.captureDir(this@MainActivity).listFiles() ?: emptyArray<File>()
            var lines = 0L
            var bytes = 0L
            for (f in files) {
                bytes += f.length()
                f.forEachLine { lines++ }
            }
            return JSONObject()
                .put("running", TrackingService.running)
                .put("hasBaemin", "com.woowahan.bros" in installed)
                .put("hasCoupang", installed.any { it != "com.woowahan.bros" })
                .put("enabled", ScreenReaderService.isEnabled(this@MainActivity))
                .put("on", prefs.getBoolean("on", false))
                .put("apps", apps)
                .put("count", lines)
                .put("bytes", bytes)
                .toString()
        }

        @JavascriptInterface
        fun setCaptureOn(on: Boolean) {
            getSharedPreferences(ScreenReaderService.PREFS, MODE_PRIVATE).edit().putBoolean("on", on).apply()
        }

        @JavascriptInterface
        fun setCaptureApp(pkg: String, on: Boolean) {
            val prefs = getSharedPreferences(ScreenReaderService.PREFS, MODE_PRIVATE)
            val set = HashSet(prefs.getStringSet("apps", emptySet()) ?: emptySet())
            if (on) set.add(pkg) else set.remove(pkg)
            prefs.edit().putStringSet("apps", set).apply()
        }

        /** 지인용 재정 기록 정리 (지인용 설치 파일에만 ShareCleanup 이 있음 → 개인용은 항상 off) */
        private fun cleanupCall(m: String): String = try {
            Class.forName("com.rider.log.ShareCleanup").getMethod(m, Context::class.java).invoke(null, this@MainActivity) as String
        } catch (e: Exception) { if (m == "state") "{\"enabled\":false}" else "off" }

        @JavascriptInterface
        fun shareCleanupState(): String = cleanupCall("state")

        @JavascriptInterface
        fun shareCleanupRun(): String = cleanupCall("run")

        /** 최초 실행 권한 상태 (지인용 시작 안내) */
        @JavascriptInterface
        fun permState(): String {
            val sdk = Build.VERSION.SDK_INT
            val notif = sdk < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val src = try {
                if (sdk >= 30) packageManager.getInstallSourceInfo(packageName).installingPackageName else @Suppress("DEPRECATION") packageManager.getInstallerPackageName(packageName)
            } catch (e: Exception) { null }
            return JSONObject().put("location", hasLocation()).put("notif", notif).put("notifNeeded", sdk >= 33)
                .put("a11y", ScreenReaderService.isEnabled(this@MainActivity)).put("overlay", Settings.canDrawOverlays(this@MainActivity))
                .put("battery", pm.isIgnoringBatteryOptimizations(packageName)).put("sdk", sdk)
                .put("restrictedLikely", sdk >= 33 && src != "com.android.vending").toString()
        }

        /** 위치·알림 권한 요청 */
        @JavascriptInterface
        fun askPerms() {
            runOnUiThread {
                val need = ArrayList<String>()
                if (!hasLocation()) { need.add(Manifest.permission.ACCESS_FINE_LOCATION); need.add(Manifest.permission.ACCESS_COARSE_LOCATION) }
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS)
                if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_PERM_ONLY) else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        }

        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        @JavascriptInterface
        fun openAppInfo() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        @JavascriptInterface
        fun exportCapture() {
            runOnUiThread {
                val name = "화면기록_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(Date()) + ".jsonl.gz"
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/gzip")
                    .putExtra(Intent.EXTRA_TITLE, name)
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_EXPORT_CAPTURE)
            }
        }

        @JavascriptInterface
        fun clearCapture() {
            ScreenReaderService.captureDir(this@MainActivity).listFiles()?.forEach { it.delete() }
        }

        @JavascriptInterface
        fun openBatterySettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (e: Exception) {
                    toast("설정 화면을 열 수 없어요")
                }
            }
        }
    }
}
