package com.rider.log

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * 배포용: 기기 키(Android Keystore, 밖으로 꺼낼 수 없음)로 보안 수신함(Worker v2)에 서명해서 보낸다.
 * - 앱을 열면 키가 없을 때 만들고, 승인 전이면 등록 요청(/pair)을 자동으로 보낸다. 지인은 할 일이 없다.
 * - 승인 전에는 지금처럼 서명 없이 보내고(전환 기간), 승인되면 자동으로 서명 방식으로 바뀐다.
 * - 서명 형식은 worker/inbox.js의 canonical()과 같아야 한다.
 */
object Auth {
    const val HOST = "riderlog-inbox.ko123tp.workers.dev"
    const val ORIGIN = "https://$HOST"
    private const val ALIAS = "riderlog-share-key"
    private const val PREFS = "auth"
    private const val PAIR_EVERY = 60 * 60_000L // 승인 전 등록 요청은 1시간에 한 번까지

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    /** 키가 없으면 만든다(폰 교체·백업 복원 등으로 사라졌으면 새로 만들고 다시 승인 대기). */
    @Synchronized
    private fun pubB64(ctx: Context): String? = try {
        val k = ks()
        if (!k.containsAlias(ALIAS)) {
            val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            g.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
            g.generateKeyPair()
            prefs(ctx).edit().putString("state", "none").putLong("pairAt", 0L).apply()
        }
        Base64.encodeToString(k.getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    } catch (e: Exception) { null }

    private fun kid(pub: String) = hex(sha(Base64.decode(pub, Base64.NO_WRAP))).take(16)

    fun approved(ctx: Context) = prefs(ctx).getString("state", "none") == "approved"

    /** 설정 화면용: 확인 코드와 상태 */
    fun statusJson(ctx: Context, o: JSONObject): JSONObject {
        val pub = pubB64(ctx) ?: return o.put("keyState", "unsupported")
        val k = kid(pub)
        return o.put("keyState", prefs(ctx).getString("state", "none")).put("keyCode", (k.take(4) + "-" + k.substring(4, 8)).uppercase())
    }

    class Res(val code: Int, val text: String, val bytes: ByteArray)

    /** 서명해서 보낸다. 상태를 바꾸는 요청(POST)은 서버가 시각 순서를 검사하므로 한 번에 하나씩. */
    @Synchronized
    fun signed(ctx: Context, method: String, path: String, body: ByteArray = ByteArray(0), pubOverride: String? = null, timeout: Int = 60000): Res {
        val pub = pubOverride ?: pubB64(ctx) ?: throw Exception("이 폰은 기기 키를 만들 수 없어요")
        val id = Share.deviceId(ctx)
        val kid = kid(pub)
        var r = send(ctx, method, path, body, id, kid, timeout)
        if (r.code == 401 && r.text.contains("stale")) r = send(ctx, method, path, body, id, kid, timeout) // 시계 보정 후 한 번 더
        return r
    }

    private fun send(ctx: Context, method: String, path: String, body: ByteArray, id: String, kid: String, timeout: Int, connect: Int = 15000): Res {
        val ts = System.currentTimeMillis() + prefs(ctx).getLong("offset", 0L)
        val nonce = Base64.encodeToString(ByteArray(18).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val msg = listOf("RL1", method, path, HOST, id, kid, ts.toString(), nonce, hex(sha(body))).joinToString("\n")
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(ks().getKey(ALIAS, null) as PrivateKey)
        s.update(msg.toByteArray())
        val sig = Base64.encodeToString(s.sign(), Base64.NO_WRAP)
        return http(ctx, method, ORIGIN + path, body, timeout, mapOf("x-rl-id" to id, "x-rl-kid" to kid, "x-rl-ts" to ts.toString(), "x-rl-nonce" to nonce, "x-rl-sig" to sig), connect)
    }

    fun http(ctx: Context, method: String, url: String, body: ByteArray, timeout: Int, headers: Map<String, String> = emptyMap(), connect: Int = 15000): Res {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = connect; readTimeout = timeout; useCaches = false
            setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (method == "POST") doOutput = true
        }
        if (method == "POST") c.outputStream.use { it.write(body) }
        val code = c.responseCode
        c.getHeaderField("x-rl-time")?.toLongOrNull()?.let { prefs(ctx).edit().putLong("offset", it - System.currentTimeMillis()).apply() }
        val bytes = try { (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0) } catch (e: Exception) { ByteArray(0) }
        c.disconnect()
        return Res(code, String(bytes).take(200), bytes)
    }

    /**
     * AI 음성 전용: 업로드가 오래 걸리는 중에도 기다리지 않도록 잠금 없이 보낸다.
     * (/tts 는 서버가 시각 순서를 검사하지 않아 순서가 섞여도 된다. 키가 없으면 새로 만들지 않고 실패)
     */
    fun tts(ctx: Context, body: ByteArray): Res {
        val cert = ks().getCertificate(ALIAS) ?: throw Exception("기기 키 없음")
        val id = Share.deviceId(ctx)
        val kid = kid(Base64.encodeToString(cert.publicKey.encoded, Base64.NO_WRAP))
        var r = send(ctx, "POST", "/tts", body, id, kid, 6000, 3000)
        if (r.code == 401 && r.text.contains("stale")) r = send(ctx, "POST", "/tts", body, id, kid, 6000, 3000)
        return r
    }

    /** 승인 전이면 등록 요청(1시간에 한 번까지). 승인됐으면 상태만 기록. */
    fun pairIfNeeded(ctx: Context) {
        if (!Share.enabled(ctx) || approved(ctx)) return
        val p = prefs(ctx)
        if (System.currentTimeMillis() - p.getLong("pairAt", 0L) < PAIR_EVERY) return
        val pub = pubB64(ctx) ?: return
        val body = JSONObject().put("id", Share.deviceId(ctx)).put("name", Share.prefs(ctx).getString("name", "")).put("app", BuildConfig.VERSION_NAME).put("pub", pub).toString().toByteArray()
        try {
            val r = signed(ctx, "POST", "/pair", body, pubOverride = pub)
            p.edit().putLong("pairAt", System.currentTimeMillis()).apply()
            if (r.code == 200) p.edit().putString("state", "approved").apply()
            else if (r.code == 202) p.edit().putString("state", "pending").apply()
        } catch (e: Exception) {}
    }

    fun pairAsync(ctx: Context) { val app = ctx.applicationContext; Thread { pairIfNeeded(app) }.start() }

    /**
     * 업로드·화면 기록 보내기. 승인됐으면 서명, 아니면 지금처럼 서명 없이.
     * 서버 답으로 상태가 어긋난 걸 알면 고치고 한 번만 다른 방식으로 다시 보낸다.
     */
    fun post(ctx: Context, path: String, body: ByteArray, timeout: Int): Res {
        val p = prefs(ctx)
        var r = if (approved(ctx)) signed(ctx, "POST", path, body, timeout = timeout) else http(ctx, "POST", ORIGIN + path, body, timeout)
        if (approved(ctx) && r.code == 403 && r.text.contains("not approved")) {
            p.edit().putString("state", "pending").putLong("pairAt", 0L).apply() // 폐기·재설치 등: 다시 등록 요청
            r = http(ctx, "POST", ORIGIN + path, body, timeout)
        } else if (!approved(ctx) && r.code == 401 && r.text.contains("signature required")) {
            p.edit().putString("state", "approved").apply() // 마스터가 승인함
            r = signed(ctx, "POST", path, body, timeout = timeout)
        }
        return r
    }
}
