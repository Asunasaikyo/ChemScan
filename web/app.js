(function () {
  "use strict";

  const STORAGE_SETTINGS = "chemscan_web_settings_v1";
  const STORAGE_ZONES = "chemscan_web_zones_v1";
  const STORAGE_LOGS = "chemscan_web_logs_v1";
  const STORAGE_CAS_CACHE = "chemscan_web_cas_cache_v1";
  const ANCHOR_KEY = "chemscan_zone=";
  const DEFAULT_DOCS_URL = "https://www.kdocs.cn";

  const DEFAULT_ZONES = [
    "实验台上层",
    "实验台中层",
    "试剂柜第一层",
    "试剂柜第二层",
    "试剂柜第三层",
    "试剂柜第四层",
    "试剂柜第五层"
  ];

  const BRAND_KEYWORDS = [
    ["general-reagent", "GENERAL-REAGENT (泰坦)"],
    ["bidepharm", "毕得医药"],
    ["aladdin", "阿拉丁 (Aladdin)"],
    ["macklin", "麦克林 (Macklin)"],
    ["sinopharm", "国药集团"],
    ["energy", "安耐吉 (Energy)"],
    ["sigma", "Sigma-Aldrich"],
    ["alfa", "Alfa Aesar"],
    ["acros", "Acros Organics"],
    ["tci", "TCI"],
    ["innochem", "伊诺凯 (InnoChem)"],
    ["damas", "达玛斯 (Damas-beta)"]
  ];

  const $ = (id) => document.getElementById(id);

  let casDict = new Map();
  let isInboundMode = true;
  let showLogsTab = false;
  let ocrWorkerPromise = null;
  let qrStream = null;
  let qrRafId = 0;
  let lastBarcodeFound = "";

  function loadSettings() {
    const fallback = {
      workerUrl: "",
      passcode: "",
      docsUrl: DEFAULT_DOCS_URL,
      operatorName: "课题组",
      defaultLocation: "",
      activeZone: DEFAULT_ZONES[0]
    };
    try {
      const saved = JSON.parse(localStorage.getItem(STORAGE_SETTINGS) || "{}");
      return Object.assign(fallback, saved);
    } catch (_) {
      return fallback;
    }
  }

  function saveSettings(s) {
    localStorage.setItem(STORAGE_SETTINGS, JSON.stringify(s));
  }

  function loadZones() {
    try {
      const saved = JSON.parse(localStorage.getItem(STORAGE_ZONES) || "null");
      if (Array.isArray(saved) && saved.length > 0) return saved;
    } catch (_) {}
    return DEFAULT_ZONES.map((name) => ({ name, sheetUrl: "" }));
  }

  function saveZones(zones) {
    localStorage.setItem(STORAGE_ZONES, JSON.stringify(zones));
  }

  function loadLogs() {
    try {
      const saved = JSON.parse(localStorage.getItem(STORAGE_LOGS) || "[]");
      return Array.isArray(saved) ? saved : [];
    } catch (_) {
      return [];
    }
  }

  function saveLogs(logs) {
    localStorage.setItem(STORAGE_LOGS, JSON.stringify(logs));
  }

  function showToast(msg) {
    const el = $("toastBox");
    el.textContent = msg;
    el.classList.remove("hidden");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => el.classList.add("hidden"), 2800);
  }

  function importConfigFromUrl() {
    const url = new URL(window.location.href);
    const w = url.searchParams.get("worker");
    const d = url.searchParams.get("docs");
    const z = url.searchParams.get("zone");
    if (!w && !d && !z) return;

    const s = loadSettings();
    if (w) s.workerUrl = w.trim();
    if (d) s.docsUrl = d.trim();
    if (z) s.activeZone = z.trim();
    saveSettings(s);

    url.searchParams.delete("worker");
    url.searchParams.delete("docs");
    url.searchParams.delete("zone");
    window.history.replaceState({}, document.title, url.toString());
    showToast("已导入课题组配置链接");
  }

  async function initCasDictionary() {
    try {
      const resp = await fetch("./cas_dict.json");
      const arr = await resp.json();
      for (const item of arr) {
        casDict.set(item.cas, item);
      }
    } catch (_) {}

    try {
      const extra = JSON.parse(localStorage.getItem(STORAGE_CAS_CACHE) || "[]");
      for (const item of extra) {
        if (item && item.cas) casDict.set(item.cas, item);
      }
    } catch (_) {}

    $("tvScanStatus").textContent = `离线 CAS 字典已就绪（${casDict.size} 种），拍照识别 CAS 或点扫区码`;
  }

  function cacheChemicalEntry(entry) {
    if (!entry || !entry.cas) return;
    casDict.set(entry.cas, entry);
    try {
      const existing = JSON.parse(localStorage.getItem(STORAGE_CAS_CACHE) || "[]");
      const filtered = existing.filter((x) => x.cas !== entry.cas);
      filtered.push(entry);
      localStorage.setItem(STORAGE_CAS_CACHE, JSON.stringify(filtered));
    } catch (_) {}
  }

  function isValidCas(cas) {
    const parts = (cas || "").trim().split("-");
    if (parts.length !== 3) return false;
    if (parts[0].length < 2 || parts[0].length > 7 || parts[1].length !== 2 || parts[2].length !== 1) return false;
    const digits = parts[0] + parts[1];
    if (!/^\d+$/.test(digits) || !/^\d$/.test(parts[2])) return false;
    let sum = 0;
    let w = 1;
    for (let i = digits.length - 1; i >= 0; i--) {
      sum += Number(digits[i]) * w;
      w++;
    }
    return sum % 10 === Number(parts[2]);
  }

  function extractCasNumbers(text) {
    const norm = (text || "")
      .replace(/[：]/g, ":")
      .replace(/[－—–~]/g, "-");
    const found = [];
    const addIfValid = (m) => {
      const c = `${m[1]}-${m[2]}-${m[3]}`;
      if (isValidCas(c) && !found.includes(c)) found.push(c);
    };
    const labeledRe = /CAS(?:\s*No\.?|\s*RN)?\s*[:\s]?\s*(\d{2,7})\s*-\s*(\d{2})\s*-\s*(\d)(?!\d)/gi;
    let m;
    while ((m = labeledRe.exec(norm)) !== null) addIfValid(m);

    const bareRe = /(?<!\d)(\d{2,7})\s*-\s*(\d{2})\s*-\s*(\d)(?!\d)/g;
    while ((m = bareRe.exec(norm)) !== null) addIfValid(m);
    return found;
  }

  function extractSpec(text) {
    const m = /(?:^|[^A-Za-z0-9])(\d+(?:\.\d+)?)\s*(kg|mg|g|ml|l)(?![A-Za-z])/i.exec(text || "");
    if (!m) return "";
    const u = m[2].toLowerCase();
    const unit = u === "ml" ? "mL" : u === "l" ? "L" : u;
    return `${m[1]}${unit}`;
  }

  function extractPurity(text) {
    const parts = [];
    const grade = /(?<![A-Za-z])(AR|CP|GR|LR|BR|HPLC|GC|SP|ACS)(?![A-Za-z])/.exec(text || "");
    if (grade) parts.push(grade[1]);
    const pct = /([≥>~]?\s*\d{2,3}(?:\.\d+)?\s*%)/.exec(text || "");
    if (pct) parts.push(pct[1].replace(/\s+/g, ""));
    return parts.join(", ");
  }

  function extractBrand(text) {
    const lower = (text || "").toLowerCase();
    for (const [kw, canonical] of BRAND_KEYWORDS) {
      if (lower.includes(kw)) return canonical;
    }
    return "";
  }

  function extractLotNo(text) {
    const m = /(?:Lot\.?|Batch)\s*[:\s]?\s*([A-Za-z0-9\-]{4,20})/i.exec(text || "");
    return m ? m[1].trim() : "";
  }

  function extractCatalogNo(text, cas) {
    const bide = /\b(BD\d{5,8}(?:-\d+(?:kg|g|mg|ml|l))?)\b/i.exec(text || "");
    if (bide) return bide[1];
    const cat = /(?:Cat\.?\s*No\.?|Item\s*No\.?)\s*[:\s]?\s*([A-Za-z0-9\-]{4,24})/i.exec(text || "");
    if (cat && cat[1] !== cas && cat[1].toUpperCase() !== "NO") return cat[1];
    const genAll = (text || "").match(/\b([A-Z]\d{4,6}[A-Z]?)\b/g) || [];
    for (const code of genAll) {
      if (!code.startsWith("H") && !code.startsWith("P3")) return code;
    }
    const pcode = /Pcode\s*[:\s]?\s*([A-Za-z0-9\-]{4,24})/i.exec(text || "");
    return pcode ? pcode[1] : "";
  }

  function buildSkuKey(cas, spec, nameCn) {
    const cleanCas = (cas || "").trim();
    const cleanSpec = (spec || "").trim() || "未标规格";
    const head = cleanCas || (nameCn || "").trim() || "UNKNOWN";
    return `${head}_${cleanSpec}`;
  }

  function stripChemScanAnchor(url) {
    const trimmed = (url || "").trim();
    const hashIdx = trimmed.indexOf("#");
    if (hashIdx < 0) return trimmed;
    const before = trimmed.slice(0, hashIdx);
    const frag = trimmed.slice(hashIdx + 1);
    const kept = frag.split("&").filter((p) => p && !p.startsWith(ANCHOR_KEY));
    return kept.length ? `${before}#${kept.join("&")}` : before;
  }

  function extractZoneHintFromQr(rawCode) {
    const idx = (rawCode || "").indexOf(ANCHOR_KEY);
    if (idx < 0) return null;
    const tail = rawCode.slice(idx + ANCHOR_KEY.length).split("&")[0];
    if (!tail) return null;
    try {
      return decodeURIComponent(tail).trim();
    } catch (_) {
      return tail.trim();
    }
  }

  function extractTabParam(url) {
    const clean = stripChemScanAnchor(url);
    const m = /(?:[?#&])(tab|sheet|gid)=([^&#]+)/i.exec(clean);
    return m && m[2] ? m[2].trim() : null;
  }

  function findOrAutoCreateZone(rawCode) {
    const clean = (rawCode || "").trim();
    if (!clean) return null;
    const zones = loadZones();

    const hint = extractZoneHintFromQr(clean);
    if (hint) {
      const hit = zones.find((z) => z.name === hint);
      if (hit) return hit;
      const cleanUrl = stripChemScanAnchor(clean);
      const created = { name: hint, sheetUrl: cleanUrl === DEFAULT_DOCS_URL ? "" : cleanUrl };
      zones.push(created);
      saveZones(zones);
      return created;
    }

    const tab = extractTabParam(clean);
    if (tab) {
      const hitTab = zones.find((z) => extractTabParam(z.sheetUrl) === tab);
      if (hitTab) return hitTab;
    }

    const baseClean = stripChemScanAnchor(clean);
    if (baseClean && baseClean !== DEFAULT_DOCS_URL) {
      const hitUrl = zones.find((z) => {
        const zu = stripChemScanAnchor(z.sheetUrl);
        return zu && zu !== DEFAULT_DOCS_URL && zu.toLowerCase() === baseClean.toLowerCase();
      });
      if (hitUrl) return hitUrl;
    }
    return null;
  }

  async function getOcrWorker() {
    if (!window.Tesseract) return null;
    if (!ocrWorkerPromise) {
      ocrWorkerPromise = window.Tesseract.createWorker("eng");
    }
    return ocrWorkerPromise;
  }

  function fileToCanvases(file, maxSide = 1400) {
    return new Promise((resolve, reject) => {
      const objUrl = URL.createObjectURL(file);
      const img = new Image();
      img.onload = () => {
        try {
          const scale = Math.min(1, maxSide / Math.max(img.width, img.height));
          const w = Math.max(1, Math.round(img.width * scale));
          const h = Math.max(1, Math.round(img.height * scale));
          const colorCanvas = document.createElement("canvas");
          colorCanvas.width = w;
          colorCanvas.height = h;
          const ctx = colorCanvas.getContext("2d", { willReadFrequently: true });
          ctx.drawImage(img, 0, 0, w, h);

          // 生成灰度高对比版喂给 Tesseract 提升瓶身弯字识别率
          const grayCanvas = document.createElement("canvas");
          grayCanvas.width = w;
          grayCanvas.height = h;
          const gCtx = grayCanvas.getContext("2d");
          gCtx.filter = "grayscale(100%) contrast(135%)";
          gCtx.drawImage(colorCanvas, 0, 0);
          resolve({ colorCanvas, grayCanvas });
        } catch (err) {
          reject(err);
        } finally {
          URL.revokeObjectURL(objUrl);
        }
      };
      img.onerror = (err) => {
        URL.revokeObjectURL(objUrl);
        reject(err);
      };
      img.src = objUrl;
    });
  }

  function decodeQrFromCanvas(canvas) {
    if (!window.jsQR) return "";
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
    const qr = window.jsQR(imgData.data, imgData.width, imgData.height);
    return qr && qr.data ? qr.data.trim() : "";
  }

  async function fetchByCasRemote(cas) {
    if (!isValidCas(cas)) return null;
    try {
      const url = `https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/name/${encodeURIComponent(cas)}/property/MolecularFormula,Title/JSON`;
      const resp = await fetch(url);
      if (!resp.ok) return null;
      const data = await resp.json();
      const props = data?.PropertyTable?.Properties?.[0];
      if (!props) return null;
      const nameEn = (props.Title || "").trim();
      const formula = (props.MolecularFormula || "").trim();
      let nameCn = "";
      if (nameEn) {
        try {
          const tResp = await fetch(`https://api.mymemory.translated.net/get?q=${encodeURIComponent(nameEn)}&langpair=en|zh-CN`);
          if (tResp.ok) {
            const tData = await tResp.json();
            const txt = (tData?.responseData?.translatedText || "").trim();
            if (/[\u4e00-\u9fa5]/.test(txt)) nameCn = txt;
          }
        } catch (_) {}
      }
      const entry = { cas, name_cn: nameCn, name_en: nameEn, formula, hazard: "" };
      cacheChemicalEntry(entry);
      return entry;
    } catch (_) {
      return null;
    }
  }

  function getStockQty(skuKey, zoneName) {
    const logs = loadLogs();
    return logs.reduce((acc, l) => {
      if (l.sku_key !== skuKey) return acc;
      if (zoneName && l.zone_name !== zoneName) return acc;
      return acc + (Number(l.delta_qty) || 0);
    }, 0);
  }

  function refreshStockPill() {
    const cas = $("etCas").value.trim();
    const spec = $("etSpec").value.trim();
    const nameCn = $("etNameCn").value.trim();
    const zone = $("selConfirmZone").value;
    const sku = buildSkuKey(cas, spec, nameCn);
    const zQty = getStockQty(sku, zone);
    const tQty = getStockQty(sku, null);
    $("tvStockPill").textContent = `SKU: ${sku} | ${zone}余量 ${zQty} 瓶 | 全室 ${tQty} 瓶`;
  }

  async function lookupAndFillCas(casInput, showAlert) {
    const clean = (casInput || "").trim();
    if (!isValidCas(clean)) {
      if (showAlert) showToast("CAS 格式或校验位不正确");
      return;
    }
    const local = casDict.get(clean);
    if (local && local.name_cn) {
      $("etNameCn").value = local.name_cn;
      if (local.name_en) $("etNameEn").value = local.name_en;
      if (local.formula) $("etFormula").value = local.formula;
      if (!$("etNote").value.trim() && local.hazard) $("etNote").value = local.hazard;
      refreshStockPill();
      showToast(`已从本地 CAS 字典匹配：${local.name_cn}`);
      return;
    }

    $("tvStockPill").textContent = `正在按 CAS (${clean}) 联网查询权威名称...`;
    const remote = await fetchByCasRemote(clean);
    if (remote) {
      if (remote.name_cn) $("etNameCn").value = remote.name_cn;
      if (remote.name_en) $("etNameEn").value = remote.name_en;
      if (remote.formula) $("etFormula").value = remote.formula;
      refreshStockPill();
      showToast(`已联网匹配：${remote.name_cn || remote.name_en}`);
    } else {
      refreshStockPill();
      if (showAlert) showToast(`未查到 CAS ${clean}，请手动输入名称`);
    }
  }

  function setDirectionButtons(inbound) {
    isInboundMode = inbound;
    const topBtn = $("btnModeToggle");
    topBtn.textContent = inbound ? "入库 +" : "出库 -";
    topBtn.className = `btn ${inbound ? "btn-in" : "btn-out"}`;

    $("btnDirIn").className = `btn ${inbound ? "btn-in" : "btn-outline"}`;
    $("btnDirOut").className = `btn ${!inbound ? "btn-out" : "btn-outline"}`;
  }

  function openConfirmCard(parsed) {
    const settings = loadSettings();
    const zones = loadZones();
    const sel = $("selConfirmZone");
    sel.innerHTML = zones.map((z) => `<option value="${escapeHtml(z.name)}">${escapeHtml(z.name)}</option>`).join("");
    sel.value = zones.some((z) => z.name === settings.activeZone) ? settings.activeZone : zones[0].name;

    $("etCas").value = parsed.cas || "";
    $("etNameCn").value = parsed.nameCn || "";
    $("etNameEn").value = parsed.nameEn || "";
    $("etFormula").value = parsed.formula || "";
    $("etSpec").value = parsed.spec || "";
    $("etPurity").value = parsed.purity || "";
    $("etBrand").value = parsed.brand || "";
    $("etCatalogNo").value = parsed.catalogNo || "";
    $("etLotNo").value = parsed.lotNo || "";
    $("etLocation").value = settings.defaultLocation || "";
    $("etPurchaseDate").value = new Date().toISOString().slice(0, 10);
    $("etNote").value = parsed.hazard || "";
    $("etQty").value = "1";
    lastBarcodeFound = parsed.barcode || "";

    setDirectionButtons(isInboundMode);
    $("confirmCard").classList.remove("hidden");
    refreshStockPill();

    if (parsed.cas && !parsed.fromCasDict) {
      lookupAndFillCas(parsed.cas, false);
    }
    $("confirmCard").scrollIntoView({ behavior: "smooth", block: "nearest" });
  }

  async function handleBottlePhoto(file) {
    if (!file) return;
    $("tvScanStatus").textContent = "正在解析照片（优先识别 CAS 与条码）...";
    try {
      const { colorCanvas, grayCanvas } = await fileToCanvases(file);
      const qrData = decodeQrFromCanvas(colorCanvas);
      if (qrData) {
        const hitZone = findOrAutoCreateZone(qrData);
        if (hitZone) {
          applyZoneSelection(hitZone.name);
          $("tvScanStatus").textContent = `已扫区码锁定【${hitZone.name}】，请拍该区试剂瓶`;
          showToast(`已切换分区：${hitZone.name}`);
          return;
        }
      }

      let ocrText = "";
      try {
        const worker = await getOcrWorker();
        if (worker) {
          $("tvScanStatus").textContent = "首次加载约 2MB OCR 引擎并识别 CAS...";
          const res = await worker.recognize(grayCanvas);
          ocrText = res?.data?.text || "";
        }
      } catch (_) {
        showToast("OCR 引擎加载失败，可手动输入 CAS 查名称");
      }

      const combined = qrData ? `${ocrText}\n${qrData}` : ocrText;
      const casList = extractCasNumbers(combined);
      const cas = casList[0] || "";
      const dictHit = cas ? casDict.get(cas) : null;
      const parsed = {
        cas,
        fromCasDict: Boolean(dictHit && dictHit.name_cn),
        nameCn: dictHit?.name_cn || "",
        nameEn: dictHit?.name_en || "",
        formula: dictHit?.formula || "",
        hazard: dictHit?.hazard || "",
        spec: extractSpec(combined),
        purity: extractPurity(combined),
        brand: extractBrand(combined),
        catalogNo: extractCatalogNo(combined, cas),
        lotNo: extractLotNo(combined),
        barcode: qrData
      };

      $("tvScanStatus").textContent = cas
        ? `已识别 CAS: ${cas}，请在下方核对提交`
        : "未从照片抓到清晰 CAS，请手动输入 CAS 点「查名称」";
      openConfirmCard(parsed);
    } catch (err) {
      $("tvScanStatus").textContent = "照片处理失败，请重试或手动录入";
      showToast("照片解析异常");
    }
  }

  async function handleQrPhoto(file) {
    if (!file) return;
    try {
      const { colorCanvas } = await fileToCanvases(file, 1200);
      const qrData = decodeQrFromCanvas(colorCanvas);
      if (!qrData) {
        showToast("未识别到二维码，请拍正一点再试");
        return;
      }
      const hitZone = findOrAutoCreateZone(qrData);
      if (hitZone) {
        applyZoneSelection(hitZone.name);
        $("tvScanStatus").textContent = `已扫区码锁定【${hitZone.name}】`;
        showToast(`已切换分区：${hitZone.name}`);
      } else {
        showToast(`扫到二维码：${qrData.slice(0, 40)}`);
      }
    } catch (_) {
      showToast("二维码解析失败");
    }
  }

  function stopQrVideo() {
    cancelAnimationFrame(qrRafId);
    if (qrStream) {
      qrStream.getTracks().forEach((t) => t.stop());
      qrStream = null;
    }
    $("qrVideoBox").classList.add("hidden");
  }

  async function startQrVideo() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      $("fileCameraQr").click();
      return;
    }
    try {
      qrStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: "environment" } },
        audio: false
      });
      const video = $("qrVideo");
      video.srcObject = qrStream;
      await video.play();
      $("qrVideoBox").classList.remove("hidden");

      const scanCanvas = document.createElement("canvas");
      const tick = () => {
        if (!qrStream) return;
        if (video.readyState >= 2 && video.videoWidth > 0) {
          scanCanvas.width = video.videoWidth;
          scanCanvas.height = video.videoHeight;
          const ctx = scanCanvas.getContext("2d", { willReadFrequently: true });
          ctx.drawImage(video, 0, 0);
          const code = decodeQrFromCanvas(scanCanvas);
          if (code) {
            const hit = findOrAutoCreateZone(code);
            if (hit) {
              stopQrVideo();
              applyZoneSelection(hit.name);
              $("tvScanStatus").textContent = `已扫区码锁定【${hit.name}】`;
              showToast(`已切换分区：${hit.name}`);
              return;
            }
          }
        }
        qrRafId = requestAnimationFrame(tick);
      };
      qrRafId = requestAnimationFrame(tick);
    } catch (_) {
      stopQrVideo();
      $("fileCameraQr").click();
    }
  }

  async function pushToWorker(log) {
    const settings = loadSettings();
    const url = (settings.workerUrl || "").trim();
    if (!url) return { ok: false, msg: "未配置 Worker 转发地址" };

    const headers = { "Content-Type": "application/json" };
    if ((settings.passcode || "").trim()) {
      headers["X-ChemScan-Passcode"] = settings.passcode.trim();
    }

    try {
      const resp = await fetch(url, {
        method: "POST",
        headers,
        body: JSON.stringify(log)
      });
      const text = await resp.text();
      if (!resp.ok) {
        return { ok: false, msg: `HTTP ${resp.status}: ${text.slice(0, 80)}` };
      }
      if (text.includes('"error"') || text.includes('"errcode"')) {
        try {
          const j = JSON.parse(text);
          if (j.error || (j.errcode !== undefined && j.errcode !== 0)) {
            return { ok: false, msg: `接口异常: ${text.slice(0, 80)}` };
          }
        } catch (_) {}
      }
      return { ok: true, msg: `已同步总表与[${log.zone_name}]` };
    } catch (err) {
      return { ok: false, msg: `网络异常: ${err.message || "fetch failed"}` };
    }
  }

  function logsToTsv(logs) {
    const clean = (v) => String(v ?? "").replace(/[\t\r\n]+/g, " ").trim();
    return logs
      .map((l) =>
        [
          l.log_time, l.action_type, l.delta_qty, l.sku_key, l.name_cn, l.cas,
          l.spec, l.purity, l.brand, l.catalog_no, l.lot_no, l.zone_name,
          l.location, l.purchase_date, l.operator_name, l.barcode, l.note
        ]
          .map(clean)
          .join("\t")
      )
      .join("\n");
  }

  async function copyTextCompat(text) {
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(text);
        return true;
      }
    } catch (_) {}
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    let ok = false;
    try {
      ok = document.execCommand("copy");
    } catch (_) {}
    document.body.removeChild(ta);
    return ok;
  }

  function applyZoneSelection(zoneName) {
    const settings = loadSettings();
    settings.activeZone = zoneName;
    saveSettings(settings);
    renderZoneSelectors();
  }

  function renderZoneSelectors() {
    const settings = loadSettings();
    const zones = loadZones();
    const sel = $("selActiveZone");
    sel.innerHTML = zones.map((z) => `<option value="${escapeHtml(z.name)}">${escapeHtml(z.name)}</option>`).join("");
    sel.value = zones.some((z) => z.name === settings.activeZone) ? settings.activeZone : zones[0].name;

    const filterSel = $("selFilterZone");
    const prevFilter = filterSel.value;
    filterSel.innerHTML =
      `<option value="">全部分区</option>` +
      zones.map((z) => `<option value="${escapeHtml(z.name)}">${escapeHtml(z.name)}</option>`).join("");
    if (prevFilter && zones.some((z) => z.name === prevFilter)) {
      filterSel.value = prevFilter;
    }
  }

  function renderRecordsView() {
    const filterZone = $("selFilterZone").value;
    const allLogs = loadLogs();
    const filteredLogs = filterZone ? allLogs.filter((l) => l.zone_name === filterZone) : allLogs;

    const stockMap = new Map();
    for (const l of filteredLogs) {
      const key = `${l.sku_key}||${l.zone_name}`;
      const prev = stockMap.get(key) || {
        sku_key: l.sku_key,
        name_cn: l.name_cn,
        cas: l.cas,
        spec: l.spec,
        purity: l.purity,
        brand: l.brand,
        zone_name: l.zone_name,
        location: l.location,
        qty: 0
      };
      prev.qty += Number(l.delta_qty) || 0;
      if (l.location) prev.location = l.location;
      stockMap.set(key, prev);
    }

    const stocks = Array.from(stockMap.values());
    const kinds = stocks.filter((s) => s.qty > 0).length;
    const bottles = stocks.reduce((a, s) => a + Math.max(0, s.qty), 0);
    const unsynced = filteredLogs.filter((l) => !l.synced).length;
    const scope = filterZone || "全部分区";
    $("tvRecordsSummary").textContent = `[${scope}] 品种：${kinds} 种 | 现存：${bottles} 瓶 | 流水：${filteredLogs.length} 条（未同步 ${unsynced}）`;

    const listEl = $("recordsList");
    if (showLogsTab) {
      if (filteredLogs.length === 0) {
        listEl.innerHTML = '<div style="color:#64748b;font-size:13px;">暂无流水记录</div>';
        return;
      }
      listEl.innerHTML = filteredLogs
        .map((l) => {
          const sign = l.delta_qty > 0 ? `+${l.delta_qty}` : `${l.delta_qty}`;
          const cls = l.delta_qty > 0 ? "badge-in" : "badge-out";
          const tag = l.synced ? "已同步" : "待同步";
          return `<div class="record-item">
            <div class="record-top">
              <span>[${escapeHtml(l.action_type)}] ${escapeHtml(l.name_cn)} (${escapeHtml(l.spec || "-")})</span>
              <span class="${cls}">${sign} 瓶 (${tag})</span>
            </div>
            <div class="record-sub">${escapeHtml(l.log_time)} | ${escapeHtml(l.zone_name)} | CAS: ${escapeHtml(l.cas || "-")} | ${escapeHtml(l.brand || "-")}</div>
          </div>`;
        })
        .join("");
    } else {
      if (stocks.length === 0) {
        listEl.innerHTML = '<div style="color:#64748b;font-size:13px;">暂无库存记录</div>';
        return;
      }
      listEl.innerHTML = stocks
        .map((s) => {
          const cls = s.qty > 0 ? "badge-in" : "badge-out";
          return `<div class="record-item">
            <div class="record-top">
              <span>${escapeHtml(s.name_cn)} (${escapeHtml(s.spec || "未标规格")})</span>
              <span class="${cls}">${s.qty} 瓶</span>
            </div>
            <div class="record-sub">分区: ${escapeHtml(s.zone_name)}${s.location ? "·" + escapeHtml(s.location) : ""} | CAS: ${escapeHtml(s.cas || "-")} | ${escapeHtml(s.purity || "-")}</div>
          </div>`;
        })
        .join("");
    }
  }

  function openSettingsModal() {
    const s = loadSettings();
    $("etWorkerUrl").value = s.workerUrl || "";
    $("etPasscode").value = s.passcode || "";
    $("etDocsUrl").value = s.docsUrl || DEFAULT_DOCS_URL;
    $("etOperator").value = s.operatorName || "";
    $("etDefaultLocation").value = s.defaultLocation || "";
    renderZoneConfigList();
    $("settingsModal").classList.remove("hidden");
  }

  function renderZoneConfigList() {
    const zones = loadZones();
    $("zoneConfigList").innerHTML = zones
      .map(
        (z, idx) => `<div class="zone-config-item">
          <div class="row" style="margin-bottom:6px;">
            <input class="zc-name" data-idx="${idx}" type="text" value="${escapeHtml(z.name)}" style="flex:1;height:34px;border:1px solid #cbd5e1;border-radius:6px;padding:0 8px;font-weight:600;" />
            <button class="btn btn-outline zc-del" data-idx="${idx}" type="button" style="padding:4px 8px;font-size:12px;">删除</button>
          </div>
          <input class="zc-url" data-idx="${idx}" type="url" value="${escapeHtml(z.sheetUrl || "")}" placeholder="该区金山表格子表链接（留空用主链接）" style="width:100%;height:34px;border:1px solid #cbd5e1;border-radius:6px;padding:0 8px;font-size:12px;" />
        </div>`
      )
      .join("");

    document.querySelectorAll(".zc-del").forEach((btn) => {
      btn.addEventListener("click", () => {
        const zonesNow = collectZoneDrafts();
        if (zonesNow.length <= 1) {
          showToast("至少保留 1 个分区");
          return;
        }
        zonesNow.splice(Number(btn.dataset.idx), 1);
        saveZones(zonesNow);
        renderZoneConfigList();
      });
    });
  }

  function collectZoneDrafts() {
    const names = Array.from(document.querySelectorAll(".zc-name"));
    const urls = Array.from(document.querySelectorAll(".zc-url"));
    return names
      .map((el, i) => ({
        name: el.value.trim(),
        sheetUrl: (urls[i]?.value || "").trim()
      }))
      .filter((z) => z.name);
  }

  function escapeHtml(s) {
    return String(s ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function bindEvents() {
    $("btnModeToggle").addEventListener("click", () => setDirectionButtons(!isInboundMode));
    $("btnDirIn").addEventListener("click", () => setDirectionButtons(true));
    $("btnDirOut").addEventListener("click", () => setDirectionButtons(false));

    $("selActiveZone").addEventListener("change", (e) => {
      applyZoneSelection(e.target.value);
      $("tvScanStatus").textContent = `当前已切到【${e.target.value}】`;
    });

    $("btnOpenDocs").addEventListener("click", () => {
      const s = loadSettings();
      const zone = loadZones().find((z) => z.name === s.activeZone);
      const target = zone && zone.sheetUrl && zone.sheetUrl !== DEFAULT_DOCS_URL ? zone.sheetUrl : s.docsUrl || DEFAULT_DOCS_URL;
      window.open(target, "_blank", "noopener");
    });

    $("btnSnapBottle").addEventListener("click", () => $("fileCameraBottle").click());
    $("fileCameraBottle").addEventListener("change", (e) => {
      const f = e.target.files && e.target.files[0];
      e.target.value = "";
      if (f) handleBottlePhoto(f);
    });

    $("btnScanZoneQr").addEventListener("click", startQrVideo);
    $("btnScanZoneLive").addEventListener("click", startQrVideo);
    $("btnCloseQrVideo").addEventListener("click", stopQrVideo);
    $("btnFallbackPhotoQr").addEventListener("click", () => {
      stopQrVideo();
      $("fileCameraQr").click();
    });
    $("fileCameraQr").addEventListener("change", (e) => {
      const f = e.target.files && e.target.files[0];
      e.target.value = "";
      if (f) handleQrPhoto(f);
    });

    $("btnManualEntry").addEventListener("click", () => openConfirmCard({}));
    $("btnLookupCas").addEventListener("click", () => lookupAndFillCas($("etCas").value, true));
    $("btnQtyMinus").addEventListener("click", () => {
      const v = Math.max(1, (parseInt($("etQty").value, 10) || 1) - 1);
      $("etQty").value = String(v);
    });
    $("btnQtyPlus").addEventListener("click", () => {
      const v = Math.max(1, (parseInt($("etQty").value, 10) || 1) + 1);
      $("etQty").value = String(v);
    });

    ["etCas", "etSpec", "etNameCn", "selConfirmZone"].forEach((id) => {
      $(id).addEventListener("input", refreshStockPill);
      $(id).addEventListener("change", refreshStockPill);
    });

    $("btnCancelConfirm").addEventListener("click", () => {
      $("confirmCard").classList.add("hidden");
    });

    $("btnSubmitConfirm").addEventListener("click", async () => {
      const cas = $("etCas").value.trim();
      const nameCn = $("etNameCn").value.trim();
      if (!cas && !nameCn) {
        showToast("CAS 号和样品名称不能同时为空");
        return;
      }
      const nameEn = $("etNameEn").value.trim();
      const formula = $("etFormula").value.trim();
      const spec = $("etSpec").value.trim();
      const qty = Math.max(1, parseInt($("etQty").value, 10) || 1);
      const zoneName = $("selConfirmZone").value;
      const settings = loadSettings();
      applyZoneSelection(zoneName);

      const now = new Date();
      const pad = (n) => String(n).padStart(2, "0");
      const logTime = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`;

      const log = {
        id: Date.now(),
        log_time: logTime,
        action_type: isInboundMode ? "入库" : "出库",
        delta_qty: isInboundMode ? qty : -qty,
        sku_key: buildSkuKey(cas, spec, nameCn),
        name_cn: nameCn || cas,
        name_en: nameEn,
        formula,
        cas,
        spec,
        purity: $("etPurity").value.trim(),
        brand: $("etBrand").value.trim(),
        catalog_no: $("etCatalogNo").value.trim(),
        lot_no: $("etLotNo").value.trim(),
        zone_name: zoneName,
        location: $("etLocation").value.trim(),
        purchase_date: $("etPurchaseDate").value.trim(),
        operator_name: settings.operatorName || "课题组",
        barcode: lastBarcodeFound,
        note: $("etNote").value.trim(),
        synced: false
      };

      if (cas && isValidCas(cas) && nameCn) {
        cacheChemicalEntry({ cas, name_cn: nameCn, name_en: nameEn, formula, hazard: log.note });
      }

      const logs = loadLogs();
      logs.unshift(log);
      saveLogs(logs);
      $("confirmCard").classList.add("hidden");

      if ((settings.workerUrl || "").trim()) {
        showToast("已记本地，正在同步金山表格...");
        const res = await pushToWorker(log);
        if (res.ok) {
          const latest = loadLogs();
          const target = latest.find((x) => x.id === log.id);
          if (target) {
            target.synced = true;
            saveLogs(latest);
          }
        }
        showToast(res.msg);
      } else {
        await copyTextCompat(logsToTsv([log]));
        showToast(`已记[${zoneName}]（未配 Worker，已复制17列粘贴行）`);
      }
    });

    $("btnRecordsView").addEventListener("click", () => {
      const showingRecords = !$("viewRecords").classList.contains("hidden");
      if (showingRecords) {
        $("viewRecords").classList.add("hidden");
        $("viewScanner").classList.remove("hidden");
        $("btnRecordsView").textContent = "台账";
      } else {
        $("viewScanner").classList.add("hidden");
        $("viewRecords").classList.remove("hidden");
        $("btnRecordsView").textContent = "返回扫码";
        renderRecordsView();
      }
    });

    $("btnTabStock").addEventListener("click", () => {
      showLogsTab = false;
      $("btnTabStock").className = "btn btn-primary";
      $("btnTabLogs").className = "btn btn-outline";
      renderRecordsView();
    });

    $("btnTabLogs").addEventListener("click", () => {
      showLogsTab = true;
      $("btnTabLogs").className = "btn btn-primary";
      $("btnTabStock").className = "btn btn-outline";
      renderRecordsView();
    });

    $("selFilterZone").addEventListener("change", renderRecordsView);

    $("btnCopyTsv").addEventListener("click", async () => {
      const fZone = $("selFilterZone").value;
      const all = loadLogs();
      const filtered = fZone ? all.filter((l) => l.zone_name === fZone) : all;
      const unsynced = filtered.filter((l) => !l.synced);
      const target = unsynced.length ? unsynced : filtered;
      if (!target.length) {
        showToast("暂无可复制流水");
        return;
      }
      const ok = await copyTextCompat(logsToTsv(target));
      showToast(ok ? `已复制 ${target.length} 条17列流水` : "复制失败，请使用导出CSV");
    });

    $("btnRetrySync").addEventListener("click", async () => {
      const s = loadSettings();
      if (!(s.workerUrl || "").trim()) {
        showToast("请先在「设置」中填写 Cloudflare Worker 转发地址");
        return;
      }
      const all = loadLogs();
      const pending = all.filter((l) => !l.synced).reverse();
      if (!pending.length) {
        showToast("所有记录均已同步");
        return;
      }
      let okCount = 0;
      let lastMsg = "";
      for (const item of pending) {
        const res = await pushToWorker(item);
        if (res.ok) {
          item.synced = true;
          okCount++;
        } else {
          lastMsg = res.msg;
        }
      }
      saveLogs(all);
      renderRecordsView();
      showToast(okCount === pending.length ? `补传完成：${okCount} 条` : `补传 ${okCount}/${pending.length} 条（${lastMsg}）`);
    });

    $("btnExportCsv").addEventListener("click", () => {
      const fZone = $("selFilterZone").value;
      const all = loadLogs();
      const filtered = fZone ? all.filter((l) => l.zone_name === fZone) : all;
      if (!filtered.length) {
        showToast("暂无数据可导出");
        return;
      }
      const header = [
        "流水时间", "操作类型", "变动数量(瓶)", "SKU唯一键", "样品名称", "CAS号",
        "规格/单瓶质量", "纯度/级别", "品牌/厂家", "货号", "批号", "所属分区",
        "具体位置", "购买时间", "操作人", "厂家条码/二维码", "备注"
      ];
      const esc = (v) => `"${String(v ?? "").replace(/"/g, '""')}"`;
      const rows = [header.map(esc).join(",")];
      for (const l of filtered) {
        rows.push(
          [
            l.log_time, l.action_type, l.delta_qty, l.sku_key, l.name_cn, l.cas,
            l.spec, l.purity, l.brand, l.catalog_no, l.lot_no, l.zone_name,
            l.location, l.purchase_date, l.operator_name, l.barcode, l.note
          ]
            .map(esc)
            .join(",")
        );
      }
      const blob = new Blob(["\uFEFF" + rows.join("\n")], { type: "text/csv;charset=utf-8;" });
      const a = document.createElement("a");
      a.href = URL.createObjectURL(blob);
      a.download = "chemscan_inventory_logs.csv";
      a.click();
      URL.revokeObjectURL(a.href);
    });

    $("btnOpenSettings").addEventListener("click", openSettingsModal);
    $("btnCloseSettings").addEventListener("click", () => $("settingsModal").classList.add("hidden"));

    $("btnAddZone").addEventListener("click", () => {
      const name = $("etNewZoneName").value.trim();
      if (!name) return;
      const drafts = collectZoneDrafts();
      if (!drafts.some((z) => z.name === name)) {
        drafts.push({ name, sheetUrl: "" });
        saveZones(drafts);
      }
      $("etNewZoneName").value = "";
      renderZoneConfigList();
    });

    $("btnSaveSettings").addEventListener("click", () => {
      const drafts = collectZoneDrafts();
      if (drafts.length > 0) saveZones(drafts);

      const s = loadSettings();
      s.workerUrl = $("etWorkerUrl").value.trim();
      s.passcode = $("etPasscode").value.trim();
      s.docsUrl = $("etDocsUrl").value.trim() || DEFAULT_DOCS_URL;
      s.operatorName = $("etOperator").value.trim() || "课题组";
      s.defaultLocation = $("etDefaultLocation").value.trim();
      if (!drafts.some((z) => z.name === s.activeZone) && drafts[0]) {
        s.activeZone = drafts[0].name;
      }
      saveSettings(s);
      renderZoneSelectors();
      $("settingsModal").classList.add("hidden");
      showToast("设置已保存");
    });

    $("btnCopyShareConfig").addEventListener("click", async () => {
      const w = $("etWorkerUrl").value.trim();
      const d = $("etDocsUrl").value.trim();
      const base = window.location.href.split("?")[0].split("#")[0];
      const u = new URL(base);
      if (w) u.searchParams.set("worker", w);
      if (d && d !== DEFAULT_DOCS_URL) u.searchParams.set("docs", d);
      const ok = await copyTextCompat(u.toString());
      showToast(ok ? "已复制课题组一键配置链接（不含口令）" : "复制失败");
    });
  }

  importConfigFromUrl();
  renderZoneSelectors();
  bindEvents();
  initCasDictionary();
})();
