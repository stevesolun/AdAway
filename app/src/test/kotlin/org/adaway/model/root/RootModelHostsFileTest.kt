package org.adaway.model.root

import android.database.Cursor
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.model.error.HostErrorException
import org.adaway.util.Constants.LINE_SEPARATOR
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.lang.reflect.Proxy

/** Exercise the writer and Java entry points without constructing a model or starting a shell. */
class RootModelHostsFileTest {
    private val writerType = Class.forName("org.adaway.model.root.RootModel\$HostsFileWriter")

    @Test
    fun utf8AcrossTheBufferBoundaryStaysInOrderWithChunksAndNulls() {
        val prefix = "a".repeat(1024 * 1024 - 1)
        val header = prefix + "\uD834\uDD1E\u00e9"
        val chunk = "127.0.0.1 example.test$LINE_SEPARATOR::1 example.test"
        val bytes = writeFile { writer ->
            val write = writerType.getDeclaredMethod("write", String::class.java).apply { isAccessible = true }
            val writeChunk = writerType.getDeclaredMethod("writeChunk", String::class.java).apply { isAccessible = true }
            val newLine = writerType.getDeclaredMethod("newLine").apply { isAccessible = true }
            write.invoke(writer, header)
            write.invoke(writer, null)
            newLine.invoke(writer)
            writeChunk.invoke(writer, chunk)
            writeChunk.invoke(writer, null)
            newLine.invoke(writer)
            write.invoke(writer, "tail")
        }
        val expected = "$header$LINE_SEPARATOR$chunk${LINE_SEPARATOR}tail"
        assertArrayEquals(expected.toByteArray(Charsets.UTF_8), bytes)
    }

    @Test
    fun ipv6AddsASecondBlockedLineButDoesNotDuplicateRedirects() {
        val writeRows = RootModel::class.java.getDeclaredMethod(
            "writeHostsFromCursor", writerType, Cursor::class.java, String::class.java,
            String::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        for (ipv6 in listOf(false, true)) {
            val bytes = writeFile { writer ->
                writeRows.invoke(null, writer, rows(), "0.0.0.0", "::", ipv6)
            }
            val expected = "0.0.0.0 blocked.test$LINE_SEPARATOR" +
                (if (ipv6) ":: blocked.test$LINE_SEPARATOR" else "") +
                "192.0.2.1 redirected.test$LINE_SEPARATOR"
            assertArrayEquals(expected.toByteArray(Charsets.UTF_8), bytes)
        }
    }

    @Test
    fun modelPreservesCheckedFailuresAndTheBenchmarkEntryPoint() {
        for (name in listOf("apply", "revert", "createNewHostsFile")) {
            val method = RootModel::class.java.getDeclaredMethod(name)
            assertEquals(name, listOf(HostErrorException::class.java), method.exceptionTypes.toList())
        }
    }

    private fun writeFile(write: (Closeable) -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        val constructor = writerType.getDeclaredConstructor(OutputStream::class.java).apply { isAccessible = true }
        (constructor.newInstance(output) as Closeable).use(write)
        return output.toByteArray()
    }

    private fun rows(): Cursor {
        val columns = listOf("host", "type", "redirection")
        val rows = listOf(
            listOf("blocked.test", BLOCKED.value, null),
            listOf("redirected.test", REDIRECTED.value, "192.0.2.1")
        )
        var index = -1
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
            when (method.name) {
                "getColumnIndexOrThrow" -> columns.indexOf(args[0] as String).also { check(it >= 0) }
                "moveToNext" -> ++index < rows.size
                "getString", "getInt" -> rows[index][args[0] as Int]
                else -> error("Unexpected cursor call: ${method.name}")
            }
        } as Cursor
    }
}
