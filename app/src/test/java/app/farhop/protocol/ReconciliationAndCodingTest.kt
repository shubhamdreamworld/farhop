package app.farhop.protocol

import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ReconciliationAndCodingTest {

    private val rnd = Random(20261020)
    private fun ids(n: Int) = List(n) { ByteArray(16).also { rnd.nextBytes(it) } }
    private fun keys(l: List<ByteArray>) = l.map { it.toList() }.toSet()

    @Test
    fun sketchDecodesExactDifferencesUpToDozens() {
        for (diff in listOf(0, 1, 2, 5, 13, 24, 32, 40, 56)) {
            val common = ids(500)
            val mine = ids(diff / 2 + diff % 2)
            val theirs = ids(diff / 2)
            val a = Sketch.of(common + mine)
            val b = Sketch.fromBytes(Sketch.of(common + theirs).toBytes())!!
            val d = a.subtract(b).decode()
            assertNotNull("difference $diff must decode", d)
            assertEquals("only in a, diff $diff", keys(mine), keys(d!!.onlyInThis))
            assertEquals("only in b, diff $diff", keys(theirs), keys(d.onlyInOther))
        }
    }

    @Test
    fun sketchRefusesWhatItCannotDecodeAndIsFixedSize() {
        val a = Sketch.of(ids(300))
        val b = Sketch.of(ids(300))
        // 600 differing ids in 128 cells: not decodable, must say so rather than invent ids.
        assertNull(a.subtract(b).decode())
        assertEquals(Sketch.BYTES, a.toBytes().size)
        assertTrue(Sketch.BYTES < 4096)
        assertNull(Sketch.fromBytes(ByteArray(10)))
        // Identical sets: empty difference.
        val same = ids(200)
        val d = Sketch.of(same).subtract(Sketch.of(same)).decode()!!
        assertTrue(d.onlyInThis.isEmpty() && d.onlyInOther.isEmpty())
    }

    @Test
    fun fountainRecoversFromAnyKIndependentSymbols() {
        val rnd = Random(7)
        for (size in listOf(1, 100, 15 * 1024, 15 * 1024 + 1, 123_456)) {
            val file = ByteArray(size).also { rnd.nextBytes(it) }
            val slice = 15 * 1024
            val slices = Fountain.slices(file, slice)
            val k = slices.size
            val repairs = (0 until k + 3).map { Fountain.Symbol(k + it, rnd.nextInt(), Fountain.repair(slices, 0)) }
            // All systematic: trivially decodes.
            val sys = slices.mapIndexed { i, s -> Fountain.Symbol(i, null, s) }
            assertArrayEquals(file, join(Fountain.decode(k, slice, sys)!!, size))
            // Lose some slices, replace with repair symbols from distinct seeds: still decodes.
            val keep = sys.filterIndexed { i, _ -> i % 3 != 0 }
            val fresh = (0 until k).map { r -> val seed = rnd.nextInt(); Fountain.Symbol(k + r, seed, Fountain.repair(slices, seed)) }
            val got = Fountain.decode(k, slice, keep + fresh.take(k - keep.size + 2))
            assertNotNull("size $size", got)
            assertArrayEquals(file, join(got!!, size))
            // Shuffled, with duplicates, still fine.
            val shuffled = (keep + fresh + keep).shuffled(rnd)
            assertArrayEquals(file, join(Fountain.decode(k, slice, shuffled)!!, size))
            // K − 1 symbols are never enough.
            if (k > 1) assertNull(Fountain.decode(k, slice, (keep + fresh).take(k - 1)))
            assertTrue(repairs.isNotEmpty())
        }
    }

    @Test
    fun repairSymbolsAreNeverAllZeroAndCountIsSane() {
        assertTrue(Fountain.coefficients(0, 8).any { it != 0 })
        assertEquals(1, Fountain.repairCount(1))
        assertEquals(3, Fountain.repairCount(8))
        assertEquals(51, Fountain.repairCount(167))
    }

    private fun join(slices: List<ByteArray>, size: Int): ByteArray {
        val out = ByteArray(size)
        var off = 0
        for (s in slices) { val n = minOf(s.size, size - off); if (n <= 0) break; System.arraycopy(s, 0, out, off, n); off += n }
        return out
    }
}
