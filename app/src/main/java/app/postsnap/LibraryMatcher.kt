package app.postsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class LibraryMatch(val card: Card, val isBack: Boolean = false) {
    val side: Side get() = if (isBack) card.back ?: card.front else card.front
}

internal data class MatchCandidate(
    val card: Card,
    val isBack: Boolean,
    val side: Side,
    val visual: Float,
    val colorDistance: Int = 0,
    val strictVisual: Boolean = true,
    val aspectCompatible: Boolean = true
)

internal data class TrayProbe(
    val id: Long,
    val signature: Signature,
    val text: String,
    val aspect: Float
)

private val backBoilerplatePhrase = Regex(
    "(?iu)\\b(?:" +
        "post\\s*card|carte\\s+postale|postkarte|tarjet[ao]\\s+postal|" +
        "place\\s+stamp\\s+here|affix\\s+stamp\\s+here|stamp\\s+here|postage\\s+stamp|stamp|" +
        "air\\s*mail|par\\s+avion|correspondence|address|message|printed\\s+in\\s+[a-z]{2,20}|" +
        "made\\s+in\\s+[a-z]{2,20}|all\\s+rights\\s+reserved|copyright" +
        ")\\b|" +
        "(?:中国邮政|邮政编码|贴邮票处|明信片|邮编|邮票|航空|寄件人|收件人|通信处|版权所有|郵便はがき|はがき|切手|우편엽서|엽서|우표)"
)

private fun isCjkCodePoint(c: Char): Boolean {
    val code = c.code
    return code in 0x3040..0x30FF || // Hiragana & Katakana
        code in 0x3400..0x9FFF || // CJK Unified Ideographs + Ext A
        code in 0xAC00..0xD7AF // Hangul Syllables
}

private fun stripBackBoilerplate(normalized: String): String =
    backBoilerplatePhrase.replace(normalized, " ")

// Build symmetric, script-aware n-grams: 2-grams across CJK characters (high entropy, typo-resilient)
// and 3-grams across non-CJK runs (exact backward compatibility for pure Latin/digit text).
private fun buildScriptGrams(content: String): Set<String> {
    if (content.length < 2) return emptySet()
    val out = HashSet<String>(content.length)
    var i = 0
    while (i < content.length) {
        if (isCjkCodePoint(content[i])) {
            if (i + 1 < content.length) out += content.substring(i, i + 2)
            i++
        } else {
            val start = i
            while (i < content.length && !isCjkCodePoint(content[i])) i++
            val run = content.substring(start, i)
            if (run.length >= 3) {
                for (j in 0..run.length - 3) out += run.substring(j, j + 3)
            } else if (run.length == 2 && (start > 0 || i < content.length)) {
                out += run
            }
            if (i < content.length && start < i) {
                out += content.substring(i - 1, i + 1)
            }
        }
    }
    return out
}

private fun ngramSimilarity(a: Set<String>, b: Set<String>, lenA: Int, lenB: Int): Float {
    if (a.isEmpty() || b.isEmpty()) return 0f
    val small = if (a.size <= b.size) a else b
    val large = if (a.size <= b.size) b else a
    var shared = 0
    for (g in small) if (g in large) shared++
    if (shared == 0) return 0f
    val dice = 2f * shared / (a.size + b.size)
    val minLen = min(lenA, lenB)
    val maxLen = max(lenA, lenB).coerceAtLeast(1)
    // Partial live reads (e.g., hand/glare hiding one corner) keep high containment when
    // the shorter capture is still substantial (>= 45% of the longer side and >= 10 chars).
    val containment = if (minLen >= 10 && minLen.toFloat() / maxLen >= 0.45f) {
        (shared.toFloat() / small.size) * 0.90f
    } else 0f
    return max(dice, containment)
}

private fun withinOneEdit(a: String, b: String): Boolean {
    if (abs(a.length - b.length) > 1) return false
    var i = 0
    var j = 0
    var edits = 0
    while (i < a.length && j < b.length) {
        if (a[i] == b[j]) {
            i++
            j++
        } else {
            if (++edits > 1) return false
            when {
                a.length > b.length -> i++
                b.length > a.length -> j++
                else -> {
                    i++
                    j++
                }
            }
        }
    }
    if (i < a.length || j < b.length) edits++
    return edits <= 1
}

internal fun aspectsCompatible(a: Float?, b: Float?): Boolean {
    if (a == null || b == null || a <= 0.1f || b <= 0.1f) return true
    val normA = max(a, 1f / a)
    val normB = max(b, 1f / b)
    return max(normA, normB) / min(normA, normB) <= 1.48f
}

// A disagreement in specific identifiers outweighs a common logo or company footer.
internal class PrintedText(raw: String) {
    private val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    private val normalized = nfkc.lowercase(Locale.ROOT)
    internal val content = normalized.filter(Char::isLetterOrDigit).take(2000)
    private val grams = buildScriptGrams(content)
    private val distinctive = stripBackBoilerplate(normalized).filter(Char::isLetterOrDigit).take(2000)
    private val distinctiveGrams = buildScriptGrams(distinctive)
    internal val infoWeight = distinctive.length + distinctive.count(::isCjkCodePoint)
    private val contacts by lazy { contactDraft(nfkc) }
    private val parsedOptions by lazy { ContactOptions(nfkc, "") }
    internal val emails: Set<String> by lazy {
        contacts.fields.filter { '@' in it }.map { it.lowercase(Locale.ROOT) }.toSet()
    }
    internal val phones: Set<String> by lazy {
        contacts.fields.filter { it.none(Char::isLetter) }
            .map { it.filter(Char::isDigit).takeLast(8) }
            .filter { it.length >= 7 }
            .toSet()
    }
    internal val detectedNames: List<String> by lazy {
        (listOf(contacts.name) + parsedOptions.detectedNames)
            .map(::normalize)
            .filter { it.length >= 2 }
            .distinct()
    }
    internal val detectedRoles: List<String> by lazy {
        parsedOptions.roles
            .map(::normalize)
            .filter { it.length >= 2 }
            .distinct()
    }
    private val distinctiveLines: List<Pair<String, Set<String>>> by lazy {
        nfkc.lineSequence()
            .map { stripBackBoilerplate(it.lowercase(Locale.ROOT)).filter(Char::isLetterOrDigit) }
            .filter { it.length >= 2 }
            .distinct()
            .map { line -> line to buildScriptGrams(line) }
            .toList()
    }

    internal val canDriveTextMatch: Boolean
        get() = infoWeight >= 12 || (content.length >= 6 && (emails.isNotEmpty() || phones.isNotEmpty()))

    private fun identifierMatchesSide(id: String, otherIds: Collection<String>, otherContent: String): Boolean {
        if (id in otherIds) return true
        if (id.length >= 2 && id in otherContent) return true
        return otherIds.any { o ->
            (o.length >= 2 && (o in id || id in o)) ||
                (min(id.length, o.length) >= 5 && withinOneEdit(id, o))
        }
    }

    private fun namesContradict(
        other: PrintedText,
        sharedEmail: Boolean,
        extraOtherNames: Collection<String> = emptyList()
    ): Boolean {
        if (sharedEmail) return false
        val namesA = detectedNames
        val namesB = (other.detectedNames + extraOtherNames.map(::normalize).filter { it.length >= 2 }).distinct()
        if (namesA.isEmpty() || namesB.isEmpty()) return false
        val anyMatch = namesA.any { a -> identifierMatchesSide(a, namesB, other.content) } ||
            namesB.any { b -> identifierMatchesSide(b, namesA, content) }
        return !anyMatch
    }

    private fun rolesContradict(
        other: PrintedText,
        sharedEmail: Boolean,
        extraOtherRoles: Collection<String> = emptyList()
    ): Boolean {
        if (sharedEmail) return false
        val rolesA = detectedRoles
        val rolesB = (other.detectedRoles + extraOtherRoles.map(::normalize).filter { it.length >= 2 }).distinct()
        if (rolesA.isEmpty() || rolesB.isEmpty()) return false
        val anyMatch = rolesA.any { a -> identifierMatchesSide(a, rolesB, other.content) } ||
            rolesB.any { b -> identifierMatchesSide(b, rolesA, content) }
        return !anyMatch
    }

    // Detects mutually exclusive personal lines (e.g. two colleagues at the same company who share
    // the same logo, address, website & switchboard phone, yet differ in name/title/direct lines).
    // One-sided partial reads (glare/shadow/clipped top line) have 0 unshared lines on the shorter side and pass cleanly.
    private fun hasMutuallyExclusiveLines(other: PrintedText): Boolean {
        fun unsharedWeight(lines: List<Pair<String, Set<String>>>, targetContent: String, targetGrams: Set<String>): Int {
            var weight = 0
            for ((line, lGrams) in lines) {
                if (line in targetContent) continue
                val overlap = if (lGrams.isNotEmpty()) {
                    var hit = 0
                    for (g in lGrams) if (g in targetGrams) hit++
                    hit.toFloat() / lGrams.size
                } else 0f
                if (overlap < 0.35f) {
                    weight += line.length + line.count(::isCjkCodePoint)
                }
            }
            return weight
        }
        val uniqA = unsharedWeight(distinctiveLines, other.content, other.grams)
        val uniqB = unsharedWeight(other.distinctiveLines, content, grams)
        return uniqA >= 4 && uniqB >= 4
    }

    // Fast in-memory check used to recall text-rich card backs without decoding JPEGs first.
    // Runs cheap n-gram similarity FIRST so heavy ContactOptions / line parsing only fires on ~1-2 real candidates.
    internal fun quickTextSimilarity(
        other: PrintedText,
        extraOtherNames: Collection<String> = emptyList(),
        extraOtherRoles: Collection<String> = emptyList()
    ): Float? {
        if (content.length < 6 || other.content.length < 6) return null
        val minInfo = min(infoWeight, other.infoWeight)
        if (minInfo < 12) return null
        val sim = ngramSimilarity(grams, other.grams, content.length, other.content.length)
        if (sim < 0.58f) return null
        val distSim = ngramSimilarity(distinctiveGrams, other.distinctiveGrams, distinctive.length, other.distinctive.length)
        fun disagree(a: Set<String>, b: Set<String>) =
            a.any { it !in b } && b.any { it !in a }
        if (disagree(emails, other.emails) || disagree(phones, other.phones)) return null
        val sharedEmail = emails.any { it in other.emails }
        val sharedPhone = phones.any { it in other.phones }
        val candidateScore = when {
            (sharedEmail || sharedPhone) && sim >= 0.58f -> max(sim, distSim) + 0.15f
            distSim >= 0.72f && sim >= 0.66f -> distSim
            else -> return null
        }
        if (namesContradict(other, sharedEmail, extraOtherNames)) return null
        if (rolesContradict(other, sharedEmail, extraOtherRoles)) return null
        if (!sharedEmail && hasMutuallyExclusiveLines(other)) return null
        return candidateScore
    }

    // Return no score for a contradiction. Very little text requires stronger visual evidence.
    // Sparse/light card backs with substantial distinctive text can also match when visual alignment is weak.
    fun score(
        other: PrintedText,
        visual: Float,
        colorDistance: Int = 0,
        strictVisual: Boolean = true,
        aspectCompatible: Boolean = true,
        extraOtherNames: Collection<String> = emptyList(),
        extraOtherRoles: Collection<String> = emptyList()
    ): Float? {
        fun disagree(a: Set<String>, b: Set<String>) =
            a.any { it !in b } && b.any { it !in a }
        if (disagree(emails, other.emails) || disagree(phones, other.phones)) return null
        val sharedEmail = emails.any { it in other.emails }
        val sharedPhone = phones.any { it in other.phones }
        if (namesContradict(other, sharedEmail, extraOtherNames)) return null
        if (rolesContradict(other, sharedEmail, extraOtherRoles)) return null

        if (content.length < 6 || other.content.length < 6) {
            if (content.length >= 3 && other.content.length >= 3 &&
                content !in other.content && other.content !in content) return null
            // Never let blank/timed-out live OCR match a text-heavy stored card (e.g. corporate business card)
            // purely on visual layout/logo similarity.
            if (max(infoWeight, other.infoWeight) >= 12) return null
            return visual.takeIf { strictVisual && it >= .86f }
        }

        // Boilerplate-only text (e.g. blank "POST CARD / STAMP / 明信片" backs) provides zero
        // identity corroboration; demand strong visual evidence so blank template backs don't false-match.
        if (infoWeight < 6 && other.infoWeight < 6) {
            return visual.takeIf { strictVisual && it >= .88f }
        }

        // Two colleagues at the same company share logo/company/address/switchboard yet have mutually exclusive
        // personal lines (name, job title, mobile, email); reject unless a personal email confirms identity.
        if (!sharedEmail && hasMutuallyExclusiveLines(other)) return null

        val similarity = ngramSimilarity(grams, other.grams, content.length, other.content.length)
        val distSim = ngramSimilarity(distinctiveGrams, other.distinctiveGrams, distinctive.length, other.distinctive.length)
        val minInfo = min(infoWeight, other.infoWeight)

        // Regime 1: Strong visual agreement corroborated by high text similarity.
        if (strictVisual && visual >= .76f && similarity >= .68f && distSim >= .65f) {
            return .72f * visual + .28f * similarity
        }
        if (strictVisual && visual >= .72f && (sharedEmail || sharedPhone) && similarity >= .58f) {
            return .70f * visual + .30f * similarity
        }
        // Regime 2: Moderate visual agreement (e.g., slight shift/filter difference on card back)
        // backed by strong distinctive text.
        if (visual >= .52f && similarity >= .74f && distSim >= .72f && minInfo >= 12 &&
            colorDistance <= 36 && aspectCompatible
        ) {
            return .40f * visual + .60f * distSim
        }
        // Regime 3: Text-primary match for pale/thin-text/filtered card backs where 48x48 pattern is sparse.
        if (!aspectCompatible) return null
        if ((sharedEmail || sharedPhone) && similarity >= .62f && minInfo >= 12 && colorDistance <= 65) {
            return (.72f + .20f * similarity + .08f * visual).coerceAtMost(.97f)
        }
        if (minInfo >= 16 && distSim >= .80f && similarity >= .74f && colorDistance <= 42) {
            return (.64f + .28f * distSim + .08f * visual).coerceAtMost(.96f)
        }
        return null
    }
}

// Rank front & back candidates using OCR text + visual corroboration, collapsing same-card
// hits to their strongest side before rejecting genuinely ambiguous cross-card ties.
internal fun selectBestLibraryMatch(
    liveRaw: String,
    candidates: List<MatchCandidate>,
    textCache: ((Side) -> PrintedText)? = null
): LibraryMatch? {
    if (candidates.isEmpty()) return null
    val live = PrintedText(liveRaw)
    val bestByCard = LinkedHashMap<Long, Pair<MatchCandidate, Float>>()
    for (candidate in candidates) {
        val stored = textCache?.invoke(candidate.side)
            ?: PrintedText(candidate.side.raw.ifBlank { candidate.side.text })
        // On double-sided corporate business cards, a logo-only / branding-only front (no person name, email,
        // or phone on the front) is shared by every colleague at the company — don't pop up false duplicates on it.
        if (candidate.card.cardType == CardType.BUSINESS &&
            !candidate.isBack &&
            candidate.card.back != null &&
            stored.emails.isEmpty() &&
            stored.phones.isEmpty() &&
            stored.detectedNames.isEmpty()
        ) {
            continue
        }
        // Pass saved card names/roles only when evaluating a side that actually carries text so
        // pure-artwork postcard fronts never reject a match due to back-side contact metadata.
        val useCardIdentity = stored.infoWeight >= 10
        val score = live.score(
            other = stored,
            visual = candidate.visual,
            colorDistance = candidate.colorDistance,
            strictVisual = candidate.strictVisual,
            aspectCompatible = candidate.aspectCompatible,
            extraOtherNames = if (useCardIdentity) candidate.card.allNames else emptyList(),
            extraOtherRoles = if (useCardIdentity) candidate.card.allRoles else emptyList()
        ) ?: continue
        val prior = bestByCard[candidate.card.id]
        if (prior == null || score > prior.second) {
            bestByCard[candidate.card.id] = candidate to score
        }
    }
    val ranked = bestByCard.values.sortedByDescending { it.second }
    val best = ranked.firstOrNull() ?: return null
    if (ranked.size > 1 && best.second - ranked[1].second < .05f) return null
    return LibraryMatch(best.first.card, best.first.isBack)
}

// Fast in-memory duplicate check against cards currently staged in the bottom scanner tray.
internal fun findBestTrayMatch(
    query: Signature,
    liveRaw: String,
    trayItems: List<TrayProbe>,
    queryAspect: Float? = null,
    excludeId: Long? = null
): Long? {
    if (trayItems.isEmpty()) return null
    val live = PrintedText(liveRaw)
    val detail = query.pattern
    val scored = ArrayList<Pair<Long, Float>>(trayItems.size)
    for (item in trayItems) {
        if (item.id == excludeId) continue
        val colorDist = item.signature.distance(query)
        val aspectOk = aspectsCompatible(queryAspect, item.aspect)
        val otherPat = item.signature.pattern
        val strictOk = detail != null && otherPat != null && detail.usable && otherPat.usable
        val visual = if (detail != null && otherPat != null) {
            detail.agreement(otherPat, tracking = false, allowWideShift = true, requireStrictUsable = strictOk)
        } else 0f
        if (colorDist > 26 && !live.canDriveTextMatch) continue
        val stored = PrintedText(item.text)
        val score = live.score(
            other = stored,
            visual = visual,
            colorDistance = colorDist,
            strictVisual = strictOk,
            aspectCompatible = aspectOk
        ) ?: continue
        scored += item.id to score
    }
    if (scored.isEmpty()) return null
    scored.sortByDescending { it.second }
    val best = scored.first()
    if (scored.size > 1 && best.second - scored[1].second < .05f) return null
    return best.first
}

internal class LibraryMatcher(private val shelf: Shelf) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val warmDispatcher = Dispatchers.IO.limitedParallelism(1)
    // Cache both front and back patterns, fallback signatures, and parsed PrintedText objects.
    // Replacing or rotating a side assigns a fresh UUID filename, invalidating stale entries.
    private val patterns = LinkedHashMap<String, CardPattern>(512, .75f, true)
    private val signatures = LinkedHashMap<String, Signature>(512, .75f, true)
    private val texts = LinkedHashMap<Pair<String, String>, PrintedText>(512, .75f, true)

    private fun decodeForSignature(side: Side): Bitmap? {
        val thumb = shelf.file(side, true)
        if (thumb.isFile) {
            BitmapFactory.decodeFile(thumb.path)?.let { return it }
        }
        val full = shelf.file(side, false)
        if (!full.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(full.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / (sample * 2) >= 480) sample *= 2
        return BitmapFactory.decodeFile(full.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    @Synchronized
    private fun cachedPattern(side: Side): CardPattern? = patterns[side.file]

    @Synchronized
    private fun loadSignature(side: Side): Signature? {
        signatures[side.file]?.let { return it }
        val bitmap = decodeForSignature(side) ?: return null
        val sig = try { Vision.savedSignature(bitmap) } finally { bitmap.recycle() }
        signatures[side.file] = sig
        if (signatures.size > 512) signatures.remove(signatures.keys.first())
        sig.pattern?.let { pat ->
            patterns[side.file] = pat
            if (patterns.size > 512) patterns.remove(patterns.keys.first())
        }
        return sig
    }

    @Synchronized
    private fun pattern(side: Side): CardPattern? {
        patterns[side.file]?.let { return it }
        return loadSignature(side)?.pattern
    }

    @Synchronized
    private fun printedText(side: Side): PrintedText {
        val raw = side.raw.ifBlank { side.text }
        val key = side.file to raw
        texts[key]?.let { return it }
        val parsed = PrintedText(raw)
        texts[key] = parsed
        if (texts.size > 512) texts.remove(texts.keys.first())
        return parsed
    }

    // Pre-warm front & back patterns and parsed text cache gently on a single low-contention
    // background thread so live camera preview and DocAligner stay 100% smooth on large libraries.
    suspend fun warmUp(cards: List<Card>, limit: Int = 80) = withContext(warmDispatcher) {
        if (!Vision.loaded || cards.isEmpty()) return@withContext
        for (card in cards.take(limit)) {
            if (card.front.raw.isNotBlank() || card.front.text.isNotBlank()) {
                printedText(card.front)
            }
            if (cachedPattern(card.front) == null) {
                pattern(card.front)
                delay(18)
            }
            val back = card.back
            if (back != null) {
                if (back.raw.isNotBlank() || back.text.isNotBlank()) {
                    printedText(back)
                }
                if (cachedPattern(back) == null) {
                    pattern(back)
                    delay(18)
                }
            }
            yield()
        }
    }

    suspend fun find(
        query: Signature,
        cards: List<Card>,
        queryAspect: Float? = null,
        maxDiskReadsPerPool: Int = 40,
        readText: suspend () -> String
    ): LibraryMatch? {
        if (cards.isEmpty()) return null
        val detail = query.pattern
        val visualEligible = detail != null && detail.usable
        val anyStoredText = cards.any {
            it.front.raw.isNotBlank() || it.front.text.isNotBlank() ||
                it.back?.raw?.isNotBlank() == true || it.back?.text?.isNotBlank() == true
        }
        if (!visualEligible && !anyStoredText) return null

        var cachedRaw: String? = null
        suspend fun readRawOnce(): String {
            cachedRaw?.let { return it }
            return readText().also { cachedRaw = it }
        }

        // Stage 1 (pure memory, <2ms): Recall text-rich fronts & backs across the ENTIRE library
        // so pale/thin-text/filtered backs and libraries with >20 white cards are never dropped.
        val textHits = LinkedHashMap<Pair<Long, Boolean>, Triple<Card, Side, Float>>()
        if (anyStoredText) {
            val raw = readRawOnce()
            if (raw.isNotBlank()) {
                val live = PrintedText(raw)
                if (live.canDriveTextMatch) {
                    val scored = withContext(Dispatchers.Default) {
                        val list = ArrayList<Triple<Card, Boolean, Float>>()
                        for (card in cards) {
                            val frontSide = card.front
                            if (frontSide.raw.isNotBlank() || frontSide.text.isNotBlank()) {
                                val parsedFront = printedText(frontSide)
                                val useId = parsedFront.infoWeight >= 10
                                live.quickTextSimilarity(
                                    parsedFront,
                                    extraOtherNames = if (useId) card.allNames else emptyList(),
                                    extraOtherRoles = if (useId) card.allRoles else emptyList()
                                )?.let { sim ->
                                    list += Triple(card, false, sim)
                                }
                            }
                            val backSide = card.back
                            if (backSide != null && (backSide.raw.isNotBlank() || backSide.text.isNotBlank())) {
                                val parsedBack = printedText(backSide)
                                val useId = parsedBack.infoWeight >= 10
                                live.quickTextSimilarity(
                                    parsedBack,
                                    extraOtherNames = if (useId) card.allNames else emptyList(),
                                    extraOtherRoles = if (useId) card.allRoles else emptyList()
                                )?.let { sim ->
                                    list += Triple(card, true, sim)
                                }
                            }
                        }
                        list.sortByDescending { it.third }
                        list.take(12)
                    }
                    for ((card, isBack, sim) in scored) {
                        val side = if (isBack) card.back ?: continue else card.front
                        textHits[card.id to isBack] = Triple(card, side, sim)
                    }
                }
            }
        }

        // Stage 2: Visual candidate retrieval across both fronts & backs without starving white backs.
        val candidates = withContext(Dispatchers.IO) {
            val merged = LinkedHashMap<Pair<Long, Boolean>, MatchCandidate>()

            // Attach visual + color + aspect evidence to every text-recalled candidate first.
            for ((key, triple) in textHits) {
                val (card, side, _) = triple
                val isBack = key.second
                val storedSig = if (isBack) card.backSignature ?: loadSignature(side) else card.signature
                val colorDist = storedSig?.distance(query) ?: 0
                val saved = if (detail != null && detail.hasDetail) pattern(side) else null
                val strictOk = detail != null && saved != null && detail.usable && saved.usable
                val visual = if (detail != null && saved != null) {
                    detail.agreement(saved, tracking = false, allowWideShift = true, requireStrictUsable = strictOk)
                } else 0f
                merged[key] = MatchCandidate(
                    card = card,
                    isBack = isBack,
                    side = side,
                    visual = visual,
                    colorDistance = colorDist,
                    strictVisual = strictOk,
                    aspectCompatible = aspectsCompatible(queryAspect, side.aspect)
                )
            }

            if (detail != null && detail.usable) {
                data class RoughFace(
                    val card: Card,
                    val isBack: Boolean,
                    val side: Side,
                    val dist: Int,
                    val cached: Boolean
                )

                val roughFronts = ArrayList<RoughFace>(cards.size)
                val roughBacks = ArrayList<RoughFace>(cards.size)
                for (card in cards) {
                    val frontDist = card.signature.distance(query)
                    if (frontDist <= 26) {
                        roughFronts += RoughFace(card, false, card.front, frontDist, cachedPattern(card.front) != null)
                    }
                    val backSide = card.back
                    if (backSide != null) {
                        val backSig = card.backSignature ?: loadSignature(backSide)
                        if (backSig != null) {
                            val backDist = backSig.distance(query)
                            if (backDist <= 26) {
                                roughBacks += RoughFace(card, true, backSide, backDist, cachedPattern(backSide) != null)
                            }
                        }
                    }
                }

                fun evaluatePool(pool: MutableList<RoughFace>) {
                    pool.sortBy { it.dist }
                    // Check ALL already-cached patterns (fast in-memory dot products, zero disk IO),
                    // plus up to 40 uncached disk reads per face pool so large white-back libraries aren't starved.
                    var diskReads = 0
                    for (entry in pool) {
                        val key = entry.card.id to entry.isBack
                        if (key in merged) continue
                        val saved = if (entry.cached) {
                            cachedPattern(entry.side)
                        } else {
                            if (diskReads >= maxDiskReadsPerPool) continue
                            diskReads++
                            pattern(entry.side)
                        } ?: continue
                        if (!saved.usable) continue
                        val visual = detail.agreement(saved, tracking = false, allowWideShift = true, requireStrictUsable = true)
                        if (visual >= .64f) {
                            merged[key] = MatchCandidate(
                                card = entry.card,
                                isBack = entry.isBack,
                                side = entry.side,
                                visual = visual,
                                colorDistance = entry.dist,
                                strictVisual = true,
                                aspectCompatible = aspectsCompatible(queryAspect, entry.side.aspect)
                            )
                        }
                    }
                }

                evaluatePool(roughFronts)
                evaluatePool(roughBacks)
            }

            merged.values.toList()
        }

        if (candidates.isEmpty()) return null
        val raw = readRawOnce()
        return withContext(Dispatchers.Default) {
            selectBestLibraryMatch(raw, candidates, ::printedText)
        }
    }
}
