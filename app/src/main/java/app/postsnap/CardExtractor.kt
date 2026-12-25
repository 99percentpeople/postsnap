package app.postsnap

import android.content.Context
import android.os.Build
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Multimodal normalized input passed to every offline card-understanding backend
 * (deterministic QR/vCard protocols, universal layout baseline, or future on-device SLM/VLM/ONNX NER).
 */
data class CardDocument(
    val frontText: String,
    val backText: String = "",
    val frontBoxes: List<TextBox> = emptyList(),
    val backBoxes: List<TextBox> = emptyList(),
    val barcodes: List<CardBarcode> = emptyList(),
    val frontAspect: Float = 1.5f,
    val frontImagePath: String? = null,
    val backImagePath: String? = null
) {
    val qrPayloads: List<String>
        get() = barcodes.filter { is2DBarcodeFormat(it.format) }.map { it.value }.distinct()
}

/**
 * Unified structured output contract shared across all extractors.
 */
data class ExtractedCardData(
    val cardType: CardType? = null,
    val cardTypeConfidence: Float = 0f,
    val names: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
    val departments: List<String> = emptyList(),
    val companies: List<String> = emptyList(),
    val methods: List<ContactMethod> = emptyList(),
    val fields: List<CardField> = emptyList(),
    val extractorId: String = "unknown"
)

/**
 * Pluggable offline card-understanding backend.
 * Higher [priority] extractors take precedence during canonical fusion (e.g., deterministic
 * protocol parsers = 100, on-device LLM/VLM/NER model = 80, universal layout baseline = 50).
 */
interface CardExtractor {
    val id: String
    val displayName: String
    val priority: Int
    val available: Boolean
    suspend fun extract(doc: CardDocument): ExtractedCardData?
}

/**
 * Runtime-agnostic adapter for any on-device text/multimodal LLM (e.g. Qwen2.5-0.5B/1.5B,
 * Gemma-3-1B/3n, SmolLM2 via MediaPipe LLM / LiteRT-LM / llama.cpp / ONNX Runtime GenAI).
 */
interface LocalLlmBackend {
    val id: String
    val displayName: String
    val available: Boolean
    suspend fun generate(systemPrompt: String, userPrompt: String): String?
}

/**
 * Runtime-agnostic adapter for lightweight on-device token/span classifiers (e.g. multilingual
 * ONNX NER / GLiNER / LayoutLMv3 running on [OnnxRuntime]).
 */
enum class CardEntityKind {
    PERSON, ROLE, DEPARTMENT, ORGANIZATION,
    PHONE, FAX, EMAIL, WEBSITE, ADDRESS,
    DATE, VENUE, SEAT, PRICE, CODE
}

data class LabeledEntitySpan(
    val kind: CardEntityKind,
    val text: String,
    val score: Float = 1f
)

interface TokenSpanBackend {
    val id: String
    val displayName: String
    val available: Boolean
    suspend fun tag(doc: CardDocument): List<LabeledEntitySpan>
}

/**
 * Metadata for an optional user-installed offline model pack stored in `filesDir/models/`.
 */
data class LocalModelPack(
    val id: String,
    val name: String,
    val format: String,
    val file: File,
    val sizeBytes: Long
)

internal object LocalModelCatalog {
    fun modelsDir(context: Context): File = File(context.filesDir, "models")

    fun discover(context: Context): List<LocalModelPack> {
        val dir = modelsDir(context)
        if (!dir.isDirectory) return emptyList()
        val packs = mutableListOf<LocalModelPack>()
        val supportedExts = setOf("onnx", "gguf", "task", "litertlm", "bin")
        dir.listFiles()?.sortedBy { it.name }?.forEach { entry ->
            when {
                entry.isDirectory -> {
                    val manifest = File(entry, "manifest.json")
                    if (manifest.isFile) {
                        runCatching {
                            val obj = MiniJson.parseObject(manifest.readText()) ?: return@runCatching
                            val fileName = obj.str("file")
                            val modelFile = File(entry, fileName)
                            if (fileName.isNotEmpty() && modelFile.isFile) {
                                packs += LocalModelPack(
                                    id = obj.str("id").ifBlank { entry.name },
                                    name = obj.str("name").ifBlank { entry.name },
                                    format = obj.str("format").ifBlank { modelFile.extension.lowercase(Locale.ROOT) },
                                    file = modelFile,
                                    sizeBytes = modelFile.length()
                                )
                            }
                        }
                    }
                }
                entry.isFile && entry.extension.lowercase(Locale.ROOT) in supportedExts -> {
                    packs += LocalModelPack(
                        id = entry.nameWithoutExtension,
                        name = entry.nameWithoutExtension,
                        format = entry.extension.lowercase(Locale.ROOT),
                        file = entry,
                        sizeBytes = entry.length()
                    )
                }
            }
        }
        return packs
    }
}

// ---------------------------------------------------------------------------
// General-purpose Unicode normalization & near-duplicate clustering (zero hardcoding)
// ---------------------------------------------------------------------------

private object ScriptFold {
    private val t2sLock = Any()
    private val tradToSimp: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                android.icu.text.Transliterator.getInstance("Traditional-Simplified")
            }.getOrNull()
        } else null
    }

    fun foldForComparison(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val simplified = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val trans = tradToSimp
            if (trans is android.icu.text.Transliterator && nfkc.any { it in '\u3400'..'\u9fff' }) {
                synchronized(t2sLock) {
                    runCatching { trans.transliterate(nfkc) }.getOrDefault(nfkc)
                }
            } else nfkc
        } else nfkc
        return simplified
            .lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
    }
}

internal fun canonicalComparisonKey(raw: String): String = ScriptFold.foldForComparison(raw)

private fun isCjkDominant(text: String): Boolean {
    val cjk = text.count { it in '\u3400'..'\u9fff' }
    val lat = text.count { it in 'a'..'z' || it in 'A'..'Z' }
    return cjk > 0 && cjk >= lat
}

private fun sameScriptClass(a: String, b: String): Boolean {
    val aCjk = isCjkDominant(a)
    val bCjk = isCjkDominant(b)
    if (aCjk != bCjk) return false
    val aHasCjk = a.any { it in '\u3400'..'\u9fff' }
    val bHasCjk = b.any { it in '\u3400'..'\u9fff' }
    val aHasLat = a.any { it in 'a'..'z' || it in 'A'..'Z' }
    val bHasLat = b.any { it in 'a'..'z' || it in 'A'..'Z' }
    // Keep pure CJK and pure Latin separate so bilingual pairs ("帝國集團" & "Empire Group") both survive.
    if ((aHasCjk && !aHasLat && !bHasCjk && bHasLat) || (!aHasCjk && aHasLat && bHasCjk && !bHasLat)) return false
    return true
}

internal fun normalizedEditSimilarity(a: String, b: String): Float {
    if (a == b) return 1f
    val n = a.length
    val m = b.length
    if (n == 0 || m == 0) return 0f
    val maxLen = max(n, m)
    if (abs(n - m).toFloat() / maxLen > 0.35f) return 0f
    var prev = IntArray(m + 1) { it }
    var curr = IntArray(m + 1)
    for (i in 1..n) {
        curr[0] = i
        val ca = a[i - 1]
        for (j in 1..m) {
            val cost = if (ca == b[j - 1]) 0 else 1
            curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
        }
        val tmp = prev
        prev = curr
        curr = tmp
    }
    return 1f - (prev[m].toFloat() / maxLen)
}

internal fun areNearDuplicateValues(rawA: String, rawB: String): Boolean {
    val keyA = canonicalComparisonKey(rawA)
    val keyB = canonicalComparisonKey(rawB)
    if (keyA.isEmpty() || keyB.isEmpty()) return false
    if (keyA == keyB) return true
    if (!sameScriptClass(rawA, rawB)) return false

    val minLen = min(keyA.length, keyB.length)
    val maxLen = max(keyA.length, keyB.length)
    // Exact containment of a substantial same-script string (e.g. "Empire Group" vs "Empire Group Holdings Limited")
    if (minLen >= 4 && (keyA in keyB || keyB in keyA)) {
        val ratio = minLen.toFloat() / maxLen
        if (ratio >= 0.55f) return true
    }

    val threshold = when {
        isCjkDominant(rawA) && minLen >= 5 -> 0.72f
        minLen >= 8 -> 0.80f
        minLen >= 5 -> 0.84f
        else -> return false
    }
    return normalizedEditSimilarity(keyA, keyB) >= threshold
}

/**
 * General priority-aware near-duplicate clustering: merges OCR typos (e.g. "Limte" vs "Limited",
 * 1-2 char CJK OCR slips) and Traditional/Simplified duplicates while preserving genuinely distinct
 * bilingual or multi-entity values.
 */
internal fun clusterCanonicalStrings(weighted: List<Pair<Int, String>>, limit: Int = 6): List<String> {
    if (weighted.isEmpty()) return emptyList()
    data class Cluster(
        var priority: Int,
        var best: String,
        var count: Int = 1
    )
    // Count normalized occurrences so repeated clean strings outrank one-off OCR typos at the same priority.
    val freq = HashMap<String, Int>()
    for ((_, raw) in weighted) {
        val k = canonicalComparisonKey(raw)
        if (k.isNotEmpty()) freq[k] = (freq[k] ?: 0) + 1
    }
    val ordered = weighted
        .map { (prio, text) -> prio to text.trim() }
        .filter { it.second.isNotEmpty() }
        .sortedWith(
            compareByDescending<Pair<Int, String>> { it.first }
                .thenByDescending { freq[canonicalComparisonKey(it.second)] ?: 1 }
                .thenByDescending { it.second.length }
        )

    val clusters = mutableListOf<Cluster>()
    for ((prio, cand) in ordered) {
        val existing = clusters.firstOrNull { areNearDuplicateValues(it.best, cand) }
        if (existing == null) {
            clusters += Cluster(prio, cand, 1)
        } else {
            existing.count++
            // Only replace representative at the same priority when the new variant is clearly more complete.
            if (prio > existing.priority) {
                existing.priority = prio
                existing.best = cand
            } else if (prio == existing.priority) {
                val candFreq = freq[canonicalComparisonKey(cand)] ?: 1
                val bestFreq = freq[canonicalComparisonKey(existing.best)] ?: 1
                val candClean = cand.length > existing.best.length &&
                    canonicalComparisonKey(existing.best) in canonicalComparisonKey(cand)
                if (candFreq > bestFreq || candClean) {
                    existing.best = cand
                }
            }
        }
    }
    return clusters.take(limit).map { it.best }
}

// ---------------------------------------------------------------------------
// Built-in Extractor 1: Deterministic Standard Protocols (vCard / MeCard / URI)
// ---------------------------------------------------------------------------

internal object StructuredProtocolExtractor : CardExtractor {
    override val id = "structured-protocol"
    override val displayName = "Standard QR / vCard Parser"
    override val priority = 100
    override val available = true

    override suspend fun extract(doc: CardDocument): ExtractedCardData? {
        val infos = doc.qrPayloads.mapNotNull(::parseQrPayload)
        if (infos.isEmpty()) return null
        val names = mutableListOf<String>()
        val roles = mutableListOf<String>()
        val depts = mutableListOf<String>()
        val companies = mutableListOf<String>()
        val methods = mutableListOf<ContactMethod>()
        for (info in infos) {
            if (info.name.isNotBlank()) names += info.name
            if (info.secondaryName.isNotBlank()) names += info.secondaryName
            if (info.role.isNotBlank()) roles += info.role
            if (info.department.isNotBlank()) depts += info.department
            if (info.company.isNotBlank()) companies += info.company
            methods += info.methods
        }
        val hasVcardIdentity = names.isNotEmpty() || roles.isNotEmpty() || companies.isNotEmpty()
        return ExtractedCardData(
            cardType = if (hasVcardIdentity) CardType.BUSINESS else null,
            cardTypeConfidence = if (hasVcardIdentity) 0.90f else 0f,
            names = names.distinctBy(::canonicalComparisonKey),
            roles = roles.distinctBy(::canonicalComparisonKey),
            departments = depts.distinctBy(::canonicalComparisonKey),
            companies = companies.distinctBy(::canonicalComparisonKey),
            methods = cleanMethods(methods),
            extractorId = id
        )
    }
}

// ---------------------------------------------------------------------------
// Built-in Extractor 2: Universal Layout & Structural Baseline
// ---------------------------------------------------------------------------

internal object StructuralLayoutExtractor : CardExtractor {
    override val id = "structural-layout"
    override val displayName = "Universal Layout & Text Engine"
    override val priority = 50
    override val available = true

    override suspend fun extract(doc: CardDocument): ExtractedCardData {
        val opts = ContactOptions(
            front = doc.frontText,
            back = doc.backText,
            frontBoxes = doc.frontBoxes,
            backBoxes = doc.backBoxes,
            qrPayloads = doc.qrPayloads
        )
        val type = classifyCardType(
            frontText = doc.frontText,
            backText = doc.backText,
            barcodes = doc.barcodes,
            frontAspect = doc.frontAspect,
            contactOptions = opts
        )
        val fields = extractCardFields(type, doc.frontText, doc.backText, doc.barcodes)
        return ExtractedCardData(
            cardType = type,
            cardTypeConfidence = 0.65f,
            names = opts.detectedNames,
            roles = opts.roles,
            departments = opts.departments,
            companies = opts.companies,
            methods = cleanMethods(opts.suggestions.map { it.method }),
            fields = fields,
            extractorId = id
        )
    }
}

// ---------------------------------------------------------------------------
// Model-Ready Adapters: Prompt-Based On-Device SLM/VLM + ONNX Token Classifier
// ---------------------------------------------------------------------------

internal object CardExtractionSchema {
    const val SYSTEM_PROMPT =
        "You extract structured metadata from scanned cards (business cards, postcards, tickets, memberships, collectibles). " +
            "Return ONLY a valid JSON object matching this schema: " +
            "{\"type\":\"business|postcard|ticket|membership|collectible|other\"," +
            "\"names\":[],\"roles\":[],\"departments\":[],\"companies\":[]," +
            "\"phones\":[],\"faxes\":[],\"emails\":[],\"websites\":[],\"addresses\":[]," +
            "\"social\":[{\"platform\":\"\",\"value\":\"\"}]," +
            "\"fields\":[{\"key\":\"\",\"label\":\"\",\"value\":\"\"}]}. " +
            "Never invent information not present in the OCR or QR text. Keep original script and separate bilingual names/titles into array entries."

    fun buildUserPrompt(doc: CardDocument): String = buildString {
        append("Aspect ratio: ").append(String.format(Locale.US, "%.2f", doc.frontAspect)).append('\n')
        if (doc.frontText.isNotBlank()) {
            append("--- FRONT OCR ---\n").append(doc.frontText.trim()).append('\n')
        }
        if (doc.backText.isNotBlank()) {
            append("--- BACK OCR ---\n").append(doc.backText.trim()).append('\n')
        }
        if (doc.barcodes.isNotEmpty()) {
            append("--- BARCODES / QR ---\n")
            for (b in doc.barcodes.take(6)) {
                append('[').append(b.displayFormat).append("] ").append(b.value.take(500)).append('\n')
            }
        }
    }

    /**
     * Parses model JSON output safely (stripping optional markdown fences) and enforces grounding
     * so hallucinated tokens absent from the scanned card are rejected automatically.
     */
    fun parseModelJson(raw: String, doc: CardDocument, extractorId: String): ExtractedCardData? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = MiniJson.parseObject(raw.substring(start, end + 1)) ?: return null
        val corpus = canonicalComparisonKey(
            buildString {
                append(doc.frontText).append('\n')
                append(doc.backText).append('\n')
                doc.barcodes.forEach { append(it.value).append('\n') }
            }
        )

        fun isGrounded(value: String): Boolean {
            if (corpus.isEmpty()) return true
            val key = canonicalComparisonKey(value)
            if (key.length < 2) return false
            if (key in corpus) return true
            val digits = value.filter(Char::isDigit)
            if (digits.length >= 7) return digits in corpus
            // N-gram grounding: allows minor OCR typo repairs while rejecting fabricated entities.
            val step = if (isCjkDominant(value) || key.length < 4) 2 else 3
            val total = key.length - step + 1
            if (total <= 0) return key in corpus
            var hits = 0
            for (idx in 0 until total) {
                if (key.substring(idx, idx + step) in corpus) hits++
            }
            return hits.toFloat() / total >= 0.60f
        }

        fun stringList(key: String): List<String> =
            obj.arr(key).mapNotNull { it as? String }
                .map(String::trim)
                .filter { it.isNotEmpty() && isGrounded(it) }

        val methods = mutableListOf<ContactMethod>()
        stringList("phones").forEach { methods += ContactMethod(ContactType.PHONE, it) }
        stringList("faxes").forEach { methods += ContactMethod(ContactType.OTHER, it, label = "Fax") }
        stringList("emails").forEach { methods += ContactMethod(ContactType.EMAIL, it) }
        stringList("websites").forEach { methods += ContactMethod(ContactType.WEBSITE, it) }
        stringList("addresses").forEach { methods += ContactMethod(ContactType.ADDRESS, it) }
        for (entry in obj.arr("social")) {
            @Suppress("UNCHECKED_CAST")
            val item = entry as? Map<String, Any?> ?: continue
            val platform = item.str("platform")
            val value = item.str("value")
            if (value.isNotEmpty() && isGrounded(value)) {
                methods += if (platform.equals("WeChat", ignoreCase = true)) {
                    ContactMethod(ContactType.WECHAT, value)
                } else {
                    ContactMethod(ContactType.OTHER, value, label = platform.ifBlank { "Social" })
                }
            }
        }
        val fields = mutableListOf<CardField>()
        for (entry in obj.arr("fields")) {
            @Suppress("UNCHECKED_CAST")
            val item = entry as? Map<String, Any?> ?: continue
            val k = item.str("key").lowercase(Locale.ROOT)
            val v = item.str("value")
            val l = item.str("label")
            if (k.isNotEmpty() && v.isNotEmpty() && isGrounded(v)) {
                fields += CardField(k, v, l)
            }
        }
        val rawType = obj.str("type")
        val parsedType = rawType.takeIf(String::isNotEmpty)?.let(CardType::fromKey)
        return ExtractedCardData(
            cardType = parsedType,
            cardTypeConfidence = if (parsedType != null) 0.85f else 0f,
            names = stringList("names"),
            roles = stringList("roles"),
            departments = stringList("departments"),
            companies = stringList("companies"),
            methods = cleanMethods(methods),
            fields = cleanCardFields(fields),
            extractorId = extractorId
        )
    }
}

private fun Map<String, Any?>.str(key: String): String = (this[key] as? String)?.trim().orEmpty()
private fun Map<String, Any?>.arr(key: String): List<Any?> = (this[key] as? List<*>).orEmpty()

// Tiny pure-Kotlin JSON parser so model JSON extraction works identically on Android and JVM unit tests.
private class MiniJson(private val s: String) {
    private var i = 0
    private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun parseValue(): Any? {
        skipWs()
        if (i >= s.length) return null
        return when (s[i]) {
            '{' -> parseObj()
            '[' -> parseArr()
            '"' -> parseStr()
            't' -> if (s.startsWith("true", i)) { i += 4; true } else null
            'f' -> if (s.startsWith("false", i)) { i += 5; false } else null
            'n' -> if (s.startsWith("null", i)) { i += 4; null } else null
            else -> parsePrimitive()
        }
    }

    private fun parseObj(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        i++ // '{'
        skipWs()
        if (i < s.length && s[i] == '}') { i++; return out }
        while (i < s.length) {
            skipWs()
            if (i >= s.length || s[i] != '"') break
            val key = parseStr()
            skipWs()
            if (i >= s.length || s[i] != ':') break
            i++
            out[key] = parseValue()
            skipWs()
            if (i < s.length && s[i] == ',') { i++; continue }
            if (i < s.length && s[i] == '}') { i++; break }
            break
        }
        return out
    }

    private fun parseArr(): List<Any?> {
        val out = ArrayList<Any?>()
        i++ // '['
        skipWs()
        if (i < s.length && s[i] == ']') { i++; return out }
        while (i < s.length) {
            out += parseValue()
            skipWs()
            if (i < s.length && s[i] == ',') { i++; continue }
            if (i < s.length && s[i] == ']') { i++; break }
            break
        }
        return out
    }

    private fun parseStr(): String {
        val sb = StringBuilder()
        i++ // '"'
        while (i < s.length) {
            val c = s[i++]
            if (c == '"') break
            if (c == '\\' && i < s.length) {
                when (val esc = s[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'u' -> if (i + 4 <= s.length) {
                        s.substring(i, i + 4).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        i += 4
                    }
                    else -> sb.append(esc)
                }
            } else sb.append(c)
        }
        return sb.toString()
    }

    private fun parsePrimitive(): String {
        val start = i
        while (i < s.length && s[i] !in ",}] \t\r\n") i++
        return s.substring(start, i)
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun parseObject(raw: String): Map<String, Any?>? =
            runCatching { MiniJson(raw).parseValue() as? Map<String, Any?> }.getOrNull()
    }
}

class PromptCardExtractor(
    private val backend: LocalLlmBackend,
    override val priority: Int = 80
) : CardExtractor {
    override val id: String get() = backend.id
    override val displayName: String get() = backend.displayName
    override val available: Boolean get() = backend.available

    override suspend fun extract(doc: CardDocument): ExtractedCardData? {
        if (!available) return null
        val raw = runCatching {
            backend.generate(CardExtractionSchema.SYSTEM_PROMPT, CardExtractionSchema.buildUserPrompt(doc))
        }.getOrNull() ?: return null
        return CardExtractionSchema.parseModelJson(raw, doc, id)
    }
}

class TokenSpanCardExtractor(
    private val backend: TokenSpanBackend,
    override val priority: Int = 75
) : CardExtractor {
    override val id: String get() = backend.id
    override val displayName: String get() = backend.displayName
    override val available: Boolean get() = backend.available

    override suspend fun extract(doc: CardDocument): ExtractedCardData? {
        if (!available) return null
        val spans = runCatching { backend.tag(doc) }.getOrNull().orEmpty().filter { it.score >= 0.45f }
        if (spans.isEmpty()) return null
        val names = mutableListOf<String>()
        val roles = mutableListOf<String>()
        val depts = mutableListOf<String>()
        val companies = mutableListOf<String>()
        val methods = mutableListOf<ContactMethod>()
        val fields = mutableListOf<CardField>()
        for (span in spans) {
            val v = span.text.trim()
            if (v.isEmpty()) continue
            when (span.kind) {
                CardEntityKind.PERSON -> names += v
                CardEntityKind.ROLE -> roles += v
                CardEntityKind.DEPARTMENT -> depts += v
                CardEntityKind.ORGANIZATION -> companies += v
                CardEntityKind.PHONE -> methods += ContactMethod(ContactType.PHONE, v)
                CardEntityKind.FAX -> methods += ContactMethod(ContactType.OTHER, v, label = "Fax")
                CardEntityKind.EMAIL -> methods += ContactMethod(ContactType.EMAIL, v)
                CardEntityKind.WEBSITE -> methods += ContactMethod(ContactType.WEBSITE, v)
                CardEntityKind.ADDRESS -> methods += ContactMethod(ContactType.ADDRESS, v)
                CardEntityKind.DATE -> fields += CardField("date", v)
                CardEntityKind.VENUE -> fields += CardField("venue", v)
                CardEntityKind.SEAT -> fields += CardField("seat", v)
                CardEntityKind.PRICE -> fields += CardField("price", v)
                CardEntityKind.CODE -> fields += CardField("code", v)
            }
        }
        return ExtractedCardData(
            names = names,
            roles = roles,
            departments = depts,
            companies = companies,
            methods = cleanMethods(methods),
            fields = cleanCardFields(fields),
            extractorId = id
        )
    }
}

// ---------------------------------------------------------------------------
// Central Pluggable Pipeline & Priority-Weighted Fusion
// ---------------------------------------------------------------------------

object CardExtractionPipeline {
    private val customExtractors = CopyOnWriteArrayList<CardExtractor>()

    fun register(extractor: CardExtractor) {
        customExtractors.removeAll { it.id == extractor.id }
        customExtractors.add(extractor)
    }

    fun unregister(extractorId: String) {
        customExtractors.removeAll { it.id == extractorId }
    }

    fun activeExtractors(): List<CardExtractor> =
        (listOf(StructuredProtocolExtractor, StructuralLayoutExtractor) + customExtractors)
            .filter { it.available }
            .sortedByDescending { it.priority }

    fun summaryLabel(): String {
        val active = activeExtractors()
        val custom = active.filter { it.id != StructuredProtocolExtractor.id && it.id != StructuralLayoutExtractor.id }
        return if (custom.isNotEmpty()) {
            custom.joinToString(" + ") { it.displayName }
        } else {
            "QR/vCard + Universal Layout Engine"
        }
    }

    suspend fun extract(doc: CardDocument): ExtractedCardData {
        val active = activeExtractors()
        val outputs = mutableListOf<Pair<Int, ExtractedCardData>>()
        for (ext in active) {
            val res = runCatching { ext.extract(doc) }.getOrNull() ?: continue
            outputs += ext.priority to res
        }
        return fuse(outputs)
    }

    /**
     * Synchronous convenience entry point for single-transaction SQLite auto-fill when only
     * deterministic / layout extractors are active, or via runBlocking inside background IO threads.
     */
    internal fun fuse(outputs: List<Pair<Int, ExtractedCardData>>): ExtractedCardData {
        if (outputs.isEmpty()) return ExtractedCardData(cardType = CardType.POSTCARD, extractorId = "empty")

        // 1. Resolve CardType by highest priority + confidence.
        val bestTypeEntry = outputs
            .filter { it.second.cardType != null && it.second.cardTypeConfidence > 0f }
            .maxWithOrNull(
                compareBy<Pair<Int, ExtractedCardData>> { it.first }
                    .thenBy { it.second.cardTypeConfidence }
            )
        val resolvedType = bestTypeEntry?.second?.cardType ?: CardType.POSTCARD

        // 2. Priority-weighted near-duplicate clustering for identity entities.
        val companies = clusterCanonicalStrings(
            outputs.flatMap { (p, d) -> d.companies.map { p to it } },
            limit = 4
        )
        val departments = clusterCanonicalStrings(
            outputs.flatMap { (p, d) -> d.departments.map { p to it } },
            limit = 4
        )
        val roles = clusterCanonicalStrings(
            outputs.flatMap { (p, d) -> d.roles.map { p to it } },
            limit = 5
        )
        val rawNames = clusterCanonicalStrings(
            outputs.flatMap { (p, d) -> d.names.map { p to it } },
            limit = 4
        )

        // 3. Cross-field mutual exclusion: never let a confirmed company/role/department duplicate into names.
        val nonNameKeys = (companies + roles + departments).mapTo(HashSet(), ::canonicalComparisonKey)
        val names = rawNames.filter { cand ->
            val k = canonicalComparisonKey(cand)
            k.isNotEmpty() && k !in nonNameKeys
        }

        // 4. Merge contact methods in priority order and suppress any PHONE that duplicates a confirmed FAX.
        val allMethods = cleanMethods(
            outputs.sortedByDescending { it.first }.flatMap { it.second.methods }
        )
        val faxDigitKeys = allMethods
            .filter { it.isFax }
            .map { it.value.filter(Char::isDigit).takeLast(8) }
            .filter { it.length >= 7 }
            .toSet()
        val dedupedMethods = allMethods.filterNot { m ->
            m.type == ContactType.PHONE &&
                m.value.filter(Char::isDigit).takeLast(8) in faxDigitKeys
        }

        // 5. Merge structured extra fields (deduplicated by key + canonical value).
        val fields = cleanCardFields(
            outputs.sortedByDescending { it.first }.flatMap { it.second.fields }
        )

        val sourceIds = outputs.map { it.second.extractorId }.distinct().joinToString("+")
        return ExtractedCardData(
            cardType = resolvedType,
            cardTypeConfidence = bestTypeEntry?.second?.cardTypeConfidence ?: 0.5f,
            names = names,
            roles = roles,
            departments = departments,
            companies = companies,
            methods = dedupedMethods,
            fields = fields,
            extractorId = sourceIds
        )
    }
}
