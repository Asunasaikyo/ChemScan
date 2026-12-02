package com.lab.chemscan

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton

class ZonesActivity : AppCompatActivity() {

    private lateinit var db: CasDatabase
    private lateinit var listZones: ListView
    private var zones: List<LabZone> = emptyList()
    private var statsMap: Map<String, Pair<Int, Int>> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_zones)

        db = CasDatabase(this)
        listZones = findViewById(R.id.listZones)

        findViewById<MaterialButton>(R.id.btnZonesBack).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnAddZone).setOnClickListener {
            showEditZoneDialog(null)
        }

        refreshZones()
    }

    private fun refreshZones() {
        zones = db.getAllZones()
        statsMap = db.getZoneStatsMap()
        listZones.adapter = ZoneAdapter()
    }

    private fun showEditZoneDialog(existing: LabZone?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_zone, null)
        val etName = view.findViewById<EditText>(R.id.etZoneName)
        val etSheetUrl = view.findViewById<EditText>(R.id.etZoneSheetUrl)
        val etWebhookUrl = view.findViewById<EditText>(R.id.etZoneWebhookUrl)

        if (existing != null) {
            etName.setText(existing.name)
            etSheetUrl.setText(existing.sheetUrl)
            etWebhookUrl.setText(existing.webhookUrl)
        } else {
            etSheetUrl.setText("")
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增试剂分区" else "编辑分区：${existing.name}")
            .setView(view)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "分区名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val updated = LabZone(
                    id = existing?.id ?: 0L,
                    name = name,
                    sheetUrl = etSheetUrl.text.toString().trim(),
                    webhookUrl = etWebhookUrl.text.toString().trim(),
                    sortOrder = existing?.sortOrder ?: zones.size
                )
                db.upsertZone(updated)
                refreshZones()
                Toast.makeText(this, "已保存分区：$name", Toast.LENGTH_SHORT).show()
            }

        if (existing != null && zones.size > 1) {
            builder.setNeutralButton("删除") { _, _ ->
                db.deleteZone(existing.id)
                refreshZones()
                Toast.makeText(this, "已删除分区：${existing.name}", Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    private fun showQrStickerDialog(zone: LabZone) {
        val settings = SyncManager.loadSettings(this)
        val content = ZoneQrHelper.buildZoneQrContent(zone, settings.docsUrl)
        val bmp = ZoneQrHelper.createZoneStickerBitmap(zone.name, content)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_qr_preview, null)
        view.findViewById<ImageView>(R.id.ivQrSticker).setImageBitmap(bmp)
        view.findViewById<TextView>(R.id.tvQrContentPreview).text = content

        AlertDialog.Builder(this)
            .setTitle("${zone.name} - 一码两用贴纸")
            .setView(view)
            .setNegativeButton("关闭", null)
            .setNeutralButton("设为当前扫描区") { _, _ ->
                SyncManager.setActiveZone(this, zone.name)
                Toast.makeText(this, "已切换到：${zone.name}", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setPositiveButton("保存/分享打印") { _, _ ->
                val file = ZoneQrHelper.saveStickerToCache(this, zone.name, bmp)
                val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "分享或打印 ${zone.name} 二维码贴纸"))
            }
            .show()
    }

    private inner class ZoneAdapter : BaseAdapter() {
        override fun getCount(): Int = zones.size
        override fun getItem(position: Int): Any = zones[position]
        override fun getItemId(position: Int): Long = zones[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@ZonesActivity)
                .inflate(R.layout.item_zone, parent, false)
            val zone = zones[position]
            val tvName = view.findViewById<TextView>(R.id.tvZoneName)
            val tvStats = view.findViewById<TextView>(R.id.tvZoneStats)
            val tvUrl = view.findViewById<TextView>(R.id.tvZoneUrlStatus)
            val btnQr = view.findViewById<MaterialButton>(R.id.btnZoneQr)
            val btnEdit = view.findViewById<MaterialButton>(R.id.btnZoneEdit)
            val btnOpen = view.findViewById<MaterialButton>(R.id.btnZoneOpen)

            val (kinds, bottles) = statsMap[zone.name] ?: (0 to 0)
            tvName.text = zone.name
            tvStats.text = "${kinds}种 / ${bottles}瓶"

            val settings = SyncManager.loadSettings(this@ZonesActivity)
            val effectiveUrl = SyncManager.resolveZoneUrl(zone, settings)
            val tab = ZoneQrHelper.extractTabParam(effectiveUrl)
            tvUrl.text = if (!tab.isNullOrBlank()) {
                "已绑定分区Sheet (?tab=$tab)：$effectiveUrl"
            } else if (zone.sheetUrl.isNotBlank() && zone.sheetUrl != SyncManager.DEFAULT_DOCS_URL) {
                "已绑定分区链接：$effectiveUrl"
            } else {
                "跟随设置主链接：$effectiveUrl"
            }

            btnQr.setOnClickListener { showQrStickerDialog(zone) }
            btnEdit.setOnClickListener { showEditZoneDialog(zone) }
            btnOpen.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(effectiveUrl)))
                } catch (e: Exception) {
                    Toast.makeText(this@ZonesActivity, "无法打开链接: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            return view
        }
    }
}
