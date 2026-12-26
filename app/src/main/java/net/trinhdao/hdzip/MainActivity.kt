package net.trinhdao.hdzip

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class MainActivity : Activity() {
    companion object {
        private val cleanedOrphans = AtomicBoolean(false)
    }

    private val prefs by lazy { getSharedPreferences("files", MODE_PRIVATE) }
    private val ui by lazy { UiKit(this, prefs) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val uiBg = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hdzip-ui-bg").apply { isDaemon = true }
    }
    private val dialogs by lazy { AppDialogs(ui, uiBg, ::postUi) }
    private val refreshGen = AtomicLong(0)
    private var filterTask: Runnable? = null
    private var suppressFilter = false

    private val stack = mutableListOf<Pair<Uri, String>>()
    private var archive: Opened? = null
    private var archiveDoc: InputDoc? = null
    private var archiveIndex: Map<String, List<Row>> = emptyMap()
    private var archiveName = ""
    private var prefix = ""
    private var secret = charArrayOf()
    private val selection = linkedSetOf<String>()
    private val current get() = stack.lastOrNull()?.first
    private var disk = listOf<Row>()
    private var shown = listOf<Row>()
    private var sorting = 0
    private var grid = false
    private var hidden = false
    private var clipboard = listOf<File>()
    private var cutting = false
    private var pendingAccess = false
    private var launchedExternal = false
    private var needsStackReload = false

    private lateinit var toolbar: LinearLayout
    private lateinit var label: TextView
    private lateinit var list: GridView
    private lateinit var parentButton: TextView
    private lateinit var layoutButton: TextView
    private lateinit var empty: LinearLayout
    private lateinit var filter: EditText
    private lateinit var plus: TextView
    private lateinit var bottom: LinearLayout
    private lateinit var blocker: View

    private var pendingTarget: ((Uri?) -> Unit)? = null
    private var pendingAction: PendingActionSpec? = null
    private var pendingSecret: CharArray? = null
    private var pendingExtractEntries: List<Member>? = null
    private var busy = false
    @Volatile private var stop = false
    private var meter: ProgressBar? = null
    private var message: TextView? = null
    private var backCallback: Any? = null
    private var backRegistered = false

    private val localMode get() = current?.scheme == "file"

    private val storage by lazy {
        Storage(this, cacheDir, File(applicationInfo.nativeLibraryDir, "lib7zz.so"), { stop }) { stage, bytes, total, ms ->
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val pct = if (total != null && total > 0) (bytes * 100.0 / total).toInt().coerceIn(0, 100) else null
                meter?.isIndeterminate = pct == null
                if (pct != null) meter?.progress = pct
                val speed = if (ms > 0) (bytes * 1000.0 / ms).toLong() else 0L
                val eta = if (speed > 0 && total != null && total > bytes) " · ~${(total - bytes) / speed}s" else ""
                message?.text = stage + (pct?.let { "  $it%" } ?: "") +
                    if (speed > 0) "\n${formatSize(bytes)} · ${formatSize(speed)}/s$eta" else ""
            }
        }
    }

    private fun postUi(block: () -> Unit) {
        uiHandler.post { if (ui.isAlive()) block() }
    }

    private fun allAccess() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun shouldInterceptBack(): Boolean =
        busy || selection.isNotEmpty() || (::filter.isInitialized && filter.visibility == View.VISIBLE) ||
            prefix.isNotEmpty() || archive != null || stack.size > 1

    private fun syncBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val need = shouldInterceptBack()
        if (need && !backRegistered) {
            val cb = backCallback as? android.window.OnBackInvokedCallback
                ?: android.window.OnBackInvokedCallback { if (!busy) up() }.also { backCallback = it }
            runCatching {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    cb
                )
                backRegistered = true
            }
        } else if (!need && backRegistered) {
            val cb = backCallback as? android.window.OnBackInvokedCallback ?: return
            runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
            backRegistered = false
        }
    }

    private fun selectedRows(): List<Row> {
        if (selection.isEmpty()) return emptyList()
        val byKey = shown.associateBy { it.key }
        return selection.mapNotNull { byKey[it] }
    }

    private fun selectedFiles(rows: List<Row>) = rows.map { File(requireNotNull(it.doc!!.uri.path)) }

    private fun requestStorage() {
        if (busy) return
        pendingAccess = true
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }.recoverCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.onFailure {
                pendingAccess = false
                ui.toast("Hãy bật quyền quản lý tất cả tệp cho HDZip trong Cài đặt")
            }
        } else {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                10
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingAccess && Build.VERSION.SDK_INT >= 30) finishAccess()
        if (localMode && !allAccess() && !busy) {
            release()
            stack.clear()
            disk = emptyList()
            clipboard = emptyList()
            reset()
        } else if (needsStackReload && !busy && pendingAction == null && archive == null && stack.isNotEmpty()) {
            needsStackReload = false
            if (!localMode || allAccess()) loadDisk(stack.toList())
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 10) finishAccess()
    }

    private fun finishAccess() {
        pendingAccess = false
        if (allAccess()) navigateRoot() else ui.toast("Chưa cấp quyền. Bạn vẫn có thể dùng bộ chọn Android.")
    }

    private fun chooseFolder(code: Int = 1) {
        if (busy) return
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), code)
    }

    private fun external(multi: Boolean) {
        if (busy) return
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multi)
            },
            if (multi) 4 else 3
        )
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        val openDoc = archiveDoc
        val snapshot = SessionSnapshot(
            stack = stack.map { it.first.toString() to it.second },
            clipboardPaths = clipboard.map { it.path },
            cutting = cutting,
            pendingAccess = pendingAccess,
            launchedExternal = launchedExternal,
            archiveUriString = if (archive != null && openDoc != null) openDoc.uri.toString() else null,
            archiveName = archiveName,
            archivePrefix = prefix,
            archiveProtected = secret.isNotEmpty(),
            pendingAction = pendingAction
        )
        writeSessionBundle(out, snapshot)
    }

    override fun onCreate(state: Bundle?) {
        setTheme(if (ui.dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        if (cleanedOrphans.compareAndSet(false, true)) {
            val cache = cacheDir
            uiBg.execute { Storage.cleanOrphanCache(cache) }
        }
        sorting = prefs.getInt("order", 0)
        grid = prefs.getBoolean("grid", false)
        hidden = prefs.getBoolean("hidden", false)

        buildLayout()
        if (state != null) {
            restoreState(state)
            return
        }
        refresh()
        if (intent.action in listOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            launchedExternal = true
            receiveFiles()
            return
        }
        loadDefaultLocation()
    }

    private fun buildLayout() = with(ui) {
        val outer = FrameLayout(this@MainActivity).apply { setBackgroundColor(bg) }
        val root = box(true).apply { setBackgroundColor(bg) }
        val topBarWrap = box(true).apply { setBackgroundColor(navy) }
        toolbar = box()
        topBarWrap.addView(toolbar, -1, dp(62))
        root.addView(topBarWrap, -1, -2)

        filter = EditText(this@MainActivity).apply {
            setBackgroundColor(bg)
            setTextColor(ink)
            setHintTextColor(muted)
            hint = "Tìm trong thư mục"
            setSingleLine()
            setPadding(dp(18), 0, dp(16), 0)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            visibility = View.GONE
        }
        root.addView(filter, -1, dp(48))

        val strip = box().apply { setPadding(dp(15), 0, dp(8), 0); setBackgroundColor(bg) }
        parentButton = action("↑", green) { up() }.apply { textSize = 23f; contentDescription = "Lên một cấp" }
        strip.addView(parentButton, dp(44), -1)
        label = text("", 12, muted)
        strip.fill(label)
        strip.addView(action("Sắp xếp ▾") { sortMenu(label.parent as View) })
        layoutButton = action("", green) {
            if (busy) return@action
            grid = !grid
            prefs.edit().putBoolean("grid", grid).apply()
            list.numColumns = if (grid) GridView.AUTO_FIT else 1
            refresh()
        }.apply { textSize = 21f }
        strip.addView(layoutButton, dp(44), -1)
        root.addView(strip, -1, dp(48))

        val frame = FrameLayout(this@MainActivity).apply { setBackgroundColor(bg) }
        list = GridView(this@MainActivity).apply {
            columnWidth = dp(148)
            numColumns = if (grid) GridView.AUTO_FIT else 1
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(0, 0, 0, dp(84))
            clipToPadding = false
            adapter = createRowAdapter(
                getRows = { shown },
                isGrid = { grid },
                isSelected = { it.key in selection },
                hasSelection = { selection.isNotEmpty() },
                onOpen = { open(it) },
                onToggle = { toggle(it) },
                onHold = { row ->
                    if (!busy) actions(if (row.key in selection) selectedRows() else listOf(row))
                }
            )
        }
        frame.addView(list)
        empty = box(true).apply { gravity = Gravity.CENTER; setPadding(dp(24), 0, dp(24), dp(24)) }
        frame.addView(ScrollView(this@MainActivity).apply { isFillViewport = true; addView(empty) })
        plus = action("＋", white) { addMenu() }.apply {
            textSize = 27f
            contentDescription = "Thêm"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(0, 131, 99)) }
            elevation = dp(5).toFloat()
        }
        frame.addView(
            plus,
            FrameLayout.LayoutParams(dp(58), dp(58), Gravity.END or Gravity.BOTTOM).apply {
                bottomMargin = dp(20)
                rightMargin = dp(18)
            }
        )
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        bottom = box().apply { setBackgroundColor(navy) }
        root.addView(bottom, -1, dp(56))

        blocker = View(this@MainActivity).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }
        outer.addView(root, FrameLayout.LayoutParams(-1, -1))
        outer.addView(blocker, FrameLayout.LayoutParams(-1, -1))
        setContentView(outer)
        applyEdgeToEdge(topBarWrap, root)

        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressFilter) return
                filterTask?.let { uiHandler.removeCallbacks(it) }
                val task = Runnable { refresh() }
                filterTask = task
                uiHandler.postDelayed(task, 150)
            }
        })
    }

    private fun restoreState(state: Bundle) {
        val snapshot = readSessionBundle(state)
        for ((uriStr, lbl) in snapshot.stack) {
            stack.add(Uri.parse(uriStr) to lbl)
        }
        clipboard = snapshot.clipboardPaths.map { File(it) }
        cutting = snapshot.cutting
        pendingAccess = snapshot.pendingAccess
        launchedExternal = snapshot.launchedExternal
        pendingAction = snapshot.pendingAction
        refresh()
        if (pendingAction != null) {
            // Wait for onActivityResult(2, ...) without setting busy=true in onCreate.
            needsStackReload = stack.isNotEmpty()
            return
        }
        val savedArchiveUri = snapshot.archiveUriString?.let { Uri.parse(it) }
        if (savedArchiveUri != null) {
            if (snapshot.archiveProtected) {
                ui.toast("Phiên đã được tải lại vì lý do bảo mật, mật khẩu đã bị xóa. Hãy mở lại tệp nén.")
                if (stack.isNotEmpty() && (!localMode || allAccess())) loadDisk(stack.toList())
                else if (launchedExternal) finish()
            } else {
                reopenArchive(savedArchiveUri, snapshot.archiveName, snapshot.archivePrefix)
            }
            return
        }
        if (stack.isNotEmpty() && (!localMode || allAccess())) loadDisk(stack.toList())
    }

    private fun loadDefaultLocation() {
        if (allAccess()) {
            val rawLast = prefs.getString("lastDir", null)
            uiBg.execute {
                val target = rawLast?.let { File(it) }?.takeIf {
                    it.isDirectory && it.canRead() && runCatching { storage.local.checked(it, true) }.isSuccess
                }
                postUi { if (!busy && current == null && archive == null) navigate(target) }
            }
        } else if (prefs.getBoolean("preferTree", false)) {
            prefs.getString("root", null)?.let { raw ->
                val tree = Uri.parse(raw)
                if (contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) {
                    mount(tree)
                }
            }
        }
    }

    private fun recoverAfterExternalFailure() {
        if (isDestroyed || isFinishing) return
        if (archive != null) return
        if (stack.isNotEmpty()) {
            if (!localMode || allAccess()) loadDisk(stack.toList())
            return
        }
        if (launchedExternal) {
            finish()
            return
        }
        loadDefaultLocation()
    }

    private fun receiveFiles() {
        val incoming = intent
        val view = incoming.action == Intent.ACTION_VIEW
        val quick = incoming.component?.className == "$packageName.QuickExtract"
        val uris = runCatching {
            val items = linkedSetOf<Uri>()
            if (view) items.add(requireNotNull(incoming.data))
            else {
                if (incoming.action == Intent.ACTION_SEND_MULTIPLE) {
                    IntentCompat.getParcelableArrayListExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.let { items.addAll(it) }
                } else {
                    IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.let { items.add(it) }
                }
                if (items.isEmpty()) incoming.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { items.add(it) }
                }
            }
            require(items.isNotEmpty() && items.size <= ZipCore.MAX_ITEMS)
            for (uri in items) {
                require(
                    uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
                        !uri.authority?.substringAfterLast('@').equals("$packageName.files", ignoreCase = true)
                )
                require(
                    checkUriPermission(
                        uri,
                        android.os.Process.myPid(),
                        android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                )
            }
            items.toList()
        }.getOrElse {
            ui.toast("Hãy chia sẻ tệp kèm quyền đọc hoặc mở tệp trong HDZip.")
            recoverAfterExternalFailure()
            return
        }
        // A new standard activity handles each incoming request. Never trust a supplied output path.
        setIntent(Intent(Intent.ACTION_MAIN))
        job(
            "Đọc tệp được gửi",
            { uris.map { storage.checkCancelled(); storage.info(it) } },
            failure = {
                ui.toast(formatUserError(it, "Không đọc được tệp được gửi"))
                recoverAfterExternalFailure()
            },
            onCancel = { recoverAfterExternalFailure() }
        ) { docs ->
            if (view) openArchive(docs.single(), quick) else pack(docs)
        }
    }

    private fun navigateRoot() = navigate(null)

    private fun navigate(dir: File?) {
        if (busy) return
        job(
            "Đọc thư mục",
            {
                val root = storage.local.root
                val target = if (dir == null) root else storage.local.checked(dir, true)
                val chain = generateSequence(target) { if (it == root) null else it.parentFile }.toList().asReversed()
                    .map { Uri.fromFile(it) to if (it == root) "Bộ nhớ máy" else it.name }
                chain to storage.browse(chain.last().first)
            },
            failure = { ui.toast(formatUserError(it, "Không mở được đường dẫn")) }
        ) { (chain, result) ->
            stack.clear()
            stack.addAll(chain)
            if (localMode) prefs.edit().putBoolean("preferTree", false).putString("lastDir", current!!.path).apply()
            disk = result.map { (d, time) -> Row(d.path, d.folder, d.bytes, time, d) }
            reset()
        }
    }

    private fun publicUri(doc: InputDoc): Uri = if (doc.uri.scheme == "file") {
        val f = storage.file(doc.uri)
        requireUser(f.isFile) { "Không thể chia sẻ thư mục" }
        FileProvider.getUriForFile(this, "$packageName.files", f)
    } else doc.uri

    private fun share(doc: InputDoc) {
        uiBg.execute {
            val prepared = runCatching {
                val uri = publicUri(doc)
                val mime = when (doc.path.substringAfterLast('.').lowercase()) {
                    "zip" -> "application/zip"
                    "7z" -> "application/x-7z-compressed"
                    "tar" -> "application/x-tar"
                    "gz" -> "application/gzip"
                    "bz2" -> "application/x-bzip2"
                    "xz" -> "application/x-xz"
                    "zst", "tzst" -> "application/zstd"
                    else -> contentResolver.getType(uri) ?: "application/octet-stream"
                }
                uri to mime
            }
            postUi {
                prepared.onSuccess { (uri, mime) ->
                    runCatching {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri(doc.path, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(send, "Chia sẻ tệp nén"))
                    }.onFailure { ui.toast("Không thể chia sẻ tệp này") }
                }.onFailure { ui.toast(formatUserError(it, "Không thể chia sẻ tệp này")) }
            }
        }
    }

    private fun showFolder(folder: Uri) {
        if (busy) return
        if (folder.scheme == "file") {
            val pathStr = folder.path
            if (pathStr != null) navigate(File(pathStr)) else navigateRoot()
        } else {
            val entry = folder to DocumentsContract.getDocumentId(folder)
                .substringAfterLast('/').substringAfterLast(':').ifBlank { "Kết quả" }
            val i = stack.indexOfLast { it.first == folder }
            loadDisk(if (i >= 0) stack.take(i + 1) else listOf(entry))
        }
    }

    private fun completed(saved: Saved, unpacked: Boolean = false, source: SourceStamp? = null) {
        val sourceName = archiveName
        release()
        reset()
        dialogs.showCompleted(
            saved = saved,
            sourceName = sourceName,
            unpacked = unpacked,
            source = source,
            onOpenRow = { open(it) },
            onShare = { share(it) },
            onOpenFolder = { showFolder(it) },
            onDeleteOriginal = { stamp ->
                job(
                    "Xóa tệp nén gốc",
                    { stamp.removeOriginal(storage.local) },
                    failure = { ui.toast(formatUserError(it, "Không xóa được tệp gốc")); reload() },
                    onCancel = { reload() }
                ) { reload() }
            },
            onReload = { reload() }
        )
    }

    private fun sortMenu(v: View) {
        if (busy) return
        ui.showMenu(
            v,
            listOf("Tên A → Z", "Mới nhất", "Dung lượng lớn nhất").mapIndexed { i, s ->
                s to { sorting = i; prefs.edit().putInt("order", i).apply(); refresh() }
            }
        ) { busy }
    }

    private fun rows(): List<Row> = if (archive != null) archiveIndex[prefix].orEmpty() else disk

    private fun refresh() = with(ui) {
        val gen = refreshGen.incrementAndGet()
        val q = filter.text.toString()
        val baseRows = rows()
        val inside = archive != null
        val showHidden = hidden
        val sortMode = sorting
        val showFree = localMode && !inside
        val noRoot = current == null && !inside
        val isGrid = grid
        uiBg.execute {
            val sorted = filterAndSortRows(baseRows, q, inside, showHidden, sortMode)
            val keys = HashSet<String>(sorted.size)
            for (r in sorted) keys.add(r.key)
            val freeBytes = if (showFree) runCatching { storage.local.root.usableSpace }.getOrNull() else null
            postUi {
                if (gen != refreshGen.get()) return@postUi
                if (selection.isNotEmpty()) selection.retainAll(keys)
                shown = sorted
                val free = if (freeBytes != null) "  ·  Trống " + formatSize(freeBytes) else ""
                label.text = "${shown.size} mục$free"
                layoutButton.text = if (isGrid) "☰" else "⊞"
                layoutButton.contentDescription = if (isGrid) "Danh sách" else "Lưới"
                empty.removeAllViews()
                (empty.parent as View).visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
                if (shown.isEmpty()) {
                    if (noRoot) {
                        empty.addView(text("Duyệt bộ nhớ máy", 19, ink, true).apply { gravity = Gravity.CENTER }, -1, dp(44))
                        empty.addView(text("Cho phép HDZip quản lý tệp để mở Download, nén và di chuyển tệp giữa các thư mục.", 14, muted).apply {
                            setSingleLine(false); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(16))
                        }, -1, -2)
                        empty.addView(action("Cấp quyền quản lý tệp", white) { requestStorage() }.apply {
                            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.rgb(0, 126, 94)) }
                        }, -1, dp(50))
                        empty.addView(action("Chỉ chọn một thư mục") { chooseFolder() }, -1, dp(48))
                        empty.addView(action("Mở tệp nén") { external(false) }, -1, dp(54))
                        empty.addView(action("Nén tệp") { external(true) }, -1, dp(48))
                    } else {
                        empty.addView(
                            text(if (q.trim().isEmpty()) "Thư mục trống" else "Không tìm thấy", 16, muted).apply { gravity = Gravity.CENTER },
                            -1,
                            -2
                        )
                    }
                }
                controls()
                list.setSelection(0)
            }
        }
    }

    private fun controls(): Unit = with(ui) {
        val picking = selection.isNotEmpty()
        val inside = archive != null
        parentButton.visibility = if (!picking && (inside || stack.size > 1)) View.VISIBLE else View.GONE
        toolbar.removeAllViews()
        tool(toolbar, if (picking) "×" else if (inside) "←" else "☰", "Điều hướng") {
            if (picking || inside) up() else locations(it)
        }
        val col = box(true)
        val titleView = text(
            when {
                picking -> "Đã chọn ${selection.size}"
                inside -> prefix.trimEnd('/').substringAfterLast('/').ifEmpty { archiveName }
                else -> stack.lastOrNull()?.second ?: "HDZip"
            },
            18,
            white,
            true
        )
        val pathView = text(
            when {
                inside -> "Kho nén  /  $archiveName/" + prefix
                localMode -> current!!.path.orEmpty()
                stack.isEmpty() -> "Trên thiết bị"
                else -> stack.joinToString("  /  ") { it.second }
            },
            12,
            Color.rgb(186, 211, 227)
        ).apply { ellipsize = TextUtils.TruncateAt.START }
        col.addView(titleView, -1, -2)
        col.addView(pathView, -1, -2)
        toolbar.fill(col)
        if (picking) {
            tool(toolbar, "☑", "Chọn tất cả") { if (!busy) { selection.addAll(shown.map { it.key }); controls() } }
            if (localMode && !inside) toolbar.addView(
                ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_delete)
                    contentDescription = "Xóa mục đã chọn"
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    setOnClickListener { confirmDelete(selectedFiles(selectedRows())) }
                },
                dp(46),
                dp(48)
            )
        } else {
            val search = ImageView(this@MainActivity).apply {
                setImageResource(android.R.drawable.ic_menu_search)
                setColorFilter(white)
                contentDescription = "Tìm kiếm"
                setPadding(dp(9), dp(9), dp(9), dp(9))
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    if (filter.visibility == View.VISIBLE) hideFilter()
                    else {
                        filter.visibility = View.VISIBLE
                        filter.requestFocus()
                        syncBackCallback()
                        filter.post { getSystemService(InputMethodManager::class.java)?.showSoftInput(filter, 1) }
                    }
                }
            }
            toolbar.addView(search, dp(46), dp(46))
        }
        tool(toolbar, "⋮", "Tùy chọn") { if (picking) actions(selectedRows()) else places(it) }
        plus.visibility = if (!picking && !inside && current != null) View.VISIBLE else View.GONE
        bottom.removeAllViews()
        bottom.visibility = if (picking || inside || localMode && clipboard.isNotEmpty()) View.VISIBLE else View.GONE
        if (inside) {
            bottom.fill(action(if (picking) "Giải nén đã chọn" else "Giải nén tất cả", white) {
                extract(if (picking) selectedRows().flatMap { it.members } else archive!!.entries)
            })
        } else if (picking) {
            val picked = selectedRows()
            if (localMode) {
                bottom.fill(action("Sao chép", white) { clip(picked, false) })
                bottom.fill(action("Cắt", white) { clip(picked, true) })
            }
            val one = picked.singleOrNull()
            if (one != null && one.archive) bottom.fill(action("Giải nén", white) { openArchive(one.doc!!, true) })
            else bottom.fill(action("Nén", white) { pack(picked.mapNotNull { it.doc }) })
        } else if (localMode && clipboard.isNotEmpty()) {
            bottom.fill(action("Hủy", white) { if (!busy) { clipboard = emptyList(); controls() } })
            bottom.fill(action("Dán (${clipboard.size})", white) { paste() })
        }
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        syncBackCallback()
    }

    private fun places(v: View) {
        if (busy) return
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (archive != null) items.add("Đóng tệp nén" to { closeArchive() })
        else {
            if (current != null) {
                items.add("Tạo thư mục" to { createFolder() })
                if (shown.isNotEmpty()) items.add("Chọn tất cả" to { selection.addAll(shown.map { it.key }); controls() })
                if (localMode && clipboard.isNotEmpty()) items.add("Dán" to { paste() })
                items.add((if (hidden) "Ẩn tệp ẩn" else "Hiện tệp ẩn") to {
                    hidden = !hidden; prefs.edit().putBoolean("hidden", hidden).apply(); refresh()
                })
            }
            items.add("Giao diện" to {
                dialogs.showThemePicker(prefs.getInt("theme", 0)) { i ->
                    prefs.edit().putInt("theme", i).apply()
                    recreate()
                }
            })
            items.add("Chọn thư mục Android" to { chooseFolder() })
            items.add("Mở tệp nén" to { external(false) })
            items.add("Nén tệp" to { external(true) })
            items.add("Nén thư mục" to { chooseFolder(5) })
            if (current != null) items.add("Làm mới" to { loadDisk(stack.toList()) })
        }
        items.add("Giới thiệu HDZip" to { dialogs.showAbout() })
        ui.showMenu(v, items) { busy }
    }

    private fun locations(anchor: View) {
        if (busy) return
        val access = allAccess()
        val favPaths = if (access) favorites().sorted() else emptyList()
        uiBg.execute {
            val items = mutableListOf<Pair<String, () -> Unit>>()
            if (access) {
                val root = storage.local.root
                items.add("Bộ nhớ máy" to { navigateRoot() })
                for (name in listOf("Download", "Documents", "DCIM", "Movies", "Music", "Pictures")) {
                    val dir = File(root, name)
                    if (dir.isDirectory) items.add(name to { navigate(dir) })
                }
                for (path in favPaths) {
                    val dir = File(path)
                    val exists = dir.isDirectory
                    items.add("★ " + dir.name to {
                        if (exists) navigate(dir) else {
                            favorite(dir, false)
                            ui.toast("Thư mục không còn tồn tại")
                        }
                    })
                }
            } else items.add("Cấp quyền quản lý tệp" to { requestStorage() })
            items.add("Chọn thư mục Android" to { chooseFolder() })
            postUi {
                if (!busy && anchor.isAttachedToWindow) ui.showMenu(anchor, items) { busy }
            }
        }
    }

    private fun favorites() = prefs.getStringSet("favorites", null).orEmpty().toMutableSet()

    private fun favorite(dir: File, add: Boolean) {
        val paths = favorites()
        if (add) paths.add(dir.path) else paths.remove(dir.path)
        prefs.edit().putStringSet("favorites", paths).apply()
    }

    private fun listDestinationSubdirs(target: File): List<InputDoc> {
        val checked = storage.local.checked(target, true)
        return storage.browse(Uri.fromFile(checked)).map { it.first }
            .filter { it.folder && (hidden || !it.path.startsWith(".")) }
            .sortedBy { it.path.lowercase() }
    }

    private fun syncCurrentDirIfShowing(parentDir: File) {
        if (archive != null || !localMode) return
        val curUri = current ?: return
        val curPath = curUri.path ?: return
        val same = runCatching { File(curPath).canonicalFile == parentDir.canonicalFile }.getOrDefault(false)
        if (!same) return
        uiBg.execute {
            val browsed = runCatching { storage.browse(curUri) }.getOrNull() ?: return@execute
            postUi {
                if (archive == null && current == curUri) {
                    disk = browsed.map { (d, time) -> Row(d.path, d.folder, d.bytes, time, d) }
                    refresh()
                }
            }
        }
    }

    private fun destination(dir: File?) {
        job("Chọn nơi lưu", {
            val root = storage.local.root
            val target = if (dir == null) root else storage.local.checked(dir, true)
            Triple(root, target, listDestinationSubdirs(target))
        }) { (root, target, dirs) ->
            dialogs.showDestination(
                root = root,
                initialTarget = target,
                initialDirs = dirs,
                loadDirs = { listDestinationSubdirs(it) },
                createFolderIn = { parentDir, rawName ->
                    val created = storage.local.createFolder(parentDir, rawName)
                    created to listDestinationSubdirs(created)
                },
                onFolderCreated = { syncCurrentDirIfShowing(it) },
                onPickAndroid = { chooseFolder(2) },
                onSelect = { uri ->
                    val cb = pendingTarget; pendingTarget = null; cb?.invoke(uri)
                },
                onCancel = {
                    val cb = pendingTarget; pendingTarget = null; cb?.invoke(null)
                }
            )
        }
    }

    private fun createFolder() {
        if (busy) return
        dialogs.showCreateFolder { n ->
            val dir = current!!
            job("Tạo thư mục", { storage.mkdir(dir, n) }) { reload() }
        }
    }

    private fun addMenu() {
        if (busy) return
        ui.showMenu(
            plus,
            listOf(
                "Tạo thư mục" to { createFolder() },
                "Tạo tệp nén" to { external(true) },
                "Nén thư mục" to { chooseFolder(5) }
            )
        ) { busy }
    }

    private fun clip(rows: List<Row>, move: Boolean) {
        if (busy) return
        clipboard = selectedFiles(rows)
        cutting = move
        selection.clear()
        controls()
        ui.toast("Mở thư mục đích rồi chọn Dán")
    }

    private fun paste() {
        if (busy) return
        val src = clipboard
        val move = cutting
        val dest = current!!
        job(if (move) "Di chuyển" else "Sao chép", { storage.transfer(src, storage.file(dest), move) }, onCancel = { reload() }) {
            clipboard = emptyList()
            ui.toast(if (move) "Đã di chuyển ${src.size} mục" else "Đã sao chép ${src.size} mục")
            reload()
        }
    }

    private fun confirmDelete(files: List<File>) {
        if (busy || files.isEmpty()) return
        dialogs.showConfirmDelete(files) {
            job(
                "Đang xóa",
                { storage.local.deleteAll(files) },
                failure = { ui.toast(formatUserError(it, "Không xóa được")); reload() },
                onCancel = { reload() }
            ) { reload() }
        }
    }

    private fun rename(file: File) {
        if (busy) return
        dialogs.showRename(file) { name ->
            if (name != file.name) job("Đổi tên", { storage.local.rename(file, name) }) { dest ->
                if (file.path in favorites()) {
                    favorite(file, false)
                    favorite(dest, true)
                }
                reload()
            }
        }
    }

    private fun quick(rows: List<Row>, format: String) {
        if (busy) return
        val docs = rows.map { it.doc!! }
        val dest = current!!
        val one = docs.singleOrNull()
        val name = when {
            one == null -> if (localMode && stack.size == 1) "HDZip" else stack.last().second
            one.folder -> one.path
            else -> Options.stem(one.path)
        }
        val level = if (docs.all { !it.folder && Options.store(it.path) }) 0 else 3
        job("Nén $name.$format", { storage.pack(docs, dest, name, Options(format, level), charArrayOf()) }) {
            completed(it)
        }
    }

    private fun actions(rows: List<Row>) {
        if (rows.isEmpty() || busy) return
        val one = rows.singleOrNull()
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (one != null && (one.dir || one.doc != null)) items.add("Mở" to { open(one) })
        if (archive != null) {
            items.add("Giải nén…" to { extract(rows.flatMap { it.members }) })
        } else {
            if (one != null && one.archive) items.add("Giải nén…" to { openArchive(one.doc!!, true) })
            items.add("Nén nhanh ZIP" to { quick(rows, "zip") })
            items.add("Nén nhanh 7Z" to { quick(rows, "7z") })
            items.add("Nén…" to { pack(rows.map { it.doc!! }) })
            if (localMode) {
                val files = selectedFiles(rows)
                items.add("Sao chép" to { clip(rows, false) })
                items.add("Cắt" to { clip(rows, true) })
                if (clipboard.isNotEmpty()) items.add("Dán tại đây" to { paste() })
                if (one != null) {
                    val file = files.single()
                    items.add("Đổi tên" to { rename(file) })
                    if (one.dir) {
                        val add = file.path !in favorites()
                        items.add((if (add) "Thêm vào yêu thích" else "Bỏ yêu thích") to {
                            favorite(file, add)
                            ui.toast(if (add) "Đã thêm vào ☰" else "Đã bỏ yêu thích")
                        })
                    }
                }
                items.add("Xóa…" to { confirmDelete(files) })
            }
        }
        if (one != null) {
            items.add("Thông tin" to { dialogs.showInfo(dialogs.formatInfoDetails(one, localMode && archive == null)) })
            items.add((if (one.key in selection) "Bỏ chọn" else "Chọn") to { toggle(one) })
        }
        if (selection.isNotEmpty() && selection.size < shown.size) {
            items.add("Chọn tất cả" to { if (!busy) { selection.addAll(shown.map { it.key }); controls() } })
        }
        dialogs.showActionsSheet(one?.name ?: "${rows.size} mục", items)
    }

    private fun toggle(row: Row) {
        if (busy) return
        if (!selection.add(row.key)) selection.remove(row.key)
        controls()
    }

    private fun hideFilter() {
        filterTask?.let { uiHandler.removeCallbacks(it); filterTask = null }
        filter.visibility = View.GONE
        suppressFilter = true
        try { filter.setText("") } finally { suppressFilter = false }
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(filter.windowToken, 0)
        syncBackCallback()
    }

    private fun reset() {
        selection.clear()
        hideFilter()
        refresh()
    }

    private fun open(r: Row) {
        if (busy) return
        val d = r.doc
        when {
            d == null && r.dir -> { prefix += r.name + "/"; reset() }
            d == null -> extract(r.members)
            r.dir -> loadDisk(stack + (d.uri to r.name))
            r.archive -> openArchive(d)
            else -> {
                val extMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(r.name.substringAfterLast('.', "").lowercase())
                uiBg.execute {
                    val prepared = runCatching {
                        val uri = publicUri(d)
                        val mime = extMime ?: contentResolver.getType(uri) ?: "*/*"
                        uri to mime
                    }
                    postUi {
                        prepared.onSuccess { (uri, mime) ->
                            runCatching {
                                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                startActivity(if (mime == "*/*" || mime == "application/octet-stream") Intent.createChooser(view, "Mở tệp bằng") else view)
                            }.onFailure { ui.toast("Không có ứng dụng mở tệp này") }
                        }.onFailure { ui.toast(formatUserError(it, "Không thể mở tệp này")) }
                    }
                }
            }
        }
    }

    private fun up() {
        if (busy) return
        when {
            selection.isNotEmpty() -> { selection.clear(); controls() }
            filter.visibility == View.VISIBLE -> hideFilter()
            prefix.isNotEmpty() -> { prefix = prefix.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }; reset() }
            archive != null -> closeArchive()
            stack.size > 1 -> loadDisk(stack.dropLast(1))
            else -> finish()
        }
    }

    @Deprecated("Fallback for API < 33")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!busy) up()
    }

    private fun mount(tree: Uri) {
        val root = Storage.folderUri(this, tree)
        val name = DocumentsContract.getDocumentId(root).substringAfterLast('/').substringAfterLast(':').ifEmpty { "Tệp" }
        loadDisk(listOf(root to name))
    }

    private fun loadDisk(next: List<Pair<Uri, String>>) {
        job("Đọc thư mục", { storage.browse(next.last().first) }) { result ->
            stack.clear()
            stack.addAll(next)
            if (localMode) prefs.edit().putBoolean("preferTree", false).putString("lastDir", current!!.path).apply()
            disk = result.map { (d, time) -> Row(d.path, d.folder, d.bytes, time, d) }
            reset()
        }
    }

    private fun reload() {
        selection.clear()
        if (archive != null) closeArchive()
        if (stack.isNotEmpty()) loadDisk(stack.toList()) else refresh()
    }

    private fun release() {
        archive?.let { val root = it.root; thread(isDaemon = true) { Storage.remove(root) } }
        archive = null
        archiveDoc = null
        archiveIndex = emptyMap()
        prefix = ""
        secret.fill('\u0000')
        secret = charArrayOf()
        syncBackCallback()
    }

    private fun closeArchive() {
        if (busy) return
        release()
        reset()
    }

    override fun onDestroy() {
        stop = true
        filterTask?.let { uiHandler.removeCallbacks(it); filterTask = null }
        uiHandler.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backRegistered) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let { cb ->
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
            }
            backRegistered = false
        }
        ui.dismissAll()
        pendingTarget = null
        pendingSecret?.fill('\u0000')
        pendingSecret = null
        pendingExtractEntries = null
        uiBg.shutdownNow()
        if (!busy) release()
        super.onDestroy()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == 2) {
            val targetCb = pendingTarget
            if (targetCb != null) {
                pendingTarget = null
                val dest = if (result == RESULT_OK && data?.data != null) Storage.folderUri(this, data.data!!) else null
                targetCb(dest)
                return
            }
            val action = pendingAction ?: return
            pendingAction = null
            val ramKey = pendingSecret; pendingSecret = null
            val ramEntries = pendingExtractEntries; pendingExtractEntries = null
            val uri = if (result == RESULT_OK) data?.data else null
            if (uri == null) {
                ramKey?.fill('\u0000')
                if (needsStackReload && stack.isNotEmpty() && archive == null && (!localMode || allAccess())) {
                    needsStackReload = false; loadDisk(stack.toList())
                } else if (launchedExternal && stack.isEmpty() && archive == null) {
                    finish()
                }
                return
            }
            if (action.hadPassword && ramKey == null) {
                ui.toast("Phiên đã được tải lại vì lý do bảo mật, mật khẩu đã bị xóa. Vui lòng thực hiện lại.")
                if (needsStackReload && stack.isNotEmpty() && archive == null && (!localMode || allAccess())) {
                    needsStackReload = false; loadDisk(stack.toList())
                } else if (launchedExternal && stack.isEmpty() && archive == null) {
                    finish()
                }
                return
            }
            needsStackReload = false
            val dest = Storage.folderUri(this, uri)
            when (action.kind) {
                "PACK" -> checkPackDest(
                    action.docs.map { it.toInputDoc() },
                    dest,
                    action.base,
                    Options(action.format, action.level, action.threads),
                    ramKey ?: charArrayOf()
                )
                "EXTRACT" -> {
                    val live = archive
                    if (live != null && ramEntries != null) {
                        runExtract(live, ramEntries, dest, action.extractBase, action.wrap, ramKey ?: charArrayOf())
                    } else if (!SessionStateRules.canResumeWithoutRamKey(action) || action.archiveUriString == null) {
                        ramKey?.fill('\u0000')
                        ui.toast("Phiên đã được tải lại. Vui lòng chọn lại các mục cần giải nén.")
                        recoverAfterExternalFailure()
                    } else {
                        val openUri = Uri.parse(action.archiveUriString)
                        val openName = action.archiveName
                        job(
                            "Đang giải nén",
                            {
                                val opened = storage.open(openUri, charArrayOf(), false)
                                try {
                                    val chosen = if (action.extractAll) opened.entries else {
                                        val want = action.memberPaths.toHashSet()
                                        opened.entries.filter { it.path in want }
                                    }
                                    requireUser(chosen.isNotEmpty()) { "Không tìm thấy mục đã chọn trong tệp nén" }
                                    val plan = ExtractionPlan.forSelection(chosen, action.extractBase, action.wrap)
                                    val saved = storage.extract(opened, chosen, dest, plan, charArrayOf())
                                    val all = chosen.size == opened.entries.size && chosen.toSet() == opened.entries.toSet()
                                    saved to (if (all) opened.original else null)
                                } finally {
                                    Storage.remove(opened.root)
                                }
                            },
                            failure = {
                                ui.toast(formatUserError(it, "Không giải nén được tệp"))
                                recoverAfterExternalFailure()
                            },
                            onCancel = { recoverAfterExternalFailure() }
                        ) { (saved, original) ->
                            archiveName = openName
                            completed(saved, true, original)
                        }
                    }
                }
                else -> ramKey?.fill('\u0000')
            }
            return
        }
        if (result != RESULT_OK || data == null) return
        val uri = data.data
        when (code) {
            1 -> if (uri != null) {
                val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val flags = data.flags and rwFlags
                val old = prefs.getString("root", null)
                val persisted = runCatching { contentResolver.takePersistableUriPermission(uri, flags) }.isSuccess
                if (persisted) {
                    prefs.edit().putBoolean("preferTree", true).putString("root", uri.toString()).apply()
                    if (old != null && old != uri.toString()) {
                        runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(old), rwFlags) }
                    }
                } else {
                    ui.toast("Đã mở thư mục, nhưng Android không cho lưu quyền lâu dài.")
                }
                mount(uri)
            }
            3, 4, 5 -> {
                val clip = data.clipData
                val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull().distinct()
                else listOfNotNull(uri)
                if (uris.isEmpty()) return
                job("Đọc thông tin", {
                    uris.map {
                        storage.checkCancelled()
                        if (code == 5) storage.info(Storage.folderUri(this, it)).copy(folder = true) else storage.info(it)
                    }
                }) { docs -> if (code == 3) openArchive(docs.first()) else pack(docs) }
            }
        }
    }

    private fun buildTargetSelector(form: LinearLayout, download: Boolean): () -> Uri? {
        var dest: Uri? = current
        var userChanged = false
        val b = ui.action(
            if (dest == null) (if (download) "Tải xuống  ·  Đổi" else "Chọn nơi lưu…")
            else "Lưu tại ${stack.lastOrNull()?.second ?: "Download"}  ·  Đổi"
        ) {}.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        if (dest == null && allAccess()) {
            uiBg.execute {
                val dl = runCatching {
                    File(storage.local.root, Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory }?.let { Uri.fromFile(it) }
                }.getOrNull()
                if (dl != null) postUi {
                    if (!userChanged) {
                        dest = dl
                        b.text = "Lưu tại Download  ·  Đổi"
                    }
                }
            }
        }
        b.setOnClickListener {
            if (busy) return@setOnClickListener
            pendingTarget = { uri ->
                if (uri != null) {
                    userChanged = true
                    dest = uri
                    uiBg.execute {
                        val name = runCatching { storage.info(uri).path }.getOrDefault("thư mục đã chọn")
                        postUi { if (dest == uri) b.text = "Lưu tại $name  ·  Đổi" }
                    }
                }
            }
            if (allAccess() && (localMode || current == null)) {
                val start = dest?.takeIf { it.scheme == "file" }?.path?.let { File(it) }
                destination(start)
            } else chooseFolder(2)
        }
        form.addView(b, -1, -2)
        return { dest }
    }

    private fun savePack(docs: List<InputDoc>, dest: Uri, base: String, opt: Options, key: CharArray, old: Uri? = null) {
        job("Đang nén", {
            try { storage.pack(docs, dest, base, opt, key, old) } finally { key.fill('\u0000') }
        }, onAbort = { key.fill('\u0000') }, onCancel = { recoverAfterExternalFailure() }) { completed(it) }
    }

    private fun checkPackDest(docs: List<InputDoc>, dest: Uri, base: String, opt: Options, key: CharArray) {
        val f = opt.format
        job(
            "Kiểm tra nơi lưu",
            { storage.conflict(dest, "$base.$f") },
            failure = {
                key.fill('\u0000')
                ui.toast(formatUserError(it, "Không hoàn tất được tác vụ"))
                recoverAfterExternalFailure()
            },
            onAbort = { key.fill('\u0000') },
            onCancel = { recoverAfterExternalFailure() }
        ) { existing ->
            if (existing == null) savePack(docs, dest, base, opt, key)
            else dialogs.showConflictDialog(
                fileName = "$base.$f",
                onAutoNumber = { savePack(docs, dest, base, opt, key) },
                onRename = {
                    key.fill('\u0000')
                    pack(docs)
                },
                onOverwriteRequest = {
                    dialogs.showReplaceDialog(
                        fileName = "$base.$f",
                        onReplace = { savePack(docs, dest, base, opt, key, existing) },
                        onAbort = {
                            key.fill('\u0000')
                            if (launchedExternal && stack.isEmpty() && archive == null) finish()
                        }
                    )
                },
                onAbort = {
                    key.fill('\u0000')
                    if (launchedExternal && stack.isEmpty() && archive == null) finish()
                }
            )
        }
    }

    private fun pack(docs: List<InputDoc>) {
        if (busy) return
        val single = docs.singleOrNull()
        val defaultName = when {
            single == null -> stack.lastOrNull()?.second ?: "HDZip"
            single.folder -> single.path
            else -> Options.stem(single.path)
        }
        dialogs.showPackDialog(
            defaultName = defaultName,
            single = single,
            buildTarget = ::buildTargetSelector,
            onSubmit = { base, opt, key, dest ->
                if (dest != null) {
                    checkPackDest(docs, dest, base, opt, key)
                } else {
                    pendingTarget = null
                    pendingExtractEntries = null
                    pendingSecret?.fill('\u0000')
                    pendingSecret = key
                    pendingAction = SessionStateRules.buildPackPendingAction(
                        docs = docs.map { it.toSavedSpec() },
                        base = base,
                        opt = opt,
                        hadPassword = key.isNotEmpty()
                    )
                    chooseFolder(2)
                }
            },
            onDismissWithoutSubmit = {
                if (launchedExternal && stack.isEmpty() && archive == null) finish()
            }
        )
    }

    private fun reopenArchive(uri: Uri, name: String, restorePrefix: String) {
        job(
            "Mở $name",
            {
                val doc = storage.info(uri)
                val opened = storage.open(doc.uri, charArrayOf(), false)
                Triple(doc, opened, buildArchiveIndex(opened.entries))
            },
            failure = {
                ui.toast(formatUserError(it, "Không mở lại được tệp nén"))
                recoverAfterExternalFailure()
            },
            onCancel = { recoverAfterExternalFailure() }
        ) { (doc, opened, index) ->
            release()
            archive = opened
            archiveDoc = doc
            archiveIndex = index
            archiveName = doc.path
            secret = charArrayOf()
            prefix = if (restorePrefix.isNotEmpty() && restorePrefix in index) restorePrefix else ""
            reset()
        }
    }

    private fun openArchive(doc: InputDoc, immediate: Boolean = false, key: CharArray = charArrayOf(), confirmTar: Boolean = false) {
        job(
            "Mở ${doc.path}",
            {
                val opened = storage.open(doc.uri, key, confirmTar)
                OpenedView(opened, buildArchiveIndex(opened.entries))
            },
            failure = { e ->
                if (e is TarConfirmRequiredException && !confirmTar && !stop) {
                    dialogs.showTarWarning(
                        message = formatUserError(e, "Lớp TAR có tỷ lệ nén bất thường. Chỉ tiếp tục nếu bạn tin cậy nguồn tệp."),
                        onAccept = { openArchive(doc, immediate, key, true) },
                        onAbort = {
                            key.fill('\u0000')
                            if (launchedExternal && stack.isEmpty() && archive == null) finish()
                        }
                    )
                } else {
                    key.fill('\u0000')
                    if (!stop) {
                        dialogs.showRetryOpen(
                            errorText = formatUserError(e, "Không mở được tệp"),
                            onRetry = { nextKey -> openArchive(doc, immediate, nextKey) },
                            onAbort = {
                                if (launchedExternal && stack.isEmpty() && archive == null) finish()
                            }
                        )
                    } else {
                        recoverAfterExternalFailure()
                    }
                }
            },
            onAbort = { key.fill('\u0000') },
            onCancel = { recoverAfterExternalFailure() }
        ) { view ->
            release()
            archive = view.opened
            archiveDoc = doc
            archiveIndex = view.index
            archiveName = doc.path
            secret = key
            reset()
            if (immediate) extract(view.opened.entries)
        }
    }

    private fun runExtract(view: Opened, entries: List<Member>, dest: Uri?, baseName: String, wrap: Boolean, key: CharArray) {
        val plan = runCatching { ExtractionPlan.forSelection(entries, baseName, wrap) }.getOrElse {
            key.fill('\u0000')
            ui.toast(formatUserError(it, "Tên không hợp lệ"))
            return
        }
        job(
            "Đang giải nén",
            {
                try { storage.extract(view, entries, dest, plan, key) } finally { key.fill('\u0000') }
            },
            onAbort = { key.fill('\u0000') }
        ) {
            val all = entries.size == view.entries.size && entries.toSet() == view.entries.toSet()
            completed(it, true, if (all) view.original else null)
        }
    }

    private fun extract(entries: List<Member>) {
        if (busy) return
        val view = archive ?: return
        dialogs.showExtractDialog(
            archiveName = archiveName,
            view = view,
            entries = entries,
            hasSecret = secret.isNotEmpty(),
            buildTarget = ::buildTargetSelector,
            onSubmit = { baseName, wrapChecked, keyOverride, dest, single, direct ->
                val key = keyOverride ?: secret.copyOf()
                if (dest != null || single && direct) {
                    runExtract(view, entries, dest, baseName, wrapChecked, key)
                } else {
                    pendingTarget = null
                    pendingExtractEntries = entries
                    pendingSecret?.fill('\u0000')
                    pendingSecret = key
                    pendingAction = SessionStateRules.buildExtractPendingAction(
                        archiveUriString = archiveDoc?.uri?.toString(),
                        archiveName = archiveName,
                        extractBase = baseName,
                        wrap = wrapChecked,
                        allEntries = view.entries,
                        selectedEntries = entries,
                        hadPassword = key.isNotEmpty()
                    )
                    chooseFolder(2)
                }
            },
            onDismissWithoutSubmit = { /* Keep archive view open */ }
        )
    }

    private fun <T> job(
        title: String,
        work: () -> T,
        failure: ((Exception) -> Unit)? = null,
        onAbort: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
        done: (T) -> Unit
    ) {
        if (busy || isDestroyed) {
            onAbort?.invoke()
            return
        }
        busy = true
        stop = false
        blocker.visibility = View.VISIBLE
        syncBackCallback()
        val form = ui.form()
        message = ui.text(title, 15).apply { setSingleLine(false) }
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        form.addView(message, -1, -2)
        form.addView(meter, -1, ui.dp(28))
        val popup = AlertDialog.Builder(this).setView(form).setCancelable(false).setNegativeButton("Hủy", null).create()
        val show = Runnable {
            if (busy && !isDestroyed && !isFinishing) {
                ui.showTracked(popup)
                popup.getButton(-2)?.setOnClickListener {
                    stop = true
                    message?.text = "Đang hủy…"
                }
            }
        }
        uiHandler.postDelayed(show, 180)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread(isDaemon = true) {
            val result = runCatching(work)
            runOnUiThread {
                uiHandler.removeCallbacks(show)
                busy = false
                blocker.visibility = View.GONE
                meter = null
                message = null
                ui.untrack(popup)
                if (!isDestroyed) {
                    ui.safeDismiss(popup)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                syncBackCallback()
                if (isDestroyed || isFinishing) {
                    onAbort?.invoke()
                    val v = result.getOrNull()
                    val root = (v as? OpenedView)?.opened?.root ?: (v as? Opened)?.root
                    if (root != null) thread(isDaemon = true) { Storage.remove(root) }
                    release()
                } else if (result.isSuccess) {
                    stop = false
                    done(result.getOrThrow())
                } else {
                    val e = result.exceptionOrNull()!!
                    if (e is CancellationException) {
                        onAbort?.invoke()
                        ui.toast("Đã hủy")
                        onCancel?.invoke()
                    } else if (failure != null && e is Exception) {
                        failure(e)
                    } else {
                        ui.toast(formatUserError(e))
                    }
                }
            }
        }
    }
}
