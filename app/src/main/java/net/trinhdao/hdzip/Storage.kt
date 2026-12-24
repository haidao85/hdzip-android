package net.trinhdao.hdzip

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import java.io.*
import java.util.UUID

class Storage(private val resolver: ContentResolver) {
    fun name(uri: Uri): String {
        val column = OpenableColumns.DISPLAY_NAME
        return resolver.query(uri,arrayOf(column),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Tệp"
    }

    private fun input(uri: Uri) = (resolver.openInputStream(uri) ?: error("Không đọc được tệp")).buffered(131072)
    private fun output(uri: Uri) = (resolver.openOutputStream(uri,"w") ?: error("Không ghi được tệp")).buffered(131072)

    fun run(files: List<Uri>, tree: Uri, format: String?, password: CharArray,
            binary: File, cache: File, stopped: () -> Boolean, report: (String) -> Unit): String {
        val parent = Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        val engine = ZipCore(binary,stopped)
        val work = java.nio.file.Files.createTempDirectory(cache.toPath(),"hdzip-").toFile()
        var done = 0L
        var last = -1L
        fun copy(source: InputStream, dest: OutputStream, importing: Boolean) {
            val buf=ByteArray(131072)
            while (true) {
                engine.check()
                val n=source.read(buf)
                if (n<0) return
                done+=n
                if (importing) require(done <= ZipCore.MAX_BYTES) { "Nguồn vượt 16 GiB" }
                if (last!=done/1048576) {
                    last=done/1048576
                    if (importing) require(work.usableSpace > ZipCore.RESERVE) { "Thiếu bộ nhớ trong" }
                    report((if (importing) "Đang đọc" else "Đang lưu") + " · $last MiB")
                }
                dest.write(buf,0,n)
            }
        }
        fun create(at: Uri, mime: String, label: String): Uri =
            Docs.createDocument(resolver,at,mime,label) ?: error("Không tạo được $label")
        fun export(file: File, uri: Uri) {
            engine.check()
            if (file.isDirectory) {
                for (f in file.listFiles() ?: error("Không đọc được dữ liệu đã giải nén")) {
                    engine.check()
                    val type=if(f.isDirectory) Docs.Document.MIME_TYPE_DIR else "application/octet-stream"
                    export(f,create(uri,type,f.name))
                }
            } else file.inputStream().use { src -> output(uri).use { copy(src,it,false) } }
        }
        try {
            require(files.size in 1..10000) { "Chọn từ 1 đến 10.000 tệp" }
            val dir=File(work,"input")
            check(dir.mkdir())
            val seen=mutableSetOf<String>()
            for (uri in files) {
                val label=if (format==null) "archive" else ZipCore.safeName(name(uri))
                require(seen.add(label.lowercase())) { "Trùng tên tệp nguồn" }
                input(uri).use { src -> File(dir,label).outputStream().use { copy(src,it,true) } }
            }
            val id="HDZip-"+UUID.randomUUID().toString().take(8)
            val result=File(work,if(format==null) id else "$id.$format")
            report(if(format==null) "7-Zip đang giải nén…" else "Đang nén ${format.uppercase()}…")
            if(format==null) engine.unpack(File(dir,"archive"),result,password)
            else engine.pack(dir,result,format,password)
            engine.check()
            done=0L
            last=-1L
            val mime=when(format) {
                "zip" -> "application/zip"
                "7z" -> "application/x-7z-compressed"
                else -> Docs.Document.MIME_TYPE_DIR
            }
            val root=create(parent,mime,result.name)
            try {
                export(result,root)
            } catch (e:Exception) {
                if(!runCatching { Docs.deleteDocument(resolver,root) }.getOrDefault(false))
                    throw IOException("Kiểm tra kết quả dở dang $id tại nơi lưu.",e)
                throw e
            }
            return runCatching { name(root) }.getOrDefault(result.name)
        } finally {
            java.nio.file.Files.walkFileTree(work.toPath(),object:java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file:java.nio.file.Path,attrs:java.nio.file.attribute.BasicFileAttributes):java.nio.file.FileVisitResult {
                    file.toFile().delete()
                    return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir:java.nio.file.Path,ex:IOException?):java.nio.file.FileVisitResult {
                    dir.toFile().delete()
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            })
        }
    }
}
