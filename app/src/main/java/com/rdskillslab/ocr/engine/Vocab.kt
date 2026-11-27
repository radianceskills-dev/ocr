package com.rdskillslab.ocr.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer

/**
 * Token vocabulary for the Indra line recognizer.
 * Class 0 is CTC blank. Class i + 1 is chars[i].
 */
class Vocab(val chars: List<String>) {
    val index: Map<String, Int> = chars.withIndex().associate { (i, c) -> c to (i + 1) }
    val hasCommands: Boolean = chars.any { it.length > 1 }
    val isJamo: Boolean = "\u1100" in index

    fun decode(ids: List<Int>): String {
        val toks = ids.mapNotNull { id ->
            if (id > 0 && id <= chars.size) chars[id - 1] else null
        }
        if (isJamo) {
            return Normalizer.normalize(toks.joinToString(""), Normalizer.Form.NFC)
        }
        if (!hasCommands) {
            return toks.joinToString("")
        }
        val sb = StringBuilder()
        for (k in toks.indices) {
            val t = toks[k]
            sb.append(t)
            val nxt = if (k + 1 < toks.size) toks[k + 1] else ""
            if (t.length > 2 && t[0] == '\\' && t.substring(1).all { it.isLetter() } &&
                nxt.isNotEmpty() && nxt[0].isLetter()
            ) {
                sb.append(' ')
            }
        }
        return sb.toString()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(jsonStr: String): Vocab {
            val obj = json.parseToJsonElement(jsonStr).jsonObject
            val blank = obj["blank"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            require(blank == 0) { "Only blank=0 vocabularies are supported" }
            val chars = obj["chars"]!!.jsonArray.map { it.jsonPrimitive.content }
            return Vocab(chars)
        }
    }
}
