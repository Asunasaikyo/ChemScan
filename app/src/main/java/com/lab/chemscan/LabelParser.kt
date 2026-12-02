package com.lab.chemscan

import java.util.Locale
import java.util.regex.Pattern

object LabelParser {

    private val CAS_LABELED_PATTERN = Pattern.compile(
        "(?i)CAS(?:\\s*No\\.?|\\s*RN)?\\s*[:：]?\\s*(\\d{2,7})\\s*[-－—–~]\\s*(\\d{2})\\s*[-－—–~]\\s*(\\d)(?![0-9])"
    )

    private val CAS_PATTERN = Pattern.compile(
        "(?<![0-9])(\\d{2,7})\\s*[-－—–~]\\s*(\\d{2})\\s*[-－—–~]\\s*(\\d)(?![0-9])"
    )

    private val SPEC_PATTERN = Pattern.compile(
        "(?i)(?:^|[^A-Za-z0-9])(\\d+(?:\\.\\d+)?)\\s*(kg|mg|g|ml|mL|l|L)(?![A-Za-z])"
    )

    private val PURITY_PERCENT_PATTERN = Pattern.compile(
        "(?i)([≥>~]?\\s*\\d{2,3}(?:\\.\\d+)?\\s*%)"
    )

    private val PURITY_GRADE_EN_PATTERN = Pattern.compile(
        "(?<![A-Za-z])(AR|CP|GR|LR|BR|HPLC|GC|SP|ACS)(?![A-Za-z])"
    )

    private val PURITY_GRADE_CN_PATTERN = Pattern.compile(
        "(分析纯|化学纯|优级纯|光谱纯|色谱纯)"
    )

    private val LOT_PATTERN = Pattern.compile(
        "(?i)(?:Lot\\.?|Batch|批号|批次)\\s*[:：\\s]?\\s*([A-Za-z0-9\\-]{4,20})"
    )

    private val CATALOG_LABELED_PATTERN = Pattern.compile(
        "(?i)(?:货号|产品编号|Cat\\.?\\s*No\\.?|Item\\s*No\\.?)\\s*[:：\\s]?\\s*([A-Za-z0-9\\-]{4,24})"
    )

    private val PCODE_PATTERN = Pattern.compile(
        "(?i)Pcode\\s*[:：\\s]?\\s*([A-Za-z0-9\\-]{4,24})"
    )

    private val BIDE_CATALOG_PATTERN = Pattern.compile(
        "(?i)\\b(BD\\d{5,8}(?:-\\d+(?:kg|g|mg|ml|l))?)\\b"
    )

    private val GENERAL_CODE_PATTERN = Pattern.compile(
        "\\b([A-Z]\\d{4,6}[A-Z]?)\\b"
    )

    private val BRAND_KEYWORDS = listOf(
        "GENERAL-REAGENT" to "GENERAL-REAGENT (泰坦)",
        "泰坦" to "GENERAL-REAGENT (泰坦)",
        "毕得医药" to "毕得医药",
        "bidepharm" to "毕得医药",
        "阿拉丁" to "阿拉丁 (Aladdin)",
        "aladdin" to "阿拉丁 (Aladdin)",
        "麦克林" to "麦克林 (Macklin)",
        "macklin" to "麦克林 (Macklin)",
        "国药" to "国药集团",
        "sinopharm" to "国药集团",
        "安耐吉" to "安耐吉 (Energy)",
        "百灵威" to "百灵威 (J&K)",
        "sigma" to "Sigma-Aldrich",
        "alfa" to "Alfa Aesar",
        "acros" to "Acros Organics",
        "tci" to "TCI",
        "罗恩" to "罗恩试剂"
    )

    private val NOISE_CN_WORDS = listOf(
        "分析纯", "化学纯", "优级纯", "危险", "警告", "注意", "保存", "地址",
        "电话", "邮箱", "传真", "网址", "有限公司", "分子式", "分子量", "纯度",
        "货号", "批号", "产品合格", "储存", "防护", "吸入", "皮肤", "眼睛",
        "室温", "避光", "密封", "使用须知", "注意事项", "新试剂", "医药", "试剂",
        "公司", "工业", "材料", "科技", "化工", "生物", "厂", "市", "区", "省", "路"
    )

    fun isValidCas(cas: String): Boolean {
        val parts = cas.trim().split("-")
        if (parts.size != 3) return false
        if (parts[0].length !in 2..7 || parts[1].length != 2 || parts[2].length != 1) return false
        val digits = parts[0] + parts[1]
        if (!digits.all { it.isDigit() } || !parts[2][0].isDigit()) return false
        val checkDigit = parts[2][0] - '0'
        var sum = 0
        var weight = 1
        for (i in digits.length - 1 downTo 0) {
            sum += (digits[i] - '0') * weight
            weight++
        }
        return sum % 10 == checkDigit
    }

    fun extractCasNumbers(text: String): List<String> {
        val normalized = text
            .replace('：', ':')
            .replace('－', '-')
            .replace('—', '-')
            .replace('–', '-')
        val result = linkedSetOf<String>()

        val labeledMatcher = CAS_LABELED_PATTERN.matcher(normalized)
        while (labeledMatcher.find()) {
            val candidate = "${labeledMatcher.group(1)}-${labeledMatcher.group(2)}-${labeledMatcher.group(3)}"
            if (isValidCas(candidate)) {
                result.add(candidate)
            }
        }

        val matcher = CAS_PATTERN.matcher(normalized)
        while (matcher.find()) {
            val candidate = "${matcher.group(1)}-${matcher.group(2)}-${matcher.group(3)}"
            if (isValidCas(candidate)) {
                result.add(candidate)
            }
        }
        return result.toList()
    }

    fun extractSpec(text: String): String {
        val matcher = SPEC_PATTERN.matcher(text)
        while (matcher.find()) {
            val num = matcher.group(1) ?: continue
            val rawUnit = matcher.group(2) ?: continue
            val unit = when (rawUnit.lowercase(Locale.ROOT)) {
                "ml" -> "mL"
                "l" -> "L"
                "kg" -> "kg"
                "mg" -> "mg"
                else -> "g"
            }
            return "$num$unit"
        }
        return ""
    }

    fun extractPurity(text: String): String {
        val parts = linkedSetOf<String>()
        val enMatcher = PURITY_GRADE_EN_PATTERN.matcher(text)
        if (enMatcher.find()) {
            parts.add(enMatcher.group(1) ?: "")
        } else {
            val cnMatcher = PURITY_GRADE_CN_PATTERN.matcher(text)
            if (cnMatcher.find()) {
                parts.add(cnMatcher.group(1) ?: "")
            }
        }
        val pctMatcher = PURITY_PERCENT_PATTERN.matcher(text)
        if (pctMatcher.find()) {
            val pct = (pctMatcher.group(1) ?: "").replace("\\s+".toRegex(), "")
            parts.add(pct)
        }
        return parts.filter { it.isNotBlank() }.joinToString(", ")
    }

    fun extractBrand(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        for ((kw, canonical) in BRAND_KEYWORDS) {
            if (lower.contains(kw.lowercase(Locale.ROOT))) {
                return canonical
            }
        }
        return ""
    }

    fun extractLotNo(text: String): String {
        val m = LOT_PATTERN.matcher(text)
        return if (m.find()) (m.group(1) ?: "").trim() else ""
    }

    fun extractCatalogNo(text: String, cas: String): String {
        val bide = BIDE_CATALOG_PATTERN.matcher(text)
        if (bide.find()) return (bide.group(1) ?: "").trim()

        val labeled = CATALOG_LABELED_PATTERN.matcher(text)
        if (labeled.find()) {
            val code = (labeled.group(1) ?: "").trim()
            if (code != cas && !code.equals("NO", ignoreCase = true)) {
                return code
            }
        }

        val gen = GENERAL_CODE_PATTERN.matcher(text)
        while (gen.find()) {
            val code = gen.group(1) ?: continue
            if (!code.startsWith("H") && !code.startsWith("P3")) {
                return code
            }
        }

        val pcode = PCODE_PATTERN.matcher(text)
        if (pcode.find()) {
            return (pcode.group(1) ?: "").trim()
        }
        return ""
    }

    fun extractFallbackChineseName(text: String): String {
        val lines = text.split('\n', '\r')
            .map { it.trim() }
            .filter { it.length in 2..20 }

        for (line in lines) {
            val cnCount = line.count { it in '\u4e00'..'\u9fa5' }
            if (cnCount < 2) continue
            if (NOISE_CN_WORDS.any { line.contains(it) }) continue
            if (line.any { it.isDigit() } && line.contains(":")) continue
            val cleaned = line.replace("^[\\s:：·•]+|[\\s:：·•]+$".toRegex(), "")
            if (cleaned.length in 2..16) {
                return cleaned
            }
        }
        return ""
    }

    fun parse(
        ocrText: String,
        barcodes: List<String>,
        casLookup: (String) -> ChemicalEntry?
    ): ParsedReagent {
        val primaryBarcode = barcodes.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val combinedText = buildString {
            append(ocrText)
            if (primaryBarcode.isNotEmpty()) {
                append('\n')
                append(primaryBarcode)
            }
        }

        val casList = extractCasNumbers(combinedText)
        val cas = casList.firstOrNull().orEmpty()
        val dictEntry = if (cas.isNotEmpty()) casLookup(cas) else null

        val spec = extractSpec(combinedText)
        val purity = extractPurity(combinedText)
        val brand = extractBrand(combinedText)
        val lotNo = extractLotNo(combinedText)
        val catalogNo = extractCatalogNo(combinedText, cas)
        val ocrCandidate = extractFallbackChineseName(ocrText)
        val dictNameCn = dictEntry?.nameCn?.trim().orEmpty()
        val fromCasDict = dictEntry != null && dictNameCn.isNotEmpty()
        val nameCn = when {
            fromCasDict -> dictNameCn
            cas.isEmpty() -> ocrCandidate
            else -> ""
        }

        return ParsedReagent(
            cas = cas,
            nameCn = nameCn,
            nameEn = dictEntry?.nameEn.orEmpty(),
            formula = dictEntry?.formula.orEmpty(),
            hazard = dictEntry?.hazard.orEmpty(),
            spec = spec,
            purity = purity,
            brand = brand,
            catalogNo = catalogNo,
            lotNo = lotNo,
            barcode = primaryBarcode,
            rawText = ocrText,
            fromCasDict = fromCasDict,
            ocrCandidateName = ocrCandidate
        )
    }

    fun buildSkuKey(cas: String, spec: String, nameCn: String): String {
        val cleanCas = cas.trim()
        val cleanSpec = spec.trim().ifEmpty { "未标规格" }
        val head = if (cleanCas.isNotEmpty()) cleanCas else nameCn.trim().ifEmpty { "UNKNOWN" }
        return "${head}_${cleanSpec}"
    }
}
