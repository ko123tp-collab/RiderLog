package com.rider.log

import android.database.sqlite.SQLiteDatabase

/** 시험용 도우미. 실제 휴대폰 DB는 쓰지 않고, Robolectric 이 만든 임시 폴더의 가짜 DB만 쓴다. */
object TestDb {
    /** Db.get() 이 붙잡고 있는 연결을 닫고 비운다 (시험마다 새 DB 로 시작) */
    fun reset() {
        val f = Db::class.java.getDeclaredField("inst")
        f.isAccessible = true
        (f.get(null) as Db?)?.close()
        f.set(null, null)
        // CamLearn 의 cam_pass 지연 생성 플래그도 함께 푼다 (새 DB 에 표를 다시 만들도록)
        try {
            val cf = CamLearn::class.java.getDeclaredField("ready")
            cf.isAccessible = true
            cf.setBoolean(CamLearn, false)
        } catch (e: Exception) {
        }
    }

    fun columns(db: SQLiteDatabase, table: String): List<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out.add(c.getString(1))
            out
        }

    fun tables(db: SQLiteDatabase): List<String> =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata' ORDER BY name", null).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out.add(c.getString(0))
            out
        }

    fun count(db: SQLiteDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
}
