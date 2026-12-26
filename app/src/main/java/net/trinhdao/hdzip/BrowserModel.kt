package net.trinhdao.hdzip

import java.util.Locale

internal val SUPPORTED_ARCHIVE_EXTS = setOf(
    "zip", "7z", "rar", "tar", "xz", "bz2", "gz", "tgz", "tbz2", "txz", "iso", "zst", "tzst"
)

internal fun isSupportedArchiveName(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    if (dot < 0 || dot >= name.length - 1) return false
    return name.substring(dot + 1).lowercase(Locale.ROOT) in SUPPORTED_ARCHIVE_EXTS
}

internal data class Row(
    val name: String,
    val dir: Boolean,
    val size: Long?,
    val date: Long = 0,
    val doc: InputDoc? = null,
    val members: List<Member> = emptyList(),
    val key: String = doc?.uri?.toString() ?: "${if (dir) "D:" else "F:"}$name"
) {
    val archive: Boolean get() = !dir && isSupportedArchiveName(name)
    override fun equals(other: Any?): Boolean = this === other || (other is Row && key == other.key)
    override fun hashCode(): Int = key.hashCode()
}

internal data class OpenedView(val opened: Opened, val index: Map<String, List<Row>>)

internal fun sumMemberSizes(members: List<Member>): Long? {
    var total = 0L
    for (m in members) {
        if (m.folder) continue
        val s = m.size ?: return null
        if (s < 0L) return null
        total = try {
            Math.addExact(total, s)
        } catch (_: ArithmeticException) {
            return null
        }
    }
    return total
}

internal fun buildArchiveIndex(entries: List<Member>): Map<String, List<Row>> {
    val grouped = HashMap<String, LinkedHashMap<String, MutableList<Member>>>()
    val dirFlags = HashMap<String, HashSet<String>>()
    for (entry in entries) {
        val parts = entry.path.split('/')
        var pref = ""
        for (i in parts.indices) {
            val n = parts[i]
            val childMap = grouped.getOrPut(pref) { LinkedHashMap() }
            childMap.getOrPut(n) { ArrayList() }.add(entry)
            if (entry.folder || i < parts.lastIndex) dirFlags.getOrPut(pref) { HashSet() }.add(n)
            pref += "$n/"
        }
    }
    val index = HashMap<String, List<Row>>(grouped.size)
    for ((pref, childMap) in grouped) {
        val dirs = dirFlags[pref].orEmpty()
        index[pref] = childMap.map { (n, m) ->
            val isDir = n in dirs
            val computedSize = if (isDir) sumMemberSizes(m) else (m.firstOrNull { !it.folder }?.size ?: m.first().size)
            Row(n, isDir, computedSize, members = m)
        }
    }
    return index
}

internal fun filterAndSortRows(
    baseRows: List<Row>,
    query: String,
    insideArchive: Boolean,
    showHidden: Boolean,
    sortMode: Int
): List<Row> {
    val q = query.trim()
    val filtered = baseRows.filter {
        it.name.contains(q, ignoreCase = true) && (insideArchive || showHidden || !it.name.startsWith("."))
    }
    return filtered.sortedWith(
        compareByDescending<Row> { it.dir }
            .thenByDescending {
                when (sortMode) {
                    1 -> it.date
                    2 -> it.size ?: -1L
                    else -> 0L
                }
            }
            .thenBy { it.name.lowercase(Locale.ROOT) }
    )
}

internal fun formatSize(n: Long?): String = when {
    n == null -> ""
    n < 1024 -> "$n B"
    n < 1048576 -> "%.1f KB".format(n / 1024.0)
    n < 1073741824 -> "%.1f MB".format(n / 1048576.0)
    else -> "%.2f GB".format(n / 1073741824.0)
}

internal fun hasInvalidPasswordChars(cs: CharSequence): Boolean =
    (0 until cs.length).any { cs[it] == '\n' || cs[it] == '\r' || cs[it] == '\u0000' }
