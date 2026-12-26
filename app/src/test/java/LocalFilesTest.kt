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
    @Test fun caseOnlyRenameAndConflict() {
        val dir=tmp.newFolder("pics")
        val photo=fs.create(dir,"photo.jpg",false).apply { writeText("img") }
        assertEquals(photo,fs.rename(photo,"photo.jpg"))
        val renamed=fs.rename(photo,"Photo.jpg")
        assertEquals("Photo.jpg",renamed.name)
        assertEquals("img",renamed.readText())
        assertTrue(dir.list()!!.toList()==listOf("Photo.jpg"))

        val lower=fs.create(dir,"a.txt",false).apply { writeText("one") }
        val upper=fs.create(dir,"A.txt",false).apply { writeText("two") }
        if(lower.exists() && upper.exists()) {
            assertThrows(IllegalArgumentException::class.java) { fs.rename(lower,"A.txt") }
            assertEquals("one",lower.readText())
            assertEquals("two",upper.readText())
        }
    }
    @Test fun deleteAndDeleteAllPrecheckSymlinks() {
        val goodDir=tmp.newFolder("good")
        val goodFile=File(goodDir,"keep.txt").apply { writeText("keep") }
        val badDir=tmp.newFolder("bad")
        val sibling=File(badDir,"sibling.txt").apply { writeText("safe") }
        val sub=File(badDir,"sub").apply { mkdir() }
        val link=File(sub,"escape")
        Files.createSymbolicLink(link.toPath(),goodDir.toPath())
        try {
            assertThrows(IllegalArgumentException::class.java) { fs.delete(badDir) }
            assertTrue(sibling.exists())
            assertEquals("safe",sibling.readText())
            assertThrows(IllegalArgumentException::class.java) { fs.deleteAll(listOf(goodDir,badDir)) }
            assertTrue(goodFile.exists())
            assertTrue(sibling.exists())
        } finally {
            link.delete()
        }
    }

    @Test fun validateFolderNameRejectsInvalidAndDuplicateNames() {
        assertEquals("Tài liệu 2026", LocalFiles.validateFolderName("  Tài liệu 2026  "))
        assertEquals(".hidden", LocalFiles.validateFolderName(".hidden"))
        assertEquals("v1.0", LocalFiles.validateFolderName("v1.0"))

        val invalid = listOf(
            "", "   ", ".", "..",
            "a/b", "a\\b", "a:b", "a\u0000b", "a\nb",
            "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b",
            "foo.", "é".repeat(128)
        )
        for (bad in invalid) {
            assertThrows("Expected rejection for '$bad'", UserInputException::class.java) {
                LocalFiles.validateFolderName(bad)
            }
        }

        val existing = listOf("backup", "report.txt")
        assertThrows(IllegalArgumentException::class.java) {
            LocalFiles.validateFolderName("Backup", existing)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalFiles.validateFolderName("REPORT.txt", existing)
        }
    }

    @Test fun createFolderCreatesValidAndRejectsConflictsAndEscapes() {
        val parent = tmp.newFolder("dest")
        val first = fs.createFolder(parent, "  Ảnh gia đình  ")
        assertTrue(first.isDirectory)
        assertEquals("Ảnh gia đình", first.name)

        val nested = fs.createFolder(first, "2026")
        assertTrue(nested.isDirectory)
        assertEquals(first.canonicalFile, nested.parentFile!!.canonicalFile)

        File(parent, "notes").writeText("file")
        assertThrows(IllegalArgumentException::class.java) {
            fs.createFolder(parent, "Notes")
        }

        fs.createFolder(parent, ".cache")
        assertThrows(IllegalArgumentException::class.java) {
            fs.createFolder(parent, ".CACHE")
        }

        assertThrows(IllegalArgumentException::class.java) { fs.createFolder(parent, "bad*dir") }
        assertThrows(IllegalArgumentException::class.java) { fs.createFolder(parent, "bad?dir") }
        assertThrows(IllegalArgumentException::class.java) { fs.createFolder(parent, "../outside") }
    }
}
