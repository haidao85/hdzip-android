package net.trinhdao.hdzip

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Only objects reached through the primary shared volume may be edited. */
class LocalFiles(root: File, private val checkRunning: () -> Unit = {}) {
    val root = root.canonicalFile

    fun checked(file: File, allowRoot: Boolean = false): File {
        val path = file.absoluteFile.toPath()
        require(path.startsWith(root.toPath()) && path.normalize() == path &&
            (allowRoot || file != root) && file.canonicalFile == file.absoluteFile &&
            !Files.isSymbolicLink(path)) { "Đường dẫn hoặc liên kết không được phép" }
        return file
    }

    private fun vacant(parent: File, name: String): File {
        require(checked(parent, true).isDirectory) { "Thư mục không còn tồn tại" }
        val dest = checked(File(parent, ZipCore.safeName(name)))
        require(!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Đã có $name. Hãy chọn tên khác." }
        return dest
    }

    fun create(parent: File, name: String, folder: Boolean): File {
        val dest = vacant(parent, name)
        if (folder) Files.createDirectory(dest.toPath()) else Files.createFile(dest.toPath())
        return dest
    }

    fun rename(source: File, name: String): File {
        val dest = vacant(checked(source).parentFile!!, name)
        Files.move(source.toPath(), dest.toPath())
        return dest
    }

    private fun children(dir: File) = dir.listFiles() ?: throw IOException("Không đọc được ${dir.name}")

    fun delete(file: File, cancellable: Boolean = true) {
        if (cancellable) checkRunning()
        if (checked(file).isDirectory) children(file).forEach { delete(it, cancellable) }
        Files.delete(file.toPath())
    }

    fun transfer(sources: List<File>, parent: File, move: Boolean, progress: (Long) -> Unit) {
        require(sources.isNotEmpty() && sources.map { it.name.lowercase() }.distinct().size == sources.size)
        val targets = sources.map { source ->
            require(checked(source).exists()) { "Không còn ${source.name}" }
            val dest = vacant(parent, source.name)
            require(!dest.toPath().startsWith(source.toPath())) { "Không thể dán vào thư mục con của chính nó" }
            dest
        }
        var bytes = 0L
        val buffer = ByteArray(256 * 1024)
        val created = mutableListOf<File>()
        fun copy(src: File, dest: File) {
            checkRunning()
            checked(src)
            checked(dest)
            if (src.isDirectory) {
                Files.createDirectory(dest.toPath())
                created.add(dest)
                children(src).forEach { copy(it, File(dest, it.name)) }
            } else {
                require(src.isFile) { "Không thể sao chép ${src.name}" }
                val start = bytes
                val length = src.length()
                Files.newInputStream(src.toPath()).use { input ->
                    Files.newOutputStream(dest.toPath(), StandardOpenOption.CREATE_NEW).use { out ->
                        created.add(dest)
                        while (true) {
                            checkRunning()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            bytes += n
                            progress(bytes)
                        }
                    }
                }
                check(bytes - start == length && dest.length() == length) { "Bản sao chưa đầy đủ" }
            }
        }
        val moved = mutableListOf<Pair<File,File>>()
        try {
            sources.zip(targets).forEach { (src, dest) ->
                checkRunning()
                if (move) {
                    Files.move(src.toPath(), dest.toPath())
                    moved.add(src to dest)
                } else copy(src, dest)
            }
        } catch (failure: Exception) {
            created.asReversed().forEach { runCatching { Files.deleteIfExists(checked(it).toPath()) } }
            moved.asReversed().forEach { (src, dest) ->
                runCatching { Files.move(checked(dest).toPath(), checked(src).toPath()) }
            }
            throw failure
        }
    }
}
