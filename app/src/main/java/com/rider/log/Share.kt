package com.rider.log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 배포용 앱 전용: 지인이 동의하면 그날 배달 기록만 수신함(Cloudflare Worker)으로 보낸다.
 * - 토큰은 앱에 없음. 수신함이 저장소에 대신 저장한다.
 * - 보내는 것: 운행 시간, 배달 이벤트(시각·종류·단가·가게), 시간대별 주행 거리
 * - GPS 경로·좌표: 따로 동의한 경우에만
 * - 절대 안 보내는 것: 고객 주소, 가계부·은행, 게임, 화면 기록 원본
 */
object Share {

    private const val PREFS = "share"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = BuildConfig.SHARE && prefs(ctx).getBoolean("on", false)

    /** 기기마다 무작위 번호 (전화번호·계정과 무관) */
    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("id", null)?.let { return it }
        val b = ByteArray(10)
        SecureRandom().nextBytes(b)
        val id = b.joinToString("") { "%02x".format(it) }
        p.edit().putString("id", id).apply()
        return id
    }

    fun statusJson(ctx: Context): String {
        val p = prefs(ctx)
        return JSONObject()
            .put("on", p.getBoolean("on", false))
            .put("name", p.getString("name", ""))
            .put("gps", p.getBoolean("gps", false))
            .put("last", p.getLong("last", 0L))
            .put("status", p.getString("status", ""))
            .put("ok", p.getBoolean("ok", false))
            .let { if (it.getBoolean("on")) Auth.statusJson(ctx, it) else it }
            .toString()
    }

    fun setConfig(ctx: Context, on: Boolean, name: String, gps: Boolean) {
        val e = prefs(ctx).edit()
            .putBoolean("on", on)
            .putString("name", name.trim().take(20))
            .putBoolean("gps", on && gps)
        // 공유 범위가 바뀌면 다시 보내도록
        e.remove("hashes")
        if (!on) e.putString("status", "꺼짐").putBoolean("ok", false)
        e.apply()
        if (on) deviceId(ctx)
        Report.schedule(ctx)
        if (on) Report.fetchAsync(ctx)
    }

    @Volatile
    private var busy = false

    fun runAsync(ctx: Context, done: ((Boolean, String) -> Unit)? = null) {
        if (!enabled(ctx) || busy) {
            done?.invoke(false, if (busy) "이미 보내는 중" else "공유 꺼짐")
            return
        }
        val app = ctx.applicationContext
        Thread {
            busy = true
            val (ok, msg) = try {
                run(app)
            } catch (e: Exception) {
                Pair(false, "실패: ${e.message ?: "인터넷 확인"}")
            }
            busy = false
            prefs(app).edit().putLong("last", System.currentTimeMillis()).putString("status", msg).putBoolean("ok", ok).apply()
            done?.invoke(ok, msg)
        }.start()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** 최근 3근무일(새벽 6시 기준) 중 바뀐 날만 보낸다. 실패한 날은 다음 기회에 다시 */
    private fun run(ctx: Context): Pair<Boolean, String> {
        Auth.pairIfNeeded(ctx)
        val p = prefs(ctx)
        val gps = p.getBoolean("gps", false)
        val name = p.getString("name", "") ?: ""
        val id = deviceId(ctx)
        val db = Db.get(ctx)
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)
        val cal = Calendar.getInstance()
        cal.timeInMillis = System.currentTimeMillis() - 6 * 3600_000L
        cal.set(Calendar.HOUR_OF_DAY, 6); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_MONTH, -2)
        val hashes = JSONObject(p.getString("hashes", "{}") ?: "{}")
        var sent = 0
        for (k in 0..2) {
            val from = cal.timeInMillis
            val to = from + 24 * 3600_000L
            cal.add(Calendar.DAY_OF_MONTH, 1)
            val o = JSONObject(db.dataJson(from, to))
            if (o.getJSONArray("events").length() == 0 && o.getJSONArray("shifts").length() == 0) continue
            val data = clean(o, gps, if (gps) JSONArray(db.trackJson(from, to)) else null)
            Missions.between(ctx, from, to).let { if (it.length() > 0) data.put("missions", it) }
            // 건수 프로모션 설정(목표 탭). 설정 안 했으면 null — 리포트가 "설정해 주세요"를 안내하고, 했으면 그날 몫·지급일을 계산(2026-12-07)
            data.put("promo", Money.settings(ctx).optJSONObject("goal")?.optJSONObject("promo") ?: JSONObject.NULL)
            val day = dayFmt.format(Date(from))
            val body = JSONObject()
                .put("id", id)
                .put("name", name)
                .put("day", day)
                .put("app", BuildConfig.VERSION_NAME)
                .put("gps", gps)
                .put("data", data)
                .toString().toByteArray()
            val h = sha(data.toString().toByteArray() + name.toByteArray())
            if (hashes.optString(day) == h) continue
            post(ctx, body)
            hashes.put(day, h)
            p.edit().putString("hashes", hashes.toString()).apply()
            sent++
        }
        return Pair(true, if (sent == 0) "보낼 새 기록 없음" else "${sent}일치 보냄")
    }

    private val dropDongRe = Regex("\\(([가-힣0-9]+동)\\)")
    private val dropGuRe = Regex("서울\\s+(\\S+구)\\s")

    private val tagRe = Regex("#(바로|대기\\d+초|조리완료|할증:[가-힣A-Za-z0-9]{1,8}|묶음\\d+|\\d+초)(?=\\s|$)")
    private val notifyRe = Regex("^\\+(\\d+)초$")

    /**
     * 게이지 정확도 요약 (2026-12-09 v113): 배너를 찍어 잰 콜 시작 시각(NOTIFY 메모 +N초)과
     * 그 콜을 열었을 때 카드 남은 초로 구한 시작 시각의 차이 — 하루 평균(절댓값, 초)과 건수만 보냄.
     */
    internal fun gaugeCheck(src: JSONArray): JSONObject {
        val errs = ArrayList<Double>()
        for (i in 0 until src.length()) {
            val e = src.getJSONObject(i)
            if (e.optString("type") != "NOTIFY") continue
            val n = notifyRe.find(e.optString("note", ""))?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val ts = e.optLong("ts")
            for (j in i + 1 until src.length()) {
                val o = src.getJSONObject(j)
                if (o.optLong("ts") - ts > 45_000L || o.optString("type") == "NOTIFY") break
                if (o.optString("type") != "OFFER") continue
                val tags = offerTags(o.optString("note", ""))
                val sec = tags.firstNotNullOfOrNull { t -> if (t.first().isDigit()) t.removeSuffix("초").toLongOrNull() else null }
                if (tags.any { it.startsWith("대기") } && sec != null) {
                    val gaugeStart = ts - n * 1000
                    val cardStart = o.optLong("ts") - (Recognizer.OFFER_WINDOW_MS - sec * 1000)
                    errs.add(kotlin.math.abs(gaugeStart - cardStart) / 1000.0)
                }
                break
            }
        }
        return JSONObject().put("n", errs.size).put("err", if (errs.isEmpty()) JSONObject.NULL else Math.round(errs.average() * 10) / 10.0)
    }

    /** 콜 메모 끝의 배차 연구 표시만 꺼냄 (정해진 모양만 — 다른 글자는 안 보냄) */
    internal fun offerTags(note: String): List<String> = tagRe.findAll(note).map { it.groupValues[1] }.toList()

    /** 배민 콜 화면 메모 → (가게 이름, 도착 구, 도착 동). 전달지가 없으면 null */
    internal fun offerPlace(note: String): Triple<String?, String?, String>? {
        if (!note.contains("전달지")) return null
        val dong = dropDongRe.find(note)?.groupValues?.get(1) ?: return null
        val gu = dropGuRe.find(note)?.groupValues?.get(1)
        val shop = note.substringBefore(" · ", "").trim().ifEmpty { null }
        return Triple(shop, gu, dong)
    }

    /** 보내도 되는 것만 남긴다 */
    private fun clean(o: JSONObject, gps: Boolean, track: JSONArray?): JSONObject {
        val out = JSONObject()
        out.put("shifts", o.getJSONArray("shifts"))
        out.put("km", o.optJSONObject("km") ?: JSONObject())
        val used = HashSet<Long>()
        val evs = JSONArray()
        val src = o.getJSONArray("events")
        for (i in 0 until src.length()) {
            val e = src.getJSONObject(i)
            val n = JSONObject()
            for (key in listOf("id", "shift", "ts", "type", "store", "amount", "src")) if (e.has(key)) n.put(key, e.get(key))
            // 고객 주소·메모는 보내지 않음. 좌표는 GPS 동의한 경우만
            if (gps) { n.put("lat", e.opt("lat")); n.put("lng", e.opt("lng")) }
            // 콜 제안(배민)은 권 내 수락률 판정용으로 도착 '동'·구 이름과 가게 이름만 (번지·건물·호수는 안 보냄, 2026-12-07)
            if (e.optString("type") == "OFFER") offerPlace(e.optString("note", ""))?.let { (shop, gu, dong) ->
                if (shop != null) n.put("shop", shop)
                if (gu != null) n.put("dropGu", gu)
                n.put("drop", dong)
            }
            // 배차 연구 표시(#바로·#대기N초·#조리완료·#할증·#묶음N·#N초)만 — 주소·메모는 안 보냄 (2026-12-08). 흘림 초는 v113부터 안 보냄
            if (e.optString("type") == "OFFER") offerTags(e.optString("note", "")).takeIf { it.isNotEmpty() }?.let { n.put("tags", JSONArray(it)) }
            if (!e.isNull("store")) used.add(e.getLong("store"))
            evs.put(n)
        }
        out.put("events", evs)
        out.put("gauge", gaugeCheck(src))
        // 그날 들른 가게만 (가게 이름·주소는 사업장 정보)
        val stores = JSONArray()
        val all = o.optJSONArray("stores") ?: JSONArray()
        for (i in 0 until all.length()) {
            val s = all.getJSONObject(i)
            if (s.optLong("id", -1) !in used) continue
            val n = JSONObject()
            for (key in s.keys()) {
                if (!gps && (key == "lat" || key == "lng")) continue
                n.put(key, s.get(key))
            }
            stores.put(n)
        }
        out.put("stores", stores)
        if (track != null) out.put("points", track)
        return out
    }

    private fun post(ctx: Context, body: ByteArray) {
        val r = Auth.post(ctx, "/upload", body, 60000)
        if (r.code !in 200..299) throw Exception("수신함 응답 ${r.code} ${r.text.trim()}")
    }
}

/**
 * 인식 개선용 화면 기록 보내기 (배포용, 동의 후 버튼으로만).
 * 폰에 쌓인 화면 기록(날짜별 .jsonl, 전화번호·주소는 이미 가려짐)을 gzip으로 묶어
 * 1.5MB씩 나눠 수신함(/capture)으로 보내고, 다 보낸 파일은 폰에서 지운다.
 * 운행 중이면 오늘 파일은 아직 쓰는 중이라 건너뛴다.
 */
object CaptureUpload {
    private const val PART = 1_500_000

    @Volatile var busy = false

    private fun targets(ctx: Context): List<java.io.File> {
        val today = SimpleDateFormat("yyyyMMdd", Locale.KOREA).format(Date())
        return (ScreenReaderService.captureDir(ctx).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.matches(Regex("\\d{8}\\.jsonl")) && it.length() > 0 }
            .filter { !(TrackingService.running && it.name.startsWith(today)) }
            .sortedBy { it.name }
    }

    fun infoJson(ctx: Context): String {
        val fs = targets(ctx)
        var lines = 0L
        for (f in fs) f.forEachLine { lines++ }
        return JSONObject().put("files", fs.size).put("bytes", fs.sumOf { it.length() }).put("lines", lines)
            .put("busy", busy).put("last", Share.prefs(ctx).getString("capLast", "")).toString()
    }

    fun runAsync(ctx: Context, done: (Boolean, String) -> Unit) {
        if (busy) { done(false, "이미 보내는 중이에요"); return }
        val app = ctx.applicationContext
        Thread {
            busy = true
            var sentFiles = 0
            var err: String? = null
            try {
                val id = Share.deviceId(app)
                val name = Share.prefs(app).getString("name", "") ?: ""
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.KOREA).format(Date())
                for (f in targets(app)) {
                    val bos = java.io.ByteArrayOutputStream()
                    java.util.zip.GZIPOutputStream(bos).use { gz -> f.inputStream().use { it.copyTo(gz) } }
                    val gzb = bos.toByteArray()
                    val parts = maxOf(1, (gzb.size + PART - 1) / PART)
                    for (p in 0 until parts) {
                        val chunk = gzb.copyOfRange(p * PART, minOf(gzb.size, (p + 1) * PART))
                        val body = JSONObject().put("id", id).put("name", name).put("stamp", stamp)
                            .put("file", f.name + ".gz").put("part", p + 1).put("parts", parts)
                            .put("data", android.util.Base64.encodeToString(chunk, android.util.Base64.NO_WRAP))
                            .toString().toByteArray()
                        post(app, body)
                    }
                    f.delete()
                    sentFiles++
                }
            } catch (e: Exception) {
                err = e.message ?: "인터넷 확인"
            }
            busy = false
            val msg = if (err == null) (if (sentFiles == 0) "보낼 화면 기록이 없어요" else "화면 기록 ${sentFiles}일치를 보냈어요. 보낸 기록은 폰에서 지웠어요.")
                else "보내기 실패: $err" + (if (sentFiles > 0) " (${sentFiles}일치는 보냈어요)" else "")
            Share.prefs(app).edit().putString("capLast", SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(Date()) + " · " + msg).apply()
            done(err == null, msg)
        }.start()
    }

    private fun post(ctx: Context, body: ByteArray) {
        val r = Auth.post(ctx, "/capture", body, 90000)
        if (r.code !in 200..299) throw Exception("수신함 응답 ${r.code} ${r.text.trim()}")
    }
}
