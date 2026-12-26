package net.trinhdao.hdzip

import android.app.Activity
import android.app.Dialog
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class UiKit(val activity: Activity, private val prefs: SharedPreferences) {
    val dark: Boolean
        get() = when (prefs.getInt("theme", 0)) {
            1 -> false
            2 -> true
            else -> activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
    val bg: Int get() = Color.parseColor(if (dark) "#101820" else "#FAFCFE")
    val ink: Int get() = Color.parseColor(if (dark) "#EDF4FA" else "#172D44")
    val muted: Int get() = Color.parseColor(if (dark) "#A6B8C8" else "#51677A")
    val green: Int get() = Color.parseColor(if (dark) "#46DCA9" else "#007859")
    val navy: Int get() = Color.parseColor(if (dark) "#192C3D" else "#17395F")
    val white: Int = Color.WHITE
    val date: SimpleDateFormat by lazy { SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()) }

    private val openDialogs = mutableListOf<Dialog>()
    private var activePopup: PopupMenu? = null
    private var destroyed = false

    fun isAlive(): Boolean = !destroyed && !activity.isDestroyed && !activity.isFinishing

    fun dp(n: Int): Int = (activity.resources.displayMetrics.density * n + .5f).toInt()
    fun toast(t: String) = Toast.makeText(activity, t, Toast.LENGTH_LONG).show()

    fun applyEdgeToEdge(topInsetTarget: View, rootInsetTarget: View) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            applyTransparentSystemBars(window)
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = !dark
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootInsetTarget) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInsetTarget.setPadding(0, bars.top, 0, 0)
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    @Suppress("DEPRECATION")
    private fun applyTransparentSystemBars(window: Window) {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    fun box(vertical: Boolean = false): LinearLayout = LinearLayout(activity).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(s: String, sp: Int = 15, c: Int = ink, bold: Boolean = false): TextView = TextView(activity).apply {
        text = s
        textSize = sp.toFloat()
        setTextColor(c)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }

    fun LinearLayout.fill(v: View) = addView(v, LinearLayout.LayoutParams(0, -2, 1f))

    fun action(s: String, color: Int = green, click: () -> Unit): TextView = text(s, 15, color, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        setOnClickListener { click() }
    }

    fun field(hintText: String): EditText = EditText(activity).apply {
        hint = hintText
        isSaveEnabled = false
        setSingleLine()
        textSize = 16f
        setTextColor(ink)
    }

    fun form(): LinearLayout = box(true).apply { setPadding(dp(22), dp(10), dp(22), 0) }

    fun passwordField(form: LinearLayout): EditText {
        val row = box()
        val pass = field("Mật khẩu nếu có").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface = Typeface.DEFAULT
        }
        row.fill(pass)
        val reveal = text("Hiện", 14, green, true).apply { gravity = Gravity.CENTER }
        reveal.setOnClickListener {
            val show = pass.transformationMethod != null
            pass.transformationMethod = if (show) null else PasswordTransformationMethod.getInstance()
            reveal.text = if (show) "Ẩn" else "Hiện"
            pass.setSelection(pass.length())
        }
        row.addView(reveal, dp(50), dp(48))
        form.addView(row, -1, -2)
        return pass
    }

    fun LinearLayout.optionSpinner(caption: String, items: List<String>, weight: Float = 0f): Spinner {
        val col = box(true)
        col.addView(text(caption, 13, muted))
        val spin = Spinner(activity)
        spin.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        col.addView(spin, -1, dp(46))
        if (weight == 0f) addView(col, -1, -2) else addView(col, LinearLayout.LayoutParams(0, -2, weight))
        return spin
    }

    fun tool(toolbar: LinearLayout, icon: String, caption: String, click: (View) -> Unit) {
        val v = text(icon, 24, white).apply {
            gravity = Gravity.CENTER
            contentDescription = caption
            setOnClickListener { click(it) }
        }
        toolbar.addView(v, dp(46), dp(54))
    }

    fun safeDismiss(dialog: Dialog?) {
        if (dialog == null) return
        runCatching {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    fun untrack(dialog: Dialog) {
        openDialogs.remove(dialog)
    }

    fun showTracked(d: Dialog, onDismiss: (() -> Unit)? = null) {
        if (!isAlive()) return
        if (d !in openDialogs) openDialogs.add(d)
        d.setOnDismissListener {
            openDialogs.remove(d)
            onDismiss?.invoke()
        }
        runCatching { d.show() }.onFailure { openDialogs.remove(d) }
    }

    fun showMenu(anchor: View, items: List<Pair<String, () -> Unit>>, isBusy: () -> Boolean) {
        if (isBusy() || activity.isDestroyed || activity.isFinishing) return
        runCatching { activePopup?.dismiss() }
        val popup = PopupMenu(activity, anchor)
        activePopup = popup
        items.forEachIndexed { i, p -> popup.menu.add(0, i, i, p.first) }
        popup.setOnMenuItemClickListener {
            if (!isBusy()) items[it.itemId].second()
            true
        }
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        popup.show()
    }

    fun dismissAll() {
        destroyed = true
        runCatching { activePopup?.dismiss() }
        activePopup = null
        val dialogs = openDialogs.toList().asReversed()
        openDialogs.clear()
        for (d in dialogs) safeDismiss(d)
    }

    inner class GlyphView : View(activity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        lateinit var row: Row

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            p.color = when {
                row.dir -> Color.rgb(240, 166, 46)
                row.archive -> Color.rgb(0, 138, 105)
                else -> Color.rgb(71, 108, 152)
            }
            if (row.dir) {
                c.drawRoundRect(0f, w * .16f, w * .45f, w * .5f, 6f, 6f, p)
                c.drawRoundRect(0f, w * .26f, w, w * .87f, 6f, 6f, p)
                p.color = Color.rgb(255, 193, 73)
                c.drawRoundRect(0f, w * .34f, w, w * .87f, 6f, 6f, p)
                return
            }
            c.drawRoundRect(w * .08f, w * .03f, w * .92f, w * .97f, dp(5).toFloat(), dp(5).toFloat(), p)
            p.color = white
            p.textAlign = Paint.Align.CENTER
            p.isFakeBoldText = true
            p.textSize = w * .24f
            c.drawText(
                row.name.substringAfterLast('.', "FILE").take(4).uppercase(Locale.ROOT),
                w * .5f,
                w * .5f - (p.ascent() + p.descent()) / 2,
                p
            )
        }
    }

    inner class RowHolder(
        val tile: Boolean,
        private val isSelected: (Row) -> Boolean,
        private val hasSelection: () -> Boolean,
        private val onOpen: (Row) -> Unit,
        private val onToggle: (Row) -> Unit,
        private val onHold: (Row) -> Unit
    ) {
        val line = box(tile)
        private val icon = GlyphView()
        private val name = text("", 16)
        private val meta = text("", 12, muted)
        private val stamp = text("", 12, muted)
        private val mark = CheckBox(activity).apply { isFocusable = false }

        init {
            line.tag = this
            line.setPadding(dp(12), dp(5), 0, dp(5))
            line.minimumHeight = dp(64)
            val top = if (tile) box() else line
            top.addView(icon, dp(38), dp(38))
            val col = box(true)
            col.setPadding(if (tile) 0 else dp(12), 0, 0, 0)
            name.ellipsize = TextUtils.TruncateAt.MIDDLE
            col.addView(name, -1, -2)
            val sub = box(tile)
            sub.setPadding(0, dp(3), 0, 0)
            if (tile) sub.addView(meta, -1, -2) else sub.fill(meta)
            sub.addView(stamp)
            col.addView(sub, -1, -2)
            if (tile) {
                top.fill(View(activity))
                line.addView(top, -1, -2)
                line.addView(col, -1, -2)
            } else line.fill(col)
            top.addView(mark, dp(46), dp(48))
        }

        fun bind(row: Row) {
            icon.row = row
            icon.invalidate()
            mark.isChecked = isSelected(row)
            mark.contentDescription = "Chọn " + row.name
            line.setBackgroundColor(if (mark.isChecked) 0x2210B981 else bg)
            name.text = row.name
            meta.text = when {
                row.dir && row.doc == null -> {
                    val totalText = row.size?.let { " · ${formatSize(it)}" }.orEmpty()
                    "${row.members.size} mục$totalText"
                }
                row.dir -> "Thư mục"
                else -> formatSize(row.size)
            }
            stamp.text = if (row.date > 0) date.format(Date(row.date)) else ""
            line.setOnClickListener { if (hasSelection()) onToggle(row) else onOpen(row) }
            val hold = View.OnLongClickListener {
                onHold(row)
                true
            }
            line.setOnLongClickListener(hold)
            icon.setOnLongClickListener(hold)
            mark.setOnLongClickListener(hold)
            icon.setOnClickListener { onToggle(row) }
            mark.setOnClickListener { onToggle(row) }
        }
    }

    fun createRowAdapter(
        getRows: () -> List<Row>,
        isGrid: () -> Boolean,
        isSelected: (Row) -> Boolean,
        hasSelection: () -> Boolean,
        onOpen: (Row) -> Unit,
        onToggle: (Row) -> Unit,
        onHold: (Row) -> Unit
    ): BaseAdapter = object : BaseAdapter() {
        override fun getCount(): Int = getRows().size
        override fun getItem(position: Int): Row = getRows()[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val gridNow = isGrid()
            val holder = (old?.tag as? RowHolder)?.takeIf { it.tile == gridNow }
                ?: RowHolder(gridNow, isSelected, hasSelection, onOpen, onToggle, onHold)
            holder.bind(getRows()[position])
            return holder.line
        }
    }
}
