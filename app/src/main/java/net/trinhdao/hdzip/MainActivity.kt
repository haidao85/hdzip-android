package net.trinhdao.hdzip

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.*
import android.widget.*
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val navy=Color.rgb(26,58,99)
    private val green=Color.rgb(4,116,85)
    private val muted=Color.rgb(68,92,118)
    private val light=Color.rgb(230,239,248)
    private val white=Color.WHITE
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private lateinit var page:LinearLayout
    private lateinit var unpackButton:Button
    private lateinit var packButton:Button
    private lateinit var choose:Button
    private lateinit var chooseDir:Button
    private lateinit var browse:Button
    private lateinit var formatRow:LinearLayout
    private lateinit var format:Spinner
    private lateinit var level:Spinner
    private lateinit var cpu:Spinner
    private lateinit var hint:TextView
    private lateinit var source:TextView
    private lateinit var wrap:CheckBox
    private lateinit var naming:LinearLayout
    private lateinit var location:Button
    private var lastTree:Uri?=null
    private var lastLabel=""
    private lateinit var name:EditText
    private lateinit var suffix:TextView
    private lateinit var nameTitle:TextView
    private lateinit var password:EditText
    private lateinit var start:Button
    private lateinit var bar:ProgressBar
    private lateinit var status:TextView
    private lateinit var detail:TextView
    private val levels=listOf(0,1,3,5,7,9)
    private val workers=listOf(0,1,2,4,6,8)
    private var packing=false
    private var files=emptyList<Uri>()
    private var folder:Uri?=null
    private var opened:Opened?=null
    private var picked=emptyList<Member>()
    private var observedName=""
    private var busy=false
    @Volatile private var stopped=false
    private val storage by lazy {
        Storage(contentResolver,cacheDir,File(applicationInfo.nativeLibraryDir,"lib7zz.so"),{ stopped }) {
            stage,bytes,total,elapsed -> runOnUiThread { if(busy && !stopped) update(stage,bytes,total,elapsed) }
        }
    }

    private fun shape(color:Int,r:Int=14)=GradientDrawable().apply {
        setColor(color)
        cornerRadius=dp(r).toFloat()
    }
    private fun <T:View> LinearLayout.put(v:T,gap:Int=0,weight:Float=0f):T {
        addView(v,LinearLayout.LayoutParams(if(weight>0) 0 else -1,-2,weight).apply {
            topMargin=dp(gap)
            if(orientation==LinearLayout.HORIZONTAL && childCount>0) leftMargin=dp(8)
        })
        return v
    }
    private fun box(vertical:Boolean=false)=LinearLayout(this).apply {
        orientation=if(vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun label(title:String,size:Int=14,bold:Boolean=false,tint:Int=navy)=TextView(this).apply {
        text=title
        textSize=size.toFloat()
        setTextColor(tint)
        if(bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun button(title:String,color:Int=navy,action:()->Unit)=Button(this).apply {
        text=title
        isAllCaps=false
        textSize=15f
        minHeight=dp(48)
        setPadding(dp(6),dp(8),dp(6),dp(8))
        background=shape(color)
        setTextColor(if(color==white) green else white)
        setOnClickListener { action() }
    }
    private fun field(placeholder:String)=EditText(this).apply {
        setSingleLine()
        setTextColor(navy)
        setHintTextColor(muted)
        textSize=16f
        hint=placeholder
        background=shape(white)
        setPadding(dp(14),dp(12),dp(14),dp(12))
        minHeight=dp(48)
        isSaveEnabled=false
    }
    private fun dropdown(items:List<String>)=Spinner(this).apply {
        adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_item,items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        minimumHeight=dp(48)
        background=shape(white)
        setPadding(dp(6),0,dp(4),0)
        isSaveEnabled=false
    }
    private fun View.show(value:Boolean) { visibility=if(value) View.VISIBLE else View.GONE }
    private fun fmt()=Options.formats[format.selectedItemPosition.coerceAtLeast(0)]
    private fun options()=Options(fmt(),levels[level.selectedItemPosition.coerceAtLeast(0)],
        workers[cpu.selectedItemPosition.coerceAtLeast(0)])
    private fun ready()=files.isNotEmpty() || folder!=null
    private fun render() {
        val opt=options()
        val store=Options.store(observedName) && files.size==1 && folder==null
        listOf(unpackButton,packButton).forEachIndexed { i,b ->
            val active=(i==1)==packing
            b.background=shape(if(active) navy else light)
            b.setTextColor(if(active) white else navy)
        }
        choose.text=if(packing) "＋  Chọn tệp" else "＋  Chọn tệp nén"
        chooseDir.show(packing)
        formatRow.show(packing)
        suffix.show(packing)
        suffix.text="."+opt.format
        wrap.show(!packing)
        wrap.isEnabled=!busy
        nameTitle.show(packing || wrap.isChecked)
        naming.show(packing || wrap.isChecked)
        location.show(!packing)
        location.isEnabled=!busy
        location.text=when {
            lastTree!=null -> "Nơi lưu: $lastLabel  ·  Đổi"
            android.os.Build.VERSION.SDK_INT>=29 -> "Một tệp → Tải xuống  ·  Đổi nơi lưu"
            else -> "Chọn nơi lưu"
        }
        nameTitle.text=if(packing) "Tên tệp nén" else "Tên thư mục kết quả"
        password.show(!packing || opt.supportsPassword)
        browse.show(!packing && ready() && !busy)
        browse.text=if(opened==null) "Duyệt nội dung" else "Chọn mục  ·  ${picked.size}/${opened!!.entries.size}"
        hint.text=when {
            !packing && wrap.isChecked -> "Tạo thư mục mới theo tên bên dưới."
            !packing -> "Giữ nguyên tệp hoặc thư mục duy nhất. Nhiều mục sẽ được gom theo tên tệp nén."
            opt.raw -> "Chỉ nén một tệp. Để nén thư mục, chọn TAR.${opt.format.uppercase()}."
            opt.format=="tar" -> "TAR đóng gói nguyên bản, không nén và không đặt mật khẩu."
            store && opt.supportsPassword -> "Tệp đã nén sẵn. Nên dùng Store để tiết kiệm thời gian."
            opt.compound -> "Tạo TAR trước khi nén. Cần thêm bộ nhớ trong cho tệp tạm."
            else -> "Chọn mức nén thấp để tăng tốc, mức cao để ưu tiên dung lượng."
        }
        val editable=!busy
        listOf(choose,chooseDir,format,cpu,password,packButton,unpackButton,name).forEach { it.isEnabled=editable }
        level.isEnabled=editable && fmt()!="tar"
        level.alpha=if(level.isEnabled) 1f else .45f
        start.text=when {
            busy -> "Hủy tác vụ"
            packing -> "Chọn nơi lưu và nén"
            opened!=null && picked.size!=opened!!.entries.size -> "Giải nén mục đã chọn"
            else -> "Giải nén tất cả"
        }
        start.isEnabled=if(busy) !stopped else ready() && (opened==null || picked.isNotEmpty())
        start.alpha=if(start.isEnabled) 1f else .45f
        bar.show(busy)
    }
    private fun setMode(value:Boolean) {
        if(busy) return
        discard()
        packing=value
        files=emptyList()
        folder=null
        observedName=""
        name.setText("")
        password.text.clear()
        source.text=if(packing) "Chọn tệp hoặc một thư mục" else "Chọn tệp để duyệt hoặc giải nén"
        status.text=""
        detail.text=""
        render()
    }
    private fun discard() {
        opened?.let { thread { Storage.remove(it.root) } }
        opened=null
        picked=emptyList()
    }
    private fun suggest() {
        val opt=fmt()
        level.setSelection(if(opt=="tar" || (opt in listOf("7z","zip") &&
            files.size==1 && Options.store(observedName))) 0 else 1)
        render()
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.statusBarColor=Color.TRANSPARENT
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val scroll=ScrollView(this)
        scroll.setBackgroundColor(Color.rgb(244,248,252))
        scroll.setOnApplyWindowInsetsListener { view,insets ->
            view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            insets
        }
        page=box(true).apply { setPadding(dp(18),dp(16),dp(18),dp(24)) }
        scroll.addView(page)
        setContentView(scroll)
        val header=page.put(box())
        header.addView(ImageView(this).apply { setImageResource(R.drawable.icon) },dp(42),dp(42))
        header.put(label("HDZip",26,true),weight=1f)
        header.addView(label("0.3.1  BETA",12,true,green))
        val tabs=page.put(box(),18)
        unpackButton=tabs.put(button("Giải nén") { if(packing) setMode(false) },weight=1f)
        packButton=tabs.put(button("Nén") { if(!packing) setMode(true) },weight=1f)
        source=page.put(label("",16,true).apply { maxLines=3 },18)
        val buttons=page.put(box(),10)
        choose=buttons.put(button("",white) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type="*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE,packing)
            },1)
        },weight=1f)
        chooseDir=buttons.put(button("Chọn thư mục",white) { tree(2) },weight=1f)
        formatRow=page.put(box(true),16)
        val a=formatRow.put(box())
        val b=formatRow.put(box(),6)
        fun menu(title:String,items:List<String>,width:Float):Spinner {
            a.put(label("$title ▾",13,true),weight=width)
            return b.put(dropdown(items),weight=width)
        }
        format=menu("Định dạng",Options.formats.map { it.uppercase() },1.2f)
        level=menu("Mức nén",listOf("Store","Nhanh nhất","Nhanh","Thường","Cao","Tối đa"),1.35f)
        cpu=menu("Luồng",listOf("Tự động","1","2","4","6","8"),1.05f)
        hint=page.put(label("",13,false,muted),10)
        wrap=page.put(CheckBox(this).apply {
            text="Tạo thư mục riêng"
            setTextColor(navy)
            isSaveEnabled=false
        },6)
        location=page.put(button("",white) {
            if(lastTree==null) tree(4) else {
                val reset=if(android.os.Build.VERSION.SDK_INT>=29) "Tự động (một tệp vào Tải xuống)" else "Hỏi khi lưu"
                AlertDialog.Builder(this).setTitle("Nơi lưu khi giải nén")
                    .setItems(arrayOf("Chọn thư mục khác",reset)) { _,index ->
                        if(index==0) tree(4) else { lastTree=null; render() }
                    }.show()
            }
        },6)
        nameTitle=page.put(label("",14,true),14)
        naming=page.put(box(),6)
        name=naming.put(field("Tên kết quả"),weight=1f)
        suffix=label("",16,true,green)
        naming.addView(suffix)
        password=page.put(field("Mật khẩu nếu có").apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface=Typeface.DEFAULT
        },10)
        browse=page.put(button("Duyệt nội dung",white) { if(opened==null) load() else browser() },10)
        start=page.put(button("",green) { if(busy) cancel() else destination() },14)
        bar=page.put(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=100
            progressTintList=ColorStateList.valueOf(green)
        },10)
        status=page.put(label("",15,true),8)
        detail=page.put(label("",13,false,muted),4)
        page.put(label("7-Zip 26.06   •   Xử lý trên thiết bị\nGiữ ứng dụng mở đến khi hoàn tất. Một số tác vụ cần bộ nhớ tạm.",13,false,muted),16)
        format.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long) { suggest() }
            override fun onNothingSelected(p:AdapterView<*>?) {}
        }
        wrap.setOnCheckedChangeListener { _,_-> render() }
        setMode(false)
    }
    private fun tree(code:Int)=startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),code)
    private fun destination() {
        val opt=options()
        if(packing && opt.raw && (folder!=null || files.size!=1)) {
            status.text="Định dạng này chỉ nhận một tệp. Hãy chọn TAR.${opt.format.uppercase()}."
            return
        }
        if(packing && opt.supportsPassword && opt.format=="zip" && password.text.any { it.code !in 32..126 }) {
            password.error="Dùng mật khẩu không dấu hoặc chọn 7Z"
            return
        }
        if(packing && !opt.supportsPassword) password.text.clear()
        val base=baseName()
        if((packing || wrap.isChecked) && runCatching { ZipCore.safeName(base); ZipCore.safeName(base+if(packing) "."+fmt() else "") }.isFailure) {
            name.error="Kiểm tra tên, độ dài và dấu phân cách"
            return
        }
        if(!packing && opened==null) load(true) else confirmSize()
    }
    private fun baseName():String {
        val value=name.text.toString().trim()
        return if(packing && value.endsWith("."+fmt(),true)) value.dropLast(fmt().length+1) else value
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if(busy || result!=RESULT_OK || data==null) return
        if(code==3 || code==4) {
            val tree=data.data ?: return
            if(!packing) {
                lastTree=tree
                lastLabel=runCatching { storage.info(Storage.folderUri(tree)).path }.getOrDefault("Đã chọn")
                render()
            }
            if(code==3) checkName(tree)
            return
        }
        if(code !in 1..2) return
        val clip=data.clipData
        val list=if(clip!=null) List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull().distinct()
            else listOfNotNull(data.data)
        if(list.isEmpty()) return
        discard()
        files=if(code==1) list else emptyList()
        folder=if(code==2) list.first() else null
        val uri=folder?.let { Storage.folderUri(it) } ?: list.first()
        observedName=runCatching { storage.info(uri).path }.getOrDefault("HDZip")
        source.text=if(list.size>1) "${list.size} tệp  ·  $observedName…" else observedName
        name.setText(if(folder!=null) observedName else Options.stem(observedName))
        status.text=""
        detail.text=""
        if(packing && options().raw && (folder!=null || list.size>1)) format.setSelection(0)
        suggest()
    }
    private fun load(thenSave:Boolean=false) {
        val uri=files.single()
        task { pass ->
            val result=storage.open(uri,pass)
            val callback:()->Unit={
                if(isDestroyed || stopped) thread { Storage.remove(result.root) }
                else {
                    opened=result
                    picked=result.entries
                    render()
                    status.text="${picked.size} mục  ·  ${sizeText(ZipCore.total(picked))}"
                    if(thenSave) confirmSize() else browser()
                }
            }
            callback
        }
    }
    private fun layoutPlan()=ExtractionPlan.forSelection(picked,
        if(wrap.isChecked) baseName() else Options.stem(observedName),wrap.isChecked)

    private fun saveOrChoose() {
        if(packing) return tree(3)
        val plan=runCatching { layoutPlan() }.getOrElse {
            status.text=it.message ?: "Không thể xác định tên kết quả"
            return
        }
        if(lastTree!=null || plan.direct && android.os.Build.VERSION.SDK_INT>=29) execute(lastTree)
        else tree(3)
    }
    private fun confirmSize() {
        val archive=opened?.archive
        val bytes=ZipCore.total(picked)
        if(archive!=null && (bytes==null || bytes>512L*1024*1024 && bytes>archive.length()*100.0)) {
            AlertDialog.Builder(this).setTitle("Kiểm tra dung lượng giải nén")
                .setMessage("Tệp nguồn ${sizeText(archive.length())}. Kết quả dự kiến ${sizeText(bytes)}. Chỉ tiếp tục nếu bạn tin cậy tệp này.")
                .setPositiveButton("Tiếp tục") { _,_-> saveOrChoose() }.setNegativeButton("Hủy",null).show()
        } else saveOrChoose()
    }
    private fun checkName(dest:Uri) {
        if(!packing) { execute(dest); return }
        val target=baseName()+"."+fmt()
        task {
            val existing=storage.conflict(dest,target)
            val next:()->Unit={
                if(!isDestroyed && !stopped) {
                    if(existing==null) execute(dest)
                    else {
                        status.text="Đã có $target"
                        AlertDialog.Builder(this).setTitle("Tên tệp đã tồn tại")
                            .setMessage(target)
                            .setPositiveButton("Đánh số") { _,_-> execute(dest) }
                            .setNegativeButton("Đổi tên") { _,_-> name.requestFocus(); name.selectAll() }
                            .setNeutralButton("Ghi đè") { _,_->
                                AlertDialog.Builder(this).setTitle("Thay thế $target?")
                                    .setMessage("Bản cũ sẽ bị xóa sau khi lưu thành công bản mới.")
                                    .setPositiveButton("Thay thế") { _,_-> execute(dest,existing) }
                                    .setNegativeButton("Hủy",null).show()
                            }.show()
                    }
                }
            }
            next
        }
    }
    private fun execute(dest:Uri?,overwrite:Uri?=null) {
        val src=files
        val srcDir=folder
        val base=baseName()
        val selected=picked
        val view=opened
        val opt=options()
        val compress=packing
        val plan=if(compress) null else layoutPlan()
        task { pass ->
            val result=if(compress) storage.pack(src,srcDir,requireNotNull(dest),base,opt,pass,overwrite)
                else storage.extract(requireNotNull(view),selected,dest,requireNotNull(plan),pass)
            val callback:()->Unit={
                status.text="Đã lưu $result"
                password.text.clear()
                discard()
                render()
            }
            callback
        }
    }
    private fun cancel() {
        stopped=true
        start.isEnabled=false
        status.text="Đang hủy…"
    }
    private fun task(action:(CharArray)->()->Unit) {
        busy=true
        stopped=false
        render()
        status.text="Đang chuẩn bị…"
        detail.text=""
        bar.isIndeterminate=true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val secret=CharArray(password.length()) { password.text[it] }
        thread {
            val finish:()->Unit=try { action(secret) } catch(e:Exception) {
                val text=if(stopped || e is CancellationException) "Đã hủy tác vụ"
                    else e.message ?: "Không hoàn tất. Kiểm tra tệp và thư mục lưu."
                val failure:()->Unit={ status.text=text }
                failure
            } finally { secret.fill(' ') }
            runOnUiThread {
                busy=false
                if(!isDestroyed) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    detail.text=""
                    render()
                    finish()
                } else {
                    discard()
                    if(!packing) finish()
                }
            }
        }
    }
    private fun sizeText(n:Long?):String=when {
        n==null -> "Chưa rõ dung lượng"
        n<1024 -> "$n B"
        n<1048576 -> "%.1f KiB".format(n/1024.0)
        n<1073741824 -> "%.1f MiB".format(n/1048576.0)
        else -> "%.2f GiB".format(n/1073741824.0)
    }
    private fun update(phase:String,done:Long,total:Long?,elapsed:Long) {
        val pct=if(total!=null && total>0) (done*100.0/total).toInt().coerceIn(0,100) else null
        bar.isIndeterminate=pct==null
        if(pct!=null) bar.progress=pct
        status.text=phase+(pct?.let { "  ·  $it%" } ?: "")
        detail.text=if(done<=0 || elapsed<=0) "" else {
            val speed=(1000.0*done/elapsed).toLong().coerceAtLeast(1)
            val secs=if(total!=null && total>done) (total-done)/speed else 0
            sizeText(done)+"  ·  "+sizeText(speed)+"/s"+if(secs>0) "  ·  Còn ~${secs/60}p ${secs%60}s" else ""
        }
    }
    override fun onDestroy() {
        stopped=true
        if(!busy) discard()
        super.onDestroy()
    }
    private fun browser() {
        val all=opened?.entries ?: return
        val chosen=picked.toMutableSet()
        val panel=box(true).apply { setPadding(dp(16),dp(8),dp(16),0) }
        val path=panel.put(label("",15,true))
        val tools=panel.put(box(),8)
        val list=ListView(this)
        panel.addView(list,LinearLayout.LayoutParams(-1,(resources.displayMetrics.heightPixels*.40).toInt()))
        val count=panel.put(label("",14,true,green),6)
        val dialog=AlertDialog.Builder(this).setTitle("Nội dung tệp nén").setView(panel)
            .setPositiveButton("Xong",null).setNegativeButton("Đóng",null).create()
        var prefix=""
        data class Row(val title:String,val folder:Boolean,val members:List<Member>)
        var rows=emptyList<Row>()
        fun indicator() {
            count.text="Đã chọn ${chosen.size}/${all.size} mục"
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled=chosen.isNotEmpty()
        }
        fun refresh() {
            path.text=if(prefix.isEmpty()) observedName else "… / "+prefix.removeSuffix("/").replace("/"," / ")
            val visible=if(prefix.isEmpty()) all else all.filter { it.path.startsWith(prefix) }
            rows=visible.groupBy { it.path.removePrefix(prefix).substringBefore('/') }.map { (title,set) ->
                Row(title,set.any { it.folder || it.path!=prefix+title },set)
            }.sortedWith(compareByDescending<Row> { it.folder }.thenBy { it.title.lowercase() })
            tools.getChildAt(0).isEnabled=prefix.isNotEmpty()
            (list.adapter as? BaseAdapter)?.notifyDataSetChanged()
            list.setSelection(0)
            indicator()
        }
        tools.put(button("↑  Lên",navy) {
            prefix=prefix.removeSuffix("/").substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
            refresh()
        },weight=1f)
        tools.put(button("Tất cả",green) { chosen.addAll(all); refresh() },weight=1f)
        tools.put(button("Bỏ chọn",navy) { chosen.clear(); refresh() },weight=1f)
        list.adapter=object:BaseAdapter() {
            override fun getCount()=rows.size
            override fun getItem(position:Int)=rows[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,old:View?,parent:ViewGroup):View {
                val row=rows[position]
                val line=box()
                val check=CheckBox(this@MainActivity)
                line.addView(check,dp(46),dp(60))
                val group=line.put(box(true),weight=1f)
                group.put(label(row.title,15,row.folder).apply { maxLines=2 })
                val n=row.members.count { it in chosen }
                group.put(label(if(row.folder) "Thư mục  ·  $n/${row.members.size} mục" else
                    sizeText(row.members.single().size),12,false,muted))
                check.isChecked=n==row.members.size
                check.contentDescription="Chọn "+row.title
                check.setOnCheckedChangeListener { _,on ->
                    if(on) chosen.addAll(row.members) else row.members.forEach { chosen.remove(it) }
                    indicator()
                    notifyDataSetChanged()
                }
                if(row.folder) line.addView(label("›",25,true,green))
                line.setOnClickListener {
                    if(row.folder) { prefix+=row.title+"/"; refresh() } else check.toggle()
                }
                return line
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            picked=all.filter { it in chosen }
            status.text="${picked.size} mục  ·  ${sizeText(ZipCore.total(picked))}"
            render()
            dialog.dismiss()
        }
        refresh()
    }
}
