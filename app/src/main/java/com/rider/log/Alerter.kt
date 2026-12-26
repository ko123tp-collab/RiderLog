package com.rider.log

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import java.io.File
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** 음성 안내(한국어 여성 목소리)와 '띠링' 효과음 */
class Alerter(ctx: Context) {

    companion object {
        /** 음성 비서 전체 켜기/끄기 (두 앱 모두 처음에 켜져 있음. 직접 끈 사람은 그대로 꺼짐, 2026-12-26) */
        fun speakOn(ctx: Context): Boolean = ctx.getSharedPreferences("voice_master", Context.MODE_PRIVATE).getBoolean("on", true)
        fun setSpeakOn(ctx: Context, on: Boolean) = ctx.getSharedPreferences("voice_master", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        /** 게임 효과음(퀘스트·레벨·보스 띠링) 켜기/끄기. 음성 안내와 따로 */
        fun gameChimeOn(ctx: Context): Boolean = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("gameChime", true)
        fun setGameChimeOn(ctx: Context, on: Boolean) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("gameChime", on).apply()
    }

    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusReq: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()

    init {
        CloudVoice.prewarm(app)
        tts = TextToSpeech(app) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                t.language = Locale.KOREAN
                t.setAudioAttributes(attrs)
                pickFemaleVoice(t)
                ready = true
                pendingText?.let { localSpeak(it) }
                pendingText = null
            }
        }
    }

    /** 한국어 음성 중 여성 목소리를 우선 선택 (삼성 TTS: SMTf, 구글 TTS: ism 등) */
    private fun pickFemaleVoice(t: TextToSpeech) {
        try {
            val ko = (t.voices ?: return).filter { it.locale.language == "ko" && !it.isNetworkConnectionRequired }
            val female = ko.firstOrNull { v ->
                val n = v.name.lowercase()
                n.contains("female") || n.contains("smtf") || n.contains("-ism") || n.contains("kob") ||
                    (v.features?.any { it.lowercase().contains("female") } == true)
            }
            (female ?: ko.firstOrNull())?.let { t.voice = it }
        } catch (e: Exception) {
        }
    }

    private var player: MediaPlayer? = null
    private var seq = 0

    /** AI 음성(구글 클라우드)이 켜져 있으면 그걸로, 안 되면 폰 기본 음성으로 */
    fun speak(text: String) {
        if (!speakOn(app)) return
        say(Secretary.tts(text))
    }

    /** 단속카메라 경고 전용: 음성 안내 스위치와 상관없이 말함 (카메라 경고 스위치는 부르는 쪽에서 확인) */
    fun speakAlert(text: String) {
        if (BuildConfig.SHARE && CloudVoice.enabled(app) && CloudVoice.cached(app, text) == null) {
            // 배포용: 아직 못 받은 경고는 서버를 기다리지 않고 폰 음성으로 바로 말하고, 다음을 위해 받아 둠
            ++seq
            localSpeak(text)
            Thread { try { CloudVoice.synth(app, text) } catch (e: Exception) {} }.start()
            return
        }
        say(text)
    }

    private fun say(text: String) {
        if (!CloudVoice.enabled(app)) { localSpeak(text); return }
        val my = ++seq
        val hit = CloudVoice.cached(app, text)
        if (hit != null) { playFile(hit); return }
        Thread {
            val f = try { CloudVoice.synth(app, text) } catch (e: Exception) { null }
            main.post { if (my != seq) return@post; if (f != null) playFile(f) else localSpeak(text) }
        }.start()
    }

    /** 설정 화면 미리듣기: 결과를 cb("ok" / "err:...") 로 알려 줌 */
    fun preview(text: String, name: String, rate: Float, cb: (String) -> Unit) {
        val my = ++seq
        Thread {
            val f = try { CloudVoice.synth(app, text, name, rate) } catch (e: Exception) { null }
            main.post {
                if (f != null) { if (my == seq) playFile(f); cb("ok") }
                else cb("err:" + CloudVoice.lastError(app))
            }
        }.start()
    }

    private fun playFile(f: File) {
        try {
            player?.release()
            tts?.stop()
            val mp = MediaPlayer()
            mp.setAudioAttributes(attrs)
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { it.release(); if (player === it) player = null; audio.abandonAudioFocusRequest(focusReq) }
            mp.setOnErrorListener { m, _, _ -> m.release(); if (player === m) player = null; true }
            mp.prepare()
            audio.requestAudioFocus(focusReq)
            mp.start()
            player = mp
        } catch (e: Exception) {
        }
    }

    private fun localSpeak(text: String) {
        if (!ready) {
            pendingText = text
            return
        }
        audio.requestAudioFocus(focusReq)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rl-" + System.currentTimeMillis())
        main.postDelayed({ audio.abandonAudioFocusRequest(focusReq) }, 4500)
    }

    /** '띠링' 두 음 효과음 */
    fun chime() {
        Thread {
            try {
                val sr = 44100
                val notes = listOf(1318.5 to 0.11, 1760.0 to 0.32)
                val total = notes.sumOf { (sr * it.second).toInt() }
                val buf = ShortArray(total)
                var i = 0
                for ((f, dur) in notes) {
                    val n = (sr * dur).toInt()
                    for (k in 0 until n) {
                        val t = k.toDouble() / sr
                        val env = exp(-t * 8.0) * min(1.0, k / (sr * 0.004))
                        val v = sin(2 * PI * f * t) * 0.6 + sin(4 * PI * f * t) * 0.12
                        buf[i++] = (v * env * 0.55 * 32767).toInt().toShort()
                    }
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buf.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                audio.requestAudioFocus(focusReq)
                track.write(buf, 0, buf.size)
                track.play()
                Thread.sleep(700)
                track.release()
                audio.abandonAudioFocusRequest(focusReq)
            } catch (e: Exception) {
            }
        }.start()
    }

    /** 과속 경고음 '삐삐': 띠링과 헷갈리지 않게 짧고 높은 두 번. 음성·음악의 소리 줄이기는 건드리지 않음 */
    fun overBeep() {
        Thread {
            try {
                val sr = 44100
                val on = (sr * 0.12).toInt()
                val gap = (sr * 0.07).toInt()
                val buf = ShortArray(on * 2 + gap)
                for (n in 0 until 2) for (k in 0 until on) {
                    val t = k.toDouble() / sr
                    val env = min(1.0, min(k, on - k) / (sr * 0.004))
                    val v = sin(2 * PI * 2093.0 * t) * 0.75 + sin(2 * PI * 6279.0 * t) * 0.2
                    buf[n * (on + gap) + k] = (v * env * 0.95 * 32767).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buf.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(buf, 0, buf.size)
                track.play()
                Thread.sleep(450)
                track.release()
            } catch (e: Exception) {
            }
        }.start()
    }

    fun shutdown() {
        try { player?.release() } catch (e: Exception) {}
        player = null
        try {
            tts?.shutdown()
        } catch (e: Exception) {
        }
        tts = null
        ready = false
    }
}
