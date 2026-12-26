package net.trinhdao.hdzip

import java.io.*
import java.nio.CharBuffer
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

interface UserFacingError {
    val userMessage: String
}

open class UserFacingException(
    override val userMessage: String,
    cause: Throwable? = null
) : IOException(userMessage, cause), UserFacingError

class UserInputException(
    override val userMessage: String,
    cause: Throwable? = null
) : IllegalArgumentException(userMessage, cause), UserFacingError

internal inline fun requireUser(value: Boolean, lazyMessage: () -> String) {
    if (!value) throw UserInputException(lazyMessage())
}

internal inline fun checkUser(value: Boolean, lazyMessage: () -> String) {
    if (!value) throw UserFacingException(lazyMessage())
}

private val INTERNAL_PATH_MARKERS = listOf(
    "/data/user/",
    "/data/data/",
    "/data/app/",
    "/proc/",
    "/storage/emulated/",
    "cache/hdzip-"
)

private fun containsInternalPath(text: String): Boolean {
    val lower = text.lowercase(Locale.ROOT)
    return INTERNAL_PATH_MARKERS.any { it in lower }
}

fun formatUserError(t: Throwable, fallback: String = "Không hoàn tất được tác vụ"): String = when (t) {
    is UserFacingError -> t.userMessage.trim().takeIf { it.isNotEmpty() && !containsInternalPath(it) } ?: fallback
    is CancellationException -> "Đã hủy"
    is OutOfMemoryError -> "Không đủ RAM để xử lý. Hãy giảm mức nén hoặc đóng ứng dụng khác."
    is java.nio.file.NoSuchFileException, is FileNotFoundException -> "Tệp hoặc thư mục không còn tồn tại"
    is java.nio.file.AccessDeniedException, is SecurityException -> "Không có quyền truy cập tệp hoặc thư mục"
    is java.nio.file.FileAlreadyExistsException -> "Tệp hoặc thư mục đã tồn tại"
    is java.nio.file.DirectoryNotEmptyException -> "Thư mục đích không trống"
    is ArithmeticException -> "Dung lượng dữ liệu vượt quá giới hạn hỗ trợ"
    is IOException -> {
        val m = t.message.orEmpty().lowercase(Locale.ROOT)
        when {
            "enospc" in m || "no space left" in m || "not enough space" in m -> "Không đủ dung lượng trống để hoàn tất"
            "erofs" in m || "read-only file system" in m -> "Bộ nhớ đang ở chế độ chỉ đọc"
            "enametoolong" in m -> "Tên hoặc đường dẫn tệp quá dài"
            "eacces" in m || "eperm" in m || "permission denied" in m -> "Không có quyền truy cập tệp hoặc thư mục"
            else -> (t.cause as? UserFacingError)
                ?.userMessage?.trim()
                ?.takeIf { it.isNotEmpty() && !containsInternalPath(it) }
                ?: fallback
        }
    }
    else -> fallback
}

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
        private val stemFormats=formats+listOf("tar.zst","tzst","tgz","tbz2","txz","zst")
        fun store(name:String) = name.substringAfterLast('.',"").lowercase() in
            setOf("mp4","mkv","mov","webm","mp3","m4a","jpg","jpeg","png","webp","heic","zip","7z","rar","apk","gz","xz","bz2","zst")
        fun stem(name:String):String {
            val suffix=stemFormats.sortedByDescending { it.length }.firstOrNull { name.endsWith(".$it",true) }
            return (if(suffix==null) name.substringBeforeLast('.') else name.dropLast(suffix.length+1)).ifBlank { "HDZip" }
        }
    }
}

private class BoundedInputStream(
    private val delegate:InputStream,
    private val limit:Long,
    private val onCheck:()->Unit
) : InputStream() {
    private var count=0L
    private fun account(n:Int) {
        if(n>0) {
            onCheck()
            count+=n
            requireUser(count<=limit) { "Danh sách quá lớn để duyệt" }
        }
    }
    override fun read():Int {
        onCheck()
        val b=delegate.read()
        if(b>=0) account(1)
        return b
    }
    override fun read(b:ByteArray,off:Int,len:Int):Int {
        onCheck()
        val n=delegate.read(b,off,len)
        account(n)
        return n
    }
    override fun close() = delegate.close()
}

class ZipCore(private val binary:File, private val stopped:()->Boolean) {
    var percent:(Int)->Unit = {}
    var onRead:(Long)->Unit = {}
    var watch:()->Unit = {}
    companion object {
        const val RESERVE=128L*1024*1024
        const val MAX_ITEMS=100000
        const val MAX_LISTING_BYTES=32L*1024*1024
        private const val MAX_STDERR_CHARS=16*1024
        private const val MAX_STDERR_LINE=4096
        private val TRACKED_KEYS=setOf(
            "Path","Size","Folder","Attributes","Mode",
            "Symbolic Link","Hard Link","Link","Copy Link","Comment","Alternate Stream"
        )
        private val LINK_KEYS=setOf("Symbolic Link","Hard Link","Link","Copy Link")
        private val KNOWN_POST_KEYS=setOf(
            "CRC","Method","Characteristics","Host OS","Version","Volume Index","Offset",
            "Device Major","Device Minor","Dev Major","Dev Minor","Packed Size","Modified",
            "Created","Accessed","Encrypted","Solid","Commented","Split Before","Split After",
            "User","Group","User ID","Group ID","Block","Blocks","Links","NT Security",
            "SHA-1","SHA-256","Checksum","Read-only","Out Name","Metadata Changed","Code Page","SubType"
        )
        private val POSIX_SPECIAL=Regex("^[lcbps][rwxstST\\-]{9}$")
        private val POSIX_ANY_MODE=Regex("^.[rwxstST\\-]{9}$")
        private val HEX8=Regex("^[0-9a-fA-F]{8}$")

        fun classifyExitError(exitCode:Int, stderr:String, passwordEmpty:Boolean=false):String {
            if(exitCode==8) return "Không đủ RAM. Hãy giảm mức nén hoặc số luồng."
            val s=stderr.lowercase(Locale.ROOT)
            return when {
                "data error in encrypted file" in s -> "Sai mật khẩu hoặc dữ liệu nén bị hỏng."
                "wrong password" in s || "cannot open encrypted archive" in s -> "Sai mật khẩu hoặc tệp nén được bảo vệ bằng mật khẩu."
                exitCode==255 && "break signaled" in s && passwordEmpty -> "Tệp nén được bảo vệ bằng mật khẩu. Hãy nhập mật khẩu."
                "no space left" in s || "not enough space" in s || "can not write" in s || "disk full" in s ->
                    "Không đủ dung lượng trống để hoàn tất."
                "unsupported method" in s -> "Tệp nén sử dụng phương thức nén chưa được hỗ trợ."
                "cannot open the file as" in s || "can not open the file as" in s || "is not archive" in s ||
                    "headers error" in s || "unexpected end of archive" in s ->
                    "Tệp nén bị hỏng hoặc định dạng chưa được hỗ trợ."
                "data error" in s || "crc failed" in s || "unexpected end of data" in s ->
                    "Dữ liệu bên trong tệp nén bị hỏng hoặc chưa đầy đủ."
                "cannot open file" in s || "can not open file" in s || "no such file" in s ->
                    "Không thể mở tệp nguồn để xử lý."
                else -> "7-Zip báo lỗi $exitCode. Kiểm tra mật khẩu, tệp nguồn và dung lượng trống."
            }
        }

        fun safeName(name:String):String {
            requireUser(name.isNotBlank() && name!="." && name!=".." && name.toByteArray(Charsets.UTF_8).size<=255 &&
                name.none { it in "/\\:" || it.isISOControl() }) { "Tên không hợp lệ hoặc quá dài" }
            return name
        }
        fun safePath(path:String):String {
            val parts=path.split('/')
            requireUser(parts.size<=48) { "Quá nhiều cấp thư mục" }
            parts.forEach { safeName(it) }
            return path
        }
        fun total(entries:List<Member>):Long? {
            var size=0L
            for (m in entries) if (!m.folder) size=Math.addExact(size,m.size ?: return null)
            return size
        }
        private fun isUnsafeLinkOrSpecial(fields:Map<String,String>, attr:String, mode:String?):Boolean {
            if(LINK_KEYS.any { !fields[it].isNullOrEmpty() }) return true
            if(fields["Alternate Stream"]=="+") return true
            if(mode?.trim()?.firstOrNull() in setOf('l','c','b','p','s')) return true
            for(token in attr.split(' ')) {
                if(token.isEmpty()) continue
                if(POSIX_SPECIAL.matches(token)) return true
                if(!POSIX_ANY_MODE.matches(token) && !HEX8.matches(token) && 'L' in token) return true
            }
            return false
        }
        private fun isFolderAttr(fields:Map<String,String>, attr:String, mode:String?):Boolean {
            if(fields["Folder"]=="+") return true
            if(mode?.trim()?.startsWith("d")==true) return true
            for(token in attr.split(' ')) {
                if(token.isEmpty()) continue
                if(POSIX_ANY_MODE.matches(token)) {
                    if(token[0]=='d') return true
                } else if(!HEX8.matches(token) && 'D' in token) {
                    return true
                }
            }
            return false
        }
        private fun listFileLine(path:String):String =
            if(path.first().isWhitespace() || path.last().isWhitespace()) "\"$path\"" else path

        private fun deleteTree(root:File) {
            val path=root.toPath()
            if(!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            if(Files.isSymbolicLink(path)) {
                runCatching { Files.deleteIfExists(path) }
                return
            }
            runCatching {
                val f=path.toFile()
                f.setReadable(true, true)
                f.setWritable(true, true)
                if(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) f.setExecutable(true, true)
            }
            runCatching {
                Files.walkFileTree(path, object:SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(d:Path, a:BasicFileAttributes):FileVisitResult {
                        runCatching {
                            val dir=d.toFile()
                            dir.setReadable(true, true)
                            dir.setWritable(true, true)
                            dir.setExecutable(true, true)
                        }
                        return FileVisitResult.CONTINUE
                    }
                    override fun visitFile(f:Path, a:BasicFileAttributes):FileVisitResult {
                        if(!a.isSymbolicLink) runCatching { f.toFile().setWritable(true, true) }
                        runCatching { Files.deleteIfExists(f) }
                        return FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(d:Path, e:IOException?):FileVisitResult {
                        runCatching { d.toFile().setWritable(true, true); Files.deleteIfExists(d) }
                        return FileVisitResult.CONTINUE
                    }
                    override fun visitFileFailed(f:Path, exc:IOException?):FileVisitResult {
                        runCatching {
                            if(!Files.isSymbolicLink(f)) {
                                val file=f.toFile()
                                file.setReadable(true, true)
                                file.setWritable(true, true)
                                if(Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS)) file.setExecutable(true, true)
                            }
                            Files.deleteIfExists(f)
                        }
                        return FileVisitResult.CONTINUE
                    }
                })
            }
        }

        fun parse(text:String, fallback:String):List<Member> =
            parse(BufferedReader(StringReader(text)), fallback)

        fun parse(reader:BufferedReader, fallback:String, allowEmpty:Boolean=false):List<Member> {
            val result=ArrayList<Member>()
            val seen=HashSet<String>()
            val filePaths=HashSet<String>()
            val dirPrefixes=HashSet<String>()
            val fields=HashMap<String,String>()
            var hasBlockContent=false
            var inComment=false
            fun flush() {
                if(!hasBlockContent) {
                    fields.clear()
                    inComment=false
                    return
                }
                val attr=fields["Attributes"].orEmpty().trim()
                val mode=fields["Mode"]
                // Check link/special fields before Size so trailing blocks cannot be silently skipped.
                requireUser(!isUnsafeLinkOrSpecial(fields, attr, mode)) {
                    "Không hỗ trợ liên kết hoặc tệp đặc biệt trong tệp nén"
                }
                requireUser("Size" in fields) { "Danh sách tệp không hợp lệ" }
                val folder=isFolderAttr(fields, attr, mode)
                val path=safePath((fields["Path"] ?: fallback).removeSuffix("/"))
                val lower=path.lowercase()
                requireUser(seen.add(lower) && seen.size<=MAX_ITEMS) { "Trùng tên hoặc quá 100.000 mục" }
                if(folder) {
                    requireUser(lower !in filePaths) { "Trùng tên tệp và thư mục trong tệp nén" }
                    dirPrefixes.add(lower)
                } else {
                    requireUser(lower !in dirPrefixes) { "Trùng tên tệp và thư mục trong tệp nén" }
                    filePaths.add(lower)
                }
                var slash=lower.indexOf('/')
                while(slash>0) {
                    val prefix=lower.substring(0, slash)
                    requireUser(prefix !in filePaths) { "Trùng tên tệp và thư mục trong tệp nén" }
                    dirPrefixes.add(prefix)
                    slash=lower.indexOf('/', slash+1)
                }
                val size=fields.getValue("Size").ifBlank { null }?.let { it.toLong().also { n->requireUser(n>=0) { "Kích thước tệp không hợp lệ" } } }
                result.add(Member(path,size,folder,"Path" !in fields))
                fields.clear()
                hasBlockContent=false
                inComment=false
            }
            while(true) {
                val line=reader.readLine() ?: break
                if(line.isEmpty()) { flush(); continue }
                if(!hasBlockContent && result.isEmpty() &&
                    (line=="Enter password:" || line=="Enter password (will not be echoed):")) continue
                hasBlockContent=true
                val i=line.indexOf(" = ")
                if(i<1) {
                    requireUser(inComment) { "Tên tệp có ký tự xuống dòng" }
                    continue
                }
                val k=line.take(i)
                val v=line.drop(i+3)
                if(k=="Comment") {
                    requireUser(fields.put(k, v)==null) { "Thông tin tệp không rõ ràng" }
                    inComment=true
                } else if(k in TRACKED_KEYS) {
                    requireUser(fields.put(k, v)==null) { "Thông tin tệp không rõ ràng" }
                    inComment=false
                } else if(k in KNOWN_POST_KEYS) {
                    inComment=false
                }
            }
            flush()
            if(!allowEmpty) requireUser(result.isNotEmpty()) { "Tệp nén rỗng hoặc chưa được hỗ trợ" }
            return result
        }
    }
    fun check() { if(stopped()) throw CancellationException() }

    private fun measureAndVerifyDir(root:File, maxTotalBytes:Long?, checkLimitOnly:Boolean=false):Long {
        var count=0
        var total=0L
        fun visit(dir:File, depth:Int) {
            check()
            requireUser(depth<=48) { "Quá nhiều cấp thư mục" }
            for(f in dir.listFiles() ?: throw UserFacingException("Không đọc được thư mục")) {
                check()
                val p=f.toPath()
                if(!checkLimitOnly) safeName(f.name)
                requireUser(++count<=MAX_ITEMS && !Files.isSymbolicLink(p)) { "Quá nhiều tệp hoặc chứa liên kết" }
                if(f.isDirectory) {
                    visit(f, depth+1)
                } else {
                    val attrs=Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    requireUser(attrs.isRegularFile) { "Tệp không hợp lệ hoặc chứa liên kết" }
                    if(!checkLimitOnly) {
                        val nlink=runCatching {
                            Files.getAttribute(p, "unix:nlink", LinkOption.NOFOLLOW_LINKS) as? Int ?: 1
                        }.getOrDefault(1)
                        requireUser(nlink<=1) { "Quá nhiều tệp hoặc chứa liên kết" }
                    }
                    val len=attrs.size()
                    if(maxTotalBytes!=null) {
                        requireUser(len<=maxTotalBytes-total) { "Dữ liệu giải nén vượt quá giới hạn dung lượng cho phép" }
                    }
                    total+=len
                }
            }
        }
        visit(root, 0)
        return total
    }

    fun inspect(root:File, maxTotalBytes:Long?=null) {
        measureAndVerifyDir(root, maxTotalBytes, checkLimitOnly=false)
    }

    // Separate pipes keep binary output, percentages and the password isolated.
    private fun run(dir:File, args:List<String>, password:CharArray, source:InputStream?=null,
                    dest:OutputStream?=null, listing:Boolean=false, tmpDir:File=dir,
                    onStdout:((InputStream)->Unit)?=null) {
        check()
        requireUser(binary.canExecute()) { "Không thể chạy 7-Zip ARM64" }
        requireUser(password.none { it=='\n' || it=='\r' || it=='\u0000' }) {
            "Mật khẩu không được chứa ký tự xuống dòng hoặc ký tự rỗng"
        }
        require(source==null || password.isEmpty())
        val cmd=listOf(binary.absolutePath,if(listing) "-bso1" else "-bso0","-bse2",
            if(listing) "-bsp0" else "-bsp2","-sccUTF-8") + args
        val pb=ProcessBuilder(cmd).directory(dir)
        pb.environment()["LANG"]="C.UTF-8"
        pb.environment()["TMPDIR"]=tmpDir.absolutePath
        val child=pb.start()
        val problem=AtomicReference<Throwable?>()
        val errBuf=StringBuilder()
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
                try {
                    child.outputStream.use { pipe ->
                        if(password.isNotEmpty()) {
                            val bb=Charsets.UTF_8.encode(CharBuffer.wrap(password))
                            val bytes=ByteArray(bb.remaining())
                            try {
                                bb.get(bytes)
                                pipe.write(bytes)
                                pipe.write('\n'.code)
                                pipe.flush()
                            } finally {
                                bytes.fill(0)
                                if(bb.hasArray()) bb.array().fill(0)
                            }
                        }
                    }
                } catch(_:IOException) { /* An unencrypted archive may already have closed stdin. */ }
            }
        }
        val receive=worker {
            child.inputStream.use { stream ->
                if(onStdout!=null) {
                    val bounded=if(listing) BoundedInputStream(stream, MAX_LISTING_BYTES) { check() } else stream
                    onStdout(bounded)
                } else {
                    val buf=ByteArray(256*1024)
                    var n=0L
                    while(true) {
                        check()
                        val len=stream.read(buf)
                        if(len<0) break
                        n+=len
                        if(listing) requireUser(n<=MAX_LISTING_BYTES) { "Danh sách quá lớn để duyệt" }
                        dest?.write(buf,0,len)
                    }
                }
            }
        }
        val updates=worker {
            child.errorStream.buffered().use {
                var value=0
                val lineBuf=StringBuilder()
                fun flushLine() {
                    val line=lineBuf.toString().trim()
                    lineBuf.setLength(0)
                    if(line.isNotEmpty() && errBuf.length<MAX_STDERR_CHARS) {
                        val remain=MAX_STDERR_CHARS-errBuf.length
                        if(errBuf.isNotEmpty() && remain>1) errBuf.append('\n')
                        val take=minOf(line.length, (MAX_STDERR_CHARS-errBuf.length).coerceAtLeast(0))
                        if(take>0) errBuf.append(line, 0, take)
                    }
                }
                while(true) {
                    if(stopped()) break
                    val c=it.read()
                    if(c<0) break
                    if(c==37 && value in 1..100) percent(value)
                    value=if(c in 48..57) (value*10+c-48).coerceAtMost(1000) else 0
                    when {
                        c==8 -> if(lineBuf.isNotEmpty()) lineBuf.setLength(lineBuf.length-1)
                        c==13 -> lineBuf.setLength(0)
                        c==10 -> flushLine()
                        c in 32..126 -> if(lineBuf.length<MAX_STDERR_LINE) lineBuf.append(c.toChar())
                    }
                }
                flushLine()
            }
        }
        var completedNormally=false
        try {
            while(!child.waitFor(100,TimeUnit.MILLISECONDS)) { check(); watch() }
            completedNormally=true
        } finally {
            if(child.isAlive) {
                child.destroyForcibly()
                child.waitFor(2,TimeUnit.SECONDS)
            }
            val failedExit=completedNormally && !child.isAlive && runCatching { child.exitValue()!=0 }.getOrDefault(true)
            if(completedNormally && !failedExit && !stopped() && problem.get()==null) {
                while(send.isAlive || receive.isAlive || updates.isAlive) {
                    if(stopped() || problem.get()!=null) break
                    if(send.isAlive) send.join(100)
                    if(receive.isAlive) receive.join(100)
                    if(updates.isAlive) updates.join(100)
                }
            } else if(completedNormally && failedExit && !stopped() && problem.get()==null) {
                updates.join(1500)
                receive.join(1500)
                if(send.isAlive) {
                    runCatching { child.outputStream.close() }
                    runCatching { source?.close() }
                    send.interrupt()
                    send.join(1000)
                }
            }
            if(!completedNormally || stopped() || problem.get()!=null ||
                send.isAlive || receive.isAlive || updates.isAlive) {
                runCatching { child.outputStream.close() }
                runCatching { child.inputStream.close() }
                runCatching { child.errorStream.close() }
                runCatching { source?.close() }
                send.interrupt()
                receive.interrupt()
                updates.interrupt()
                val deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1500)
                for(t in listOf(send,receive,updates)) {
                    if(!t.isAlive) continue
                    val leftMs=((deadline-System.nanoTime())/1_000_000L).coerceAtLeast(1L)
                    t.join(leftMs)
                }
            }
        }
        check()
        problem.get()?.let { throw it }
        if(child.exitValue()!=0) throw UserFacingException(
            classifyExitError(child.exitValue(), errBuf.toString(), password.isEmpty())
        )
    }

    fun list(archive:File, secret:CharArray, work:File):List<Member> {
        val fallback=Options.stem(archive.name)
        var parsed=emptyList<Member>()
        run(work, listOf("l","-slt","-ba","--",archive.absolutePath), secret, listing=true, onStdout={ stream ->
            parsed=parse(BufferedReader(InputStreamReader(stream, Charsets.UTF_8)), fallback, allowEmpty=true)
        })
        requireUser(parsed.isNotEmpty()) { "Tệp nén rỗng hoặc chưa được hỗ trợ" }
        return if(archive.extension.lowercase() in listOf("gz","bz2","xz","zst","tzst") && parsed.size==1)
            listOf(parsed.single().copy(stream=true)) else parsed
    }

    fun pack(input:File,archive:File,format:String,password:CharArray) =
        create(input,archive,Options(format),password)

    fun create(input:File,archive:File,opt:Options,password:CharArray,
               single:Pair<String,InputStream>?=null, dest:OutputStream?=null) {
        require(opt.format in Options.formats && opt.level in listOf(0,1,3,5,7,9))
        requireUser(password.isEmpty() || opt.supportsPassword) { "Định dạng không hỗ trợ mật khẩu" }
        requireUser(opt.format!="zip" || password.all { it.code in 32..126 }) { "Mật khẩu ZIP cần ký tự ASCII. Hãy chọn 7Z." }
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
        val tmpBase=archive.parentFile?.takeIf {
            !it.canonicalFile.toPath().startsWith(input.canonicalFile.toPath())
        } ?: input.parentFile ?: input
        val tmpDir=Files.createTempDirectory(tmpBase.toPath(), "hdzip-tmp-").toFile()
        try {
            run(input, args, password, single?.second, dest, tmpDir=tmpDir)
        } finally {
            deleteTree(tmpDir)
        }
        if(dest==null) requireUser(archive.isFile && archive.length()>0) { "Không tạo được tệp nén" }
    }

    fun read(archive:File, entry:Member, dest:OutputStream, password:CharArray, work:File,
             maxBytes:Long?=null, onChunk:((Long)->Unit)?=null):Long {
        val args=mutableListOf("x","-so","-y","-spd","-ssc","-snl-","-snh-","-snld0")
        if(!entry.stream) args.add("-i!${safePath(entry.path)}")
        args.add("--")
        args.add(archive.absolutePath)
        var count=0L
        var sinceChunk=0L
        run(work,args,password,dest=object:OutputStream(){
            override fun write(b:Int) = write(byteArrayOf(b.toByte()),0,1)
            override fun write(b:ByteArray,off:Int,len:Int) {
                count+=len
                if(entry.size!=null && count>entry.size) throw UserFacingException("Kích thước giải nén không khớp")
                if(maxBytes!=null && count>maxBytes) throw UserFacingException("Dữ liệu giải nén vượt quá giới hạn dung lượng cho phép")
                dest.write(b,off,len)
                onRead(count)
                if(onChunk!=null) {
                    sinceChunk+=len
                    if(sinceChunk>=4L*1024*1024) {
                        sinceChunk=0L
                        onChunk(count)
                    }
                }
            }
        })
        if(entry.size!=null && count!=entry.size) throw UserFacingException("Dữ liệu giải nén chưa đầy đủ")
        return count
    }

    fun unpack(archive:File, output:File, password:CharArray, selected:List<Member>?=null,
               maxTotalBytes:Long?=null) {
        val work=output.parentFile ?: output
        if(selected==null) {
            list(archive, password, work)
        }
        requireUser(output.mkdir()) { "Không tạo được thư mục tạm" }
        val args=mutableListOf("x","-y","-aou","-spd","-ssc","-snl-","-snh-","-snld0","-o${output.absolutePath}")
        val list=File(work,"selection.txt")
        val prevWatch=watch
        var lastScan=0L
        var extractedSoFar=0L
        try {
            if(maxTotalBytes!=null) {
                watch={
                    prevWatch()
                    val now=System.nanoTime()
                    if(now-lastScan>=500_000_000L) {
                        lastScan=now
                        measureAndVerifyDir(output, maxTotalBytes, checkLimitOnly=true)
                    }
                }
            }
            if(selected!=null) {
                val targetFiles=selected.filterNot { it.folder }
                if(targetFiles.isEmpty()) return
                val quoted=targetFiles.filter { '"' in it.path }
                val batched=targetFiles.filter { '"' !in it.path }
                if(batched.isNotEmpty()) {
                    list.bufferedWriter(Charsets.UTF_8).use { w ->
                        batched.forEach { w.appendLine(listFileLine(safePath(it.path))) }
                    }
                    run(output, args+listOf("-scsUTF-8","-i@${list.absolutePath}","--",archive.absolutePath), password)
                    if(quoted.isNotEmpty()) {
                        extractedSoFar=measureAndVerifyDir(output, maxTotalBytes, checkLimitOnly=false)
                    }
                }
                if(quoted.isNotEmpty()) {
                    val outCanon=output.canonicalFile.toPath()
                    for(entry in quoted) {
                        check()
                        val rel=safePath(entry.path)
                        val destFile=File(output, rel)
                        val parentDir=destFile.parentFile ?: output
                        if(!parentDir.exists()) checkUser(parentDir.mkdirs() || parentDir.isDirectory) {
                            "Không tạo được thư mục tạm"
                        }
                        requireUser(parentDir.canonicalFile.toPath().startsWith(outCanon)) {
                            "Đường dẫn hoặc liên kết không được phép"
                        }
                        requireUser(!Files.isSymbolicLink(destFile.toPath())) {
                            "Không hỗ trợ liên kết trong tệp nén"
                        }
                        requireUser(destFile.canonicalFile.toPath().startsWith(outCanon)) {
                            "Đường dẫn hoặc liên kết không được phép"
                        }
                        val remaining=maxTotalBytes?.let { (it-extractedSoFar).coerceAtLeast(0L) }
                        destFile.outputStream().use { out ->
                            extractedSoFar+=read(
                                archive, entry, out, password, work,
                                maxBytes=remaining,
                                onChunk={ watch() }
                            )
                        }
                    }
                }
            } else {
                run(output, args+listOf("--",archive.absolutePath), password)
            }
            inspect(output, maxTotalBytes)
        } finally {
            watch=prevWatch
            list.delete()
        }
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
            requireUser(entries.isNotEmpty()) { "Chưa chọn mục nào" }
            if(!wrap) {
                val first=entries.first()
                val path=ZipCore.safePath(first.path)
                if(entries.size==1 && !first.folder)
                    return ExtractionPlan(path.substringAfterLast('/'),true,false)
                val top=path.substringBefore('/')
                if(entries.all { it.path.startsWith("$top/", ignoreCase=true) || (it.folder && it.path.equals(top, ignoreCase=true)) })
                    return ExtractionPlan(top,false,true)
            }
            return ExtractionPlan(ZipCore.safeName(base),false,false)
        }
    }
}
