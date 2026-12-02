package com.lab.chemscan

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object PubChemClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    fun fetchByCas(cas: String): ChemicalEntry? {
        val cleanCas = cas.trim()
        if (!LabelParser.isValidCas(cleanCas)) return null
        return try {
            val encoded = URLEncoder.encode(cleanCas, "UTF-8")
            val url =
                "https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/name/$encoded/property/MolecularFormula,Title/JSON"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val props = JSONObject(body)
                    .optJSONObject("PropertyTable")
                    ?.optJSONArray("Properties")
                    ?.optJSONObject(0) ?: return null
                val title = props.optString("Title").trim()
                val formula = props.optString("MolecularFormula").trim()
                if (title.isEmpty() && formula.isEmpty()) return null
                val nameCn = if (title.isNotEmpty()) translateToChinese(title) else ""
                ChemicalEntry(
                    cas = cleanCas,
                    nameCn = nameCn,
                    nameEn = title,
                    formula = formula,
                    hazard = ""
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun translateToChinese(englishTitle: String): String {
        return try {
            val encoded = URLEncoder.encode(englishTitle, "UTF-8")
            val url = "https://api.mymemory.translated.net/get?q=$encoded&langpair=en|zh-CN"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val body = resp.body?.string() ?: return ""
                val translated = JSONObject(body)
                    .optJSONObject("responseData")
                    ?.optString("translatedText")
                    ?.trim()
                    .orEmpty()
                if (translated.any { it in '\u4e00'..'\u9fa5' }) translated else ""
            }
        } catch (_: Exception) {
            ""
        }
    }
}
