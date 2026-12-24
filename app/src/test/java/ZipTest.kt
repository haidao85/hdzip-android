package net.trinhdao.hdzip
import org.junit.Test
import org.junit.Assert.*
import java.io.*

class ZipTest {
    private val data = ByteArray(524289) { (it % 251).toByte() }
    private fun packed(p: String): ByteArray {
        val output = ByteArrayOutputStream()
        ZipCore.pack(output,p.toCharArray(),listOf("Đà Nẵng.txt" to { data.inputStream() }, "empty" to { byteArrayOf().inputStream() })) {}
        return output.toByteArray()
    }
    private fun roundTrip(p: String) {
        val out = mutableMapOf<String,ByteArrayOutputStream>()
        ZipCore.unpack(packed(p).inputStream(),p.toCharArray(),{}) { path,_ ->
            ByteArrayOutputStream().also { out[path.single()] = it }
        }
        assertArrayEquals(data,out.getValue("Đà Nẵng.txt").toByteArray())
        assertEquals(0,out.getValue("empty").size())
    }
    @Test fun plain() = roundTrip("")
    @Test fun aes() = roundTrip("hdzip-test")
    @Test fun wrongPassword() {
        assertThrows(IOException::class.java) {
            ZipCore.unpack(packed("test").inputStream(),"oops".toCharArray(),{}) { _,_ -> ByteArrayOutputStream() }
        }
    }
    @Test fun unsafeNames() {
        for (name in listOf("../a","x/../../b","/etc","c:/test","a\\..\\x","a//b")) {
            assertThrows(IllegalArgumentException::class.java) { ZipCore.parts(name) }
        }
    }
    @Test fun nested() = assertEquals(listOf("a","b"), ZipCore.parts("a/b/"))
    @Test fun readWithJava() {
        java.util.zip.ZipInputStream(packed("").inputStream()).use {
            assertEquals("Đà Nẵng.txt",it.nextEntry.name)
            assertArrayEquals(data,it.readBytes())
        }
    }
    @Test fun extractFromJava() {
        val b=ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(b).use {
            it.putNextEntry(java.util.zip.ZipEntry("ảnh/"))
            it.closeEntry()
            it.putNextEntry(java.util.zip.ZipEntry("ảnh/a.bin"))
            it.write(data)
            it.closeEntry()
        }
        val result=ByteArrayOutputStream()
        ZipCore.unpack(b.toByteArray().inputStream(),charArrayOf(),{}) { path,folder ->
            if (folder) null else {
                assertEquals(listOf("ảnh","a.bin"),path)
                result
            }
        }
        assertArrayEquals(data,result.toByteArray())
    }
    @Test fun rejectRandomFile() {
        assertThrows(Exception::class.java) {
            ZipCore.unpack(data.inputStream(),charArrayOf(),{}) { _,_ -> ByteArrayOutputStream() }
        }
    }
    @Test fun cancelDuringWrite() {
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ZipCore.unpack(packed("").inputStream(),charArrayOf(),{
                if (it>0) throw java.util.concurrent.CancellationException()
            }) { _,_ -> ByteArrayOutputStream() }
        }
    }
}
