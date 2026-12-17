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
    val department: String = ""
) {
    val contact get() = methods.joinToString("\n") { it.value }
    val autoLabel get() = front.text.lineSequence().firstOrNull { it.isNotBlank() }?.take(54) ?: "Postcard #$id"
    val label get() = title.ifBlank { autoLabel }
    val searchable by lazy {
        normalize(listOf(
            label, title, name, role, department, company,
            methods.joinToString("\n") { "${it.platform} ${it.value}" },
            notes, front.text, back?.text.orEmpty(), tags.joinToString(" ")
        ).joinToString("\n"))
    }
    fun matches(query: String, filters: Collection<String>): Boolean =
        tags.containsAll(filters) && normalize(query) in searchable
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
    fun contains(p: PointF) = points.indices.all { i ->
        val a = points[i]
        val b = points[(i + 1) % 4]
        (b.x-a.x)*(p.y-a.y) - (b.y-a.y)*(p.x-a.x) >= 0
    }
    fun overlaps(other: Quad): Float {
        val area = (right-left)*(bottom-top)
        val otherArea = (other.right-other.left)*(other.bottom-other.top)
        val shared = (min(right,other.right)-max(left,other.left)).coerceAtLeast(0f) *
            (min(bottom,other.bottom)-max(top,other.top)).coerceAtLeast(0f)
        return shared / min(area, otherArea).coerceAtLeast(.00001f)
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
        if (!a.usable || !b.usable) return a.usable == b.usable
        return a.agreement(b,tracking=true) >= CardPattern.TRACK_MIN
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
data class Target(val id: Long, val detection: Detection, val hits: Int,
                  val quad: Quad = detection.quad, val recovered: Int = 0) {
    val signature get() = detection.signature
}

class Tracker {
    private var nextId = 1L
    private var previous = emptyList<Target>()
    fun update(detections: List<Detection>, recover: (Target) -> Detection? = { null }): List<Target> {
        val available = previous.toMutableList()
        // A moving card translates its corners together. An edge snapping to
        // a neighbouring sheet usually moves only one or two of them.
        fun deltas(before: Quad, after: Quad): List<PointF> {
            val shift = (0..3).minBy { offset ->
                before.points.indices.sumOf { i ->
                    before.points[i].distance(after.points[(i+offset)%4]).toDouble()
                }
            }
            return before.points.mapIndexed { i,p ->
                val next = after.points[(i+shift)%4]
                PointF(next.x-p.x,next.y-p.y)
            }
        }
        fun smooth(prior: Target?, d: Detection): Quad {
            if (prior == null) return d.quad
            val before = prior.quad
            val changes = deltas(before,d.quad)
            val dx = changes.map { it.x }.sorted().let { (it[1]+it[2])*.5f }
            val dy = changes.map { it.y }.sorted().let { (it[1]+it[2])*.5f }
            val speed = hypot(dx,dy)
            val translation = ((speed-.001f)*50f).coerceIn(.12f,1f)
            return Quad(before.points.mapIndexed { i,p ->
                val delta = changes[i]
                val shape = hypot(delta.x-dx,delta.y-dy)
                val weight = when {
                    shape < .0018f -> 0f
                    shape < .01f -> .16f
                    else -> .32f
                }
                val tx = if (speed < .0016f) 0f else dx*translation
                val ty = if (speed < .0016f) 0f else dy*translation
                PointF(p.x+tx+(delta.x-dx)*weight,p.y+ty+(delta.y-dy)*weight)
            })
        }
        fun tracked(prior: Target): Target? {
            if (prior.recovered >= 4) return null
            val d = recover(prior) ?: return null
            if (!prior.signature.sameTrack(d.signature,14)) return null
            return Target(prior.id,d,prior.hits+1,smooth(prior,d),prior.recovered+1)
        }
        val next = detections.map { d ->
            val prior = available.filter { it.quad.overlaps(d.quad) >= .50f }
                .minByOrNull { abs(it.quad.cx - d.quad.cx) + abs(it.quad.cy - d.quad.cy) }
                ?.takeIf { it.signature.sameTrack(d.signature) }
            if (prior != null) {
                available.remove(prior)
                val movement = deltas(prior.detection.quad,d.quad)
                val distortion = movement.maxOf { a -> movement.maxOf { b -> a.distance(b) } }
                if (distortion > .036f && prior.recovered < 2) {
                    tracked(prior)?.let { return@map it }
                }
            }
            Target(prior?.id ?: nextId++, d, (prior?.hits ?: 0) + 1,smooth(prior,d))
        }.toMutableList()
        for (prior in available) {
            if (prior.recovered >= 4 || next.any { it.quad.overlaps(prior.quad) > .35f }) continue
            val restored = tracked(prior) ?: continue
            if (next.none { it.quad.overlaps(restored.quad) > .35f }) next += restored
        }
        previous = next.sortedBy { it.id }
        return previous.filter { it.hits >= 2 }
    }
}
