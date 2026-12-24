package net.trinhdao.hdzip

import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.*
import java.nio.file.Files

class ZipTest {
    @get:Rule val tmp = TemporaryFolder()
    private val engine = ZipCore(File(requireNotNull(System.getenv("HDZIP_TEST_ENGINE")))) { false }
    private val payload = ByteArray(524289) { (it % 251).toByte() }

    private fun roundTrip(format: String, password: String) {
        val src = tmp.newFolder("in")
        val archive = File(tmp.root,"test.$format")
        val out = File(tmp.root,"out")
        File(src,"Đà Nẵng.mp4").writeBytes(payload)
        File(src,"trống").createNewFile()
        File(src,"a").mkdir()
        File(src,"a/1.txt").writeText("abc")
        engine.pack(src,archive,format,password.toCharArray())
        if (password.isNotEmpty()) {
            assertThrows(IOException::class.java) {
                engine.unpack(archive,File(tmp.root,"bad"),"wrong".toCharArray())
            }
        }
        engine.unpack(archive,out,password.toCharArray())
        assertArrayEquals(payload,File(out,"Đà Nẵng.mp4").readBytes())
        assertTrue(File(out,"trống").isFile)
        assertEquals("abc",File(out,"a/1.txt").readText())
        if (format == "zip" && password.isEmpty()) java.util.zip.ZipFile(archive).use {
            assertArrayEquals(payload,it.getInputStream(it.getEntry("Đà Nẵng.mp4")).readBytes())
        }
    }
    @Test fun zip() = roundTrip("zip","")
    @Test fun seven() = roundTrip("7z","")
    @Test fun encryptedZip() = roundTrip("zip","Viet nam 123")
    @Test fun encryptedSeven() = roundTrip("7z","Việt nam 123")
    @Test fun rejectBadNames() {
        for (name in listOf("../x","..",".","a/b","a\\b","a\n")) {
            assertThrows(IllegalArgumentException::class.java) { ZipCore.safeName(name) }
        }
    }
    @Test fun rejectLinks() {
        val folder=tmp.newFolder("check")
        Files.createSymbolicLink(File(folder,"link").toPath(),tmp.root.toPath())
        try { assertThrows(IllegalArgumentException::class.java) { engine.inspect(folder) } }
        finally { File(folder,"link").delete() }
    }
    @Test fun rejectBrokenFile() {
        val src=tmp.newFile("bad.zip")
        src.writeBytes(payload)
        assertThrows(IOException::class.java) { engine.unpack(src,File(tmp.root,"bad"),charArrayOf()) }
    }
    @Test fun cancel() {
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ZipCore(tmp.root) { true }.check()
        }
    }
    @Test fun storedRar() {
        // RAR 4 fixture with a single stored a.txt containing HDZip.
        val rar=tmp.newFile("test.rar")
        rar.writeBytes(java.util.Base64.getDecoder().decode("UmFyIRoHAM+QcwAADQAAAAAAAABPj3QAgCUABQAAAAUAAAACSyHGPwAAAAAUMAUAIAAAAGEudHh0SERaaXAEsHsAAAcA"))
        val out=File(tmp.root,"rarout")
        engine.unpack(rar,out,charArrayOf())
        assertEquals("HDZip",File(out,"a.txt").readText())
    }
}
