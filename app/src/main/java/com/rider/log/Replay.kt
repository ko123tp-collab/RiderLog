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
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.Display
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
 * 타임라인 재생 영상 저장 (2026-12-16 v130).
 * 안드로이드 화면 녹화(MediaProjection) → 세로 MP4(H.264) → 소리를 켰으면 효과음·배경음을 합성해 넣음
 * → 갤러리 Movies/RiderLog/RiderLog_날짜.mp4 → 공유 창.
 * GPS·운행 기록은 읽기만 하고, 새로 모으거나 올리지 않는다.
 */
object Replay {
    const val IDLE = 0
    const val ASKING = 1
    const val RECORDING = 2
    const val SAVING = 3

    @Volatile var state = IDLE
    @Volatile var date = ""
    @Volatile var sound = true
    @Volatile var recStart = 0L
    @Volatile var mark = 0L

    /** 화면(MainActivity)에 상태를 알림: {state: start|saving|saved|cancel|fail|denied, msg?, uri?} */
    @Volatile var listener: ((JSONObject) -> Unit)? = null

    fun emit(state: String, msg: String? = null, uri: Uri? = null) {
        val o = JSONObject().put("state", state)
        if (msg != null) o.put("msg", msg)
        if (uri != null) o.put("uri", uri.toString())
        Handler(Looper.getMainLooper()).post { listener?.invoke(o) }
    }

    fun dir(ctx: Context): File = File(ctx.cacheDir, "replay").apply { mkdirs() }

    /** 남은 저장 공간(바이트) — 녹화 임시 파일과 갤러리 양쪽 */
    fun freeBytes(ctx: Context): Long = try {
        minOf(StatFs(ctx.cacheDir.path).availableBytes, StatFs(Environment.getExternalStorageDirectory().path).availableBytes)
    } catch (e: Exception) { Long.MAX_VALUE }

    /** 녹화를 멈춤 (ok=false면 버림). cues: 재생 시작(mark)부터 ms, 효과음 종류 */
    fun stop(ctx: Context, ok: Boolean, cues: String, msg: String? = null) {
        if (state != RECORDING) return
        ctx.startService(Intent(ctx, ReplayRecService::class.java).setAction(ReplayRecService.STOP)
            .putExtra("ok", ok).putExtra("cues", cues).putExtra("msg", msg))
    }

    /** 영상 크기: 가로 1080 기준, 세로는 폰 화면 비율(검은 띠 없이). 인코더가 못 하면 1080×1920 → 720 순으로 */
    fun videoSize(ctx: Context): IntArray {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
        val sw = minOf(dm.widthPixels, dm.heightPixels).toDouble()
        val sh = maxOf(dm.widthPixels, dm.heightPixels).toDouble()
        val even16 = { x: Double -> (Math.round(x / 16.0) * 16).toInt() }
        val cands = listOf(
            intArrayOf(1080, even16(1080 * sh / sw)), intArrayOf(1080, 1920),
            intArrayOf(720, even16(720 * sh / sw)), intArrayOf(720, 1280)
        )
        val caps = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .map { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
        } catch (e: Exception) { emptyList<MediaCodecInfo.VideoCapabilities>() }
        val pick = cands.firstOrNull { c -> caps.any { v -> try { v.areSizeAndRateSupported(c[0], c[1], 30.0) } catch (e: Exception) { false } } }
            ?: intArrayOf(1080, 1920)
        return intArrayOf(pick[0], pick[1], (dm.densityDpi * pick[0] / sw).toInt().coerceAtLeast(120))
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

/** 화면 녹화 전용 포그라운드 서비스 (mediaProjection 타입 — 안드로이드 14부터 없으면 앱이 죽음) */
class ReplayRecService : Service() {
    companion object {
        const val START = "com.rider.log.REPLAY_START"
        const val STOP = "com.rider.log.REPLAY_STOP"
        private const val CHANNEL = "replay_rec"
        private const val NID = 7301
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var tmp: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> start(intent)
            STOP -> finish(intent.getBooleanExtra("ok", false), intent.getStringExtra("cues") ?: "[]", intent.getStringExtra("msg"))
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "타임라인 영상 녹화", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 1, Intent(this, ReplayRecService::class.java).setAction(STOP).putExtra("ok", false).putExtra("msg", "녹화를 멈췄어요"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val openPi = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("타임라인 영상 녹화 중")
            .setContentText("끝나면 갤러리에 저장돼요")
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "중지", stopPi).build())
            .build()
    }

    private fun start(intent: Intent) {
        // 녹화 전에 포그라운드 서비스부터 (안드로이드 14: 순서가 바뀌면 SecurityException)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(NID, notification())
        } catch (e: Exception) { fail("녹화를 시작하지 못했어요"); return }
        try {
            val code = intent.getIntExtra("code", 0)
            @Suppress("DEPRECATION")
            val data: Intent = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java) else intent.getParcelableExtra("data"))
                ?: throw IllegalStateException("no data")
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("no projection")
            projection = mp
            // 사용자가 상태바 칩 등으로 녹화를 끊으면 버림 (권한은 녹화마다 새로 받음, 재사용 안 함)
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (Replay.state == Replay.RECORDING) finish(false, "[]", "녹화가 중단됐어요") }
            }, Handler(Looper.getMainLooper()))
            val sz = Replay.videoSize(this)
            Replay.dir(this).listFiles()?.forEach { it.delete() }
            val f = File(Replay.dir(this), "rec.mp4"); tmp = f
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setVideoSize(sz[0], sz[1])
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(8_000_000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            recorder = r
            display = mp.createVirtualDisplay("RiderLogReplay", sz[0], sz[1], sz[2], DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
            r.start()
            Replay.recStart = SystemClock.elapsedRealtime()
            Replay.mark = Replay.recStart
            Replay.state = Replay.RECORDING
            Replay.emit("start")
        } catch (e: Exception) {
            release()
            fail("녹화를 시작하지 못했어요")
        }
    }

    private fun release() {
        try { display?.release() } catch (e: Exception) {}
        try { recorder?.release() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        display = null; recorder = null; projection = null
    }

    private fun fail(msg: String) {
        Replay.state = Replay.IDLE
        Replay.dir(this).listFiles()?.forEach { it.delete() }
        Replay.emit("fail", msg)
        stopForegroundCompat(); stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() { if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true) }

    private fun finish(okIn: Boolean, cues: String, msg: String?) {
        if (Replay.state != Replay.RECORDING) { if (Replay.state == Replay.IDLE) { stopForegroundCompat(); stopSelf() }; return }
        var ok = okIn
        val stopAt = SystemClock.elapsedRealtime()
        Replay.state = Replay.SAVING
        try { recorder?.stop() } catch (e: Exception) { ok = false } // 프레임이 하나도 없으면 stop()이 실패함
        release()
        val f: File = tmp ?: File(Replay.dir(this), "rec.mp4")
        if (!ok || !f.exists() || f.length() == 0L) {
            Replay.dir(this).listFiles()?.forEach { it.delete() }
            Replay.state = Replay.IDLE
            Replay.emit("cancel", msg ?: if (okIn) "녹화에 실패했어요" else "녹화를 멈췄어요")
            stopForegroundCompat(); stopSelf()
            return
        }
        Replay.emit("saving")
        val ctx = applicationContext
        val sound = Replay.sound
        val offset = (Replay.mark - Replay.recStart).coerceAtLeast(0)
        val dur = stopAt - Replay.recStart
        val name = "RiderLog_" + Replay.date.ifBlank { "video" } + ".mp4"
        Thread {
            try {
                if (Replay.freeBytes(ctx) < f.length() * 2 + 20_000_000) throw java.io.IOException("ENOSPC")
                var out: File = f
                if (sound) {
                    val mixed = File(Replay.dir(ctx), "mix.mp4")
                    try {
                        ReplaySound.mux(f, ReplaySound.track(cues, offset, dur), mixed)
                        out = mixed
                    } catch (e: Exception) { mixed.delete() } // 소리 합성이 안 되면 무음 영상이라도 저장
                }
                val uri = Replay.saveToGallery(ctx, out, name)
                Replay.state = Replay.IDLE
                Replay.emit("saved", null, uri)
            } catch (e: Exception) {
                Replay.state = Replay.IDLE
                val full = (e.message ?: "").contains("ENOSPC") || (e.message ?: "").contains("No space")
                Replay.emit("fail", if (full) "저장 공간이 부족해 영상을 저장하지 못했어요" else "영상을 저장하지 못했어요")
            } finally {
                Replay.dir(ctx).listFiles()?.forEach { it.delete() }
                Handler(Looper.getMainLooper()).post { stopForegroundCompat(); stopSelf() }
            }
        }.start()
    }

    override fun onDestroy() {
        if (Replay.state == Replay.RECORDING) { release(); Replay.state = Replay.IDLE; Replay.dir(this).listFiles()?.forEach { it.delete() }; Replay.emit("cancel", "녹화가 중단됐어요") }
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
