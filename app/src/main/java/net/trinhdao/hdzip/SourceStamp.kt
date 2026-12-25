package net.trinhdao.hdzip

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

// Never infer an original file path from a name supplied by another app.
@ConsistentCopyVisibility
data class SourceStamp private constructor(
    val file:File,
    private val key:String,
    private val length:Long,
    private val modified:Long,
    private val ctime:Long?,
    private val sampleHash:String
) {
    companion object {
        private const val SAMPLE_WINDOW=64*1024

        private fun readCtime(file:File):Long? = runCatching {
            (Files.getAttribute(file.toPath(), "unix:ctime", LinkOption.NOFOLLOW_LINKS) as? FileTime)?.toMillis()
        }.getOrNull()

        private fun hashSample(file:File, size:Long):String {
            val md=MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { raf ->
                if(size<=SAMPLE_WINDOW*2L) {
                    val buf=ByteArray(16*1024)
                    var left=size
                    while(left>0) {
                        val read=raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if(read<0) break
                        md.update(buf, 0, read)
                        left-=read
                    }
                    check(left==0L) { "Tệp nguồn thay đổi khi đọc" }
                } else {
                    val buf=ByteArray(SAMPLE_WINDOW)
                    raf.readFully(buf)
                    md.update(buf)
                    raf.seek(size-SAMPLE_WINDOW)
                    raf.readFully(buf)
                    md.update(buf)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun capture(file:File):SourceStamp? = runCatching {
            val p=file.toPath()
            val a=Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if(!a.isRegularFile || file.canonicalFile!=file.absoluteFile) return null
            val key=a.fileKey()?.toString() ?: return null
            val size=a.size()
            val mtime=a.lastModifiedTime().toMillis()
            val ctime=readCtime(file)
            val hash=hashSample(file, size)
            val b=Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if(!b.isRegularFile || b.fileKey()?.toString()!=key || b.size()!=size ||
                b.lastModifiedTime().toMillis()!=mtime || readCtime(file)!=ctime) return null
            SourceStamp(file, key, size, mtime, ctime, hash)
        }.getOrNull()
    }

    fun matches(local:LocalFiles):Boolean =
        runCatching { local.checked(file)==file && capture(file)==this }.getOrDefault(false)

    fun removeOriginal(local:LocalFiles) {
        requireUser(matches(local)) { "Tệp gốc đã thay đổi. HDZip giữ lại tệp." }
        // Never recursively delete a path that may have changed since extraction.
        Files.delete(file.toPath())
    }
}
