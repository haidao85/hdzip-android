package net.trinhdao.hdzip

import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.util.Date
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong

internal class AppDialogs(
    private val ui: UiKit,
    private val uiBg: ExecutorService,
    private val postUi: (() -> Unit) -> Unit
) {
    private val activity get() = ui.activity

    fun takePassword(edit: EditText): CharArray {
        val text = edit.text
        val len = text.length
        val chars = CharArray(len)
        if (len > 0) text.getChars(0, len, chars, 0)
        text.clear()
        return chars
    }

    fun showFormDialog(
        title: String,
        form: LinearLayout,
        yesLabel: String,
        onDismiss: (() -> Unit)? = null,
        onConfirm: () -> Boolean
    ) {
        val wrap = ScrollView(activity).apply { addView(form) }
        val d = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(wrap)
            .setNegativeButton("Hủy", null)
            .setPositiveButton(yesLabel, null)
            .create()
        ui.showTracked(d, onDismiss = onDismiss)
        d.getButton(-1)?.setOnClickListener {
            if (onConfirm()) ui.safeDismiss(d)
        }
    }

    fun showAbout() = with(ui) {
        val panel = form()
        val row = box()
        row.addView(ImageView(activity).apply { setImageResource(activity.applicationInfo.icon) }, dp(54), dp(54))
        val details = box(true).apply { setPadding(dp(14), 0, 0, 0) }
        val buildLabel = if (BuildConfig.BUILD_TYPE == "beta") " Beta" else ""
        details.addView(text("HDZip ${BuildConfig.VERSION_NAME}$buildLabel", 18, ink, true))
        details.addView(text("Build ${BuildConfig.VERSION_CODE} · ARM64", 14, muted))
        row.fill(details)
        panel.addView(row, -1, dp(74))
        panel.addView(text("© 2026 Đảo Trịnh", 16, ink, true).apply { gravity = Gravity.CENTER_VERTICAL }, -1, dp(40))
        val email = "haidao.trinh@gmail.com"
        panel.addView(action(email) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email"))) }
                .onFailure { toast("Chưa có ứng dụng email") }
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0) }, -1, -2)
        panel.addView(text("7-Zip 26.06 · © Igor Pavlov", 14, muted), -1, -2)
        panel.addView(action("Giấy phép thành phần") {
            val files = arrayOf("THIRD_PARTY_NOTICES.txt", "License.txt", "copying.txt", "unRarLicense.txt")
            val picker = AlertDialog.Builder(activity).setTitle("Giấy phép").setItems(files) { _, i ->
                val fileName = files[i]
                uiBg.execute {
                    val content = runCatching { activity.assets.open(fileName).bufferedReader().use { it.readText() } }
                        .getOrDefault("Không đọc được tệp giấy phép.")
                    postUi {
                        showTracked(
                            AlertDialog.Builder(activity).setTitle(fileName).setMessage(content)
                                .setPositiveButton("Đóng", null).create()
                        )
                    }
                }
            }.create()
            showTracked(picker)
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0) }, -1, -2)
        showTracked(
            AlertDialog.Builder(activity).setTitle("Giới thiệu HDZip")
                .setView(ScrollView(activity).apply { addView(panel) })
                .setPositiveButton("Đóng", null).create()
        )
    }

    fun showThemePicker(currentTheme: Int, onPick: (Int) -> Unit) {
        ui.showTracked(
            AlertDialog.Builder(activity).setTitle("Giao diện")
                .setSingleChoiceItems(arrayOf("Theo hệ thống", "Sáng", "Tối"), currentTheme) { d, i ->
                    ui.safeDismiss(d as? Dialog)
                    onPick(i)
                }.create()
        )
    }

    fun showInfo(details: List<String>) {
        ui.showTracked(
            AlertDialog.Builder(activity).setTitle("Thông tin")
                .setMessage(details.joinToString("\n"))
                .setPositiveButton("Đóng", null).create()
        )
    }

    fun showConfirmDelete(files: List<File>, onConfirm: () -> Unit) {
        val label = files.singleOrNull()?.name ?: "${files.size} mục"
        ui.showTracked(
            AlertDialog.Builder(activity).setTitle("Xóa vĩnh viễn $label?")
                .setMessage("Bao gồm mọi tệp con và tệp ẩn. Không thể hoàn tác.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Xóa") { _, _ -> onConfirm() }
                .create()
        )
    }

    fun showCreateFolder(onCreate: (String) -> Unit) {
        val edit = ui.field("Tên thư mục")
        val form = ui.form().apply { addView(edit) }
        showFormDialog("Thư mục mới", form, "Tạo") {
            val safe = runCatching { LocalFiles.validateFolderName(edit.text.toString()) }
                .getOrElse { err ->
                    edit.error = formatUserError(err, "Tên không hợp lệ")
                    return@showFormDialog false
                }
            onCreate(safe)
            true
        }
    }

    fun showRename(file: File, onRename: (String) -> Unit) {
        val edit = ui.field("Tên mới").apply { setText(file.name); selectAll() }
        val form = ui.form().apply { addView(edit) }
        showFormDialog("Đổi tên", form, "Lưu") {
            val name = edit.text.toString().trim()
            if (runCatching { ZipCore.safeName(name) }.isFailure) {
                edit.error = "Tên không hợp lệ"
                return@showFormDialog false
            }
            onRename(name)
            true
        }
    }

    fun showActionsSheet(headerTitle: String, items: List<Pair<String, () -> Unit>>) = with(ui) {
        val sheet = Dialog(activity)
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = box(true).apply { setBackgroundColor(bg) }
        val header = text(headerTitle, 18, ink, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        body.addView(header, -1, dp(58))
        body.addView(View(activity).apply { setBackgroundColor(0x33778899) }, -1, dp(1))
        val commands = box(true)
        items.forEach { (itemLabel, run) ->
            val item = text(
                itemLabel,
                16,
                when {
                    itemLabel.startsWith("Xóa") -> if (dark) 0xffff9999.toInt() else 0xffb12831.toInt()
                    itemLabel.startsWith("Nén nhanh") -> green
                    else -> ink
                }
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), 0, dp(20), 0)
                setOnClickListener {
                    safeDismiss(sheet)
                    run()
                }
            }
            commands.addView(item, -1, dp(48))
        }
        body.addView(ScrollView(activity).apply { addView(commands) }, -1, -2)
        sheet.setContentView(body)
        sheet.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
        showTracked(sheet)
    }

    fun showDestination(
        root: File,
        initialTarget: File,
        initialDirs: List<InputDoc>,
        loadDirs: (File) -> List<InputDoc>,
        createFolderIn: (File, String) -> Pair<File, List<InputDoc>>,
        onFolderCreated: (File) -> Unit,
        onPickAndroid: () -> Unit,
        onSelect: (Uri) -> Unit,
        onCancel: () -> Unit
    ) = with(ui) {
        val rootCanonical = runCatching { root.canonicalFile }.getOrDefault(root)
        var currentDir = initialTarget
        var currentDirs = initialDirs
        var items: List<InputDoc?> = emptyList()
        var loading = false
        val navGen = AtomicLong(0)
        var handedOff = false

        val container = box(true)
        val header = box(true).apply { setPadding(dp(20), dp(6), dp(20), dp(10)) }
        val pathLabel = text("", 12, muted).apply {
            setSingleLine(false)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.START
        }
        header.addView(pathLabel, -1, -2)

        val newFolderBtn = text("+ Thư mục mới", 15, green, true).apply {
            setSingleLine(false)
            maxLines = 2
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            contentDescription = "Tạo thư mục mới trong thư mục hiện tại"
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (dark) 0x2246DCA9 else 0x18007859)
            }
        }
        header.addView(
            newFolderBtn,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        )
        container.addView(header, -1, -2)
        container.addView(View(activity).apply { setBackgroundColor(0x33778899) }, -1, dp(1))

        val maxListHeight = (activity.resources.displayMetrics.heightPixels * 0.45f).toInt().coerceAtLeast(dp(180))
        val listView = object : ListView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = View.MeasureSpec.makeMeasureSpec(maxListHeight, View.MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }.apply {
            dividerHeight = 0
        }
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): InputDoc? = items[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                val entry = items[position]
                val tv = (old as? android.widget.TextView) ?: text("", 16, ink).apply {
                    setSingleLine(false)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48)
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                }
                if (entry == null) {
                    tv.text = "↑   Lên một cấp"
                    tv.setTextColor(green)
                    tv.setTypeface(null, android.graphics.Typeface.BOLD)
                } else {
                    tv.text = entry.path
                    tv.setTextColor(ink)
                    tv.setTypeface(null, android.graphics.Typeface.NORMAL)
                }
                return tv
            }
        }
        listView.adapter = adapter
        container.addView(listView, -1, -2)

        val emptyHint = text("Chưa có thư mục con · Bấm Chọn để lưu tại đây", 13, muted).apply {
            setSingleLine(false)
            setPadding(dp(20), dp(10), dp(20), dp(12))
        }
        container.addView(emptyHint, -1, -2)

        val d = AlertDialog.Builder(activity)
            .setTitle(if (currentDir == root) "Bộ nhớ máy" else currentDir.name)
            .setView(container)
            .setNeutralButton("Android") { _, _ ->
                handedOff = true
                onPickAndroid()
            }
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Chọn") { _, _ ->
                handedOff = true
                onSelect(Uri.fromFile(currentDir))
            }
            .create()

        fun isAtRoot(dir: File): Boolean =
            runCatching { dir.canonicalFile == rootCanonical }.getOrDefault(dir == root)

        fun setBusyState(busyNow: Boolean) {
            loading = busyNow
            newFolderBtn.isEnabled = !busyNow
            newFolderBtn.alpha = if (busyNow) 0.5f else 1f
            listView.isEnabled = !busyNow
        }

        fun renderDirectory(dir: File, dirs: List<InputDoc>) {
            currentDir = dir
            currentDirs = dirs
            val atRoot = isAtRoot(dir)
            d.setTitle(if (atRoot) "Bộ nhớ máy" else dir.name)
            val rel = runCatching {
                val rootPath = rootCanonical.path
                val curPath = dir.canonicalPath
                if (curPath == rootPath) ""
                else curPath.removePrefix(rootPath).trimStart('/').replace("/", " / ")
            }.getOrDefault(dir.name)
            pathLabel.text = if (rel.isEmpty()) "Bộ nhớ máy" else "Bộ nhớ máy / $rel"
            items = (if (!atRoot) listOf<InputDoc?>(null) else emptyList()) + dirs
            emptyHint.visibility = if (dirs.isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
            listView.setSelection(0)
        }

        renderDirectory(initialTarget, initialDirs)

        listView.setOnItemClickListener { _, _, position, _ ->
            if (loading || !ui.isAlive() || !d.isShowing) return@setOnItemClickListener
            val entry = items.getOrNull(position)
            val nextDir = if (entry == null) {
                if (isAtRoot(currentDir)) return@setOnItemClickListener
                currentDir.parentFile ?: return@setOnItemClickListener
            } else {
                File(currentDir, entry.path)
            }
            val gen = navGen.incrementAndGet()
            setBusyState(true)
            uiBg.execute {
                val loaded = runCatching { loadDirs(nextDir) }
                postUi {
                    if (!ui.isAlive() || !d.isShowing || gen != navGen.get()) return@postUi
                    setBusyState(false)
                    loaded.onSuccess { subdirs ->
                        renderDirectory(nextDir, subdirs)
                    }.onFailure { err ->
                        toast(formatUserError(err, "Không đọc được thư mục"))
                    }
                }
            }
        }

        newFolderBtn.setOnClickListener {
            if (loading || !ui.isAlive() || !d.isShowing) return@setOnClickListener
            val parentDir = currentDir
            val visibleNames = currentDirs.map { it.path }
            val edit = field("Tên thư mục")
            val createForm = form().apply { addView(edit) }
            val wrap = ScrollView(activity).apply { addView(createForm) }
            val createDialog = AlertDialog.Builder(activity)
                .setTitle("Thư mục mới")
                .setView(wrap)
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Tạo", null)
                .create()
            var creating = false
            showTracked(createDialog)
            val confirmBtn = createDialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirmBtn?.setOnClickListener {
                if (creating || !ui.isAlive()) return@setOnClickListener
                val validated = runCatching {
                    LocalFiles.validateFolderName(edit.text.toString(), visibleNames)
                }.getOrElse { err ->
                    edit.error = formatUserError(err, "Tên không hợp lệ")
                    return@setOnClickListener
                }
                creating = true
                confirmBtn.isEnabled = false
                setBusyState(true)
                val gen = navGen.incrementAndGet()
                uiBg.execute {
                    val created = runCatching { createFolderIn(parentDir, validated) }
                    postUi {
                        if (!ui.isAlive()) return@postUi
                        creating = false
                        if (gen == navGen.get()) setBusyState(false)
                        created.onSuccess { (newDir, newDirs) ->
                            safeDismiss(createDialog)
                            onFolderCreated(parentDir)
                            if (d.isShowing && gen == navGen.get()) {
                                renderDirectory(newDir, newDirs)
                            }
                        }.onFailure { err ->
                            val msg = formatUserError(err, "Không tạo được thư mục")
                            if (createDialog.isShowing && (err is UserInputException || err is FileAlreadyExistsException)) {
                                confirmBtn.isEnabled = true
                                edit.error = msg
                            } else {
                                safeDismiss(createDialog)
                                toast(msg)
                            }
                        }
                    }
                }
            }
        }

        showTracked(d, onDismiss = {
            navGen.incrementAndGet()
            if (!handedOff) onCancel()
        })
    }

    fun showCompleted(
        saved: Saved,
        sourceName: String,
        unpacked: Boolean,
        source: SourceStamp?,
        onOpenRow: (Row) -> Unit,
        onShare: (InputDoc) -> Unit,
        onOpenFolder: (Uri) -> Unit,
        onDeleteOriginal: (SourceStamp) -> Unit,
        onReload: () -> Unit
    ) = with(ui) {
        val titleText = if (unpacked) "Đã giải nén ${saved.files.size} tệp" else "Đã tạo tệp nén"
        val panel = form()
        if (unpacked) {
            panel.addView(text(sourceName, 15, ink, true).apply {
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }, -1, dp(34))
        }
        val location = if (saved.folder?.scheme == "file") saved.folder.path else saved.label
        panel.addView(text(location ?: saved.label, 13, muted).apply {
            setSingleLine(false)
            maxLines = 2
            setPadding(0, 0, 0, dp(8))
        }, -1, -2)
        if (!unpacked && saved.label != saved.files.single().path) {
            panel.addView(text(saved.label, 14, muted).apply { setSingleLine(false) })
        }
        val popup = AlertDialog.Builder(activity).setTitle(titleText)
            .setView(ScrollView(activity).apply { addView(panel) })
            .setPositiveButton("Xong", null).create()
        if (saved.files.isNotEmpty()) {
            val results = ListView(activity).apply {
                adapter = object : BaseAdapter() {
                    override fun getCount() = saved.files.size
                    override fun getItem(position: Int) = saved.files[position]
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                        val doc = getItem(position)
                        val line = box()
                        val glyph = GlyphView()
                        glyph.row = Row(doc.path, false, doc.bytes, doc = doc)
                        line.addView(glyph, dp(36), dp(36))
                        val detail = box(true).apply { setPadding(dp(12), 0, 0, 0) }
                        detail.addView(text(doc.path, 15, ink, true).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }, -1, -2)
                        detail.addView(text(formatSize(doc.bytes).ifEmpty { "Mở tệp" }, 13, muted), -1, -2)
                        line.fill(detail)
                        line.minimumHeight = dp(62)
                        return line
                    }
                }
                setOnItemClickListener { _, _, i, _ ->
                    val doc = saved.files[i]
                    val row = Row(doc.path.substringAfterLast('/'), false, doc.bytes, doc = doc)
                    if (row.archive) safeDismiss(popup)
                    onOpenRow(row)
                }
                setOnTouchListener { v, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN && saved.files.size > 4) {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    false
                }
            }
            panel.addView(results, -1, dp(64 * minOf(saved.files.size, 4)))
        }
        if (!unpacked) {
            panel.addView(action("Chia sẻ tệp nén") { onShare(saved.files.single()) }, -1, -2)
        }
        panel.addView(action("Mở thư mục kết quả") {
            safeDismiss(popup)
            if (saved.folder != null) {
                onOpenFolder(saved.folder)
            } else {
                runCatching { activity.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                    .onFailure { toast("Tệp đã lưu trong Tải xuống") }
            }
        }, -1, -2)
        val remove = CheckBox(activity).apply {
            text = "Xóa tệp nén gốc"
            isChecked = false
            setTextColor(ink)
            isSaveEnabled = false
        }
        if (unpacked && source != null) panel.addView(remove, -1, dp(48))
        if (unpacked && source == null) panel.addView(text("Đã giữ tệp nén gốc", 13, muted))
        popup.setOnCancelListener { onReload() }
        showTracked(popup)
        popup.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            if (remove.isChecked && source != null) {
                showTracked(
                    AlertDialog.Builder(activity).setTitle("Xóa vĩnh viễn tệp nén gốc?")
                        .setMessage(source.file.path)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Xóa") { _, _ ->
                            safeDismiss(popup)
                            onDeleteOriginal(source)
                        }.create()
                )
            } else {
                safeDismiss(popup)
                onReload()
            }
        }
    }

    fun showPackDialog(
        defaultName: String,
        single: InputDoc?,
        buildTarget: (LinearLayout, Boolean) -> () -> Uri?,
        onSubmit: (base: String, opt: Options, key: CharArray, dest: Uri?) -> Unit,
        onDismissWithoutSubmit: () -> Unit
    ) = with(ui) {
        val form = form()
        val row = box()
        val name = field("Tên tệp nén").apply { setText(defaultName) }
        row.fill(name)
        val ext = text(".zip", 16, green, true)
        row.addView(ext)
        form.addView(row, -1, -2)
        val where = buildTarget(form, false)
        val pair = box()
        form.addView(pair, -1, -2)
        val formats = Options.formats.filter { single?.folder == false || !Options(it).raw }
        val fmt = pair.optionSpinner("Định dạng", formats.map { it.uppercase() }, 1f)
        val level = pair.optionSpinner("Mức nén", listOf("Store", "Nhanh nhất", "Nhanh", "Thường", "Cao", "Tối đa"), 1.2f)
        val pass = passwordField(form)
        val advanced = box(true)
        val cpu = advanced.optionSpinner("Luồng CPU", listOf("Tự động", "1", "2", "4", "6", "8"))
        advanced.visibility = View.GONE
        form.addView(action("Nâng cao  ▾") {
            advanced.visibility = if (advanced.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, -1, -2)
        form.addView(advanced, -1, -2)
        fun update(pos: Int) {
            val f = formats[pos]
            ext.text = ".$f"
            val locked = Options(f).supportsPassword
            (pass.parent as View).visibility = if (locked) View.VISIBLE else View.GONE
            level.isEnabled = f != "tar"
            level.setSelection(
                when {
                    f == "tar" || locked && single != null && !single.folder && Options.store(single.path) -> 0
                    else -> 2
                }
            )
        }
        update(0)
        fmt.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = update(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        var submitted = false
        showFormDialog("Tạo tệp nén", form, "Nén", onDismiss = {
            pass.text.clear()
            if (!submitted) onDismissWithoutSubmit()
        }) {
            val f = formats[fmt.selectedItemPosition]
            val opt = Options(
                f,
                listOf(0, 1, 3, 5, 7, 9)[level.selectedItemPosition],
                listOf(0, 1, 2, 4, 6, 8)[cpu.selectedItemPosition]
            )
            val base = name.text.toString().trim().let { if (it.endsWith(".$f", true)) it.dropLast(f.length + 1) else it }
            if (runCatching { ZipCore.safeName(base); ZipCore.safeName("$base.$f") }.isFailure) {
                name.error = "Tên không hợp lệ"
                return@showFormDialog false
            }
            if (opt.supportsPassword && hasInvalidPasswordChars(pass.text)) {
                pass.error = "Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng"
                return@showFormDialog false
            }
            if (f == "zip" && (0 until pass.length()).any { pass.text[it].code !in 32..126 }) {
                pass.error = "Mật khẩu có dấu cần 7Z"
                return@showFormDialog false
            }
            val key = if (opt.supportsPassword) takePassword(pass) else charArrayOf()
            submitted = true
            onSubmit(base, opt, key, where())
            true
        }
    }

    fun showConflictDialog(
        fileName: String,
        onAutoNumber: () -> Unit,
        onRename: () -> Unit,
        onOverwriteRequest: () -> Unit,
        onAbort: () -> Unit
    ) {
        var handedOff = false
        val conflictDialog = AlertDialog.Builder(activity).setTitle("Đã có $fileName")
            .setItems(arrayOf("Tự đánh số", "Đổi tên", "Ghi đè…")) { _, i ->
                when (i) {
                    0 -> {
                        handedOff = true
                        onAutoNumber()
                    }
                    1 -> {
                        handedOff = true
                        onRename()
                    }
                    else -> {
                        handedOff = true
                        onOverwriteRequest()
                    }
                }
            }.create()
        ui.showTracked(conflictDialog, onDismiss = {
            if (!handedOff) onAbort()
        })
    }

    fun showReplaceDialog(fileName: String, onReplace: () -> Unit, onAbort: () -> Unit) {
        var confirmed = false
        val replaceDialog = AlertDialog.Builder(activity).setTitle("Thay thế $fileName?")
            .setPositiveButton("Thay thế") { _, _ ->
                confirmed = true
                onReplace()
            }
            .setNegativeButton("Hủy", null)
            .create()
        ui.showTracked(replaceDialog, onDismiss = {
            if (!confirmed) onAbort()
        })
    }

    fun showTarWarning(message: String, onAccept: () -> Unit, onAbort: () -> Unit) {
        var accepted = false
        val warn = AlertDialog.Builder(activity).setTitle("Cảnh báo tệp TAR nén")
            .setMessage(message)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Tiếp tục mở") { _, _ ->
                accepted = true
                onAccept()
            }
            .create()
        ui.showTracked(warn, onDismiss = {
            if (!accepted) onAbort()
        })
    }

    fun showRetryOpen(errorText: String, onRetry: (CharArray) -> Unit, onAbort: () -> Unit) = with(ui) {
        val form = form()
        form.addView(text(errorText, 14, muted).apply { setSingleLine(false) })
        val pass = passwordField(form)
        var retried = false
        showFormDialog("Thử lại", form, "Mở", onDismiss = {
            pass.text.clear()
            if (!retried) onAbort()
        }) {
            if (hasInvalidPasswordChars(pass.text)) {
                pass.error = "Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng"
                return@showFormDialog false
            }
            retried = true
            onRetry(takePassword(pass))
            true
        }
    }

    fun showExtractDialog(
        archiveName: String,
        view: Opened,
        entries: List<Member>,
        hasSecret: Boolean,
        buildTarget: (LinearLayout, Boolean) -> () -> Uri?,
        onSubmit: (baseName: String, wrapChecked: Boolean, keyOverride: CharArray?, dest: Uri?, allowDirectDownload: Boolean, directPlan: Boolean) -> Unit,
        onDismissWithoutSubmit: () -> Unit
    ) = with(ui) {
        val form = form()
        val total = ZipCore.total(entries)
        form.addView(text("${entries.size} mục   ·   " + formatSize(total).ifBlank { "Không rõ dung lượng" }, 14, muted))
        if (total == null || total > 512L * 1024 * 1024 && total > view.archiveBytes * 100.0) {
            form.addView(text("Kiểm tra dung lượng trống. Chỉ giải nén nguồn tin cậy.", 14, green).apply { setSingleLine(false) })
        }
        val default = Options.stem(archiveName)
        val single = entries.singleOrNull()?.folder == false && Build.VERSION.SDK_INT >= 29
        val where = buildTarget(form, single)
        val wrap = CheckBox(activity).apply { text = "Tạo thư mục riêng"; setTextColor(ink) }
        form.addView(wrap)
        val name = field("Thư mục kết quả").apply { setText(default); visibility = View.GONE }
        form.addView(name, -1, -2)
        wrap.setOnCheckedChangeListener { _, on -> name.visibility = if (on) View.VISIBLE else View.GONE }
        val pass = passwordField(form)
        if (hasSecret) pass.hint = "Dùng mật khẩu đã nhập"
        var submitted = false
        showFormDialog("Giải nén · $archiveName", form, "Giải nén", onDismiss = {
            pass.text.clear()
            if (!submitted) onDismissWithoutSubmit()
        }) {
            val baseName = name.text.toString().trim()
            val wrapChecked = wrap.isChecked
            val plan = runCatching { ExtractionPlan.forSelection(entries, baseName, wrapChecked) }
                .getOrElse {
                    name.error = "Tên không hợp lệ"
                    return@showFormDialog false
                }
            if (hasInvalidPasswordChars(pass.text)) {
                pass.error = "Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng"
                return@showFormDialog false
            }
            val keyOverride = if (pass.length() > 0) takePassword(pass) else null
            submitted = true
            onSubmit(baseName, wrapChecked, keyOverride, where(), single, plan.direct)
            true
        }
    }

    fun formatInfoDetails(row: Row, showLocalPath: Boolean): List<String> = listOfNotNull(
        if (showLocalPath) row.doc?.uri?.path else row.name,
        if (row.dir) {
            val sizeText = row.size?.let { " · ${formatSize(it)}" }.orEmpty()
            "Thư mục$sizeText"
        } else formatSize(row.size),
        if (row.date > 0) ui.date.format(Date(row.date)) else null
    )
}
