package app.postsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

internal data class LibraryMatch(val card: Card, val isBack: Boolean = false) {
    val side: Side get() = if (isBack) card.back ?: card.front else card.front
}

internal data class MatchCandidate(
    val card: Card,
    val isBack: Boolean,
    val side: Side,
    val visual: Float
)

// A disagreement in specific identifiers outweighs a common logo or company footer.
internal class PrintedText(raw: String) {
    private val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private val content = normalized.filter(Char::isLetterOrDigit).take(2000)
    private val grams = content.windowed(3).toSet()
    private val contacts = contactDraft(normalized)
    private val emails = contacts.fields.filter { '@' in it }.toSet()
    private val phones = contacts.fields.filter { it.none(Char::isLetter) }
        .map { it.filter(Char::isDigit).takeLast(8) }.toSet()

    // Return no score for a contradiction. Very little text requires stronger visual evidence.
    fun score(other: PrintedText, visual: Float): Float? {
        fun disagree(a: Set<String>, b: Set<String>) =
            a.any { it !in b } && b.any { it !in a }
        if (disagree(emails, other.emails) || disagree(phones, other.phones)) return null
        if (contacts.name.isNotBlank() && other.contacts.name.isNotBlank() &&
            normalize(contacts.name) != normalize(other.contacts.name)) return null
        if (content.length < 6 || other.content.length < 6) {
            if (content.length >= 3 && other.content.length >= 3 &&
                content !in other.content && other.content !in content) return null
            return visual.takeIf { it >= .84f }
        }
        val shared = grams.count { it in other.grams }
        val similarity = 2f * shared / (grams.size + other.grams.size)
        if (similarity < .60f || visual < .68f) return null
        return .75f * visual + .25f * similarity
    }
}

// Rank front & back visual candidates using OCR text corroboration, collapsing same-card
// hits to their strongest side before rejecting genuinely ambiguous cross-card ties.
internal fun selectBestLibraryMatch(
    liveRaw: String,
    candidates: List<MatchCandidate>
): LibraryMatch? {
    if (candidates.isEmpty()) return null
    val live = PrintedText(liveRaw)
    val bestByCard = LinkedHashMap<Long, Pair<MatchCandidate, Float>>()
    for (candidate in candidates) {
        val stored = PrintedText(candidate.side.raw.ifBlank { candidate.side.text })
        val score = live.score(stored, candidate.visual) ?: continue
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

internal class LibraryMatcher(private val shelf: Shelf) {
    // Cache both front and back patterns (and fallback signatures for pre-v2 backs).
    // Replacing or rotating a side assigns a fresh UUID filename, invalidating stale entries.
    private val patterns = LinkedHashMap<String, CardPattern>(128, .75f, true)
    private val signatures = LinkedHashMap<String, Signature>(128, .75f, true)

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
    private fun loadSignature(side: Side): Signature? {
        signatures[side.file]?.let { return it }
        val bitmap = decodeForSignature(side) ?: return null
        val sig = try { Vision.savedSignature(bitmap) } finally { bitmap.recycle() }
        signatures[side.file] = sig
        if (signatures.size > 128) signatures.remove(signatures.keys.first())
        sig.pattern?.let { pat ->
            patterns[side.file] = pat
            if (patterns.size > 128) patterns.remove(patterns.keys.first())
        }
        return sig
    }

    @Synchronized
    private fun pattern(side: Side): CardPattern? {
        patterns[side.file]?.let { return it }
        return loadSignature(side)?.pattern
    }

    suspend fun find(query: Signature, cards: List<Card>, readText: suspend () -> String): LibraryMatch? {
        val detail = query.pattern?.takeIf { it.usable } ?: return null
        if (cards.isEmpty()) return null
        // A close average colour across either saved face limits thumbnail/sampled reads.
        val candidates = withContext(Dispatchers.IO) {
            val rough = ArrayList<Triple<Card, Boolean, Int>>(cards.size * 2)
            for (card in cards) {
                val frontDist = card.signature.distance(query)
                if (frontDist <= 21) rough += Triple(card, false, frontDist)
                val backSide = card.back
                if (backSide != null) {
                    val backSig = card.backSignature ?: loadSignature(backSide)
                    if (backSig != null) {
                        val backDist = backSig.distance(query)
                        if (backDist <= 21) rough += Triple(card, true, backDist)
                    }
                }
            }
            rough.sortBy { it.third }
            rough.asSequence().take(20).mapNotNull { (card, isBack, _) ->
                val side = if (isBack) card.back ?: return@mapNotNull null else card.front
                val saved = pattern(side)?.takeIf { it.usable } ?: return@mapNotNull null
                val visual = detail.agreement(saved)
                if (visual >= .68f) MatchCandidate(card, isBack, side, visual) else null
            }.toList()
        }
        if (candidates.isEmpty()) return null
        val raw = readText()
        return withContext(Dispatchers.Default) {
            selectBestLibraryMatch(raw, candidates)
        }
    }
}
