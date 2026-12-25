package app.postsnap

import java.text.Normalizer
import java.util.Locale
import kotlin.math.*

data class Side(
    val file: String,
    val raw: String = "",
    val correction: String? = null,
    val state: String = "pending",
    val aspect: Float = 1.5f
) {
    val text get() = correction ?: raw
}

data class Retake(val cardId: Long, val back: Boolean, val file: String) {
    val label get() = if (back) "back" else "front"
}

enum class CardType(
    val key: String,
    val label: String,
    val pluralLabel: String
) {
    POSTCARD("postcard", "Postcard", "Postcards"),
    BUSINESS("business", "Business", "Business Cards"),
    TICKET("ticket", "Ticket", "Tickets"),
    MEMBERSHIP("membership", "Membership", "Memberships"),
    COLLECTIBLE("collectible", "Collectible", "Collectibles"),
    OTHER("other", "Card", "Cards");

    companion object {
        fun fromKey(raw: String?): CardType =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: POSTCARD
    }
}

data class CardField(
    val key: String,
    val value: String,
    val label: String = ""
) {
    val displayLabel: String get() = label.trim().ifBlank { cardFieldLabel(key) }
    val dedupKey: String get() = "${key.trim().lowercase(Locale.ROOT)}|${value.trim().lowercase(Locale.ROOT)}"
}

data class CardBarcode(
    val format: String,
    val value: String,
    val back: Boolean = false
) {
    val normalizedFormat: String get() = normalizeBarcodeFormat(format)
    val displayFormat: String get() = formatBarcodeDisplayName(format)
    val dedupKey: String get() = "$normalizedFormat|${value.trim()}"
}

data class Card(
    val id: Long,
    val created: Long,
    val front: Side,
    val back: Side?,
    val signature: Signature,
    val title: String = "",
    val name: String = "",
    val methods: List<ContactMethod> = emptyList(),
    val tags: List<String> = emptyList(),
    val company: String = "",
    val notes: String = "",
    val isNew: Boolean = false,
    val role: String = "",
    val department: String = "",
    val backSignature: Signature? = null,
    val cardType: CardType = CardType.POSTCARD,
    val fields: List<CardField> = emptyList(),
    val barcodes: List<CardBarcode> = emptyList()
) {
    val allNames: List<String>
        get() = (listOf(name) + fields.filter { it.key.equals("name", ignoreCase = true) }.map { it.value })
            .map(String::trim).filter(String::isNotEmpty).distinctBy(::normalize)
    val allRoles: List<String>
        get() = (listOf(role) + fields.filter { it.key.equals("role", ignoreCase = true) }.map { it.value })
            .map(String::trim).filter(String::isNotEmpty).distinctBy(::normalize)
    val allDepartments: List<String>
        get() = (listOf(department) + fields.filter { it.key.equals("department", ignoreCase = true) }.map { it.value })
            .map(String::trim).filter(String::isNotEmpty).distinctBy(::normalize)
    val allCompanies: List<String>
        get() = (listOf(company) + fields.filter { it.key.equals("company", ignoreCase = true) }.map { it.value })
            .map(String::trim).filter(String::isNotEmpty).distinctBy(::normalize)
    val contact get() = methods.joinToString("\n") { it.value }
    val autoLabel get() = front.text.lineSequence().firstOrNull { it.isNotBlank() }?.take(54) ?: "${cardType.label} #$id"
    val displayTitle get() = title.trim()
        .ifBlank { allNames.firstOrNull().orEmpty() }
        .ifBlank { allCompanies.firstOrNull().orEmpty() }
    val label get() = displayTitle.ifBlank { "${cardType.label} #$id" }
    val searchable by lazy {
        normalize(listOf(
            label, cardType.label, cardType.pluralLabel, title, name, role, department, company,
            methods.joinToString("\n") { "${it.platform} ${it.value}" },
            fields.joinToString("\n") { "${it.displayLabel} ${it.value}" },
            barcodes.joinToString("\n") { "${it.displayFormat} ${it.value}" },
            notes, front.text, back?.text.orEmpty(), tags.joinToString(" ")
        ).joinToString("\n"))
    }
    fun matches(
        query: String,
        filters: Collection<String>,
        fieldFilters: Collection<CardFilter> = emptyList(),
        typeFilter: CardType? = null
    ): Boolean {
        if (typeFilter != null && cardType != typeFilter) return false
        if (!tags.containsAll(filters)) return false
        if (!substringMatchesNormalized(searchable, query)) return false
        if (fieldFilters.isEmpty()) return true
        return fieldFilters.groupBy { it.field }.all { (_, group) ->
            group.any { it.matches(this) }
        }
    }
}

internal fun substringMatchesNormalized(normTarget: String, pattern: String): Boolean {
    val cleanPattern = pattern.trim()
    if (cleanPattern.isEmpty()) return true
    if (normTarget.isEmpty()) return false
    val fullNeedle = normalize(cleanPattern)
    if (fullNeedle.isEmpty()) return true
    if (fullNeedle in normTarget) return true
    val parts = cleanPattern.split(Regex("\\s+")).map(::normalize).filter(String::isNotEmpty)
    return parts.size > 1 && parts.all { it in normTarget }
}

internal fun substringMatches(target: String, pattern: String): Boolean =
    substringMatchesNormalized(normalize(target), pattern)

enum class FilterField(val label: String, val shortLabel: String, val placeholder: String) {
    TYPE("Card type", "Type", "Postcard, Business, Ticket…"),
    COMPANY("Company", "Org", "Contains keyword, e.g. Studio"),
    DEPARTMENT("Department", "Dept", "Contains keyword, e.g. Design"),
    ROLE("Job title", "Role", "Contains keyword, e.g. Manager"),
    NAME("Name", "Name", "Contains keyword, e.g. Alice"),
    PLATFORM("Contact", "Contact", "Platform, phone, email, or handle"),
    ADDRESS("Address", "Addr", "Contains city, street, or area"),
    TITLE("Title", "Title", "Contains title keyword"),
    DETAIL("Card details", "Detail", "Date, venue, card no., series…"),
    NOTES("Notes", "Notes", "Contains notes keyword");
}

data class CardFilter(
    val field: FilterField,
    val value: String
) {
    val cleanValue: String get() = value.trim()
    val key: String get() = "${this.field.name}|${normalize(cleanValue)}"
    val chipLabel: String get() = "${this.field.shortLabel}: $cleanValue"

    fun matches(card: Card): Boolean {
        if (cleanValue.isEmpty()) return true
        return when (field) {
            FilterField.TYPE -> substringMatches(card.cardType.label, cleanValue) ||
                substringMatches(card.cardType.key, cleanValue) ||
                substringMatches(card.cardType.pluralLabel, cleanValue)
            FilterField.COMPANY -> card.allCompanies.any { substringMatches(it, cleanValue) }
            FilterField.DEPARTMENT -> card.allDepartments.any { substringMatches(it, cleanValue) }
            FilterField.ROLE -> card.allRoles.any { substringMatches(it, cleanValue) }
            FilterField.NAME -> card.allNames.any { substringMatches(it, cleanValue) }
            FilterField.PLATFORM -> card.methods.any { method ->
                method.type != ContactType.ADDRESS && (
                    substringMatches(method.platform, cleanValue) ||
                        substringMatches(method.value, cleanValue)
                )
            }
            FilterField.ADDRESS -> card.methods.any { method ->
                method.type == ContactType.ADDRESS && substringMatches(method.value, cleanValue)
            }
            FilterField.TITLE -> substringMatches(card.title, cleanValue)
            FilterField.DETAIL -> card.fields.any { f ->
                substringMatches(f.displayLabel, cleanValue) || substringMatches(f.value, cleanValue)
            } || card.barcodes.any { b ->
                substringMatches(b.displayFormat, cleanValue) || substringMatches(b.value, cleanValue)
            }
            FilterField.NOTES -> substringMatches(card.notes, cleanValue)
        }
    }

    fun encode(): String = "${field.name}|$cleanValue"

    companion object {
        fun decode(raw: String): CardFilter? {
            val idx = raw.indexOf('|')
            if (idx <= 0 || idx >= raw.lastIndex) return null
            val field = FilterField.entries.firstOrNull { it.name == raw.substring(0, idx) } ?: return null
            val value = raw.substring(idx + 1).trim()
            return if (value.isNotEmpty()) CardFilter(field, value) else null
        }
    }
}

internal data class FilterOption(val value: String, val count: Int)

internal fun filterOptionsFor(cards: List<Card>, field: FilterField): List<FilterOption> {
    val counts = LinkedHashMap<String, Pair<String, Int>>()
    for (card in cards) {
        val rawValues: List<String> = when (field) {
            FilterField.TYPE -> listOf(card.cardType.label)
            FilterField.COMPANY -> card.allCompanies
            FilterField.DEPARTMENT -> card.allDepartments
            FilterField.ROLE -> card.allRoles
            FilterField.NAME -> card.allNames
            FilterField.PLATFORM -> card.methods.filter { it.type != ContactType.ADDRESS }.map { it.platform }
            FilterField.ADDRESS -> card.methods.filter { it.type == ContactType.ADDRESS }.map { it.value }
            FilterField.TITLE -> listOf(card.title)
            FilterField.DETAIL -> card.fields.map { it.value }
            FilterField.NOTES -> listOf(card.notes)
        }
        val seenInCard = HashSet<String>()
        for (raw in rawValues) {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) continue
            val k = tagKey(cleaned)
            if (!seenInCard.add(k)) continue
            val prev = counts[k]
            counts[k] = if (prev == null) cleaned to 1 else prev.first to (prev.second + 1)
        }
    }
    return counts.values
        .map { FilterOption(it.first, it.second) }
        .sortedWith(compareByDescending<FilterOption> { it.count }.thenBy { tagKey(it.value) })
}

private val punctuation = Regex("""[\s()＋+\-‐‑]+""")
private fun canonical(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
fun normalize(s: String) = canonical(s).lowercase(Locale.ROOT).replace(punctuation, "")
fun tagKey(s: String) = canonical(s).trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
fun cleanTags(values: Collection<String>): List<String> = values
    .map { canonical(it).trim().replace(Regex("\\s+"), " ") }
    .filter(String::isNotEmpty).distinctBy(::tagKey)

data class PointF(val x: Float, val y: Float) {
    fun distance(p: PointF) = hypot(x - p.x, y - p.y)
}

// Clockwise from the top-left of the card, normalized to the shared camera viewport.
data class Quad(val points: List<PointF>) {
    val left = points.minOf { it.x }
    val top = points.minOf { it.y }
    val right = points.maxOf { it.x }
    val bottom = points.maxOf { it.y }
    val cx = (left + right) / 2
    val cy = (top + bottom) / 2
    val area: Float = polygonArea(points)

    fun contains(p: PointF) = points.indices.all { i ->
        val a = points[i]
        val b = points[(i + 1) % 4]
        (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x) >= 0
    }

    // Exact convex-polygon overlap ratio (intersection area / min polygon area) via
    // Sutherland-Hodgman clipping, with fast AABB early reject so tilted adjacent cards
    // do not falsely suppress each other.
    fun overlaps(other: Quad): Float {
        if (right <= other.left || other.right <= left || bottom <= other.top || other.bottom <= top) return 0f
        val minArea = min(area, other.area)
        if (minArea <= 1e-6f) {
            val boxA = (right - left) * (bottom - top)
            val boxB = (other.right - other.left) * (other.bottom - other.top)
            val shared = (min(right, other.right) - max(left, other.left)).coerceAtLeast(0f) *
                (min(bottom, other.bottom) - max(top, other.top)).coerceAtLeast(0f)
            return shared / min(boxA, boxB).coerceAtLeast(1e-5f)
        }
        val clipped = clipConvexPolygon(points, other.points)
        if (clipped.size < 3) return 0f
        return (polygonArea(clipped) / minArea).coerceIn(0f, 1f)
    }

    companion object {
        private fun polygonArea(pts: List<PointF>): Float {
            if (pts.size < 3) return 0f
            var sum = 0f
            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[(i + 1) % pts.size]
                sum += a.x * b.y - b.x * a.y
            }
            return abs(sum) * 0.5f
        }

        private fun clipConvexPolygon(subject: List<PointF>, clip: List<PointF>): List<PointF> {
            // Ensure clip polygon winding is clockwise (positive signed area in screen Y-down coords).
            var signed = 0f
            for (i in clip.indices) {
                val a = clip[i]
                val b = clip[(i + 1) % clip.size]
                signed += a.x * b.y - b.x * a.y
            }
            val clipPoly = if (signed >= 0f) clip else clip.asReversed()
            var output = subject
            for (i in clipPoly.indices) {
                if (output.isEmpty()) return emptyList()
                val e1 = clipPoly[i]
                val e2 = clipPoly[(i + 1) % clipPoly.size]
                val ex = e2.x - e1.x
                val ey = e2.y - e1.y
                fun inside(p: PointF) = ex * (p.y - e1.y) - ey * (p.x - e1.x) >= -1e-6f
                fun intersect(a: PointF, b: PointF): PointF {
                    val ax = b.x - a.x
                    val ay = b.y - a.y
                    val denom = ax * ey - ay * ex
                    if (abs(denom) < 1e-8f) return b
                    val t = ((e1.x - a.x) * ey - (e1.y - a.y) * ex) / denom
                    val tc = t.coerceIn(0f, 1f)
                    return PointF(a.x + ax * tc, a.y + ay * tc)
                }
                val next = ArrayList<PointF>(output.size + 2)
                var prev = output.last()
                var prevIn = inside(prev)
                for (cur in output) {
                    val curIn = inside(cur)
                    if (curIn) {
                        if (!prevIn) next += intersect(prev, cur)
                        next += cur
                    } else if (prevIn) {
                        next += intersect(prev, cur)
                    }
                    prev = cur
                    prevIn = curIn
                }
                output = next
            }
            return output
        }
    }
}

// 12x12 RGB samples. Compare all four orientations and discount global exposure changes.
class Signature(val bytes: ByteArray, val pattern: CardPattern? = null) {
    private val mean = bytes.sumOf { it.toInt() and 255 } / bytes.size
    // Adjacent frames tolerate motion blur. This test alone never identifies a library card.
    fun sameTrack(other: Signature, maxDistance: Int = 22): Boolean {
        if (distance(other) > maxDistance) return false
        val a = pattern ?: return true
        val b = other.pattern ?: return true
        if (a.usable && b.usable) return a.agreement(b, tracking = true) >= CardPattern.TRACK_MIN
        if (!a.usable && !b.usable) return true
        // Hysteresis across the CardPattern.usable boundary so white/pale business cards never
        // drop their track ID when frame contrast hovers right around the usable energy threshold.
        return a.hasDetail && b.hasDetail &&
            a.agreement(b, tracking = true, requireStrictUsable = false) >= CardPattern.TRACK_MIN
    }
    fun distance(other: Signature): Int {
        val shift = (mean - other.mean).coerceIn(-40, 40)
        var best = Int.MAX_VALUE
        for (indices in rotations) {
            var sum = 0
            for (i in indices.indices) {
                val a = bytes[i].toInt() and 255
                val b = other.bytes[indices[i]].toInt() and 255
                sum += abs(a - b - shift)
                if (sum >= best) break
            }
            best = min(best, sum)
        }
        return best / bytes.size
    }
    override fun equals(other: Any?): Boolean =
        this === other || (other is Signature && bytes.contentEquals(other.bytes))
    override fun hashCode(): Int = bytes.contentHashCode()
    companion object {
        const val SIZE = 12
        private val rotations = Array(4) { turns ->
            IntArray(SIZE * SIZE * 3) { i ->
                var x = i / 3 % SIZE
                var y = i / 3 / SIZE
                repeat(turns) {
                    val next = SIZE - 1 - y
                    y = x
                    x = next
                }
                (y * SIZE + x) * 3 + i % 3
            }
        }
    }
}

data class Detection(val quad: Quad, val signature: Signature)
data class Target(
    val id: Long,
    val detection: Detection,
    val hits: Int,
    val quad: Quad = detection.quad,
    val recovered: Int = 0,
    val stability: Float = 0f
) {
    val signature get() = detection.signature
}

class Tracker {
    private class CornerFilterState(
        val dVel: FloatArray = FloatArray(4),
        var stability: Float = 0f,
        var outlierHold: Int = 0
    )

    private var nextId = 1L
    private var previous = emptyList<Target>()
    private val states = HashMap<Long, CornerFilterState>()

    // A moving card translates its corners together. An edge snapping to
    // a neighbouring sheet usually moves only one or two of them.
    private fun deltas(before: Quad, after: Quad): List<PointF> {
        val shift = (0..3).minBy { offset ->
            before.points.indices.sumOf { i ->
                before.points[i].distance(after.points[(i + offset) % 4]).toDouble()
            }
        }
        return before.points.mapIndexed { i, p ->
            val next = after.points[(i + shift) % 4]
            PointF(next.x - p.x, next.y - p.y)
        }
    }

    // One-Euro-inspired adaptive filter separating rigid card translation (responsive)
    // from non-rigid single-corner jitter (heavily damped unless sustained).
    private fun smooth(prior: Target?, d: Detection, id: Long, trackFrame: Boolean = false): Pair<Quad, Float> {
        if (prior == null) {
            states[id] = CornerFilterState()
            return d.quad to 0f
        }
        val state = states.getOrPut(id) { CornerFilterState() }
        val before = prior.quad
        val changes = deltas(before, d.quad)
        val dx = changes.map { it.x }.sorted().let { (it[1] + it[2]) * 0.5f }
        val dy = changes.map { it.y }.sorted().let { (it[1] + it[2]) * 0.5f }
        val speed = hypot(dx, dy)
        val maxShape = changes.maxOf { hypot(it.x - dx, it.y - dy) }

        // Rigid translation: rock-solid deadzone when stationary, snappy convergence (2-3 frames) with zero creep.
        val tx: Float
        val ty: Float
        if (speed < 0.0020f) {
            tx = 0f
            ty = 0f
        } else {
            val responsive = if (speed >= 0.015f) 1f else (0.58f + speed * 28f).coerceIn(0.58f, 1f)
            tx = dx * responsive
            ty = dy * responsive
        }

        // Only damp a genuine 1-2 corner outlier spike (while the remaining corners stay still);
        // coherent zoom, rotation, or perspective tilt moves 3-4 corners together and should snap immediately!
        val cornerShapes = FloatArray(4) { i ->
            hypot(changes[i].x - dx, changes[i].y - dy)
        }
        val sortedShapes = cornerShapes.sortedArray()
        val isGenuineCornerSpike = !trackFrame && maxShape > 0.022f && sortedShapes[1] < 0.004f
        val spikeScale = if (isGenuineCornerSpike && state.outlierHold == 0) {
            state.outlierHold = 1
            0.25f
        } else {
            state.outlierHold = 0
            1f
        }

        val smoothedPts = before.points.mapIndexed { i, p ->
            val delta = changes[i]
            val rx = delta.x - dx
            val ry = delta.y - dy
            val shape = cornerShapes[i]
            // Adaptive velocity estimate with high baseline gain so settled borders lock in <=2-3 frames (~70ms).
            val prevVel = state.dVel[i]
            val curVel = prevVel + (shape - prevVel) * 0.45f
            state.dVel[i] = curVel
            val weight = when {
                shape < 0.0022f -> 0f
                else -> {
                    val base = if (trackFrame) 0.56f else 0.64f
                    val rawW = (base + curVel * 32f).coerceIn(base, 0.94f)
                    rawW * spikeScale
                }
            }
            PointF(
                (p.x + tx + rx * weight).coerceIn(0f, 1f),
                (p.y + ty + ry * weight).coerceIn(0f, 1f)
            )
        }

        val motionEnergy = speed + maxShape * 0.8f
        val nextStability = when {
            motionEnergy < 0.0035f -> (state.stability + 0.22f).coerceAtMost(1f)
            motionEnergy < 0.0090f -> (state.stability + 0.08f).coerceAtMost(0.92f)
            else -> (state.stability - motionEnergy * 14f).coerceAtLeast(0f)
        }
        state.stability = nextStability
        return Quad(smoothedPts) to nextStability
    }

    private fun pruneStates(active: List<Target>) {
        val ids = active.mapTo(HashSet()) { it.id }
        states.keys.retainAll(ids)
    }

    fun update(detections: List<Detection>, recover: (Target) -> Detection? = { null }): List<Target> {
        val available = previous.toMutableList()
        fun tracked(prior: Target): Target? {
            if (prior.recovered >= 4) return null
            val d = recover(prior) ?: return null
            if (!prior.signature.sameTrack(d.signature, 14)) return null
            val (q, stab) = smooth(prior, d, prior.id, trackFrame = true)
            return Target(prior.id, d, prior.hits + 1, q, prior.recovered + 1, stab)
        }
        val next = detections.map { d ->
            val prior = available.filter { it.quad.overlaps(d.quad) >= .50f }
                .minByOrNull { abs(it.quad.cx - d.quad.cx) + abs(it.quad.cy - d.quad.cy) }
                ?.takeIf { it.signature.sameTrack(d.signature) }
            if (prior != null) {
                available.remove(prior)
                val movement = deltas(prior.detection.quad, d.quad)
                val distortion = movement.maxOf { a -> movement.maxOf { b -> a.distance(b) } }
                if (distortion > .045f && prior.recovered == 0) {
                    tracked(prior)?.let { return@map it }
                }
            }
            val id = prior?.id ?: nextId++
            val (q, stab) = smooth(prior, d, id, trackFrame = false)
            Target(id, d, (prior?.hits ?: 0) + 1, q, 0, stab)
        }.toMutableList()
        for (prior in available) {
            if (prior.recovered >= 4 || next.any { it.quad.overlaps(prior.quad) > .35f }) continue
            val restored = tracked(prior) ?: continue
            if (next.none { it.quad.overlaps(restored.quad) > .35f }) next += restored
        }
        previous = next.sortedBy { it.id }
        pruneStates(previous)
        return previous.filter { it.hits >= 2 }
    }

    // Fast intermediate tracking step between full neural/classical discovery keyframes.
    // Preserves target IDs without blinking off on a single low-texture optical flow glitch.
    fun updateTracked(track: (Target) -> Detection?): Pair<List<Target>, Boolean> {
        if (previous.isEmpty()) return emptyList<Target>() to true
        val next = ArrayList<Target>(previous.size)
        var lostAny = false
        for (prior in previous) {
            val d = track(prior)
            if (d == null) {
                lostAny = true
                // Optical flow simply lacked interior texture (e.g. white card): hold steady 1 frame
                // while triggering an immediate discovery keyframe so the frame never blinks out.
                if (prior.hits >= 2 && prior.recovered < 4 && next.none { it.quad.overlaps(prior.quad) > .35f }) {
                    next += prior.copy(recovered = prior.recovered + 1)
                }
                continue
            }
            if (!prior.signature.sameTrack(d.signature, 16) || next.any { it.quad.overlaps(d.quad) > .35f }) {
                // Content visibly changed (card swapped or removed): drop immediately.
                lostAny = true
                continue
            }
            val (q, stab) = smooth(prior, d, prior.id, trackFrame = true)
            next += Target(prior.id, d, prior.hits + 1, q, prior.recovered, stab)
        }
        previous = next.sortedBy { it.id }
        pruneStates(previous)
        return previous.filter { it.hits >= 2 } to (lostAny || previous.isEmpty())
    }
}
