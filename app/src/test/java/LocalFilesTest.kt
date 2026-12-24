package net.trinhdao.hdzip

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

class LocalFilesTest {
    @get:Rule val tmp=TemporaryFolder()
    private val fs by lazy { LocalFiles(tmp.root) }
    @Test fun copyRenameMoveDelete() {
        val src=tmp.newFolder("Ảnh")
        val dest=tmp.newFolder("Download")
        val data=ByteArray(610000) { it.toByte() }
        File(src,"ảnh.jpg").writeBytes(data)
        fs.create(src,"empty",true)
        fs.transfer(listOf(src),dest,false) {}
        val copied=File(dest,src.name)
        assertArrayEquals(data,File(copied,"ảnh.jpg").readBytes())
        assertTrue(File(copied,"empty").isDirectory)
        val renamed=fs.rename(copied,"Mới")
        fs.transfer(listOf(renamed),tmp.root,true) {}
        assertFalse(renamed.exists())
        assertTrue(File(tmp.root,"Mới/ảnh.jpg").exists())
        fs.delete(File(tmp.root,"Mới"))
        assertFalse(File(tmp.root,"Mới").exists())
        assertArrayEquals(data,File(src,"ảnh.jpg").readBytes())
    }
    @Test fun noOverwriteOrPartialBatch() {
        val a=tmp.newFile("a")
        val b=tmp.newFile("b")
        val dest=tmp.newFolder("target")
        val old=File(dest,"b").apply { writeText("keep") }
        for(move in listOf(false,true)) {
            assertThrows(IllegalArgumentException::class.java) { fs.transfer(listOf(a,b),dest,move) {} }
            assertTrue(a.exists() && b.exists() && !File(dest,"a").exists())
        }
        assertThrows(IllegalArgumentException::class.java) { fs.rename(a,"b") }
        assertEquals("keep",old.readText())
    }
    @Test fun preventEscapeAndCycles() {
        val dir=tmp.newFolder("parent")
        val sub=fs.create(dir,"child",true)
        assertThrows(IllegalArgumentException::class.java) { fs.transfer(listOf(dir),sub,false) {} }
        assertThrows(IllegalArgumentException::class.java) { fs.delete(tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { fs.checked(tmp.root.parentFile!!) }
        assertThrows(IllegalArgumentException::class.java) { fs.create(dir,"../x",false) }
        val link=File(tmp.root,"link")
        Files.createSymbolicLink(link.toPath(),dir.toPath())
        try { assertThrows(IllegalArgumentException::class.java) { fs.delete(link) } }
        finally { link.delete() }
        assertTrue(sub.exists())
    }
    @Test fun cancelCopyCleansPartialFile() {
        val src=tmp.newFile("large").apply { writeBytes(ByteArray(600000)) }
        val dest=tmp.newFolder("dest")
        var cancel=false
        val cancellable=LocalFiles(tmp.root) { if(cancel) throw CancellationException() }
        assertThrows(CancellationException::class.java) {
            cancellable.transfer(listOf(src),dest,false) { cancel=true }
        }
        assertEquals(600000L,src.length())
        assertTrue(dest.listFiles()!!.isEmpty())
    }
}
