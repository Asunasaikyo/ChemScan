package com.lab.chemscan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelParserTest {

    private val mockDict = mapOf(
        "7681-11-0" to ChemicalEntry("7681-11-0", "碘化钾", "Potassium iodide", "KI", "刺激性"),
        "1309-48-4" to ChemicalEntry("1309-48-4", "氧化镁", "Magnesium oxide", "MgO", "刺激性")
    )

    @Test
    fun testCasChecksumValidation() {
        assertTrue(LabelParser.isValidCas("7681-11-0"))
        assertTrue(LabelParser.isValidCas("1309-48-4"))
        assertTrue(LabelParser.isValidCas("142-72-3"))
        assertTrue(LabelParser.isValidCas("865-47-4"))
        assertTrue(LabelParser.isValidCas("7439-96-5"))
        assertFalse(LabelParser.isValidCas("7681-11-9"))
        assertFalse(LabelParser.isValidCas("021-12345678"))
        assertFalse(LabelParser.isValidCas("2026-12-02"))
    }

    @Test
    fun testParseTitanPotassiumIodidePhoto() {
        val sampleOcr = """
            GENERAL-REAGENT
            分析纯 AR
            碘化钾
            500g
            Potassium Iodide, AR, ≥99.0%
            KI
            MW=166 CAS 7681-11-0
            G82065B
            Lot. P3871994 Pcode 01113739
        """.trimIndent()

        val parsed = LabelParser.parse(sampleOcr, emptyList()) { cas -> mockDict[cas] }
        assertEquals("7681-11-0", parsed.cas)
        assertTrue(parsed.fromCasDict)
        assertEquals("碘化钾", parsed.nameCn)
        assertEquals("Potassium iodide", parsed.nameEn)
        assertEquals("KI", parsed.formula)
        assertEquals("500g", parsed.spec)
        assertEquals("AR, ≥99.0%", parsed.purity)
        assertEquals("GENERAL-REAGENT (泰坦)", parsed.brand)
        assertEquals("G82065B", parsed.catalogNo)
        assertEquals("P3871994", parsed.lotNo)
        assertEquals("7681-11-0_500g", LabelParser.buildSkuKey(parsed.cas, parsed.spec, parsed.nameCn))
    }

    @Test
    fun testParseBideMagnesiumOxidePhoto() {
        val sampleOcr = """
            电话: 021-12345678
            毕得医药
            bidepharm.com
            MgO 氧化镁
            Magnesium oxide
            货号: BD137030-500g
            分子式: MgO
            CAS: 1309-48-4
            纯度: 99%
        """.trimIndent()

        val parsed = LabelParser.parse(sampleOcr, listOf("https://www.bidepharm.com/p/BD137030")) { cas ->
            mockDict[cas]
        }
        assertEquals("1309-48-4", parsed.cas)
        assertTrue(parsed.fromCasDict)
        assertEquals("氧化镁", parsed.nameCn)
        assertEquals("500g", parsed.spec)
        assertEquals("99%", parsed.purity)
        assertEquals("毕得医药", parsed.brand)
        assertEquals("BD137030-500g", parsed.catalogNo)
    }

    @Test
    fun testCasPriorityOverGarbledOcrNameWhenDictMiss() {
        val sampleOcr = """
            权丁醇钾
            CAS: 865-47-4
            99%
        """.trimIndent()

        val parsed = LabelParser.parse(sampleOcr, emptyList()) { null }
        assertEquals("865-47-4", parsed.cas)
        assertFalse(parsed.fromCasDict)
        assertEquals("", parsed.nameCn)
        assertEquals("权丁醇钾", parsed.ocrCandidateName)
    }

    @Test
    fun testFallbackNameWithoutCas() {
        val sampleOcr = """
            示例工业材料有限公司
            注意事项
            中性硅胶粉
            250g
        """.trimIndent()

        val parsed = LabelParser.parse(sampleOcr, emptyList()) { null }
        assertEquals("", parsed.cas)
        assertEquals("中性硅胶粉", parsed.nameCn)
        assertEquals("250g", parsed.spec)
    }

    @Test
    fun testZoneQrHelpers() {
        val zoneWithOwnUrl = LabZone(
            id = 1,
            name = "试剂柜第一层",
            sheetUrl = "https://www.kdocs.cn/l/abcd1234?tab=BB08J2"
        )
        val qrContent = ZoneQrHelper.buildZoneQrContent(zoneWithOwnUrl, "https://www.kdocs.cn/l/fallback")
        assertTrue(qrContent.startsWith("https://www.kdocs.cn/l/abcd1234?tab=BB08J2#chemscan_zone="))
        assertEquals("试剂柜第一层", ZoneQrHelper.extractZoneHintFromQr(qrContent))
        assertEquals("BB08J2", ZoneQrHelper.extractTabParam(qrContent))

        val zoneUsingFallback = LabZone(id = 2, name = "实验台上层", sheetUrl = "")
        val qrFallback = ZoneQrHelper.buildZoneQrContent(zoneUsingFallback, "https://www.kdocs.cn/l/main999")
        assertTrue(qrFallback.startsWith("https://www.kdocs.cn/l/main999#chemscan_zone="))
        assertEquals("实验台上层", ZoneQrHelper.extractZoneHintFromQr(qrFallback))
        assertNull(ZoneQrHelper.extractTabParam("https://www.kdocs.cn/l/main999"))
        assertNull(ZoneQrHelper.extractZoneHintFromQr("https://www.kdocs.cn/l/main999"))

        val wpsZone = LabZone(id = 3, name = "试剂柜第二层", sheetUrl = "https://www.kdocs.cn/l/demo123#sheet=abc123")
        val qrWps = ZoneQrHelper.buildZoneQrContent(wpsZone, "https://www.kdocs.cn/l/main999")
        assertTrue(qrWps.startsWith("https://www.kdocs.cn/l/demo123#sheet=abc123&chemscan_zone="))
        assertEquals("abc123", ZoneQrHelper.extractTabParam(qrWps))
        assertEquals("试剂柜第二层", ZoneQrHelper.extractZoneHintFromQr(qrWps))
        assertEquals("https://www.kdocs.cn/l/demo123#sheet=abc123", ZoneQrHelper.stripChemScanAnchor(qrWps))
    }
}
