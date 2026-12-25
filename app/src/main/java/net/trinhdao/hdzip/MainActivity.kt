package net.trinhdao.hdzip

import android.app.*
import android.content.*
import android.content.res.*
import android.graphics.*
import android.graphics.drawable.*
import android.net.Uri
import android.os.*
import android.text.*
import android.text.method.PasswordTransformationMethod
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.webkit.MimeTypeMap
import java.io.File
import java.util.Date
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private data class Row(val name:String,val dir:Boolean,val size:Long?,val date:Long=0,
        val doc:InputDoc?=null,val members:List<Member> = emptyList()) {
        val archive get()=!dir && name.substringAfterLast('.',"").lowercase() in
            listOf("zip","7z","rar","tar","xz","bz2","gz","tgz","tbz2","txz","iso","zst")
    }
    private val dark get()=when(prefs.getInt("theme",0)) {
        1 -> false
        2 -> true
        else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    private val bg get()=Color.parseColor(if(dark) "#101820" else "#FAFCFE")
    private val ink get()=Color.parseColor(if(dark) "#EDF4FA" else "#172D44")
    private val muted get()=Color.parseColor(if(dark) "#A6B8C8" else "#51677A")
    private val green get()=Color.parseColor(if(dark) "#46DCA9" else "#007859")
    private val navy get()=Color.parseColor(if(dark) "#192C3D" else "#17395F")
    private val white=Color.WHITE
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private val prefs by lazy { getSharedPreferences("files",MODE_PRIVATE) }
    private val stack=mutableListOf<Pair<Uri,String>>()
    private var archive:Opened?=null
    private var archiveName=""
    private var prefix=""
    private var secret=charArrayOf()
    private val selection=linkedSetOf<Row>()
    private val current get()=stack.lastOrNull()?.first
    private var disk=listOf<Row>()
    private var shown=listOf<Row>()
    private var sorting=0
    private lateinit var title:TextView
    private lateinit var path:TextView
    private lateinit var toolbar:LinearLayout
    private lateinit var label:TextView
    private lateinit var list:GridView
    private lateinit var parentButton:TextView
    private lateinit var layoutButton:TextView
    private var grid=false
    private var hidden=false
    private var clipboard=listOf<File>()
    private var cutting=false
    private var pendingAccess=false
    private val localMode get()=current?.scheme=="file"
    private val rootDir get()=storage.local.root
    private fun allAccess()=if(Build.VERSION.SDK_INT>=30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED
    private fun requestStorage() {
        pendingAccess=true
        if(Build.VERSION.SDK_INT>=30) {
            runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:$packageName")))
            }.recoverCatching {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.onFailure { pendingAccess=false;toast("Hãy bật quyền quản lý tất cả tệp cho HDZip trong Cài đặt") }
        } else requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE,android.Manifest.permission.WRITE_EXTERNAL_STORAGE),10)
    }
    override fun onResume() {
        super.onResume()
        if(pendingAccess && Build.VERSION.SDK_INT>=30) finishAccess()
        if(localMode && !allAccess() && !busy) {
            release();stack.clear();disk=emptyList();clipboard=emptyList();reset()
        }
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==10) finishAccess()
    }
    private fun finishAccess() {
        pendingAccess=false
        if(allAccess()) navigate(rootDir) else toast("Chưa cấp quyền. Bạn vẫn có thể dùng bộ chọn Android.")
    }
    private fun navigate(dir:File) {
        val chain=runCatching {
            storage.local.checked(dir,true)
            generateSequence(dir) { if(it==rootDir) null else it.parentFile }.toList().asReversed()
                .map { Uri.fromFile(it) to if(it==rootDir) "Bộ nhớ máy" else it.name }
        }.getOrElse { toast("Không mở được đường dẫn");return }
        loadDisk(chain)
    }
    private lateinit var empty:LinearLayout
    private lateinit var filter:EditText
    private lateinit var plus:TextView
    private lateinit var bottom:LinearLayout
    private var pending:((Uri?)->Unit)?=null
    private var busy=false
    @Volatile private var stop=false
    private var meter:ProgressBar?=null
    private var message:TextView?=null
    private val storage by lazy { Storage(contentResolver,cacheDir,File(applicationInfo.nativeLibraryDir,"lib7zz.so"),{stop}) {
        stage,bytes,total,ms -> runOnUiThread {
            val pct=if(total!=null && total>0) (bytes*100.0/total).toInt().coerceIn(0,100) else null
            meter?.isIndeterminate=pct==null
            if(pct!=null) meter?.progress=pct
            val speed=if(ms>0) (bytes*1000.0/ms).toLong() else 0L
            val eta=if(speed>0 && total!=null && total>bytes) " · ~${(total-bytes)/speed}s" else ""
            message?.text=stage+(pct?.let { "  $it%" } ?: "")+
                if(speed>0) "\n${size(bytes)} · ${size(speed)}/s$eta" else ""
        }
    } }
    private fun size(n:Long?):String=when {
        n==null -> ""
        n<1024 -> "$n B"
        n<1048576 -> "%.1f KB".format(n/1024.0)
        n<1073741824 -> "%.1f MB".format(n/1048576.0)
        else -> "%.2f GB".format(n/1073741824.0)
    }
    private fun toast(t:String)=Toast.makeText(this,t,Toast.LENGTH_LONG).show()
    private fun box(vertical:Boolean=false)=LinearLayout(this).apply {
        orientation=if(vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun text(s:String,sp:Int=15,c:Int=ink,bold:Boolean=false)=TextView(this).apply {
        text=s; textSize=sp.toFloat(); setTextColor(c)
        if(bold) typeface=Typeface.DEFAULT_BOLD
        setSingleLine(); ellipsize=TextUtils.TruncateAt.END
    }
    private fun LinearLayout.fill(v:View)=addView(v,LinearLayout.LayoutParams(0,-2,1f))
    private fun action(s:String,color:Int=green,click:()->Unit)=text(s,15,color,true).apply {
        gravity=Gravity.CENTER; minHeight=dp(48);setPadding(dp(8),0,dp(8),0)
        setOnClickListener { click() }
    }
    private fun menu(anchor:View,items:List<Pair<String,()->Unit>>) {
        val popup=PopupMenu(this,anchor)
        items.forEachIndexed { i,p -> popup.menu.add(0,i,i,p.first) }
        popup.setOnMenuItemClickListener { items[it.itemId].second();true }
        popup.show()
    }
    private fun tool(icon:String,caption:String,click:(View)->Unit) {
        val v=text(icon,24,white).apply {
            gravity=Gravity.CENTER; contentDescription=caption
            setOnClickListener { click(it) }
        }
        toolbar.addView(v,dp(46),dp(54))
    }
    private fun chooseFolder(code:Int=1) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),code)
    }
    private fun external(multi:Boolean) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE);type="*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multi)
        },if(multi) 4 else 3)
    }
    override fun onCreate(state:Bundle?) {
        setTheme(if(dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        sorting=prefs.getInt("order",0)
        grid=prefs.getBoolean("grid",false)
        hidden=prefs.getBoolean("hidden",false)
        window.statusBarColor=navy
        window.navigationBarColor=navy
        val root=box(true).apply {
            setBackgroundColor(navy)
            setOnApplyWindowInsetsListener { v,i ->
                v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
                i
            }
        }
        toolbar=box()
        root.addView(toolbar,-1,dp(62))
        filter=EditText(this).apply {
            setBackgroundColor(bg); setTextColor(ink);setHintTextColor(muted)
            hint="Tìm trong thư mục";setSingleLine();setPadding(dp(18),0,dp(16),0)
            imeOptions=EditorInfo.IME_ACTION_SEARCH; visibility=View.GONE
        }
        root.addView(filter,-1,dp(48))
        val strip=box().apply { setPadding(dp(15),0,dp(8),0);setBackgroundColor(bg) }
        parentButton=action("↑",green) { up() }.apply { textSize=23f;contentDescription="Lên một cấp" }
        strip.addView(parentButton,dp(44),-1)
        label=text("",12,muted)
        strip.fill(label)
        strip.addView(action("Sắp xếp ▾") { sortMenu(label.parent as View) })
        layoutButton=action("",green) {
            grid=!grid
            prefs.edit().putBoolean("grid",grid).apply()
            list.numColumns=if(grid) GridView.AUTO_FIT else 1
            refresh()
        }.apply { textSize=21f }
        strip.addView(layoutButton,dp(44),-1)
        root.addView(strip,-1,dp(48))
        val frame=FrameLayout(this).apply { setBackgroundColor(bg) }
        list=GridView(this).apply {
            columnWidth=dp(148)
            numColumns=if(grid) GridView.AUTO_FIT else 1
            stretchMode=GridView.STRETCH_COLUMN_WIDTH
            setPadding(0,0,0,dp(84));clipToPadding=false
            adapter=object:BaseAdapter() {
                override fun getCount()=shown.size
                override fun getItem(position:Int)=shown[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,old:View?,parent:ViewGroup):View {
                    val holder=(old?.tag as? Holder)?.takeIf { it.tile==grid } ?: Holder(grid)
                    holder.bind(shown[position])
                    return holder.line
                }
            }
        }
        frame.addView(list)
        empty=box(true).apply { gravity=Gravity.CENTER; setPadding(dp(24),0,dp(24),dp(24)) }
        frame.addView(ScrollView(this).apply {
            isFillViewport=true;addView(empty)
        })
        plus=action("＋",white) { addMenu() }.apply {
            textSize=27f;contentDescription="Thêm"
            background=GradientDrawable().apply { shape=GradientDrawable.OVAL;setColor(Color.rgb(0,131,99)) }
            elevation=dp(5).toFloat()
        }
        frame.addView(plus,FrameLayout.LayoutParams(dp(58),dp(58),Gravity.END or Gravity.BOTTOM).apply {
            bottomMargin=dp(20);rightMargin=dp(18)
        })
        root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        bottom=box().apply { setBackgroundColor(navy) }
        root.addView(bottom,-1,dp(56))
        setContentView(root)
        filter.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun afterTextChanged(s:Editable?) { refresh() }
        })
        refresh()
        if(intent.action in listOf(Intent.ACTION_VIEW,Intent.ACTION_SEND,Intent.ACTION_SEND_MULTIPLE)) {
            receiveFiles()
            return
        }
        if(allAccess()) {
            val last=prefs.getString("lastDir",null)?.let { File(it) }
            navigate(last?.takeIf { it.isDirectory && it.canRead() && runCatching { storage.local.checked(it,true) }.isSuccess } ?: rootDir)
        } else if(prefs.getBoolean("preferTree",false)) prefs.getString("root",null)?.let { raw ->
            val tree=Uri.parse(raw)
            if(contentResolver.persistedUriPermissions.any { it.uri==tree && it.isReadPermission }) mount(tree)
        }
    }
    @Suppress("DEPRECATION")
    private fun receiveFiles() {
        val incoming=intent
        val view=incoming.action==Intent.ACTION_VIEW
        val quick=incoming.component?.className=="$packageName.QuickExtract"
        val uris=runCatching {
            val items=linkedSetOf<Uri>()
            if(view) items.add(requireNotNull(incoming.data))
            else {
                if(incoming.action==Intent.ACTION_SEND_MULTIPLE)
                    incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { items.addAll(it) }
                else incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { items.add(it) }
                if(items.isEmpty()) incoming.clipData?.let { clip ->
                    for(i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { items.add(it) }
                }
            }
            require(items.isNotEmpty() && items.size<=ZipCore.MAX_ITEMS)
            for(uri in items) {
                require(uri.scheme=="content" && !uri.authority.isNullOrBlank() &&
                    !uri.authority?.substringAfterLast('@').equals("$packageName.files", ignoreCase=true))
                require(checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            }
            items.toList()
        }.getOrElse { toast("Hãy chia sẻ tệp kèm quyền đọc hoặc mở tệp trong HDZip.");finish();return }
        // A new standard activity handles each incoming request. Never trust a supplied output path.
        setIntent(Intent(Intent.ACTION_MAIN))
        job("Đọc tệp được gửi",{ uris.map { storage.info(it) } }) { docs ->
            if(view) openArchive(docs.single(),quick) else pack(docs)
        }
    }

    private fun about() {
        val panel=form()
        val row=box()
        row.addView(ImageView(this).apply { setImageResource(applicationInfo.icon) },dp(54),dp(54))
        val details=box(true).apply { setPadding(dp(14),0,0,0) }
        details.addView(text("HDZip ${BuildConfig.VERSION_NAME} Beta",18,ink,true))
        details.addView(text("Build ${BuildConfig.VERSION_CODE} · ARM64",14,muted))
        row.fill(details);panel.addView(row,-1,dp(74))
        panel.addView(text("© 2026 Đảo Trịnh",16,ink,true).apply { gravity=Gravity.CENTER_VERTICAL },-1,dp(40))
        val email="haidao.trinh@gmail.com"
        panel.addView(action(email) {
            runCatching { startActivity(Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:$email"))) }
                .onFailure { toast("Chưa có ứng dụng email") }
        }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL;setPadding(0,0,0,0) },-1,-2)
        panel.addView(text("7-Zip 26.06 · © Igor Pavlov",14,muted),-1,-2)
        panel.addView(action("Giấy phép thành phần") {
            val files=arrayOf("THIRD_PARTY_NOTICES.txt","License.txt","copying.txt","unRarLicense.txt")
            AlertDialog.Builder(this).setTitle("Giấy phép").setItems(files) { _,i ->
                val content=runCatching { assets.open(files[i]).bufferedReader().use { it.readText() } }
                    .getOrDefault("Không đọc được tệp giấy phép.")
                AlertDialog.Builder(this).setTitle(files[i]).setMessage(content).setPositiveButton("Đóng",null).show()
            }.show()
        }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL;setPadding(0,0,0,0) },-1,-2)
        AlertDialog.Builder(this).setTitle("Giới thiệu HDZip")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Đóng",null).show()
    }

    private fun publicUri(doc:InputDoc):Uri = if(doc.uri.scheme=="file") {
        val f=storage.file(doc.uri)
        require(f.isFile) { "Không thể chia sẻ thư mục" }
        androidx.core.content.FileProvider.getUriForFile(this,"$packageName.files",f)
    } else doc.uri

    private fun share(doc:InputDoc) {
        runCatching {
            val uri=publicUri(doc)
            val send=Intent(Intent.ACTION_SEND).apply {
                type=when(doc.path.substringAfterLast('.').lowercase()) {
                    "zip" -> "application/zip"
                    "7z" -> "application/x-7z-compressed"
                    "tar" -> "application/x-tar"
                    "gz" -> "application/gzip"
                    "bz2" -> "application/x-bzip2"
                    "xz" -> "application/x-xz"
                    else -> contentResolver.getType(uri) ?: "application/octet-stream"
                }
                putExtra(Intent.EXTRA_STREAM,uri)
                clipData=ClipData.newRawUri(doc.path,uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send,"Chia sẻ tệp nén"))
        }.onFailure { toast("Không thể chia sẻ tệp này") }
    }

    private fun showFolder(folder:Uri) {
        if(folder.scheme=="file") navigate(storage.file(folder))
        else {
            val entry=folder to android.provider.DocumentsContract.getDocumentId(folder)
                .substringAfterLast('/').substringAfterLast(':').ifBlank { "Kết quả" }
            val i=stack.indexOfLast { it.first==folder }
            loadDisk(when {
                i>=0 -> stack.take(i+1)
                else -> listOf(entry)
            })
        }
    }

    private fun completed(saved:Saved,unpacked:Boolean=false,source:SourceStamp?=null) {
        val titleText=if(unpacked) "Đã giải nén ${saved.files.size} tệp" else "Đã tạo tệp nén"
        val sourceName=archiveName
        release()
        reset()
        val panel=form()
        if(unpacked) panel.addView(text(sourceName,15,ink,true).apply {
            ellipsize=TextUtils.TruncateAt.MIDDLE
        },-1,dp(34))
        val location=if(saved.folder?.scheme=="file") saved.folder.path else saved.label
        panel.addView(text(location ?: saved.label,13,muted).apply {
            setSingleLine(false);maxLines=2;setPadding(0,0,0,dp(8))
        },-1,-2)
        if(!unpacked && saved.label!=saved.files.single().path)
            panel.addView(text(saved.label,14,muted).apply { setSingleLine(false) })
        val popup=AlertDialog.Builder(this).setTitle(titleText)
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Xong",null).create()
        if(saved.files.isNotEmpty()) {
            val results=ListView(this).apply {
                adapter=object:BaseAdapter() {
                    override fun getCount()=saved.files.size
                    override fun getItem(position:Int)=saved.files[position]
                    override fun getItemId(position:Int)=position.toLong()
                    override fun getView(position:Int,old:View?,parent:ViewGroup):View {
                        val doc=getItem(position)
                        val line=box()
                        val glyph=Glyph()
                        glyph.row=Row(doc.path,false,doc.bytes,doc=doc)
                        line.addView(glyph,dp(36),dp(36))
                        val detail=box(true).apply { setPadding(dp(12),0,0,0) }
                        detail.addView(text(doc.path,15,ink,true).apply { ellipsize=TextUtils.TruncateAt.MIDDLE },-1,-2)
                        detail.addView(text(size(doc.bytes).ifEmpty { "Mở tệp" },13,muted),-1,-2)
                        line.fill(detail);line.minimumHeight=dp(62)
                        return line
                    }
                }
                setOnItemClickListener { _,_,i,_ ->
                    val doc=saved.files[i]
                    val row=Row(doc.path.substringAfterLast('/'),false,doc.bytes,doc=doc)
                    if(row.archive) popup.dismiss()
                    open(row)
                }
                setOnTouchListener { v,e ->
                    if(e.actionMasked==MotionEvent.ACTION_DOWN && saved.files.size>4)
                        v.parent.requestDisallowInterceptTouchEvent(true)
                    false
                }
            }
            panel.addView(results,-1,dp(64*minOf(saved.files.size,4)))
        }
        if(!unpacked) panel.addView(action("Chia sẻ tệp nén") { share(saved.files.single()) },-1,-2)
        panel.addView(action("Mở thư mục kết quả") {
            popup.dismiss()
            if(saved.folder!=null) showFolder(saved.folder)
            else runCatching { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                .onFailure { toast("Tệp đã lưu trong Tải xuống") }
        },-1,-2)
        val remove=CheckBox(this).apply {
            text="Xóa tệp nén gốc";isChecked=false;setTextColor(ink);isSaveEnabled=false
        }
        if(unpacked && source!=null) panel.addView(remove,-1,dp(48))
        if(unpacked && source==null) panel.addView(text("Đã giữ tệp nén gốc",13,muted))
        popup.setOnCancelListener { reload() }
        popup.show()
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(remove.isChecked && source!=null) {
                AlertDialog.Builder(this).setTitle("Xóa vĩnh viễn tệp nén gốc?")
                    .setMessage(source.file.path).setNegativeButton("Hủy",null)
                    .setPositiveButton("Xóa") { _,_->
                        popup.dismiss()
                        job("Xóa tệp nén gốc",{ source.removeOriginal(storage.local) },
                            { toast(it.message ?: "Không xóa được tệp gốc");reload() }) { reload() }
                    }.show()
            } else { popup.dismiss();reload() }
        }
    }

    private fun sortMenu(v:View) {
        menu(v,listOf("Tên A → Z","Mới nhất","Dung lượng lớn nhất").mapIndexed { i,s ->
            s to { sorting=i; prefs.edit().putInt("order",i).apply();refresh() }
        })
    }
    private inner class Glyph:View(this@MainActivity) {
        val p=Paint(Paint.ANTI_ALIAS_FLAG)
        lateinit var row:Row
        override fun onDraw(c:Canvas) {
            val w=width.toFloat()
            p.color=when {
                row.dir -> Color.rgb(240,166,46)
                row.archive -> Color.rgb(0,138,105)
                else -> Color.rgb(71,108,152)
            }
            if(row.dir) {
                c.drawRoundRect(0f,w*.16f,w*.45f,w*.5f,6f,6f,p)
                c.drawRoundRect(0f,w*.26f,w,w*.87f,6f,6f,p)
                p.color=Color.rgb(255,193,73)
                c.drawRoundRect(0f,w*.34f,w,w*.87f,6f,6f,p)
                return
            } else c.drawRoundRect(w*.08f,w*.03f,w*.92f,w*.97f,dp(5).toFloat(),dp(5).toFloat(),p)
            p.color=white;p.textAlign=Paint.Align.CENTER;p.isFakeBoldText=true
            p.textSize=w*.24f
            c.drawText(row.name.substringAfterLast('.', "FILE").take(4).uppercase(),
                w*.5f,w*.5f-(p.ascent()+p.descent())/2,p)
        }
    }
    private val date by lazy { java.text.SimpleDateFormat("dd/MM/yy HH:mm",java.util.Locale.getDefault()) }
    private inner class Holder(val tile:Boolean) {
        val line=box(tile)
        val icon=Glyph()
        val name=text("",16)
        val meta=text("",12,muted)
        val stamp=text("",12,muted)
        val mark=CheckBox(this@MainActivity).apply { isFocusable=false }
        init {
            line.tag=this
            line.setPadding(dp(12),dp(5),0,dp(5))
            line.minimumHeight=dp(64)
            val top=if(tile) box() else line
            top.addView(icon,dp(38),dp(38))
            val col=box(true)
            col.setPadding(if(tile) 0 else dp(12),0,0,0)
            name.ellipsize=TextUtils.TruncateAt.MIDDLE
            col.addView(name,-1,-2)
            val sub=box(tile)
            sub.setPadding(0,dp(3),0,0)
            if(tile) sub.addView(meta,-1,-2) else sub.fill(meta)
            sub.addView(stamp)
            col.addView(sub,-1,-2)
            if(tile) {
                top.fill(View(this@MainActivity))
                line.addView(top,-1,-2)
                line.addView(col,-1,-2)
            } else line.fill(col)
            top.addView(mark,dp(46),dp(48))
        }
        fun bind(row:Row) {
            icon.row=row;icon.invalidate()
            mark.isChecked=row in selection
            mark.contentDescription="Chọn "+row.name
            line.setBackgroundColor(if(mark.isChecked) 0x2210B981 else bg)
            name.text=row.name
            meta.text=when {
                row.dir && row.doc==null -> "${row.members.size} mục"
                row.dir -> "Thư mục"
                else -> size(row.size)
            }
            stamp.text=if(row.date>0) date.format(Date(row.date)) else ""
            line.setOnClickListener { if(selection.isNotEmpty()) toggle(row) else open(row) }
            val hold=View.OnLongClickListener {
                if(!busy) actions(if(row in selection) selection.toList() else listOf(row))
                true
            }
            line.setOnLongClickListener(hold)
            icon.setOnLongClickListener(hold)
            mark.setOnLongClickListener(hold)
            icon.setOnClickListener { toggle(row) }
            mark.setOnClickListener { toggle(row) }
        }
    }
    private fun rows():List<Row> {
        val entries=archive?.entries ?: return disk
        return entries.asSequence().filter { it.path.startsWith(prefix) && it.path!=prefix }
            .groupBy { it.path.removePrefix(prefix).substringBefore('/') }.map { (n,m) ->
                val dir=m.any { it.folder || it.path!=prefix+n }
                Row(n,dir,m.first().size,members=m)
            }
    }
    private fun refresh() {
        val q=filter.text.toString().trim()
        val data=rows().filter { it.name.contains(q,true) && (archive!=null || hidden || !it.name.startsWith(".")) }
        if(selection.isNotEmpty()) selection.retainAll(data.toSet())
        shown=data.sortedWith(compareByDescending<Row> { it.dir }
            .thenByDescending { if(sorting==1) it.date else if(sorting==2) it.size ?: 0L else 0L }
            .thenBy { it.name.lowercase() })
        val free=if(localMode && archive==null) "  ·  Trống "+size(rootDir.usableSpace) else ""
        label.text="${shown.size} mục$free"
        layoutButton.text=if(grid) "☰" else "⊞"
        layoutButton.contentDescription=if(grid) "Danh sách" else "Lưới"
        empty.removeAllViews()
        (empty.parent as View).visibility=if(shown.isEmpty()) View.VISIBLE else View.GONE
        if(shown.isEmpty()) {
            if(current==null && archive==null) {
                empty.addView(text("Duyệt bộ nhớ máy",19,ink,true).apply { gravity=Gravity.CENTER },-1,dp(44))
                empty.addView(text("Cho phép HDZip quản lý tệp để mở Download, nén và di chuyển tệp giữa các thư mục.",14,muted).apply {
                    setSingleLine(false);gravity=Gravity.CENTER;setPadding(0,0,0,dp(16))
                },-1,-2)
                empty.addView(action("Cấp quyền quản lý tệp",white) { requestStorage() }.apply {
                    background=GradientDrawable().apply { cornerRadius=dp(12).toFloat();setColor(Color.rgb(0,126,94)) }
                },-1,dp(50))
                empty.addView(action("Chỉ chọn một thư mục") { chooseFolder() },-1,dp(48))
                empty.addView(action("Mở tệp nén") { external(false) },-1,dp(54))
                empty.addView(action("Nén tệp") { external(true) },-1,dp(48))
            } else empty.addView(text(if(q.isEmpty()) "Thư mục trống" else "Không tìm thấy",16,muted).apply { gravity=Gravity.CENTER },-1,-2)
        }
        controls()
        list.setSelection(0)
    }
    private fun controls() {
        val picking=selection.isNotEmpty()
        val inside=archive!=null
        parentButton.visibility=if(!picking && (inside || stack.size>1)) View.VISIBLE else View.GONE
        toolbar.removeAllViews()
        tool(if(picking) "×" else if(inside) "←" else "☰","Điều hướng") {
            if(picking || inside) up() else locations(it)
        }
        val col=box(true)
        title=text(when {
            picking -> "Đã chọn ${selection.size}"
            inside -> prefix.trimEnd('/').substringAfterLast('/').ifEmpty { archiveName }
            else -> stack.lastOrNull()?.second ?: "HDZip"
        },18,white,true)
        path=text(when {
            inside -> "Kho nén  /  $archiveName/"+prefix
            localMode -> current!!.path.orEmpty()
            stack.isEmpty() -> "Trên thiết bị"
            else -> stack.joinToString("  /  ") { it.second }
        },12,Color.rgb(186,211,227))
        path.ellipsize=TextUtils.TruncateAt.START
        col.addView(title,-1,-2);col.addView(path,-1,-2);toolbar.fill(col)
        if(picking) {
            tool("☑","Chọn tất cả") { selection.addAll(shown);controls() }
            if(localMode && !inside) toolbar.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_delete)
                contentDescription="Xóa mục đã chọn";setPadding(dp(10),dp(10),dp(10),dp(10))
                setOnClickListener { confirmDelete(selectedFiles(selection.toList())) }
            },dp(46),dp(48))
        }
        else {
            val search=ImageView(this).apply {
                setImageResource(android.R.drawable.ic_menu_search);setColorFilter(white)
                contentDescription="Tìm kiếm"; setPadding(dp(9),dp(9),dp(9),dp(9))
                setOnClickListener {
                    if(filter.visibility==View.VISIBLE) hideFilter() else {
                        filter.visibility=View.VISIBLE;filter.requestFocus()
                        filter.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(filter,1) }
                    }
                }
            }
            toolbar.addView(search,dp(46),dp(46))
        }
        tool("⋮","Tùy chọn") { if(picking) actions(selection.toList()) else places(it) }
        plus.visibility=if(!picking && !inside && current!=null) View.VISIBLE else View.GONE
        bottom.removeAllViews()
        bottom.visibility=if(picking || inside || localMode && clipboard.isNotEmpty()) View.VISIBLE else View.GONE
        if(inside) bottom.fill(action(if(picking) "Giải nén đã chọn" else "Giải nén tất cả",white) {
            extract(if(picking) selection.flatMap { it.members } else archive!!.entries)
        }) else if(picking) {
            if(localMode) {
                bottom.fill(action("Sao chép",white) { clip(selection.toList(),false) })
                bottom.fill(action("Cắt",white) { clip(selection.toList(),true) })
            }
            val one=selection.singleOrNull()
            if(one!=null && one.archive) bottom.fill(action("Giải nén",white) { openArchive(one.doc!!,true) })
            else bottom.fill(action("Nén",white) { pack(selection.mapNotNull { it.doc }) })
        } else if(localMode && clipboard.isNotEmpty()) {
            bottom.fill(action("Hủy",white) { clipboard=emptyList();controls() })
            bottom.fill(action("Dán (${clipboard.size})",white) { paste() })
        }
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }
    private fun places(v:View) {
        val items=mutableListOf<Pair<String,()->Unit>>()
        if(archive!=null) items.add("Đóng tệp nén" to { closeArchive() })
        else {
            if(current!=null) {
                items.add("Tạo thư mục" to { createFolder() })
                if(shown.isNotEmpty()) items.add("Chọn tất cả" to { selection.addAll(shown);controls() })
                if(localMode && clipboard.isNotEmpty()) items.add("Dán" to { paste() })
                items.add((if(hidden) "Ẩn tệp ẩn" else "Hiện tệp ẩn") to {
                    hidden=!hidden;prefs.edit().putBoolean("hidden",hidden).apply();refresh()
                })
            }
            items.add("Giao diện" to {
                AlertDialog.Builder(this).setTitle("Giao diện").setSingleChoiceItems(arrayOf("Theo hệ thống","Sáng","Tối"),prefs.getInt("theme",0)) { d,i ->
                    prefs.edit().putInt("theme",i).apply();d.dismiss();recreate()
                }.show()
            })
            items.add("Chọn thư mục Android" to { chooseFolder() })
            items.add("Mở tệp nén" to { external(false) })
            items.add("Nén tệp" to { external(true) })
            items.add("Nén thư mục" to { chooseFolder(5) })
            if(current!=null) items.add("Làm mới" to { loadDisk(stack.toList()) })
        }
        items.add("Giới thiệu HDZip" to { about() })
        menu(v,items)
    }
    private fun locations(anchor:View) {
        val items=mutableListOf<Pair<String,()->Unit>>()
        if(allAccess()) {
            items.add("Bộ nhớ máy" to { navigate(rootDir) })
            for(name in listOf("Download","Documents","DCIM","Movies","Music","Pictures")) {
                val dir=File(rootDir,name)
                if(dir.isDirectory) items.add(name to { navigate(dir) })
            }
            for(path in favorites().sorted()) {
                val dir=File(path)
                items.add("★ "+dir.name to {
                    if(dir.isDirectory) navigate(dir) else {
                        favorite(dir,false);toast("Thư mục không còn tồn tại")
                    }
                })
            }
        } else items.add("Cấp quyền quản lý tệp" to { requestStorage() })
        items.add("Chọn thư mục Android" to { chooseFolder() })
        menu(anchor,items)
    }
    private fun favorites()=prefs.getStringSet("favorites",null).orEmpty().toMutableSet()
    private fun favorite(dir:File,add:Boolean) {
        val paths=favorites()
        if(add) paths.add(dir.path) else paths.remove(dir.path)
        prefs.edit().putStringSet("favorites",paths).apply()
    }
    private fun destination(dir:File) {
        job("Chọn nơi lưu",{
            storage.browse(Uri.fromFile(dir)).map { it.first }.filter { it.folder && (hidden || !it.path.startsWith(".")) }
                .sortedBy { it.path.lowercase() }
        }) { dirs ->
            val up=dir!=rootDir
            val names=(if(up) listOf("↑   Lên một cấp") else emptyList())+dirs.map { it.path }
            AlertDialog.Builder(this).setTitle(if(up) dir.name else "Bộ nhớ máy")
                .setItems(names.toTypedArray()) { _,index ->
                    destination(if(up && index==0) dir.parentFile!! else File(dir,names[index]))
                }
                .setNeutralButton("Android") { _,_-> chooseFolder(2) }
                .setNegativeButton("Hủy") { _,_-> val cb=pending;pending=null;cb?.invoke(null) }
                .setOnCancelListener { val cb=pending;pending=null;cb?.invoke(null) }
                .setPositiveButton("Chọn") { _,_-> val cb=pending;pending=null;cb?.invoke(Uri.fromFile(dir)) }
                .show()
        }
    }
    private fun createFolder() {
        val edit=field("Tên thư mục")
        val form=form();form.addView(edit)
        dialog("Thư mục mới",form,"Tạo") {
            val n=edit.text.toString().trim()
            if(runCatching { ZipCore.safeName(n) }.isFailure) { edit.error="Tên không hợp lệ";return@dialog false }
            val dir=current!!
            job("Tạo thư mục",{ storage.mkdir(dir,n) }) { reload() }
            true
        }
    }
    private fun addMenu()=menu(plus,listOf(
        "Tạo thư mục" to { createFolder() },
        "Tạo tệp nén" to { external(true) },
        "Nén thư mục" to { chooseFolder(5) }
    ))
    private fun selectedFiles(rows:List<Row>)=rows.map { File(requireNotNull(it.doc!!.uri.path)) }
    private fun clip(rows:List<Row>,move:Boolean) {
        clipboard=selectedFiles(rows)
        cutting=move
        selection.clear();controls()
        toast("Mở thư mục đích rồi chọn Dán")
    }
    private fun paste() {
        val src=clipboard
        val move=cutting
        val dest=current!!
        job(if(move) "Di chuyển" else "Sao chép",{
            storage.transfer(src,storage.file(dest),move)
        }) {
            clipboard=emptyList()
            toast(if(move) "Đã di chuyển ${src.size} mục" else "Đã sao chép ${src.size} mục")
            reload()
        }
    }
    private fun confirmDelete(files:List<File>) {
        val label=files.singleOrNull()?.name ?: "${files.size} mục"
        AlertDialog.Builder(this).setTitle("Xóa vĩnh viễn $label?")
            .setMessage("Bao gồm mọi tệp con và tệp ẩn. Không thể hoàn tác.")
            .setNegativeButton("Hủy",null).setPositiveButton("Xóa") { _,_->
                job("Đang xóa",{ storage.local.deleteAll(files) },
                    { toast(it.message ?: "Không xóa được");reload() }) { reload() }
            }.show()
    }
    private fun rename(file:File) {
        val edit=field("Tên mới").apply { setText(file.name);selectAll() }
        val form=form();form.addView(edit)
        dialog("Đổi tên",form,"Lưu") {
            val name=edit.text.toString().trim()
            if(runCatching { ZipCore.safeName(name) }.isFailure) { edit.error="Tên không hợp lệ";return@dialog false }
            if(name!=file.name) job("Đổi tên",{ storage.local.rename(file,name) }) { dest ->
                if(file.path in favorites()) { favorite(file,false);favorite(dest,true) }
                reload()
            }
            true
        }
    }
    private fun quick(rows:List<Row>,format:String) {
        val docs=rows.map { it.doc!! }
        val dest=current!!
        val one=docs.singleOrNull()
        val name=when {
            one==null -> if(localMode && stack.size==1) "HDZip" else stack.last().second
            one.folder -> one.path
            else -> Options.stem(one.path)
        }
        val level=if(docs.all { !it.folder && Options.store(it.path) }) 0 else 3
        job("Nén $name.$format",{
            storage.pack(docs,dest,name,Options(format,level),charArrayOf())
        }) { completed(it) }
    }
    private fun actions(rows:List<Row>) {
        if(rows.isEmpty() || busy) return
        val one=rows.singleOrNull()
        val items=mutableListOf<Pair<String,()->Unit>>()
        if(one!=null && (one.dir || one.doc!=null)) items.add("Mở" to { open(one) })
        if(archive!=null) {
            items.add("Giải nén…" to { extract(rows.flatMap { it.members }) })
        } else {
            if(one!=null && one.archive) items.add("Giải nén…" to { openArchive(one.doc!!,true) })
            items.add("Nén nhanh ZIP" to { quick(rows,"zip") })
            items.add("Nén nhanh 7Z" to { quick(rows,"7z") })
            items.add("Nén…" to { pack(rows.map { it.doc!! }) })
            if(localMode) {
                val files=selectedFiles(rows)
                items.add("Sao chép" to { clip(rows,false) })
                items.add("Cắt" to { clip(rows,true) })
                if(clipboard.isNotEmpty()) items.add("Dán tại đây" to { paste() })
                if(one!=null) {
                    val file=files.single()
                    items.add("Đổi tên" to { rename(file) })
                    if(one.dir) {
                        val add=file.path !in favorites()
                        items.add((if(add) "Thêm vào yêu thích" else "Bỏ yêu thích") to {
                            favorite(file,add);toast(if(add) "Đã thêm vào ☰" else "Đã bỏ yêu thích")
                        })
                    }
                }
                items.add("Xóa…" to { confirmDelete(files) })
            }
        }
        if(one!=null) {
            items.add("Thông tin" to {
                val details=listOfNotNull(
                    if(localMode && archive==null) one.doc?.uri?.path else one.name,
                    if(one.dir) "Thư mục" else size(one.size),
                    if(one.date>0) date.format(Date(one.date)) else null)
                AlertDialog.Builder(this).setTitle("Thông tin").setMessage(details.joinToString("\n"))
                    .setPositiveButton("Đóng",null).show()
            })
            items.add((if(one in selection) "Bỏ chọn" else "Chọn") to { toggle(one) })
        }
        if(selection.isNotEmpty() && selection.size<shown.size)
            items.add("Chọn tất cả" to { selection.addAll(shown);controls() })
        val sheet=Dialog(this)
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body=box(true).apply { setBackgroundColor(bg) }
        val header=text(one?.name ?: "${rows.size} mục",18,ink,true).apply {
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(20),0,dp(20),0)
        }
        body.addView(header,-1,dp(58))
        body.addView(View(this).apply { setBackgroundColor(0x33778899) },-1,dp(1))
        val commands=box(true)
        items.forEach { (label,run) ->
            val item=text(label,16,when {
                label.startsWith("Xóa") -> if(dark) 0xffff9999.toInt() else 0xffb12831.toInt()
                label.startsWith("Nén nhanh") -> green
                else -> ink
            }).apply {
                gravity=Gravity.CENTER_VERTICAL;setPadding(dp(20),0,dp(20),0)
                setOnClickListener { sheet.dismiss();run() }
            }
            commands.addView(item,-1,dp(48))
        }
        body.addView(ScrollView(this).apply { addView(commands) },-1,-2)
        sheet.setContentView(body)
        sheet.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT));setGravity(Gravity.BOTTOM)
            setLayout(-1,-2)
        }
        sheet.show()
    }
    private fun toggle(row:Row) {
        if(!selection.add(row)) selection.remove(row)
        controls()
    }
    private fun hideFilter() {
        filter.visibility=View.GONE
        filter.setText("")
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(filter.windowToken,0)
    }
    private fun reset() { selection.clear();hideFilter();refresh() }
    private fun open(r:Row) {
        val d=r.doc
        when {
            d==null && r.dir -> { prefix+=r.name+"/";reset() }
            d==null -> extract(r.members)
            r.dir -> loadDisk(stack+(d.uri to r.name))
            r.archive -> openArchive(d)
            else -> runCatching {
                val uri=publicUri(d)
                val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(r.name.substringAfterLast('.',"").lowercase())
                    ?: contentResolver.getType(uri) ?: "*/*"
                val view=Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(if(mime=="*/*" || mime=="application/octet-stream") Intent.createChooser(view,"Mở tệp bằng") else view)
            }.onFailure { toast("Không có ứng dụng mở tệp này") }
        }
    }
    private fun up() {
        when {
            selection.isNotEmpty() -> { selection.clear();controls() }
            filter.visibility==View.VISIBLE -> hideFilter()
            prefix!="" -> { prefix=prefix.dropLast(1).substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" };reset() }
            archive!=null -> closeArchive()
            stack.size>1 -> loadDisk(stack.dropLast(1))
            else -> finish()
        }
    }
    @Deprecated("Android navigation")
    override fun onBackPressed() { if(!busy) up() }
    private fun mount(tree:Uri) {
        val root=Storage.folderUri(tree)
        val name=android.provider.DocumentsContract.getDocumentId(root).substringAfterLast('/').substringAfterLast(':').ifEmpty { "Tệp" }
        loadDisk(listOf(root to name))
    }
    private fun loadDisk(next:List<Pair<Uri,String>>) {
        job("Đọc thư mục",{ storage.browse(next.last().first) }) { result ->
            stack.clear();stack.addAll(next)
            if(localMode) prefs.edit().putBoolean("preferTree",false).putString("lastDir",current!!.path).apply()
            disk=result.map { (d,time)->Row(d.path,d.folder,d.bytes,time,d) }
            reset()
        }
    }
    private fun reload() {
        selection.clear()
        if(archive!=null) closeArchive()
        if(stack.isNotEmpty()) loadDisk(stack.toList()) else refresh()
    }
    private fun release() {
        archive?.let { thread { Storage.remove(it.root) } }
        archive=null;prefix="";secret.fill('\u0000');secret=charArrayOf()
    }
    private fun closeArchive() { release();reset() }
    override fun onDestroy() {
        stop=true
        val cb=pending;pending=null;cb?.invoke(null)
        if(!busy) release()
        super.onDestroy()
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        val callback=pending;pending=null
        if(result!=RESULT_OK || data==null) {
            callback?.invoke(null)
            return
        }
        val uri=data.data
        when(code) {
            1 -> if(uri!=null) {
                val flags=data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching {
                    contentResolver.takePersistableUriPermission(uri,flags)
                    val old=prefs.getString("root",null)
                    prefs.edit().putBoolean("preferTree",true).putString("root",uri.toString()).apply()
                    if(old!=null && old!=uri.toString()) contentResolver.releasePersistableUriPermission(Uri.parse(old),3)
                }
                mount(uri)
            }
            2 -> callback?.invoke(uri?.let { Storage.folderUri(it) })
            3,4,5 -> {
                val clip=data.clipData
                val uris=if(clip!=null) List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull().distinct()
                    else listOfNotNull(uri)
                if(uris.isEmpty()) return
                job("Đọc thông tin",{ uris.map {
                    if(code==5) storage.info(Storage.folderUri(it)).copy(folder=true) else storage.info(it)
                } }) { docs -> if(code==3) openArchive(docs.first()) else pack(docs) }
            }
        }
    }
    private fun field(t:String)=EditText(this).apply {
        hint=t;isSaveEnabled=false;setSingleLine();textSize=16f;setTextColor(ink)
    }
    private fun form()=box(true).apply { setPadding(dp(22),dp(10),dp(22),0) }
    private fun hasInvalidPasswordChars(cs:CharSequence):Boolean =
        (0 until cs.length).any { cs[it]=='\n' || cs[it]=='\r' || cs[it]=='\u0000' }
    private fun takePassword(edit:EditText):CharArray {
        val text=edit.text
        val len=text.length
        val chars=CharArray(len)
        if(len>0) text.getChars(0,len,chars,0)
        text.clear()
        return chars
    }
    private fun password(form:LinearLayout):EditText {
        val row=box()
        val pass=field("Mật khẩu nếu có").apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface=Typeface.DEFAULT
        }
        row.fill(pass)
        val reveal=text("Hiện",14,green,true).apply { gravity=Gravity.CENTER }
        reveal.setOnClickListener {
            val show=pass.transformationMethod!=null
            pass.transformationMethod=if(show) null else PasswordTransformationMethod.getInstance()
            reveal.text=if(show) "Ẩn" else "Hiện"
            pass.setSelection(pass.length())
        }
        row.addView(reveal,dp(50),dp(48));form.addView(row,-1,-2)
        return pass
    }
    private fun dialog(title:String,form:LinearLayout,yes:String,onDismiss:(()->Unit)?=null,go:()->Boolean) {
        val wrap=ScrollView(this);wrap.addView(form)
        val d=AlertDialog.Builder(this).setTitle(title).setView(wrap).setNegativeButton("Hủy",null)
            .setPositiveButton(yes,null).create()
        if(onDismiss!=null) d.setOnDismissListener { onDismiss() }
        d.show()
        d.getButton(-1).setOnClickListener { if(go()) d.dismiss() }
    }
    private fun target(form:LinearLayout,download:Boolean=false):()->Uri? {
        var dest=current ?: if(allAccess()) File(rootDir,Environment.DIRECTORY_DOWNLOADS)
            .takeIf { it.isDirectory }?.let { Uri.fromFile(it) } else null
        val b=action(if(dest==null) (if(download) "Tải xuống  ·  Đổi" else "Chọn nơi lưu…")
            else "Lưu tại ${stack.lastOrNull()?.second ?: "Download"}  ·  Đổi") {}
        b.gravity=Gravity.START or Gravity.CENTER_VERTICAL
        b.setOnClickListener {
            pending={ uri ->
                if(uri!=null) {
                    dest=uri
                    b.text="Lưu tại "+runCatching { storage.info(uri).path }.getOrDefault("thư mục đã chọn")+"  ·  Đổi"
                }
            }
            if(allAccess() && (localMode || current==null)) {
                destination(dest?.takeIf { it.scheme=="file" }?.let { storage.file(it) } ?: rootDir)
            } else chooseFolder(2)
        }
        form.addView(b,-1,-2)
        return { dest }
    }
    private fun LinearLayout.option(caption:String,items:List<String>,weight:Float=0f):Spinner {
        val col=box(true)
        col.addView(text(caption,13,muted))
        val spin=Spinner(this@MainActivity)
        spin.adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_item,items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        col.addView(spin,-1,dp(46))
        if(weight==0f) addView(col,-1,-2) else addView(col,LinearLayout.LayoutParams(0,-2,weight))
        return spin
    }
    private fun pack(docs:List<InputDoc>) {
        val single=docs.singleOrNull()
        val form=form()
        val row=box()
        val name=field("Tên tệp nén")
        name.setText(when {
            single==null -> stack.lastOrNull()?.second ?: "HDZip"
            single.folder -> single.path
            else -> Options.stem(single.path)
        })
        row.fill(name)
        val ext=text(".zip",16,green,true)
        row.addView(ext);form.addView(row,-1,-2)
        val where=target(form)
        val pair=box();form.addView(pair,-1,-2)
        val formats=Options.formats.filter { single?.folder==false || !Options(it).raw }
        val fmt=pair.option("Định dạng",formats.map { it.uppercase() },1f)
        val level=pair.option("Mức nén",listOf("Store","Nhanh nhất","Nhanh","Thường","Cao","Tối đa"),1.2f)
        val pass=password(form)
        val advanced=box(true)
        val cpu=advanced.option("Luồng CPU",listOf("Tự động","1","2","4","6","8"))
        advanced.visibility=View.GONE
        form.addView(action("Nâng cao  ▾") {
            advanced.visibility=if(advanced.visibility==View.VISIBLE) View.GONE else View.VISIBLE
        }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL },-1,-2)
        form.addView(advanced,-1,-2)
        fun update(pos:Int) {
            val f=formats[pos]
            ext.text=".$f"
            val locked=Options(f).supportsPassword
            (pass.parent as View).visibility=if(locked) View.VISIBLE else View.GONE
            level.isEnabled=f!="tar"
            level.setSelection(when {
                f=="tar" || locked && single!=null && !single.folder && Options.store(single.path) -> 0
                else -> 2
            })
        }
        update(0)
        fmt.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long)=update(pos)
            override fun onNothingSelected(p:AdapterView<*>?) {}
        }
        dialog("Tạo tệp nén",form,"Nén",onDismiss={ pass.text.clear() }) {
            val f=formats[fmt.selectedItemPosition]
            val opt=Options(f,listOf(0,1,3,5,7,9)[level.selectedItemPosition],listOf(0,1,2,4,6,8)[cpu.selectedItemPosition])
            val base=name.text.toString().trim().let { if(it.endsWith(".$f",true)) it.dropLast(f.length+1) else it }
            if(runCatching { ZipCore.safeName(base);ZipCore.safeName("$base.$f") }.isFailure) {
                name.error="Tên không hợp lệ";return@dialog false
            }
            if(opt.supportsPassword && hasInvalidPasswordChars(pass.text)) {
                pass.error="Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng";return@dialog false
            }
            if(f=="zip" && (0 until pass.length()).any { pass.text[it].code !in 32..126 }) {
                pass.error="Mật khẩu có dấu cần 7Z";return@dialog false
            }
            val key=if(opt.supportsPassword) takePassword(pass) else charArrayOf()
            fun save(dest:Uri,old:Uri?=null) {
                job("Đang nén",{
                    try { storage.pack(docs,dest,base,opt,key,old) } finally { key.fill('\u0000') }
                },onAbort={ key.fill('\u0000') }) { completed(it) }
            }
            fun check(dest:Uri) {
                job("Kiểm tra nơi lưu",{ storage.conflict(dest,"$base.$f") },
                    failure={ key.fill('\u0000');toast(it.message ?: "Không hoàn tất được tác vụ") },
                    onAbort={ key.fill('\u0000') }) { existing ->
                    if(existing==null) save(dest)
                    else {
                        var handedOff=false
                        val conflictDialog=AlertDialog.Builder(this).setTitle("Đã có $base.$f")
                            .setItems(arrayOf("Tự đánh số","Đổi tên","Ghi đè…")) { _,i->
                                when(i) {
                                    0 -> { handedOff=true; save(dest) }
                                    1 -> pack(docs)
                                    else -> {
                                        handedOff=true
                                        var confirmed=false
                                        val replaceDialog=AlertDialog.Builder(this).setTitle("Thay thế $base.$f?")
                                            .setPositiveButton("Thay thế") { _,_-> confirmed=true; save(dest,existing) }
                                            .setNegativeButton("Hủy",null).create()
                                        replaceDialog.setOnDismissListener { if(!confirmed) key.fill('\u0000') }
                                        replaceDialog.show()
                                    }
                                }
                            }.create()
                        conflictDialog.setOnDismissListener { if(!handedOff) key.fill('\u0000') }
                        conflictDialog.show()
                    }
                }
            }
            where()?.let { check(it) } ?: run { pending={ if(it!=null) check(it) else key.fill('\u0000') };chooseFolder(2) }
            true
        }
    }
    private fun openArchive(doc:InputDoc,immediate:Boolean=false,key:CharArray=charArrayOf(),confirmTar:Boolean=false) {
        job("Mở ${doc.path}",{ storage.open(doc.uri,key,confirmTar) },{ e->
            if(e is TarConfirmRequiredException && !confirmTar && !stop) {
                var accepted=false
                val warn=AlertDialog.Builder(this).setTitle("Cảnh báo tệp TAR nén")
                    .setMessage(e.message ?: "Lớp TAR có tỷ lệ nén bất thường. Chỉ tiếp tục nếu bạn tin cậy nguồn tệp.")
                    .setNegativeButton("Hủy",null)
                    .setPositiveButton("Tiếp tục mở") { _,_-> accepted=true; openArchive(doc,immediate,key,true) }
                    .create()
                warn.setOnDismissListener { if(!accepted) key.fill('\u0000') }
                warn.show()
            } else {
                key.fill('\u0000')
                if(!stop) {
                    val form=form()
                    form.addView(text(e.message ?: "Không mở được tệp",14,muted).apply { setSingleLine(false) })
                    val pass=password(form)
                    dialog("Thử lại",form,"Mở",onDismiss={ pass.text.clear() }) {
                        if(hasInvalidPasswordChars(pass.text)) {
                            pass.error="Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng";return@dialog false
                        }
                        openArchive(doc,immediate,takePassword(pass))
                        true
                    }
                }
            }
        },onAbort={ key.fill('\u0000') }) { view ->
            release()
            archive=view;archiveName=doc.path;secret=key
            reset()
            if(immediate) extract(view.entries)
        }
    }
    private fun extract(entries:List<Member>) {
        val view=archive ?: return
        val form=form()
        val total=ZipCore.total(entries)
        form.addView(text("${entries.size} mục   ·   "+size(total).ifBlank { "Không rõ dung lượng" },14,muted))
        if(total==null || total>512L*1024*1024 && total>view.archive.length()*100.0)
            form.addView(text("Kiểm tra dung lượng trống. Chỉ giải nén nguồn tin cậy.",14,green).apply { setSingleLine(false) })
        val default=Options.stem(archiveName)
        val single=entries.singleOrNull()?.folder==false && Build.VERSION.SDK_INT>=29
        val where=target(form,single)
        val wrap=CheckBox(this).apply { text="Tạo thư mục riêng";setTextColor(ink) }
        form.addView(wrap)
        val name=field("Thư mục kết quả").apply { setText(default);visibility=View.GONE }
        form.addView(name,-1,-2)
        wrap.setOnCheckedChangeListener { _,on->name.visibility=if(on) View.VISIBLE else View.GONE }
        val pass=password(form)
        if(secret.isNotEmpty()) pass.hint="Dùng mật khẩu đã nhập"
        dialog("Giải nén · $archiveName",form,"Giải nén",onDismiss={ pass.text.clear() }) {
            val plan=runCatching { ExtractionPlan.forSelection(entries,name.text.toString().trim(),wrap.isChecked) }
                .getOrElse { name.error="Tên không hợp lệ";return@dialog false }
            if(hasInvalidPasswordChars(pass.text)) {
                pass.error="Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng";return@dialog false
            }
            val key=if(pass.length()>0) takePassword(pass) else secret.copyOf()
            fun save(dest:Uri?) {
                job("Đang giải nén",{
                    try { storage.extract(view,entries,dest,plan,key) } finally { key.fill('\u0000') }
                },onAbort={ key.fill('\u0000') }) {
                    val all=entries.size==view.entries.size && entries.toSet()==view.entries.toSet()
                    completed(it,true,if(all) view.original else null)
                }
            }
            val dest=where()
            if(dest!=null || single && plan.direct) save(dest) else { pending={ if(it!=null) save(it) else key.fill('\u0000') };chooseFolder(2) }
            true
        }
    }
    private fun <T> job(title:String,work:()->T,failure:((Exception)->Unit)?=null,onAbort:(()->Unit)?=null,done:(T)->Unit) {
        if(busy || isDestroyed) { onAbort?.invoke(); return }
        busy=true;stop=false
        val form=form()
        message=text(title,15).apply { setSingleLine(false) }
        meter=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true }
        form.addView(message,-1,-2);form.addView(meter,-1,dp(28))
        val popup=AlertDialog.Builder(this).setView(form).setCancelable(false).setNegativeButton("Hủy",null).create()
        val show=Runnable {
            if(busy && !isDestroyed && !isFinishing) {
                popup.show()
                popup.getButton(-2).setOnClickListener { stop=true;message?.text="Đang hủy…" }
            }
        }
        val handler=Handler(Looper.getMainLooper())
        handler.postDelayed(show,180)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread {
            val result=runCatching(work)
            runOnUiThread {
                handler.removeCallbacks(show)
                busy=false;meter=null;message=null
                if(!isDestroyed) {
                    popup.dismiss()
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if(isDestroyed || isFinishing || stop) {
                    onAbort?.invoke()
                    (result.getOrNull() as? Opened)?.let { thread { Storage.remove(it.root) } }
                    if(isDestroyed || isFinishing) release() else toast("Đã hủy")
                } else result.fold(done) { e ->
                    if(failure!=null && e is Exception) failure(e) else toast(e.message ?: "Không hoàn tất được tác vụ")
                }
            }
        }
    }
}
