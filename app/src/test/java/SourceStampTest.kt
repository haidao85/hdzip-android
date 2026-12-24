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
}
