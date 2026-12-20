package com.timo.remote

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChannelItem(val num: String, val name: String)

object ChannelSync {

    private const val CACHE_FILE = "channels_cache.nsvc"

    private val AR_TO_EN = mapOf(
        "ام بي سي" to "mbc",
        "امبيسي" to "mbc",
        "ام بى سى" to "mbc",
        "ام بي سى" to "mbc",
        "مصر" to "masr",
        "دراما" to "drama",
        "اكشن" to "action",
        "أكشن" to "action",
        "بوليوود" to "bollywood",
        "عراق" to "iraq",
        "العراق" to "iraq",
        "ون" to "1",
        "واحد" to "1",
        "تو" to "2",
        "اتنين" to "2",
        "اثنين" to "2",
        "تلاتة" to "3",
        "ثلاثة" to "3",
        "فور" to "4",
        "اربعة" to "4",
        "أربعة" to "4",
        "ماكس" to "max",
        "اتش دي" to "hd",
        "اتش دى" to "hd",
        "سبورت" to "sport",
        "سبورتس" to "sports",
        "اون" to "on",
        "دي ام سي" to "dmc",
        "سي بي سي" to "cbc",
        "الحياة" to "hayat",
        "النهار" to "nahar",
        "روتانا" to "rotana",
        "سينما" to "cinema",
        "نيوز" to "news",
        "الجزيرة" to "jazeera",
        "العربية" to "arabiya",
        "بي ان" to "bein"
    )

    private val FILLER_PREFIX = Regex("^(?:(?:قناه|قناة|هات|روح|افتح|حط)\\s+)+")
    private val PURE_DIGIT_QUERY = Regex("^(?:(?:قناه|قناة|هات|روح|افتح|حط)\\s+)?\\d+$")

    fun syncFromBox(context: Context, telnet: BoxTelnet): List<ChannelItem> {
        val findCmd = "ls -1t /data/data/*/databases/*.nsvc /data/user/0/*/databases/*.nsvc /sdcard/*.nsvc 2>/dev/null | head -n 1"
        val remotePath = telnet.runCommand(findCmd, 2500).lineSequence().firstOrNull { it.endsWith(".nsvc") }?.trim()
            ?: return loadLocalCache(context)

        val b64Raw = telnet.runCommand("base64 \"$remotePath\" 2>/dev/null", 10000)
        val cleanB64 = b64Raw.replace(Regex("\\s+"), "")
        if (cleanB64.length < 100) return loadLocalCache(context)

        return try {
            val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
            val dest = File(context.cacheDir, CACHE_FILE)
            dest.writeBytes(bytes)
            parseNsvcSqlite(dest)
        } catch (_: Throwable) {
            loadLocalCache(context)
        }
    }

    fun loadLocalCache(context: Context): List<ChannelItem> {
        val f = File(context.cacheDir, CACHE_FILE)
        if (!f.exists()) return emptyList()
        return parseNsvcSqlite(f)
    }

    private fun parseNsvcSqlite(dbFile: File): List<ChannelItem> {
        val list = ArrayList<ChannelItem>()
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val cursor = db.rawQuery(
                "SELECT CAST(svc_num AS TEXT), CAST(svc_name AS BLOB) FROM _svcInfo ORDER BY svc_num ASC",
                null
            )
            cursor.use { c ->
                while (c.moveToNext()) {
                    val num = c.getString(0)?.trim().orEmpty()
                    val rawBlob = c.getBlob(1) ?: ByteArray(0)
                    val name = safeUtf8(rawBlob).trim()
                    if (num.isNotEmpty() && name.isNotEmpty()) {
                        list.add(ChannelItem(num, name))
                    }
                }
            }
        } catch (_: Throwable) {
            // Alternate column schema fallback
            try {
                db?.rawQuery("SELECT CAST(num AS TEXT), CAST(name AS BLOB) FROM _svcInfo ORDER BY num ASC", null)?.use { c ->
                    while (c.moveToNext()) {
                        val num = c.getString(0)?.trim().orEmpty()
                        val name = safeUtf8(c.getBlob(1) ?: ByteArray(0)).trim()
                        if (num.isNotEmpty() && name.isNotEmpty()) list.add(ChannelItem(num, name))
                    }
                }
            } catch (_: Throwable) {}
        } finally {
            try { db?.close() } catch (_: Throwable) {}
        }
        return list
    }

    private fun safeUtf8(bytes: ByteArray): String {
        val s = String(bytes, Charsets.UTF_8)
        return s.replace("\u0000", "").replace("\uFFFD", "").trim()
    }

    fun normalizeQuery(raw: String): String {
        var q = raw.trim().lowercase()
        q = q.replace(FILLER_PREFIX, "")
        q = q.replace("ى", "ي").replace("ة", "ه").replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
        for ((ar, en) in AR_TO_EN.entries.sortedByDescending { it.key.length }) {
            q = q.replace(ar, " $en ")
        }
        return q.replace(Regex("\\s+"), " ").trim()
    }

    fun isPureDigitCommand(raw: String): String? {
        val t = raw.trim()
        if (!PURE_DIGIT_QUERY.matches(t)) return null
        return Regex("\\d+").find(t)?.value
    }

    /** Longest/most-specific token priority + shortest-name tie-break. */
    fun findBestMatch(channels: List<ChannelItem>, rawQuery: String): ChannelItem? {
        val directNum = isPureDigitCommand(rawQuery)
        if (directNum != null) {
            return channels.firstOrNull { it.num == directNum } ?: ChannelItem(directNum, "CH $directNum")
        }
        val norm = normalizeQuery(rawQuery)
        if (norm.isEmpty()) return null
        val tokens = norm.split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        var best: ChannelItem? = null
        var bestScore = -1
        var bestLen = Int.MAX_VALUE

        for (ch in channels) {
            val nm = ch.name.lowercase()
            var score = 0
            for (tok in tokens) {
                val exactWord = Regex("(^|[^a-z0-9])${Regex.escape(tok)}($|[^a-z0-9])").containsMatchIn(nm)
                if (exactWord) {
                    score += 100 + tok.length * 10
                } else if (nm.contains(tok)) {
                    score += 40 + tok.length * 5
                }
            }
            if (score > 0 && (score > bestScore || (score == bestScore && ch.name.length < bestLen))) {
                bestScore = score
                bestLen = ch.name.length
                best = ch
            }
        }
        return best
    }

    fun toJson(channels: List<ChannelItem>): String {
        val arr = JSONArray()
        for (ch in channels) {
            arr.put(JSONObject().put("num", ch.num).put("name", ch.name))
        }
        return arr.toString()
    }
}
