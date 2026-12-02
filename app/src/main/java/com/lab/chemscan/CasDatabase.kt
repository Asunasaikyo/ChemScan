package com.lab.chemscan

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

class CasDatabase(private val context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE cas_dict (
                cas TEXT PRIMARY KEY,
                name_cn TEXT NOT NULL,
                name_en TEXT NOT NULL,
                formula TEXT NOT NULL,
                hazard TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE inventory_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                log_time TEXT NOT NULL,
                action_type TEXT NOT NULL,
                delta_qty INTEGER NOT NULL,
                sku_key TEXT NOT NULL,
                name_cn TEXT NOT NULL,
                name_en TEXT NOT NULL DEFAULT '',
                formula TEXT NOT NULL DEFAULT '',
                cas TEXT NOT NULL,
                spec TEXT NOT NULL,
                purity TEXT NOT NULL,
                brand TEXT NOT NULL,
                catalog_no TEXT NOT NULL,
                lot_no TEXT NOT NULL,
                zone_name TEXT NOT NULL DEFAULT '实验台上层',
                location TEXT NOT NULL,
                purchase_date TEXT NOT NULL,
                operator_name TEXT NOT NULL,
                barcode TEXT NOT NULL,
                note TEXT NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_logs_sku ON inventory_logs(sku_key)")
        db.execSQL("CREATE INDEX idx_logs_barcode ON inventory_logs(barcode)")
        db.execSQL("CREATE INDEX idx_logs_zone ON inventory_logs(zone_name)")

        createZonesTableAndSeed(db)
        seedFromAssets(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE inventory_logs ADD COLUMN zone_name TEXT NOT NULL DEFAULT '实验台上层'")
            } catch (_: Exception) {
            }
            try {
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_logs_zone ON inventory_logs(zone_name)")
            } catch (_: Exception) {
            }
            createZonesTableAndSeed(db)
        }
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE inventory_logs ADD COLUMN name_en TEXT NOT NULL DEFAULT ''")
            } catch (_: Exception) {
            }
            try {
                db.execSQL("ALTER TABLE inventory_logs ADD COLUMN formula TEXT NOT NULL DEFAULT ''")
            } catch (_: Exception) {
            }
        }
        seedFromAssets(db)
    }

    private fun createZonesTableAndSeed(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS zones (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT UNIQUE NOT NULL,
                sheet_url TEXT NOT NULL,
                webhook_url TEXT NOT NULL DEFAULT '',
                sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        val defaults = listOf(
            "实验台上层",
            "实验台中层",
            "试剂柜第一层",
            "试剂柜第二层",
            "试剂柜第三层",
            "试剂柜第四层",
            "试剂柜第五层"
        )
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(
                "INSERT OR IGNORE INTO zones(name, sheet_url, webhook_url, sort_order) VALUES(?, ?, '', ?)"
            )
            defaults.forEachIndexed { idx, zName ->
                stmt.clearBindings()
                stmt.bindString(1, zName)
                stmt.bindString(2, "")
                stmt.bindLong(3, idx.toLong())
                stmt.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun seedFromAssets(db: SQLiteDatabase) {
        val raw = context.assets.open("cas_dict.json").bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val arr = JSONArray(raw)
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(
                "INSERT OR IGNORE INTO cas_dict(cas, name_cn, name_en, formula, hazard) VALUES(?, ?, ?, ?, ?)"
            )
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                stmt.clearBindings()
                stmt.bindString(1, obj.optString("cas"))
                stmt.bindString(2, obj.optString("name_cn"))
                stmt.bindString(3, obj.optString("name_en"))
                stmt.bindString(4, obj.optString("formula"))
                stmt.bindString(5, obj.optString("hazard"))
                stmt.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getCasCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM cas_dict", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun lookupByCas(cas: String): ChemicalEntry? {
        val clean = cas.trim()
        if (clean.isEmpty()) return null
        readableDatabase.rawQuery(
            "SELECT cas, name_cn, name_en, formula, hazard FROM cas_dict WHERE cas = ? LIMIT 1",
            arrayOf(clean)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return ChemicalEntry(
                cas = c.getString(0),
                nameCn = c.getString(1),
                nameEn = c.getString(2),
                formula = c.getString(3),
                hazard = c.getString(4)
            )
        }
    }

    fun upsertChemical(entry: ChemicalEntry) {
        val cv = ContentValues().apply {
            put("cas", entry.cas.trim())
            put("name_cn", entry.nameCn.trim())
            put("name_en", entry.nameEn.trim())
            put("formula", entry.formula.trim())
            put("hazard", entry.hazard.trim())
        }
        writableDatabase.insertWithOnConflict("cas_dict", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllZones(): List<LabZone> {
        val list = mutableListOf<LabZone>()
        readableDatabase.rawQuery(
            "SELECT id, name, sheet_url, webhook_url, sort_order FROM zones ORDER BY sort_order ASC, id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    LabZone(
                        id = c.getLong(0),
                        name = c.getString(1),
                        sheetUrl = c.getString(2),
                        webhookUrl = c.getString(3),
                        sortOrder = c.getInt(4)
                    )
                )
            }
        }
        return list
    }

    fun getZoneByName(name: String): LabZone? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        readableDatabase.rawQuery(
            "SELECT id, name, sheet_url, webhook_url, sort_order FROM zones WHERE name = ? LIMIT 1",
            arrayOf(clean)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return LabZone(
                id = c.getLong(0),
                name = c.getString(1),
                sheetUrl = c.getString(2),
                webhookUrl = c.getString(3),
                sortOrder = c.getInt(4)
            )
        }
    }

    fun upsertZone(zone: LabZone) {
        val cv = ContentValues().apply {
            put("name", zone.name.trim())
            put("sheet_url", zone.sheetUrl.trim())
            put("webhook_url", zone.webhookUrl.trim())
            put("sort_order", zone.sortOrder)
        }
        if (zone.id > 0L) {
            writableDatabase.update("zones", cv, "id = ?", arrayOf(zone.id.toString()))
        } else {
            writableDatabase.insertWithOnConflict("zones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun deleteZone(id: Long) {
        writableDatabase.delete("zones", "id = ?", arrayOf(id.toString()))
    }

    fun findZoneByQr(rawCode: String): LabZone? {
        val clean = rawCode.trim()
        if (clean.isEmpty()) return null

        val zones = getAllZones()
        val hint = ZoneQrHelper.extractZoneHintFromQr(clean)
        if (!hint.isNullOrBlank()) {
            val matched = zones.firstOrNull { it.name == hint }
            if (matched != null) return matched
        }

        val tab = ZoneQrHelper.extractTabParam(clean)
        if (!tab.isNullOrBlank()) {
            val matchedByTab = zones.firstOrNull { ZoneQrHelper.extractTabParam(it.sheetUrl) == tab }
            if (matchedByTab != null) return matchedByTab
        }

        val baseClean = ZoneQrHelper.stripChemScanAnchor(clean)
        if (baseClean.isNotEmpty() && baseClean != SyncManager.DEFAULT_DOCS_URL) {
            val matchedByUrl = zones.firstOrNull {
                val zu = ZoneQrHelper.stripChemScanAnchor(it.sheetUrl)
                zu.isNotEmpty() && zu != SyncManager.DEFAULT_DOCS_URL &&
                    zu.equals(baseClean, ignoreCase = true)
            }
            if (matchedByUrl != null) return matchedByUrl
        }
        return null
    }

    fun getZoneStatsMap(): Map<String, Pair<Int, Int>> {
        val map = mutableMapOf<String, Pair<Int, Int>>()
        readableDatabase.rawQuery(
            """
            SELECT zone_name, COUNT(*), COALESCE(SUM(qty), 0)
            FROM (
                SELECT zone_name, sku_key, COALESCE(SUM(delta_qty), 0) AS qty
                FROM inventory_logs
                GROUP BY zone_name, sku_key
                HAVING qty > 0
            )
            GROUP BY zone_name
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = c.getInt(1) to c.getInt(2)
            }
        }
        return map
    }

    fun lookupLastByBarcode(barcode: String): ParsedReagent? {
        val clean = barcode.trim()
        if (clean.isEmpty()) return null
        readableDatabase.rawQuery(
            """
            SELECT cas, name_cn, spec, purity, brand, catalog_no, lot_no, barcode
            FROM inventory_logs
            WHERE barcode = ?
            ORDER BY id DESC LIMIT 1
            """.trimIndent(),
            arrayOf(clean)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val cas = c.getString(0)
            val dict = lookupByCas(cas)
            return ParsedReagent(
                cas = cas,
                nameCn = c.getString(1),
                nameEn = dict?.nameEn.orEmpty(),
                formula = dict?.formula.orEmpty(),
                hazard = dict?.hazard.orEmpty(),
                spec = c.getString(2),
                purity = c.getString(3),
                brand = c.getString(4),
                catalogNo = c.getString(5),
                lotNo = c.getString(6),
                barcode = c.getString(7)
            )
        }
    }

    fun insertLog(log: InventoryLog): Long {
        val cv = ContentValues().apply {
            put("log_time", log.logTime)
            put("action_type", log.actionType)
            put("delta_qty", log.deltaQty)
            put("sku_key", log.skuKey)
            put("name_cn", log.nameCn)
            put("name_en", log.nameEn)
            put("formula", log.formula)
            put("cas", log.cas)
            put("spec", log.spec)
            put("purity", log.purity)
            put("brand", log.brand)
            put("catalog_no", log.catalogNo)
            put("lot_no", log.lotNo)
            put("zone_name", log.zoneName)
            put("location", log.location)
            put("purchase_date", log.purchaseDate)
            put("operator_name", log.operatorName)
            put("barcode", log.barcode)
            put("note", log.note)
            put("synced", if (log.synced) 1 else 0)
        }
        return writableDatabase.insert("inventory_logs", null, cv)
    }

    fun markSynced(logId: Long) {
        val cv = ContentValues().apply { put("synced", 1) }
        writableDatabase.update("inventory_logs", cv, "id = ?", arrayOf(logId.toString()))
    }

    fun deleteLog(logId: Long) {
        writableDatabase.delete("inventory_logs", "id = ?", arrayOf(logId.toString()))
    }

    fun getCurrentStockForSku(skuKey: String, zoneName: String? = null): Int {
        val sql: String
        val args: Array<String>
        if (zoneName.isNullOrBlank()) {
            sql = "SELECT COALESCE(SUM(delta_qty), 0) FROM inventory_logs WHERE sku_key = ?"
            args = arrayOf(skuKey)
        } else {
            sql = "SELECT COALESCE(SUM(delta_qty), 0) FROM inventory_logs WHERE sku_key = ? AND zone_name = ?"
            args = arrayOf(skuKey, zoneName)
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getStockSummaries(zoneFilter: String? = null): List<StockSummary> {
        val list = mutableListOf<StockSummary>()
        val hasZone = !zoneFilter.isNullOrBlank()
        val sql = buildString {
            append(
                """
                SELECT
                    sku_key,
                    MAX(name_cn),
                    MAX(cas),
                    MAX(spec),
                    MAX(purity),
                    MAX(brand),
                    zone_name,
                    MAX(location),
                    COALESCE(SUM(delta_qty), 0) AS qty,
                    MAX(log_time)
                FROM inventory_logs
                """.trimIndent()
            )
            if (hasZone) append(" WHERE zone_name = ?")
            append(" GROUP BY sku_key, zone_name ORDER BY MAX(id) DESC")
        }
        val args = if (hasZone) arrayOf(zoneFilter!!) else null
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                list.add(
                    StockSummary(
                        skuKey = c.getString(0),
                        nameCn = c.getString(1).orEmpty(),
                        cas = c.getString(2).orEmpty(),
                        spec = c.getString(3).orEmpty(),
                        purity = c.getString(4).orEmpty(),
                        brand = c.getString(5).orEmpty(),
                        zoneName = c.getString(6).orEmpty(),
                        location = c.getString(7).orEmpty(),
                        currentQty = c.getInt(8),
                        lastTime = c.getString(9).orEmpty()
                    )
                )
            }
        }
        return list
    }

    private fun queryLogs(whereClause: String? = null, args: Array<String>? = null): List<InventoryLog> {
        val sql = buildString {
            append(
                """
                SELECT id, log_time, action_type, delta_qty, sku_key, name_cn, name_en, formula, cas, spec,
                       purity, brand, catalog_no, lot_no, zone_name, location, purchase_date,
                       operator_name, barcode, note, synced
                FROM inventory_logs
                """.trimIndent()
            )
            if (!whereClause.isNullOrBlank()) {
                append(" WHERE ").append(whereClause)
            }
            append(" ORDER BY id DESC")
        }
        val list = mutableListOf<InventoryLog>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                list.add(
                    InventoryLog(
                        id = c.getLong(0),
                        logTime = c.getString(1),
                        actionType = c.getString(2),
                        deltaQty = c.getInt(3),
                        skuKey = c.getString(4),
                        nameCn = c.getString(5),
                        nameEn = c.getString(6),
                        formula = c.getString(7),
                        cas = c.getString(8),
                        spec = c.getString(9),
                        purity = c.getString(10),
                        brand = c.getString(11),
                        catalogNo = c.getString(12),
                        lotNo = c.getString(13),
                        zoneName = c.getString(14),
                        location = c.getString(15),
                        purchaseDate = c.getString(16),
                        operatorName = c.getString(17),
                        barcode = c.getString(18),
                        note = c.getString(19),
                        synced = c.getInt(20) == 1
                    )
                )
            }
        }
        return list
    }

    fun getAllLogs(zoneFilter: String? = null): List<InventoryLog> {
        return if (zoneFilter.isNullOrBlank()) {
            queryLogs()
        } else {
            queryLogs("zone_name = ?", arrayOf(zoneFilter))
        }
    }

    fun getUnsyncedLogs(zoneFilter: String? = null): List<InventoryLog> {
        return if (zoneFilter.isNullOrBlank()) {
            queryLogs("synced = 0")
        } else {
            queryLogs("synced = 0 AND zone_name = ?", arrayOf(zoneFilter))
        }
    }

    fun logsToTsv(logs: List<InventoryLog>): String {
        fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
        return logs.joinToString("\n") { log ->
            listOf(
                log.logTime,
                log.actionType,
                log.deltaQty.toString(),
                log.skuKey,
                log.nameCn,
                log.cas,
                log.spec,
                log.purity,
                log.brand,
                log.catalogNo,
                log.lotNo,
                log.zoneName,
                log.location,
                log.purchaseDate,
                log.operatorName,
                log.barcode,
                log.note
            ).joinToString("\t") { clean(it) }
        }
    }

    fun exportLogsToCsv(context: Context, zoneFilter: String? = null): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "chemscan_inventory_logs.csv")
        val header = listOf(
            "流水时间", "操作类型", "变动数量(瓶)", "SKU唯一键", "样品名称",
            "CAS号", "规格/单瓶质量", "纯度/级别", "品牌/厂家", "货号",
            "批号", "所属分区", "具体位置", "购买时间", "操作人", "厂家条码/二维码", "备注"
        )
        fun esc(s: String): String = "\"${s.replace("\"", "\"\"")}\""
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.append(header.joinToString(",") { esc(it) }).append('\n')
        for (log in getAllLogs(zoneFilter)) {
            sb.append(
                listOf(
                    log.logTime, log.actionType, log.deltaQty.toString(), log.skuKey,
                    log.nameCn, log.cas, log.spec, log.purity, log.brand, log.catalogNo,
                    log.lotNo, log.zoneName, log.location, log.purchaseDate, log.operatorName,
                    log.barcode, log.note
                ).joinToString(",") { esc(it) }
            ).append('\n')
        }
        FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        return file
    }

    companion object {
        private const val DB_NAME = "chemscan_local.db"
        private const val DB_VERSION = 3
    }
}
