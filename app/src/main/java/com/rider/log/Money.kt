package com.rider.log

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 가계부: 새마을금고 알림 인식, 금고(카카오페이=고정비, 네이버페이=생활비, 당근페이=휴무 용돈, 현금=저축),
 * 고정비·휴무일·옮기기 계획 저장. 계산(하루 목표, 오늘의 보스, 옮길 금액)은 화면(index.html)에서 한다.
 */
object Money {
    const val PREFS = "money"
    private const val CHANNEL = "money"
    // park: 파킹통장(MG더드림박스) 전체, pkgear: 그중 장비 몫, gear: 장비 봉투(현금), cash: 저축 봉투(현금), atm/atmgear: 파킹에서 꺼내 현금 인출 대기
    val POTS = listOf("fixed", "living", "off", "cash", "park", "pkgear", "gear", "atm", "atmgear")
    /** 기본 금고 + 직접 만든 목적 금고(x1~x9) */
    fun isPot(p: String): Boolean = p in POTS || Regex("x[1-9]").matches(p)
    const val FEE_PER_CALL = 77

    // 알림 예: [출금] 5,900원 9003-2361-****-5 잔액 33,359원 11/28 23:56 씨유서초청동점
    private val RX = Regex("""\[(입금|출금|출금취소|입금취소|승인취소|취소)\]\s*([\d,]+)원\s+(\S+)\s+잔액\s*(-?[\d,]+)원\s+(\d{1,2})/(\d{1,2})\s+(\d{1,2}):(\d{2})\s*(.*)""")
    private val INCOME_RX = Regex("디비|익일|주급|배민|배달의민족|우아한|쿠팡이츠|쿠팡 이츠|요기요|바로고|생각대로|부릉|메쉬코리아|만나플러스|로지올")
    private val POT_HINT_RX = Regex("카카오페이|네이버페이|당근|토스|ATM|CD|현금|자동화기기|더드림박스|세이프박스|모으기|파킹", RegexOption.IGNORE_CASE)
    private fun parkRx(ctx: Context): Regex? {
        val n = settings(ctx).optString("parkName").trim()
        return if (n.isEmpty()) null else Regex(Regex.escape(n))
    }
    private val ATM_RX = Regex("ATM|CD|자동화|현금인출|출금기|코너|365", RegexOption.IGNORE_CASE)

    /** 가맹점 이름으로 분류 (위에서부터 먼저 맞는 것) */
    private val CATS = listOf(
        "배달음식" to Regex("배달의민족|우아한형제|쿠팡이츠|쿠팡\\s*주식회사|쿠팡\\(주\\)|요기요|땡겨요"),
        "편의점" to Regex("씨유|CU|GS25|지에스|세븐일레븐|코리아세븐|이마트24|미니스톱", RegexOption.IGNORE_CASE),
        "카페" to Regex("스타벅스|커피|카페|메가엠지씨|컴포즈|빽다방|이디야|투썸|폴바셋|할리스|공차"),
        "식당" to Regex("김밥|국밥|식당|분식|치킨|버거|맥도날드|롯데리아|맘스터치|서브웨이|반점|짬뽕|돈까스|떡볶이|순대|감자탕|냉면|한솥|본죽|도시락|국수|우동|라멘|초밥|고기|족발|보쌈|피자"),
        "마트" to Regex("이마트|홈플러스|롯데마트|다이소|코스트코|노브랜드|하나로|마트|슈퍼"),
        "쇼핑" to Regex("쿠팡|11번가|지마켓|G마켓|옥션|무신사|에이블리|올리브영|네이버쇼핑"),
        "교통·충전" to Regex("택시|카카오T|티머니|주유|충전|고고로"),
        "게임·구독" to Regex("구글|Google|애플|Apple|넷플릭스|스팀|넥슨|넷마블|엔씨|유튜브", RegexOption.IGNORE_CASE)
    )

    @Volatile
    private var ready = false

    fun db(ctx: Context): SQLiteDatabase {
        val w = Db.get(ctx).writableDatabase
        if (!ready) synchronized(this) {
            if (!ready) {
                w.execSQL("CREATE TABLE IF NOT EXISTS bills(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, amount INTEGER NOT NULL, cycle TEXT NOT NULL, day INTEGER, date TEXT, paused INTEGER NOT NULL DEFAULT 0)")
                w.execSQL("CREATE TABLE IF NOT EXISTS bill_paid(bill_id INTEGER NOT NULL, due TEXT NOT NULL, ts INTEGER NOT NULL, tx_id INTEGER, log_id INTEGER, PRIMARY KEY(bill_id, due))")
                w.execSQL("CREATE TABLE IF NOT EXISTS bank_tx(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, amount INTEGER NOT NULL, balance INTEGER, party TEXT, raw TEXT UNIQUE, target TEXT, status TEXT)")
                w.execSQL("CREATE TABLE IF NOT EXISTS pot_log(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, pot TEXT NOT NULL, amount INTEGER NOT NULL, note TEXT, tx_id INTEGER)")
                w.execSQL("CREATE TABLE IF NOT EXISTS offdays(day TEXT PRIMARY KEY, off INTEGER NOT NULL)")
                w.execSQL("CREATE TABLE IF NOT EXISTS plans(tx_id INTEGER PRIMARY KEY, json TEXT NOT NULL)")
                w.execSQL("CREATE TABLE IF NOT EXISTS party_map(party TEXT PRIMARY KEY, target TEXT NOT NULL, always INTEGER NOT NULL DEFAULT 0)")
                w.execSQL("CREATE TABLE IF NOT EXISTS bill_over(bill_id INTEGER NOT NULL, due TEXT NOT NULL, amount INTEGER, new_due TEXT, PRIMARY KEY(bill_id, due))")
                w.execSQL("CREATE TABLE IF NOT EXISTS loans(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, from_pot TEXT NOT NULL, to_pot TEXT NOT NULL, amount INTEGER NOT NULL, note TEXT)")
                try { w.execSQL("ALTER TABLE bills ADD COLUMN variable INTEGER NOT NULL DEFAULT 0") } catch (e: Exception) {}
                try { w.execSQL("ALTER TABLE bill_paid ADD COLUMN amount INTEGER") } catch (e: Exception) {}
                try { w.execSQL("ALTER TABLE bill_paid ADD COLUMN source TEXT") } catch (e: Exception) {}
                w.execSQL("CREATE INDEX IF NOT EXISTS idx_bank_ts ON bank_tx(ts)")
                w.execSQL("CREATE INDEX IF NOT EXISTS idx_pot_ts ON pot_log(ts)")
                // 쿠팡이츠 결제는 '쿠팡 주식회사'로 찍힘 → 쇼핑으로 잘못 잡힌 것 바로잡기
                try {
                    w.execSQL("UPDATE bank_tx SET target='cat:배달음식' WHERE kind='out' AND target='cat:쇼핑' AND REPLACE(party,' ','') LIKE '%쿠팡주식회사%'")
                    w.execSQL("UPDATE party_map SET target='cat:배달음식' WHERE target='cat:쇼핑' AND REPLACE(party,' ','') LIKE '%쿠팡주식회사%'")
                } catch (e: Exception) {}
                ready = true
            }
        }
        seed(ctx, w)
        return w
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 처음 한 번: 시작 날짜 기록 */
    private fun seed(ctx: Context, w: SQLiteDatabase) {
        val p = prefs(ctx)
        if (p.getBoolean("seeded", false)) return
        p.edit().putBoolean("seeded", true).putString("start", dayKey(System.currentTimeMillis())).apply()
        // 고정비는 처음엔 비어 있음: 고정비 탭에서 직접 추가
    }

    // ---------------- 날짜 ----------------

    fun dayKey(ts: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date(Game.dayStart(ts)))

    private fun keyToCal(k: String): Calendar {
        val p = k.split("-").map { it.toInt() }
        val c = Calendar.getInstance()
        c.set(p[0], p[1] - 1, p[2], 6, 0, 0); c.set(Calendar.MILLISECOND, 0)
        return c
    }

    private fun calKey(c: Calendar): String = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(c.time)

    // ---------------- 설정 ----------------

    fun settings(ctx: Context): JSONObject {
        val d = JSONObject()
            .put("living", 20000).put("workSpend", 20000)
            .put("offBase", 30000).put("offBonus", 50000).put("stable", 110000).put("gearCap", 300000)
            .put("offWeekdays", JSONArray())
            .put("saveSteps", JSONArray(listOf(5000, 10000, 15000, 20000, 30000)))
            .put("streakUp", 5)
        // 금고 이름(돈이 실제로 있는 곳), 꺼 둔 금고, 직접 만든 목적 금고, 통장 이름, 저축 방식
        if (BuildConfig.SHARE) {
            d.put("potApps", JSONObject().put("fixed", "금고1").put("living", "금고2").put("off", "금고3").put("cash", "금고4"))
            d.put("bankName", "내 통장").put("saveMode", "pot").put("parkName", "").put("setupDone", false)
        } else {
            d.put("potApps", JSONObject().put("fixed", "카카오페이").put("living", "네이버페이").put("off", "당근페이").put("cash", "현금"))
            d.put("bankName", "새마을금고").put("saveMode", "park").put("parkName", "더드림박스").put("setupDone", true)
        }
        d.put("potOff", JSONArray()).put("extraPots", JSONArray())
        val s = prefs(ctx).getString("settings", null) ?: return d
        try {
            val j = JSONObject(s)
            for (k in j.keys()) d.put(k, j.get(k))
        } catch (e: Exception) {
        }
        return d
    }

    fun setSettings(ctx: Context, json: String) {
        val cur = settings(ctx)
        val j = JSONObject(json)
        for (k in j.keys()) cur.put(k, j.get(k))
        prefs(ctx).edit().putString("settings", cur.toString()).apply()
    }

    fun isOff(ctx: Context, day: String, s: JSONObject = settings(ctx)): Boolean {
        db(ctx).rawQuery("SELECT off FROM offdays WHERE day=?", arrayOf(day)).use { c -> if (c.moveToFirst()) return c.getInt(0) == 1 }
        val dow = keyToCal(day).get(Calendar.DAY_OF_WEEK) - 1
        val arr = s.optJSONArray("offWeekdays") ?: return false
        for (i in 0 until arr.length()) if (arr.optInt(i, -1) == dow) return true
        return false
    }

    /** state: off(휴무) / work(근무) / auto(요일 설정대로) */
    fun setOff(ctx: Context, day: String, state: String) {
        val d = db(ctx)
        if (state == "auto") d.delete("offdays", "day=?", arrayOf(day))
        else {
            val cv = ContentValues()
            cv.put("day", day); cv.put("off", if (state == "off") 1 else 0)
            d.insertWithOnConflict("offdays", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    // ---------------- 금고 ----------------

    private fun scalar(d: SQLiteDatabase, sql: String, vararg a: String): Long {
        d.rawQuery(sql, arrayOf(*a)).use { c -> return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
    }

    fun potBalance(ctx: Context, pot: String): Long = scalar(db(ctx), "SELECT SUM(amount) FROM pot_log WHERE pot=?", pot)

    fun addPot(ctx: Context, pot: String, amount: Int, note: String, txId: Long? = null, ts: Long = System.currentTimeMillis()): Long {
        if (!isPot(pot) || amount == 0) return -1
        val cv = ContentValues()
        cv.put("ts", ts); cv.put("pot", pot); cv.put("amount", amount); cv.put("note", note.take(40))
        if (txId != null) cv.put("tx_id", txId)
        return db(ctx).insert("pot_log", null, cv)
    }

    /** 금고 잔액을 실제 잔액에 맞춤 */
    fun setPotBalance(ctx: Context, pot: String, balance: Int) {
        val diff = balance - potBalance(ctx, pot)
        if (diff != 0L) addPot(ctx, pot, diff.toInt(), if (diff < 0 && (pot == "living" || pot == "off")) "사용 (잔액 맞춤)" else "잔액 맞춤")
    }

    fun deletePotLog(ctx: Context, id: Long) {
        db(ctx).delete("pot_log", "id=? AND tx_id IS NULL", arrayOf(id.toString()))
    }

    /**
     * 지난 날의 생활비·휴무 용돈을 금고에서 빼 둠 (그날 쓴 것으로 봄).
     * 생활비는 매일, 휴무 용돈은 휴무일에만. 금고에 있는 만큼만 뺀다.
     */
    @Synchronized
    fun consumeDaily(ctx: Context) {
        if (BuildConfig.SHARE) return // 지인용: 금고·생활비 소진 없음
        val p = prefs(ctx)
        val today = dayKey(System.currentTimeMillis())
        val from = p.getString("consumed", null)
        if (from == null) {
            p.edit().putString("consumed", today).apply(); return
        }
        if (from >= today) return
        val s = settings(ctx)
        val living = s.optInt("living", 20000)
        val offMax = s.optInt("offBonus", 50000)
        val c = keyToCal(from)
        var guard = 0
        while (calKey(c) < today && guard++ < 62) {
            val k = calKey(c)
            val md = "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}"
            val end = c.timeInMillis + 24 * 3600_000L - 60_000L
            val lb = potBalance(ctx, "living")
            val la = minOf(lb, living.toLong()).toInt()
            if (la > 0) addPot(ctx, "living", -la, "$md 생활비", ts = end)
            if (isOff(ctx, k, s)) {
                val ob = potBalance(ctx, "off")
                val oa = minOf(ob, offMax.toLong()).toInt()
                if (oa > 0) addPot(ctx, "off", -oa, "$md 휴무 용돈", ts = end)
            }
            c.add(Calendar.DAY_OF_MONTH, 1)
        }
        p.edit().putString("consumed", today).apply()
    }

    // ---------------- 고정비 ----------------

    fun saveBill(ctx: Context, json: String): Long {
        val j = JSONObject(json)
        val cv = ContentValues()
        cv.put("name", j.optString("name", "고정비").take(30))
        cv.put("amount", j.optInt("amount", 0))
        cv.put("cycle", j.optString("cycle", "month"))
        if (j.has("day") && !j.isNull("day")) cv.put("day", j.optInt("day")) else cv.putNull("day")
        if (j.has("date") && !j.isNull("date")) cv.put("date", j.optString("date")) else cv.putNull("date")
        cv.put("paused", if (j.optBoolean("paused", false)) 1 else 0)
        cv.put("variable", if (j.optBoolean("variable", false)) 1 else 0)
        val id = j.optLong("id", 0L)
        val d = db(ctx)
        return if (id > 0) {
            d.update("bills", cv, "id=?", arrayOf(id.toString())); id
        } else d.insert("bills", null, cv)
    }

    fun deleteBill(ctx: Context, id: Long) {
        val d = db(ctx)
        d.delete("bills", "id=?", arrayOf(id.toString()))
        d.delete("bill_over", "bill_id=?", arrayOf(id.toString()))
    }

    /** 이번 회차만 금액·날짜 바꾸기 (due = 원래 날짜) */
    fun setOver(ctx: Context, id: Long, due: String, amount: Int?, newDue: String?) {
        val cv = ContentValues()
        cv.put("bill_id", id); cv.put("due", due)
        if (amount != null) cv.put("amount", amount) else cv.putNull("amount")
        if (!newDue.isNullOrBlank() && newDue != due) cv.put("new_due", newDue) else cv.putNull("new_due")
        db(ctx).insertWithOnConflict("bill_over", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearOver(ctx: Context, id: Long, due: String) {
        db(ctx).delete("bill_over", "bill_id=? AND due=?", arrayOf(id.toString(), due))
    }

    fun setPaused(ctx: Context, id: Long, paused: Boolean) {
        val cv = ContentValues()
        cv.put("paused", if (paused) 1 else 0)
        db(ctx).update("bills", cv, "id=?", arrayOf(id.toString()))
    }

    private fun billInfo(d: SQLiteDatabase, id: Long): Pair<String, Int>? {
        d.rawQuery("SELECT name, amount FROM bills WHERE id=?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) Pair(c.getString(0), c.getInt(1)) else null
        }
    }

    /** 냈어요. fromPot 이면 고정비 금고(카카오페이)에서 빠진 것으로 기록 */
    fun billPaid(ctx: Context, id: Long, due: String, fromPot: Boolean, txId: Long? = null) =
        billPay(ctx, id, due, if (fromPot) "fixed" else "mg", null, txId)

    /** 납부: source 는 돈이 실제로 나간 곳 (fixed/living/off/cash 금고, 또는 mg=새마을금고) */
    fun billPay(ctx: Context, id: Long, due: String, source: String, amount: Int?, txId: Long? = null) {
        val d = db(ctx)
        val b = billInfo(d, id) ?: return
        billUnpaid(ctx, id, due)
        val amt = amount ?: b.second
        var logId: Long? = null
        if (isPot(source)) logId = addPot(ctx, source, -amt, "${b.first} 납부")
        val cv = ContentValues()
        cv.put("bill_id", id); cv.put("due", due); cv.put("ts", System.currentTimeMillis())
        cv.put("amount", amt); cv.put("source", source)
        if (txId != null) cv.put("tx_id", txId)
        if (logId != null && logId > 0) cv.put("log_id", logId)
        d.insertWithOnConflict("bill_paid", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun billUnpaid(ctx: Context, id: Long, due: String) {
        val d = db(ctx)
        d.rawQuery("SELECT log_id FROM bill_paid WHERE bill_id=? AND due=?", arrayOf(id.toString(), due)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) d.delete("pot_log", "id=?", arrayOf(c.getLong(0).toString()))
        }
        d.delete("bill_paid", "bill_id=? AND due=?", arrayOf(id.toString(), due))
    }

    // ---------------- 금고끼리 옮기기 · 내부 대출 ----------------

    fun transfer(ctx: Context, from: String, to: String, amount: Int, note: String) {
        if (!isPot(from) || !isPot(to) || from == to || amount <= 0) return
        val now = System.currentTimeMillis()
        addPot(ctx, from, -amount, note, ts = now)
        addPot(ctx, to, amount, note, ts = now)
    }

    /** from 금고에서 to 금고로 빌림. 나중에 from 금고로 들어오는 돈이 먼저 갚는 데 쓰인 걸로 계산됨 */
    fun loan(ctx: Context, from: String, to: String, amount: Int, note: String) {
        if (!isPot(from) || !isPot(to) || from == to || amount <= 0) return
        val cv = ContentValues()
        cv.put("ts", System.currentTimeMillis()); cv.put("from_pot", from); cv.put("to_pot", to); cv.put("amount", amount); cv.put("note", note.take(40))
        db(ctx).insert("loans", null, cv)
        transfer(ctx, from, to, amount, "대출 · " + note.take(30))
    }

    fun deleteLoan(ctx: Context, id: Long) {
        db(ctx).delete("loans", "id=?", arrayOf(id.toString()))
    }

    /** 주간 잔액 점검 완료 (경험치 보상용 횟수) */
    fun checkDone(ctx: Context) {
        val p = prefs(ctx)
        p.edit().putInt("checks", p.getInt("checks", 0) + 1).putString("lastCheck", dayKey(System.currentTimeMillis())).apply()
    }

    fun checkXp(ctx: Context): Long = prefs(ctx).getInt("checks", 0) * 2000L

    // ---------------- 은행 알림 ----------------

    class Parsed(val kind: String, val amount: Int, val balance: Int, val ts: Long, val party: String, val raw: String, val cancel: Boolean = false)

    fun parse(text: String, now: Long = System.currentTimeMillis()): Parsed? {
        val t = text.replace(Regex("\\s+"), " ").trim()
        val m = RX.find(t) ?: return null
        val g = m.groupValues
        // 출금취소(카드 결제 취소·환불)는 돈이 들어온 것, 입금취소는 나간 것
        val cancel = g[1].contains("취소")
        val kind = if (g[1] == "입금" || (cancel && g[1] != "입금취소")) "in" else "out"
        val amount = g[2].replace(",", "").toIntOrNull() ?: return null
        val balance = g[4].replace(",", "").toIntOrNull() ?: 0
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        val mon = g[5].toInt()
        val year = if (mon > cal.get(Calendar.MONTH) + 2) cal.get(Calendar.YEAR) - 1 else cal.get(Calendar.YEAR)
        cal.set(year, mon - 1, g[6].toInt(), g[7].toInt(), g[8].toInt(), 0)
        cal.set(Calendar.MILLISECOND, 0)
        return Parsed(kind, amount, balance, cal.timeInMillis, g[9].trim(), m.value, cancel)
    }

    // ---- 다른 은행 알림 (형식이 은행마다 달라서 입금/출금, 금액, 잔액, 보낸·받는 사람을 골라냄) ----
    private val G_KIND = Regex("입금취소|출금취소|결제취소|승인취소|입금|출금|지급|결제|승인|송금|이체|받았|보냈|사용")
    private val G_AMT = Regex("(잔액|잔고|이용가능)?\\s*:?\\s*(-?\\d{1,3}(?:,\\d{3})+|-?\\d{1,9})\\s*원")
    private val G_NOISE = Regex("\\[[^\\]]*\\]|\\d{1,2}/\\d{1,2}|\\d{1,2}:\\d{2}(:\\d{2})?|[\\d*\\-]{4,}|[\\d,]+\\s*원|\\d{1,3}(?:,\\d{3})+|입금취소|출금취소|결제취소|승인취소|입금|출금|지급|결제|승인|송금|이체|받았어요|보냈어요|받았|보냈|잔액|잔고|이용가능|알림|입출금|통장|계좌|고객님|님|→|->|[|:·•()]")

    fun parseGeneric(title: String, text: String, postTime: Long): Parsed? {
        val t = ("$title $text").replace(Regex("\\s+"), " ").trim()
        val k = G_KIND.find(t) ?: return null
        val w = k.value
        val cancel = w.endsWith("취소")
        val kind = when {
            w == "입금취소" -> "out"
            cancel -> "in"
            w == "입금" || w == "받았" -> "in"
            else -> "out"
        }
        var amount: Int? = null; var balance: Int? = null
        for (m in G_AMT.findAll(t)) {
            val v = m.groupValues[2].replace(",", "").toIntOrNull() ?: continue
            if (m.groupValues[1].isNotEmpty()) { if (balance == null) balance = v } else if (amount == null) amount = kotlin.math.abs(v)
        }
        // "입금 150,000 잔액1,234,567" 처럼 '원'이 없는 형식
        if (amount == null) Regex("(?:입금|출금|지급|결제|승인|송금|이체)\\s*(\\d{1,3}(?:,\\d{3})+|\\d{1,9})").find(t)?.let { amount = it.groupValues[1].replace(",", "").toIntOrNull() }
        if (balance == null) Regex("(?:잔액|잔고)\\s*:?\\s*(-?\\d{1,3}(?:,\\d{3})+|-?\\d{1,9})").find(t)?.let { balance = it.groupValues[1].replace(",", "").toIntOrNull() }
        if (amount == null || amount == 0) return null
        val party = G_NOISE.replace(text, " ").replace(Regex("\\s+"), " ").trim().split(" ").filter { it.length >= 2 && !Regex("\\d+").matches(it) }.take(3).joinToString(" ").take(40)
        val minute = postTime / 60_000L
        return Parsed(kind, amount!!, balance ?: Int.MIN_VALUE, postTime, party, "$t @$minute", cancel)
    }

    /** 새마을금고가 아닌 은행 알림 */
    @Synchronized
    fun ingestGeneric(ctx: Context, title: String, text: String, postTime: Long): Long {
        var p = parseGeneric(title, text, postTime) ?: return -1
        val d = db(ctx)
        if (p.balance == Int.MIN_VALUE) {
            // 잔액이 안 적힌 알림: 직전 잔액에서 더하고 뺌
            var last = 0L
            d.rawQuery("SELECT balance FROM bank_tx ORDER BY ts DESC, id DESC LIMIT 1", null).use { c -> if (c.moveToFirst()) last = c.getLong(0) }
            val bal = (last + if (p.kind == "in") p.amount else -p.amount).toInt()
            p = Parsed(p.kind, p.amount, bal, p.ts, p.party, p.raw, p.cancel)
        }
        val cv = ContentValues()
        cv.put("ts", p.ts); cv.put("kind", p.kind); cv.put("amount", p.amount); cv.put("balance", p.balance)
        cv.put("party", p.party); cv.put("raw", p.raw)
        val id = d.insertWithOnConflict("bank_tx", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (id <= 0) return -1
        classify(ctx, id, p)
        return id
    }

    /** 알림 한 줄을 받아 저장·분류. 새로 저장했으면 id, 이미 있던 거면 -1 */
    @Synchronized
    fun ingest(ctx: Context, text: String): Long {
        val p = parse(text) ?: return -1
        val d = db(ctx)
        val cv = ContentValues()
        cv.put("ts", p.ts); cv.put("kind", p.kind); cv.put("amount", p.amount); cv.put("balance", p.balance)
        cv.put("party", p.party); cv.put("raw", p.raw)
        val id = d.insertWithOnConflict("bank_tx", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (id <= 0) return -1
        classify(ctx, id, p)
        return id
    }

    private fun mapOf(d: SQLiteDatabase, party: String): Pair<String, Boolean>? {
        if (party.isBlank()) return null
        d.rawQuery("SELECT target, always FROM party_map WHERE party=?", arrayOf(party)).use { c ->
            return if (c.moveToFirst()) Pair(c.getString(0), c.getInt(1) == 1) else null
        }
    }

    private fun learn(d: SQLiteDatabase, party: String, target: String, always: Boolean) {
        if (party.isBlank()) return
        val cv = ContentValues()
        cv.put("party", party); cv.put("target", target); cv.put("always", if (always) 1 else 0)
        d.insertWithOnConflict("party_map", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun categoryOf(party: String): String? = CATS.firstOrNull { it.second.containsMatchIn(party) }?.first

    private fun classify(ctx: Context, id: Long, p: Parsed) {
        val d = db(ctx)
        if (p.cancel) {
            // 취소: 7일 안에 같은 금액의 반대 방향 거래가 있으면 둘 다 '취소된 결제'(논외)
            val opp = if (p.kind == "in") "out" else "in"
            var orig = -1L
            d.rawQuery(
                "SELECT id FROM bank_tx WHERE kind=? AND amount=? AND id<>? AND ts>=? AND (target IS NULL OR target<>'void') ORDER BY (party=?) DESC, ts DESC LIMIT 1",
                arrayOf(opp, p.amount.toString(), id.toString(), (p.ts - 7 * 24 * 3600_000L).toString(), p.party)
            ).use { c -> if (c.moveToFirst()) orig = c.getLong(0) }
            val cv = ContentValues()
            cv.put("target", "void"); cv.put("status", "auto")
            d.update("bank_tx", cv, "id=?", arrayOf(id.toString()))
            applyTarget(ctx, id, "void", "auto")
            if (orig > 0) {
                d.update("bank_tx", cv, "id=?", arrayOf(orig.toString()))
                applyTarget(ctx, orig, "void", "auto")
            }
            return
        }
        var target: String
        var status: String
        val mapped = mapOf(d, p.party)
        if (p.kind == "in") {
            when {
                INCOME_RX.containsMatchIn(p.party) -> { target = "income"; status = "auto" }
                parkRx(ctx)?.containsMatchIn(p.party) == true -> { target = "parkout"; status = "auto" }
                takePassExpect(ctx, p.amount, System.currentTimeMillis()) -> { target = "in:pass"; status = "auto" }
                mapped != null && mapped.second -> { target = mapped.first; status = "auto" }
                mapped != null && (mapped.first.startsWith("potback:") || mapped.first.startsWith("in:")) -> { target = mapped.first; status = "ask" }
                else -> { target = "in:free"; status = "ask" }
            }
        } else {
            val prx = parkRx(ctx)
            val park = prx != null && prx.containsMatchIn(p.party)
            val atmWait = potBalance(ctx, "atm")
            val pot = if (park) (matchPendingMove(ctx, p.amount, "park") ?: "park") else matchPendingMove(ctx, p.amount)
            if (park && pot == "park" && !lastMatchWasPlan) addSaveLog(ctx, p.amount, true, 0)
            when {
                !park && atmWait > 0 && p.amount <= atmWait && (ATM_RX.containsMatchIn(p.party) || (p.amount % 10000 == 0 && categoryOf(p.party) == null)) -> { target = "atmout"; status = "auto" }
                pot == null && passPending(d, p.amount) -> { target = "out:pass"; status = "auto" }
                pot != null -> {
                    target = "pot:$pot"; status = "auto"
                    if (mapped == null || !mapped.second) learn(d, p.party, "pot:$pot", false)
                }
                mapped != null && mapped.second -> { target = mapped.first; status = "auto" }
                mapped != null && mapped.first.startsWith("pot:") -> { target = mapped.first; status = "ask" }
                mapped != null && mapped.first.startsWith("cat:") -> { target = mapped.first; status = "auto" }
                else -> {
                    val cat = categoryOf(p.party)
                    if (cat != null && !POT_HINT_RX.containsMatchIn(p.party)) { target = "cat:$cat"; status = "auto" }
                    else { target = "cat:기타"; status = "ask" }
                }
            }
        }
        val cv = ContentValues()
        cv.put("target", target); cv.put("status", status)
        d.update("bank_tx", cv, "id=?", arrayOf(id.toString()))
        applyTarget(ctx, id, target, status)
        if (p.kind == "in" && target == "income") notifyIncome(ctx, p.amount)
        else if (p.kind == "in" && status == "ask") notifyIncome(ctx, p.amount, p.party)
    }

    /** 분류에 따라 금고 기록을 맞춤 (기존 기록은 지우고 다시) */
    private fun applyTarget(ctx: Context, id: Long, target: String, status: String) {
        val d = db(ctx)
        d.delete("pot_log", "tx_id=?", arrayOf(id.toString()))
        d.delete("loans", "note=?", arrayOf("새마을금고로 빌림 #$id"))
        d.rawQuery("SELECT bill_id, due FROM bill_paid WHERE tx_id=?", arrayOf(id.toString())).use { c ->
            val rows = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) rows.add(Pair(c.getLong(0), c.getString(1)))
            for (r in rows) billUnpaid(ctx, r.first, r.second)
        }
        if (status == "ask") return // 확인 전에는 금고에 반영하지 않음
        var amount = 0
        var ts = System.currentTimeMillis()
        d.rawQuery("SELECT amount, ts FROM bank_tx WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) { amount = c.getInt(0); ts = c.getLong(1) }
        }
        when {
            target.startsWith("pot:") -> addPot(ctx, target.substring(4), amount, "새마을금고에서 옮김", id, ts)
            target.startsWith("potback:") -> addPot(ctx, target.substring(8), -amount, "새마을금고로 되돌림", id, ts)
            target.startsWith("potloan:") -> {
                // 금고 → 새마을금고로 빌려 옴: 금고에서 빼고, 다음 정산 때 그 금고에 먼저 갚도록 빚으로 남김
                val pot = target.substring(8)
                if (isPot(pot)) {
                    addPot(ctx, pot, -amount, "대출 · 새마을금고로 빌려 감", id, ts)
                    val cv = ContentValues()
                    cv.put("ts", ts); cv.put("from_pot", pot); cv.put("to_pot", "mg"); cv.put("amount", amount); cv.put("note", "새마을금고로 빌림 #$id")
                    d.insert("loans", null, cv)
                }
            }
            target == "parkout" -> {
                // 파킹통장 → 쓰는 통장: 현금으로 뽑을 돈. 장비 몫은 비율대로 같이 따라옴
                val park = potBalance(ctx, "park"); val pg = potBalance(ctx, "pkgear")
                val g = if (park > 0) minOf(pg, Math.round(amount.toDouble() * pg / park)).toInt() else 0
                addPot(ctx, "park", -amount, "파킹통장에서 꺼냄", id, ts)
                if (g > 0) { addPot(ctx, "pkgear", -g, "파킹통장에서 꺼냄 (장비)", id, ts); addPot(ctx, "atmgear", g, "현금 인출 대기 (장비)", id, ts) }
                addPot(ctx, "atm", amount, "현금 인출 대기", id, ts)
            }
            target == "atmout" -> {
                // 현금 인출: 봉투로 (장비 몫은 비율대로 장비 봉투)
                val atm = potBalance(ctx, "atm"); val ag = potBalance(ctx, "atmgear")
                val g = if (atm > 0) minOf(ag, Math.round(amount.toDouble() * ag / atm)).toInt() else 0
                addPot(ctx, "atm", -amount, "현금으로 뽑음", id, ts)
                if (g > 0) { addPot(ctx, "atmgear", -g, "현금으로 뽑음 (장비)", id, ts); addPot(ctx, "gear", g, "장비 봉투에 넣음", id, ts) }
                addPot(ctx, "cash", amount - g, "저축 봉투에 넣음", id, ts)
            }
            target == "env:gear" -> addPot(ctx, "gear", -amount, "장비 봉투에서 꺼냄", id, ts)
            target == "env:emg" -> addPot(ctx, "cash", -amount, "비상금에서 꺼냄", id, ts)
            target == "env:wish" -> addPot(ctx, "cash", -amount, "위시 몫에서 꺼냄", id, ts)
            target.startsWith("bill:") -> {
                val p = target.split(":")
                if (p.size >= 3) billPay(ctx, p[1].toLong(), p[2], "mg", amount, id)
            }
        }
    }

    /** 화면에서 분류를 고르거나 확인했을 때 */
    fun assign(ctx: Context, id: Long, target: String, remember: Boolean) {
        val d = db(ctx)
        var party = ""
        d.rawQuery("SELECT party FROM bank_tx WHERE id=?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) party = c.getString(0) ?: "" }
        val cv = ContentValues()
        cv.put("target", target); cv.put("status", "ok")
        d.update("bank_tx", cv, "id=?", arrayOf(id.toString()))
        applyTarget(ctx, id, target, "ok")
        if (target.startsWith("pot:")) linkMove(ctx, id, target.substring(4))
        if (target == "in:pass" || target.startsWith("env:")) relinkPassOuts(d, id)
        if (remember) {
            val t = if (target.startsWith("bill:")) target.split(":").take(2).joinToString(":") else target
            learn(d, party, t, !t.startsWith("bill:"))
        } else if (target.startsWith("pot:") || target.startsWith("potback:")) {
            learn(d, party, target, false)
        }
    }

/** 입금을 나중에 '바로 나갈 돈'으로 정했을 때: 그 뒤 3시간 안에 이미 나가서 자동 분류된 결제를
     *  받은 돈만큼(시간 순서대로) '바로 나갈 돈'으로 바꿈. 예: 네이버페이 2만 + 카카오페이 1.1만 받고 쿠팡 3.1만 결제 */
    private fun relinkPassOuts(d: SQLiteDatabase, id: Long) {
        var t0 = 0L
        d.rawQuery("SELECT ts FROM bank_tx WHERE id=?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) t0 = c.getLong(0) }
        if (t0 == 0L) return
        val from = (t0 - 3 * 3600_000L).toString()
        val to = (t0 + 3 * 3600_000L).toString()
        var pool = scalar(d, "SELECT SUM(amount) FROM bank_tx WHERE kind='in' AND (target='in:pass' OR target LIKE 'env:%') AND ts>=? AND ts<=?", from, to) -
            scalar(d, "SELECT SUM(amount) FROM bank_tx WHERE kind='out' AND target='out:pass' AND ts>=? AND ts<=?", t0.toString(), to)
        if (pool <= 0) return
        val ids = ArrayList<Pair<Long, Int>>()
        d.rawQuery("SELECT id, amount FROM bank_tx WHERE kind='out' AND status='auto' AND target LIKE 'cat:%' AND ts>=? AND ts<=? ORDER BY ts, id",
            arrayOf((t0 - 10 * 60_000L).toString(), to)).use { c -> while (c.moveToNext()) ids.add(Pair(c.getLong(0), c.getInt(1))) }
        for ((oid, amt) in ids) {
            if (amt > pool) continue
            val cv = ContentValues()
            cv.put("target", "out:pass"); cv.put("status", "auto")
            d.update("bank_tx", cv, "id=?", arrayOf(oid.toString()))
            pool -= amt
            if (pool <= 0) break
        }
    }

    /** '바로 나갈 돈'으로 받은 금액과 같은 금액이 아직 안 나갔으면 true */
    private fun passPending(d: SQLiteDatabase, amount: Int): Boolean {
        val since = (System.currentTimeMillis() - 7 * 24 * 3600_000L).toString()
        val a = amount.toString()
        val ins = scalar(d, "SELECT COUNT(*) FROM bank_tx WHERE kind='in' AND target='in:pass' AND amount=? AND ts>=?", a, since)
        val outs = scalar(d, "SELECT COUNT(*) FROM bank_tx WHERE kind='out' AND target='out:pass' AND amount=? AND ts>=?", a, since)
        if (ins > outs) return true
        // 옮긴 금액보다 조금 적게 결제한 경우 (예: 15,000원 옮기고 13,900원 결제): 3시간 안, 남은 금액 이하
        val s3 = (System.currentTimeMillis() - 3 * 3600_000L).toString()
        val inSum = scalar(d, "SELECT SUM(amount) FROM bank_tx WHERE kind='in' AND target='in:pass' AND ts>=?", s3)
        val outSum = scalar(d, "SELECT SUM(amount) FROM bank_tx WHERE kind='out' AND target='out:pass' AND ts>=?", s3)
        return inSum > 0 && amount <= inSum - outSum
    }

    // ---------------- 옮기기 계획 ----------------

    fun savePlan(ctx: Context, txId: Long, json: String) {
        val cv = ContentValues()
        cv.put("tx_id", txId); cv.put("json", json)
        db(ctx).insertWithOnConflict("plans", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** 기타 입금 처리를 바꿨을 때 계획을 새로 씀 */
    fun replan(ctx: Context, txId: Long, json: String) {
        val cv = ContentValues()
        cv.put("tx_id", txId); cv.put("json", json)
        db(ctx).insertWithOnConflict("plans", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun recentPlans(d: SQLiteDatabase): List<Pair<Long, JSONArray>> {
        val out = ArrayList<Pair<Long, JSONArray>>()
        val since = System.currentTimeMillis() - 7 * 24 * 3600_000L
        d.rawQuery("SELECT p.tx_id, p.json FROM plans p JOIN bank_tx t ON t.id = p.tx_id WHERE t.ts >= ? ORDER BY t.ts", arrayOf(since.toString())).use { c ->
            while (c.moveToNext()) try { out.add(Pair(c.getLong(0), JSONArray(c.getString(1)))) } catch (e: Exception) {}
        }
        return out
    }

    private fun writePlan(d: SQLiteDatabase, txId: Long, arr: JSONArray) {
        val cv = ContentValues()
        cv.put("json", arr.toString())
        d.update("plans", cv, "tx_id=?", arrayOf(txId.toString()))
    }

    /** 안 옮긴(또는 직접 체크만 한) 계획 중 금액이 딱 맞는 게 있으면 그 금고 */
    private var lastMatchWasPlan = false
    private fun matchPendingMove(ctx: Context, amount: Int, onlyPot: String? = null): String? {
        val d = db(ctx)
        lastMatchWasPlan = false
        for ((txId, arr) in recentPlans(d)) {
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val done = m.optInt("done", 0)
                if (done == 1 || done == 3 || m.optInt("amount") != amount) continue
                if (onlyPot != null && m.optString("pot") != onlyPot) continue
                lastMatchWasPlan = true
                if (done == 2 && m.has("log")) d.delete("pot_log", "id=?", arrayOf(m.getLong("log").toString()))
                m.put("done", 1); m.remove("log")
                noteSave(ctx, m)
                writePlan(d, txId, arr)
                return m.optString("pot")
            }
        }
        return null
    }

    /** 직접 분류한 이체를 그 금고의 남은 계획에 연결 */
    private fun linkMove(ctx: Context, id: Long, pot: String) {
        val d = db(ctx)
        for ((txId, arr) in recentPlans(d)) {
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                if (m.optInt("done", 0) == 1 || m.optInt("done", 0) == 3 || m.optString("pot") != pot) continue
                if (m.optInt("done", 0) == 2 && m.has("log")) d.delete("pot_log", "id=?", arrayOf(m.getLong("log").toString()))
                m.put("done", 1); m.remove("log")
                noteSave(ctx, m)
                writePlan(d, txId, arr)
                return
            }
        }
    }

    /** 알림을 못 받았을 때 '옮겼어요'로 직접 체크 (나중에 알림이 오면 자동으로 합쳐짐) */
    fun moveDone(ctx: Context, txId: Long, idx: Int) {
        val d = db(ctx)
        for ((tid, arr) in recentPlans(d)) {
            if (tid != txId || idx >= arr.length()) continue
            val m = arr.getJSONObject(idx)
            if (m.optInt("done", 0) != 0) return
            val log = addPot(ctx, m.optString("pot"), m.optInt("amount"), if (m.optInt("save", 0) == 1) "흑자 저축 (현금)" else "직접 옮김 체크")
            m.put("done", 2); m.put("log", log)
            noteSave(ctx, m)
            writePlan(d, tid, arr)
        }
    }

    /** 흑자 저축을 이번엔 건너뜀 ('나중에'): 연속 저축이 끊기고, 그 돈은 새마을금고에 그대로 */
    fun moveSkip(ctx: Context, txId: Long, idx: Int) {
        val d = db(ctx)
        for ((tid, arr) in recentPlans(d)) {
            if (tid != txId || idx >= arr.length()) continue
            val m = arr.getJSONObject(idx)
            if (m.optInt("done", 0) != 0) return
            m.put("done", 3)
            if (m.optInt("save", 0) == 1) addSaveLog(ctx, m.optInt("amount") - m.optInt("gear", 0), false, m.optInt("gear", 0))
            writePlan(d, tid, arr)
        }
    }

    /** 흑자 저축 이동이 끝났으면 저축 기록에 한 번만 남김 */
    private fun noteSave(ctx: Context, m: JSONObject) {
        if (m.optInt("save", 0) != 1 || m.optInt("saved", 0) == 1) return
        m.put("saved", 1)
        val g = m.optInt("gear", 0)
        if (g > 0 && m.optString("pot") == "park") addPot(ctx, "pkgear", g, "파킹통장 장비 몫")
        if (g > 0 && m.optString("pot") == "cash") { addPot(ctx, "cash", -g, "장비비 몫 (저축 금고 안)"); addPot(ctx, "gear", g, "장비비 (저축 금고 안)") }
        addSaveLog(ctx, m.optInt("amount") - g, true, g)
    }

    /** 저축 기록: [{d: 날짜, a: 금액, ok: 저축함/건너뜀, ts}] (최근 400개) */
    private fun addSaveLog(ctx: Context, amount: Int, ok: Boolean, gear: Int = 0, kind: String? = null) {
        val p = prefs(ctx)
        val arr = try { JSONArray(p.getString("saveLog", "[]")) } catch (e: Exception) { JSONArray() }
        val now = System.currentTimeMillis()
        val o = JSONObject().put("d", dayKey(now)).put("a", amount).put("ok", ok).put("ts", now)
        if (gear > 0) o.put("g", gear)
        if (kind != null) o.put("k", kind)
        arr.put(o)
        val out = JSONArray()
        for (i in maxOf(0, arr.length() - 400) until arr.length()) out.put(arr.get(i))
        p.edit().putString("saveLog", out.toString()).apply()
    }

    /** 파킹에서 꺼낸 돈을 현금으로 뽑았다고 직접 체크 (ATM 알림이 안 잡혔을 때) */
    fun atmDone(ctx: Context, amount: Int) {
        val atm = potBalance(ctx, "atm"); val ag = potBalance(ctx, "atmgear")
        val a = minOf(amount.toLong(), atm).toInt(); if (a <= 0) return
        val g = if (atm > 0) minOf(ag, Math.round(a.toDouble() * ag / atm)).toInt() else 0
        addPot(ctx, "atm", -a, "현금으로 뽑음 (직접 체크)")
        if (g > 0) { addPot(ctx, "atmgear", -g, "현금으로 뽑음 (장비)"); addPot(ctx, "gear", g, "장비 봉투에 넣음") }
        addPot(ctx, "cash", a - g, "저축 봉투에 넣음")
    }

    /** 파킹에서 꺼낸 돈을 다른 데 씀: 인출 대기를 비우고 기록 (돈 습관 점검에 잡힘) */
    fun atmSpent(ctx: Context) {
        val atm = potBalance(ctx, "atm"); val ag = potBalance(ctx, "atmgear")
        if (atm <= 0) return
        addPot(ctx, "atm", -atm.toInt(), "꺼낸 저축을 다른 데 씀")
        if (ag > 0) addPot(ctx, "atmgear", -ag.toInt(), "꺼낸 장비비를 다른 데 씀")
        addSaveLog(ctx, -(atm - ag).toInt(), false, -ag.toInt(), "spent")
        val p = prefs(ctx)
        p.edit().putInt("emgSpent", p.getInt("emgSpent", 0) + (atm - ag).toInt()).apply()
    }

    /** 봉투 현금을 바로 씀 (gear: 장비, cash: 저축) */
    fun envSpend(ctx: Context, pot: String, amount: Int, note: String) {
        if ((pot != "gear" && pot != "cash") || amount <= 0) return
        addPot(ctx, pot, -amount, note)
    }

    /** 위시리스트·사용 기록 저장 (JSON 문자열 그대로) */
    fun setWish(ctx: Context, json: String) {
        try { JSONObject(json) } catch (e: Exception) { return }
        prefs(ctx).edit().putString("wish", json).apply()
    }

    fun saveLog(ctx: Context): JSONArray = try { JSONArray(prefs(ctx).getString("saveLog", "[]")) } catch (e: Exception) { JSONArray() }

    // ---------------- 오늘의 보스 레이드 ----------------
    // 목표 금액은 화면(index.html)이 계산해서 넘겨 줌 (배민 앱 금액 기준 bossG/goalG/essG).
    // 여기서는 오늘 번 돈과 비교해서 페이즈 음성·상단 알림·경험치·보상 금고를 처리한다.

    @Synchronized
    fun setBoss(ctx: Context, json: String) {
        val p = prefs(ctx)
        p.edit().putString("boss", json).apply()
        try {
            val j = JSONObject(json)
            if (j.has("rate")) p.edit().putFloat("feeRate", j.optDouble("rate", 0.04).toFloat()).apply()
            val day = j.optString("day")
            val log = try { JSONObject(p.getString("bossLog", "{}")) } catch (e: Exception) { JSONObject() }
            // 시간 목표(2026-12-26): 금액 보스가 0이어도(고정비 없는 지인 등) 목표 시간이 있으면 기록함
            val tm = if (j.optString("mode") == "time" && j.optBoolean("work", true)) j.optInt("timeTarget") else 0
            if (day.isNotEmpty() && j.optInt("bossG") <= 0 && tm <= 0 && log.has(day)) {
                log.remove(day) // 휴무로 바꾼 날은 기록에서 뺌
                p.edit().putString("bossLog", log.toString()).apply()
            }
            if (day.isNotEmpty() && (j.optInt("bossG") > 0 || tm > 0)) {
                val w = j.optBoolean("weak") && tm <= 0
                val ct = log.optJSONObject(day)?.optBoolean("ct") == true
                val en = JSONObject().put("g", if (w) j.optInt("essG") else j.optInt("bossG")).put("G", if (w) j.optInt("essG") else j.optInt("goalG")).put("e", j.optInt("essG")).put("w", w).put("u", "net")
                if (tm > 0) { en.put("tm", tm); if (ct) en.put("ct", true) }
                log.put(day, en)
                // 70일 넘은 기록 정리
                val old = dayKey(System.currentTimeMillis() - 70 * 24 * 3600_000L)
                val ks = ArrayList<String>(); for (k in log.keys()) if (k < old) ks.add(k)
                for (k in ks) log.remove(k)
                p.edit().putString("bossLog", log.toString()).apply()
            }
        } catch (e: Exception) {
        }
    }

    /** 근무일 시작 시각 (06:00) */
    fun dayFrom(day: String): Long = keyToCal(day).timeInMillis

    private fun bossLogRaw(ctx: Context): JSONObject = try { JSONObject(prefs(ctx).getString("bossLog", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    /** 그날의 시간 목표(분). 시간 목표가 아닌 날은 0 */
    fun timeTarget(ctx: Context, day: String): Long = bossLogRaw(ctx).optJSONObject(day)?.optLong("tm") ?: 0L

    /** 계약 퇴근 표시 (시간 목표인 날만) */
    @Synchronized
    fun markContract(ctx: Context, day: String, on: Boolean) {
        val log = bossLogRaw(ctx)
        val e = log.optJSONObject(day) ?: return
        if (e.optLong("tm") <= 0 || e.optBoolean("ct") == on) return
        if (on) e.put("ct", true) else e.remove("ct")
        prefs(ctx).edit().putString("bossLog", log.toString()).apply()
    }

    /** 30분 스프린트 시작 */
    fun startSprint(ctx: Context, target: Int, minutes: Int) {
        val now = System.currentTimeMillis()
        val j = JSONObject().put("day", dayKey(now)).put("start", now).put("end", now + minutes * 60_000L)
            .put("base", dayBoss(ctx, dayKey(now))).put("target", target)
        prefs(ctx).edit().putString("sprint", j.toString()).apply()
    }

    /** 배민 앱에 찍히는 금액 (배달료 합계) */
    fun dayRaw(ctx: Context, day: String): Long {
        val from = keyToCal(day).timeInMillis
        return scalar(Db.get(ctx).readableDatabase, "SELECT SUM(amount) FROM events WHERE type='DELIVER' AND ts>=? AND ts<?", from.toString(), (from + 24 * 3600_000L).toString())
    }

    /** 실수령 차감률 (3.3%+고용보험 등, 앱 화면이 정산으로 배운 값) */
    fun feeRate(ctx: Context): Double {
        val r = prefs(ctx).getFloat("feeRate", 0.04f).toDouble()
        return if (r in 0.0..0.2) r else 0.04
    }

    /** 실수령 기준 오늘 번 돈 = 배달료 × (1 − 차감률) − 건당 77원. 보스·탑·비서는 모두 이 기준 */
    /** 보스·모험의 탑용 (실수령 + 미션 보상). 시급·수입 표시는 dayGross 그대로 */
    fun dayBoss(ctx: Context, day: String): Long = dayGross(ctx, day) + Missions.bonusNet(ctx, day)

    fun dayGross(ctx: Context, day: String): Long {
        val raw = dayRaw(ctx, day)
        return maxOf(0L, Math.round(raw * (1 - feeRate(ctx))) - FEE_PER_CALL.toLong() * feeCount(ctx, day))
    }

    /** 77원 대상 완료: 배민 + 업데이트 전 기록(앱 미확인). 쿠팡은 0원 */
    private fun feeCount(ctx: Context, day: String): Long {
        val db = Db.get(ctx)
        if (!db.appReady) return dayCount(ctx, day)
        val from = keyToCal(day).timeInMillis
        return scalar(db.readableDatabase, "SELECT COUNT(*) FROM events WHERE type='DELIVER' AND (app IS NULL OR app='baemin') AND ts>=? AND ts<?", from.toString(), (from + 24 * 3600_000L).toString())
    }

    private fun dayCount(ctx: Context, day: String): Long {
        val from = keyToCal(day).timeInMillis
        return scalar(Db.get(ctx).readableDatabase, "SELECT COUNT(*) FROM events WHERE type='DELIVER' AND ts>=? AND ts<?", from.toString(), (from + 24 * 3600_000L).toString())
    }

    /** 오늘 근무한 시간 (ms) */
    /** 금고에서 쓴 돈 기록 + 같은 금액이 12시간 안에 새마을금고로 들어오면 '바로 나갈 돈'으로 */
    fun potUse(ctx: Context, pot: String, amount: Int) {
        if (amount <= 0) return
        addPot(ctx, pot, -amount, "사용")
        val now = System.currentTimeMillis()
        val arr = try { JSONArray(prefs(ctx).getString("passExpect", "[]")) } catch (e: Exception) { JSONArray() }
        val keep = JSONArray()
        for (i in 0 until arr.length()) { val o = arr.optJSONObject(i) ?: continue; if (now - o.optLong("ts") < 12 * 3600_000L) keep.put(o) }
        keep.put(JSONObject().put("amount", amount).put("ts", now).put("pot", pot))
        prefs(ctx).edit().putString("passExpect", keep.toString()).apply()
    }

    /** 금고에서 쓴다고 적은 금액과 같은 입금이면 그 기대를 지우고 true */
    private fun takePassExpect(ctx: Context, amount: Int, ts: Long): Boolean {
        val arr = try { JSONArray(prefs(ctx).getString("passExpect", "[]")) } catch (e: Exception) { return false }
        val keep = JSONArray()
        var hit = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fresh = ts - o.optLong("ts") in -10 * 60_000L..12 * 3600_000L
            if (!hit && fresh && o.optInt("amount") == amount) { hit = true; continue }
            if (fresh) keep.put(o)
        }
        if (hit) prefs(ctx).edit().putString("passExpect", keep.toString()).apply()
        return hit
    }

    fun prefsBoss(ctx: Context): String? = prefs(ctx).getString("boss", null)

    fun workMs(ctx: Context, day: String): Long {
        val from = keyToCal(day).timeInMillis
        val to = from + 24 * 3600_000L
        val now = System.currentTimeMillis()
        var ms = 0L
        Db.get(ctx).readableDatabase.rawQuery("SELECT start_ts, end_ts FROM shifts WHERE start_ts < ? AND (end_ts IS NULL OR end_ts > ?)", arrayOf(to.toString(), from.toString())).use { c ->
            while (c.moveToNext()) {
                val a = maxOf(c.getLong(0), from)
                val b = minOf(if (c.isNull(1)) now else c.getLong(1), to, now)
                if (b > a) ms += b - a
            }
        }
        return ms
    }

    class Raid(val title: String, val text: String, val big: String, val max: Int, val prog: Int)

    private fun won(n: Long) = "%,d".format(n)

    /** 상단 알림바 내용: 목표 + 미션(2026-12-26). 미션 중엔 접힌 줄에 미션이 먼저 보인다 */
    fun raid(ctx: Context): Raid {
        val now = System.currentTimeMillis()
        val hide = TimeGoal.hidden(ctx)
        val mv = try { MissionLive.view(ctx, now, hide) } catch (e: Exception) { MissionLive.View(emptyList(), null) }
        val s = TimeGoal.cur(ctx, now)
        if (s != null) {
            val lead = TimeGoal.lead(s, now)
            val rows = ArrayList<String>()
            if (mv.lines.isEmpty()) rows.add(lead) else { rows.addAll(mv.lines); if (!s.win) rows.add("${TimeGoal.clock(now + s.leftMs)} 퇴근 예상") }
            mv.next?.let { rows.add(it) }
            if (!hide) rows.add(todayLine(ctx, now))
            val t = Adventure.Tower.time(s.target, s.doneMin)
            return Raid(TimeGoal.title(s), mv.lines.firstOrNull() ?: lead, rows.joinToString("\n"), t.floors, t.cur)
        }
        val r = if (hide) Raid("Rider Log · 운행 중", "금액을 가리고 달리는 중이에요", "금액을 가리고 달리는 중이에요", 0, 0) else raidGoal(ctx, now)
        val extra = mv.lines + listOfNotNull(mv.next)
        if (extra.isEmpty()) return r
        return Raid(r.title, mv.lines.firstOrNull() ?: r.text, extra.joinToString("\n") + "\n" + r.big, r.max, r.prog)
    }

    /** 오늘 시급(실수령, 미션 보상 제외). 15분 안 됐거나 번 게 없으면 0 */
    private fun hourPay(ctx: Context, day: String): Long {
        val h = workMs(ctx, day) / 3600_000.0
        val g = dayGross(ctx, day)
        return if (h >= 0.25 && g > 0) Math.round(g / h / 100.0) * 100 else 0L
    }

    /** "오늘 26건 · 105,000원 · 시간당 4.7건 · 19,100원" */
    private fun todayLine(ctx: Context, now: Long): String {
        val today = dayKey(now)
        val n = dayCount(ctx, today)
        val h = workMs(ctx, today) / 3600_000.0
        val pay = hourPay(ctx, today)
        return "오늘 ${n}건 · ${won(dayBoss(ctx, today))}원" + (if (h >= 0.25 && n > 0) " · 시간당 ${"%.1f".format(n / h)}건" + (if (pay > 0) " · ${won(pay)}원" else "") else "")
    }

    private fun raidGoal(ctx: Context, now: Long): Raid {
        val today = dayKey(now)
        val mBonus = Missions.bonusNet(ctx, today)
        val gross = dayGross(ctx, today) + mBonus
        val n = dayCount(ctx, today)
        val j = try { JSONObject(prefs(ctx).getString("boss", null) ?: "{}") } catch (e: Exception) { JSONObject() }
        countGoal(j, today)?.let { ct ->
            val t = Adventure.Tower.count(ct, n)
            val pay = hourPay(ctx, today)
            val pt = if (pay > 0) " · 시간당 ${won(pay)}원" else ""
            return if (n < ct) Raid("🗼 ${t.cur} / ${t.floors}층 · 보스까지 ${ct - n}건", "오늘 ${n}건 / 목표 ${ct}건 · ${won(gross)}원$pt", "보스까지 ${ct - n}건 · 다음 층까지 ${t.toNext}건\n오늘 ${n}건 · ${won(gross)}원$pt", t.floors, t.cur)
            else Raid("🏆 목표 ${ct}건 달성!", "오늘 ${n}건 · ${won(gross)}원$pt", "목표 ${ct}건 달성! 오늘 ${n}건 · ${won(gross)}원$pt", t.floors, t.floors)
        }
        if (j.optString("day") != today || j.optInt("bossG") <= 0) {
            return Raid("Rider Log · 운행 중", "오늘 ${won(gross)}원 · ${n}건", "오늘 ${won(gross)}원 · ${n}건\n앱을 한 번 열면 오늘의 보스가 잡혀요", 0, 0)
        }
        val weak = j.optBoolean("weak")
        val boss = (if (weak) j.optInt("essG") else j.optInt("bossG")).toLong()
        val goal = maxOf(boss, (if (weak) j.optInt("essG") else j.optInt("goalG")).toLong())
        val hours = workMs(ctx, today) / 3600_000.0
        val pace = if (hours >= 0.25 && gross - mBonus > 0) (gross - mBonus) / hours else 0.0
        fun eta(left: Long): String {
            if (left <= 0) return ""
            if (pace <= 0) return ""
            val m = Math.round(left / pace * 60).toInt()
            return if (m >= 60) " → 약 ${m / 60}시간 ${m % 60}분" else " → 약 ${m}분"
        }
        val paceTxt = if (pace > 0) "시간당 ${won(Math.round(pace / 100.0) * 100)}원" else "페이스 계산 중"
        // 스프린트
        var sprint = ""
        try {
            val sp = JSONObject(prefs(ctx).getString("sprint", null) ?: "{}")
            if (sp.optString("day") == today && now < sp.optLong("end")) {
                val got = gross - sp.optLong("base")
                val left = ((sp.optLong("end") - now) / 60_000L) + 1
                sprint = "⏱ 스프린트 ${left}분 · ${won(maxOf(0L, got))} / ${won(sp.optLong("target"))}원\n"
            }
        } catch (e: Exception) {
        }
        val tag = if (weak) " (약한 날)" else ""
        return when {
            gross < boss -> {
                val t = Adventure.Tower(boss, goal, gross)
                Raid(
                    "🗼 ${t.cur} / ${t.floors}층$tag · 다음 층까지 ${won(t.toNext)}원",
                    "오늘 ${won(gross)}원 · ${n}건 · $paceTxt${eta(boss - gross)}",
                    sprint + "다음 층까지 ${won(t.toNext)}원 · 꼭대기까지 ${won(boss - gross)}원\n오늘 ${won(gross)}원 · ${n}건 · $paceTxt${eta(boss - gross)}",
                    t.floors, t.cur
                )
            }
            gross < goal -> Raid(
                "🏆 보스 처치! 저축 퀘스트 진행 중",
                "저축까지 ${won(goal - gross)}원${eta(goal - gross)} · 오늘 ${won(gross)}원",
                sprint + "지금부터 버는 돈은 전부 내 저축 몫이에요\n저축까지 ${won(goal - gross)}원${eta(goal - gross)} · 오늘 ${won(gross)}원 · ${n}건",
                100, ((gross - boss) * 100 / maxOf(1L, goal - boss)).toInt()
            )
            else -> {
                val extra = gross - goal
                val step = 20000L
                Raid(
                    "💵 보스 처치! 저축 타임 +${won(extra)}원",
                    "보스를 넘긴 돈은 저축 몫이에요 · 오늘 ${won(gross)}원",
                    sprint + "보스를 넘겨서 번 돈 +${won(extra)}원 — 정산 들어오면 현금 저축으로 안내해 드려요\n오늘 ${won(gross)}원 · ${n}건 · $paceTxt",
                    100, ((extra % step) * 100 / step).toInt()
                )
            }
        }
    }

    /** 운행 중 수입이 페이즈·처치·저축 구간을 넘으면 한 번씩 음성 안내 */
    /** 건수 목표 모드면 오늘 목표 건수 (아니면 null). 화면이 moneySetBoss 로 보낸 값 */
    fun countGoal(j: JSONObject, day: String): Long? =
        if (j.optString("day") == day && j.optString("mode") == "count" && j.optInt("countTarget") > 0 && j.optBoolean("work", true)) j.optInt("countTarget").toLong() else null

    /** 오늘 완료 건수 (금액 없는 완료 포함, 플랫폼 구분 없음) */
    fun deliverCount(ctx: Context, day: String): Long = dayCount(ctx, day)

    fun bossCheck(ctx: Context): String? {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val today = dayKey(now)
        val j = try { JSONObject(p.getString("boss", null) ?: return null) } catch (e: Exception) { return null }
        if (j.optString("mode") == "time") return null // 시간 목표: 음성은 TimeGoal.check 가 (절반·1시간 남음·완료)
        val ct = countGoal(j, today)
        if (ct != null) {
            // 건수 모드: 처치는 건수로 한 번만 (금액 보스 계산은 화면에서 계속 돎)
            val n = deliverCount(ctx, today)
            val saidKey = "said_$today"
            val said = (p.getString(saidKey, "") ?: "").split(',').filter { it.isNotEmpty() }.toMutableSet()
            if (n < ct || "ckill" in said) return null
            said.add("ckill")
            p.edit().putString(saidKey, said.joinToString(",")).apply()
            return Secretary.lineOr(ctx, "c_kill", Secretary.vars(ctx), "목표 ${ct}건 완료! 보스를 잡았어요.")
        }
        if (j.optString("day") != today || j.optInt("bossG") <= 0) return null
        val weak = j.optBoolean("weak")
        val boss = (if (weak) j.optInt("essG") else j.optInt("bossG")).toLong()
        val goal = maxOf(boss, (if (weak) j.optInt("essG") else j.optInt("goalG")).toLong())
        val gross = dayBoss(ctx, today)
        val saidKey = "said_$today"
        val said = (p.getString(saidKey, "") ?: "").split(',').filter { it.isNotEmpty() }.toMutableSet()
        val msgs = ArrayList<String>()
        fun once(k: String, m: () -> String) { if (k !in said) { said.add(k); msgs.add(m()) } }
        // 1·2페이즈 안내는 '탑 층'(Adventure)이 대신함
        if (gross >= boss) { said.add("p1"); said.add("p2"); once("kill") { if (weak) "약한 날 필수선 달성! 연속 기록을 지켰어요." else if (BuildConfig.SHARE) Secretary.lineOr(ctx, "kill_s", Secretary.vars(ctx), "오늘의 보스를 잡았어요! 지금부터는 보너스 타임이에요.") else Secretary.lineOr(ctx, "kill", Secretary.vars(ctx), "오늘의 보스를 잡았어요! 지금부터 버는 돈은 저축이에요.") } }
        if (goal > boss && gross >= goal) once("goal") { Secretary.lineOr(ctx, "goal", Secretary.vars(ctx), "저축 퀘스트까지 완료! 버닝 타임 시작이에요.") }
        if (gross >= goal) {
            val k = ((gross - goal) / 20000L).toInt()
            if (k >= 1) once("burn$k") {
                if (BuildConfig.SHARE) Secretary.lineOr(ctx, "burn_s", Secretary.vars(ctx) + mapOf("extra" to "${k * 2}만 원"), "보스 넘기고 ${k * 2}만 원 더!")
                else Secretary.lineOr(ctx, "burn", Secretary.vars(ctx) + mapOf("extra" to "${k * 2}만 원"), "보스 넘기고 ${k * 2}만 원 더! 다 저축 몫이에요.")
            }
        }
        // 스프린트 성공
        try {
            val sp = JSONObject(p.getString("sprint", null) ?: "{}")
            if (sp.optString("day") == today && !sp.optBoolean("won") && now <= sp.optLong("end") + 60_000L && gross - sp.optLong("base") >= sp.optLong("target")) {
                sp.put("won", true)
                p.edit().putString("sprint", sp.toString()).putInt("sprintWins", p.getInt("sprintWins", 0) + 1).apply()
                msgs.add("스프린트 성공! 경험치 2천을 얻었어요.")
            }
        } catch (e: Exception) {
        }
        p.edit().putString(saidKey, said.joinToString(",")).apply()
        return if (msgs.isEmpty()) null else msgs.joinToString(" ")
    }

    /** 보스 기록에 따른 경험치: 처치 5천, 저축 완료 +3천, 약한 날 필수선 1천, 스프린트 성공 2천 */
    fun bossXp(ctx: Context): Long {
        val p = prefs(ctx)
        var xp = p.getInt("sprintWins", 0) * 2000L
        val log = try { JSONObject(p.getString("bossLog", "{}")) } catch (e: Exception) { return xp }
        for (k in log.keys()) {
            val e = log.optJSONObject(k) ?: continue
            if (e.optLong("tm") > 0) { if (TimeGoal.doneMs(ctx, k) >= e.optLong("tm") * 60_000L) xp += 5000; continue }
            val g = if (e.optString("u") == "net") dayBoss(ctx, k) else dayRaw(ctx, k)
            val boss = e.optInt("g")
            if (boss <= 0) continue
            if (g >= boss) xp += if (e.optBoolean("w")) 1000 else 5000
            if (!e.optBoolean("w") && g >= e.optInt("G") && e.optInt("G") > boss) xp += 3000
        }
        return xp
    }

    /** 화면용: 날짜별 목표와 실제 번 돈 */
    fun bossLogJson(ctx: Context): JSONObject {
        val log = try { JSONObject(prefs(ctx).getString("bossLog", "{}")) } catch (e: Exception) { JSONObject() }
        // 예전 기록(배민 앱 기준으로 잡은 보스)은 배민 앱 금액과, 새 기록은 실수령과 비교
        for (k in log.keys()) log.optJSONObject(k)?.let { it.put("gross", if (it.optString("u") == "net") dayGross(ctx, k) else dayRaw(ctx, k)) }
        // 시간 목표인 날: 탄 시간과, 아직 근무 중인 날인지(6시를 넘긴 근무를 '놓침'으로 세지 않게)
        val on = if (TimeGoal.active(ctx)) TimeGoal.day(ctx) else ""
        for (k in log.keys()) log.optJSONObject(k)?.let { if (it.optLong("tm") > 0) { it.put("tms", TimeGoal.doneMs(ctx, k)); if (k == on) it.put("on", true) } }
        return log
    }

    // ---------------- 알림 ----------------

    private fun notifyIncome(ctx: Context, amount: Int, other: String? = null) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "가계부", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val i = Intent(ctx, MainActivity::class.java).putExtra("tab", "money").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(ctx, 77, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = android.app.Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_r)
                .setContentTitle(if (other == null) "정산 ${"%,d".format(amount)}원 들어왔어요" else "입금 ${"%,d".format(amount)}원 · ${other.ifBlank { "기타" }}")
                .setContentText(if (other == null) "눌러서 금고별로 나눠 담을 금액을 확인하세요" else "어떻게 쓸지 골라 주세요 (내 돈 · 금고 · 빚 갚기 · 논외)")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(if (other == null) 7701 else 7702, n)
        } catch (e: Exception) {
        }
    }

    // ---------------- 화면용 ----------------

    fun stateJson(ctx: Context): String {
        // 생활비·휴무 용돈은 이제 자동으로 빼지 않음 (실제 잔액을 따라감 → '잔액 맞추기'로 사용분 기록)
        val d = db(ctx)
        val o = JSONObject()
        o.put("settings", settings(ctx))
        o.put("start", prefs(ctx).getString("start", dayKey(System.currentTimeMillis())))
        val bills = JSONArray()
        d.rawQuery("SELECT id, name, amount, cycle, day, date, paused, variable FROM bills ORDER BY id", null).use { c ->
            while (c.moveToNext()) bills.put(
                JSONObject().put("id", c.getLong(0)).put("name", c.getString(1)).put("amount", c.getInt(2)).put("cycle", c.getString(3))
                    .put("day", if (c.isNull(4)) JSONObject.NULL else c.getInt(4)).put("date", if (c.isNull(5)) JSONObject.NULL else c.getString(5))
                    .put("paused", c.getInt(6) == 1).put("variable", c.getInt(7) == 1)
            )
        }
        val overs = JSONArray()
        d.rawQuery("SELECT bill_id, due, amount, new_due FROM bill_over", null).use { c ->
            while (c.moveToNext()) overs.put(
                JSONObject().put("bill", c.getLong(0)).put("due", c.getString(1)).put("amount", if (c.isNull(2)) JSONObject.NULL else c.getInt(2))
                    .put("newDue", if (c.isNull(3)) JSONObject.NULL else c.getString(3))
            )
        }
        o.put("overs", overs)
        val loans = JSONArray()
        d.rawQuery("SELECT id, ts, from_pot, to_pot, amount, note FROM loans ORDER BY ts", null).use { c ->
            while (c.moveToNext()) loans.put(
                JSONObject().put("id", c.getLong(0)).put("ts", c.getLong(1)).put("from", c.getString(2)).put("to", c.getString(3))
                    .put("amount", c.getInt(4)).put("note", c.getString(5) ?: "")
            )
        }
        o.put("loans", loans)
        // 대출 상환 계산용: 빌려준 금고로 들어온 돈 (가장 오래된 대출 이후 전부)
        val inflow = JSONArray()
        var oldest = Long.MAX_VALUE
        for (i in 0 until loans.length()) oldest = minOf(oldest, loans.getJSONObject(i).getLong("ts"))
        if (oldest != Long.MAX_VALUE) d.rawQuery("SELECT id, ts, pot, amount, note FROM pot_log WHERE ts >= ? AND amount > 0 ORDER BY ts, id", arrayOf(oldest.toString())).use { c ->
            while (c.moveToNext()) inflow.put(JSONObject().put("id", c.getLong(0)).put("ts", c.getLong(1)).put("pot", c.getString(2)).put("amount", c.getInt(3)).put("note", c.getString(4) ?: ""))
        }
        o.put("inflow", inflow)
        o.put("lastCheck", prefs(ctx).getString("lastCheck", "") ?: "")
        o.put("bossLog", bossLogJson(ctx))
        try { o.put("sprint", JSONObject(prefs(ctx).getString("sprint", null) ?: "{}")) } catch (e: Exception) {}
        o.put("bills", bills)
        val paid = JSONArray()
        d.rawQuery("SELECT bill_id, due, ts, tx_id, amount, source FROM bill_paid WHERE due >= ?", arrayOf(dayKey(System.currentTimeMillis() - 70 * 24 * 3600_000L))).use { c ->
            while (c.moveToNext()) paid.put(
                JSONObject().put("bill", c.getLong(0)).put("due", c.getString(1)).put("ts", c.getLong(2)).put("tx", if (c.isNull(3)) JSONObject.NULL else c.getLong(3))
                    .put("amount", if (c.isNull(4)) JSONObject.NULL else c.getInt(4)).put("source", c.getString(5) ?: "")
            )
        }
        o.put("paid", paid)
        val since = (System.currentTimeMillis() - 62 * 24 * 3600_000L).toString()
        val txs = JSONArray()
        d.rawQuery("SELECT id, ts, kind, amount, balance, party, target, status FROM bank_tx WHERE ts >= ? ORDER BY ts DESC, id DESC", arrayOf(since)).use { c ->
            while (c.moveToNext()) txs.put(
                JSONObject().put("id", c.getLong(0)).put("ts", c.getLong(1)).put("kind", c.getString(2)).put("amount", c.getInt(3))
                    .put("balance", if (c.isNull(4)) JSONObject.NULL else c.getInt(4)).put("party", c.getString(5) ?: "")
                    .put("target", c.getString(6) ?: "").put("status", c.getString(7) ?: "")
            )
        }
        o.put("txs", txs)
        // 가장 최근 알림의 잔액 = 새마을금고 잔액
        d.rawQuery("SELECT balance, ts FROM bank_tx ORDER BY ts DESC, id DESC LIMIT 1", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) o.put("bank", JSONObject().put("balance", c.getInt(0)).put("ts", c.getLong(1)))
        }
        val pots = JSONObject()
        for (p in POTS) pots.put(p, potBalance(ctx, p))
        for (i in 1..9) { val b = potBalance(ctx, "x$i"); if (b != 0L) pots.put("x$i", b) }
        o.put("pots", pots)
        val log = JSONArray()
        d.rawQuery("SELECT id, ts, pot, amount, note, tx_id FROM pot_log WHERE ts >= ? ORDER BY ts DESC, id DESC", arrayOf((System.currentTimeMillis() - 120 * 24 * 3600_000L).toString())).use { c ->
            while (c.moveToNext()) log.put(
                JSONObject().put("id", c.getLong(0)).put("ts", c.getLong(1)).put("pot", c.getString(2)).put("amount", c.getInt(3))
                    .put("note", c.getString(4) ?: "").put("tx", if (c.isNull(5)) JSONObject.NULL else c.getLong(5))
            )
        }
        o.put("potLog", log)
        val off = JSONObject()
        d.rawQuery("SELECT day, off FROM offdays", null).use { c -> while (c.moveToNext()) off.put(c.getString(0), c.getInt(1)) }
        o.put("off", off)
        val plans = JSONArray()
        for ((tx, arr) in recentPlans(d)) plans.put(JSONObject().put("tx", tx).put("moves", arr))
        o.put("plans", plans)
        val allPlans = JSONArray()
        d.rawQuery("SELECT tx_id FROM plans", null).use { c -> while (c.moveToNext()) allPlans.put(c.getLong(0)) }
        o.put("planned", allPlans)
        o.put("saveLog", saveLog(ctx))
        o.put("wish", try { JSONObject(prefs(ctx).getString("wish", "{}")) } catch (e: Exception) { JSONObject() })
        o.put("emgSpent", prefs(ctx).getInt("emgSpent", 0))
        return o.toString()
    }

    /** 서버 저장용 (알림 원문·계좌번호는 빼고) */
    fun exportJson(ctx: Context): String {
        val j = JSONObject(stateJson(ctx))
        j.remove("plans")
        return j.toString(1)
    }
}
