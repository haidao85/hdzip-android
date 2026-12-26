package net.trinhdao.hdzip

import org.junit.Assert.*
import org.junit.Test

class BrowserStateTest {
    @Test fun archiveIndexGroupsLevelsAndComputesFolderTotals() {
        val entries = listOf(
            Member("docs", size = 0L, folder = true),
            Member("docs/sub", size = 0L, folder = true),
            Member("docs/a.txt", size = 120L, folder = false),
            Member("docs/sub/b.bin", size = 380L, folder = false),
            Member("empty", size = 0L, folder = true),
            Member("readme.md", size = 45L, folder = false)
        )
        val index = buildArchiveIndex(entries)
        val rootRows = index[""].orEmpty().associateBy { it.name }
        assertEquals(setOf("docs", "empty", "readme.md"), rootRows.keys)
        assertTrue(rootRows.getValue("docs").dir)
        assertEquals(500L, rootRows.getValue("docs").size)
        assertEquals(4, rootRows.getValue("docs").members.size)
        assertEquals(0L, rootRows.getValue("empty").size)
        assertEquals(45L, rootRows.getValue("readme.md").size)

        val docsRows = index["docs/"].orEmpty().associateBy { it.name }
        assertEquals(setOf("sub", "a.txt"), docsRows.keys)
        assertEquals(380L, docsRows.getValue("sub").size)
        assertEquals(120L, docsRows.getValue("a.txt").size)
    }

    @Test fun sumMemberSizesHandlesNullAndOverflow() {
        assertEquals(0L, sumMemberSizes(listOf(Member("empty", 0L, folder = true))))
        assertNull(sumMemberSizes(listOf(Member("a", 10L), Member("b", null))))
        assertNull(sumMemberSizes(listOf(Member("a", Long.MAX_VALUE), Member("b", 1L))))
        assertNull(sumMemberSizes(listOf(Member("a", -5L))))
    }

    @Test fun filterAndSortRowsOrdersFoldersByTotalSizeDateAndName() {
        val rows = listOf(
            Row("smallDir", dir = true, size = 100L, date = 10L),
            Row("bigDir", dir = true, size = 5000L, date = 5L),
            Row(".hiddenDir", dir = true, size = 9000L, date = 99L),
            Row("unknownDir", dir = true, size = null, date = 1L),
            Row("z.txt", dir = false, size = 50L, date = 20L),
            Row("a.txt", dir = false, size = 200L, date = 30L),
            Row(".hidden.txt", dir = false, size = 1L, date = 100L)
        )

        // Outside archive with hidden off: dotfiles hidden, folders first sorted by size desc
        val bySize = filterAndSortRows(rows, query = "", insideArchive = false, showHidden = false, sortMode = 2)
        assertEquals(listOf("bigDir", "smallDir", "unknownDir", "a.txt", "z.txt"), bySize.map { it.name })

        // Inside archive: dotfiles always shown, sorted by name
        val insideName = filterAndSortRows(rows, query = "", insideArchive = true, showHidden = false, sortMode = 0)
        assertEquals(listOf(".hiddenDir", "bigDir", "smallDir", "unknownDir", ".hidden.txt", "a.txt", "z.txt"), insideName.map { it.name })

        // Search filter (case-insensitive) + sort by date desc
        val searched = filterAndSortRows(rows, query = "TXT", insideArchive = false, showHidden = true, sortMode = 1)
        assertEquals(listOf(".hidden.txt", "a.txt", "z.txt"), searched.map { it.name })
    }

    @Test fun rowEqualityAndHashCodeDependOnlyOnKey() {
        val r1 = Row("docs", dir = true, size = 10L, members = listOf(Member("docs/a", 10L)), key = "D:docs")
        val r2 = Row("docs", dir = true, size = 999L, members = listOf(Member("docs/a", 10L), Member("docs/b", 989L)), key = "D:docs")
        val r3 = Row("docs", dir = true, size = 10L, members = listOf(Member("docs/a", 10L)), key = "content://other/docs")

        assertEquals(r1, r2)
        assertEquals(r1.hashCode(), r2.hashCode())
        assertNotEquals(r1, r3)
    }

    @Test fun sessionStateCutsLargeSelectionsAndNeverStoresPasswords() {
        val smallMembers = listOf(Member("a.txt", 1L), Member("b.txt", 2L))
        val allAction = SessionStateRules.buildExtractPendingAction(
            archiveUriString = "content://provider/arc.zip",
            archiveName = "arc.zip",
            extractBase = "arc",
            wrap = false,
            allEntries = smallMembers,
            selectedEntries = smallMembers,
            hadPassword = false
        )
        assertTrue(allAction.extractAll)
        assertFalse(allAction.tooLargeToRestore)
        assertTrue(SessionStateRules.canResumeWithoutRamKey(allAction))

        val lockedAction = SessionStateRules.buildPackPendingAction(
            docs = listOf(SavedDocSpec("content://provider/1", "doc.txt", 100L, false)),
            base = "secret",
            opt = Options("7z", 5, 2),
            hadPassword = true
        )
        assertTrue(lockedAction.hadPassword)
        assertFalse(SessionStateRules.canResumeWithoutRamKey(lockedAction))

        // Exceed 64 KiB character limit for partial selection
        val hugeName = "a".repeat(200)
        val many = (0 until 400).map { Member("d/$it-$hugeName.txt", 1L) }
        val partialHuge = many.take(350)
        val cutAction = SessionStateRules.buildExtractPendingAction(
            archiveUriString = "content://provider/big.zip",
            archiveName = "big.zip",
            extractBase = "out",
            wrap = true,
            allEntries = many,
            selectedEntries = partialHuge,
            hadPassword = false
        )
        assertFalse(cutAction.extractAll)
        assertTrue(cutAction.tooLargeToRestore)
        assertTrue(cutAction.memberPaths.isEmpty())
        assertFalse(SessionStateRules.canResumeWithoutRamKey(cutAction))

        val snapshot = SessionSnapshot(
            stack = listOf("file:///sdcard/Download" to "Download"),
            clipboardPaths = listOf("/sdcard/a.txt"),
            cutting = true,
            pendingAccess = false,
            launchedExternal = true,
            archiveUriString = "content://provider/big.zip",
            archiveName = "big.zip",
            archivePrefix = "d/",
            archiveProtected = true,
            pendingAction = lockedAction
        )
        val map = SessionStateRules.toMap(snapshot)
        assertFalse("password" in map.keys.map { it.lowercase() })
        assertFalse("secret" in map.keys.map { it.lowercase() })
        val pendingMap = map["pendingAction"] as Map<*, *>
        assertFalse(pendingMap.keys.any { it.toString().lowercase() in setOf("password", "secret", "key", "pass") })

        val restored = SessionStateRules.fromMap(map)
        assertEquals(snapshot, restored)
    }

    @Test fun archiveExtensionsAndStemSupportTarZst() {
        assertTrue(isSupportedArchiveName("backup.tar.zst"))
        assertTrue(isSupportedArchiveName("backup.TZST"))
        assertTrue(isSupportedArchiveName("file.zst"))
        assertEquals("backup", Options.stem("backup.tar.zst"))
        assertEquals("backup", Options.stem("backup.tzst"))
        assertEquals("backup", Options.stem("backup.TAR.ZST"))
        assertEquals("backup", Options.stem("backup.tgz"))
        assertEquals("backup", Options.stem("backup.tbz2"))
        assertEquals("backup", Options.stem("backup.txz"))
    }
}
