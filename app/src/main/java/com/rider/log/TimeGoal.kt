package com.rider.log

import android.content.Context
import org.json.JSONObject
import java.util.Calendar

/**
 * 시간 목표 + 금액 가리기 (2026-12-26 마스터).
 * - 실제 운행한 시간만 센다(일시 정지·퇴근 제외). 못 채운 시간은 다음 날로 넘기지 않는다.
 * - 운행은 **시작한 근무일**의 시간으로 센다 → 오전 6시를 넘겨도 퇴근할 때까지 이어진다. 돈·정산은 지금처럼 6시 기준.
 * - 목표 시간(분)은 Money 의 bossLog[날짜].tm, 계약 퇴근 표시는 bossLog[날짜].ct 에 둔다.
 * - 금액 가리기는 시간 목표인 사람만, 운행 중(일시 정지 포함)에만 듣는다. 퇴근하면 저절로 풀린다.
 */
object TimeGoal {
    private const val PREFS = "timegoal"
    const val FLOOR_MIN = 30L
    private const val CARRY_MS = 3 * 3600_000L      // 일시 정지 뒤 이 안에 다시 켜면 6시를 넘겨도 같은 근무
    private const val PAUSE_KEEP_MS = 6 * 3600_000L // 일시 정지를 '근무 중'으로 쳐 주는 시간
    const val STILL_MS = 20 * 60_000L               // 움직임도 배달 기록도 없으면 '아직 운행 중이세요?'

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    class State(val day: String, val target: Long, val doneMs: Long) {
        val targetMs = target * 60_000L
        val win = doneMs >= targetMs
        val leftMs = maxOf(0L, targetMs - doneMs)
        val doneMin = doneMs / 60_000L
        /** 남은 분은 올림: 한 분이라도 남았으면 0분으로 안 보이게 */
        val leftMin = (leftMs + 59_999L) / 60_000L
    }

    // ---------------- 상태 ----------------

    /** 목표 방식이 시간인가 (화면이 moneySetBoss 로 보낸 값. 휴무일에도 맞음) */
    fun isMode(ctx: Context): Boolean =
        try { JSONObject(Money.prefsBoss(ctx) ?: "{}").optString("mode") == "time" } catch (e: Exception) { false }

    /** 근무 중인가: 운행이 켜져 있거나, 일시 정지한 지 얼마 안 됨 */
    fun active(ctx: Context, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("active", false)) return false
        val pa = p.getLong("pausedAt", 0L)
        return if (pa > 0) now - pa < PAUSE_KEEP_MS else Db.get(ctx).openShiftId() != null
    }

    fun paused(ctx: Context, now: Long = System.currentTimeMillis()): Boolean = prefs(ctx).getLong("pausedAt", 0L) > 0 && active(ctx, now)

    fun hideOn(ctx: Context): Boolean = prefs(ctx).getBoolean("hide", false)
    fun setHide(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("hide", on).apply()

    /** 지금 금액·건수·시급을 보이거나 말하면 안 되는가 */
    fun hidden(ctx: Context): Boolean = hideOn(ctx) && isMode(ctx) && active(ctx)

    /** 지금 세고 있는 근무일: 근무 중이면 그 근무가 시작된 날, 아니면 오늘 */
    fun day(ctx: Context, now: Long = System.currentTimeMillis()): String {
        val s = prefs(ctx).getString("sess", "") ?: ""
        return if (s.isNotEmpty() && active(ctx, now)) s else Money.dayKey(now)
    }

    /** 시간 목표가 있는 날이면 지금 상태, 아니면 null */
    fun cur(ctx: Context, now: Long = System.currentTimeMillis()): State? {
        val d = day(ctx, now)
        val tm = Money.timeTarget(ctx, d)
        return if (tm <= 0) null else State(d, tm, doneMs(ctx, d, now))
    }

    private fun carried(ctx: Context, day: String): Set<String> = prefs(ctx).getStringSet("carry_$day", emptySet()) ?: emptySet()

    /** 그 근무일에 시작한 운행 시간 합 (6시를 넘긴 몫도 시작한 날 것) */
    fun doneMs(ctx: Context, day: String, now: Long = System.currentTimeMillis()): Long {
        val from = Money.dayFrom(day)
        val to = from + 24 * 3600_000L
        val mine = carried(ctx, day)
        val prev = carried(ctx, Money.dayKey(from - 3600_000L))
        var ms = 0L
        Db.get(ctx).readableDatabase.rawQuery("SELECT id, start_ts, end_ts FROM shifts WHERE start_ts >= ? AND start_ts < ?", arrayOf(from.toString(), (to + 24 * 3600_000L).toString())).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0).toString()
                val s = c.getLong(1)
                if (id in prev || (s >= to && id !in mine)) continue
                val e = minOf(if (c.isNull(2)) now else c.getLong(2), now)
                if (e > s) ms += e - s
            }
        }
        return ms
    }

    // ---------------- 시작 · 일시 정지 · 퇴근 ----------------

    /** 운행 시작(새 운행) 또는 서비스가 다시 살아남(fresh = false) */
    @Synchronized
    fun onStart(ctx: Context, shiftId: Long, startTs: Long, fresh: Boolean) {
        val p = prefs(ctx)
        val sess = p.getString("sess", "") ?: ""
        if (!fresh) {
            if (!p.getBoolean("active", false) || sess.isEmpty()) p.edit().putBoolean("active", true).putString("sess", Money.dayKey(startTs)).remove("pausedAt").apply()
            return
        }
        val today = Money.dayKey(startTs)
        val pa = p.getLong("pausedAt", 0L)
        val tm = if (sess.isEmpty()) 0L else Money.timeTarget(ctx, sess)
        val carry = p.getBoolean("active", false) && pa > 0 && startTs - pa < CARRY_MS && sess.isNotEmpty() && sess < today &&
            tm > 0 && doneMs(ctx, sess, startTs) < tm * 60_000L
        val e = p.edit().putBoolean("active", true).remove("pausedAt")
        if (carry) e.putStringSet("carry_$sess", HashSet(carried(ctx, sess)).apply { add(shiftId.toString()) })
        else e.putString("sess", today)
        // 오래된 표시 정리 (보스 기록과 같은 70일)
        val old = Money.dayKey(startTs - 70L * 24 * 3600_000L)
        for (k in p.all.keys) if ((k.startsWith("carry_") || k.startsWith("said_")) && k.substringAfter('_') < old) e.remove(k)
        e.apply()
        Money.markContract(ctx, if (carry) sess else today, false) // 다시 나왔으면 그 뒤 퇴근 때 새로 판정
    }

    fun markPause(ctx: Context) = prefs(ctx).edit().putLong("pausedAt", System.currentTimeMillis()).apply()

    /** 운행이 꺼짐. 일시 정지로 꺼진 거면 근무는 이어지는 중 */
    fun onStop(ctx: Context) {
        val pa = prefs(ctx).getLong("pausedAt", 0L)
        if (pa > 0 && System.currentTimeMillis() - pa < 60_000L) return
        finish(ctx)
    }

    /** 퇴근: 목표를 못 채웠어도 20분 계약을 끝까지 지켰으면 '계약 퇴근'으로 적고, 금액 가리기를 푼다 */
    @Synchronized
    fun finish(ctx: Context) {
        try {
            val s = cur(ctx)
            if (s != null && !s.win && Adventure.contractLeave(ctx)) Money.markContract(ctx, s.day, true)
        } catch (e: Exception) {
        }
        prefs(ctx).edit().putBoolean("active", false).remove("pausedAt").apply()
    }

    // ---------------- 음성: 절반 · 1시간 남음 · 완료 세 번만 ----------------

    @Synchronized
    private fun once(ctx: Context, day: String, k: String): Boolean {
        val p = prefs(ctx)
        val s = p.getStringSet("said_$day", emptySet()) ?: emptySet()
        if (k in s) return false
        p.edit().putStringSet("said_$day", HashSet(s).apply { add(k) }).apply()
        return true
    }

    fun firstWin(ctx: Context, s: State): Boolean = s.win && once(ctx, s.day, "tower")

    /** 지금 말할 단계 (없으면 null). 이미 한참 지난 단계는 말하지 않는다 */
    internal fun step(target: Long, doneMin: Long, win: Boolean, holding: Boolean): String? = when {
        win -> if (holding) "last" else "done"
        target >= 120 && target - doneMin in 51..60 -> "hour"
        target >= 180 && doneMin - target / 2 in 0..9 -> "half"
        else -> null
    }

    fun check(ctx: Context, holding: Boolean): String? {
        val s = cur(ctx) ?: return null
        val st = step(s.target, s.doneMin, s.win, holding) ?: return null
        // 완료를 이미 말했으면 그 뒤 새 콜을 잡아도 '이것까지만'을 다시 말하지 않음
        if (st == "last" && "done" in (prefs(ctx).getStringSet("said_${s.day}", emptySet()) ?: emptySet())) return null
        if (!once(ctx, s.day, st)) return null
        val v = mapOf("ttarget" to Secretary.dur(s.targetMs))
        return when (st) {
            "half" -> Secretary.lineOr(ctx, "t_half", v, "딱 절반 왔어요. 이제 내려가는 길이에요.")
            "hour" -> Secretary.lineOr(ctx, "t_hour", v, "한 시간 남았어요. 드라마 한 편이면 끝이에요.")
            "last" -> Secretary.lineOr(ctx, "t_last", v, "목표 시간을 채웠어요. 들고 있는 배달까지만 하면 오늘은 끝이에요.")
            else -> Secretary.lineOr(ctx, "t_done", v, "오늘 할 일을 다 하셨어요. 이제 퇴근해도 돼요.")
        }
    }

    // ---------------- 상단바 ----------------

    fun dur(min: Long): String { val h = min / 60; val m = min % 60; return if (h == 0L) "${m}분" else if (m == 0L) "${h}시간" else "${h}시간 ${m}분" }

    fun clock(ts: Long): String {
        val c = Calendar.getInstance(); c.timeInMillis = ts
        return "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private val PHRASES: List<Pair<Long, List<String>>> = listOf(
        30L to listOf("🏠 마지막 층, 퇴근이 보여요", "🏠 시트콤 한 편이면 집에 가요", "🏠 이제 정말 코앞이에요"),
        60L to listOf("📺 드라마 한 편 남음", "📺 드라마 한 편 볼 시간이면 끝", "🍗 치킨 시키고 받을 시간쯤 남았어요"),
        90L to listOf("⚽ 축구 한 경기만큼", "⚽ 전반전, 후반전이면 끝"),
        120L to listOf("🎬 영화 한 편이면 끝", "🎬 엔딩 크레딧까지 영화 한 편"),
        150L to listOf("🎬 영화 한 편 보고 조금 더", "🍿 조금 긴 영화 한 편"),
        180L to listOf("⚾ 야구 한 경기만큼", "🚄 서울에서 부산까지 기차 한 번"),
        240L to listOf("🎬 영화 두 편이면 끝", "🚗 서울에서 부산까지 운전 한 번쯤")
    )

    /** 남은 시간을 익숙한 것에 빗댄 한마디. 같은 구간 안에서는 바뀌지 않는다(seed = 날짜) */
    internal fun phrase(target: Long, doneMin: Long, leftMin: Long, seed: Int): String {
        fun pick(l: List<String>, k: Int) = l[Math.floorMod(seed * 31 + k, l.size)]
        val past = doneMin - target / 2
        return when {
            leftMin <= 0 -> "🌙 오늘 할 일 끝!"
            target >= 180 && past in 0..29 -> "🌗 딱 절반, 이제 내려가는 길"
            doneMin < FLOOR_MIN && leftMin > 240 -> "🌱 첫 층부터 천천히"
            else -> PHRASES.firstOrNull { leftMin <= it.first }?.let { pick(it.second, it.first.toInt()) }
                ?: pick(listOf("🧗 한 층씩, 급할 것 없어요", "🎧 노래 들으면서 한 층 더", "🛵 오늘도 페이스대로"), (leftMin / 60).toInt())
        }
    }

    fun title(s: State): String {
        val t = Adventure.Tower.time(s.target, s.doneMin)
        return if (s.win) "🌙 오늘 할 일 끝! · ${dur(s.doneMin)} 탔어요" else "🗼 ${t.cur} / ${t.floors}층 · ${dur(s.leftMin)} 남음"
    }

    /** 한마디 + 퇴근 예상 시각 */
    fun lead(s: State, now: Long): String =
        if (s.win) "이제 언제 들어가도 괜찮아요" else phrase(s.target, s.doneMin, s.leftMin, s.day.hashCode()) + " · ${clock(now + s.leftMs)} 퇴근 예상"

    // ---------------- 화면용 ----------------

    fun json(ctx: Context): String {
        val now = System.currentTimeMillis()
        val o = JSONObject().put("active", active(ctx, now)).put("paused", paused(ctx, now)).put("hide", hideOn(ctx)).put("hidden", hidden(ctx))
        val s = cur(ctx, now) ?: return o.toString()
        o.put("day", s.day).put("target", s.target).put("done", s.doneMs).put("left", s.leftMs).put("win", s.win)
        if (!s.win) o.put("phrase", phrase(s.target, s.doneMin, s.leftMin, s.day.hashCode()))
        return o.toString()
    }
}
