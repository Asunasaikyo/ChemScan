/**
 * ChemScan x 金山文档 (WPS AirScript 2.0) 全自动同步脚本
 * 使用方法：
 * 1. 将 实验室试剂库存台账模板.xlsx 上传/导入金山文档 (kdocs.cn)
 * 2. 打开表格顶部：效率 -> 高级开发 -> AirScript 脚本编辑器 -> 新建共享脚本
 * 3. 将本文件全部内容粘贴进去保存并发布，复制 Webhook URL 和 AirScript-Token 填入手机 App「设置」
 *
 * 功能：每次手机扫码入库或出库时，自动完成：
 *   (1) 追加 17 列记录到《出入库流水》
 *   (2) 自动增减或新增《试剂库存总表》库存与状态
 *   (3) 同步更新对应试剂架分区 Sheet（并覆盖占位提示），自动重算该区「试剂种类数」与「总瓶数」
 *   (4) 自动刷新《分区总览与二维码目录》的各区统计与全室合计
 */

function main() {
    var argv = (typeof Context !== "undefined" && Context.argv) ? Context.argv : {};
    if (!argv || (!argv.name_cn && !argv.cas && !argv.sku_key)) {
        return { code: 400, message: "缺少必要参数 (name_cn / cas / sku_key)" };
    }

    var delta = parseInt(argv.delta_qty, 10);
    if (isNaN(delta)) delta = 0;

    var cas = str(argv.cas);
    var spec = str(argv.spec);
    var nameCn = str(argv.name_cn) || cas || "未命名试剂";
    var nameEn = str(argv.name_en);
    var formula = str(argv.formula);
    var skuKey = str(argv.sku_key) || ((cas || nameCn) + "_" + (spec || "未标规格"));
    var zoneName = str(argv.zone_name) || "实验台上层";
    var location = str(argv.location);
    var purity = str(argv.purity);
    var brand = str(argv.brand);
    var catalogNo = str(argv.catalog_no);
    var lotNo = str(argv.lot_no);
    var purchaseDate = str(argv.purchase_date);
    var operatorName = str(argv.operator_name) || "课题组";
    var barcode = str(argv.barcode);
    var note = str(argv.note);
    var logTime = str(argv.log_time);
    var actionType = str(argv.action_type) || (delta >= 0 ? "入库" : "出库");

    // 1. 写入《出入库流水》（17 列）
    appendLogRow([
        logTime, actionType, delta, skuKey, nameCn, cas, spec,
        purity, brand, catalogNo, lotNo, zoneName, location,
        purchaseDate, operatorName, barcode, note
    ]);

    // 2. 更新或新增《试剂库存总表》（19 列）
    var masterResult = upsertMasterRow({
        skuKey: skuKey, nameCn: nameCn, nameEn: nameEn, formula: formula, cas: cas, spec: spec,
        purity: purity, brand: brand, catalogNo: catalogNo, lotNo: lotNo,
        zoneName: zoneName, location: location, purchaseDate: purchaseDate,
        operatorName: operatorName, note: note, delta: delta
    });

    // 3. 同步更新对应试剂架分区 Sheet 并重算该区「试剂种类数」「总瓶数」
    var zoneResult = upsertZoneSheet(zoneName, masterResult.rowForZone);

    // 4. 刷新《分区总览与二维码目录》
    refreshOverviewSheet();

    return {
        code: 200,
        message: "同步成功",
        zone: zoneName,
        sku: skuKey,
        master_qty: masterResult.newQty,
        master_status: masterResult.status,
        zone_kinds: zoneResult.kinds,
        zone_bottles: zoneResult.bottles
    };
}

function str(v) {
    if (v === null || v === undefined) return "";
    return String(v).trim();
}

function getSheetSafe(name) {
    try {
        return Application.Sheets(name);
    } catch (e) {
        return null;
    }
}

function findLastNonEmptyRow(values) {
    if (!values) return 0;
    for (var r = values.length - 1; r >= 0; r--) {
        var row = values[r];
        if (!row) continue;
        for (var c = 0; c < row.length; c++) {
            if (row[c] !== null && row[c] !== undefined && String(row[c]).trim() !== "") {
                return r + 1; // 1-based row index
            }
        }
    }
    return 0;
}

function calcStatus(qty, threshold) {
    if (qty <= 0) return "已耗尽";
    if (qty < threshold) return "待补货";
    return "正常";
}

function appendLogRow(row17) {
    var sheet = getSheetSafe("出入库流水");
    if (!sheet) return;
    var vals = sheet.Range("A1:Q1000").Value2;
    var lastRow = findLastNonEmptyRow(vals);
    var targetRow = Math.max(2, lastRow + 1);
    sheet.Range("A" + targetRow + ":Q" + targetRow).Value2 = [row17];
}

function upsertMasterRow(item) {
    var sheet = getSheetSafe("试剂库存总表");
    var threshold = 1;
    var newQty = item.delta;
    var status = calcStatus(newQty, threshold);
    var enName = str(item.nameEn);
    var formula = str(item.formula);
    var hazard = "";

    if (sheet) {
        var vals = sheet.Range("A1:S800").Value2;
        var lastRow = findLastNonEmptyRow(vals);
        var foundRowIdx = -1;

        for (var r = 1; r < lastRow; r++) {
            var row = vals[r];
            if (!row) continue;
            var rSku = str(row[0]);
            var rZone = str(row[13]);
            if (rSku === item.skuKey && rZone === item.zoneName) {
                foundRowIdx = r + 1;
                enName = enName || str(row[2]);
                formula = formula || str(row[3]);
                var oldQty = parseInt(row[7], 10);
                if (isNaN(oldQty)) oldQty = 0;
                var oldThr = parseInt(row[8], 10);
                if (!isNaN(oldThr) && oldThr >= 0) threshold = oldThr;
                newQty = oldQty + item.delta;
                status = calcStatus(newQty, threshold);
                hazard = str(row[17]);

                var updated = [
                    item.skuKey,
                    item.nameCn || str(row[1]),
                    enName,
                    formula,
                    item.cas || str(row[4]),
                    item.spec || str(row[5]),
                    item.purity || str(row[6]),
                    newQty,
                    threshold,
                    status,
                    item.brand || str(row[10]),
                    item.catalogNo || str(row[11]),
                    item.lotNo || str(row[12]),
                    item.zoneName,
                    item.location || str(row[14]),
                    item.purchaseDate || str(row[15]),
                    item.operatorName || str(row[16]),
                    hazard,
                    item.note || str(row[18])
                ];
                sheet.Range("A" + foundRowIdx + ":S" + foundRowIdx).Value2 = [updated];
                break;
            }
        }

        if (foundRowIdx < 0) {
            var insertRow = Math.max(2, lastRow + 1);
            var created = [
                item.skuKey, item.nameCn, enName, formula, item.cas, item.spec,
                item.purity, newQty, threshold, status, item.brand,
                item.catalogNo, item.lotNo, item.zoneName, item.location,
                item.purchaseDate, item.operatorName, "", item.note
            ];
            sheet.Range("A" + insertRow + ":S" + insertRow).Value2 = [created];
        }
    }

    return {
        newQty: newQty,
        status: status,
        rowForZone: [
            item.nameCn, enName, formula, item.cas, item.spec,
            item.purity, newQty, threshold, status, item.brand,
            item.catalogNo, item.lotNo, item.zoneName, item.location, item.purchaseDate
        ]
    };
}

function upsertZoneSheet(zoneName, row15) {
    var sheet = getSheetSafe(zoneName);
    if (!sheet) return { kinds: 0, bottles: 0 };

    var vals = sheet.Range("A1:O500").Value2;
    var lastRow = findLastNonEmptyRow(vals);

    // 若 A3 仍是引导占位文字或公式错误，先清成真实数据起始行
    var a3 = (vals && vals[2] && vals[2][0]) ? String(vals[2][0]) : "";
    if (a3.indexOf("导入腾讯文档") >= 0 || a3.indexOf("=FILTER") >= 0 || a3.indexOf("#NAME?") >= 0) {
        sheet.Range("A3:O3").Value2 = [row15];
    } else {
        var foundIdx = -1;
        var targetName = str(row15[0]);
        var targetCas = str(row15[3]);
        var targetSpec = str(row15[4]);

        for (var r = 2; r < lastRow; r++) {
            var row = vals[r];
            if (!row) continue;
            var rName = str(row[0]);
            var rCas = str(row[3]);
            var rSpec = str(row[4]);
            var sameSpec = (rSpec === targetSpec);
            var sameChem = (targetCas !== "" && rCas === targetCas) || (targetCas === "" && rName === targetName);
            if (sameChem && sameSpec) {
                foundIdx = r + 1;
                // 保留原有英文名/分子式/具体位置若新值为空
                for (var k = 0; k < 15; k++) {
                    if ((row15[k] === "" || row15[k] === null) && row[k] !== null && row[k] !== undefined) {
                        row15[k] = row[k];
                    }
                }
                sheet.Range("A" + foundIdx + ":O" + foundIdx).Value2 = [row15];
                break;
            }
        }
        if (foundIdx < 0) {
            var insertRow = Math.max(3, lastRow + 1);
            sheet.Range("A" + insertRow + ":O" + insertRow).Value2 = [row15];
        }
    }

    // 重算本区「试剂种类数」与「总瓶数」写回 D1 / F1
    var updatedVals = sheet.Range("A1:O500").Value2;
    var updatedLast = findLastNonEmptyRow(updatedVals);
    var kinds = 0;
    var bottles = 0;
    for (var i = 2; i < updatedLast; i++) {
        var uRow = updatedVals[i];
        if (!uRow || str(uRow[0]) === "") continue;
        var q = parseInt(uRow[6], 10);
        if (!isNaN(q) && q > 0) {
            kinds++;
            bottles += q;
        }
    }
    sheet.Range("D1").Value2 = kinds;
    sheet.Range("F1").Value2 = bottles;
    return { kinds: kinds, bottles: bottles };
}

function refreshOverviewSheet() {
    var master = getSheetSafe("试剂库存总表");
    var overview = getSheetSafe("分区总览与二维码目录");
    if (!master || !overview) return;

    var mVals = master.Range("A1:S800").Value2;
    var mLast = findLastNonEmptyRow(mVals);
    var stats = {};

    for (var r = 1; r < mLast; r++) {
        var row = mVals[r];
        if (!row || str(row[0]) === "") continue;
        var z = str(row[13]);
        if (!z) continue;
        if (!stats[z]) stats[z] = { kinds: 0, bottles: 0, alerts: 0 };

        var q = parseInt(row[7], 10);
        if (isNaN(q)) q = 0;
        var st = str(row[9]);

        if (q > 0) {
            stats[z].kinds += 1;
            stats[z].bottles += q;
        }
        if (st !== "正常") {
            stats[z].alerts += 1;
        }
    }

    var oVals = overview.Range("A1:F30").Value2;
    var oLast = findLastNonEmptyRow(oVals);
    var totalKinds = 0;
    var totalBottles = 0;
    var totalAlerts = 0;
    var summaryRow = -1;

    for (var i = 1; i < oLast; i++) {
        var oRow = oVals[i];
        if (!oRow) continue;
        var zName = str(oRow[0]);
        if (!zName) continue;
        if (zName === "全实验室合计") {
            summaryRow = i + 1;
            continue;
        }
        var s = stats[zName] || { kinds: 0, bottles: 0, alerts: 0 };
        totalKinds += s.kinds;
        totalBottles += s.bottles;
        totalAlerts += s.alerts;
        var rowNum = i + 1;
        overview.Range("B" + rowNum + ":D" + rowNum).Value2 = [[s.kinds, s.bottles, s.alerts]];
    }

    var targetSumRow = summaryRow > 0 ? summaryRow : Math.max(9, oLast + 1);
    overview.Range("A" + targetSumRow + ":D" + targetSumRow).Value2 = [[
        "全实验室合计", totalKinds, totalBottles, totalAlerts
    ]];
}

main();
