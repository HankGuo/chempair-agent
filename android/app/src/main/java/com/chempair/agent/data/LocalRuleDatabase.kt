package com.chempair.agent.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.chempair.agent.domain.ChemicalRecord
import com.chempair.agent.domain.GroupConflictRecord
import com.chempair.agent.domain.PairRuleRecord
import com.chempair.agent.domain.RuleStore
import com.chempair.agent.domain.SdsCompiledEntry
import com.chempair.agent.domain.Severity
import org.json.JSONArray
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

data class RuleDatabaseStats(
    val schemaVersion: String,
    val standardRef: String,
    val chemicalCount: Int,
    val aliasCount: Int,
    val groupConflictCount: Int,
    val pairRuleCount: Int,
    val ghsCount: Int,
    val compiledSdsCount: Int,
)

/**
 * Android SQLite store backed by pre-compiled `assets/chempair_rules.db`
 * (GB 15603-2022 matrix + PubChem GHS Rev.11 + writable on-device SDS store).
 * Copies the bundled asset DB on first launch or schema version bump while
 * preserving user-compiled SDS entries across schema upgrades.
 */
class LocalRuleDatabase(context: Context) : RuleStore, Closeable {

    private val appContext = context.applicationContext
    private val dbFile: File = appContext.getDatabasePath(DB_NAME)

    @Volatile
    private var db: SQLiteDatabase

    init {
        synchronized(LOCK) {
            ensureAssetCopied()
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        }
    }

    override fun close() {
        synchronized(LOCK) {
            if (db.isOpen) db.close()
        }
    }

    private fun ensureAssetCopied() {
        dbFile.parentFile?.mkdirs()
        if (!dbFile.exists() || dbFile.length() == 0L) {
            copyAssetToFile(dbFile)
            return
        }
        val currentRevision = runCatching {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ro ->
                ro.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf("seed_revision")).use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }
        }.getOrNull()

        if (currentRevision != EXPECTED_SEED_REVISION) {
            val savedSds = runCatching { readAllSdsFromFile(dbFile) }.getOrDefault(emptyList())
            copyAssetToFile(dbFile)
            if (savedSds.isNotEmpty()) {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { rw ->
                    for (entry in savedSds) {
                        insertSdsRow(rw, entry)
                    }
                }
            }
        }
    }

    private fun copyAssetToFile(target: File) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        appContext.assets.open(ASSET_NAME).use { input ->
            FileOutputStream(tmp).use { output ->
                input.copyTo(output)
                output.flush()
            }
        }
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "Failed to install bundled rules DB to ${target.absolutePath}" }
        Log.i(TAG, "Installed bundled $ASSET_NAME (${target.length()} bytes)")
    }

    private fun readAllSdsFromFile(file: File): List<SdsCompiledEntry> {
        val list = mutableListOf<SdsCompiledEntry>()
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ro ->
            ro.rawQuery("SELECT * FROM sds_documents ORDER BY created_at DESC", null).use { c ->
                while (c.moveToNext()) list.add(readSdsCursor(c))
            }
        }
        return list
    }

    override fun findByCas(cas: String): ChemicalRecord? = synchronized(LOCK) {
        db.rawQuery("SELECT * FROM chemicals WHERE cas = ?", arrayOf(cas)).use { c ->
            if (c.moveToFirst()) readChemical(c) else null
        }
    }

    override fun findByAlias(query: String): List<ChemicalRecord> = synchronized(LOCK) {
        val norm = normalizeAlias(query)
        if (norm.length < 2 || norm in GENERIC_CATEGORY_WORDS) return emptyList()
        val exact = mutableListOf<ChemicalRecord>()
        db.rawQuery(
            """
            SELECT c.* FROM chemicals c
            INNER JOIN chemical_aliases a ON c.cas = a.cas
            WHERE a.alias_norm = ?
            """.trimIndent(),
            arrayOf(norm),
        ).use { c ->
            while (c.moveToNext()) exact.add(readChemical(c))
        }
        if (exact.isNotEmpty()) return exact

        val fuzzy = mutableListOf<ChemicalRecord>()
        val sql = if (norm.length >= 4) {
            """
            SELECT DISTINCT c.* FROM chemicals c
            INNER JOIN chemical_aliases a ON c.cas = a.cas
            WHERE (length(a.alias_norm) >= 2 AND instr(?, a.alias_norm) > 0)
               OR instr(a.alias_norm, ?) > 0
            ORDER BY length(a.alias_norm) DESC
            LIMIT 5
            """.trimIndent()
        } else {
            """
            SELECT DISTINCT c.* FROM chemicals c
            INNER JOIN chemical_aliases a ON c.cas = a.cas
            WHERE length(a.alias_norm) >= 2 AND instr(?, a.alias_norm) > 0
            ORDER BY length(a.alias_norm) DESC
            LIMIT 5
            """.trimIndent()
        }
        val args = if (norm.length >= 4) arrayOf(norm, norm) else arrayOf(norm)
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) fuzzy.add(readChemical(c))
        }
        return fuzzy
    }

    override fun findSpecificPairRule(casA: String, casB: String): PairRuleRecord? = synchronized(LOCK) {
        val (a, b) = if (casA <= casB) casA to casB else casB to casA
        db.rawQuery(
            "SELECT * FROM specific_pair_rules WHERE cas_a = ? AND cas_b = ?",
            arrayOf(a, b),
        ).use { c ->
            if (!c.moveToFirst()) return null
            PairRuleRecord(
                casA = a,
                casB = b,
                severity = Severity.valueOf(c.getString(c.getColumnIndexOrThrow("severity"))),
                action = c.getString(c.getColumnIndexOrThrow("action")),
                reactionProduct = c.getString(c.getColumnIndexOrThrow("reaction_product")),
                explanation = c.getString(c.getColumnIndexOrThrow("explanation")),
                regulation = c.getString(c.getColumnIndexOrThrow("regulation")),
            )
        }
    }

    override fun findGroupConflict(groupA: String, groupB: String): GroupConflictRecord? = synchronized(LOCK) {
        db.rawQuery(
            """
            SELECT * FROM group_conflicts
            WHERE (group_a = ? AND (group_b = ? OR group_b = '*'))
               OR (group_a = ? AND (group_b = ? OR group_b = '*'))
            ORDER BY CASE severity
                WHEN 'FATAL' THEN 4
                WHEN 'DANGER' THEN 3
                WHEN 'WARNING' THEN 2
                ELSE 1
            END DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(groupA, groupB, groupB, groupA),
        ).use { c ->
            if (!c.moveToFirst()) return null
            GroupConflictRecord(
                groupA = groupA,
                groupB = groupB,
                severity = Severity.valueOf(c.getString(c.getColumnIndexOrThrow("severity"))),
                action = c.getString(c.getColumnIndexOrThrow("action")),
                hazard = c.getString(c.getColumnIndexOrThrow("hazard")),
                regulation = c.getString(c.getColumnIndexOrThrow("regulation")),
            )
        }
    }

    override fun findSdsByCas(cas: String): List<SdsCompiledEntry> = synchronized(LOCK) {
        val out = mutableListOf<SdsCompiledEntry>()
        db.rawQuery(
            "SELECT * FROM sds_documents WHERE cas = ? ORDER BY created_at DESC",
            arrayOf(cas),
        ).use { c ->
            while (c.moveToNext()) out.add(readSdsCursor(c))
        }
        out
    }

    override fun saveSds(entry: SdsCompiledEntry) = synchronized(LOCK) {
        insertSdsRow(db, entry)
    }

    fun deleteSds(id: String) = synchronized(LOCK) {
        db.delete("sds_documents", "id = ?", arrayOf(id))
    }

    override fun listSds(): List<SdsCompiledEntry> = synchronized(LOCK) {
        val out = mutableListOf<SdsCompiledEntry>()
        db.rawQuery("SELECT * FROM sds_documents ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) out.add(readSdsCursor(c))
        }
        out
    }

    override fun listAllChemicals(): List<ChemicalRecord> = synchronized(LOCK) {
        val out = mutableListOf<ChemicalRecord>()
        db.rawQuery("SELECT * FROM chemicals ORDER BY name_zh ASC", null).use { c ->
            while (c.moveToNext()) out.add(readChemical(c))
        }
        out
    }

    fun lookupGhsStatement(hCode: String): String? = synchronized(LOCK) {
        db.rawQuery(
            "SELECT statement FROM ghs_statements WHERE h_code = ? LIMIT 1",
            arrayOf(hCode.trim().uppercase()),
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun getStats(): RuleDatabaseStats = synchronized(LOCK) {
        fun meta(key: String, fallback: String): String =
            db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
                if (c.moveToFirst()) c.getString(0) else fallback
            }

        fun count(table: String): Int =
            db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }

        RuleDatabaseStats(
            schemaVersion = meta("schema_version", EXPECTED_SCHEMA_VERSION),
            standardRef = meta("standard_ref", "GB 15603-2022 + PubChem GHS Rev.11"),
            chemicalCount = count("chemicals"),
            aliasCount = count("chemical_aliases"),
            groupConflictCount = count("group_conflicts"),
            pairRuleCount = count("specific_pair_rules"),
            ghsCount = count("ghs_statements"),
            compiledSdsCount = count("sds_documents"),
        )
    }

    private fun insertSdsRow(targetDb: SQLiteDatabase, entry: SdsCompiledEntry) {
        val cv = ContentValues().apply {
            put("id", entry.id)
            put("cas", entry.cas)
            put("chemical_name", entry.chemicalName)
            put("section2_hazards", entry.section2Hazards)
            put("section7_storage", entry.section7Storage)
            put("section10_incompatibles", JSONArray(entry.section10Incompatibles).toString())
            put("raw_ocr_markdown", entry.rawOcrMarkdown)
            put("sha256_hash", entry.sha256Hash)
            put("created_at", entry.createdAt)
        }
        targetDb.insertWithOnConflict("sds_documents", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readChemical(c: Cursor): ChemicalRecord = ChemicalRecord(
        cas = c.getString(c.getColumnIndexOrThrow("cas")),
        unNumber = c.getString(c.getColumnIndexOrThrow("un_number")) ?: "",
        nameZh = c.getString(c.getColumnIndexOrThrow("name_zh")),
        nameEn = c.getString(c.getColumnIndexOrThrow("name_en")),
        formula = c.getString(c.getColumnIndexOrThrow("formula")),
        primaryGroup = c.getString(c.getColumnIndexOrThrow("primary_group")),
        extraGroups = parseStringList(c.getString(c.getColumnIndexOrThrow("extra_groups_json"))),
        ghsPictograms = parseStringList(c.getString(c.getColumnIndexOrThrow("ghs_pictograms_json"))),
        hCodes = parseStringList(c.getString(c.getColumnIndexOrThrow("h_codes_json"))),
        controlFlag = c.getString(c.getColumnIndexOrThrow("control_flag")),
        storageNote = c.getString(c.getColumnIndexOrThrow("storage_note")),
        sourceType = c.getString(c.getColumnIndexOrThrow("source_type")),
    )

    private fun readSdsCursor(c: Cursor): SdsCompiledEntry = SdsCompiledEntry(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        cas = c.getString(c.getColumnIndexOrThrow("cas")),
        chemicalName = c.getString(c.getColumnIndexOrThrow("chemical_name")),
        section2Hazards = c.getString(c.getColumnIndexOrThrow("section2_hazards")),
        section7Storage = c.getString(c.getColumnIndexOrThrow("section7_storage")),
        section10Incompatibles = parseStringList(c.getString(c.getColumnIndexOrThrow("section10_incompatibles"))),
        rawOcrMarkdown = c.getString(c.getColumnIndexOrThrow("raw_ocr_markdown")),
        sha256Hash = c.getString(c.getColumnIndexOrThrow("sha256_hash")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
    )

    private fun parseStringList(json: String): List<String> {
        val arr = JSONArray(json)
        return List(arr.length()) { arr.getString(it) }
    }

    private fun normalizeAlias(raw: String): String =
        raw.trim().lowercase().replace(Regex("""[\s\-_（）()·、,，。:：]+"""), "")

    companion object {
        private const val TAG = "LocalRuleDatabase"
        private const val ASSET_NAME = "chempair_rules.db"
        private const val DB_NAME = "chempair_rules.db"
        private const val EXPECTED_SCHEMA_VERSION = "1.0.0"
        private const val EXPECTED_SEED_REVISION = "20261129-r2"
        private val GENERIC_CATEGORY_WORDS = setOf(
            "acid", "base", "alkali", "solvent", "solution", "liquid", "oxidizer", "corrosive",
            "flammable", "toxic", "酸", "碱", "溶液", "试剂", "废液", "液体", "氧化剂", "易燃物",
        )
        private val LOCK = Any()
    }
}
