package app.postsnap

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Subtract the local paper tone. A large expanse of white contributes neither
// evidence for a match nor a penalty for a slightly different exposure.
class CardPattern(gray: ByteArray) {
    private val ink = IntArray(SIZE*SIZE)
    val usable: Boolean
    init {
        require(gray.size == ink.size)
        val stride = SIZE+1
        val sum = IntArray(stride*stride)
        for (y in 0 until SIZE) {
            var row = 0
            for (x in 0 until SIZE) {
                row += gray[y*SIZE+x].toInt() and 255
                sum[(y+1)*stride+x+1] = sum[y*stride+x+1]+row
            }
        }
        val regions = IntArray(16)
        var energy = 0
        for (y in 2 until SIZE-2) for (x in 2 until SIZE-2) {
            val l = max(0,x-3)
            val r = min(SIZE,x+4)
            val t = max(0,y-3)*stride
            val b = min(SIZE,y+4)*stride
            val mean = (sum[b+r]-sum[t+r]-sum[b+l]+sum[t+l])/((r-l)*((b-t)/stride))
            val i = y*SIZE+x
            val contrast = ((gray[i].toInt() and 255)-mean).coerceIn(-75,75)
            ink[i] = if (abs(contrast) <= 3) 0 else contrast
            if (x in MARGIN until SIZE-MARGIN && y in MARGIN until SIZE-MARGIN) {
                if (abs(contrast) >= 8) regions[(y*4/SIZE)*4+x*4/SIZE]++
                energy += ink[i]*ink[i]
            }
        }
        // Ignore plain paper, a lone stamp or border, and sensor noise.
        usable = energy >= 20000 && regions.count { it >= 5 } >= 3
    }

    // Cosine correlation of local contrast. Search the four orientations and
    // allow one cell of registration error after perspective correction.
    fun agreement(other: CardPattern, tracking: Boolean = false): Float {
        if (!usable || !other.usable) return 0f
        var best = 0f
        // An adjacent frame must agree in its current orientation. A new scan
        // of a stored postcard may instead be upside down or turned sideways.
        val orientations = if (tracking) 1 else turns.size
        for (rotation in 0 until orientations) for (shift in offsets) {
            val turn = turns[rotation]
            var dot = 0
            var aa = 0
            var bb = 0
            for (i in interior.indices) {
                val a = ink[interior[i]]
                val b = other.ink[turn[i]+shift]
                dot += a*b
                aa += a*a
                bb += b*b
            }
            if (dot <= 0) continue
            best = max(best,(dot/sqrt(aa.toDouble()*bb)).toFloat())
            if (tracking && best >= TRACK_MIN) return best
        }
        return best
    }

    companion object {
        const val TRACK_MIN = .36f
        const val SIZE = 48
        private const val MARGIN = 4
        private const val INNER = SIZE-2*MARGIN
        private val interior = IntArray(INNER*INNER) { (it/INNER+MARGIN)*SIZE + it%INNER+MARGIN }
        private val offsets = intArrayOf(0,-1,1,-SIZE,SIZE,-SIZE-1,-SIZE+1,SIZE-1,SIZE+1)
        private val turns = Array(4) { turn ->
            IntArray(interior.size) { index ->
                var i = interior[index]
                repeat(turn) { i = (SIZE-1-i%SIZE)*SIZE + i/SIZE }
                i
            }
        }
    }
}

