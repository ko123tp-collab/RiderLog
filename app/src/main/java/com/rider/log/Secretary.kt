package com.rider.log

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlin.random.Random

/**
 * 운행 비서: 상황에 맞춰 말을 걸어 준다.
 * - 대사는 assets/lines.json(기본) + 매일 받는 맞춤 대사(lines/날짜.json)에서 무작위로 고르고,
 *   최근 3일 안에 쓴 문장은 다시 안 쓴다.
 * - 응원·위로 같은 '수다'는 멈춰 있을 때(속도 5km/h 미만 8초 이상)만 말한다. 카메라 경고는 여기 안 거침.
 * - 말할 내용은 줄 세워 두었다가, 말하는 순간의 최신 숫자로 문장을 만든다.
 */
object Secretary {
    private const val PREFS = "sec"
    private const val RECENT_MS = 3 * 24 * 3600_000L
    private const val DAILY_FILE = "lines_daily.json"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 0 끄기, 1 조용히, 2 보통, 3 수다쟁이 */
    fun level(ctx: Context): Int = prefs(ctx).getInt("level", 2)
    fun setLevel(ctx: Context, v: Int) = prefs(ctx).edit().putInt("level", v.coerceIn(0, 3)).apply()

    private fun gapMs(ctx: Context) = when (level(ctx)) { 1 -> 20 * 60_000L; 3 -> 4 * 60_000L; else -> 8 * 60_000L }

    // ---------------- 대사 ----------------

    @Volatile
    private var base: JSONObject? = null

    private fun baseLines(ctx: Context): JSONObject {
        base?.let { return it }
        val j = try { JSONObject(ctx.assets.open("lines.json").bufferedReader().readText()) } catch (e: Exception) { JSONObject() }
        base = j
        return j
    }

    private fun dailyLines(ctx: Context): JSONObject? {
        return try {
            val f = File(ctx.filesDir, DAILY_FILE)
            if (!f.exists()) return null
            val j = JSONObject(f.readText())
            if (j.optString("date") != Money.dayKey(System.currentTimeMillis())) null else j.optJSONObject("lines")
        } catch (e: Exception) {
            null
        }
    }

    fun dailyCount(ctx: Context): Int {
        val d = dailyLines(ctx) ?: return 0
        var n = 0
        for (k in d.keys()) n += d.optJSONArray(k)?.length() ?: 0
        return n
    }

    private fun arr(a: JSONArray?): List<String> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    private val JOSA = Regex("^(이었어요|였어요|이에요|예요|으로|로|은|는|이|가|을|를|과|와)(?![가-힣])")

    /** 앞말 받침에 맞춰 조사를 고침 ('8만 원예요' → '8만 원이에요'). 한글·숫자가 아니면 그대로 */
    private fun josa(word: String, p: String): String {
        val c = word.trimEnd().lastOrNull() ?: return p
        val (has, rieul) = when {
            c in '가'..'힣' -> { val j = (c - '가') % 28; Pair(j != 0, j == 8) }
            c.isDigit() -> Pair(c in "013678", c in "178")
            else -> return p
        }
        return when (p) {
            "이에요", "예요" -> if (has) "이에요" else "예요"
            "이었어요", "였어요" -> if (has) "이었어요" else "였어요"
            "으로", "로" -> if (has && !rieul) "으로" else "로"
            "은", "는" -> if (has) "은" else "는"
            "이", "가" -> if (has) "이" else "가"
            "을", "를" -> if (has) "을" else "를"
            "과", "와" -> if (has) "과" else "와"
            else -> p
        }
    }

    internal fun fill(t: String, vars: Map<String, String>): String? {
        // {hours}는 이제 "여섯 시간 이십 분"처럼 단위까지 들어가므로 예전 대사의 "{hours}시간"은 하나로
        var s = t.replace("{hours}시간", "{hours}")
        for ((k, v) in vars) {
            val tag = "{$k}"
            var i = s.indexOf(tag)
            while (i >= 0) {
                val rest = s.substring(i + tag.length)
                val m = JOSA.find(rest)
                s = s.substring(0, i) + v + (if (m != null) josa(v, m.value) + rest.substring(m.value.length) else rest)
                i = s.indexOf(tag, i + v.length)
            }
        }
        return if (Regex("\\{[a-z]+\\}").containsMatchIn(s)) null else s
    }

    // ---------------- 말하기 좋은 숫자 (12/5) ----------------
    private val NATIVE = arrayOf("", "한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉")
    private val SINO = arrayOf("", "일", "이", "삼", "사", "오", "육", "칠", "팔", "구")

    /** 고유어 수 (단위 앞): 6 → "여섯", 11 → "열한", 20 → "스무", 23 → "스물세" */
    fun native(n: Int): String {
        if (n <= 0 || n >= 100) return "$n"
        val tens = arrayOf("", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔")[n / 10]
        if (n == 20) return "스무"
        return tens + NATIVE[n % 10]
    }

    /** 한자어 수: 20 → "이십", 15 → "십오" */
    fun sino(n: Int): String {
        if (n <= 0 || n >= 100) return "$n"
        val t = n / 10
        return (if (t == 0) "" else if (t == 1) "십" else SINO[t] + "십") + SINO[n % 10]
    }

    /** 걸린 시간: "여섯 시간 이십 분", "한 시간", "십오 분" */
    fun dur(ms: Long): String {
        val m = Math.max(0L, ms / 60_000L)
        val h = (m / 60).toInt(); val mm = (m % 60).toInt()
        return when {
            h == 0 -> if (mm == 0) "일 분" else "${sino(mm)} 분"
            mm == 0 -> "${native(h)} 시간"
            else -> "${native(h)} 시간 ${sino(mm)} 분"
        }
    }

    /** 시각: 23 → "열한 시" (밤·새벽은 붙이지 않음) */
    fun hourName(h24: Int): String { val h = h24 % 12; return "${native(if (h == 0) 12 else h)} 시" }

    /** 소리로 읽기 직전: 1만 원대는 "만 8천 원"(일만으로 읽지 않게), "1천 원" → "천 원" */
    fun tts(s: String): String = s.replace(Regex("(?<![0-9])1(만|천)"), "$1")

    /** 상황(sit)에 맞는 대사 하나. 맞춤 대사가 있으면 반반 섞고, 최근 3일 안에 쓴 건 피함 */
    @Synchronized
    fun line(ctx: Context, sit: String, vars: Map<String, String>): String? {
        val p = prefs(ctx)
        val used = try { JSONObject(p.getString("used", "{}")) } catch (e: Exception) { JSONObject() }
        val now = System.currentTimeMillis()
        val daily = arr(dailyLines(ctx)?.optJSONArray(sit))
        val basic = arr(baseLines(ctx).optJSONArray(sit))
        fun usable(list: List<String>) = list.mapNotNull { t -> fill(t, vars)?.let { Pair(t, it) } }
        val d = usable(daily)
        val b = usable(basic)
        if (d.isEmpty() && b.isEmpty()) return null
        fun fresh(l: List<Pair<String, String>>) = l.filter { now - used.optLong(it.first.hashCode().toString(), 0L) > RECENT_MS }
        var pool = if (d.isNotEmpty() && (b.isEmpty() || Random.nextBoolean())) fresh(d) else fresh(b)
        if (pool.isEmpty()) pool = fresh(d + b)
        if (pool.isEmpty()) pool = (d + b).sortedBy { used.optLong(it.first.hashCode().toString(), 0L) }.take(3)
        val pick = pool[Random.nextInt(pool.size)]
        used.put(pick.first.hashCode().toString(), now)
        // 오래된 기록 정리
        val old = ArrayList<String>()
        for (k in used.keys()) if (now - used.optLong(k) > RECENT_MS * 2) old.add(k)
        for (k in old) used.remove(k)
        p.edit().putString("used", used.toString()).apply()
        return pick.second
    }

    fun lineOr(ctx: Context, sit: String, vars: Map<String, String>, def: String): String =
        try { if (level(ctx) > 0) line(ctx, sit, vars) ?: def else def } catch (e: Exception) { def }

    // ---------------- 숫자 ----------------

    /** 말하기 좋은 금액: 118,310 → "11만 8천 원" */
    fun kw(n: Long): String {
        if (n <= 0) return "0원"
        val man = n / 10000
        val cheon = (n % 10000) / 1000
        return when {
            man == 0L -> if (cheon > 0) "${cheon}천 원" else "${n}원"
            cheon == 0L -> "${man}만 원"
            else -> "${man}만 ${cheon}천 원"
        }
    }

    private fun mins(m: Long): String = dur(m * 60_000L)

    /** 오늘 숫자들 (대사에 끼워 넣을 값) */
    fun vars(ctx: Context): HashMap<String, String> {
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        val gross = Money.dayGross(ctx, day)
        val v = HashMap<String, String>()
        // 시간 목표·금액 가리기(2026-12-26): 값을 안 넣으면 그 값이 든 대사는 저절로 안 골라진다
        val hide = TimeGoal.hidden(ctx)
        val time = TimeGoal.isMode(ctx)
        if (hide) return v
        v["gross"] = kw(gross)
        v["count"] = "${count(ctx, now)}"
        val hoursMs = Money.workMs(ctx, day)
        if (!time) v["hours"] = dur(hoursMs)
        val pace = if (hoursMs > 15 * 60_000L && gross > 0) gross * 3600_000.0 / hoursMs else 0.0
        if (pace > 0) v["pace"] = kw(Math.round(pace / 100) * 100)
        if (time) return v
        val nextM = (gross / 20000 + 1) * 20000
        v["next"] = kw(nextM)
        val bj = try { JSONObject(Money.prefsBoss(ctx) ?: "{}") } catch (e: Exception) { JSONObject() }
        Money.countGoal(bj, day)?.let { ct ->
            // 건수 모드: 건수 변수만 (금액 보스 변수 {left}{boss} 는 넣지 않음 → 그 대사는 안 고름)
            val n = Money.deliverCount(ctx, day)
            v["ccount"] = "$n"; v["ctarget"] = "$ct"
            if (n < ct) {
                v["cleft"] = "${ct - n}"
                if (hoursMs > 30 * 60_000L && n > 0) v["ceta"] = mins(Math.round((ct - n) / (n * 3600_000.0 / hoursMs) * 60))
            }
            return v
        }
        if (bj.optString("day") == day && bj.optInt("bossG") > 0) {
            val weak = bj.optBoolean("weak")
            val boss = (if (weak) bj.optInt("essG") else bj.optInt("bossG")).toLong()
            val goal = maxOf(boss, (if (weak) bj.optInt("essG") else bj.optInt("goalG")).toLong())
            v["boss"] = kw(boss)
            if (gross < boss) {
                v["left"] = kw(boss - gross)
                if (pace > 0) v["eta"] = mins(Math.round((boss - gross) / pace * 60))
            }
            if (gross < goal) v["goalleft"] = kw(goal - gross)
            if (gross >= goal) v["extra"] = kw(gross - goal)
        }
        return v
    }

    private fun count(ctx: Context, now: Long): Long {
        val from = Game.dayStart(now)
        Db.get(ctx).readableDatabase.rawQuery("SELECT COUNT(*) FROM events WHERE type='DELIVER' AND ts>=? AND ts<?", arrayOf(from.toString(), (from + 86400_000L).toString())).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0
        }
    }

    // ---------------- 줄 세우기 · 말하기 ----------------

    private class Item(val sit: String, val prio: Int, val ts: Long, val extra: Map<String, String>, val raw: String? = null)

    private val queue = ArrayList<Item>()
    private var stopSince = 0L
    private var lastLoc: Location? = null
    private var lastTalk = 0L

    @Synchronized
    private fun enqueue(sit: String, prio: Int, extra: Map<String, String> = emptyMap()) {
        queue.removeAll { it.sit == sit || (it.sit.startsWith("milestone") && sit.startsWith("milestone")) }
        queue.add(Item(sit, prio, System.currentTimeMillis(), extra))
    }

    /** 다른 곳(모험 기록)에서 상황 대사를 줄에 넣음. 비서가 꺼져 있으면 무시 */
    fun say(ctx: Context, sit: String, prio: Int, extra: Map<String, String>) {
        if (BuildConfig.SHARE || level(ctx) == 0) return // 배포용(S): 운행 비서 대사 없음 (퀘스트·보스 알림은 enqueueRaw 로 그대로)
        enqueue(sit, prio, extra)
    }

    /** 퀘스트·보스 같은 이미 만들어진 문장을 줄에 넣음 (멈췄을 때 말함) */
    @Synchronized
    fun enqueueRaw(text: String, prio: Int = 4) {
        queue.add(Item("raw", prio, System.currentTimeMillis(), emptyMap(), text))
    }

    @Synchronized
    fun clear() {
        queue.clear(); stopSince = 0L; lastLoc = null
    }

    /** 위치가 바뀔 때마다 호출. 멈춰 있으면 줄에서 하나 꺼내 말함 */
    fun tick(ctx: Context, loc: Location, speak: (String) -> Unit) {
        if (level(ctx) == 0) return
        val now = System.currentTimeMillis()
        val prev = lastLoc
        lastLoc = loc
        val speed = when {
            loc.hasSpeed() -> loc.speed
            prev != null && loc.time > prev.time -> loc.distanceTo(prev) / ((loc.time - prev.time) / 1000f)
            else -> 0f
        }
        if (speed < 1.4f) { if (stopSince == 0L) stopSince = now } else { stopSince = 0L; return }
        if (now - stopSince < 8_000L) return
        val item: Item
        synchronized(this) {
            queue.removeAll { now - it.ts > (if (it.prio >= 3) 30 else 12) * 60_000L }
            if (queue.isEmpty()) return
            val top = queue.sortedWith(compareByDescending<Item> { it.prio }.thenBy { it.ts }).first()
            val gap = if (top.prio >= 3) 60_000L else gapMs(ctx)
            if (now - lastTalk < gap) return
            queue.remove(top)
            item = top
        }
        lastTalk = now
        Thread {
            val text = try {
                item.raw ?: line(ctx, item.sit, vars(ctx) + item.extra)
            } catch (e: Exception) { null }
            if (text != null) speak(text)
        }.start()
    }

    // ---------------- 상황 감지 (20초마다) ----------------

    private fun said(ctx: Context, key: String): Boolean {
        val day = Money.dayKey(System.currentTimeMillis())
        val p = prefs(ctx)
        val s = p.getStringSet("said_$day", emptySet()) ?: emptySet()
        if (key in s) return true
        val n = HashSet(s); n.add(key)
        val e = p.edit().putStringSet("said_$day", n)
        for (k in p.all.keys) if (k.startsWith("said_") && k != "said_$day") e.remove(k)
        e.apply()
        return false
    }

    private class Ev(val id: Long, val ts: Long, val type: String, val store: Long?, val amount: Int?, val name: String? = null, val note: String? = null)

    fun poll(ctx: Context) {
        val lv = level(ctx)
        if (BuildConfig.SHARE || lv == 0) return
        val now = System.currentTimeMillis()
        val from = Game.dayStart(now)
        val db = Db.get(ctx).readableDatabase
        val evs = ArrayList<Ev>()
        db.rawQuery("SELECT e.id, e.ts, e.type, e.store_id, e.amount, s.name, e.note FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<=? ORDER BY e.ts", arrayOf(from.toString(), now.toString())).use { c ->
            while (c.moveToNext()) evs.add(Ev(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getLong(3), if (c.isNull(4)) null else c.getInt(4), c.getString(5), c.getString(6)))
        }
        val day = Money.dayKey(now)
        val gross = Money.dayGross(ctx, day)
        val hoursMs = Money.workMs(ctx, day)
        val v = vars(ctx)

        // 수입: 2만 원 단위 (보스가 있는 날은 '탑 층'이 대신 말함 → 휴무일에만)
        val m = gross / 20000
        if (m >= 1 && Adventure.tower(ctx).boss <= 0L && !said(ctx, "m$m")) {
            val pace = if (hoursMs > 30 * 60_000L) gross * 3600_000.0 / hoursMs else 0.0
            val left = v["left"]
            val leftN = if (left != null) bossLeft(ctx, gross) else -1L
            // 비대칭 안내: 시급 2만 원 넘을 때만 금액을 말함(느린 날의 milestone·milestone_slow는 조용히)
            val sit = when {
                leftN in 1..20000 -> if (!said(ctx, "near")) "near_boss" else if (pace > 20000) "milestone" else null
                pace > 20000 -> "milestone_fast"
                else -> null
            }
            if (sit != null) enqueue(sit, 3)
        }

        // 조리 대기: 마지막 가게 도착 뒤 픽업이 아직 없으면
        val lastArrive = evs.lastOrNull { it.type == "ARRIVE" }
        if (lastArrive != null && evs.none { it.type == "PICKUP" && it.ts >= lastArrive.ts }) {
            val w = (now - lastArrive.ts) / 60_000L
            val extra = HashMap<String, String>()
            extra["wait"] = "$w"
            lastArrive.store?.let { sid ->
                storeName(ctx, sid)?.let { extra["store"] = it }
                avgWait(ctx, sid)?.let { extra["avgwait"] = "$it" }
            }
            val step = when { w >= 15 -> 15; w >= 10 -> 10; w >= 5 -> 5; else -> 0 }
            if (step > 0 && !said(ctx, "w${lastArrive.id}_$step") && (lv >= 2 || step == 15)) enqueue("wait$step", 2, extra)
        }

        // 빈 시간: 마지막 배달 완료 뒤 아무 일도 없으면
        val lastDeliver = evs.lastOrNull { it.type == "DELIVER" }
        if (lastDeliver != null && evs.none { it.ts > lastDeliver.ts && it.type in setOf("OFFER", "ACCEPT", "ARRIVE", "PICKUP", "READY") } && !holding(evs, lastDeliver.ts, now)) {
            val idle = (now - lastDeliver.ts) / 60_000L
            val step = if (idle >= 30) 30 else if (idle >= 15) 15 else 0
            if (step > 0 && !said(ctx, "i${lastDeliver.id}_$step") && (lv >= 2 || step == 30)) enqueue("idle$step", 1, mapOf("wait" to "$idle"))
        }

        // 오래 달림 (3시간부터 1시간마다)
        val h = (hoursMs / 3600_000L).toInt()
        if (h >= 3 && !said(ctx, "h$h")) enqueue("long_drive", 2, if (TimeGoal.isMode(ctx)) emptyMap() else mapOf("hours" to dur(h * 3600_000L))) // 시간 목표면 몇 시간째인지는 말하지 않음

        // 새벽, 피크
        val cal = Calendar.getInstance()
        val hm = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (hm in 60..300 && hoursMs > 2 * 3600_000L && !said(ctx, "late")) enqueue("late", 2)
        if (hm in (17 * 60 + 50)..(18 * 60 + 20) && !said(ctx, "peakD")) enqueue("peak_dinner", 2)
        if (hm in (11 * 60 + 20)..(11 * 60 + 50) && !said(ctx, "peakL")) enqueue("peak_lunch", 2)

        if (lv >= 2) {
            // 새 가게 (오늘 처음 도착한 가게가 역대 처음이면)
            if (lastArrive?.store != null && firstVisit(ctx, lastArrive.store, lastArrive.ts) && !said(ctx, "s${lastArrive.store}")) {
                storeName(ctx, lastArrive.store)?.let { enqueue("new_store", 1, mapOf("store" to it)) }
            }
            // 고단가 콜 대사는 없앰 (12/5 마스터 결정: 금액만 보고 '좋은 콜'이라 판정하지 않음)
        }
    }

    private fun bossLeft(ctx: Context, gross: Long): Long {
        val bj = try { JSONObject(Money.prefsBoss(ctx) ?: "{}") } catch (e: Exception) { return -1 }
        val boss = (if (bj.optBoolean("weak")) bj.optInt("essG") else bj.optInt("bossG")).toLong()
        return if (boss > 0) boss - gross else -1
    }

    /** 완료 뒤에도 배달이나 미리 수락한 콜을 들고 있는지 (2026-12-23) */
    private fun holding(evs: List<Ev>, ts: Long, now: Long): Boolean =
        Hand.holding(evs.map { Hand.E(it.ts, it.type, it.name, it.note) }, ts, now)

    private fun storeName(ctx: Context, id: Long): String? {
        Db.get(ctx).readableDatabase.rawQuery("SELECT name FROM stores WHERE id=?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun firstVisit(ctx: Context, id: Long, ts: Long): Boolean {
        Db.get(ctx).readableDatabase.rawQuery("SELECT COUNT(*) FROM events WHERE type='ARRIVE' AND store_id=? AND ts<?", arrayOf(id.toString(), (ts - 60_000L).toString())).use { c ->
            return c.moveToFirst() && c.getLong(0) == 0L
        }
    }

    /** 이 가게 평균 조리 대기(분). 기록 2번 이상일 때만 */
    private fun avgWait(ctx: Context, id: Long): Long? {
        val arr = ArrayList<Long>()
        var lastA = 0L
        Db.get(ctx).readableDatabase.rawQuery("SELECT ts, type FROM events WHERE store_id=? AND type IN ('ARRIVE','PICKUP') ORDER BY ts DESC LIMIT 60", arrayOf(id.toString())).use { c ->
            val rows = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) rows.add(Pair(c.getLong(0), c.getString(1)))
            rows.reverse()
            for ((t, ty) in rows) {
                if (ty == "ARRIVE") lastA = t
                else if (lastA > 0 && t - lastA in 0..40 * 60_000L) { arr.add(t - lastA); lastA = 0 }
            }
        }
        if (arr.size < 2) return null
        return Math.round(arr.average() / 60_000.0).coerceAtLeast(1)
    }

    // ---------------- 시작 · 끝 · 지금 상황 ----------------

    fun markPause(ctx: Context) = prefs(ctx).edit().putLong("pauseAt", System.currentTimeMillis()).apply()

    private val PAUSE_LINES = listOf(
        "잠깐 쉬어 가요, 마스터. 다시 시작하시면 이어서 기록할게요.",
        "일시 정지했어요. 푹 쉬고 오세요, 기다릴게요.",
        "쉬는 시간이에요! 따뜻한 거 하나 드시고 오세요.",
        "잠깐 멈춤! 준비되시면 다시 달려요, 마스터.",
        "일시 정지 완료. 숨 돌리고 다시 만나요."
    )
    private val RESUME_LINES = listOf(
        "다시 출발이네요, 마스터! 이어서 같이 달려요.",
        "돌아오셨네요! 지금까지 {gross}, 이어서 가 봐요.",
        "재시작! 보스까지 {left} 남았어요.",
        "다시 달려 볼까요? 지금 {gross}예요.",
        "쉬고 오셨어요? 다시 힘내 봐요, 마스터!"
    )

    /** 운행 시작: 바로 말할 첫인사를 돌려줌 (없으면 null) */
    fun onStart(ctx: Context): String? {
        clear()
        try { fetchDaily(ctx) } catch (e: Exception) {}
        if (BuildConfig.SHARE || level(ctx) == 0) return null
        val p = prefs(ctx)
        val pausedAt = p.getLong("pauseAt", 0L)
        p.edit().remove("pauseAt").apply()
        if (System.currentTimeMillis() - pausedAt < 3 * 3600_000L) {
            // 일시 정지에서 돌아옴
            val v = vars(ctx)
            return RESUME_LINES.shuffled().mapNotNull { fill(it, v) }.firstOrNull()
        }
        val v = vars(ctx)
        return line(ctx, if (isOffDay(ctx)) "start_off" else "start", v)
            ?: line(ctx, "start", v)
            ?: "마스터, 운행 시작할게요. 오늘도 안전하게 다녀와요."
    }

    /** 화면이 오늘 날짜로 보스 0원을 넘겼으면 휴무일 */
    private fun isOffDay(ctx: Context): Boolean {
        val bj = try { JSONObject(Money.prefsBoss(ctx) ?: "{}") } catch (e: Exception) { JSONObject() }
        return bj.optString("day") == Money.dayKey(System.currentTimeMillis()) && bj.optInt("bossG") <= 0
    }

    fun endLine(ctx: Context): String? {
        if (BuildConfig.SHARE || level(ctx) == 0) return null
        if (System.currentTimeMillis() - prefs(ctx).getLong("pauseAt", 0L) < 60_000L) return PAUSE_LINES.random()
        val base = try { line(ctx, "end", vars(ctx)) } catch (e: Exception) { null }
        if (TimeGoal.isMode(ctx)) return base // 시간 목표: 퇴근 뒤엔 돈 이야기를 더 얹지 않음
        return listOfNotNull(base, saveTomorrow(ctx)).joinToString(" ").ifBlank { null }
    }

    /** 퇴근할 때: 보스를 넘긴 만큼은 내일 저축 몫 (새벽 보상심리 받아치기) */
    private fun saveTomorrow(ctx: Context): String? = try {
        val bj = JSONObject(Money.prefsBoss(ctx) ?: "{}")
        val day = Money.dayKey(System.currentTimeMillis())
        val boss = if (bj.optString("day") == day) bj.optLong("bossG") else 0L
        val net = Money.dayBoss(ctx, day)
        val extra = (net - boss) / 1000 * 1000
        if (boss > 0 && extra >= 5000) "오늘 보스를 넘긴 ${kw(extra)}, 내일 봉투에 들어갈 돈이에요. 오늘 밤은 집에 있는 걸로 버텨 봐요."
        else null
    } catch (e: Exception) { null }

    /** 알림창 '지금 상황' 버튼 */
    fun status(ctx: Context): String {
        val v = vars(ctx)
        val sb = StringBuilder()
        sb.append(try { line(ctx, "status_lead", v) } catch (e: Exception) { null } ?: "지금 상황이에요.")
        if (v["gross"] != null) sb.append(" 지금 ${v["gross"]}, ${v["count"]}건이에요.")
        val tg = TimeGoal.cur(ctx)
        when {
            tg != null -> {
                if (v["pace"] != null) sb.append(" 시간당 ${v["pace"]}이에요.")
                sb.append(if (tg.win) " 오늘 할 일은 다 하셨어요." else " 퇴근까지 ${dur(tg.leftMin * 60_000L)} 남았어요.")
            }
            v["left"] != null -> {
                sb.append(" 보스까지 ${v["left"]} 남았어요.")
                if (v["pace"] != null && v["eta"] != null) sb.append(" 시간당 ${v["pace"]} 페이스라 약 ${v["eta"]} 더 하면 돼요.")
            }
            v["goalleft"] != null -> sb.append(" 보스는 잡았고, 저축까지 ${v["goalleft"]} 남았어요.")
            v["extra"] != null -> sb.append(" 버닝 타임이에요. 목표보다 ${v["extra"]} 더 버셨어요.")
        }
        // 조리 대기 중이면
        try {
            val now = System.currentTimeMillis()
            val from = Game.dayStart(now)
            var arrive: Pair<Long, Long?>? = null
            var picked = false
            Db.get(ctx).readableDatabase.rawQuery("SELECT ts, type, store_id FROM events WHERE ts>=? AND type IN ('ARRIVE','PICKUP') ORDER BY ts", arrayOf(from.toString())).use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == "ARRIVE") { arrive = Pair(c.getLong(0), if (c.isNull(2)) null else c.getLong(2)); picked = false } else picked = true
                }
            }
            val a = arrive
            if (a != null && !picked && now - a.first < 60 * 60_000L) {
                val name = a.second?.let { storeName(ctx, it) }
                sb.append(" 지금 ${name ?: "가게"}에서 ${(now - a.first) / 60_000L}분째 기다리는 중이에요.")
            }
        } catch (e: Exception) {
        }
        return sb.toString()
    }

    // ---------------- 매일 맞춤 대사 받기 ----------------

    /** GitHub 데이터 저장소의 lines/오늘.json (브리핑이 만들어 둠) */
    fun fetchDaily(ctx: Context) {
        val sp = Sync.prefs(ctx)
        val repo = sp.getString("repo", "") ?: ""
        val token = sp.getString("token", "") ?: ""
        if (repo.isBlank() || token.isBlank()) return
        val day = Money.dayKey(System.currentTimeMillis())
        Thread {
            var c: HttpURLConnection? = null
            try {
                c = URL("https://api.github.com/repos/$repo/contents/lines/$day.json").openConnection() as HttpURLConnection
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("Accept", "application/vnd.github.raw")
                c.connectTimeout = 8000; c.readTimeout = 15000
                if (c.responseCode == 200) {
                    val j = JSONObject(c.inputStream.bufferedReader().readText())
                    val lines = j.optJSONObject("lines") ?: j
                    File(ctx.filesDir, DAILY_FILE).writeText(JSONObject().put("date", day).put("lines", lines).toString())
                    prefs(ctx).edit().putString("dailyStatus", "$day 맞춤 대사 받음").apply()
                } else {
                    prefs(ctx).edit().putString("dailyStatus", "$day 맞춤 대사 없음 (기본 대사 사용)").apply()
                }
            } catch (e: Exception) {
                prefs(ctx).edit().putString("dailyStatus", "맞춤 대사 받기 실패 (기본 대사 사용)").apply()
            } finally {
                c?.disconnect()
            }
        }.start()
    }

    fun state(ctx: Context): String = JSONObject()
        .put("level", level(ctx))
        .put("daily", dailyCount(ctx))
        .put("dailyStatus", prefs(ctx).getString("dailyStatus", "") ?: "")
        .toString()

    fun preview(ctx: Context): String {
        val sits = listOf("milestone", "wait10", "near_boss", "idle15", "long_drive", "milestone_fast", "wait5")
        val v = vars(ctx)
        v.putIfAbsent("left", "1만 8천 원"); v.putIfAbsent("eta", "50분"); v.putIfAbsent("boss", "14만 8천 원")
        v.putIfAbsent("pace", "1만 9천 원"); v["store"] = "양재동 김밥"; v["wait"] = "11"; v["avgwait"] = "5"
        v.putIfAbsent("hours", dur(4 * 3600_000L + 20 * 60_000L)); v.putIfAbsent("goalleft", "8천 원"); v.putIfAbsent("extra", "1만 2천 원")
        if (v["gross"] == "0원") v["gross"] = "8만 원"
        return line(ctx, sits[Random.nextInt(sits.size)], v) ?: "마스터, 오늘도 같이 달려요!"
    }
}
