package com.lab.chemscan

enum class WebhookMode(val id: String) {
    WPS_AIRSCRIPT("wps_airscript"),
    GENERIC_JSON("generic"),
    WECOM_SMARTSHEET("wecom");

    companion object {
        fun fromId(id: String?): WebhookMode = when (id) {
            WECOM_SMARTSHEET.id -> WECOM_SMARTSHEET
            GENERIC_JSON.id -> GENERIC_JSON
            else -> WPS_AIRSCRIPT
        }
    }
}

data class ChemicalEntry(
    val cas: String,
    val nameCn: String,
    val nameEn: String,
    val formula: String,
    val hazard: String
)

data class ParsedReagent(
    val cas: String = "",
    val nameCn: String = "",
    val nameEn: String = "",
    val formula: String = "",
    val hazard: String = "",
    val spec: String = "",
    val purity: String = "",
    val brand: String = "",
    val catalogNo: String = "",
    val lotNo: String = "",
    val barcode: String = "",
    val rawText: String = "",
    val fromCasDict: Boolean = false,
    val ocrCandidateName: String = ""
)

data class InventoryLog(
    val id: Long = 0L,
    val logTime: String,
    val actionType: String,
    val deltaQty: Int,
    val skuKey: String,
    val nameCn: String,
    val nameEn: String = "",
    val formula: String = "",
    val cas: String,
    val spec: String,
    val purity: String,
    val brand: String,
    val catalogNo: String,
    val lotNo: String,
    val zoneName: String,
    val location: String,
    val purchaseDate: String,
    val operatorName: String,
    val barcode: String,
    val note: String,
    val synced: Boolean = false
)

data class StockSummary(
    val skuKey: String,
    val nameCn: String,
    val cas: String,
    val spec: String,
    val purity: String,
    val brand: String,
    val zoneName: String,
    val location: String,
    val currentQty: Int,
    val lastTime: String
)

data class LabZone(
    val id: Long = 0L,
    val name: String,
    val sheetUrl: String,
    val webhookUrl: String = "",
    val sortOrder: Int = 0
)
