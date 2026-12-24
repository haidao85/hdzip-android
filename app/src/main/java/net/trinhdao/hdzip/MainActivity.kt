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
        files=emptyList()
        password.text.clear()
        listOf(extract,pack).forEachIndexed { index,b ->
            val active = (index==1)==packing
            b.background=paint(if (active) navy else Color.rgb(224,234,244))
            b.setTextColor(if (active) Color.WHITE else navy)
        }
        selected.text=if (packing) "Chọn một hoặc nhiều tệp để tạo ZIP." else "Chọn một tệp ZIP để giải nén."
        choose.text=if (packing) "＋  Chọn tệp" else "＋  Chọn tệp ZIP"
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
        header.addView(label("    0.1  BETA",12,true).apply { setTextColor(green) })
        val row=add(LinearLayout(this),28)
        extract=button("Giải nén") { mode(false) }
        pack=button("Nén ZIP") { mode(true) }
        row.addView(extract,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(pack,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(8) })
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
        add(label("Xử lý trên thiết bị  •  Tối đa 16 GiB\nGiữ ứng dụng mở trong khi xử lý. Kết quả được lưu riêng trong thư mục bạn chọn.",14).apply {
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
        thread {
            val message=try {
                val saved=Storage(contentResolver).run(files,tree,packing,secret,{ stopped }) { count ->
                    runOnUiThread { if (!stopped) status.text="Đang xử lý · ${count/1048576} MiB" }
                }
                "Đã lưu $saved"
            } catch (_:CancellationException) {
                "Đã hủy tác vụ"
            } catch (e:net.lingala.zip4j.exception.ZipException) {
                "Không đọc được ZIP. Kiểm tra mật khẩu và tệp nguồn."
            } catch (e:Exception) {
                e.message ?: "Không thể hoàn tất. Kiểm tra quyền ghi và dung lượng trống."
            } finally { secret.fill(' ') }
            runOnUiThread {
                if (!isDestroyed) {
                    busy=false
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
