package com.rider.log

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 구글 클라우드 TTS(Chirp 3 HD) 음성. 한 번 받은 문장은 폰에 저장해 두고 다시 씀.
 * 키가 없거나 인터넷이 안 되면 null → 폰 기본 음성으로 대체.
 * 개인용은 폰에 넣은 키로 구글에 바로, 배포용은 키 없이 수신함 서버(/tts)를 거친다 (2026-12-26).
 */
object CloudVoice {
    private const val PREFS = "voice"
    const val DEFAULT_VOICE = "ko-KR-Chirp3-HD-Aoede"
    /** 배포용은 목소리·속도를 고정(바꾸는 설정 없음, 2026-12-26 마스터 결정): Leda, 조금 빠르게 */
    private const val SHARE_VOICE = "ko-KR-Chirp3-HD-Leda"
    private const val SHARE_RATE = 1.15f

    /** 자주 나오는 문장: 키를 넣으면 미리 받아 둬서 운행 중 바로 재생 */
    val PREWARM = listOf(
        "전방에 후면 단속 카메라가 있습니다.",
        "전방 30킬로, 후면 단속 카메라입니다.", "전방 50킬로, 후면 단속 카메라입니다.", "전방 60킬로, 후면 단속 카메라입니다.",
        "전방 30킬로, 후면 단속 카메라입니다. 속도를 줄이세요.", "전방 50킬로, 후면 단속 카메라입니다. 속도를 줄이세요.",
        "전방 40킬로, 후면 단속 카메라입니다.",
        "전방 40킬로, 후면 단속 카메라입니다. 속도를 줄이세요.", "전방 60킬로, 후면 단속 카메라입니다. 속도를 줄이세요.",
        "1페이즈 돌파! 보스 체력 3분의 2 남았어요.",
        "2페이즈 돌파! 이제 마지막 페이즈예요.",
        "오늘의 보스를 잡았어요! 지금부터 버는 돈은 저축이에요.",
        "저축 퀘스트까지 완료! 버닝 타임 시작이에요.",
        "약한 날 필수선 달성! 연속 기록을 지켰어요.",
        "스프린트 성공! 경험치 2천을 얻었어요.",
        "퀘스트 완료! 경험치 3천을 얻었어요."
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 배포용(S) 앱에는 키를 두지 않는다 */
    fun key(ctx: Context): String = if (BuildConfig.SHARE) "" else prefs(ctx).getString("key", "") ?: ""
    fun voice(ctx: Context): String = if (BuildConfig.SHARE) SHARE_VOICE else prefs(ctx).getString("name", DEFAULT_VOICE) ?: DEFAULT_VOICE
    fun rate(ctx: Context): Float = if (BuildConfig.SHARE) SHARE_RATE else prefs(ctx).getFloat("rate", 1.05f)
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("on", true) && (if (BuildConfig.SHARE) serverReady(ctx) else key(ctx).isNotBlank())
    /** 배포용: 기록 공유가 켜져 있고 승인된 폰만 서버 음성을 쓸 수 있음 */
    fun serverReady(ctx: Context): Boolean = Share.enabled(ctx) && Auth.approved(ctx)
    fun lastError(ctx: Context): String = prefs(ctx).getString("err", "") ?: ""

    fun state(ctx: Context): String {
        val k = key(ctx)
        return JSONObject()
            .put("hasKey", k.isNotBlank())
            .put("keyHint", if (k.length > 8) k.take(4) + "…" + k.takeLast(4) else "")
            .put("on", prefs(ctx).getBoolean("on", true))
            .put("server", BuildConfig.SHARE).put("ready", BuildConfig.SHARE && serverReady(ctx))
            .put("name", voice(ctx)).put("rate", rate(ctx).toDouble())
            .put("err", lastError(ctx))
            .put("cached", cacheDir(ctx).listFiles()?.size ?: 0)
            .toString()
    }

    fun set(ctx: Context, json: String) {
        val j = JSONObject(json)
        val e = prefs(ctx).edit()
        if (j.has("key")) e.putString("key", j.optString("key").trim())
        if (j.has("on")) e.putBoolean("on", j.optBoolean("on"))
        if (j.has("name")) e.putString("name", j.optString("name"))
        if (j.has("rate")) e.putFloat("rate", j.optDouble("rate", 1.05).toFloat())
        e.apply()
    }

    private fun cacheDir(ctx: Context): File = File(ctx.filesDir, "tts").also { it.mkdirs() }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun cached(ctx: Context, text: String, name: String = voice(ctx), rate: Float = rate(ctx)): File? {
        val f = File(cacheDir(ctx), hash("$name|$rate|$text") + ".mp3")
        return if (f.exists() && f.length() > 0) f else null
    }

    /** 문장 → mp3 파일. 실패하면 null (오류는 lastError 에 남김). 네트워크를 쓰므로 메인 스레드에서 부르지 말 것 */
    fun synth(ctx: Context, text: String, name: String = voice(ctx), rate: Float = rate(ctx)): File? {
        cached(ctx, text, name, rate)?.let { it.setLastModified(System.currentTimeMillis()); return it }
        if (BuildConfig.SHARE) return serverSynth(ctx, text, name, rate)
        val k = key(ctx)
        if (k.isBlank()) return null
        val out = File(cacheDir(ctx), hash("$name|$rate|$text") + ".mp3")
        val withRate = request(ctx, k, text, name, rate, out)
        val ok = if (withRate == 400 && rate != 1.0f) request(ctx, k, text, name, null, out) == 200 else withRate == 200
        if (!ok) return null
        trim(ctx)
        return out
    }

    /** 배포용: 서버에 문장을 보내 mp3 를 받음. 한도를 다 썼거나 서버가 준비 전이면 한동안 묻지 않고 폰 음성을 씀 */
    private fun serverSynth(ctx: Context, text: String, name: String, rate: Float): File? {
        if (!serverReady(ctx) || System.currentTimeMillis() < prefs(ctx).getLong("restUntil", 0L)) return null
        try {
            val body = JSONObject().put("text", text).put("name", name).put("rate", Math.round(rate * 100) / 100.0).toString().toByteArray()
            val r = Auth.tts(ctx, body)
            if (r.code != 200 || r.bytes.isEmpty()) {
                val rest = when (r.code) { 429 -> 60 * 60_000L; 400, 401 -> 0L; else -> 10 * 60_000L }
                prefs(ctx).edit().putString("err", "(${r.code}) 서버 음성을 받지 못함").putLong("restUntil", System.currentTimeMillis() + rest).apply()
                return null
            }
            val out = File(cacheDir(ctx), hash("$name|$rate|$text") + ".mp3")
            out.writeBytes(r.bytes)
            prefs(ctx).edit().putString("err", "").apply()
            trim(ctx)
            return out
        } catch (e: Exception) {
            prefs(ctx).edit().putString("err", "인터넷 연결 실패: ${e.javaClass.simpleName}").apply()
            return null
        }
    }

    private fun request(ctx: Context, key: String, text: String, name: String, rate: Float?, out: File): Int {
        var c: HttpURLConnection? = null
        try {
            c = URL("https://texttospeech.googleapis.com/v1/text:synthesize?key=$key").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 3000
            c.readTimeout = 6000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val audio = JSONObject().put("audioEncoding", "MP3")
            if (rate != null && rate != 1.0f) audio.put("speakingRate", rate.toDouble())
            val body = JSONObject()
                .put("input", JSONObject().put("text", text))
                .put("voice", JSONObject().put("languageCode", "ko-KR").put("name", name))
                .put("audioConfig", audio)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) {
                val msg = try { c.errorStream?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
                val m = try { JSONObject(msg).optJSONObject("error")?.optString("message") ?: "" } catch (e: Exception) { msg.take(120) }
                prefs(ctx).edit().putString("err", "($code) $m".take(200)).apply()
                return code
            }
            val res = JSONObject(c.inputStream.bufferedReader().readText())
            val bytes = Base64.decode(res.optString("audioContent"), Base64.DEFAULT)
            if (bytes.isEmpty()) return -1
            out.writeBytes(bytes)
            prefs(ctx).edit().putString("err", "").apply()
            return 200
        } catch (e: Exception) {
            prefs(ctx).edit().putString("err", "인터넷 연결 실패: ${e.javaClass.simpleName}").apply()
            return -1
        } finally {
            c?.disconnect()
        }
    }

    /** 저장한 음성이 400개를 넘으면 오래 안 쓴 것부터 지움 */
    private fun trim(ctx: Context) {
        val fs = cacheDir(ctx).listFiles() ?: return
        if (fs.size <= 400) return
        fs.sortedBy { it.lastModified() }.take(fs.size - 300).forEach { it.delete() }
    }

    fun clearCache(ctx: Context) {
        cacheDir(ctx).listFiles()?.forEach { it.delete() }
    }

    fun prewarm(ctx: Context) {
        if (!enabled(ctx)) return
        Thread {
            // 배포용은 카메라 경고만 미리 받음(보스·퀘스트 문장은 배포용과 다르거나 드물어서 그때 받음)
            for (t in if (BuildConfig.SHARE) PREWARM.filter { "카메라" in it } else PREWARM) {
                if (cached(ctx, t) == null && synth(ctx, t) == null) break
            }
        }.start()
    }
}
