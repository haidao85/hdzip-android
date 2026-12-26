package net.trinhdao.hdzip

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption

class StorageLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun detectsCompressedTarNamesIncludingZstd() {
        for (name in listOf(
            "a.tar.gz", "A.TAR.GZ", "b.tar.bz2", "c.tar.xz",
            "d.tar.zst", "D.TAR.ZST", "e.tgz", "f.tbz2", "g.txz", "h.tzst", "H.TZST"
        )) {
            assertTrue("Expected compressed TAR: $name", Storage.isCompressedTarName(name))
        }
        for (name in listOf("single.zst", "single.gz", "plain.tar", "archive.zip", "archive.7z", "tar.zst")) {
            // Note: "tar.zst" has no dot before "tar.zst" so it is a plain zst stream, not a .tar.zst bundle.
            assertFalse("Expected NOT compressed TAR: $name", Storage.isCompressedTarName(name))
        }
    }

    @Test fun tarConfirmThresholdBoundaries() {
        val sixtyFourMb = Storage.TAR_CONFIRM_BYTES
        assertFalse(Storage.needsTarConfirm(null, 100L, confirmTar = false))
        assertFalse(Storage.needsTarConfirm(sixtyFourMb, 100L, confirmTar = false))
        assertFalse(Storage.needsTarConfirm(sixtyFourMb + 1L, 0L, confirmTar = false))
        assertFalse(Storage.needsTarConfirm(100L * 1024 * 1024, 1024 * 1024, confirmTar = false)) // exactly 100x
        assertTrue(Storage.needsTarConfirm(100L * 1024 * 1024 + 1L, 1024 * 1024, confirmTar = false)) // > 100x and > 64 MiB
        assertFalse(Storage.needsTarConfirm(100L * 1024 * 1024 + 1L, 1024 * 1024, confirmTar = true))
    }

    @Test fun uniqueNameAndConflictAreCaseInsensitive() {
        val existing = setOf("backup.zip", "backup (1).zip", "photos")
        assertEquals("backup (2).zip", Storage.uniqueName(existing, "backup", ".zip"))
        assertEquals("Backup (2).zip", Storage.uniqueName(existing, "Backup", ".zip"))
        assertEquals("report.7z", Storage.uniqueName(existing, "report", ".7z"))

        val dirEntries = listOf("Backup.ZIP" to false, "Photos" to true)
        assertTrue(Storage.hasNameConflict(dirEntries, "backup.zip"))
        assertFalse(Storage.hasNameConflict(dirEntries, "photos"))
        assertFalse(Storage.hasNameConflict(dirEntries, "other.zip"))
    }

    @Test fun resolveMimeHandlesExtensionsAndFallback() {
        val map = mapOf("jpg" to "image/jpeg", "txt" to "text/plain", "blank" to "   ")
        val lookup: (String) -> String? = { map[it] }
        assertEquals("image/jpeg", Storage.resolveMime("photo.JPG", lookup))
        assertEquals("text/plain", Storage.resolveMime("a.b.txt", lookup))
        assertEquals("application/octet-stream", Storage.resolveMime("noext", lookup))
        assertEquals("application/octet-stream", Storage.resolveMime(".gitignore", lookup))
        assertEquals("application/octet-stream", Storage.resolveMime("trailing.", lookup))
        assertEquals("application/octet-stream", Storage.resolveMime("file.blank", lookup))
        assertEquals("application/octet-stream", Storage.resolveMime("file.unknown", lookup))
    }

    @Test fun normalizeExtractDirKeyMatchesIgnoringCase() {
        assertEquals("folder/sub", Storage.normalizeExtractDirKey(listOf("Folder", "Sub")))
        assertEquals("folder/sub", Storage.normalizeExtractDirKey(listOf("folder", "SUB")))
        assertEquals("single", Storage.normalizeExtractDirKey(listOf("Single")))
    }

    @Test fun isSameOverwriteTargetDetectsCrossUriAndAuthorityCase() {
        val real = tmp.newFile("archive.zip")
        val other = tmp.newFile("other.zip")
        val nonCanonical = File(tmp.root, "sub/../archive.zip")
        tmp.newFolder("sub")

        // Exact URI match
        assertTrue(
            Storage.isSameOverwriteTarget(
                "content://a/1", null, null, null,
                "content://a/1", null, null, null
            )
        )
        // Cross scheme file:// <-> SAF resolving to same canonical file
        assertTrue(
            Storage.isSameOverwriteTarget(
                "file://${real.path}", real, null, null,
                "content://com.android.externalstorage.documents/document/primary%3Aarchive.zip", nonCanonical,
                "com.android.externalstorage.documents", "primary:archive.zip"
            )
        )
        // Same authority (case-insensitive) and docId
        assertTrue(
            Storage.isSameOverwriteTarget(
                "content://com.android.ExternalStorage.documents/tree/x/document/primary%3A1", null,
                "com.android.ExternalStorage.documents", "primary:1",
                "content://com.android.externalstorage.documents/document/primary%3A1", null,
                "com.android.externalstorage.documents", "primary:1"
            )
        )
        // Distinct files and docIds
        assertFalse(
            Storage.isSameOverwriteTarget(
                "file://${real.path}", real, null, null,
                "file://${other.path}", other, null, null
            )
        )
        assertFalse(
            Storage.isSameOverwriteTarget(
                "content://providerA/1", null, "providerA", "doc1",
                "content://providerB/1", null, "providerB", "doc1"
            )
        )
    }

    @Test fun moveAtomicCreatesRefusesOverwriteAndReplacesCleanly() {
        val src1 = tmp.newFile("src1.part").apply { writeText("new-content") }
        val dst1 = File(tmp.root, "final.zip")
        Storage.moveAtomic(src1.toPath(), dst1.toPath(), replace = false)
        assertFalse(src1.exists())
        assertFalse(Files.exists(src1.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertEquals("new-content", dst1.readText())

        // Refuses overwrite when replace = false
        val src2 = tmp.newFile("src2.part").apply { writeText("should-not-replace") }
        assertThrows(FileAlreadyExistsException::class.java) {
            Storage.moveAtomic(src2.toPath(), dst1.toPath(), replace = false)
        }
        assertTrue(src2.exists())
        assertEquals("new-content", dst1.readText())

        // Atomically replaces when replace = true
        Storage.moveAtomic(src2.toPath(), dst1.toPath(), replace = true)
        assertFalse(src2.exists())
        assertEquals("should-not-replace", dst1.readText())

        // Double check nonexistent file isn't left behind
        assertFalse(Files.exists(src2.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    @Test fun moveAtomicFallsBackWhenHardlinkUnsupportedAndRethrowsExists() {
        val failures = listOf(
            UnsupportedOperationException("no link"),
            SecurityException("denied"),
            IOException("EPERM")
        )
        failures.forEachIndexed { idx, ex ->
            val src = tmp.newFile("fallback_$idx.part").apply { writeText("payload-$idx") }
            val dst = File(tmp.root, "fallback_$idx.zip")
            Storage.moveAtomic(src.toPath(), dst.toPath(), replace = false) { _, _ -> throw ex }
            assertFalse(Files.exists(src.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertEquals("payload-$idx", dst.readText())
        }

        // FileAlreadyExistsException from link() must be rethrown immediately without moving src
        val srcExist = tmp.newFile("exists_src.part").apply { writeText("keep-me") }
        val dstExist = File(tmp.root, "exists_dst.zip")
        assertThrows(FileAlreadyExistsException::class.java) {
            Storage.moveAtomic(srcExist.toPath(), dstExist.toPath(), replace = false) { d, _ ->
                throw FileAlreadyExistsException(d.toString())
            }
        }
        assertTrue(Files.exists(srcExist.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertEquals("keep-me", srcExist.readText())
        assertFalse(Files.exists(dstExist.toPath(), LinkOption.NOFOLLOW_LINKS))
    }
}
