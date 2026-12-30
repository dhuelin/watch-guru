package dev.huelin.watchguru.ui.imports

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

class ReadAtMostTest {

    @Test
    fun `a file up to the limit is read whole`() {
        val bytes = ByteArray(20_000) { it.toByte() }

        assertArrayEquals(bytes, bytes.inputStream().readAtMost(20_000))
        assertArrayEquals(ByteArray(0), ByteArray(0).inputStream().readAtMost(20_000))
    }

    @Test
    fun `a longer one is left after a little more than the limit`() {
        // A video picked by mistake: as long as anybody cares to read it.
        var handedOut = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 0.also { handedOut++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { handedOut += it }
        }

        assertNull(endless.readAtMost(20_000))
        assertTrue(handedOut < 40_000)
    }
}
