package app.postsnap

import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

// A disagreement in specific identifiers outweighs a common logo or company footer.
internal class PrintedText(raw: String) {
    private val normalized = Normalizer.normalize(raw,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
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
        if (disagree(emails,other.emails) || disagree(phones,other.phones)) return null
        if (contacts.name.isNotBlank() && other.contacts.name.isNotBlank() &&
            normalize(contacts.name) != normalize(other.contacts.name)) return null
        if (content.length < 6 || other.content.length < 6) {
            if (content.length >= 3 && other.content.length >= 3 &&
                content !in other.content && other.content !in content) return null
            return visual.takeIf { it >= .84f }
        }
        val shared = grams.count { it in other.grams }
        val similarity = 2f*shared/(grams.size+other.grams.size)
        if (similarity < .60f || visual < .68f) return null
        return .75f*visual + .25f*similarity
    }
}

internal class LibraryMatcher(private val shelf: Shelf) {
    // Use the existing thumbnail rather than changing saved signatures. A swap changes the file key.
    private val patterns = LinkedHashMap<String,CardPattern>(64,.75f,true)

    @Synchronized
    private fun pattern(side: Side): CardPattern? {
        patterns[side.file]?.let { return it }
        val bitmap = BitmapFactory.decodeFile(shelf.file(side,true).path) ?: return null
        val pattern = try { Vision.savedSignature(bitmap).pattern } finally { bitmap.recycle() }
        if (pattern != null) {
            patterns[side.file] = pattern
            if (patterns.size > 64) patterns.remove(patterns.keys.first())
        }
        return pattern
    }

    suspend fun find(query: Signature, cards: List<Card>, readText: suspend () -> String): Card? {
        val detail = query.pattern?.takeIf { it.usable } ?: return null
        if (cards.isEmpty()) return null
        // A close average colour is only a way to limit thumbnail reads.
        val candidates = withContext(Dispatchers.IO) {
            cards.asSequence().map { it to it.signature.distance(query) }
                .filter { it.second <= 21 }.sortedBy { it.second }.take(12)
                .mapNotNull { (card,_) ->
                    val saved = pattern(card.front)?.takeIf { it.usable } ?: return@mapNotNull null
                    val visual = detail.agreement(saved)
                    if (visual >= .68f) card to visual else null
                }.toList()
        }
        if (candidates.isEmpty()) return null
        val raw = readText()
        return withContext(Dispatchers.Default) {
            val live = PrintedText(raw)
            val scores = candidates.mapNotNull { (card,visual) ->
                val stored = PrintedText(card.front.raw.ifBlank { card.front.text })
                live.score(stored,visual)?.let { card to it }
            }.sortedByDescending { it.second }
            val best = scores.firstOrNull() ?: return@withContext null
            if (scores.size > 1 && best.second-scores[1].second < .05f) null else best.first
        }
    }
}
