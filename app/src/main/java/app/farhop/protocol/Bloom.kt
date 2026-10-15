package app.farhop.protocol

import app.farhop.security.Crypto

/**
 * A small Bloom filter over bundle ids, used in SUMMARY frames so two peers
 * can skip bundles the other already holds without listing every id.
 * ~10 bits per element with k = 4 gives roughly a 1–2 % false-positive rate;
 * a false positive only means a bundle is not offered on this contact.
 */
class Bloom private constructor(val bits: ByteArray, val k: Int) {

    val sizeBits: Int get() = bits.size * 8

    fun add(id: ByteArray) {
        for (i in 0 until k) {
            val pos = index(id, i)
            bits[pos ushr 3] = (bits[pos ushr 3].toInt() or (1 shl (pos and 7))).toByte()
        }
    }

    fun mightContain(id: ByteArray): Boolean {
        if (bits.isEmpty()) return false
        for (i in 0 until k) {
            val pos = index(id, i)
            if (bits[pos ushr 3].toInt() and (1 shl (pos and 7)) == 0) return false
        }
        return true
    }

    private fun index(id: ByteArray, i: Int): Int {
        val h = Crypto.sha256(id, byteArrayOf(i.toByte()))
        val v = ((h[0].toInt() and 0xFF) shl 24) or ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
        return Math.floorMod(v, sizeBits)
    }

    fun toWire(): BloomWire = BloomWire(bits, k)

    /** Fraction of set bits; an honest filter sized for its contents stays well under 0.5. */
    fun fillRatio(): Double {
        if (bits.isEmpty()) return 0.0
        var set = 0
        for (b in bits) set += Integer.bitCount(b.toInt() and 0xFF)
        return set.toDouble() / sizeBits
    }

    companion object {
        const val MAX_BYTES = 8 * 1024

        /** Sized for [expected] elements at ~10 bits each, never below 64 bits. */
        fun create(expected: Int, k: Int = 4): Bloom {
            val bitsNeeded = maxOf(64, expected * 10)
            val bytes = ((bitsNeeded + 7) / 8).coerceAtMost(MAX_BYTES)
            return Bloom(ByteArray(bytes), k)
        }

        fun of(ids: Collection<ByteArray>): Bloom = create(ids.size).also { b -> ids.forEach { b.add(it) } }

        fun fromWire(w: BloomWire?): Bloom? {
            if (w == null || w.bits.isEmpty() || w.bits.size > MAX_BYTES || w.k !in 1..8) return null
            return Bloom(w.bits, w.k)
        }
    }
}
