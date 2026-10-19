package app.farhop.protocol

import app.farhop.security.Crypto
import java.nio.ByteBuffer

/**
 * Exact set reconciliation with an invertible Bloom lookup table (IBLT).
 *
 * Each side folds every bundle id it holds into 4 of [CELLS] cells (count, XOR of
 * ids, XOR of a check hash). Subtracting the peer's table from ours leaves a
 * table that describes only the *difference*: ids in one set but not the
 * other. Peeling cells whose count is ±1 and whose check matches recovers
 * those ids exactly, in milliseconds, however large the two sets are, as long
 * as the difference is below roughly [CELLS] / 1.4. If it is not, [decode]
 * says so and the caller falls back to the Bloom filters.
 *
 * Wire size is fixed: CELLS × (4 + 16 + 4) bytes = 3 KB, good for differences of ~80 ids.
 */
class Sketch private constructor(private val count: IntArray, private val keys: ByteArray, private val checks: IntArray) {

    class Difference(
        /** Ids only in the table this was decoded from (positive side). */
        val onlyInThis: List<ByteArray>,
        /** Ids only in the subtracted table (negative side). */
        val onlyInOther: List<ByteArray>,
    )

    fun add(id: ByteArray) = fold(id, +1)
    fun remove(id: ByteArray) = fold(id, -1)

    private fun fold(id: ByteArray, delta: Int) {
        require(id.size == ID_BYTES)
        val chk = check(id)
        for (i in 0 until HASHES) {
            val c = cell(id, i)
            count[c] += delta
            val off = c * ID_BYTES
            for (j in 0 until ID_BYTES) keys[off + j] = (keys[off + j].toInt() xor id[j].toInt()).toByte()
            checks[c] = checks[c] xor chk
        }
    }

    /** this − other, as a new table. */
    fun subtract(other: Sketch): Sketch {
        val r = empty()
        for (c in 0 until CELLS) {
            r.count[c] = count[c] - other.count[c]
            r.checks[c] = checks[c] xor other.checks[c]
            val off = c * ID_BYTES
            for (j in 0 until ID_BYTES) r.keys[off + j] = (keys[off + j].toInt() xor other.keys[off + j].toInt()).toByte()
        }
        return r
    }

    /** Peels the table; null when it is not decodable (difference too large or corrupted). Destroys the table. */
    fun decode(): Difference? {
        val plus = ArrayList<ByteArray>()
        val minus = ArrayList<ByteArray>()
        val queue = ArrayDeque<Int>()
        for (c in 0 until CELLS) if (pure(c)) queue.add(c)
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (!pure(c)) continue
            val id = keys.copyOfRange(c * ID_BYTES, (c + 1) * ID_BYTES)
            val sign = count[c]
            if (sign > 0) plus += id else minus += id
            fold(id, -sign)
            for (i in 0 until HASHES) { val n = cell(id, i); if (pure(n)) queue.add(n) }
        }
        for (c in 0 until CELLS) if (count[c] != 0 || checks[c] != 0) return null
        return Difference(plus, minus)
    }

    private fun pure(c: Int): Boolean {
        if (count[c] != 1 && count[c] != -1) return false
        val id = keys.copyOfRange(c * ID_BYTES, (c + 1) * ID_BYTES)
        return check(id) == checks[c]
    }

    fun toBytes(): ByteArray {
        val b = ByteBuffer.allocate(CELLS * CELL_BYTES)
        for (c in 0 until CELLS) { b.putInt(count[c]); b.put(keys, c * ID_BYTES, ID_BYTES); b.putInt(checks[c]) }
        return b.array()
    }

    companion object {
        const val ID_BYTES = 16
        const val CELLS = 128
        const val HASHES = 4
        const val CELL_BYTES = 4 + ID_BYTES + 4
        const val BYTES = CELLS * CELL_BYTES

        fun empty() = Sketch(IntArray(CELLS), ByteArray(CELLS * ID_BYTES), IntArray(CELLS))

        fun of(ids: Collection<ByteArray>): Sketch = empty().also { s -> ids.forEach { if (it.size == ID_BYTES) s.add(it) } }

        fun fromBytes(bytes: ByteArray?): Sketch? {
            if (bytes == null || bytes.size != BYTES) return null
            val s = empty()
            val b = ByteBuffer.wrap(bytes)
            for (c in 0 until CELLS) { s.count[c] = b.int; b.get(s.keys, c * ID_BYTES, ID_BYTES); s.checks[c] = b.int }
            return s
        }

        private fun cell(id: ByteArray, i: Int): Int {
            val h = Crypto.sha256(id, byteArrayOf((0x10 + i).toByte()))
            val v = ((h[0].toInt() and 0xFF) shl 24) or ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
            return Math.floorMod(v, CELLS)
        }

        private fun check(id: ByteArray): Int {
            val h = Crypto.sha256(id, byteArrayOf(0x7F))
            return ((h[0].toInt() and 0xFF) shl 24) or ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
        }
    }
}
