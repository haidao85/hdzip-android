package net.trinhdao.hdzip

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import java.io.*
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class InputDoc(val uri:Uri,val path:String,val bytes:Long?,val folder:Boolean=false)
data class Opened(val root:File,val archive:File,val entries:List<Member>,val original:SourceStamp?,
                  val archiveStamp:SourceStamp?=original,val archiveBytes:Long=archive.length())
data class Saved(val label:String,val folder:Uri?,val files:List<InputDoc>)
class TarConfirmRequiredException(message:String):UserFacingException(message)

class Storage(private val context:Context, private val cache:File,
              binary:File, stopped:()->Boolean, private val report:(String,Long,Long?,Long)->Unit) {
    private val resolver:ContentResolver=context.contentResolver
    private val engine=ZipCore(binary,stopped)
    val local by lazy { LocalFiles(android.os.Environment.getExternalStorageDirectory()) { engine.check() } }
    fun checkCancelled() = engine.check()
    fun file(uri:Uri):File {
        require(uri.scheme=="file")
        return local.checked(File(requireNotNull(uri.path)),true)
    }
    fun transfer(sources:List<File>,parent:File,move:Boolean) {
        stage(if(move) "Di chuyển" else "Sao chép")
        local.transfer(sources,parent,move) { progress(it) }
    }
    private var phase=""
    private var size:Long?=null
    private var start=0L
    private var last=0L

    companion object {
        private const val DIR=Docs.Document.MIME_TYPE_DIR
        private const val SPACE_CHECK_BYTES=4L*1024*1024
        internal const val TAR_CONFIRM_BYTES=64L*1024*1024
        internal const val TAR_CONFIRM_RATIO=100L
        private val COMPRESSED_TAR_SUFFIXES=listOf(
            ".tar.gz",".tar.bz2",".tar.xz",".tar.zst",".tgz",".tbz2",".txz",".tzst"
        )
        private val activeTempDirs=ConcurrentHashMap.newKeySet<String>()

        internal fun isCompressedTarName(name:String):Boolean =
            COMPRESSED_TAR_SUFFIXES.any { name.endsWith(it, ignoreCase=true) }

        internal fun needsTarConfirm(uncompressedBytes:Long?, archiveBytes:Long, confirmTar:Boolean):Boolean =
            !confirmTar && uncompressedBytes!=null && uncompressedBytes>TAR_CONFIRM_BYTES &&
                archiveBytes>0L && uncompressedBytes>archiveBytes*TAR_CONFIRM_RATIO

        internal fun resolveMime(name:String, lookup:(String)->String?):String {
            val dot=name.lastIndexOf('.')
            if(dot<=0 || dot>=name.length-1) return "application/octet-stream"
            val ext=name.substring(dot+1).lowercase(Locale.ROOT)
            return lookup(ext)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        }

        internal fun uniqueName(existingLowerNames:Set<String>, base:String, suffix:String):String {
            var n=1
            var name=base+suffix
            while(name.lowercase(Locale.ROOT) in existingLowerNames) name="$base (${n++})$suffix"
            return ZipCore.safeName(name)
        }

        internal fun hasNameConflict(existingEntries:Iterable<Pair<String,Boolean>>, targetName:String):Boolean =
            existingEntries.any { (name, isDir) -> !isDir && name.equals(targetName, ignoreCase=true) }

        internal fun normalizeExtractDirKey(parts:List<String>):String =
            parts.joinToString("/") { it.lowercase(Locale.ROOT) }

        internal fun isSameOverwriteTarget(
            srcUri:String, srcFile:File?, srcAuthority:String?, srcDocId:String?,
            targetUri:String, targetFile:File?, targetAuthority:String?, targetDocId:String?
        ):Boolean =
            srcUri==targetUri ||
                (targetFile!=null && srcFile!=null && runCatching { srcFile.canonicalFile==targetFile.canonicalFile }.getOrDefault(false)) ||
                (targetDocId!=null && srcDocId!=null && srcAuthority!=null && targetAuthority!=null &&
                    srcAuthority.equals(targetAuthority, ignoreCase=true) && srcDocId==targetDocId)

        internal fun moveAtomic(
            src:Path,
            dst:Path,
            replace:Boolean,
            link:(Path,Path)->Unit = { d, s -> Files.createLink(d,s) }
        ) {
            if(!replace) {
                if(Files.exists(dst,LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(dst.toString())
                var linked=false
                try {
                    link(dst,src)
                    linked=true
                } catch(e:FileAlreadyExistsException) {
                    throw e
                } catch(_:UnsupportedOperationException) {
                    // Filesystem without hardlink support (e.g., FAT/FUSE).
                } catch(_:SecurityException) {
                    // Hardlink disallowed by Android security policy / SELinux.
                } catch(_:IOException) {
                    // Fall back when link() is disallowed by FUSE/SELinux.
                }
                if(linked) {
                    Files.delete(src)
                    return
                }
                if(Files.exists(dst,LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(dst.toString())
                Files.move(src,dst)
                return
            }
            try {
                Files.move(src,dst,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } catch(_:AtomicMoveNotSupportedException) {
                Files.move(src,dst,StandardCopyOption.REPLACE_EXISTING)
            }
        }

        internal fun registerTempDir(dir:File):File {
            activeTempDirs.add(dir.name)
            return dir
        }

        internal fun unregisterTempDir(dir:File) {
            activeTempDirs.remove(dir.name)
        }

        fun cleanOrphanCache(cacheDir:File) {
            val entries=cacheDir.listFiles() ?: return
            for(entry in entries) {
                val name=entry.name
                if(name.startsWith("hdzip-") && name !in activeTempDirs) {
                    remove(entry)
                }
            }
        }

        fun remove(root:File) {
            try {
                val path=root.toPath()
                if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) return
                if(Files.isSymbolicLink(path)) {
                    runCatching { Files.deleteIfExists(path) }
                    return
                }
                runCatching {
                    val f=path.toFile()
                    f.setReadable(true,true)
                    f.setWritable(true,true)
                    if(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)) f.setExecutable(true,true)
                }
                runCatching {
                    Files.walkFileTree(path,object:SimpleFileVisitor<Path>() {
                        override fun preVisitDirectory(d:Path,a:BasicFileAttributes):FileVisitResult {
                            runCatching {
                                val dir=d.toFile()
                                dir.setReadable(true,true)
                                dir.setWritable(true,true)
                                dir.setExecutable(true,true)
                            }
                            return FileVisitResult.CONTINUE
                        }
                        override fun visitFile(f:Path,a:BasicFileAttributes):FileVisitResult {
                            if(!a.isSymbolicLink) runCatching { f.toFile().setWritable(true,true) }
                            runCatching { Files.deleteIfExists(f) }
                            return FileVisitResult.CONTINUE
                        }
                        override fun visitFileFailed(f:Path,exc:IOException?):FileVisitResult {
                            runCatching {
                                if(!Files.isSymbolicLink(f)) {
                                    val file=f.toFile()
                                    file.setReadable(true,true)
                                    file.setWritable(true,true)
                                    if(Files.isDirectory(f,LinkOption.NOFOLLOW_LINKS)) file.setExecutable(true,true)
                                }
                                Files.deleteIfExists(f)
                            }
                            return FileVisitResult.CONTINUE
                        }
                        override fun postVisitDirectory(d:Path,e:IOException?):FileVisitResult {
                            runCatching { d.toFile().setWritable(true,true); Files.deleteIfExists(d) }
                            return FileVisitResult.CONTINUE
                        }
                    })
                }
            } finally {
                activeTempDirs.remove(root.name)
            }
        }
        fun folderUri(context:Context,tree:Uri):Uri =
            if(tree.scheme=="file" || Docs.isDocumentUri(context,tree)) tree
            else Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
    }

    private fun stage(title:String,bytes:Long?=null) {
        phase=title
        size=bytes
        start=SystemClock.elapsedRealtime()
        last=0
        report(title,0,bytes,0)
        engine.onRead={}
        engine.percent={}
    }
    private fun progress(done:Long) {
        engine.check()
        val now=SystemClock.elapsedRealtime()
        if(now-last>=180) { report(phase,done,size,now-start); last=now }
    }
    private fun engineProgress(total:Long?) {
        engine.percent={p-> if(total!=null) progress((total/100)*p) }
    }
    private fun space(file:File,need:Long=0) {
        val available=file.usableSpace
        requireUser(available>ZipCore.RESERVE && need<=available-ZipCore.RESERVE) {
            "Thiếu bộ nhớ trong cho dữ liệu tạm. Hãy giải phóng dung lượng rồi thử lại."
        }
    }
    private fun temp():File {
        while(true) {
            val name="hdzip-"+java.util.UUID.randomUUID().toString()
            val dir=File(cache,name)
            val added=activeTempDirs.add(name)
            try {
                Files.createDirectory(dir.toPath())
                return dir
            } catch(_:FileAlreadyExistsException) {
                if(added) activeTempDirs.remove(name)
                continue
            } catch(t:Throwable) {
                if(added) activeTempDirs.remove(name)
                throw t
            }
        }
    }
    private fun mimeForName(name:String):String = resolveMime(name) {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
    }
    private fun input(uri:Uri)=if(uri.scheme=="file") file(uri).inputStream()
        else resolver.openInputStream(uri) ?: throw UserFacingException("Không đọc được tệp nguồn")
    private fun output(uri:Uri, expected:Long?=null, sync:Boolean=false):OutputStream {
        val fd=if(uri.scheme=="file") ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_WRITE_ONLY)
            else resolver.openFileDescriptor(uri,"w") ?: throw UserFacingException("Không ghi được tệp")
        val out=ParcelFileDescriptor.AutoCloseOutputStream(fd)
        try {
            val isRegular=runCatching { OsConstants.S_ISREG(Os.fstat(out.fd).st_mode) }.getOrDefault(false)
            fun verify(min:Long) {
                if(!isRegular) return
                val stats=runCatching { Os.fstatvfs(out.fd) }.getOrNull() ?: return
                if(stats.f_blocks>0 && stats.f_frsize>0)
                    requireUser(stats.f_bavail.toDouble()*stats.f_frsize >= min.toDouble()+16*1024*1024) {
                        "Thư mục lưu không đủ dung lượng trống"
                    }
            }
            verify(expected ?: 0)
            return object:BufferedOutputStream(out,262144) {
                var since=0L
                override fun write(b:ByteArray,off:Int,len:Int) {
                    since+=len
                    if(since>=SPACE_CHECK_BYTES) { verify(len.toLong()); since=0 }
                    super.write(b,off,len)
                }
                override fun close() {
                    try {
                        flush()
                        if(sync && isRegular) runCatching { out.fd.sync() }
                    } finally {
                        out.close()
                    }
                }
            }
        } catch(e:Throwable) { out.close(); throw e }
    }
    fun info(uri:Uri):InputDoc=if(uri.scheme=="file") {
        val f=file(uri)
        requireUser(f.exists()) { "Tệp không còn tồn tại" }
        InputDoc(uri,ZipCore.safeName(f.name),if(f.isDirectory) null else f.length(),f.isDirectory)
    } else resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),
        null,null,null)?.use { c ->
        if(!c.moveToFirst()) return@use null
        val nameIdx=c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIdx=c.getColumnIndex(OpenableColumns.SIZE)
        val rawName=if(nameIdx>=0 && !c.isNull(nameIdx)) c.getString(nameIdx) else null
        val fallbackName=uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
        val displayName=rawName?.takeIf { it.isNotBlank() }
            ?: fallbackName?.takeIf { it.isNotBlank() }
            ?: throw UserFacingException("Không đọc được tên tệp")
        val length=if(sizeIdx>=0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).takeIf { it>=0 } else null
        InputDoc(uri,ZipCore.safeName(displayName),length)
    } ?: throw UserFacingException("Không đọc được thông tin tệp")
    private fun children(parent:Uri, visit:(String,Uri,Boolean,Long?,Long)->Unit) {
        if(parent.scheme=="file") {
            val files=file(parent).listFiles() ?: throw UserFacingException("Android không cho đọc thư mục này")
            for(f in files) {
                engine.check()
                if(Files.isSymbolicLink(f.toPath())) continue
                val dir=f.isDirectory
                visit(f.name,Uri.fromFile(f),dir,if(dir) null else f.length(),f.lastModified())
            }
            return
        }
        val list=Docs.buildChildDocumentsUriUsingTree(parent,Docs.getDocumentId(parent))
        val d=arrayOf(Docs.Document.COLUMN_DOCUMENT_ID,Docs.Document.COLUMN_DISPLAY_NAME,
            Docs.Document.COLUMN_MIME_TYPE,Docs.Document.COLUMN_SIZE,Docs.Document.COLUMN_LAST_MODIFIED)
        resolver.query(list,d,null,null,null)?.use { c->
            val idIdx=c.getColumnIndex(Docs.Document.COLUMN_DOCUMENT_ID)
            val nameIdx=c.getColumnIndex(Docs.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx=c.getColumnIndex(Docs.Document.COLUMN_MIME_TYPE)
            val sizeIdx=c.getColumnIndex(Docs.Document.COLUMN_SIZE)
            val modIdx=c.getColumnIndex(Docs.Document.COLUMN_LAST_MODIFIED)
            while(c.moveToNext()) {
                engine.check()
                if(idIdx<0 || nameIdx<0 || c.isNull(idIdx) || c.isNull(nameIdx)) continue
                val docId=c.getString(idIdx) ?: continue
                val displayName=c.getString(nameIdx) ?: continue
                val mime=if(mimeIdx>=0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else null
                val length=if(sizeIdx>=0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).takeIf { it>=0 } else null
                val modified=if(modIdx>=0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                visit(displayName,Docs.buildDocumentUriUsingTree(parent,docId),mime==DIR,length,modified)
            }
        } ?: throw UserFacingException("Không thể đọc thư mục đã chọn")
    }
    fun browse(parent:Uri):List<Pair<InputDoc,Long>> {
        val result=ArrayList<Pair<InputDoc,Long>>()
        children(parent) { name,uri,folder,size,time ->
            result.add(InputDoc(uri,name,size,folder) to time)
        }
        return result
    }
    fun mkdir(parent:Uri,label:String):Uri =
        if(parent.scheme=="file") Uri.fromFile(local.createFolder(file(parent),label))
        else {
            val safe=LocalFiles.validateFolderName(label)
            val existing=hashSetOf<String>()
            children(parent) { n,_,_,_,_ -> existing.add(n) }
            LocalFiles.validateFolderName(safe,existing)
            newFile(parent,DIR,safe)
        }

    private fun scan(tree:Uri):List<InputDoc> {
        val docs=ArrayList<InputDoc>()
        val folders=hashSetOf<Uri>()
        fun visit(uri:Uri,path:String) {
            engine.check()
            requireUser(folders.add(uri)) { "Thư mục lặp" }
            docs.add(InputDoc(uri,ZipCore.safePath(path),0L,true))
            val sub=mutableListOf<Pair<Uri,String>>()
            children(uri) { name,child,isDir,length,_ ->
                val p=path+"/"+ZipCore.safeName(name)
                requireUser(docs.size+sub.size<ZipCore.MAX_ITEMS) { "Quá nhiều mục" }
                if(isDir) sub.add(child to p) else docs.add(InputDoc(child,ZipCore.safePath(p),length))
            }
            sub.forEach { visit(it.first,it.second) }
        }
        val root=folderUri(context,tree)
        visit(root,info(root).path)
        return docs
    }
    // Use a real readable shared file only when it is the same file as the SAF grant.
    private fun readable(doc:InputDoc):File?=runCatching {
        if(doc.uri.scheme=="file") return@runCatching file(doc.uri).takeIf { it.isFile && it.canRead() }
        resolver.openFileDescriptor(doc.uri,"r")?.use { p ->
            val path=Os.readlink("/proc/self/fd/${p.fd}")
            if(!path.startsWith("/storage/")) return@use null
            val f=File(path).canonicalFile
            if(!f.path.startsWith("/storage/") || !f.isFile || !f.canRead()) return@use null
            val a=Os.fstat(p.fileDescriptor)
            val b=Os.stat(f.path)
            f.takeIf { a.st_dev==b.st_dev && a.st_ino==b.st_ino }
        }
    }.getOrNull()

    private fun copy(src:InputStream,dst:OutputStream,base:Long=0,temporary:Boolean=false):Long {
        val buf=ByteArray(262144)
        var count=0L
        var sinceSpace=0L
        while(true) {
            engine.check()
            val n=src.read(buf)
            if(n<0) break
            sinceSpace+=n
            if(temporary && sinceSpace>=SPACE_CHECK_BYTES) {
                sinceSpace=0L
                space(cache)
            }
            dst.write(buf,0,n)
            count+=n
            progress(base+count)
        }
        return count
    }
    private fun importDoc(doc:InputDoc,to:File,base:Long=0):Long {
        val count=input(doc.uri).use { src->to.outputStream().use { copy(src,it,base,true) } }
        requireUser(doc.bytes==null || count==doc.bytes) { "Tệp nguồn đã thay đổi hoặc đọc chưa đủ" }
        return count
    }
    private fun newFile(parent:Uri,mime:String,name:String):Uri =
        if(parent.scheme=="file") Uri.fromFile(local.create(file(parent),name,mime==DIR))
        else Docs.createDocument(resolver,parent,mime,ZipCore.safeName(name))
            ?: throw UserFacingException("Không tạo được $name")

    fun conflict(tree:Uri,name:String):Uri? {
        var found:Uri?=null
        children(folderUri(context,tree)) { n,u,d,_,_ ->
            if(hasNameConflict(listOf(n to d), name)) found=u
        }
        return found
    }
    // Commit a replacement only after the independently named new file is complete.
    private fun replace(parent:Uri,old:Uri,saved:Saved,target:String):Saved {
        val fresh=saved.files.single().uri
        if(fresh==old) return saved
        if(parent.scheme=="file") {
            val oldFile=file(old)
            if(!Files.exists(oldFile.toPath(),LinkOption.NOFOLLOW_LINKS) ||
                !oldFile.name.equals(target,ignoreCase=true)) return saved
        } else {
            val oldMatches=runCatching { info(old).path.equals(target,ignoreCase=true) }.getOrDefault(false)
            if(!oldMatches) return saved
        }
        fun renamed(uri:Uri):Saved {
            val result=runCatching { info(uri) }.getOrElse { saved.files.single().copy(uri=uri,path=target) }
            return Saved(result.path,parent,listOf(result))
        }
        if(parent.scheme=="file") {
            try {
                moveAtomic(file(fresh).toPath(),file(old).toPath(),replace=true)
            } catch(t:Throwable) {
                runCatching { local.delete(file(fresh),false) }
                throw t
            }
            return renamed(old)
        }
        val save="HDZip-backup-"+java.util.UUID.randomUUID().toString()
        val backup=runCatching { Docs.renameDocument(resolver,old,save) }.getOrNull()
            ?: return saved.copy(label=saved.label+" (nơi lưu không cho thay thế)")
        val new=runCatching { Docs.renameDocument(resolver,fresh,target) }.getOrNull()
        if(new==null) {
            val restored=runCatching { Docs.renameDocument(resolver,backup,target) }.getOrNull()
            return saved.copy(label=saved.label+if(restored!=null) " (đã giữ bản gốc)" else " · Bản gốc ở $save")
        }
        val result=renamed(new)
        if(backup==new || !runCatching { Docs.deleteDocument(resolver,backup) }.getOrDefault(false))
            return result.copy(label=result.label+" · Còn bản sao $save")
        return result
    }
    private fun unique(parent:Uri,base:String,suffix:String):String {
        val names=hashSetOf<String>()
        children(parent) { n,_,_,_,_->names.add(n.lowercase(Locale.ROOT)) }
        return uniqueName(names,base,suffix)
    }
    private fun publish(parent:Uri,mime:String,name:String,members:List<InputDoc> = emptyList(),write:(Uri)->Unit):Saved {
        engine.check()
        if(parent.scheme=="file" && mime!=DIR) {
            val parentDir=file(parent)
            val safeTarget=ZipCore.safeName(name)
            val finalFile=local.checked(File(parentDir,safeTarget))
            requireUser(!Files.exists(finalFile.toPath(),LinkOption.NOFOLLOW_LINKS)) { "Đã có $name. Hãy chọn tên khác." }
            var partName=".hdzip-${java.util.UUID.randomUUID()}.part"
            while(Files.exists(File(parentDir,partName).toPath(),LinkOption.NOFOLLOW_LINKS)) {
                partName=".hdzip-${java.util.UUID.randomUUID()}.part"
            }
            val partFile=local.create(parentDir,partName,false)
            try {
                write(Uri.fromFile(partFile))
                engine.check()
                local.checked(finalFile)
                requireUser(!Files.exists(finalFile.toPath(),LinkOption.NOFOLLOW_LINKS)) { "Đã có $name. Hãy chọn tên khác." }
                moveAtomic(partFile.toPath(),finalFile.toPath(),replace=false)
                val finalUri=Uri.fromFile(finalFile)
                val output=runCatching { info(finalUri) }.getOrElse { InputDoc(finalUri,safeTarget,null) }
                return Saved(output.path,parent,listOf(output))
            } catch(t:Throwable) {
                if(!runCatching { local.delete(partFile,false); true }.getOrDefault(false))
                    throw UserFacingException("Không thể dọn kết quả dở dang. Hãy kiểm tra $partName.",t)
                throw t
            }
        }
        val doc=newFile(parent,mime,name)
        try {
            write(doc)
            engine.check()
            val output=runCatching { info(doc) }.getOrElse { InputDoc(doc,name,null) }
            return if(mime==DIR) Saved(output.path,doc,members)
                else Saved(output.path,parent,listOf(output))
        } catch(t:Throwable) {
            if(!runCatching { if(doc.scheme=="file") { local.delete(file(doc),false);true } else Docs.deleteDocument(resolver,doc) }.getOrDefault(false))
                throw UserFacingException("Không thể dọn kết quả dở dang. Hãy kiểm tra $name.",t)
            throw t
        }
    }
    fun pack(sources:List<InputDoc>,tree:Uri,base:String,opt:Options,pass:CharArray,overwrite:Uri?=null):Saved {
        stage("Kiểm tra nguồn")
        val docs=ArrayList<InputDoc>()
        for(source in sources) {
            engine.check()
            ZipCore.safeName(source.path)
            if(source.folder) docs.addAll(scan(source.uri)) else docs.add(info(source.uri))
            requireUser(docs.size<=ZipCore.MAX_ITEMS) { "Quá nhiều mục" }
        }
        requireUser(docs.isNotEmpty() && docs.size<=ZipCore.MAX_ITEMS) { "Chọn từ 1 đến 100.000 mục" }
        requireUser(docs.map { it.path.lowercase() }.toSet().size==docs.size) { "Có hai mục trùng tên" }
        if(overwrite!=null) {
            val targetFile=if(overwrite.scheme=="file") file(overwrite) else readable(InputDoc(overwrite,"",null))
            val targetDocId=if(overwrite.scheme!="file") runCatching { Docs.getDocumentId(overwrite) }.getOrNull() else null
            requireUser(docs.none { doc ->
                engine.check()
                val srcFile=readable(doc)
                val srcDocId=if(doc.uri.scheme!="file") runCatching { Docs.getDocumentId(doc.uri) }.getOrNull() else null
                isSameOverwriteTarget(
                    srcUri=doc.uri.toString(),
                    srcFile=srcFile,
                    srcAuthority=doc.uri.authority,
                    srcDocId=srcDocId,
                    targetUri=overwrite.toString(),
                    targetFile=targetFile,
                    targetAuthority=overwrite.authority,
                    targetDocId=targetDocId
                )
            }) { "Hãy chọn tên khác để giữ nguyên tệp nguồn" }
        }
        val single=docs.singleOrNull()?.takeUnless { it.folder }
        requireUser(!opt.raw || single!=null) { "Chọn TAR.GZ, TAR.BZ2 hoặc TAR.XZ cho nhiều tệp và thư mục" }
        val direct=single!=null && pass.isEmpty() && opt.format!="tar" && !opt.compound
        val total=if(docs.any { it.bytes==null }) null else docs.fold(0L) { s,d -> Math.addExact(s,d.bytes!!) }
        val parent=folderUri(context,tree)
        val existingNames=hashSetOf<String>()
        children(parent) { n,_,_,_,_ -> existingNames.add(n.lowercase(Locale.ROOT)) }
        val name=uniqueName(existingNames,ZipCore.safeName(base),".${opt.format}")
        val dir=temp()
        try {
            val incoming=File(dir,"src").apply { check(mkdir()) }
            val result=File(dir,"output").apply { check(mkdir()) }.resolve(name)
            val scratch=(if(direct) 0 else 1)+(if(opt.compound) 1 else 0)+(if(opt.writableStream) 0 else 1)
            if(scratch>0) space(cache,Math.multiplyExact(total ?: 0L,scratch.toLong()))
            if(!direct) {
                stage("Chuẩn bị tệp",total)
                var done=0L
                for(doc in docs) {
                    engine.check()
                    val f=File(incoming,doc.path)
                    if(doc.folder) check(f.mkdirs() || f.isDirectory)
                    else done+=importDoc(doc,f,done)
                }
            }
            engine.watch={ if(scratch>0) space(cache) }
            fun encode(os:OutputStream?) {
                stage("Nén ${opt.format.uppercase()}",total)
                if(direct) {
                    var read=0L
                    engine.onRead={ read=it; progress(it) }
                    input(single!!.uri).use { src -> engine.create(incoming,result,opt,pass,single.path to src,os) }
                    requireUser(total==null || read==total) { "Đọc tệp nguồn chưa đầy đủ" }
                } else {
                    if(!opt.compound) engineProgress(total)
                    engine.create(incoming,result,opt,pass,dest=os)
                }
            }
            if(!opt.writableStream) encode(null)
            val type=when(opt.format) {
                "zip" -> "application/zip"
                "7z" -> "application/x-7z-compressed"
                "tar" -> "application/x-tar"
                else -> "application/octet-stream"
            }
            val actual=publish(parent,type,name) { dest ->
                output(dest,if(opt.writableStream) null else result.length(),sync=true).use { os ->
                    if(opt.writableStream) encode(os)
                    else {
                        stage("Lưu tệp nén",result.length())
                        result.inputStream().use { copy(it,os) }
                    }
                }
            }
            return if(overwrite==null) actual else replace(parent,overwrite,actual,base+"."+opt.format)
        } finally { remove(dir) }
    }

    fun open(uri:Uri,pass:CharArray,confirmTar:Boolean=false):Opened {
        val doc=info(uri)
        val original=if(uri.scheme=="file") SourceStamp.capture(file(uri)) else null
        val dir=temp()
        try {
            var archive=readable(doc) ?: File(dir,"source").apply {
                check(mkdir())
            }.resolve(doc.path).also {
                space(cache,doc.bytes ?: 0)
                stage("Đọc tệp nén",doc.bytes)
                importDoc(doc,it)
            }
            var archiveStamp=original ?: if(archive.parentFile?.parentFile!=dir) SourceStamp.capture(archive) else null
            stage("Đọc danh sách")
            var entries=engine.list(archive,pass,dir)
            if(isCompressedTarName(doc.path)) {
                requireUser(entries.size==1 && !entries[0].folder) {
                    "Tệp TAR nén không hợp lệ hoặc có nhiều hơn một luồng dữ liệu"
                }
                val inner=entries[0]
                val archiveBytes=archive.length().coerceAtLeast(0L)
                val safeFree=(cache.usableSpace-ZipCore.RESERVE).coerceAtLeast(0L)
                if(inner.size!=null && inner.size>safeFree) {
                    throw UserFacingException("Thiếu bộ nhớ trong để mở lớp TAR. Hãy giải phóng dung lượng rồi thử lại.")
                }
                if(needsTarConfirm(inner.size, archiveBytes, confirmTar)) {
                    throw TarConfirmRequiredException(
                        "Lớp TAR có tỷ lệ nén rất cao (~${inner.size!!/archiveBytes}x). Chỉ tiếp tục mở nếu bạn tin cậy nguồn tệp."
                    )
                }
                val tar=File(dir,"inside.tar")
                space(cache)
                stage("Mở lớp TAR")
                engine.watch={ space(cache) }
                engine.onRead={ progress(it) }
                tar.outputStream().use { out ->
                    engine.read(
                        archive,
                        inner.copy(size=null,stream=true),
                        out,
                        pass,
                        dir,
                        maxBytes=safeFree,
                        onChunk={ written ->
                            space(cache)
                            if(needsTarConfirm(written, archiveBytes, confirmTar)) {
                                throw TarConfirmRequiredException(
                                    "Lớp TAR giải nén vượt 64 MB với tỷ lệ nén bất thường (>100x). Chỉ tiếp tục nếu bạn tin cậy nguồn tệp."
                                )
                            }
                        }
                    )
                }
                if(archive.parentFile?.parentFile==dir) archive.delete()
                archive=tar
                archiveStamp=null
                entries=engine.list(tar,pass,dir)
            }
            return Opened(dir,archive,entries,original,archiveStamp,archive.length().coerceAtLeast(0L))
        } catch(t:Throwable) { remove(dir); throw t }
    }

    // Publish a single document without requesting access to the Downloads tree.
    @android.annotation.TargetApi(29)
    private fun download(name:String,mime:String,write:(Uri)->Unit):Saved {
        val values=android.content.ContentValues().apply {
            put("_display_name",name)
            put("mime_type",mime)
            put("relative_path",android.os.Environment.DIRECTORY_DOWNLOADS+"/")
            put("is_pending",1)
        }
        val uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)
            ?: throw UserFacingException("Không lưu được vào Tải xuống. Hãy chọn nơi lưu khác.")
        try {
            write(uri)
            engine.check()
            values.clear()
            values.put("is_pending",0)
            checkUser(resolver.update(uri,values,null,null)==1) { "Không thể hoàn tất tệp trong Tải xuống" }
        } catch(t:Throwable) {
            val cleaned=runCatching { resolver.delete(uri,null,null)>0 }.getOrDefault(false)
            if(!cleaned) {
                throw UserFacingException("Không thể dọn tệp tạm trong Tải xuống. Hãy kiểm tra lại thư mục Tải xuống.",t)
            }
            throw t
        }
        val item=runCatching { info(uri) }.getOrElse { InputDoc(uri,name,null) }
        return Saved("Tải xuống/"+item.path,null,listOf(item))
    }

    fun extract(view:Opened,entries:List<Member>,tree:Uri?,plan:ExtractionPlan,pass:CharArray):Saved {
        if(view.archiveStamp!=null) {
            requireUser(view.archiveStamp.matches(local)) { "Tệp nén gốc đã thay đổi. Hãy mở lại tệp." }
        }
        val parent=tree?.let { folderUri(context,it) }
        if(plan.direct) {
            val entry=entries.single()
            val dot=plan.name.lastIndexOf('.')
            val ext=if(dot>0) plan.name.substring(dot) else ""
            val mime=mimeForName(plan.name)
            stage("Giải nén trực tiếp",entry.size)
            engine.watch={}
            engine.onRead={ progress(it) }
            val write:(Uri)->Unit={ uri ->
                output(uri,entry.size,sync=true).use { engine.read(view.archive,entry,it,pass,view.root) }
            }
            if(parent==null && android.os.Build.VERSION.SDK_INT>=29)
                return download(plan.name,mime,write)
            requireNotNull(parent)
            return publish(parent,mime,unique(parent,plan.name.removeSuffix(ext),ext),write=write)
        }
        requireNotNull(parent)
        val name=unique(parent,plan.name,"")
        val files=entries.filterNot { it.folder }
        val total=ZipCore.total(entries)
        val work=temp()
        try {
            // Avoid repeated decoding of the same solid block for large selections with known size.
            val batch=files.size>8 && total!=null && total<cache.usableSpace-ZipCore.RESERVE
            val unpacked=File(work,"out")
            if(batch) {
                val safeFree=(cache.usableSpace-ZipCore.RESERVE).coerceAtLeast(0L)
                space(cache,total!!)
                engine.watch={ space(cache) }
                stage("Giải nén",total)
                engineProgress(total)
                engine.unpack(view.archive,unpacked,pass,entries,maxTotalBytes=minOf(total,safeFree))
            }
            stage(if(batch) "Lưu kết quả" else "Giải nén trực tiếp",total)
            engine.percent={}
            val outputs=ArrayList<InputDoc>(files.size)
            return publish(parent,DIR,name,outputs) { root ->
                val dirs=hashMapOf("" to root)
                var done=0L
                for(entry in entries) {
                    engine.check()
                    val relative=plan.relative(entry)
                    if(relative.isEmpty() && entry.folder) continue
                    val parts=relative.split('/')
                    var at=root
                    val dirParts=if(entry.folder) parts else parts.dropLast(1)
                    val walked=ArrayList<String>(dirParts.size)
                    for(part in dirParts) {
                        walked.add(part)
                        val key=normalizeExtractDirKey(walked)
                        at=dirs.getOrPut(key) { newFile(at,DIR,part) }
                    }
                    if(entry.folder) continue
                    val fileName=parts.last()
                    val uri=newFile(at,mimeForName(fileName),fileName)
                    val before=done
                    output(uri,entry.size,sync=true).use { os ->
                        if(batch) {
                            val f=File(unpacked,entry.path)
                            requireUser(f.isFile && (entry.size==null || f.length()==entry.size)) { "Tệp giải nén không khớp" }
                            done+=f.inputStream().use { copy(it,os,done) }
                            f.delete()
                        } else {
                            var current=0L
                            engine.onRead={ current=it; progress(done+it) }
                            engine.read(view.archive,entry,os,pass,work)
                            done+=current
                        }
                    }
                    outputs.add(InputDoc(uri,relative,entry.size ?: (done-before)))
                }
            }
        } finally { remove(work) }
    }
}
