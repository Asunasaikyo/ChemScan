package com.lab.chemscan

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.android.material.button.MaterialButton
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var btnModeToggle: MaterialButton
    private lateinit var btnActiveZone: MaterialButton
    private lateinit var btnPauseScan: MaterialButton
    private lateinit var btnTorch: MaterialButton
    private lateinit var tvScanStatus: TextView
    private lateinit var tvLastOcrDebug: TextView

    private lateinit var db: CasDatabase
    private lateinit var cameraExecutor: ExecutorService
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val barcodeScanner by lazy { BarcodeScanning.getClient() }
    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    private var camera: Camera? = null
    private var torchEnabled = false
    private var isInboundMode = true
    private var isScanPaused = false
    private var isDialogShowing = false
    private var lastAnalyzeMs = 0L
    private var lastZoneLockMs = 0L
    private var lastRawOcr = ""
    private var lastBarcodes: List<String> = emptyList()

    // 连续 2 帧相同 CAS 才锁定，杜绝镜头扫过时截断成半截 CAS（如 865-47-4 截成 65-47-4）
    private var pendingCas = ""
    private var pendingCasHits = 0

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, "需要相机权限才能扫描试剂瓶", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = CasDatabase(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        previewView = findViewById(R.id.previewView)
        btnModeToggle = findViewById(R.id.btnModeToggle)
        btnActiveZone = findViewById(R.id.btnActiveZone)
        btnPauseScan = findViewById(R.id.btnPauseScan)
        btnTorch = findViewById(R.id.btnTorch)
        tvScanStatus = findViewById(R.id.tvScanStatus)
        tvLastOcrDebug = findViewById(R.id.tvLastOcrDebug)

        val casCount = db.getCasCount()
        tvLastOcrDebug.text = "本地离线 CAS 库已就绪：$casCount 种常用试剂"

        updateModeButton()
        refreshZoneBanner()

        btnModeToggle.setOnClickListener {
            isInboundMode = !isInboundMode
            updateModeButton()
        }

        btnActiveZone.setOnClickListener {
            showZoneQuickPicker()
        }

        findViewById<MaterialButton>(R.id.btnZones).setOnClickListener {
            startActivity(Intent(this, ZonesActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.btnRecords).setOnClickListener {
            startActivity(Intent(this, RecordsActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.btnDocs).setOnClickListener {
            val settings = SyncManager.loadSettings(this)
            val zone = db.getZoneByName(settings.activeZone)
            val targetUrl = SyncManager.resolveZoneUrl(zone, settings)
            openDocsUrl(targetUrl)
        }

        findViewById<MaterialButton>(R.id.btnSettings).setOnClickListener {
            showSettingsDialog()
        }

        btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (cam.cameraInfo.hasFlashUnit()) {
                torchEnabled = !torchEnabled
                cam.cameraControl.enableTorch(torchEnabled)
                btnTorch.text = if (torchEnabled) "关手电筒" else getString(R.string.btn_torch)
            } else {
                Toast.makeText(this, "当前相机不支持闪光灯", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnManual).setOnClickListener {
            val parsed = LabelParser.parse(lastRawOcr, lastBarcodes) { cas -> db.lookupByCas(cas) }
            showConfirmDialog(parsed, isManual = true)
        }

        btnPauseScan.setOnClickListener {
            isScanPaused = !isScanPaused
            resetPendingCas()
            btnPauseScan.text = if (isScanPaused) getString(R.string.btn_resume) else getString(R.string.btn_pause)
            tvScanStatus.text = if (isScanPaused) "已暂停扫描（点击“继续扫描”恢复）" else getString(R.string.scan_hint)
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshZoneBanner()
    }

    private fun resetPendingCas() {
        pendingCas = ""
        pendingCasHits = 0
    }

    private fun refreshZoneBanner() {
        val zoneName = SyncManager.loadSettings(this).activeZone
        btnActiveZone.text = "当前分区：$zoneName ▼"
    }

    private fun updateModeButton() {
        if (isInboundMode) {
            btnModeToggle.text = getString(R.string.mode_in)
            btnModeToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.mode_in_bg))
        } else {
            btnModeToggle.text = getString(R.string.mode_out)
            btnModeToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.mode_out_bg))
        }
    }

    private fun showZoneQuickPicker() {
        val zones = db.getAllZones()
        if (zones.isEmpty()) return
        val statsMap = db.getZoneStatsMap()
        val active = SyncManager.loadSettings(this).activeZone
        val labels = zones.map { z ->
            val (kinds, bottles) = statsMap[z.name] ?: (0 to 0)
            "${z.name}（${kinds}种 / ${bottles}瓶）"
        }.toTypedArray()
        val checkedIdx = zones.indexOfFirst { it.name == active }.coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("切换当前录入分区")
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = zones[which].name
                SyncManager.setActiveZone(this, chosen)
                refreshZoneBanner()
                tvScanStatus.text = "当前已锁定分区：$chosen，请对准瓶身"
                dialog.dismiss()
            }
            .setNeutralButton("管理分区与二维码") { _, _ ->
                startActivity(Intent(this, ZonesActivity::class.java))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        processFrame(imageProxy)
                    }
                }

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analyzer
                )
            } catch (e: Exception) {
                Toast.makeText(this, "相机启动失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun processFrame(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (isScanPaused || isDialogShowing || now - lastAnalyzeMs < 280L) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        lastAnalyzeMs = now
        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        val barcodeTask = barcodeScanner.process(inputImage)
        val textTask = textRecognizer.process(inputImage)

        Tasks.whenAllComplete(barcodeTask, textTask)
            .addOnCompleteListener {
                try {
                    val barcodes = if (barcodeTask.isSuccessful) {
                        barcodeTask.result.mapNotNull { it.rawValue }.filter { it.isNotBlank() }
                    } else {
                        emptyList()
                    }

                    // 1. 优先识别是否为「区域二维码」（扫柜门二维码直接锁区）
                    val matchedZone = findOrAutoCreateZone(barcodes)
                    if (matchedZone != null) {
                        resetPendingCas()
                        if (now - lastZoneLockMs > 2000L) {
                            lastZoneLockMs = now
                            SyncManager.setActiveZone(this, matchedZone.name)
                            runOnUiThread {
                                if (!isDialogShowing) {
                                    triggerBeepVibration()
                                    refreshZoneBanner()
                                    tvScanStatus.text = "已扫区码锁定【${matchedZone.name}】，请直接扫该区瓶子"
                                    Toast.makeText(
                                        this,
                                        "已切换分区：${matchedZone.name}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                        return@addOnCompleteListener
                    }

                    // 2. 按试剂标签解析（优先锁定 CAS 号）
                    val ocrText = if (textTask.isSuccessful) {
                        textTask.result.text.orEmpty()
                    } else {
                        ""
                    }

                    lastRawOcr = ocrText
                    lastBarcodes = barcodes

                    val parsed = LabelParser.parse(ocrText, barcodes) { cas -> db.lookupByCas(cas) }
                    val cachedByBarcode = if (parsed.cas.isEmpty() && barcodes.isNotEmpty()) {
                        db.lookupLastByBarcode(barcodes.first())
                    } else {
                        null
                    }

                    val previewSnippet = ocrText.replace('\n', ' ').trim().take(60)
                    runOnUiThread {
                        if (isDialogShowing) return@runOnUiThread

                        if (previewSnippet.isNotEmpty()) {
                            tvLastOcrDebug.text = "实时识字: $previewSnippet"
                        }

                        if (parsed.cas.isNotEmpty()) {
                            if (parsed.cas == pendingCas) {
                                pendingCasHits++
                            } else {
                                pendingCas = parsed.cas
                                pendingCasHits = 1
                            }

                            if (pendingCasHits >= 2) {
                                resetPendingCas()
                                triggerBeepVibration()
                                showConfirmDialog(parsed, isManual = false)
                            } else {
                                tvScanStatus.text = "检测到 CAS: ${parsed.cas}，请稳住镜头确认..."
                            }
                        } else if (cachedByBarcode != null) {
                            resetPendingCas()
                            triggerBeepVibration()
                            showConfirmDialog(cachedByBarcode, isManual = false)
                        } else {
                            resetPendingCas()
                        }
                    }
                } finally {
                    imageProxy.close()
                }
            }
    }

    private fun findOrAutoCreateZone(barcodes: List<String>): LabZone? {
        for (code in barcodes) {
            val found = db.findZoneByQr(code)
            if (found != null) return found

            val hint = ZoneQrHelper.extractZoneHintFromQr(code)
            if (!hint.isNullOrBlank()) {
                val cleanUrl = ZoneQrHelper.stripChemScanAnchor(code)
                val created = LabZone(
                    name = hint,
                    sheetUrl = if (cleanUrl == SyncManager.DEFAULT_DOCS_URL) "" else cleanUrl,
                    sortOrder = db.getAllZones().size
                )
                db.upsertZone(created)
                return db.getZoneByName(hint) ?: created
            }
        }
        return null
    }

    private fun showConfirmDialog(initial: ParsedReagent, isManual: Boolean) {
        if (isDialogShowing) return
        isDialogShowing = true

        val settings = SyncManager.loadSettings(this)
        val zones = db.getAllZones()
        val zoneNames = zones.map { it.name }.ifEmpty { listOf(SyncManager.DEFAULT_ZONE) }
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_confirm_reagent, null)

        val tvStockInfo = dialogView.findViewById<TextView>(R.id.tvDialogStockInfo)
        val rgAction = dialogView.findViewById<RadioGroup>(R.id.rgActionType)
        val rbIn = dialogView.findViewById<RadioButton>(R.id.rbActionIn)
        val rbOut = dialogView.findViewById<RadioButton>(R.id.rbActionOut)
        val btnMinus = dialogView.findViewById<MaterialButton>(R.id.btnQtyMinus)
        val btnPlus = dialogView.findViewById<MaterialButton>(R.id.btnQtyPlus)
        val etQuantity = dialogView.findViewById<EditText>(R.id.etQuantity)

        val etCas = dialogView.findViewById<EditText>(R.id.etCas)
        val btnLookupCas = dialogView.findViewById<MaterialButton>(R.id.btnLookupCas)
        val etNameCn = dialogView.findViewById<EditText>(R.id.etNameCn)
        val etNameEn = dialogView.findViewById<EditText>(R.id.etNameEn)
        val etFormula = dialogView.findViewById<EditText>(R.id.etFormula)
        val etSpec = dialogView.findViewById<EditText>(R.id.etSpec)
        val etPurity = dialogView.findViewById<EditText>(R.id.etPurity)
        val etBrand = dialogView.findViewById<EditText>(R.id.etBrand)
        val etCatalogNo = dialogView.findViewById<EditText>(R.id.etCatalogNo)
        val etLotNo = dialogView.findViewById<EditText>(R.id.etLotNo)
        val spZone = dialogView.findViewById<Spinner>(R.id.spZone)
        val etLocation = dialogView.findViewById<EditText>(R.id.etLocation)
        val etPurchaseDate = dialogView.findViewById<EditText>(R.id.etPurchaseDate)
        val etNote = dialogView.findViewById<EditText>(R.id.etNote)

        if (isInboundMode) rbIn.isChecked = true else rbOut.isChecked = true

        val spAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, zoneNames).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spZone.adapter = spAdapter
        val defaultZoneIdx = zoneNames.indexOf(settings.activeZone).coerceAtLeast(0)
        spZone.setSelection(defaultZoneIdx)

        etCas.setText(initial.cas)
        etNameCn.setText(initial.nameCn)
        etNameEn.setText(initial.nameEn)
        etFormula.setText(initial.formula)
        etSpec.setText(initial.spec)
        etPurity.setText(initial.purity)
        etBrand.setText(initial.brand)
        etCatalogNo.setText(initial.catalogNo)
        etLotNo.setText(initial.lotNo)
        etLocation.setText(settings.defaultLocation)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        etPurchaseDate.setText(today)
        etNote.setText(initial.hazard)

        fun refreshStockBanner(extraStatus: String = "") {
            val selectedZone = spZone.selectedItem?.toString() ?: settings.activeZone
            val sku = LabelParser.buildSkuKey(
                etCas.text.toString(),
                etSpec.text.toString(),
                etNameCn.text.toString()
            )
            val zoneQty = db.getCurrentStockForSku(sku, selectedZone)
            val totalQty = db.getCurrentStockForSku(sku, null)
            val base = "SKU: $sku\n$selectedZone 余量：$zoneQty 瓶  |  全室总余量：$totalQty 瓶"
            tvStockInfo.text = if (extraStatus.isNotBlank()) "$extraStatus\n$base" else base
        }
        refreshStockBanner()

        fun lookupAndFillByCas(casInput: String, fallbackCn: String, showToast: Boolean) {
            val clean = casInput.trim()
            if (!LabelParser.isValidCas(clean)) {
                if (showToast) {
                    Toast.makeText(this, "CAS 格式或校验位不正确：$clean", Toast.LENGTH_SHORT).show()
                }
                return
            }

            // 1. 先查本地离线字典
            val local = db.lookupByCas(clean)
            if (local != null && local.nameCn.isNotBlank()) {
                etNameCn.setText(local.nameCn)
                if (local.nameEn.isNotBlank()) etNameEn.setText(local.nameEn)
                if (local.formula.isNotBlank()) etFormula.setText(local.formula)
                if (etNote.text.isNullOrBlank() && local.hazard.isNotBlank()) etNote.setText(local.hazard)
                refreshStockBanner("已从本地 CAS 字典匹配：${local.nameCn}")
                return
            }

            // 2. 本地未收录则联网查 PubChem + 中文翻译，并永久缓存回本地
            refreshStockBanner("正在按 CAS ($clean) 联网查询权威名称...")
            ioExecutor.execute {
                val remote = PubChemClient.fetchByCas(clean)
                if (remote != null) {
                    val resolvedCn = remote.nameCn.ifBlank { fallbackCn }
                    if (resolvedCn.isNotBlank() || remote.nameEn.isNotBlank()) {
                        db.upsertChemical(
                            ChemicalEntry(
                                cas = clean,
                                nameCn = resolvedCn,
                                nameEn = remote.nameEn,
                                formula = remote.formula,
                                hazard = ""
                            )
                        )
                    }
                    runOnUiThread {
                        if (!isDialogShowing) return@runOnUiThread
                        if (remote.nameCn.isNotBlank()) {
                            etNameCn.setText(remote.nameCn)
                        } else if (etNameCn.text.isNullOrBlank() && fallbackCn.isNotBlank()) {
                            etNameCn.setText(fallbackCn)
                        }
                        if (remote.nameEn.isNotBlank()) etNameEn.setText(remote.nameEn)
                        if (remote.formula.isNotBlank()) etFormula.setText(remote.formula)
                        refreshStockBanner("已联网匹配：${remote.nameCn.ifBlank { remote.nameEn }}")
                    }
                } else {
                    runOnUiThread {
                        if (!isDialogShowing) return@runOnUiThread
                        if (etNameCn.text.isNullOrBlank() && fallbackCn.isNotBlank()) {
                            etNameCn.setText(fallbackCn)
                            refreshStockBanner("联网查询未果，暂用瓶身识别文字，请核对")
                        } else {
                            refreshStockBanner("未联网或未查到该 CAS，请手动核对名称")
                        }
                        if (showToast) {
                            Toast.makeText(this, "未查到 CAS $clean 的公开记录", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        // 若扫到了 CAS 但本地字典未命中，自动按 CAS 联网查标准中文名/英文名/分子式
        if (initial.cas.isNotEmpty() && !initial.fromCasDict) {
            lookupAndFillByCas(initial.cas, initial.ocrCandidateName, showToast = false)
        }

        btnLookupCas.setOnClickListener {
            lookupAndFillByCas(etCas.text.toString(), initial.ocrCandidateName, showToast = true)
        }

        spZone.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshStockBanner()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnMinus.setOnClickListener {
            val cur = etQuantity.text.toString().toIntOrNull() ?: 1
            if (cur > 1) etQuantity.setText((cur - 1).toString())
        }
        btnPlus.setOnClickListener {
            val cur = etQuantity.text.toString().toIntOrNull() ?: 1
            etQuantity.setText((cur + 1).toString())
        }

        val title = if (isManual) "手动录入 / 校对试剂" else "已锁定 CAS：请核对"
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(dialogView)
            .setCancelable(false)
            .setNegativeButton("重扫") { _, _ ->
                resetPendingCas()
                tvScanStatus.text = getString(R.string.scan_hint)
                isDialogShowing = false
            }
            .setPositiveButton("确认提交", null)
            .create()

        dialog.setOnShowListener {
            val okBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            okBtn.setOnClickListener {
                val nameCn = etNameCn.text.toString().trim()
                val nameEn = etNameEn.text.toString().trim()
                val formula = etFormula.text.toString().trim()
                val cas = etCas.text.toString().trim()
                if (nameCn.isEmpty() && cas.isEmpty()) {
                    Toast.makeText(this, "样品名称和 CAS 号不能同时为空", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val qty = (etQuantity.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1)
                val inbound = rgAction.checkedRadioButtonId == R.id.rbActionIn
                isInboundMode = inbound
                updateModeButton()

                val selectedZone = spZone.selectedItem?.toString()?.trim().orEmpty()
                    .ifEmpty { settings.activeZone }
                SyncManager.setActiveZone(this, selectedZone)
                refreshZoneBanner()

                val spec = etSpec.text.toString().trim()
                val skuKey = LabelParser.buildSkuKey(cas, spec, nameCn)
                val nowTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())

                val log = InventoryLog(
                    logTime = nowTime,
                    actionType = if (inbound) "入库" else "出库",
                    deltaQty = if (inbound) qty else -qty,
                    skuKey = skuKey,
                    nameCn = nameCn.ifEmpty { cas },
                    nameEn = nameEn,
                    formula = formula,
                    cas = cas,
                    spec = spec,
                    purity = etPurity.text.toString().trim(),
                    brand = etBrand.text.toString().trim(),
                    catalogNo = etCatalogNo.text.toString().trim(),
                    lotNo = etLotNo.text.toString().trim(),
                    zoneName = selectedZone,
                    location = etLocation.text.toString().trim(),
                    purchaseDate = etPurchaseDate.text.toString().trim(),
                    operatorName = settings.operatorName,
                    barcode = initial.barcode,
                    note = etNote.text.toString().trim(),
                    synced = false
                )

                val logId = db.insertLog(log)
                if (cas.isNotEmpty() && LabelParser.isValidCas(cas) && nameCn.isNotEmpty()) {
                    db.upsertChemical(
                        ChemicalEntry(
                            cas = cas,
                            nameCn = nameCn,
                            nameEn = nameEn,
                            formula = formula,
                            hazard = etNote.text.toString().trim()
                        )
                    )
                }

                val savedLog = log.copy(id = logId)
                val zoneObj = db.getZoneByName(selectedZone)
                val effectiveWebhook = zoneObj?.webhookUrl?.trim().orEmpty()
                    .ifEmpty { settings.webhookUrl.trim() }

                if (effectiveWebhook.isNotBlank()) {
                    Toast.makeText(this, "已记[$selectedZone]，正在同步金山表格...", Toast.LENGTH_SHORT).show()
                    ioExecutor.execute {
                        val (ok, msg) = SyncManager.pushLog(savedLog, settings, effectiveWebhook)
                        if (ok) db.markSynced(logId)
                        runOnUiThread {
                            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    copyToClipboard(db.logsToTsv(listOf(savedLog)))
                    Toast.makeText(
                        this,
                        "已记[$selectedZone]（已复制17列表格行，可去金山表格粘贴）",
                        Toast.LENGTH_LONG
                    ).show()
                }

                resetPendingCas()
                tvScanStatus.text = getString(R.string.scan_hint)
                isDialogShowing = false
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showSettingsDialog() {
        val current = SyncManager.loadSettings(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        val etDocsUrl = view.findViewById<EditText>(R.id.etDocsUrl)
        val etWebhookUrl = view.findViewById<EditText>(R.id.etWebhookUrl)
        val etWebhookToken = view.findViewById<EditText>(R.id.etWebhookToken)
        val rgMode = view.findViewById<RadioGroup>(R.id.rgWebhookMode)
        val rbWps = view.findViewById<RadioButton>(R.id.rbModeWps)
        val rbGeneric = view.findViewById<RadioButton>(R.id.rbModeGeneric)
        val rbWecom = view.findViewById<RadioButton>(R.id.rbModeWecom)
        val etOperator = view.findViewById<EditText>(R.id.etOperator)
        val etDefaultLocation = view.findViewById<EditText>(R.id.etDefaultLocation)

        etDocsUrl.setText(current.docsUrl)
        etWebhookUrl.setText(current.webhookUrl)
        etWebhookToken.setText(current.webhookToken)
        when (current.webhookMode) {
            WebhookMode.WPS_AIRSCRIPT -> rbWps.isChecked = true
            WebhookMode.WECOM_SMARTSHEET -> rbWecom.isChecked = true
            WebhookMode.GENERIC_JSON -> rbGeneric.isChecked = true
        }
        etOperator.setText(current.operatorName)
        etDefaultLocation.setText(current.defaultLocation)

        AlertDialog.Builder(this)
            .setTitle("金山表格与同步设置")
            .setView(view)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val mode = when (rgMode.checkedRadioButtonId) {
                    R.id.rbModeWecom -> WebhookMode.WECOM_SMARTSHEET
                    R.id.rbModeGeneric -> WebhookMode.GENERIC_JSON
                    else -> WebhookMode.WPS_AIRSCRIPT
                }
                SyncManager.saveSettings(
                    this,
                    SyncSettings(
                        docsUrl = etDocsUrl.text.toString(),
                        webhookUrl = etWebhookUrl.text.toString(),
                        webhookToken = etWebhookToken.text.toString(),
                        webhookMode = mode,
                        operatorName = etOperator.text.toString(),
                        defaultLocation = etDefaultLocation.text.toString(),
                        activeZone = current.activeZone
                    )
                )
                Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("chemscan_row", text))
    }

    private fun openDocsUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开链接: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun triggerBeepVibration() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        ioExecutor.shutdown()
        barcodeScanner.close()
        textRecognizer.close()
    }
}
