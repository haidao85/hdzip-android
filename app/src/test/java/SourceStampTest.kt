package net.trinhdao.hdzip

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class SourceStampTest {
    @get:Rule val tmp=TemporaryFolder()

    @Test fun removesUnchangedSourceOnly() {
        val file=tmp.newFile("gốc.zip")
        val output=tmp.newFile("gốc (1).zip")
        val stamp=requireNotNull(SourceStamp.capture(file))
        stamp.removeOriginal(LocalFiles(tmp.root))
        assertFalse(file.exists())
        assertTrue(output.exists())
    }

    @Test fun retainsChangedOrReplacedFile() {
        val file=tmp.newFile("a.7z")
        val stamp=requireNotNull(SourceStamp.capture(file))
        file.writeText("changed")
        val fs=LocalFiles(tmp.root)
        assertThrows(IllegalArgumentException::class.java) { stamp.removeOriginal(fs) }
        assertEquals("changed",file.readText())
        val next=requireNotNull(SourceStamp.capture(file))
        Files.move(file.toPath(),file.toPath().resolveSibling("old"))
        file.writeText("changed")
        assertThrows(IllegalArgumentException::class.java) { next.removeOriginal(fs) }
        assertTrue(file.exists())
    }

    @Test fun refusesDirectoryAndSymlink() {
        val folder=tmp.newFolder("dir")
        assertNull(SourceStamp.capture(folder))
        val file=tmp.newFile("archive.zip")
        val link=folder.toPath().resolve("link")
        Files.createSymbolicLink(link,file.toPath())
        try { assertNull(SourceStamp.capture(link.toFile())) } finally { Files.delete(link) }
    }

    @Test fun detectsSameSizeSameMtimeChange() {
        val file=tmp.newFile("small.zip").apply { writeText("hello") }
        val mtime=1_700_000_000_000L
        assertTrue(file.setLastModified(mtime))
        val stamp=requireNotNull(SourceStamp.capture(file))
        val fs=LocalFiles(tmp.root)
        assertTrue(stamp.matches(fs))
        file.writeText("world")
        assertTrue(file.setLastModified(mtime))
        assertFalse(stamp.matches(fs))
        assertThrows(IllegalArgumentException::class.java) { stamp.removeOriginal(fs) }
        assertEquals("world",file.readText())
    }

    @Test fun detectsLargeFileHeadAndTailChanges() {
        val data=ByteArray(200*1024) { (it % 251).toByte() }
        val file=tmp.newFile("large.zip").apply { writeBytes(data) }
        val mtime=1_700_000_000_000L
        assertTrue(file.setLastModified(mtime))
        val fs=LocalFiles(tmp.root)

        val headStamp=requireNotNull(SourceStamp.capture(file))
        data[10]=(data[10].toInt() xor 1).toByte()
        file.writeBytes(data)
        assertTrue(file.setLastModified(mtime))
        assertFalse(headStamp.matches(fs))
        assertThrows(IllegalArgumentException::class.java) { headStamp.removeOriginal(fs) }

        val tailStamp=requireNotNull(SourceStamp.capture(file))
        data[data.size-10]=(data[data.size-10].toInt() xor 1).toByte()
        file.writeBytes(data)
        assertTrue(file.setLastModified(mtime))
        assertFalse(tailStamp.matches(fs))
        assertThrows(IllegalArgumentException::class.java) { tailStamp.removeOriginal(fs) }
        assertTrue(file.exists())
    }
}
