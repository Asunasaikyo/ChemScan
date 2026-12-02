package com.lab.chemscan

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors

class RecordsActivity : AppCompatActivity() {

    private lateinit var db: CasDatabase
    private lateinit var btnTabStock: MaterialButton
    private lateinit var btnTabLogs: MaterialButton
    private lateinit var btnFilterZone: MaterialButton
    private lateinit var tvSummaryBanner: TextView
    private lateinit var listRecords: ListView

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var showLogsTab = false
    private var selectedZoneFilter: String? = null
    private var currentStocks: List<StockSummary> = emptyList()
    private var currentLogs: List<InventoryLog> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_records)

        db = CasDatabase(this)
        btnTabStock = findViewById(R.id.btnTabStock)
        btnTabLogs = findViewById(R.id.btnTabLogs)
        btnFilterZone = findViewById(R.id.btnFilterZone)
        tvSummaryBanner = findViewById(R.id.tvSummaryBanner)
        listRecords = findViewById(R.id.listRecords)

        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<MaterialButton>(R.id.btnOpenDocsFromRecords).setOnClickListener {
            val settings = SyncManager.loadSettings(this)
            val zoneName = selectedZoneFilter ?: settings.activeZone
            val zone = db.getZoneByName(zoneName)
            val url = SyncManager.resolveZoneUrl(zone, settings)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                Toast.makeText(this, "无法打开链接: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        btnTabStock.setOnClickListener {
            showLogsTab = false
            refreshData()
        }

        btnTabLogs.setOnClickListener {
            showLogsTab = true
            refreshData()
        }

        btnFilterZone.setOnClickListener {
            showZoneFilterDialog()
        }

        findViewById<MaterialButton>(R.id.btnCopyTsv).setOnClickListener {
            val unsynced = db.getUnsyncedLogs(selectedZoneFilter)
            val target = unsynced.ifEmpty { db.getAllLogs(selectedZoneFilter) }
            if (target.isEmpty()) {
                Toast.makeText(this, "当前筛选范围内暂无流水记录", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val tsv = db.logsToTsv(target)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("chemscan_logs", tsv))
            val scope = selectedZoneFilter ?: "全部分区"
            Toast.makeText(
                this,
                "已复制[$scope] ${target.size} 条17列流水，去金山表格直接粘贴即可",
                Toast.LENGTH_LONG
            ).show()
        }

        findViewById<MaterialButton>(R.id.btnRetrySync).setOnClickListener {
            val settings = SyncManager.loadSettings(this)
            val unsynced = db.getUnsyncedLogs(selectedZoneFilter)
            if (unsynced.isEmpty()) {
                Toast.makeText(this, "所有记录均已同步", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val zoneWebhookMap = db.getAllZones().associate { it.name to it.webhookUrl }
            val hasAnyWebhook = settings.webhookUrl.isNotBlank() ||
                unsynced.any { !zoneWebhookMap[it.zoneName].isNullOrBlank() }
            if (!hasAnyWebhook) {
                Toast.makeText(this, "请先在主页“设置”或“分区码”里填写 Webhook URL", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "正在补传 ${unsynced.size} 条记录...", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                var okCount = 0
                var lastErr = ""
                for (log in unsynced.reversed()) {
                    val overrideUrl = zoneWebhookMap[log.zoneName].orEmpty()
                    val (ok, msg) = SyncManager.pushLog(log, settings, overrideUrl)
                    if (ok) {
                        db.markSynced(log.id)
                        okCount++
                    } else {
                        lastErr = msg
                    }
                }
                runOnUiThread {
                    val msg = if (okCount == unsynced.size) {
                        "补传完成：全部 $okCount 条已同步"
                    } else {
                        "补传 $okCount/${unsynced.size} 条，失败原因：$lastErr"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    refreshData()
                }
            }
        }

        findViewById<MaterialButton>(R.id.btnExportCsv).setOnClickListener {
            val logs = db.getAllLogs(selectedZoneFilter)
            if (logs.isEmpty()) {
                Toast.makeText(this, "暂无数据可导出", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val file = db.exportLogsToCsv(this, selectedZoneFilter)
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "导出并分享试剂流水 CSV"))
        }

        listRecords.setOnItemLongClickListener { _, _, position, _ ->
            if (!showLogsTab || position !in currentLogs.indices) return@setOnItemLongClickListener false
            val item = currentLogs[position]
            AlertDialog.Builder(this)
                .setTitle("删除该条流水？")
                .setMessage("[${item.zoneName}] ${item.actionType} ${item.nameCn} (${item.deltaQty} 瓶)\n时间：${item.logTime}")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    db.deleteLog(item.id)
                    refreshData()
                }
                .show()
            true
        }

        refreshData()
    }

    private fun showZoneFilterDialog() {
        val zones = db.getAllZones().map { it.name }
        val options = listOf("全部分区") + zones
        val currentIdx = if (selectedZoneFilter == null) 0 else options.indexOf(selectedZoneFilter).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("按分区查看台账")
            .setSingleChoiceItems(options.toTypedArray(), currentIdx) { dialog, which ->
                selectedZoneFilter = if (which == 0) null else options[which]
                refreshData()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshData() {
        currentStocks = db.getStockSummaries(selectedZoneFilter)
        currentLogs = db.getAllLogs(selectedZoneFilter)
        val unsyncedCount = currentLogs.count { !it.synced }
        val totalBottles = currentStocks.sumOf { it.currentQty.coerceAtLeast(0) }
        val activeKinds = currentStocks.count { it.currentQty > 0 }
        val scopeLabel = selectedZoneFilter ?: "全部分区"

        btnFilterZone.text = "筛选分区：$scopeLabel ▼"
        tvSummaryBanner.text =
            "[$scopeLabel] 品种：$activeKinds 种  |  现存：$totalBottles 瓶  |  流水：${currentLogs.size} 条（未同步 $unsyncedCount）"

        if (showLogsTab) {
            btnTabLogs.setBackgroundColor(ContextCompat.getColor(this, R.color.brand_primary))
            btnTabLogs.setTextColor(ContextCompat.getColor(this, android.R.color.white))
            btnTabStock.setBackgroundColor(ContextCompat.getColor(this, android.R.color.transparent))
            btnTabStock.setTextColor(ContextCompat.getColor(this, R.color.brand_primary))
            listRecords.adapter = LogsAdapter()
        } else {
            btnTabStock.setBackgroundColor(ContextCompat.getColor(this, R.color.brand_primary))
            btnTabStock.setTextColor(ContextCompat.getColor(this, android.R.color.white))
            btnTabLogs.setBackgroundColor(ContextCompat.getColor(this, android.R.color.transparent))
            btnTabLogs.setTextColor(ContextCompat.getColor(this, R.color.brand_primary))
            listRecords.adapter = StockAdapter()
        }
    }

    private inner class StockAdapter : BaseAdapter() {
        override fun getCount(): Int = currentStocks.size
        override fun getItem(position: Int): Any = currentStocks[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@RecordsActivity)
                .inflate(R.layout.item_record, parent, false)
            val s = currentStocks[position]
            val tvTitle = view.findViewById<TextView>(R.id.tvItemTitle)
            val tvBadge = view.findViewById<TextView>(R.id.tvItemBadge)
            val tvSub = view.findViewById<TextView>(R.id.tvItemSub)

            tvTitle.text = "${s.nameCn} (${s.spec.ifBlank { "未标规格" }})"
            tvBadge.text = "${s.currentQty} 瓶"
            tvBadge.setTextColor(
                ContextCompat.getColor(
                    this@RecordsActivity,
                    if (s.currentQty <= 0) R.color.mode_out_bg else R.color.mode_in_bg
                )
            )
            val loc = if (s.location.isNotBlank()) "·${s.location}" else ""
            tvSub.text = "分区: ${s.zoneName}$loc | CAS: ${s.cas.ifBlank { "-" }} | ${s.purity.ifBlank { "-" }} | ${s.brand.ifBlank { "-" }}"
            return view
        }
    }

    private inner class LogsAdapter : BaseAdapter() {
        override fun getCount(): Int = currentLogs.size
        override fun getItem(position: Int): Any = currentLogs[position]
        override fun getItemId(position: Int): Long = currentLogs[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@RecordsActivity)
                .inflate(R.layout.item_record, parent, false)
            val log = currentLogs[position]
            val tvTitle = view.findViewById<TextView>(R.id.tvItemTitle)
            val tvBadge = view.findViewById<TextView>(R.id.tvItemBadge)
            val tvSub = view.findViewById<TextView>(R.id.tvItemSub)

            tvTitle.text = "[${log.actionType}] ${log.nameCn} (${log.spec.ifBlank { "-" }})"
            val sign = if (log.deltaQty > 0) "+${log.deltaQty}" else log.deltaQty.toString()
            val syncTag = if (log.synced) "已同步" else "待同步"
            tvBadge.text = "$sign 瓶 ($syncTag)"
            tvBadge.setTextColor(
                ContextCompat.getColor(
                    this@RecordsActivity,
                    if (log.deltaQty > 0) R.color.mode_in_bg else R.color.mode_out_bg
                )
            )
            val loc = if (log.location.isNotBlank()) "·${log.location}" else ""
            tvSub.text = "${log.logTime} | ${log.zoneName}$loc | CAS:${log.cas.ifBlank { "-" }} | ${log.brand.ifBlank { "-" }}"
            return view
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdown()
    }
}
