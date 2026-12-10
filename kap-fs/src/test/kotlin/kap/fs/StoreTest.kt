package kap.fs

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Store laws: the value round-trips, the RMW sees the current generation,
 * null means "don't write", and a corrupt file is a domain default (null)
 * the next update starts from.
 */
class StoreTest {

    private val longCodec = object : Store.Codec<Long> {
        override fun decode(text: String): Long = text.trim().toLong()
        override fun encode(value: Long): String = value.toString()
    }

    private fun store(name: String = "value.txt"): Store<Long> {
        val dir = Files.createTempDirectory("kap-store-test").toFile()
        return Store(dir.resolve(name), longCodec)
    }

    @Test
    fun `update writes and read returns the value`() = runTest {
        val store = store()

        assertEquals(7L, store.update { 7L })
        assertEquals(7L, store.read())
    }

    @Test
    fun `update sees the current generation`() = runTest {
        val store = store()

        store.update { (it ?: 0L) + 1 }
        store.update { (it ?: 0L) + 1 }

        assertEquals(2L, store.read())
    }

    @Test
    fun `swap writes the next generation and answers the replaced one`() = runTest {
        val store = store()
        store.update { 5L }

        assertEquals(5L, store.swap { 9L })
        assertEquals(9L, store.read())
        // "don't write" still answers what the lock saw.
        assertEquals(9L, store.swap { null })
        assertEquals(9L, store.read())
    }

    @Test
    fun `null transform keeps the file's generation`() = runTest {
        val store = store()
        store.update { 5L }

        assertNull(store.update { null })
        assertEquals(5L, store.read())
    }

    @Test
    fun `a corrupt file reads null and the next update starts from null`() = runTest {
        val dir = Files.createTempDirectory("kap-store-corrupt").toFile()
        val path = dir.resolve("value.txt")
        path.writeText("not a number")
        val store = Store(path, longCodec)

        assertNull(store.read())
        assertEquals(1L, store.update { (it ?: 0L) + 1 })
        assertEquals(1L, store.read())
    }
}
