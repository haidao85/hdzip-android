package net.trinhdao.hdzip

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.*
import android.widget.*
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val navy = Color.rgb(23,54,95)
    private val green = Color.rgb(4,116,85)
    private fun dp(n:Int) = (resources.displayMetrics.density*n).toInt()
    private lateinit var page: LinearLayout
    private lateinit var extract: Button
    private lateinit var pack: Button
    private lateinit var choose: Button
    private lateinit var start: Button
    private lateinit var status: TextView
    private lateinit var selected: TextView
    private lateinit var password: EditText
    private lateinit var progress: ProgressBar
    private lateinit var formats: RadioGroup
    private var packing = false
    private var files = emptyList<Uri>()
    private var busy = false
    @Volatile private var stopped = false

    private fun paint(color:Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }
    private fun <T:View> add(v:T, gap:Int=12):T {
        page.addView(v,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(gap) })
        return v
    }
    private fun label(s:String,size:Int,bold:Boolean=false) = TextView(this).apply {
        text=s
        textSize=size.toFloat()
        setTextColor(navy)
        if (bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun button(title:String,action:()->Unit) = Button(this).apply {
        text=title
        isAllCaps=false
        textSize=16f
        minHeight=dp(54)
        background=paint(navy)
        setTextColor(Color.WHITE)
        setOnClickListener { action() }
    }
    private fun mode(value:Boolean) {
        packing=value
        formats.visibility=if (packing) View.VISIBLE else View.GONE
        files=emptyList()
        password.text.clear()
        listOf(extract,pack).forEachIndexed { index,b ->
            val active = (index==1)==packing
            b.background=paint(if (active) navy else Color.rgb(224,234,244))
            b.setTextColor(if (active) Color.WHITE else navy)
        }
        selected.text=if (packing) "Chọn một hoặc nhiều tệp để nén." else "Chọn tệp nén, 7Z hoặc RAR để giải nén."
        choose.text=if (packing) "＋  Chọn tệp" else "＋  Chọn tệp nén"
        start.text="Chọn thư mục lưu"
        start.isEnabled=false
        start.alpha=.45f
        status.text=""
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val scroll=ScrollView(this)
        scroll.setBackgroundColor(Color.rgb(245,249,253))
        scroll.setOnApplyWindowInsetsListener { view,insets ->
            view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            insets
        }
        page=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(22),dp(20),dp(22),dp(24))
        }
        scroll.addView(page)
        setContentView(scroll)
        val header=add(LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL })
        header.addView(ImageView(this).apply { setImageResource(R.drawable.icon) },dp(54),dp(54))
        header.addView(label("  HDZip",32,true))
        header.addView(label("    0.2  BETA",12,true).apply { setTextColor(green) })
        val row=add(LinearLayout(this),28)
        extract=button("Giải nén") { mode(false) }
        pack=button("Nén") { mode(true) }
        row.addView(extract,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(pack,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(8) })
        formats=add(RadioGroup(this).apply { orientation=RadioGroup.HORIZONTAL })
        listOf("ZIP","7Z").forEachIndexed { i, format ->
            formats.addView(RadioButton(this).apply {
                id=View.generateViewId()
                text=format
                textSize=17f
                setTextColor(navy)
                minHeight=dp(48)
            },LinearLayout.LayoutParams(0,-2,1f))
            if(i==0) formats.check(formats.getChildAt(0).id)
        }
        selected=add(label("",17,true).apply { maxLines=5 },28)
        choose=add(button("") {
            val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type="*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE,packing)
            }
            startActivityForResult(intent,1)
        })
        choose.background=paint(Color.WHITE)
        choose.setTextColor(green)
        password=add(EditText(this).apply {
            hint="Mật khẩu nếu có"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false
            setTextColor(navy)
            textSize=16f
            setSingleLine()
            setPadding(dp(16),dp(14),dp(16),dp(14))
            background=paint(Color.WHITE)
        })
        start=add(button("") {
            if (busy) {
                stopped=true
                start.isEnabled=false
                status.text="Đang hủy…"
            } else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),2)
        },20)
        start.background=paint(green)
        progress=add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate=true
            visibility=View.GONE
        })
        status=add(label("",16,true))
        add(label("7-Zip 26.06  •  Tối đa 16 GiB\nGiữ ứng dụng mở trong khi xử lý. Cần bộ nhớ trong trống cho cả tệp nguồn và kết quả tạm.",14).apply {
            setLineSpacing(dp(4).toFloat(),1f)
            setTextColor(Color.rgb(74,98,120))
        },22)
        mode(false)
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if (result!=RESULT_OK || data==null || busy) return
        if (code==1) {
            val clip=data.clipData
            files=if (clip==null) listOfNotNull(data.data)
                else List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull().distinct()
            if (files.isEmpty()) return mode(packing)
            val first=runCatching { Storage(contentResolver).name(files.first()) }.getOrDefault("Tệp đã chọn")
            selected.text=if (files.size==1) first else "${files.size} tệp  •  $first…"
            status.text=""
            start.isEnabled=true
            start.alpha=1f
        } else if (code==2 && files.isNotEmpty()) data.data?.let { execute(it) }
    }
    private fun execute(tree:Uri) {
        if (packing && formats.checkedRadioButtonId==formats.getChildAt(0).id && password.text.any { it.code !in 32..126 }) {
            password.error="Dùng mật khẩu không dấu hoặc chọn định dạng 7Z"
            return
        }
        val secret=password.text.toString().toCharArray()
        password.text.clear()
        busy=true
        stopped=false
        val controls=listOf(extract,pack,choose,password)
        controls.forEach { it.isEnabled=false }
        progress.visibility=View.VISIBLE
        start.text="Hủy tác vụ"
        status.text="Đang chuẩn bị…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val format=if (!packing) null else if (formats.checkedRadioButtonId==formats.getChildAt(0).id) "zip" else "7z"
        val binary=java.io.File(applicationInfo.nativeLibraryDir,"lib7zz.so")
        val choices=List(formats.childCount) { formats.getChildAt(it) }
        choices.forEach { it.isEnabled=false }
        thread {
            val message=try {
                val saved=Storage(contentResolver).run(files,tree,format,secret,binary,cacheDir,{ stopped }) { phase ->
                    runOnUiThread { if (!stopped) status.text=phase }
                }
                "Đã lưu $saved"
            } catch (_:CancellationException) {
                "Đã hủy tác vụ"
            } catch (e:Exception) {
                e.message ?: "Không thể hoàn tất. Kiểm tra quyền ghi và dung lượng trống."
            } finally { secret.fill(' ') }
            runOnUiThread {
                if (!isDestroyed) {
                    busy=false
                    choices.forEach { it.isEnabled=true }
                    controls.forEach { it.isEnabled=true }
                    start.isEnabled=true
                    start.text="Chọn thư mục lưu"
                    progress.visibility=View.GONE
                    status.text=message
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }
    override fun onDestroy() {
        stopped=true
        super.onDestroy()
    }
}
