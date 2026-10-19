package app.farhop.protocol

/**
 * Rateless (fountain) coding for media over GF(256): random linear network
 * coding, systematic.
 *
 * A file is K equal slices (the last one zero-padded). The first K symbols
 * are the slices themselves (coefficient vector = unit vector). Every extra
 * "repair" symbol is a random combination of all K slices whose coefficients
 * come from a 32-bit seed, so the symbol carries only the seed, not the
 * vector. A receiver solves the system by Gaussian elimination as symbols
 * arrive, in any order, from any relays, and finishes once it has K
 * independent ones. There is no specific missing slice to wait for.
 *
 * GF(256) with the 0x11D polynomial; log/exp tables; a 170 × 170 system over
 * 15 KB symbols solves in well under a second on a phone.
 */
object Fountain {
    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun mul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]
    private fun inv(a: Int): Int = EXP[255 - LOG[a]]

    /** Coefficients for repair symbol [seed] over [k] slices: never all zero. */
    fun coefficients(seed: Int, k: Int): IntArray {
        var s = seed.toLong() and 0xFFFFFFFFL
        if (s == 0L) s = 0x9E3779B9L
        val out = IntArray(k)
        var any = false
        for (i in 0 until k) {
            // xorshift32
            s = s xor (s shl 13) and 0xFFFFFFFFL
            s = s xor (s ushr 17)
            s = s xor (s shl 5) and 0xFFFFFFFFL
            out[i] = (s and 0xFF).toInt()
            if (out[i] != 0) any = true
        }
        if (!any) out[0] = 1
        return out
    }

    /** Splits [bytes] into K slices of [sliceBytes], the last one zero-padded. */
    fun slices(bytes: ByteArray, sliceBytes: Int): List<ByteArray> {
        val k = Media.chunkCount(bytes.size, sliceBytes)
        return List(k) { i -> ByteArray(sliceBytes).also { s -> val from = i * sliceBytes; System.arraycopy(bytes, from, s, 0, minOf(sliceBytes, bytes.size - from)) } }
    }

    /** One repair symbol: Σ coef[i] · slice[i]. */
    fun repair(slices: List<ByteArray>, seed: Int): ByteArray {
        val coef = coefficients(seed, slices.size)
        val out = ByteArray(slices[0].size)
        for (i in slices.indices) {
            val c = coef[i]
            if (c == 0) continue
            val s = slices[i]
            val lc = LOG[c]
            for (j in out.indices) {
                val v = s[j].toInt() and 0xFF
                if (v != 0) out[j] = (out[j].toInt() xor EXP[lc + LOG[v]]).toByte()
            }
        }
        return out
    }

    /** A received symbol: a plain slice ([index] < k, seed null) or a repair symbol (any index, seed set). */
    class Symbol(val index: Int, val seed: Int?, val data: ByteArray)

    /**
     * Solves for the K slices from any set of symbols with K independent
     * coefficient vectors. Null when there are not enough yet. Slices come
     * back padded to [sliceBytes]; the caller trims to the file size.
     */
    fun decode(k: Int, sliceBytes: Int, symbols: List<Symbol>): List<ByteArray>? {
        if (symbols.size < k) return null
        val rows = ArrayList<IntArray>(k)
        val datas = ArrayList<ByteArray>(k)
        // Pivot column of each stored row, in insertion order; rows are kept in reduced form.
        val pivotOf = IntArray(k) { -1 } // column → row index
        for (sym in symbols) {
            if (sym.data.size != sliceBytes) continue
            val row = if (sym.seed == null) {
                if (sym.index !in 0 until k) continue
                IntArray(k).also { it[sym.index] = 1 }
            } else coefficients(sym.seed, k)
            val data = sym.data.copyOf()
            // Eliminate existing pivots from this row.
            for (col in 0 until k) {
                val c = row[col]
                if (c == 0) continue
                val r = pivotOf[col]
                if (r < 0) continue
                addScaled(row, data, rows[r], datas[r], c)
            }
            val p = row.indexOfFirst { it != 0 }
            if (p < 0) continue // dependent: nothing new
            // Normalise so the pivot is 1.
            val ip = inv(row[p])
            if (ip != 1) { for (col in 0 until k) row[col] = mul(row[col], ip); scale(data, ip) }
            // Back-substitute into stored rows so every stored row has zeros in this column.
            for (r in rows.indices) {
                val c = rows[r][p]
                if (c != 0) addScaled(rows[r], datas[r], row, data, c)
            }
            pivotOf[p] = rows.size
            rows += row; datas += data
            if (rows.size == k) break
        }
        if (rows.size < k) return null
        return List(k) { col -> datas[pivotOf[col]] }
    }

    /** row -= c · other (over GF(256) subtraction is XOR). */
    private fun addScaled(row: IntArray, data: ByteArray, other: IntArray, otherData: ByteArray, c: Int) {
        val lc = LOG[c]
        for (i in row.indices) { val v = other[i]; if (v != 0) row[i] = row[i] xor EXP[lc + LOG[v]] }
        for (j in data.indices) { val v = otherData[j].toInt() and 0xFF; if (v != 0) data[j] = (data[j].toInt() xor EXP[lc + LOG[v]]).toByte() }
    }

    private fun scale(data: ByteArray, c: Int) {
        val lc = LOG[c]
        for (j in data.indices) { val v = data[j].toInt() and 0xFF; if (v != 0) data[j] = EXP[lc + LOG[v]].toByte() }
    }

    /** How many repair symbols to send for K slices through the mesh: about 30 %, at least 1. */
    fun repairCount(k: Int): Int = if (k <= 1) 1 else (k * 3 + 9) / 10
}
