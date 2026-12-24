package net.trinhdao.hdzip

import java.io.*
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

data class Member(val path:String, val size:Long?, val folder:Boolean=false, val stream:Boolean=false)
data class Options(val format:String="zip", val level:Int=1, val threads:Int=0) {
    val codec get() = when(format.substringAfterLast('.')) {
        "gz" -> "gzip"
        "bz2" -> "bzip2"
        else -> format
    }
    val raw get() = format in listOf("gz","bz2","xz")
    val compound get() = format.startsWith("tar.")
    val writableStream get() = format!="7z" && !(format=="zip" && level==0)
    val supportsPassword get() = format=="zip" || format=="7z"
    val workers get() = if(threads==0) Runtime.getRuntime().availableProcessors().coerceIn(1,4) else threads.coerceIn(1,8)
    companion object {
        val formats=listOf("zip","7z","tar","gz","bz2","xz","tar.gz","tar.bz2","tar.xz")
        fun store(name:String) = name.substringAfterLast('.',"").lowercase() in
            setOf("mp4","mkv","mov","webm","mp3","m4a","jpg","jpeg","png","webp","heic","zip","7z","rar","apk","gz","xz","bz2")
        fun stem(name:String):String {
            val suffix=formats.sortedByDescending { it.length }.firstOrNull { name.endsWith(".$it",true) }
            return (if(suffix==null) name.substringBeforeLast('.') else name.dropLast(suffix.length+1)).ifBlank { "HDZip" }
        }
    }
}

class ZipCore(private val binary:File, private val stopped:()->Boolean) {
    var percent:(Int)->Unit = {}
    var onRead:(Long)->Unit = {}
    var watch:()->Unit = {}
    companion object {
        const val RESERVE=128L*1024*1024
        const val MAX_ITEMS=100000
        fun safeName(name:String):String {
            require(name.isNotBlank() && name!="." && name!=".." && name.toByteArray().size<=255 &&
                name.none { it in "/\\:" || it.isISOControl() }) { "Tên không hợp lệ hoặc quá dài" }
            return name
        }
        fun safePath(path:String):String {
            val parts=path.split('/')
            require(parts.size<=48) { "Quá nhiều cấp thư mục" }
            parts.forEach { safeName(it) }
            return path
        }
        fun total(entries:List<Member>):Long? {
            var size=0L
            for (m in entries) if (!m.folder) size=Math.addExact(size,m.size ?: return null)
            return size
        }
        fun parse(text:String, fallback:String):List<Member> {
            val result=ArrayList<Member>()
            val seen=HashSet<String>()
            val fields=mutableMapOf<String,String>()
            fun flush() {
                if ("Size" !in fields) {
                    require("Path" !in fields) { "Danh sách tệp không hợp lệ" }
                    fields.clear()
                    return
                }
                val attr=fields["Attributes"].orEmpty().trim()
                val folder=fields["Folder"]=="+" || attr.startsWith("D") || fields["Mode"]?.startsWith("d")==true
                val path=safePath((fields["Path"] ?: fallback).removeSuffix("/"))
                require(fields["Symbolic Link"].isNullOrEmpty() && fields["Hard Link"].isNullOrEmpty() &&
                    !Regex("(^| )l[rwx-]{9}").containsMatchIn(attr) && fields["Mode"]?.startsWith("l")!=true) {
                    "Không hỗ trợ liên kết trong tệp nén"
                }
                require(seen.add(path.lowercase()) && seen.size<=MAX_ITEMS) { "Trùng tên hoặc quá 100.000 mục" }
                val size=fields.getValue("Size").ifBlank { null }?.let { it.toLong().also { n->require(n>=0) } }
                result.add(Member(path,size,folder,"Path" !in fields))
                fields.clear()
            }
            for (line in text.lineSequence()) {
                if (line.isEmpty()) { flush(); continue }
                val i=line.indexOf(" = ")
                if(i<1) {
                    require(fields.isEmpty() || "Comment" in fields) { "Tên tệp có ký tự xuống dòng" }
                    continue
                }
                val k=line.take(i)
                if(k in listOf("Path","Size","Folder","Attributes","Mode","Symbolic Link","Hard Link","Comment"))
                    require(fields.put(k,line.drop(i+3))==null) { "Thông tin tệp không rõ ràng" }
            }
            flush()
            require(result.isNotEmpty()) { "Tệp nén rỗng hoặc chưa được hỗ trợ" }
            return result
        }
    }
    fun check() { if(stopped()) throw CancellationException() }

    fun inspect(root:File) {
        var count=0
        fun visit(dir:File,depth:Int) {
            check()
            require(depth<=48) { "Quá nhiều cấp thư mục" }
            for(f in dir.listFiles() ?: throw IOException("Không đọc được thư mục")) {
                safeName(f.name)
                require(++count<=MAX_ITEMS && !Files.isSymbolicLink(f.toPath())) { "Quá nhiều tệp hoặc chứa liên kết" }
                if(f.isDirectory) visit(f,depth+1) else require(f.isFile)
            }
        }
        visit(root,0)
    }

    // Separate pipes keep binary output, percentages and the password isolated.
    private fun run(dir:File,args:List<String>,password:CharArray, source:InputStream?=null,
                    dest:OutputStream?=null, listing:Boolean=false) {
        check()
        require(binary.canExecute()) { "Không thể chạy 7-Zip ARM64" }
        require(password.none { it=='\n' || it=='\r' || it=='\u0000' })
        require(source==null || password.isEmpty())
        val cmd=listOf(binary.absolutePath,if(listing) "-bso1" else "-bso0","-bse0",
            if(listing) "-bsp0" else "-bsp2","-sccUTF-8") + args
        val pb=ProcessBuilder(cmd).directory(dir)
        pb.environment()["LANG"]="C.UTF-8"
        pb.environment()["TMPDIR"]=dir.absolutePath
        val child=pb.start()
        val problem=AtomicReference<Throwable?>()
        fun worker(task:()->Unit)=thread(isDaemon=true) {
            try { task() } catch(t:Throwable) {
                problem.compareAndSet(null,t)
                child.destroyForcibly()
            }
        }
        val send=worker {
            if(source!=null) {
                child.outputStream.use { pipe ->
                    val buf=ByteArray(256*1024)
                    var n=0L
                    while(true) {
                        check()
                        val len=source.read(buf)
                        if(len<0) break
                        pipe.write(buf,0,len)
                        n+=len
                        onRead(n)
                    }
                }
            } else {
                try { child.outputStream.bufferedWriter().use {
                    if(password.isNotEmpty()) { it.write(password); it.newLine() }
                } } catch(_:IOException) { /* An unencrypted archive may already have closed stdin. */ }
            }
        }
        val receive=worker {
            child.inputStream.use { stream ->
                val buf=ByteArray(256*1024)
                var n=0L
                while(true) {
                    check()
                    val len=stream.read(buf)
                    if(len<0) break
                    n+=len
                    if(listing) require(n<=32L*1024*1024) { "Danh sách quá lớn để duyệt" }
                    dest?.write(buf,0,len)
                }
            }
        }
        val updates=worker {
            child.errorStream.buffered().use {
                var value=0
                while(true) {
                    val c=it.read()
                    if(c<0) break
                    if(c==37 && value in 1..100) percent(value)
                    value=if(c in 48..57) (value*10+c-48).coerceAtMost(1000) else 0
                }
            }
        }
        try {
            while(!child.waitFor(200,TimeUnit.MILLISECONDS)) { check(); watch() }
        } finally {
            if(child.isAlive) { child.destroyForcibly(); child.waitFor() }
            send.join(); receive.join(); updates.join()
        }
        check()
        problem.get()?.let { throw it }
        if(child.exitValue()!=0) throw IOException(
            if(child.exitValue()==8) "Không đủ RAM. Hãy giảm mức nén hoặc số luồng."
            else "7-Zip báo lỗi ${child.exitValue()}. Kiểm tra mật khẩu, tệp nguồn và dung lượng trống."
        )
    }

    fun list(archive:File, secret:CharArray, work:File):List<Member> {
        val data=ByteArrayOutputStream()
        run(work,listOf("l","-slt","-ba","--",archive.absolutePath),secret,dest=data,listing=true)
        val entries=parse(data.toString("UTF-8"),Options.stem(archive.name))
        return if(archive.extension.lowercase() in listOf("gz","bz2","xz") && entries.size==1)
            listOf(entries.single().copy(stream=true)) else entries
    }

    fun pack(input:File,archive:File,format:String,password:CharArray) =
        create(input,archive,Options(format),password)

    fun create(input:File,archive:File,opt:Options,password:CharArray,
               single:Pair<String,InputStream>?=null, dest:OutputStream?=null) {
        require(opt.format in Options.formats && opt.level in listOf(0,1,3,5,7,9))
        require(password.isEmpty() || opt.supportsPassword) { "Định dạng không hỗ trợ mật khẩu" }
        require(opt.format!="zip" || password.all { it.code in 32..126 }) { "Mật khẩu ZIP cần ký tự ASCII. Hãy chọn 7Z." }
        require(dest==null || opt.writableStream)
        require(single==null || (!opt.compound && opt.format!="tar" && password.isEmpty()))
        if(single==null) inspect(input)
        if(opt.compound) {
            val tar=File(archive.parentFile,"bundle.tar")
            try {
                create(input,tar,Options("tar"),charArrayOf())
                tar.inputStream().use { create(input,archive,opt.copy(format=opt.format.substringAfterLast('.')),
                    charArrayOf(),archive.name.substringBeforeLast('.') to it,dest) }
            } finally { tar.delete() }
            return
        }
        val args=mutableListOf("a","-sse","-t${opt.codec}","-mmt=${opt.workers}","-spd")
        if(opt.format!="tar") args.add("-mx=${opt.level}")
        if(opt.format=="zip") args.add("-mcu=on")
        if(opt.codec in listOf("7z","xz") && opt.level>=5) args.add("-md=16m")
        if(password.isNotEmpty()) { args.add("-p"); args.add(if(opt.format=="zip") "-mem=AES256" else "-mhe=on") }
        if(dest!=null) args.add("-so")
        if(single!=null) args.add("-si${safeName(single.first)}")
        args.add("--")
        args.add(archive.absolutePath)
        if(single==null) args.add(".")
        run(input,args,password,single?.second,dest)
        if(dest==null) require(archive.isFile && archive.length()>0) { "Không tạo được tệp nén" }
    }

    fun read(archive:File,entry:Member,dest:OutputStream,password:CharArray,work:File) {
        val args=mutableListOf("x","-so","-y","-spd","-ssc","-snl-","-snh-","--",archive.absolutePath)
        if(!entry.stream) args.add(safePath(entry.path))
        var count=0L
        run(work,args,password,dest=object:OutputStream(){
            override fun write(b:Int) = write(byteArrayOf(b.toByte()),0,1)
            override fun write(b:ByteArray,off:Int,len:Int) {
                count+=len
                if(entry.size!=null && count>entry.size) throw IOException("Kích thước giải nén không khớp")
                dest.write(b,off,len)
                onRead(count)
            }
        })
        if(entry.size!=null && count!=entry.size) throw IOException("Dữ liệu giải nén chưa đầy đủ")
    }

    fun unpack(archive:File, output:File, password:CharArray, selected:List<Member>?=null) {
        require(output.mkdir()) { "Không tạo được thư mục tạm" }
        val args=mutableListOf("x","-y","-aou","-spd","-ssc","-snl-","-snh-","-o${output.absolutePath}")
        val list=File(output.parentFile,"selection.txt")
        try {
            if(selected!=null) {
                list.bufferedWriter().use { w-> selected.filterNot { it.folder }.forEach {
                    w.appendLine(safePath(it.path))
                } }
                args.add("-scsUTF-8")
                args.add("-i@${list.absolutePath}")
            }
            run(output,args+listOf("--",archive.absolutePath),password)
            inspect(output)
        } finally { list.delete() }
    }
}

// Only remap output names. 7-Zip must still receive the original member paths.
data class ExtractionPlan(val name:String, val direct:Boolean, val stripRoot:Boolean) {
    fun relative(entry:Member):String {
        val path=ZipCore.safePath(entry.path)
        return if(stripRoot) path.substringAfter('/',"") else path
    }
    companion object {
        fun forSelection(entries:List<Member>,base:String,wrap:Boolean):ExtractionPlan {
            require(entries.isNotEmpty()) { "Chưa chọn mục nào" }
            if(!wrap) {
                val first=entries.first()
                val path=ZipCore.safePath(first.path)
                if(entries.size==1 && !first.folder)
                    return ExtractionPlan(path.substringAfterLast('/'),true,false)
                val top=path.substringBefore('/')
                if(entries.all { it.path.startsWith("$top/") || it.folder && it.path==top })
                    return ExtractionPlan(top,false,true)
            }
            return ExtractionPlan(ZipCore.safeName(base),false,false)
        }
    }
}
