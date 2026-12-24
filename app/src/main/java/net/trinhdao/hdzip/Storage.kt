package net.trinhdao.hdzip

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import java.io.*
import java.util.UUID
import java.util.concurrent.CancellationException

class Storage(private val resolver: ContentResolver) {
    fun name(uri: Uri): String {
        val column = OpenableColumns.DISPLAY_NAME
        return resolver.query(uri,arrayOf(column),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Tệp"
    }

    private fun input(uri: Uri) = (resolver.openInputStream(uri) ?: error("Không đọc được tệp")).buffered(131072)
    private fun output(uri: Uri) = (resolver.openOutputStream(uri,"w") ?: error("Không ghi được tệp")).buffered(131072)

    fun run(files: List<Uri>, tree: Uri, pack: Boolean, password: CharArray,
            stopped: () -> Boolean, report: (Long) -> Unit): String {
        val parent = Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        val dir = Docs.Document.MIME_TYPE_DIR
        val id = UUID.randomUUID().toString().take(8)
        var total = 0L
        var last = -1L
        val update: (Int)->Unit = { amount ->
            if (stopped()) throw CancellationException()
            total += amount
            require(total <= 16L * 1024 * 1024 * 1024) { "Vượt giới hạn 16 GiB của bản thử nghiệm" }
            if (total / 1048576 != last) {
                last = total / 1048576
                report(total)
            }
        }
        fun create(at: Uri, mime: String, label: String): Uri =
            Docs.createDocument(resolver,at,mime,label) ?: error("Không tạo được $label")

        val root = if (pack) create(parent,"application/zip","HDZip-$id.zip")
                   else create(parent,dir,"HDZip-$id")
        try {
            if (pack) {
                val sources = files.map { uri -> name(uri) to { input(uri) } }
                output(root).use { ZipCore.pack(it,password,sources,update) }
            } else {
                val folders = mutableMapOf<String,Uri>()
                input(files.single()).use { stream ->
                    ZipCore.unpack(stream,password,update) { path,folder ->
                        var at = root
                        var key = ""
                        for (segment in if (folder) path else path.dropLast(1)) {
                            key += "/$segment"
                            at = folders.getOrPut(key) { create(at,dir,segment) }
                        }
                        if (folder) null else output(create(at,"application/octet-stream",path.last()))
                    }
                }
            }
            update(0)
        } catch (e: Exception) {
            if (!runCatching { Docs.deleteDocument(resolver,root) }.getOrDefault(false))
                throw IOException("Không hoàn tất. Kiểm tra dữ liệu dở dang HDZip-$id tại nơi lưu.",e)
            throw e
        }
        return runCatching { name(root) }.getOrDefault("HDZip-$id")
    }
}
