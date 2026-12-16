package com.rider.log

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 타임라인 재생 영상 저장 (v132, 2026-12-16).
 * 화면 녹화(MediaProjection) 대신 앱이 안 보이는 지도 화면(WebView)에서 장면을 한 장씩 그려 세로 MP4(H.264)로 만든다.
 * 동의 창이 없고, 만드는 동안 다른 앱을 써도 된다. 소리를 켰으면 효과음·배경음을 합성해 넣는다
 * → 갤러리 Movies/RiderLog/RiderLog_날짜.mp4 → 공유. GPS·운행 기록은 읽기만 하고 새로 모으거나 올리지 않는다.
 */
object Replay {
    /** 화면(MainActivity)에 알림: {state: saved|fail|cancel, msg?, uri?} */
    @Volatile var listener: ((JSONObject) -> Unit)? = null
    /** 앱 화면을 보고 있는지 (저장 뒤 공유 창을 바로 띄울지) */
    @Volatile var visible = false

    fun emit(state: String, msg: String? = null, uri: Uri? = null) {
        val o = JSONObject().put("state", state)
        if (msg != null) o.put("msg", msg)
        if (uri != null) o.put("uri", uri.toString())
        Handler(Looper.getMainLooper()).post { listener?.invoke(o) }
    }

    fun dir(ctx: Context): File = File(ctx.cacheDir, "replay").apply { mkdirs() }

    /** 남은 저장 공간(바이트) — 임시 파일과 갤러리 양쪽 */
    fun freeBytes(ctx: Context): Long = try {
        minOf(StatFs(ctx.cacheDir.path).availableBytes, StatFs(Environment.getExternalStorageDirectory().path).availableBytes)
    } catch (e: Exception) { Long.MAX_VALUE }

    fun shareIntent(uri: Uri): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        "타임라인 영상 공유"
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 영상 크기: 1080×1920 (인코더가 못 하면 720×1280) */
    fun videoSize(): IntArray {
        val caps = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .map { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
        } catch (e: Exception) { emptyList<MediaCodecInfo.VideoCapabilities>() }
        for (c in listOf(intArrayOf(1080, 1920), intArrayOf(720, 1280)))
            if (caps.any { v -> try { v.areSizeAndRateSupported(c[0], c[1], 30.0) } catch (e: Exception) { false } }) return c
        return intArrayOf(720, 1280)
    }

    /** 갤러리(Movies/RiderLog)에 저장하고 content:// 주소를 돌려줌 */
    fun saveToGallery(ctx: Context, f: File, name: String): Uri {
        val cr = ctx.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RiderLog")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv)
                ?: throw IllegalStateException("갤러리에 파일을 만들지 못했어요")
            try {
                cr.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: throw IllegalStateException("갤러리 파일을 열지 못했어요")
            } catch (e: Exception) { cr.delete(uri, null, null); throw e }
            cv.clear(); cv.put(MediaStore.Video.Media.IS_PENDING, 0)
            cr.update(uri, cv, null, null)
            return uri
        }
        @Suppress("DEPRECATION")
        val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "RiderLog").apply { mkdirs() }
        var out = File(d, name)
        var k = 1
        while (out.exists()) out = File(d, name.removeSuffix(".mp4") + " ($k).mp4").also { k++ }
        try { f.inputStream().use { i -> out.outputStream().use { i.copyTo(it) } } } catch (e: Exception) { out.delete(); throw e }
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, out.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            @Suppress("DEPRECATION") put(MediaStore.Video.Media.DATA, out.absolutePath)
        }
        return cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: Uri.fromFile(out)
    }
}

/** 비트맵 장면을 받아 H.264 MP4로 (YUV420 직접 변환, 장면마다 시각을 정해서 넣음) */
class FrameEncoder(private val w: Int, private val h: Int, private val fps: Int, out: File) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var started = false
    private val info = MediaCodec.BufferInfo()
    private val px = IntArray(w * h)

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun encode(bmp: Bitmap, index: Int) {
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var ii: Int
        while (true) { ii = codec.dequeueInputBuffer(10_000); if (ii >= 0) break; drain(false) }
        val img = codec.getInputImage(ii) ?: throw IllegalStateException("no input image")
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        val yr = yP.rowStride; val yx = yP.pixelStride; val ur = uP.rowStride; val ux = uP.pixelStride; val vr = vP.rowStride; val vx = vP.pixelStride
        for (j in 0 until h) {
            val row = j * w; val yo = j * yr
            for (i in 0 until w) {
                val c = px[row + i]
                val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                yb.put(yo + i * yx, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
            }
        }
        for (j in 0 until h / 2) {
            val row = j * 2 * w
            for (i in 0 until w / 2) {
                val c = px[row + i * 2]
                val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                ub.put(j * ur + i * ux, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                vb.put(j * vr + i * vx, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
            }
        }
        codec.queueInputBuffer(ii, 0, w * h * 3 / 2, index * 1_000_000L / fps, 0)
        drain(false)
    }

    private fun drain(end: Boolean) {
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!end) return else continue }
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true; continue }
            if (oi < 0) continue
            val ob = codec.getOutputBuffer(oi)!!
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && started) {
                ob.position(info.offset); ob.limit(info.offset + info.size)
                muxer.writeSampleData(track, ob, info)
            }
            codec.releaseOutputBuffer(oi, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    fun finish(lastIndex: Int) {
        var ii: Int
        while (true) { ii = codec.dequeueInputBuffer(10_000); if (ii >= 0) break; drain(false) }
        codec.queueInputBuffer(ii, 0, 0, (lastIndex + 1) * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        release()
    }

    fun release() {
        try { codec.stop() } catch (e: Exception) {}
        try { codec.release() } catch (e: Exception) {}
        try { if (started) muxer.stop() } catch (e: Exception) {}
        try { muxer.release() } catch (e: Exception) {}
    }
}

/**
 * 영상 만들기 포그라운드 서비스 (dataSync 타입).
 * 안 보이는 WebView(1080×1920)에 앱 화면을 '영상 모드'로 띄우고, 장면마다 rpvFrame(t) → 지도 조각이 다 뜰 때까지 기다림(rpvReady)
 * → 비트맵으로 그려 FrameEncoder에 넣음. 30fps.
 */
class ReplayVideoService : Service() {
    companion object {
        const val START = "com.rider.log.REPLAY_VIDEO"
        const val CANCEL = "com.rider.log.REPLAY_VIDEO_CANCEL"
        private const val CHANNEL = "replay_video"
        private const val NID = 7302
        private const val FPS = 30
        private const val VW = 1080
        private const val VH = 1920
        @Volatile var busy = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var web: WebView? = null
    @Volatile private var cancel = false
    private var enc: FrameEncoder? = null
    private var bmp: Bitmap? = null
    private var date = ""
    private var sound = true
    private var frames = 0
    private var lenMs = 0L
    private var lastPct = -1
    private var blankChecked = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (busy) { } else start(intent.getStringExtra("json") ?: "{}")
            CANCEL -> { cancel = true; if (!busy) stopSelf() }
            else -> if (!busy) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String, pct: Int): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "타임라인 영상 만들기", NotificationManager.IMPORTANCE_LOW))
        val cancelPi = PendingIntent.getService(this, 3, Intent(this, ReplayVideoService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        @Suppress("DEPRECATION")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("타임라인 영상 만드는 중")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, pct.coerceIn(0, 100), pct < 0)
            .addAction(Notification.Action.Builder(null, "취소", cancelPi).build())
            .build()
    }

    private fun start(json: String) {
        busy = true; cancel = false
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NID, notification("준비 중…", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NID, notification("준비 중…", -1))
        } catch (e: Exception) { done("fail", "영상을 만들기 시작하지 못했어요"); return }
        val o = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        date = o.optString("date").filter { it.isDigit() || it == '-' }.take(10)
        sound = o.optBoolean("sound", true)
        val from = o.optLong("from"); val to = o.optLong("to")
        worker.execute {
            try {
                Replay.dir(this).listFiles()?.forEach { it.delete() }
                val db = Db.get(this)
                val payload = "{\"data\":" + db.dataJson(from, to) + ",\"track\":" + db.trackJson(from, to) +
                    ",\"from\":" + from + ",\"to\":" + to + ",\"date\":" + JSONObject.quote(date) +
                    ",\"speed\":" + o.optDouble("speed", 1.0) + ",\"view\":" + JSONObject.quote(if (o.optString("view") == "all") "all" else "follow") +
                    ",\"sound\":" + sound + ",\"now\":" + System.currentTimeMillis() + "}"
                main.post { setupWeb(payload) }
            } catch (e: Exception) { done("fail", "기록을 읽지 못했어요") }
        }
    }

    inner class Data(private val payload: String) {
        @JavascriptInterface fun data(): String = payload
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb(payload: String) {
        if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
        try {
            val w = WebView(applicationContext)
            web = w
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            w.webViewClient = WebViewClient()
            w.addJavascriptInterface(Data(payload), "RPV")
            w.measure(View.MeasureSpec.makeMeasureSpec(VW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(VH, View.MeasureSpec.EXACTLY))
            w.layout(0, 0, VW, VH)
            val html = assets.open("index.html").bufferedReader().use { it.readText() }.replaceFirst("<head>", "<head><script>window.__rpVideo=1</script>")
            // 네이버 지도 인증이 이 주소로 등록돼 있어서 앱과 같은 주소로 띄움
            w.loadDataWithBaseURL("https://ko123tp-collab.github.io/", html, "text/html", "utf-8", null)
            waitMap(System.currentTimeMillis())
        } catch (e: Exception) { done("fail", "영상 화면을 준비하지 못했어요") }
    }

    /** 지도 준비 기다림 (최대 25초) */
    private fun waitMap(t0: Long) {
        if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
        val w = web ?: return
        w.evaluateJavascript("(function(){try{return rpvInfo()}catch(e){return '{}'}})()") { r ->
            val o = try { JSONObject(JSONArray("[$r]").getString(0)) } catch (e: Exception) { JSONObject() }
            when {
                o.optBoolean("fail") -> done("fail", "네이버 지도를 불러오지 못했어요. 인터넷을 확인해 주세요")
                o.optBoolean("ok") -> {
                    lenMs = o.optLong("len", 60_000)
                    frames = (lenMs * FPS / 1000).toInt() + 1
                    val sz = Replay.videoSize()
                    try {
                        enc = FrameEncoder(sz[0], sz[1], FPS, File(Replay.dir(this), "video.mp4"))
                        bmp = Bitmap.createBitmap(sz[0], sz[1], Bitmap.Config.ARGB_8888)
                    } catch (e: Exception) { done("fail", "이 폰에서 영상 인코더를 쓸 수 없어요"); return@evaluateJavascript }
                    main.postDelayed({ frame(0, 0) }, 400)
                }
                System.currentTimeMillis() - t0 > 25_000 -> done("fail", "지도를 준비하지 못했어요")
                else -> main.postDelayed({ waitMap(t0) }, 200)
            }
        }
    }

    /** 장면 i: 그 시각으로 맞추고 → 지도 조각이 뜰 때까지(최대 1.5초) → 그려서 인코더로 */
    private fun frame(i: Int, tries: Int) {
        if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
        val w = web ?: return
        if (i >= frames) { finishVideo(); return }
        val js = if (tries == 0) "rpvFrame(" + (i * 1000L / FPS) + ");rpvReady()" else "rpvReady()"
        w.evaluateJavascript(js) { r ->
            val ready = r?.trim('"') == "1"
            if (!ready && tries < 60) { main.postDelayed({ frame(i, tries + 1) }, 25); return@evaluateJavascript }
            main.postDelayed({ capture(i) }, if (tries == 0) 16 else 0)
        }
    }

    private fun capture(i: Int) {
        val w = web ?: return
        val b = bmp ?: return
        try {
            val c = Canvas(b)
            c.drawColor(Color.WHITE)
            c.scale(b.width.toFloat() / VW, b.height.toFloat() / VH)
            w.draw(c)
        } catch (e: Exception) { done("fail", "장면을 그리지 못했어요"); return }
        // 첫 장면이 한 가지 색뿐이면 안 보이는 지도 그리기가 안 되는 폰 (시험판 확인용 안내)
        if (!blankChecked && i >= 2) {
            blankChecked = true
            val p0 = b.getPixel(b.width / 2, b.height / 2)
            var same = true
            for (k in 1..40) { if (b.getPixel(b.width * (k % 7 + 1) / 9, b.height * (k % 5 + 1) / 7) != p0) { same = false; break } }
            if (same) { done("fail", "이 폰에서는 안 보이는 지도를 그리지 못했어요 (빈 화면). 마스터께 알려 주세요"); return }
        }
        worker.execute {
            try { enc?.encode(b, i) } catch (e: Exception) { main.post { done("fail", "영상을 만들다 멈췄어요") }; return@execute }
            val pct = (i + 1) * 100 / frames
            if (pct != lastPct && pct % 2 == 0) {
                lastPct = pct
                try { getSystemService(NotificationManager::class.java).notify(NID, notification("$pct% · 다른 앱을 써도 돼요", pct)) } catch (e: Exception) {}
            }
            main.post { frame(i + 1, 0) }
        }
    }

    private fun finishVideo() {
        val w = web ?: return
        w.evaluateJavascript("rpvCues()") { r ->
            val cues = try { JSONArray("[$r]").getString(0) } catch (e: Exception) { "[]" }
            worker.execute {
                try {
                    enc?.finish(frames - 1); enc = null
                    val ctx = applicationContext
                    val v = File(Replay.dir(ctx), "video.mp4")
                    if (Replay.freeBytes(ctx) < v.length() * 2 + 20_000_000) throw java.io.IOException("ENOSPC")
                    var out = v
                    if (sound) {
                        val mixed = File(Replay.dir(ctx), "mix.mp4")
                        try { ReplaySound.mux(v, ReplaySound.track(cues, 0, frames * 1000L / FPS), mixed); out = mixed } catch (e: Exception) { mixed.delete() }
                    }
                    val uri = Replay.saveToGallery(ctx, out, "RiderLog_" + date.ifBlank { "video" } + ".mp4")
                    main.post { saved(uri) }
                } catch (e: Exception) {
                    val full = (e.message ?: "").contains("ENOSPC") || (e.message ?: "").contains("No space")
                    main.post { done("fail", if (full) "저장 공간이 부족해 영상을 저장하지 못했어요" else "영상을 저장하지 못했어요") }
                }
            }
        }
    }

    private fun saved(uri: Uri) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val pi = PendingIntent.getActivity(this, 4, Replay.shareIntent(uri), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            @Suppress("DEPRECATION")
            nm.notify(NID + 1, Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("갤러리에 저장했어요").setContentText("눌러서 공유하기 · Movies/RiderLog").setContentIntent(pi).setAutoCancel(true).build())
        } catch (e: Exception) {}
        Replay.emit("saved", "갤러리에 저장했어요", uri)
        cleanup()
    }

    private fun done(state: String, msg: String) {
        Replay.emit(state, msg)
        if (state == "fail") try {
            @Suppress("DEPRECATION")
            getSystemService(NotificationManager::class.java).notify(NID + 1, Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("타임라인 영상을 만들지 못했어요").setContentText(msg).setAutoCancel(true).build())
        } catch (e: Exception) {}
        cleanup()
    }

    private fun cleanup() {
        try { enc?.release() } catch (e: Exception) {}
        enc = null
        try { web?.destroy() } catch (e: Exception) {}
        web = null
        bmp = null
        worker.execute { Replay.dir(applicationContext).listFiles()?.forEach { it.delete() } }
        busy = false
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        cancel = true
        if (busy) { try { enc?.release() } catch (e: Exception) {}; try { web?.destroy() } catch (e: Exception) {}; busy = false }
        worker.shutdown()
        super.onDestroy()
    }
}

/**
 * 재생 소리: 픽업·전달·취소 효과음, 시작·끝 알림음, 영상에는 잔잔한 배경음까지.
 * 파일 없이 코드로 만든 소리(사인파)라 저작권·에셋 걱정이 없다.
 */
object ReplaySound {
    const val SR = 44100
    private val cache = HashMap<String, ShortArray>()
    private val main = Handler(Looper.getMainLooper())

    private fun note(buf: FloatArray, at: Int, hz: Double, len: Double, amp: Double, decay: Double) {
        val n = (len * SR).toInt()
        for (i in 0 until n) {
            val j = at + i; if (j < 0 || j >= buf.size) continue
            val t = i.toDouble() / SR
            val env = minOf(1.0, t / 0.005) * exp(-t * decay)
            buf[j] += (amp * env * (sin(2 * PI * hz * t) + 0.25 * sin(4 * PI * hz * t))).toFloat()
        }
    }

    /** 효과음 한 개 (float, -1..1) */
    fun effect(kind: String): FloatArray {
        val b = FloatArray((0.9 * SR).toInt())
        val ms = { x: Int -> x * SR / 1000 }
        when (kind) {
            "pick" -> { note(b, 0, 880.0, 0.18, 0.28, 18.0); note(b, ms(85), 1318.5, 0.3, 0.28, 12.0) }
            "drop" -> { note(b, 0, 1046.5, 0.5, 0.22, 7.0); note(b, ms(55), 1318.5, 0.5, 0.22, 7.0); note(b, ms(110), 1568.0, 0.6, 0.24, 6.0) }
            "cancel" -> { note(b, 0, 392.0, 0.2, 0.22, 14.0); note(b, ms(120), 293.7, 0.3, 0.22, 12.0) }
            "start" -> { note(b, 0, 523.3, 0.25, 0.18, 10.0); note(b, ms(90), 659.3, 0.25, 0.18, 10.0); note(b, ms(180), 784.0, 0.4, 0.2, 8.0) }
            "end" -> { note(b, 0, 523.3, 0.4, 0.2, 6.0); note(b, ms(110), 659.3, 0.4, 0.2, 6.0); note(b, ms(220), 784.0, 0.4, 0.2, 6.0); note(b, ms(330), 1046.5, 0.55, 0.26, 4.5) }
        }
        return b
    }

    /** 재생 화면에서 바로 듣는 효과음 */
    fun play(kind: String) {
        if (kind !in listOf("pick", "drop", "cancel", "start", "end")) return
        Thread {
            try {
                val pcm = synchronized(cache) { cache.getOrPut(kind) { toPcm(effect(kind)) } }
                @Suppress("DEPRECATION")
                val tr = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SR).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
                tr.write(pcm, 0, pcm.size)
                tr.play()
                main.postDelayed({ try { tr.stop(); tr.release() } catch (e: Exception) {} }, pcm.size * 1000L / SR + 200)
            } catch (e: Exception) {}
        }.start()
    }

    private fun toPcm(f: FloatArray): ShortArray = ShortArray(f.size) { (tanh(f[it].toDouble()) * 32000).toInt().toShort() }

    /** 영상 소리 전체: 배경음 + (녹화 시작부터 offset 뒤) 효과음들 */
    fun track(cuesJson: String, offsetMs: Long, durMs: Long): ShortArray {
        val n = (durMs.coerceIn(1000, 30 * 60_000) * SR / 1000).toInt()
        val buf = FloatArray(n)
        // 배경음: C–Am–F–G 2초씩, 부드러운 화음 + 박자 베이스. 앞뒤 1초 서서히
        val chords = arrayOf(doubleArrayOf(261.6, 329.6, 392.0), doubleArrayOf(220.0, 261.6, 329.6), doubleArrayOf(174.6, 220.0, 261.6), doubleArrayOf(196.0, 246.9, 293.7))
        val bar = 2 * SR
        var at = 0; var k = 0
        while (at < n) {
            val c = chords[k % 4]
            for (hz in c) note(buf, at, hz, 2.2, 0.045, 0.6)
            for (q in 0 until 4) note(buf, at + q * SR / 2, c[0] / 2, 0.35, 0.06, 9.0)
            at += bar; k++
        }
        val fade = SR
        for (i in 0 until n) { val g = minOf(1.0, i.toDouble() / fade, (n - i).toDouble() / fade); buf[i] = (buf[i] * g).toFloat() }
        try {
            val arr = JSONArray(cuesJson)
            for (i in 0 until arr.length()) {
                val c = arr.getJSONArray(i)
                val pos = ((offsetMs + c.getLong(0)) * SR / 1000).toInt()
                val e = effect(c.getString(1))
                for (j in e.indices) { val q = pos + j; if (q in 0 until n) buf[q] += e[j] }
            }
        } catch (e: Exception) {}
        return toPcm(buf)
    }

    /** 녹화 영상(무음) + 소리 → 새 MP4 (AAC) */
    fun mux(video: File, pcm: ShortArray, out: File) {
        // 1) 소리를 AAC로
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SR, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val aSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        var aFmt: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var pos = 0; var inDone = false; var outDone = false
        while (!outDone) {
            if (!inDone) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val ib = enc.getInputBuffer(ii)!!
                    ib.clear()
                    val cnt = minOf((ib.capacity() / 2).coerceAtMost(4096), pcm.size - pos)
                    val pts = pos.toLong() * 1_000_000 / SR
                    if (cnt <= 0) { enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else {
                        val bb = ByteBuffer.allocate(cnt * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until cnt) bb.putShort(pcm[pos + i])
                        ib.put(bb.array()); enc.queueInputBuffer(ii, 0, cnt * 2, pts, 0); pos += cnt
                    }
                }
            }
            val oi = enc.dequeueOutputBuffer(info, 10_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) aFmt = enc.outputFormat
            else if (oi >= 0) {
                val ob = enc.getOutputBuffer(oi)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                    val bytes = ByteArray(info.size); ob.position(info.offset); ob.get(bytes)
                    val bi = MediaCodec.BufferInfo(); bi.set(0, info.size, info.presentationTimeUs, info.flags)
                    aSamples.add(bytes to bi)
                }
                enc.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
            }
        }
        enc.stop(); enc.release()
        // 2) 영상 트랙과 합치기 (시각 순서로 번갈아 씀)
        val ex = MediaExtractor()
        ex.setDataSource(video.absolutePath)
        var vIn = -1
        for (i in 0 until ex.trackCount) if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) { vIn = i; break }
        if (vIn < 0 || aFmt == null) { ex.release(); throw IllegalStateException("no track") }
        ex.selectTrack(vIn)
        val vFmt = ex.getTrackFormat(vIn)
        val mx = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val vt = mx.addTrack(vFmt)
            val at = mx.addTrack(aFmt)
            mx.start()
            val maxIn = if (vFmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) vFmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 2 * 1024 * 1024
            val vb = ByteBuffer.allocate(maxOf(maxIn, 1024 * 1024))
            val vi = MediaCodec.BufferInfo()
            var ai = 0
            while (true) {
                vb.clear()
                val sz = ex.readSampleData(vb, 0)
                if (sz < 0) break
                val t = ex.sampleTime
                while (ai < aSamples.size && aSamples[ai].second.presentationTimeUs <= t) {
                    val s = aSamples[ai++]; mx.writeSampleData(at, ByteBuffer.wrap(s.first), s.second)
                }
                @Suppress("WrongConstant")
                vi.set(0, sz, t, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mx.writeSampleData(vt, vb, vi)
                ex.advance()
            }
            while (ai < aSamples.size) { val s = aSamples[ai++]; mx.writeSampleData(at, ByteBuffer.wrap(s.first), s.second) }
            mx.stop()
        } finally {
            mx.release(); ex.release()
        }
    }
}
