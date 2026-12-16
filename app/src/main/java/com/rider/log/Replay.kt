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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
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
 * 화면 녹화(MediaProjection) 대신 장면을 한 장씩 그려 세로 MP4(H.264)로 만든다 (v135부터 그리기는 앱이 직접, ReplayFrameDrawer).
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
 * 영상 만들기 포그라운드 서비스 (dataSync 타입, v135).
 * 재생 화면(JS rpvScript)이 장면별 계산을 대본(JSON 파일)으로 넘기면, 여기서 V월드 지도 조각을 받아 두고
 * 장면을 앱이 직접 그림(ReplayFrameDrawer) → 그리기와 압축을 동시에(별도 스레드) 돌려 MP4로. 30fps, 1080×1920.
 */
class ReplayVideoService : Service() {
    companion object {
        const val START = "com.rider.log.REPLAY_VIDEO"
        const val CANCEL = "com.rider.log.REPLAY_VIDEO_CANCEL"
        private const val CHANNEL = "replay_video"
        private const val NID = 7302
        @Volatile var busy = false
        fun scriptFile(ctx: Context) = File(ctx.cacheDir, "replay_script.json")
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancel = false
    private var date = ""
    private var sound = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!busy) start(intent.getStringExtra("json") ?: "{}")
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

    private fun progress(text: String, pct: Int) {
        try { getSystemService(NotificationManager::class.java).notify(NID, notification(text, pct)) } catch (e: Exception) {}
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
        Thread { run() }.start()
    }

    private fun run() {
        val ctx = applicationContext
        try {
            Replay.dir(ctx).listFiles()?.forEach { it.delete() }
            val sc = JSONObject(scriptFile(ctx).readText())
            val d = ReplayFrameDrawer(sc)
            val sec = { ms: Long -> String.format(java.util.Locale.US, "%.0f", ms / 1000.0) }
            // 1) 지도 조각 받기 (8개씩 동시에)
            val t0 = SystemClock.elapsedRealtime()
            val keys = d.neededTiles()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            val got = java.util.concurrent.atomic.AtomicInteger()
            keys.forEach { k -> pool.execute { if (!cancel) d.fetch(k); val n = got.incrementAndGet(); if (n % 20 == 0) progress("지도 받는 중 $n/${keys.size}", 0) } }
            pool.shutdown(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.MINUTES)
            val tileMs = SystemClock.elapsedRealtime() - t0
            if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
            // 2) 소리를 먼저 한 번에 압축 (v138: 잘게 쪼개 기다리던 방식이라 37초 걸렸음)
            val s0 = SystemClock.elapsedRealtime()
            val aac = if (sound) try { ReplaySound.encodeAac(ReplaySound.track(sc.optJSONArray("cues")?.toString() ?: "[]", 0, d.frames * 1000L / d.fps)) } catch (e: Exception) { null } else null
            val sndMs = SystemClock.elapsedRealtime() - s0
            // 3) 장면 그리기 + 압축: 그래픽칩으로 압축기 그림판에 바로 그림. 안 되는 폰이면 예전 방식(호환 모드)
            val sz = Replay.videoSize()
            val out = File(Replay.dir(ctx), "video.mp4")
            val r0 = SystemClock.elapsedRealtime()
            var mode = "그래픽칩"
            val gpuOk = try { gpuRender(d, sz, out, aac); true } catch (e: Exception) { if (cancel) false else { out.delete(); false } }
            if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
            var final = out
            if (!gpuOk) {
                mode = "호환 모드"
                val err = cpuRender(d, sz, out)
                if (cancel) { done("cancel", "영상 만들기를 취소했어요"); return }
                if (err != null) { done("fail", "영상을 만들다 멈췄어요 ($err)"); return }
                if (aac != null) {
                    val mixed = File(Replay.dir(ctx), "mix.mp4")
                    try { ReplaySound.mux(out, aac, mixed); final = mixed } catch (e: Exception) { mixed.delete() }
                }
            }
            val renderMs = SystemClock.elapsedRealtime() - r0
            if (Replay.freeBytes(ctx) < final.length() + 20_000_000) throw java.io.IOException("ENOSPC")
            val uri = Replay.saveToGallery(ctx, final, "RiderLog_" + date.ifBlank { "video" } + ".mp4")
            val total = SystemClock.elapsedRealtime() - t0
            val how = "총 ${sec(total)}초 · 지도 받기 ${sec(tileMs)}초 · 소리 ${sec(sndMs)}초 · 그리기·압축 ${sec(renderMs)}초 · $mode"
            main.post { saved(uri, how) }
        } catch (e: Exception) {
            val full = (e.message ?: "").contains("ENOSPC") || (e.message ?: "").contains("No space")
            // 원인을 알 수 있게 오류 이름을 같이 보여 줌 (v136)
            main.post { done("fail", if (full) "저장 공간이 부족해 영상을 저장하지 못했어요" else "영상을 저장하지 못했어요 (" + e.javaClass.simpleName + ": " + (e.message ?: "").take(80) + ")") }
        }
    }

    private fun pct(i: Int, n: Int, last: IntArray) {
        val p = (i + 1) * 100 / n
        if (p != last[0] && p % 2 == 0) { last[0] = p; progress("$p% · 다른 앱을 써도 돼요", p) }
    }

    /**
     * 그래픽칩 방식 (v138): 압축기가 내준 그림판(Surface)에 하드웨어 캔버스로 바로 그림 → 색 변환을 압축기가 함.
     * 압축기가 붙이는 시각은 실제 시계라, 나온 순서대로 장면 번호 × (1/fps)로 다시 매김. 소리는 같은 파일에 함께 씀.
     */
    private fun gpuRender(d: ReplayFrameDrawer, sz: IntArray, out: File, aac: ReplaySound.Aac?) {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, sz[0], sz[1]).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, d.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger("max-bframes", 0)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        var surface: android.view.Surface? = null
        var drainErr: Exception? = null
        try {
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            val mx = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mx
            // 압축된 결과를 계속 꺼내 파일에 쓰는 스레드
            val drainT = Thread {
                try {
                    val info = MediaCodec.BufferInfo()
                    var vt = -1; var at = -1; var started = false; var k = 0L; var ai = 0
                    val step = 1_000_000L / d.fps
                    while (true) {
                        val oi = codec.dequeueOutputBuffer(info, 10_000)
                        if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) continue
                        if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            vt = mx.addTrack(codec.outputFormat)
                            if (aac != null) at = mx.addTrack(aac.format)
                            mx.start(); started = true; continue
                        }
                        if (oi < 0) continue
                        val ob = codec.getOutputBuffer(oi)!!
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && started) {
                            val pts = k * step; k++
                            if (at >= 0) while (ai < aac!!.samples.size && aac.samples[ai].second.presentationTimeUs <= pts) { val s = aac.samples[ai++]; mx.writeSampleData(at, ByteBuffer.wrap(s.first), s.second) }
                            val bi = MediaCodec.BufferInfo(); bi.set(info.offset, info.size, pts, info.flags)
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            mx.writeSampleData(vt, ob, bi)
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (eos) {
                            if (at >= 0) while (ai < aac!!.samples.size) { val s = aac.samples[ai++]; mx.writeSampleData(at, ByteBuffer.wrap(s.first), s.second) }
                            break
                        }
                    }
                } catch (e: Exception) { drainErr = e }
            }
            drainT.start()
            val last = intArrayOf(-1)
            for (i in 0 until d.frames) {
                if (cancel) throw InterruptedException("cancel")
                if (drainErr != null) throw drainErr!!
                val c = surface.lockHardwareCanvas()
                try { d.draw(c, i, sz[0], sz[1]) } finally { surface.unlockCanvasAndPost(c) }
                pct(i, d.frames, last)
            }
            codec.signalEndOfInputStream()
            drainT.join(60_000)
            if (drainErr != null) throw drainErr!!
            if (drainT.isAlive) throw IllegalStateException("drain timeout")
            mx.stop()
        } finally {
            try { codec.stop() } catch (e: Exception) {}
            try { codec.release() } catch (e: Exception) {}
            try { surface?.release() } catch (e: Exception) {}
            try { muxer?.release() } catch (e: Exception) {}
        }
    }

    /** 호환 모드 (v135 방식): 일반 메모리에 그려 색을 손으로 바꿔 압축. 그리기와 압축은 다른 스레드에서 동시에. 실패하면 오류 이름 */
    private fun cpuRender(d: ReplayFrameDrawer, sz: IntArray, out: File): String? {
        val enc = FrameEncoder(sz[0], sz[1], d.fps, out)
        val free = java.util.concurrent.ArrayBlockingQueue<Bitmap>(3)
        repeat(3) { free.put(Bitmap.createBitmap(sz[0], sz[1], Bitmap.Config.ARGB_8888)) }
        val full = java.util.concurrent.ArrayBlockingQueue<Pair<Int, Bitmap>>(3)
        var encErr: Exception? = null
        val encT = Thread {
            try {
                while (true) { val (i, b) = full.take(); if (i < 0) break; enc.encode(b, i); free.put(b) }
            } catch (e: Exception) { encErr = e; free.offer(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }
        encT.start()
        val last = intArrayOf(-1)
        for (i in 0 until d.frames) {
            if (cancel || encErr != null) break
            val b = free.take()
            if (b.width != sz[0]) break
            d.draw(Canvas(b), i, sz[0], sz[1])
            full.put(i to b)
            pct(i, d.frames, last)
        }
        full.put(Pair(-1, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
        encT.join()
        if (cancel || encErr != null) { enc.release(); return encErr?.javaClass?.simpleName }
        enc.finish(d.frames - 1)
        return null
    }

    private fun saved(uri: Uri, how: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val pi = PendingIntent.getActivity(this, 4, Replay.shareIntent(uri), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            @Suppress("DEPRECATION")
            nm.notify(NID + 1, Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("갤러리에 저장했어요 · 눌러서 공유").setContentText(how)
                .setStyle(Notification.BigTextStyle().bigText("Movies/RiderLog\n$how"))
                .setContentIntent(pi).setAutoCancel(true).build())
        } catch (e: Exception) {}
        Replay.emit("saved", "갤러리에 저장했어요 ($how)", uri)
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
        val ctx = applicationContext
        Thread { Replay.dir(ctx).listFiles()?.forEach { it.delete() }; scriptFile(ctx).delete() }.start()
        busy = false
        main.post {
            @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        }
    }

    override fun onDestroy() {
        cancel = true
        super.onDestroy()
    }
}

/**
 * 영상 한 장면 그리기 (v135). 재생 화면(JS rpDraw)과 같은 모양: V월드 지도 조각 → 지나온 경로(파랑)·최근 구간(밝은 파랑)
 * → 배지(픽업 앰버·전달 민트·회수 보라·취소 회색, 진행 중 라벨, B마트 B) → 현재 위치 → 배너·건수 박스 → 출처.
 * 좌표는 405×720 논리 크기로 그리고 실제 크기(1080×1920)로 늘림.
 */
class ReplayFrameDrawer(private val sc: JSONObject) {
    val fps = sc.optInt("fps", 30)
    val frames = sc.optInt("frames", 0)
    private val lw = sc.optDouble("w", 405.0).toFloat()
    private val lh = sc.optDouble("h", 720.0).toFloat()
    private val fr = sc.getJSONObject("fr")
    private val cx = arr(fr.getJSONArray("cx")); private val cy = arr(fr.getJSONArray("cy")); private val zz = arr(fr.getJSONArray("z"))
    private val fi = iarr(fr.getJSONArray("i")); private val tf = arr(fr.getJSONArray("tf")); private val fj = iarr(fr.getJSONArray("j0"))
    private val fn = fr.getJSONArray("n"); private val fs = fr.getJSONArray("s")
    private val px: DoubleArray; private val py: DoubleArray; private val pc: IntArray
    private val marks = sc.getJSONArray("marks")
    private val layer = sc.optString("layer", "white"); private val ext = sc.optString("ext", "png"); private val key = sc.optString("key")
    private val bgc = col(sc.optString("bgc", "#EEF0EA"))
    private val tiles = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private val decoded = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>?) = size > 48 }
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = bold }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()

    init {
        val pts = sc.getJSONArray("pts"); val cs = sc.getJSONArray("c")
        px = DoubleArray(pts.length()) { pts.getJSONArray(it).getDouble(0) }
        py = DoubleArray(pts.length()) { pts.getJSONArray(it).getDouble(1) }
        pc = IntArray(cs.length()) { cs.getInt(it) }
    }

    /** 색 글자 → 색. '#fff' 같은 3자리도 받음 (v136: Color.parseColor는 3자리를 못 읽어 첫 전달 배지에서 영상이 멈췄음) */
    private fun col(x: String): Int = try {
        val h = x.trim().removePrefix("#")
        Color.parseColor("#" + if (h.length == 3) h.map { "$it$it" }.joinToString("") else h)
    } catch (e: Exception) { Color.WHITE }

    private fun arr(a: JSONArray) = DoubleArray(a.length()) { a.getDouble(it) }
    private fun iarr(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }

    private class View(val zt: Int, val n: Int, val ws: Double, val c0: Double, val c1: Double, val x0: Int, val x1: Int, val y0: Int, val y1: Int)
    private fun view(i: Int): View {
        val z = zz[i]; val zt = Math.round(z).toInt().coerceIn(6, 19); val n = 1 shl zt; val ws = 256.0 * Math.pow(2.0, z)
        return View(zt, n, ws, cx[i], cy[i], Math.floor((cx[i] - lw / 2 / ws) * n).toInt(), Math.floor((cx[i] + lw / 2 / ws) * n).toInt(),
            Math.floor((cy[i] - lh / 2 / ws) * n).toInt(), Math.floor((cy[i] + lh / 2 / ws) * n).toInt())
    }

    /** 모든 장면에 필요한 지도 조각 */
    fun neededTiles(): List<String> {
        val s = LinkedHashSet<String>()
        for (i in 0 until frames) { val v = view(i); for (x in v.x0..v.x1) for (y in v.y0..v.y1) if (x >= 0 && y >= 0 && x < v.n && y < v.n) s.add("${v.zt}/$x/$y") }
        return s.toList()
    }

    fun fetch(k: String) {
        val (z, x, y) = k.split("/")
        for (attempt in 0..1) {
            try {
                val c = java.net.URL("https://api.vworld.kr/req/wmts/1.0.0/$key/$layer/$z/$y/$x.$ext").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 10000
                if (c.responseCode == 200 && (c.contentType ?: "").startsWith("image")) { tiles[k] = c.inputStream.use { it.readBytes() }; return }
                c.disconnect()
            } catch (e: Exception) {}
        }
    }

    private fun tile(k: String): Bitmap? {
        decoded[k]?.let { return it }
        val b = tiles[k] ?: return null
        val bm = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
        decoded[k] = bm
        return bm
    }

    fun draw(c: Canvas, i: Int, W: Int, H: Int) {
        c.save()
        sc2 = W / lw
        c.scale(W / lw, H / lh)
        c.drawColor(bgc)
        val v = view(i)
        val ts = (v.ws / v.n).toFloat()
        val sxOf = { wx: Double -> ((wx - v.c0) * v.ws + lw / 2).toFloat() }
        val syOf = { wy: Double -> ((wy - v.c1) * v.ws + lh / 2).toFloat() }
        // 지도 조각 (없으면 위 단계 조각을 잘라 늘림)
        for (x in v.x0..v.x1) for (y in v.y0..v.y1) {
            if (x < 0 || y < 0 || x >= v.n || y >= v.n) continue
            val sx = sxOf(x.toDouble() / v.n); val sy = syOf(y.toDouble() / v.n)
            val dst = RectF(sx, sy, sx + ts + 0.5f, sy + ts + 0.5f)
            val t = tile("${v.zt}/$x/$y")
            if (t != null) { c.drawBitmap(t, null, dst, bmpPaint); continue }
            for (d in 1..4) {
                val pt = tile("${v.zt - d}/${x shr d}/${y shr d}") ?: continue
                val s = 256 shr d; val ox = (x - ((x shr d) shl d)) * s; val oy = (y - ((y shr d) shl d)) * s
                c.drawBitmap(pt, Rect(ox, oy, ox + s, oy + s), dst, bmpPaint); break
            }
        }
        // 경로
        val idx = fi[i]
        if (idx >= 0) {
            val tx: Double; val ty: Double
            if (tf[i] > 0 && idx + 1 < px.size) { tx = px[idx] + (px[idx + 1] - px[idx]) * tf[i]; ty = py[idx] + (py[idx + 1] - py[idx]) * tf[i] } else { tx = px[idx]; ty = py[idx] }
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            fun stroke(from: Int, to: Int, color: Int, w: Float) {
                if (to < from) return
                path.reset(); path.moveTo(sxOf(px[from]), syOf(py[from]))
                for (k in from + 1..to) { if (pc[k] != pc[k - 1]) path.moveTo(sxOf(px[k]), syOf(py[k])) else path.lineTo(sxOf(px[k]), syOf(py[k])) }
                if (to == idx) path.lineTo(sxOf(tx), syOf(ty))
                p.color = color; p.strokeWidth = w; c.drawPath(path, p)
            }
            stroke(0, idx, 0xFF3B82F6.toInt(), 5f)
            if (fj[i] in 0..idx) stroke(fj[i], idx, 0xFF7DB4FF.toInt(), 6f)
            // 배지
            for (m in 0 until marks.length()) {
                val o = marks.getJSONObject(m); val a = o.getInt("a"); if (a > i) break
                val u = o.getInt("u"); val label = u == -1 || i < u
                badge(c, sxOf(o.getDouble("x")), syOf(o.getDouble("y")), if (label) o.getString("t") + " " + o.getString("l") else o.getString("t"), label,
                    col(o.getString("bg")), col(o.getString("fg")), o.optInt("b") == 1)
            }
            // 현재 위치 (빨간 점 + 펄스)
            val cxp = sxOf(tx); val cyp = syOf(ty)
            val ph = (i % (fps * 1.4).toInt()) / (fps * 1.4f)
            p.style = Paint.Style.FILL
            p.color = Color.argb(((1 - ph) * 150).toInt(), 255, 90, 95); c.drawCircle(cxp, cyp, 11f + ph * 14f, p)
            p.color = Color.WHITE; c.drawCircle(cxp, cyp, 11f, p)
            p.color = 0xFFFF5A5F.toInt(); c.drawCircle(cxp, cyp, 8f, p)
        } else {
            for (m in 0 until marks.length()) { val o = marks.getJSONObject(m); if (o.getInt("a") > i) break
                badge(c, sxOf(o.getDouble("x")), syOf(o.getDouble("y")), o.getString("t"), false, col(o.getString("bg")), col(o.getString("fg")), o.optInt("b") == 1) }
        }
        overlay(c, i)
        c.restore()
    }

    private fun shadow(on: Boolean) { if (on) p.setShadowLayer(4f, 0f, 1.5f, 0x66000000) else p.clearShadowLayer() }

    /* 그림 미리 그려 두기 (v137): 배지·배너·건수 박스는 모양이 같으면 한 번 그린 그림을 붙이기만 함 (그림자 계산이 매 장면 반복되지 않게) */
    private var sc2 = 1f
    private class Pic(val bmp: Bitmap, val w: Float, val h: Float)
    private val pics = HashMap<String, Pic>()
    private var boxKey = ""; private var boxPic: Pic? = null
    private fun pic(w: Float, h: Float, pad: Float, draw: (Canvas) -> Unit): Pic {
        val bmp = Bitmap.createBitmap(((w + pad * 2) * sc2).toInt().coerceAtLeast(1), ((h + pad * 2) * sc2).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.scale(sc2, sc2); c.translate(pad, pad); draw(c)
        return Pic(bmp, w + pad * 2, h + pad * 2)
    }
    private fun put(c: Canvas, q: Pic, cx: Float, cy: Float) = c.drawBitmap(q.bmp, null, RectF(cx - q.w / 2, cy - q.h / 2, cx + q.w / 2, cy + q.h / 2), bmpPaint)

    private fun badge(c: Canvas, x: Float, y: Float, text: String, label: Boolean, bg: Int, fg: Int, b: Boolean) {
        val k = "$text|$label|$bg|$fg|$b"
        val q = pics.getOrPut(k) {
            tp.textSize = 13f
            val tw = tp.measureText(text)
            val w = if (label) tw + 18f + 4f else maxOf(24f, tw + 10f + 4f); val h = if (label) 27f else 24f
            pic(w, h, 9f) { cc -> badgeDraw(cc, w / 2, h / 2, w, h, text, label, bg, fg, b) }
        }
        put(c, q, x, y)
    }

    private fun badgeDraw(c: Canvas, x: Float, y: Float, w: Float, h: Float, text: String, label: Boolean, bg: Int, fg: Int, b: Boolean) {
        tp.textSize = 13f
        val r = RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
        val rad = if (label) 8f else 7f
        p.style = Paint.Style.FILL; p.color = Color.WHITE; shadow(true); c.drawRoundRect(r, rad, rad, p); shadow(false)
        p.color = bg; c.drawRoundRect(RectF(r.left + 2, r.top + 2, r.right - 2, r.bottom - 2), rad - 2, rad - 2, p)
        tp.color = fg; tp.textAlign = Paint.Align.CENTER
        c.drawText(text, x, y - (tp.ascent() + tp.descent()) / 2, tp)
        if (b) {
            p.color = Color.WHITE; c.drawCircle(r.right, r.top, 7.5f, p)
            p.color = 0xFF2AC1BC.toInt(); c.drawCircle(r.right, r.top, 6.5f, p)
            tp.textSize = 9f; tp.color = Color.WHITE; c.drawText("B", r.right, r.top - (tp.ascent() + tp.descent()) / 2, tp)
        }
    }

    /** 배너 · 건수 박스 · 출처 (배너는 한 번, 건수 박스는 글자가 바뀔 때만 다시 그림) */
    private fun overlay(c: Canvas, i: Int) {
        val dark = Color.argb(217, 17, 17, 17)
        val ban = pics.getOrPut("@banner") {
            val a = sc.optString("banA"); val bt = sc.optString("banB")
            pic(lw - 24f, 41f, 6f) { cc ->
                tp.textSize = 15f; tp.textAlign = Paint.Align.LEFT
                val wa = tp.measureText(a); val wb = tp.measureText(bt)
                val br = RectF(0f, 0f, lw - 24f, 41f)
                p.style = Paint.Style.FILL; p.color = dark; shadow(true); cc.drawRoundRect(br, 14f, 14f, p); shadow(false)
                val sx = (br.width() - wa - wb) / 2; val by = br.centerY() - (tp.ascent() + tp.descent()) / 2
                tp.color = Color.WHITE; cc.drawText(a, sx, by, tp)
                tp.color = 0xFFFFB020.toInt(); cc.drawText(bt, sx + wa, by, tp)
            }
        }
        put(c, ban, lw / 2, 12f + 41f / 2)
        val n = fn.getString(i); val s = fs.getString(i)
        if (boxKey != "$n|$s" || boxPic == null) {
            boxKey = "$n|$s"
            tp.textSize = 30f; val wn = tp.measureText(n); tp.textSize = 13f; val ws = tp.measureText(s)
            val bw = maxOf(120f, maxOf(wn, ws) + 36f)
            boxPic = pic(bw, 62f, 6f) { cc ->
                p.style = Paint.Style.FILL; p.color = dark; shadow(true); cc.drawRoundRect(RectF(0f, 0f, bw, 62f), 14f, 14f, p); shadow(false)
                tp.textAlign = Paint.Align.CENTER
                tp.textSize = 30f; tp.color = Color.WHITE; cc.drawText(n, bw / 2, 35f, tp)
                tp.textSize = 13f; tp.color = 0xFFD1D5DB.toInt(); cc.drawText(s, bw / 2, 53f, tp)
            }
        }
        put(c, boxPic!!, lw / 2, 68f + 31f)
        // 출처
        val at = sc.optString("attr", "국토교통부 V월드")
        tp.textSize = 10.5f; tp.textAlign = Paint.Align.RIGHT
        val aw = tp.measureText(at)
        p.style = Paint.Style.FILL
        p.color = Color.argb(191, 255, 255, 255); c.drawRoundRect(RectF(lw - 6f - aw - 12f, lh - 5f - 17f, lw - 6f, lh - 5f), 6f, 6f, p)
        tp.color = 0xFF374151.toInt(); c.drawText(at, lw - 12f, lh - 5f - 8.5f - (tp.ascent() + tp.descent()) / 2, tp)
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
    /** 압축한 소리 (형식 + 조각들) */
    class Aac(val format: MediaFormat, val samples: List<Pair<ByteArray, MediaCodec.BufferInfo>>)

    /** 소리 → AAC (v138: 큰 덩어리로 넣고, 결과는 기다리지 않고 바로바로 꺼냄 — 예전엔 0.01초씩 수백 번 기다려 37초 걸렸음) */
    fun encodeAac(pcm: ShortArray): Aac {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SR, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val aSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        var aFmt: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var pos = 0; var inDone = false; var outDone = false
        try {
            while (!outDone) {
                if (!inDone) {
                    val ii = enc.dequeueInputBuffer(2_000)
                    if (ii >= 0) {
                        val ib = enc.getInputBuffer(ii)!!
                        ib.clear(); ib.order(ByteOrder.LITTLE_ENDIAN)
                        val cnt = minOf(ib.capacity() / 2, pcm.size - pos)
                        val pts = pos.toLong() * 1_000_000 / SR
                        if (cnt <= 0) { enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { ib.asShortBuffer().put(pcm, pos, cnt); enc.queueInputBuffer(ii, 0, cnt * 2, pts, 0); pos += cnt }
                    }
                }
                while (true) {
                    val oi = enc.dequeueOutputBuffer(info, if (inDone) 5_000 else 0)
                    if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { aFmt = enc.outputFormat; continue }
                    if (oi < 0) continue
                    val ob = enc.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val bytes = ByteArray(info.size); ob.position(info.offset); ob.get(bytes)
                        val bi = MediaCodec.BufferInfo(); bi.set(0, info.size, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                        aSamples.add(bytes to bi)
                    }
                    enc.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outDone = true; break }
                }
            }
        } finally { try { enc.stop() } catch (e: Exception) {}; enc.release() }
        return Aac(aFmt ?: throw IllegalStateException("no audio format"), aSamples)
    }

    /** 녹화 영상(무음) + 압축한 소리 → 새 MP4 (호환 모드에서만 씀) */
    fun mux(video: File, aac: Aac, out: File) {
        val aSamples = aac.samples
        val aFmt: MediaFormat? = aac.format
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
