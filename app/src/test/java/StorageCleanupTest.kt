package net.trinhdao.hdzip

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermissions

class StorageCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun removeDeletesReadOnlyFilesDirsAndSymlinkWithoutFollowing() {
        val outside = tmp.newFile("outside.txt").apply { writeText("keep-me") }
        val root = tmp.newFolder("hdzip-ro-test")
        val sub = File(root, "sub").apply { check(mkdir()) }
        val roFile = File(sub, "readonly.txt").apply { writeText("locked") }
        val linkToOutside = File(root, "link-outside")
        val brokenLink = File(root, "link-broken")
        Files.createSymbolicLink(linkToOutside.toPath(), outside.toPath())
        Files.createSymbolicLink(brokenLink.toPath(), File(tmp.root, "missing-target").toPath())

        Files.setPosixFilePermissions(roFile.toPath(), PosixFilePermissions.fromString("r--r--r--"))
        Files.setPosixFilePermissions(sub.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        Files.setPosixFilePermissions(root.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))

        try {
            Storage.remove(root)
            assertFalse(
                "Root temp directory should be completely removed",
                Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS)
            )
            assertTrue("Symlink target outside temp dir must remain intact", outside.exists())
            assertEquals("keep-me", outside.readText())
        } finally {
            // Ensure TemporaryFolder teardown can succeed if assertion fails.
            runCatching {
                Files.setPosixFilePermissions(root.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(sub.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(roFile.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            }
        }
    }

    @Test fun cleanOrphanCacheSkipsActiveTempDirsAndUnrelatedEntries() {
        val cache = tmp.newFolder("cache")
        val orphan = File(cache, "hdzip-orphan-1").apply { check(mkdir()) }
        val orphanFile = File(orphan, "stale.bin").apply { writeText("stale") }
        Files.setPosixFilePermissions(orphanFile.toPath(), PosixFilePermissions.fromString("r--r--r--"))
        Files.setPosixFilePermissions(orphan.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))

        val active = File(cache, "hdzip-active-1").apply { check(mkdir()) }
        val activeFile = File(active, "live.bin").apply { writeText("live") }
        val unrelatedDir = File(cache, "other-dir").apply { check(mkdir()) }
        val unrelatedFile = File(cache, "hdzip-note.txt")
        val otherFile = File(cache, "keep.dat").apply { writeText("keep") }

        // Only hdzip-active-1 is registered as active; unrelatedDir and otherFile do not start with hdzip-.
        Storage.registerTempDir(active)
        try {
            unrelatedFile.writeText("orphan-file")
            Storage.cleanOrphanCache(cache)

            assertFalse(Files.exists(orphan.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.exists(unrelatedFile.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertTrue("Active temp dir must not be deleted", active.isDirectory)
            assertEquals("live", activeFile.readText())
            assertTrue("Unrelated dir must remain", unrelatedDir.isDirectory)
            assertEquals("keep", otherFile.readText())
        } finally {
            Storage.unregisterTempDir(active)
            runCatching {
                Files.setPosixFilePermissions(orphan.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(orphanFile.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            }
        }
    }
}
