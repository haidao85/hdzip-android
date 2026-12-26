package net.trinhdao.hdzip

import android.net.Uri
import android.os.Bundle

internal data class SavedDocSpec(
    val uriString: String,
    val path: String,
    val bytes: Long?,
    val folder: Boolean
)

internal data class PendingActionSpec(
    val kind: String,
    val docs: List<SavedDocSpec> = emptyList(),
    val base: String = "",
    val format: String = "zip",
    val level: Int = 1,
    val threads: Int = 0,
    val archiveUriString: String? = null,
    val archiveName: String = "",
    val extractBase: String = "",
    val wrap: Boolean = false,
    val extractAll: Boolean = false,
    val memberPaths: List<String> = emptyList(),
    val tooLargeToRestore: Boolean = false,
    val hadPassword: Boolean = false
)

internal data class SessionSnapshot(
    val stack: List<Pair<String, String>>,
    val clipboardPaths: List<String>,
    val cutting: Boolean,
    val pendingAccess: Boolean,
    val launchedExternal: Boolean,
    val archiveUriString: String?,
    val archiveName: String,
    val archivePrefix: String,
    val archiveProtected: Boolean,
    val pendingAction: PendingActionSpec?
)

internal object SessionStateRules {
    const val MAX_RESTORE_MEMBER_CHARS = 64 * 1024

    fun buildPackPendingAction(
        docs: List<SavedDocSpec>,
        base: String,
        opt: Options,
        hadPassword: Boolean
    ): PendingActionSpec = PendingActionSpec(
        kind = "PACK",
        docs = docs,
        base = base,
        format = opt.format,
        level = opt.level,
        threads = opt.threads,
        hadPassword = hadPassword
    )

    fun buildExtractPendingAction(
        archiveUriString: String?,
        archiveName: String,
        extractBase: String,
        wrap: Boolean,
        allEntries: List<Member>,
        selectedEntries: List<Member>,
        hadPassword: Boolean
    ): PendingActionSpec {
        val isAll = selectedEntries.size == allEntries.size && selectedEntries.toSet() == allEntries.toSet()
        var totalChars = 0
        val paths = if (isAll) emptyList() else selectedEntries.map {
            totalChars += it.path.length
            it.path
        }
        val tooBig = !isAll && totalChars > MAX_RESTORE_MEMBER_CHARS
        return PendingActionSpec(
            kind = "EXTRACT",
            archiveUriString = archiveUriString,
            archiveName = archiveName,
            extractBase = extractBase,
            wrap = wrap,
            extractAll = isAll,
            memberPaths = if (tooBig) emptyList() else paths,
            tooLargeToRestore = tooBig,
            hadPassword = hadPassword
        )
    }

    fun canResumeWithoutRamKey(action: PendingActionSpec): Boolean =
        !action.hadPassword && !action.tooLargeToRestore

    // Pure map serialization used for unit testing without Android Bundle stubs.
    // Passwords are never included in this map or in Bundle state.
    fun toMap(snapshot: SessionSnapshot): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["stackUris"] = snapshot.stack.map { it.first }
        out["stackLabels"] = snapshot.stack.map { it.second }
        out["clipboard"] = snapshot.clipboardPaths
        out["cutting"] = snapshot.cutting
        out["pendingAccess"] = snapshot.pendingAccess
        out["launchedExternal"] = snapshot.launchedExternal
        if (snapshot.archiveUriString != null) {
            out["archiveUri"] = snapshot.archiveUriString
            out["archiveName"] = snapshot.archiveName
            out["archivePrefix"] = snapshot.archivePrefix
            out["archiveProtected"] = snapshot.archiveProtected
        }
        snapshot.pendingAction?.let { pa ->
            val pb = LinkedHashMap<String, Any?>()
            pb["kind"] = pa.kind
            pb["base"] = pa.base
            pb["format"] = pa.format
            pb["level"] = pa.level
            pb["threads"] = pa.threads
            if (pa.archiveUriString != null) pb["archiveUri"] = pa.archiveUriString
            pb["archiveName"] = pa.archiveName
            pb["extractBase"] = pa.extractBase
            pb["wrap"] = pa.wrap
            pb["extractAll"] = pa.extractAll
            pb["tooLarge"] = pa.tooLargeToRestore
            pb["hadPassword"] = pa.hadPassword
            pb["docUris"] = pa.docs.map { it.uriString }
            pb["docPaths"] = pa.docs.map { it.path }
            pb["docBytes"] = pa.docs.map { it.bytes ?: -1L }
            pb["docFolders"] = pa.docs.map { it.folder }
            if (!pa.extractAll && !pa.tooLargeToRestore) {
                pb["memberPaths"] = pa.memberPaths
            }
            out["pendingAction"] = pb
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    fun fromMap(map: Map<String, Any?>): SessionSnapshot {
        val uris = (map["stackUris"] as? List<String>).orEmpty()
        val labels = (map["stackLabels"] as? List<String>).orEmpty()
        val stack = uris.indices.map { i -> uris[i] to (labels.getOrNull(i) ?: "Tệp") }
        val pb = map["pendingAction"] as? Map<String, Any?>
        val pending = pb?.let {
            val docUris = (it["docUris"] as? List<String>).orEmpty()
            val docPaths = (it["docPaths"] as? List<String>).orEmpty()
            val docBytes = (it["docBytes"] as? List<Long>).orEmpty()
            val docFolders = (it["docFolders"] as? List<Boolean>).orEmpty()
            val docs = docUris.indices.mapNotNull { idx ->
                val p = docPaths.getOrNull(idx) ?: return@mapNotNull null
                val b = docBytes.getOrNull(idx)?.takeIf { v -> v >= 0L }
                SavedDocSpec(docUris[idx], p, b, docFolders.getOrNull(idx) ?: false)
            }
            PendingActionSpec(
                kind = (it["kind"] as? String).orEmpty(),
                docs = docs,
                base = (it["base"] as? String).orEmpty(),
                format = (it["format"] as? String) ?: "zip",
                level = (it["level"] as? Int) ?: 1,
                threads = (it["threads"] as? Int) ?: 0,
                archiveUriString = it["archiveUri"] as? String,
                archiveName = (it["archiveName"] as? String).orEmpty(),
                extractBase = (it["extractBase"] as? String).orEmpty(),
                wrap = (it["wrap"] as? Boolean) ?: false,
                extractAll = (it["extractAll"] as? Boolean) ?: false,
                memberPaths = (it["memberPaths"] as? List<String>).orEmpty(),
                tooLargeToRestore = (it["tooLarge"] as? Boolean) ?: false,
                hadPassword = (it["hadPassword"] as? Boolean) ?: false
            )
        }
        return SessionSnapshot(
            stack = stack,
            clipboardPaths = (map["clipboard"] as? List<String>).orEmpty(),
            cutting = (map["cutting"] as? Boolean) ?: false,
            pendingAccess = (map["pendingAccess"] as? Boolean) ?: false,
            launchedExternal = (map["launchedExternal"] as? Boolean) ?: false,
            archiveUriString = map["archiveUri"] as? String,
            archiveName = (map["archiveName"] as? String).orEmpty(),
            archivePrefix = (map["archivePrefix"] as? String).orEmpty(),
            archiveProtected = (map["archiveProtected"] as? Boolean) ?: false,
            pendingAction = pending
        )
    }
}

internal fun writeSessionBundle(out: Bundle, snapshot: SessionSnapshot) {
    out.putStringArrayList("stackUris", ArrayList(snapshot.stack.map { it.first }))
    out.putStringArrayList("stackLabels", ArrayList(snapshot.stack.map { it.second }))
    out.putStringArrayList("clipboard", ArrayList(snapshot.clipboardPaths))
    out.putBoolean("cutting", snapshot.cutting)
    out.putBoolean("pendingAccess", snapshot.pendingAccess)
    out.putBoolean("launchedExternal", snapshot.launchedExternal)
    if (snapshot.archiveUriString != null) {
        out.putString("archiveUri", snapshot.archiveUriString)
        out.putString("archiveName", snapshot.archiveName)
        out.putString("archivePrefix", snapshot.archivePrefix)
        // Never save archive password into Bundle.
        out.putBoolean("archiveProtected", snapshot.archiveProtected)
    }
    snapshot.pendingAction?.let { pa ->
        val pb = Bundle().apply {
            putString("kind", pa.kind)
            putString("base", pa.base)
            putString("format", pa.format)
            putInt("level", pa.level)
            putInt("threads", pa.threads)
            pa.archiveUriString?.let { putString("archiveUri", it) }
            putString("archiveName", pa.archiveName)
            putString("extractBase", pa.extractBase)
            putBoolean("wrap", pa.wrap)
            putBoolean("extractAll", pa.extractAll)
            putBoolean("tooLarge", pa.tooLargeToRestore)
            // Never save task password into Bundle.
            putBoolean("hadPassword", pa.hadPassword)
            putStringArrayList("docUris", ArrayList(pa.docs.map { it.uriString }))
            putStringArrayList("docPaths", ArrayList(pa.docs.map { it.path }))
            putLongArray("docBytes", pa.docs.map { it.bytes ?: -1L }.toLongArray())
            putBooleanArray("docFolders", pa.docs.map { it.folder }.toBooleanArray())
            if (!pa.extractAll && !pa.tooLargeToRestore) {
                putStringArrayList("memberPaths", ArrayList(pa.memberPaths))
            }
        }
        out.putBundle("pendingAction", pb)
    }
}

internal fun readSessionBundle(state: Bundle): SessionSnapshot {
    val stackUris = state.getStringArrayList("stackUris").orEmpty()
    val stackLabels = state.getStringArrayList("stackLabels").orEmpty()
    val stack = stackUris.indices.mapNotNull { i ->
        val valid = runCatching { Uri.parse(stackUris[i]) }.getOrNull() ?: return@mapNotNull null
        valid.toString() to (stackLabels.getOrNull(i) ?: "Tệp")
    }
    val pb = state.getBundle("pendingAction")
    val pending = pb?.let {
        val docUris = it.getStringArrayList("docUris").orEmpty()
        val docPaths = it.getStringArrayList("docPaths").orEmpty()
        val docBytes = it.getLongArray("docBytes") ?: LongArray(0)
        val docFolders = it.getBooleanArray("docFolders") ?: BooleanArray(0)
        val docs = docUris.indices.mapNotNull { idx ->
            val u = runCatching { Uri.parse(docUris[idx]) }.getOrNull() ?: return@mapNotNull null
            val p = docPaths.getOrNull(idx) ?: return@mapNotNull null
            val b = docBytes.getOrNull(idx)?.takeIf { v -> v >= 0L }
            SavedDocSpec(u.toString(), p, b, docFolders.getOrNull(idx) ?: false)
        }
        PendingActionSpec(
            kind = it.getString("kind").orEmpty(),
            docs = docs,
            base = it.getString("base").orEmpty(),
            format = it.getString("format") ?: "zip",
            level = it.getInt("level", 1),
            threads = it.getInt("threads", 0),
            archiveUriString = it.getString("archiveUri")?.let { raw ->
                runCatching { Uri.parse(raw).toString() }.getOrNull()
            },
            archiveName = it.getString("archiveName").orEmpty(),
            extractBase = it.getString("extractBase").orEmpty(),
            wrap = it.getBoolean("wrap", false),
            extractAll = it.getBoolean("extractAll", false),
            memberPaths = it.getStringArrayList("memberPaths").orEmpty(),
            tooLargeToRestore = it.getBoolean("tooLarge", false),
            hadPassword = it.getBoolean("hadPassword", false)
        )
    }
    return SessionSnapshot(
        stack = stack,
        clipboardPaths = state.getStringArrayList("clipboard").orEmpty(),
        cutting = state.getBoolean("cutting", false),
        pendingAccess = state.getBoolean("pendingAccess", false),
        launchedExternal = state.getBoolean("launchedExternal", false),
        archiveUriString = state.getString("archiveUri")?.let { raw ->
            runCatching { Uri.parse(raw).toString() }.getOrNull()
        },
        archiveName = state.getString("archiveName").orEmpty(),
        archivePrefix = state.getString("archivePrefix").orEmpty(),
        archiveProtected = state.getBoolean("archiveProtected", false),
        pendingAction = pending
    )
}

internal fun SavedDocSpec.toInputDoc(): InputDoc =
    InputDoc(Uri.parse(uriString), path, bytes, folder)

internal fun InputDoc.toSavedSpec(): SavedDocSpec =
    SavedDocSpec(uri.toString(), path, bytes, folder)
