package net.trinhdao.hdzip

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

// Never infer an original file path from a name supplied by another app.
data class SourceStamp private constructor(
    val file:File, private val key:String, private val length:Long, private val modified:Long
) {
    companion object {
        fun capture(file:File):SourceStamp? = runCatching {
            val a=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            if(!a.isRegularFile || file.canonicalFile!=file.absoluteFile) return null
            SourceStamp(file,a.fileKey()?.toString() ?: return null,a.size(),a.lastModifiedTime().toMillis())
        }.getOrNull()
    }

    fun removeOriginal(local:LocalFiles) {
        require(local.checked(file)==file && capture(file)==this) { "Tệp gốc đã thay đổi. HDZip giữ lại tệp." }
        // Never recursively delete a path that may have changed since extraction.
        Files.delete(file.toPath())
    }
}
