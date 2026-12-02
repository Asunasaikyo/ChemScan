package com.lab.chemscan

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class SyncSettings(
    val docsUrl: String,
    val webhookUrl: String,
    val webhookToken: String,
    val webhookMode: WebhookMode,
    val operatorName: String,
    val defaultLocation: String,
    val activeZone: String
)

object SyncManager {

    const val DEFAULT_DOCS_URL = "https://www.kdocs.cn"
    const val DEFAULT_ZONE = "实验台上层"
    private const val PREF_NAME = "chemscan_prefs"
    private const val KEY_DOCS_URL = "docs_url"
    private const val KEY_WEBHOOK_URL = "webhook_url"
    private const val KEY_WEBHOOK_TOKEN = "webhook_token"
    private const val KEY_WEBHOOK_MODE = "webhook_mode"
    private const val KEY_OPERATOR = "operator_name"
    private const val KEY_LOCATION = "default_location"
    private const val KEY_ACTIVE_ZONE = "active_zone"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun loadSettings(context: Context): SyncSettings {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val rawDocs = sp.getString(KEY_DOCS_URL, DEFAULT_DOCS_URL).orEmpty().trim()
        val docsUrl = rawDocs.ifBlank { DEFAULT_DOCS_URL }
        return SyncSettings(
            docsUrl = docsUrl,
            webhookUrl = sp.getString(KEY_WEBHOOK_URL, "").orEmpty(),
            webhookToken = sp.getString(KEY_WEBHOOK_TOKEN, "").orEmpty(),
            webhookMode = WebhookMode.fromId(sp.getString(KEY_WEBHOOK_MODE, WebhookMode.WPS_AIRSCRIPT.id)),
            operatorName = sp.getString(KEY_OPERATOR, "课题组").orEmpty().ifBlank { "课题组" },
            defaultLocation = sp.getString(KEY_LOCATION, "").orEmpty(),
            activeZone = sp.getString(KEY_ACTIVE_ZONE, DEFAULT_ZONE).orEmpty().ifBlank { DEFAULT_ZONE }
        )
    }

    fun resolveZoneUrl(zone: LabZone?, settings: SyncSettings): String {
        val zUrl = zone?.sheetUrl?.trim().orEmpty()
        return if (zUrl.isNotEmpty() && zUrl != DEFAULT_DOCS_URL) {
            zUrl
        } else {
            settings.docsUrl.trim().ifBlank { DEFAULT_DOCS_URL }
        }
    }

    fun saveSettings(context: Context, settings: SyncSettings) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_DOCS_URL, settings.docsUrl.trim().ifBlank { DEFAULT_DOCS_URL })
            .putString(KEY_WEBHOOK_URL, settings.webhookUrl.trim())
            .putString(KEY_WEBHOOK_TOKEN, settings.webhookToken.trim())
            .putString(KEY_WEBHOOK_MODE, settings.webhookMode.id)
            .putString(KEY_OPERATOR, settings.operatorName.trim().ifBlank { "课题组" })
            .putString(KEY_LOCATION, settings.defaultLocation.trim())
            .putString(KEY_ACTIVE_ZONE, settings.activeZone.trim().ifBlank { DEFAULT_ZONE })
            .apply()
    }

    fun setActiveZone(context: Context, zoneName: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE_ZONE, zoneName.trim().ifBlank { DEFAULT_ZONE })
            .apply()
    }

    private fun buildFlatArgs(log: InventoryLog): JSONObject {
        return JSONObject().apply {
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
        }
    }

    fun buildPayload(log: InventoryLog, mode: WebhookMode): String {
        return when (mode) {
            WebhookMode.WPS_AIRSCRIPT -> {
                JSONObject()
                    .put("Context", JSONObject().put("argv", buildFlatArgs(log)))
                    .toString()
            }

            WebhookMode.GENERIC_JSON -> {
                buildFlatArgs(log).toString()
            }

            WebhookMode.WECOM_SMARTSHEET -> {
                val values = JSONObject().apply {
                    put("流水时间", log.logTime)
                    put("操作类型", log.actionType)
                    put("变动数量(瓶)", log.deltaQty)
                    put("SKU唯一键", log.skuKey)
                    put("样品名称", log.nameCn)
                    put("CAS号", log.cas)
                    put("规格/单瓶质量", log.spec)
                    put("纯度/级别", log.purity)
                    put("品牌/厂家", log.brand)
                    put("货号", log.catalogNo)
                    put("批号", log.lotNo)
                    put("所属分区", log.zoneName)
                    put("具体位置", log.location)
                    put("购买时间", log.purchaseDate)
                    put("操作人", log.operatorName)
                    put("厂家条码/二维码", log.barcode)
                    put("备注", log.note)
                }
                val record = JSONObject().put("values", values)
                JSONObject().put("add_records", JSONArray().put(record)).toString()
            }
        }
    }

    fun pushLog(
        log: InventoryLog,
        settings: SyncSettings,
        zoneWebhookOverride: String = ""
    ): Pair<Boolean, String> {
        val url = zoneWebhookOverride.trim().ifEmpty { settings.webhookUrl.trim() }
        if (url.isEmpty()) {
            return false to "未配置 Webhook"
        }
        if (settings.webhookMode == WebhookMode.WPS_AIRSCRIPT && settings.webhookToken.isBlank()) {
            return false to "请先在设置中填写 AirScript-Token"
        }
        return try {
            val json = buildPayload(log, settings.webhookMode)
            val body = json.toRequestBody(JSON_MEDIA)
            val reqBuilder = Request.Builder().url(url).post(body)
            if (settings.webhookMode == WebhookMode.WPS_AIRSCRIPT && settings.webhookToken.isNotBlank()) {
                reqBuilder.addHeader("AirScript-Token", settings.webhookToken.trim())
            }
            val req = reqBuilder.build()
            client.newCall(req).execute().use { resp ->
                val respText = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    if (respText.contains("\"errcode\"") && !respText.contains("\"errcode\":0")) {
                        false to "接口返回异常: $respText"
                    } else if (settings.webhookMode == WebhookMode.WPS_AIRSCRIPT && respText.contains("\"error\"")) {
                        false to "AirScript异常: ${respText.take(100)}"
                    } else {
                        true to "已同步总表与[${log.zoneName}]"
                    }
                } else {
                    false to "HTTP ${resp.code}: ${respText.take(80)}"
                }
            }
        } catch (e: Exception) {
            false to "网络异常: ${e.message ?: "unknown"}"
        }
    }
}
