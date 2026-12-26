package com.rider.log

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 모험 기록: 하루 목표를 '탑'으로 나눠 오르고, 시간마다 성적표, 콤보, 콜사 버티기·돌파,
 * 집 앞 '20분 계약', 칭호·신기록을 관리한다. 말은 비서(Secretary) 줄에 넣어서 멈췄을 때 한다.
 * 상태는 prefs "adv" 에: day_<날짜> = 오늘 상태, life = 평생 기록, titles = 받은 칭호 id 목록.
 */
object Adventure {
    private const val PREFS = "adv"
    const val FLOOR = 10_000L

    // 집 위치: 설정에서 고름 (prefs "homeLat/homeLng"). 안 정했으면 집 근처 기능(20분 계약)은 꺼짐
    @Volatile private var homeLat = 0.0
    @Volatile private var homeLng = 0.0
    @Volatile private var homeLoaded = false

    fun loadHome(ctx: Context) {
        val p = prefs(ctx)
        homeLat = p.getFloat("homeLat", 0f).toDouble(); homeLng = p.getFloat("homeLng", 0f).toDouble(); homeLoaded = true
    }

    fun setHome(ctx: Context, lat: Double, lng: Double) {
        prefs(ctx).edit().putFloat("homeLat", lat.toFloat()).putFloat("homeLng", lng.toFloat()).apply()
        homeLat = lat; homeLng = lng; homeLoaded = true
    }

    fun homeJson(ctx: Context): JSONObject {
        if (!homeLoaded) loadHome(ctx)
        return if (homeLat == 0.0) JSONObject() else JSONObject().put("lat", homeLat).put("lng", homeLng)
    }
    private const val HOME_R = 1500.0

    private const val DROUGHT_MIN = 15L      // 이만큼 콜이 없으면 '콜사'
    private const val COMBO_GAP = 10 * 60_000L
    private const val CONTRACT_MS = 20 * 60_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------- 저장 ----------------

    private fun dayObj(ctx: Context, day: String): JSONObject =
        try { JSONObject(prefs(ctx).getString("day_$day", "{}")) } catch (e: Exception) { JSONObject() }

    private fun saveDay(ctx: Context, day: String, o: JSONObject) {
        val p = prefs(ctx)
        val e = p.edit().putString("day_$day", o.toString())
        // 2주 넘은 날 상태는 정리
        val old = Money.dayKey(System.currentTimeMillis() - 14 * 24 * 3600_000L)
        for (k in p.all.keys) if (k.startsWith("day_") && k.substring(4) < old) e.remove(k)
        e.apply()
    }

    fun life(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString("life", "{}")) } catch (e: Exception) { JSONObject() }

    private fun saveLife(ctx: Context, o: JSONObject) = prefs(ctx).edit().putString("life", o.toString()).apply()

    private fun inc(o: JSONObject, k: String, by: Int = 1) { o.put(k, o.optInt(k) + by) }
    private fun maxTo(o: JSONObject, k: String, v: Long): Boolean {
        if (v > o.optLong(k)) { o.put(k, v); return true }
        return false
    }

    // ---------------- 탑 ----------------

    /** 금액 탑(한 층 1만 원). 건수 모드면 Tower.count(목표 건수, 오늘 건수): 한 층 5건. 시간 모드면 Tower.time(목표 분, 탄 분): 한 층 30분, 하늘층 없음 */
    class Tower(val boss: Long, val goal: Long, val gross: Long, val unit: Long = FLOOR, val isCount: Boolean = false, val isTime: Boolean = false) {
        companion object {
            fun count(target: Long, n: Long) = Tower(target, target, n, 5L, true)
            fun time(target: Long, doneMin: Long) = Tower(target, target, doneMin, TimeGoal.FLOOR_MIN, false, true)
        }
        val floors = if (boss > 0) ((boss + unit - 1) / unit).toInt() else 0
        val cur = if (boss > 0) minOf(floors.toLong(), gross / unit).toInt() else 0
        val cp1 = Math.round(floors / 3.0).toInt()
        val cp2 = Math.round(floors * 2 / 3.0).toInt()
        val sky = if (!isTime && boss in 1..gross) ((gross - boss) / unit).toInt() else 0
        val toNext = if (boss <= 0) 0L else if (gross < boss) minOf(boss, (gross / unit + 1) * unit) - gross else unit - (gross - boss) % unit
    }

    fun tower(ctx: Context): Tower {
        TimeGoal.cur(ctx)?.let { return Tower.time(it.target, it.doneMin) }
        val day = Money.dayKey(System.currentTimeMillis())
        val gross = Money.dayBoss(ctx, day)
        val bj = try { JSONObject(Money.prefsBoss(ctx) ?: "{}") } catch (e: Exception) { JSONObject() }
        Money.countGoal(bj, day)?.let { return Tower.count(it, Money.deliverCount(ctx, day)) }
        if (bj.optString("day") != day || bj.optInt("bossG") <= 0) return Tower(0, 0, gross)
        val weak = bj.optBoolean("weak")
        val boss = (if (weak) bj.optInt("essG") else bj.optInt("bossG")).toLong()
        val goal = maxOf(boss, (if (weak) bj.optInt("essG") else bj.optInt("goalG")).toLong())
        return Tower(boss, goal, gross)
    }

    fun grade(amount: Long): String = when {
        amount >= 25_000 -> "S"
        amount >= 18_000 -> "A"
        amount >= 12_000 -> "B"
        else -> "C"
    }

    // ---------------- 칭호 ----------------

    class Title(val id: String, val name: String, val desc: String, val key: String, val target: Int)

    val TITLES = listOf(
        Title("brk1", "콜사 생존자", "콜사 15분 넘게 버티고 다음 콜 잡기", "breaks", 1),
        Title("brk10", "콜사 사냥꾼", "콜사 돌파 10번 · 비서 특별 응원 해금", "breaks", 10),
        Title("brk50", "콜사 무적", "콜사 돌파 50번", "breaks", 50),
        Title("dr30", "인내의 화신", "30분 넘는 콜사를 버티고 돌파", "maxDrought", 30),
        Title("ct1", "약속의 라이더", "집 앞 20분 계약에서 콜 잡기", "contractWins", 1),
        Title("ct10", "집 앞 역전왕", "20분 계약 승리 10번", "contractWins", 10),
        Title("cb5", "흐름 탄 라이더", "5콤보 달성", "bestCombo", 5),
        Title("cb10", "콤보 장인", "10콤보 달성 · 비서 콤보 대사 해금", "bestCombo", 10),
        Title("cb15", "멈추지 않는 바퀴", "15콤보 달성", "bestCombo", 15),
        Title("tw1", "첫 등정", "탑 꼭대기(보스) 처음 도착", "towers", 1),
        Title("tw10", "탑 단골", "탑 완주 10번", "towers", 10),
        Title("tw30", "탑의 주인", "탑 완주 30번", "towers", 30),
        Title("fl100", "계단 100층", "평생 오른 층 100층", "floors", 100),
        Title("fl500", "계단 500층", "평생 오른 층 500층", "floors", 500),
        Title("sk10", "하늘을 걷는 자", "보스 위 하늘층 평생 10층", "sky", 10),
        Title("gs1", "S급 한 시간", "한 시간 성적 S 받기", "gradeS", 1),
        Title("gs10", "S 컬렉터", "S 성적 10번", "gradeS", 10),
        Title("nt5", "새벽의 기사", "새벽 2시 이후에 하루 5건", "nightBest", 5)
    )

    fun titlesJson(ctx: Context): JSONArray {
        val l = life(ctx)
        val a = JSONArray()
        for (t in TITLES) {
            val v = l.optInt(t.key)
            a.put(JSONObject().put("id", t.id).put("name", t.name).put("desc", t.desc).put("got", v >= t.target).put("cur", minOf(v, t.target)).put("target", t.target))
        }
        return a
    }

    private fun checkTitles(ctx: Context) {
        val l = life(ctx)
        val p = prefs(ctx)
        val had = (p.getString("titles", "") ?: "").split(',').filter { it.isNotEmpty() }.toMutableSet()
        val first = !p.contains("titles")
        val newOnes = TITLES.filter { it.id !in had && l.optInt(it.key) >= it.target }
        if (newOnes.isEmpty() && !first) return
        for (t in newOnes) had.add(t.id)
        p.edit().putString("titles", had.joinToString(",")).apply()
        if (first) return // 처음 켰을 때 예전 기록으로 받은 칭호는 조용히 등록
        for (t in newOnes) Secretary.say(ctx, "title", 4, mapOf("title" to t.name))
    }

    fun hasTitle(ctx: Context, id: String): Boolean = (prefs(ctx).getString("titles", "") ?: "").split(',').contains(id)

    // ---------------- 위치 (20분 계약용) ----------------

    private val trail = ArrayDeque<Triple<Long, Double, Double>>()

    @Synchronized
    fun onLocation(loc: Location) {
        if (loc.hasAccuracy() && loc.accuracy > 60) return
        val now = System.currentTimeMillis()
        trail.addLast(Triple(now, loc.latitude, loc.longitude))
        while (trail.isNotEmpty() && now - trail.first().first > 6 * 60_000L) trail.removeFirst()
    }

    /** 집까지 거리, 3분 전보다 얼마나 가까워졌는지 */
    @Synchronized
    private fun homeApproach(): Pair<Double, Double>? {
        if (trail.isEmpty() || homeLat == 0.0) return null
        val now = trail.last()
        val dNow = Db.dist(now.second, now.third, homeLat, homeLng)
        val before = trail.firstOrNull { now.first - it.first <= 3 * 60_000L } ?: return null
        if (now.first - before.first < 90_000L) return null
        val dBefore = Db.dist(before.second, before.third, homeLat, homeLng)
        return Pair(dNow, dBefore - dNow)
    }

    @Synchronized
    fun resetTrail() = trail.clear()

    // ---------------- 20초마다 ----------------

    internal class Ev(val id: Long, val ts: Long, val type: String, val amount: Int?, val store: String? = null, val note: String? = null)

    private val ACTIVE = setOf("ACCEPT", "ARRIVE", "PICKUP")

    // ---------------- 콜사 시계 (2026-12-15 마스터 결정) ----------------
    // 콜사는 '운행이 켜져 있는 동안 콜 없이 보낸 시간'. 일시 정지·퇴근으로 운행이 끝나면 짧든 길든 끊고,
    // 다시 켜면 그 시각부터 새로 센다. (전에는 마지막 완료부터 시계 시간을 그대로 재서 쉰 시간까지 콜사로 셌음)

    /** 운행 구간 [시작, 끝) — 진행 중인 운행은 끝 = Long.MAX_VALUE */
    internal fun shiftsBetween(ctx: Context, a: Long, b: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        Db.get(ctx).readableDatabase.rawQuery("SELECT start_ts, end_ts FROM shifts WHERE start_ts < ? AND (end_ts IS NULL OR end_ts > ?) ORDER BY start_ts", arrayOf(b.toString(), a.toString())).use { c ->
            while (c.moveToNext()) out.add(longArrayOf(c.getLong(0), if (c.isNull(1)) Long.MAX_VALUE else c.getLong(1)))
        }
        return out
    }

    /** 완료(delTs) 뒤 at 시각까지 이어진 콜사의 시작. at이 운행 밖이면 null(콜사 아님) */
    internal fun droughtStart(delTs: Long, at: Long, shifts: List<LongArray>): Long? {
        val sh = shifts.firstOrNull { it[0] <= at && at < it[1] } ?: return null
        return maxOf(delTs, sh[0])
    }

    internal class Brk(val delId: Long, val gapMin: Long, val nextTs: Long)

    /** 콜사 돌파: 손이 빈 완료 뒤, 같은 운행 안에서 15분 넘게 콜이 없다가 다음 콜을 잡은 것 */
    internal fun breaksOf(evs: List<Ev>, shifts: List<LongArray>): List<Brk> {
        val out = ArrayList<Brk>()
        val delivers = evs.filter { it.type == "DELIVER" }
        for (del in delivers) {
            val next = evs.firstOrNull { it.type in ACTIVE && it.ts > del.ts } ?: continue
            if (holding(evs, del.ts, next.ts)) continue
            val st = droughtStart(del.ts, next.ts, shifts) ?: continue
            val gap = (next.ts - st) / 60_000L
            if (gap >= DROUGHT_MIN) out.add(Brk(del.id, gap, next.ts))
        }
        return out
    }

    @Synchronized
    fun poll(ctx: Context) {
        if (!homeLoaded) loadHome(ctx)
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        val from = Game.dayStart(now)
        try { repairDroughts(ctx) } catch (e: Exception) {}
        val shifts = shiftsBetween(ctx, from - 24 * 3600_000L, now + 1)
        val evs = ArrayList<Ev>()
        Db.get(ctx).readableDatabase.rawQuery(
            "SELECT e.id, e.ts, e.type, e.amount, s.name, e.note FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<=? AND e.type IN ('ACCEPT','ARRIVE','PICKUP','DELIVER') ORDER BY e.ts, e.id",
            arrayOf(from.toString(), now.toString())
        ).use { c -> while (c.moveToNext()) evs.add(Ev(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getInt(3), c.getString(4), c.getString(5))) }
        val d = dayObj(ctx, day)
        val l = life(ctx)
        val t = tower(ctx)
        val hide = TimeGoal.hidden(ctx) // 금액 가리기: 기록은 그대로 하고 금액·건수가 든 말만 안 함
        // 오늘 처음이면 지난날까지의 최고 기록을 따로 적어 둠 (신기록 비교용)
        if (!d.has("prev")) d.put("prev", JSONObject().put("bestCombo", l.optInt("bestCombo")).put("bestCount", l.optInt("bestCount")).put("days", l.optInt("days")))
        val prev = d.getJSONObject("prev")
        val seasoned = prev.optInt("days") >= 3

        // ---- 탑: 새로 오른 층 ----
        if (t.isTime) {
            // 시간 목표: 층마다 말하지 않음(시계 소리처럼 들림). 안내는 TimeGoal.check 가 세 번만
            if (TimeGoal.cur(ctx)?.let { TimeGoal.firstWin(ctx, it) } == true) inc(l, "towers")
        } else if (t.boss > 0) {
            val said = d.optInt("floorSaid", -1)
            if (said < 0) d.put("floorSaid", t.cur) // 오늘 처음 보면 지금까지 오른 층은 조용히
            else if (t.cur > said) {
                if (!t.isCount) inc(l, "floors", t.cur - said) // 평생 칭호 '계단'은 금액 층만 센다
                d.put("floorSaid", t.cur)
                val v = HashMap<String, String>()
                v["floor"] = "${t.cur}"; v["floors"] = "${t.floors}"
                val left = t.boss - t.gross
                if (t.isCount) { v["cleft"] = "$left"; v["ccount"] = "${t.gross}"; v["ctarget"] = "${t.boss}" }
                else { v["left"] = Secretary.kw(left); v["next"] = Secretary.kw(t.toNext) }
                val pre = if (t.isCount) "c_" else ""
                // 비대칭 안내(2026-12-04 마스터 결정): 평균 시급이 2만 원을 넘을 때만 층·중간 지점을 말한다.
                // 안 풀리는 날 "아직 ○층"은 의욕만 깎으니 조용히. 보스 직전·하늘층은 늘 말함.
                val good = goodPace(ctx, day)
                when {
                    t.cur >= t.floors -> {} // 꼭대기(보스 처치)는 Money.bossCheck 가 말함
                    left in 1..(if (t.isCount) 3L else 15_000L) && !d.optBoolean("nearSaid") -> { d.put("nearSaid", true); Secretary.say(ctx, if (t.isCount) "c_left" else "near_boss", 3, v) }
                    !good -> {}
                    (t.cur == t.cp1 || t.cur == t.cp2) && t.cur in 1 until t.floors -> Secretary.say(ctx, pre + "checkpoint", 3, v)
                    else -> Secretary.say(ctx, pre + "floor", 3, v)
                }
            }
            // 하늘층 (보스 넘고 저축 목표까지)
            val skySaid = d.optInt("skySaid", -1)
            if (skySaid < 0) d.put("skySaid", t.sky)
            else if (t.sky > skySaid) {
                if (!t.isCount) inc(l, "sky", t.sky - skySaid)
                d.put("skySaid", t.sky)
                if (!t.isCount && t.gross < t.goal) Secretary.say(ctx, "sky", 3, mapOf("sky" to "${t.sky}", "next" to Secretary.kw(t.toNext)))
            }
            // 오늘 탑 완주 (처음 한 번)
            if (t.gross >= t.boss && !d.optBoolean("towerDone")) { d.put("towerDone", true); inc(l, "towers") }
        }

        // ---- 시간 성적표 (정각이 지나면 지난 한 시간) ----
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val hEnd = cal.timeInMillis
        val hStart = hEnd - 3600_000L
        val grades = d.optJSONObject("grades") ?: JSONObject()
        val hk = "${(hStart / 3600_000L)}"
        if (now - hEnd < 30 * 60_000L && hStart >= from - 3600_000L && !grades.has(hk)) {
            val ran = runningMs(ctx, hStart, hEnd)
            if (ran >= 40 * 60_000L) {
                val amt = evs.filter { it.type == "DELIVER" && it.ts in hStart until hEnd }.sumOf { (it.amount ?: 0).toLong() }
                val n = evs.count { it.type == "DELIVER" && it.ts in hStart until hEnd }
                val g = grade(amt)
                grades.put(hk, JSONObject().put("h", Calendar.getInstance().apply { timeInMillis = hStart }.get(Calendar.HOUR_OF_DAY)).put("amt", amt).put("n", n).put("g", g))
                d.put("grades", grades)
                if (g == "S") inc(l, "gradeS")
                val hr = Calendar.getInstance().apply { timeInMillis = hStart }.get(Calendar.HOUR_OF_DAY)
                val rec = seasoned && amt > l.optLong("bestHour") && l.optLong("bestHour") > 0
                maxTo(l, "bestHour", amt)
                if (hide) {}
                else if (rec) Secretary.say(ctx, "record", 3, mapOf("what" to "한 시간 최고 수입", "amt" to Secretary.kw(amt)))
                else if (g == "S" || g == "A") Secretary.say(ctx, "grade_$g", 2, mapOf("hour" to Secretary.hourName(hr), "amt" to Secretary.kw(amt), "n" to "$n"))
                // B·C 등급은 말하지 않음(비대칭 안내). 기록(grades)은 그대로 남김
            } else {
                grades.put(hk, JSONObject().put("skip", true)); d.put("grades", grades)
            }
        }

        // ---- 콤보 ----
        val delivers = evs.filter { it.type == "DELIVER" }
        var combo = if (delivers.isEmpty()) 0 else 1
        for (i in 1 until delivers.size) {
            val prev = delivers[i - 1]
            val firstAct = evs.firstOrNull { it.type in ACTIVE && it.ts > prev.ts }
            // 묶음(이미 다음 주문을 들고 있음)이거나 10분 안에 다음 콜을 잡았으면 이어짐
            val bundled = evs.any { it.type == "PICKUP" && it.ts < prev.ts } && pickedOpen(evs, prev.ts)
            combo = if (bundled || (firstAct != null && firstAct.ts - prev.ts <= COMBO_GAP && firstAct.ts < delivers[i].ts)) combo + 1 else 1
        }
        d.put("combo", combo)
        if (maxTo(d, "bestCombo", combo.toLong())) {
            val pb = prev.optInt("bestCombo")
            val recCombo = seasoned && pb >= 5 && combo == pb + 1
            maxTo(l, "bestCombo", combo.toLong())
            if (hide) {}
            else if (combo >= 5 && combo % 5 == 0) {
                val sit = if (hasTitle(ctx, "cb10") && Math.random() < 0.5) "combo_pro" else "combo"
                Secretary.say(ctx, sit, 3, mapOf("combo" to "$combo"))
            } else if (recCombo) Secretary.say(ctx, "record", 3, mapOf("what" to "최고 콤보", "amt" to "${combo}콤보"))
        }

        // ---- 콜사: 게이지, 위로, 돌파 ----
        val lastDel = delivers.lastOrNull()
        // 운행 밖(일시 정지·퇴근)이면 콜사 아님, 다시 켜면 켠 시각부터
        // 가는 길에 미리 수락해 둔 콜이 있으면 빈손이 아님 (2026-12-23)
        val idleMin = if (lastDel != null && evs.none { it.ts > lastDel.ts && it.type in ACTIVE } && !holding(evs, lastDel.ts, now))
            droughtStart(lastDel.ts, now, shifts)?.let { (now - it) / 60_000L } ?: -1L else -1L
        d.put("idle", idleMin)
        if (idleMin >= 12 && lastDel != null && !d.optBoolean("data_${lastDel.id}")) {
            d.put("data_${lastDel.id}", true)
            if (!hide) comfort(ctx, lastDel.ts)?.let { Secretary.say(ctx, "drought_data", 2, it) }
        }
        // 콜사가 길어지면 숫자 대신 '어디로 가 볼지' (지난 4주 같은 시간대에 콜을 많이 잡은 동)
        // 시점은 13~18분 사이 무작위(마스터 결정: 고정이면 "벌써 ○분째"로 느껴짐). 같은 콜사 안에선 같은 값
        // 외곽 콜사는 실험 퀘스트 안내가 대신함(2026-12-17) → 안쪽 콜사만 기존 동네 안내
        if (lastDel != null && idleMin >= 13 + java.util.Random(lastDel.id).nextInt(6) && !d.optBoolean("move_${lastDel.id}") && !Experiment.outerFor(ctx, lastDel.id)) {
            d.put("move_${lastDel.id}", true)
            hotDong(ctx, now, lastDel.id)?.let { (sit, dong) -> Secretary.say(ctx, sit, 2, mapOf("dong" to dong)) }
        }
        if (idleMin >= 22 && !d.optBoolean("restSaid")) { d.put("restSaid", true); Secretary.say(ctx, "rest", 1, emptyMap()) }
        // 돌파: 콜사(15분+) 뒤 다음 콜을 잡음
        for (b in breaksOf(evs, shifts)) {
            val gap = b.gapMin
            if (d.optBoolean("brk_${b.delId}")) continue
            d.put("brk_${b.delId}", true)
            inc(d, "breaks"); inc(l, "breaks")
            maxTo(d, "maxDrought", gap); maxTo(l, "maxDrought", gap)
            if (now - b.nextTs < 10 * 60_000L) {
                val sit = if (hasTitle(ctx, "brk10") && Math.random() < 0.5) "breakthrough_pro" else "breakthrough"
                Secretary.say(ctx, sit, 3, mapOf("wait" to "$gap"))
            }
        }

        // ---- 집 앞 20분 계약 ----
        contract(ctx, d, l, t, evs, idleMin, now)

        // ---- 하루 기록 ----
        val cnt = delivers.size
        if (!d.optBoolean("counted") && cnt > 0) { d.put("counted", true); inc(l, "days") }
        val night = delivers.count { Calendar.getInstance().apply { timeInMillis = it.ts }.get(Calendar.HOUR_OF_DAY) in 2..5 }
        maxTo(l, "nightBest", night.toLong())
        val pc = prev.optInt("bestCount")
        if (seasoned && pc > 0 && cnt > pc && !d.optBoolean("recCount")) {
            d.put("recCount", true)
            if (!hide) Secretary.say(ctx, "record", 3, mapOf("what" to "하루 최다 건수", "amt" to "${cnt}건"))
        }
        maxTo(l, "bestCount", cnt.toLong())

        saveDay(ctx, day, d)
        saveLife(ctx, l)
        checkTitles(ctx)
    }

    /** ts 시점에 픽업만 하고 아직 완료 안 한 주문이 남아 있는지 (묶음 배달) */
    private fun pickedOpen(evs: List<Ev>, ts: Long): Boolean {
        val p = evs.count { it.type == "PICKUP" && it.ts <= ts }
        val dl = evs.count { it.type == "DELIVER" && it.ts <= ts }
        return p > dl
    }

    /** 완료(ts) 뒤에도 배달이나 미리 수락한 콜을 들고 있는지 */
    private fun holding(evs: List<Ev>, ts: Long, now: Long) = Hand.holding(evs.map { Hand.E(it.ts, it.type, it.store, it.note) }, ts, now)

    private fun contract(ctx: Context, d: JSONObject, l: JSONObject, t: Tower, evs: List<Ev>, idleMin: Long, now: Long) {
        val start = d.optLong("ctStart")
        if (start > 0 && !d.optBoolean("ctOver")) {
            val got = evs.any { it.type in ACTIVE && it.ts > start }
            if (got) {
                d.put("ctOver", true); d.put("ctWon", true); inc(l, "contractWins")
                Secretary.say(ctx, "contract_win", 4, emptyMap())
            } else if (now - start >= CONTRACT_MS) {
                d.put("ctOver", true); d.put("freeLeave", now)
                Secretary.say(ctx, if (t.isTime) "t_contract_end" else "contract_end", 4, emptyMap())
            }
            return
        }
        if (t.boss <= 0 || t.gross >= t.boss) return
        if (idleMin < 8) return
        val n = d.optInt("ctCount")
        if (n >= 2 || (start > 0 && now - start < 60 * 60_000L)) return
        val ap = homeApproach() ?: return
        if (ap.first > HOME_R || ap.second < 200) return
        // 계약 시작
        d.put("ctStart", now); d.put("ctCount", n + 1); d.remove("ctOver"); d.remove("ctWon")
        if (t.isTime) Secretary.say(ctx, "t_contract_offer", 4, emptyMap())
        else Secretary.say(ctx, "contract_offer", 4, mapOf("left" to Secretary.kw(t.boss - t.gross)))
    }

    /** 이 시간대 기록으로 위로: 콜사 뒤 다음 콜까지 평균 몇 분, 그 콜 평균 단가, 30분 평균 수입 */
    /** 오늘 평균 시급이 2만 원을 넘나 (운행 30분 전에는 모름 → false) */
    private fun goodPace(ctx: Context, day: String): Boolean {
        val ms = Money.workMs(ctx, day)
        if (ms < 30 * 60_000L) return false
        return Money.dayGross(ctx, day) * 3600_000.0 / ms > 20_000
    }

    /** 지난 4주, 지금 시각 ±45분에 콜을 수락한 위치를 동별로 셈 → 가장 많은 동.
     *  지금 있는 동이 그 동이면 drought_stay, 아니면 drought_move. 표본이 적으면 null */
    private fun hotDong(ctx: Context, now: Long, lastDelId: Long): Pair<String, String>? {
        val g = try { Atlas.grid(ctx) } catch (e: Exception) { return null }
        val db = Db.get(ctx).readableDatabase
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val cnt = HashMap<Int, Int>()
        var n = 0
        db.rawQuery("SELECT ts, lat, lng FROM events WHERE type='ACCEPT' AND lat IS NOT NULL AND lng IS NOT NULL AND ts>=? AND ts<?",
            arrayOf((now - 28 * 86_400_000L).toString(), Game.dayStart(now).toString())).use { c ->
            while (c.moveToNext()) {
                cal.timeInMillis = c.getLong(0)
                val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                val diff = Math.abs(m - nowMin).let { minOf(it, 1440 - it) }
                if (diff > 45) continue
                val dn = g.cell(c.getDouble(1), c.getDouble(2))?.let { g.dong(it) } ?: -1
                if (dn < 0 || dn >= g.names.size) continue
                cnt[dn] = (cnt[dn] ?: 0) + 1; n++
            }
        }
        val top = cnt.maxByOrNull { it.value } ?: return null
        if (n < 6 || top.value < 3 || top.value * 10 < n * 3) return null // 6건 이상, 1위가 3건·30% 이상일 때만
        var here = -1
        db.rawQuery("SELECT lat, lng FROM events WHERE id=? AND lat IS NOT NULL", arrayOf(lastDelId.toString())).use { c ->
            if (c.moveToFirst()) here = g.cell(c.getDouble(0), c.getDouble(1))?.let { g.dong(it) } ?: -1
        }
        db.rawQuery("SELECT lat, lng FROM points WHERE ts<=? ORDER BY ts DESC LIMIT 1", arrayOf(now.toString())).use { c ->
            if (c.moveToFirst()) g.cell(c.getDouble(0), c.getDouble(1))?.let { g.dong(it) }?.takeIf { it >= 0 }?.let { here = it }
        }
        return Pair(if (here == top.key) "drought_stay" else "drought_move", g.names[top.key])
    }

    private fun comfort(ctx: Context, sinceTs: Long): Map<String, String>? {
        val db = Db.get(ctx).readableDatabase
        val hourNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val rows = ArrayList<Triple<Long, String, Int?>>()
        db.rawQuery("SELECT ts, type, amount FROM events WHERE type IN ('ACCEPT','ARRIVE','PICKUP','DELIVER') AND ts < ? ORDER BY ts, id", arrayOf((Game.dayStart(sinceTs)).toString())).use { c ->
            while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getString(1), if (c.isNull(2)) null else c.getInt(2)))
        }
        val waits = ArrayList<Long>()
        val fares = ArrayList<Int>()
        val cal = Calendar.getInstance()
        val shifts = shiftsBetween(ctx, 0L, Game.dayStart(sinceTs))
        for (i in rows.indices) {
            val r = rows[i]
            if (r.second != "DELIVER") continue
            cal.timeInMillis = r.first
            val h = cal.get(Calendar.HOUR_OF_DAY)
            if (Math.abs(h - hourNow) > 1 && Math.abs(h - hourNow) < 23) continue
            val next = (i + 1 until rows.size).firstOrNull { rows[it].second != "DELIVER" } ?: continue
            // 같은 운행 안에서 이어진 기다림만 (일시 정지·퇴근을 끼면 쉰 시간이라 뺌)
            if (droughtStart(r.first, rows[next].first, shifts) != r.first) continue
            val gap = rows[next].first - r.first
            if (gap < 10 * 60_000L || gap > 90 * 60_000L) continue
            waits.add(gap / 60_000L)
            (next until rows.size).firstOrNull { rows[it].second == "DELIVER" }?.let { j -> rows[j].third?.let { fares.add(it) } }
        }
        if (waits.size < 4) return null
        val v = HashMap<String, String>()
        v["avgnext"] = "${waits.average().toLong()}분"
        if (fares.size >= 3) v["avgfare"] = Secretary.kw(Math.round(fares.average() / 100) * 100)
        // 이 시간대 30분 평균 수입
        var inc = 0L
        var hrs = 0
        val seen = HashSet<Long>()
        for (r in rows) {
            if (r.second != "DELIVER") continue
            cal.timeInMillis = r.first
            if (cal.get(Calendar.HOUR_OF_DAY) != hourNow) continue
            inc += r.third ?: 0
            seen.add(r.first / 3600_000L)
        }
        hrs = seen.size
        if (hrs >= 3) v["halfhour"] = Secretary.kw(Math.round(inc / hrs / 2.0 / 1000) * 1000)
        return v
    }

    private fun runningMs(ctx: Context, a: Long, b: Long): Long {
        var ms = 0L
        Db.get(ctx).readableDatabase.rawQuery("SELECT start_ts, end_ts FROM shifts WHERE start_ts < ? AND (end_ts IS NULL OR end_ts > ?)", arrayOf(b.toString(), a.toString())).use { c ->
            while (c.moveToNext()) {
                val s = maxOf(c.getLong(0), a)
                val e = minOf(if (c.isNull(1)) System.currentTimeMillis() else c.getLong(1), b)
                if (e > s) ms += e - s
            }
        }
        return ms
    }

    /** 지금 20분 계약이 끝나서 '정당한 퇴근'인지 (퇴근 막기 화면을 건너뜀) */
    fun freeLeave(ctx: Context): Boolean {
        val d = dayObj(ctx, Money.dayKey(System.currentTimeMillis()))
        val t = d.optLong("freeLeave")
        return t > 0 && System.currentTimeMillis() - t < 2 * 3600_000L
    }

    /** 20분 계약을 끝까지 지켰고 그 뒤로 새 콜을 잡지 않았나 → 시간 목표의 '계약 퇴근' (2026-12-26) */
    fun contractLeave(ctx: Context): Boolean {
        if (!freeLeave(ctx)) return false
        val d = dayObj(ctx, Money.dayKey(System.currentTimeMillis()))
        if (!d.optBoolean("ctOver") || d.optBoolean("ctWon")) return false // 두 번째 계약이 아직 진행 중이거나 콜을 잡았음
        val since = d.optLong("ctStart")
        Db.get(ctx).readableDatabase.rawQuery("SELECT COUNT(*) FROM events WHERE ts>? AND type IN ('ACCEPT','ARRIVE','PICKUP')", arrayOf(since.toString())).use { c ->
            return c.moveToFirst() && c.getInt(0) == 0
        }
    }

    /** 지금 배달이나 미리 수락한 콜을 들고 있나 (시간 목표 완료 안내용) */
    fun holdingNow(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        val evs = ArrayList<Ev>()
        Db.get(ctx).readableDatabase.rawQuery(
            "SELECT e.id, e.ts, e.type, e.amount, s.name, e.note FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<=? AND e.type IN ('ACCEPT','PICKUP','DELIVER') ORDER BY e.ts, e.id",
            arrayOf((now - 3 * 3600_000L).toString(), now.toString())
        ).use { c -> while (c.moveToNext()) evs.add(Ev(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getInt(3), c.getString(4), c.getString(5))) }
        return holding(evs, now, now)
    }

    fun dayBestCombo(ctx: Context, dayFrom: Long): Int = dayObj(ctx, Money.dayKey(dayFrom + 60_000L)).optInt("bestCombo")
    fun dayBreaks(ctx: Context, dayFrom: Long): Int = dayObj(ctx, Money.dayKey(dayFrom + 60_000L)).optInt("breaks")

    // ---------------- 콜사 기록 바로잡기 (한 번만, 2026-12-15) ----------------

    private const val LAUNCH = "2026-11-29" // 모험 기록(콜사 돌파)을 처음 넣은 날

    /** 쉰 시간까지 콜사로 센 옛 기록을 운행 기준으로 다시 계산: 날짜별·평생 돌파 수와 최장 콜사,
     *  칭호, '콜사 돌파' 퀘스트 완료(경험치), 아직 안 쓴 '콜사 돌파 5번' 배달권 */
    private fun repairDroughts(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("drfix1", false)) return
        val since = java.text.SimpleDateFormat("yyyy-MM-dd HH", java.util.Locale.KOREA).parse("$LAUNCH 06")!!.time
        val now = System.currentTimeMillis()
        val shifts = shiftsBetween(ctx, since - 24 * 3600_000L, now + 1)
        val byDay = LinkedHashMap<String, ArrayList<Ev>>()
        Db.get(ctx).readableDatabase.rawQuery(
            "SELECT e.id, e.ts, e.type, e.amount, s.name, e.note FROM events e LEFT JOIN stores s ON s.id=e.store_id WHERE e.ts>=? AND e.ts<=? AND e.type IN ('ACCEPT','ARRIVE','PICKUP','DELIVER') ORDER BY e.ts, e.id",
            arrayOf(since.toString(), now.toString())
        ).use { c -> while (c.moveToNext()) byDay.getOrPut(Money.dayKey(c.getLong(1))) { ArrayList() }.add(Ev(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getInt(3), c.getString(4), c.getString(5))) }
        val perDay = HashMap<String, Int>()
        var total = 0
        var mx = 0L
        for ((day, evs) in byDay) {
            val bs = breaksOf(evs, shifts)
            perDay[day] = bs.size; total += bs.size
            val dmx = bs.maxOfOrNull { it.gapMin } ?: 0L
            mx = maxOf(mx, dmx)
            if (p.contains("day_$day")) {
                val d = dayObj(ctx, day)
                d.keys().asSequence().filter { it.startsWith("brk_") }.toList().forEach { d.remove(it) }
                bs.forEach { d.put("brk_${it.delId}", true) }
                d.put("breaks", bs.size)
                if (dmx > 0) d.put("maxDrought", dmx) else d.remove("maxDrought")
                p.edit().putString("day_$day", d.toString()).apply()
            }
        }
        val l = life(ctx)
        l.put("breaks", total)
        if (mx > 0) l.put("maxDrought", mx) else l.remove("maxDrought")
        saveLife(ctx, l)
        // 이제 못 받는 칭호는 목록에서 뺌 (다시 채우면 그때 다시 받음)
        val had = (p.getString("titles", "") ?: "").split(',').filter { it.isNotEmpty() }.toMutableSet()
        TITLES.filter { it.key == "breaks" || it.key == "maxDrought" }.forEach { if (l.optInt(it.key) < it.target) had.remove(it.id) }
        if (p.contains("titles")) p.edit().putString("titles", had.joinToString(",")).apply()
        Game.repairBreaks(ctx, perDay)
        p.edit().putBoolean("drfix1", true).apply()
    }

    // ---------------- 화면용 ----------------

    fun stateJson(ctx: Context): String {
        val now = System.currentTimeMillis()
        val day = Money.dayKey(now)
        val d = dayObj(ctx, day)
        val t = tower(ctx)
        val o = JSONObject()
        o.put("tower", JSONObject().put("boss", t.boss).put("goal", t.goal).put("gross", t.gross).put("floors", t.floors).put("cur", t.cur)
            .put("cp1", t.cp1).put("cp2", t.cp2).put("sky", t.sky).put("toNext", t.toNext).put("count", t.isCount).put("time", t.isTime))
        val g = JSONArray()
        val grades = d.optJSONObject("grades") ?: JSONObject()
        val ks = grades.keys().asSequence().toList().sorted()
        for (k in ks) { val x = grades.optJSONObject(k) ?: continue; if (!x.optBoolean("skip")) g.put(x) }
        o.put("grades", g)
        o.put("combo", d.optInt("combo")).put("bestCombo", d.optInt("bestCombo"))
        o.put("breaks", d.optInt("breaks")).put("maxDrought", d.optInt("maxDrought"))
        o.put("idle", if (TrackingService.running) d.optLong("idle", -1) else -1)
        val ct = JSONObject().put("count", d.optInt("ctCount")).put("won", d.optBoolean("ctWon")).put("over", d.optBoolean("ctOver"))
        if (d.optLong("ctStart") > 0 && !d.optBoolean("ctOver")) ct.put("leftMs", maxOf(0L, CONTRACT_MS - (now - d.optLong("ctStart"))))
        o.put("contract", ct)
        o.put("freeLeave", freeLeave(ctx))
        o.put("contractLeave", contractLeave(ctx))
        o.put("life", life(ctx))
        o.put("titles", titlesJson(ctx))
        o.put("home", homeJson(ctx))
        return o.toString()
    }
}
