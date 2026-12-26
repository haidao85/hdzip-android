package net.trinhdao.hdzip

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Only objects reached through the primary shared volume may be edited. */
class LocalFiles(root: File, private val checkRunning: () -> Unit = {}) {
    companion object {
        internal const val ANDROID_FORBIDDEN_NAME_CHARS = "\"*/:<>?\\|"

        internal fun validateFolderName(raw: String, existingNames: Iterable<String> = emptyList()): String {
            val name = raw.trim()
            if (name.isEmpty()) throw UserInputException("Hãy nhập tên thư mục")
            ZipCore.safeName(name)
            requireUser(name.none { it in ANDROID_FORBIDDEN_NAME_CHARS }) {
                "Tên không được chứa ký tự \\ / : * ? \" < > |"
            }
            requireUser(!name.endsWith('.')) {
                "Tên thư mục không được kết thúc bằng dấu chấm"
            }
            requireUser(existingNames.none { it.equals(name, ignoreCase = true) }) {
                "Đã có $name. Hãy chọn tên khác."
            }
            return name
        }
    }

    val root = root.canonicalFile

    fun checked(file: File, allowRoot: Boolean = false): File {
        val path = file.absoluteFile.toPath()
        requireUser(path.startsWith(root.toPath()) && path.normalize() == path &&
            (allowRoot || file != root) && file.canonicalFile == file.absoluteFile &&
            !Files.isSymbolicLink(path)) { "Đường dẫn hoặc liên kết không được phép" }
        return file
    }

    private fun vacant(parent: File, name: String): File {
        requireUser(checked(parent, true).isDirectory) { "Thư mục không còn tồn tại" }
        val dest = checked(File(parent, ZipCore.safeName(name)))
        requireUser(!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Đã có $name. Hãy chọn tên khác." }
        return dest
    }

    fun create(parent: File, name: String, folder: Boolean): File {
        val dest = vacant(parent, name)
        if (folder) Files.createDirectory(dest.toPath()) else Files.createFile(dest.toPath())
        return dest
    }

    fun createFolder(parent: File, rawName: String): File {
        val dir = checked(parent, true)
        requireUser(dir.isDirectory) { "Thư mục không còn tồn tại" }
        val existing = dir.list()?.asList().orEmpty()
        val safe = validateFolderName(rawName, existing)
        val dest = checked(File(dir, safe))
        requireUser(!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Đã có $safe. Hãy chọn tên khác." }
        Files.createDirectory(dest.toPath())
        return dest
    }

    fun rename(source: File, name: String): File {
        val src = checked(source)
        val safe = ZipCore.safeName(name)
        val parent = src.parentFile!!
        requireUser(checked(parent, true).isDirectory) { "Thư mục không còn tồn tại" }
        if (src.name == safe) return src
        if (src.name.equals(safe, ignoreCase = true)) {
            val dest = checked(File(parent, safe))
            val destExists = Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)
            if (destExists && !Files.isSameFile(src.toPath(), dest.toPath())) {
                throw UserInputException("Đã có $name. Hãy chọn tên khác.")
            }
            var temp = File(parent, ".hdzip-ren-${UUID.randomUUID()}")
            while (Files.exists(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                temp = File(parent, ".hdzip-ren-${UUID.randomUUID()}")
            }
            checked(temp)
            Files.move(src.toPath(), temp.toPath())
            try {
                Files.move(temp.toPath(), dest.toPath())
            } catch (failure: Throwable) {
                val restored = runCatching { Files.move(temp.toPath(), src.toPath()) }.isSuccess
                if (!restored) {
                    throw UserFacingException(
                        "Đổi tên thất bại và không thể khôi phục tên gốc. Hãy kiểm tra tệp tạm ${temp.name}.",
                        failure
                    )
                }
                throw failure
            }
            return dest
        }
        val dest = vacant(parent, safe)
        Files.move(src.toPath(), dest.toPath())
        return dest
    }

    private fun children(dir: File) = dir.listFiles() ?: throw UserFacingException("Không đọc được ${dir.name}")

    private fun verifyDeletable(file: File, cancellable: Boolean) {
        if (cancellable) checkRunning()
        if (checked(file).isDirectory) children(file).forEach { verifyDeletable(it, cancellable) }
    }

    private fun deleteVerified(file: File, cancellable: Boolean) {
        if (cancellable) checkRunning()
        if (checked(file).isDirectory) children(file).forEach { deleteVerified(it, cancellable) }
        Files.delete(file.toPath())
    }

    fun delete(file: File, cancellable: Boolean = true) {
        verifyDeletable(file, cancellable)
        deleteVerified(file, cancellable)
    }

    fun deleteAll(files: List<File>, cancellable: Boolean = true) {
        files.forEach { verifyDeletable(it, cancellable) }
        files.forEach { deleteVerified(it, cancellable) }
    }

    fun transfer(sources: List<File>, parent: File, move: Boolean, progress: (Long) -> Unit) {
        requireUser(sources.isNotEmpty() && sources.map { it.name.lowercase() }.distinct().size == sources.size) {
            "Danh sách nguồn không hợp lệ hoặc trùng tên"
        }
        val targets = sources.map { source ->
            requireUser(checked(source).exists()) { "Không còn ${source.name}" }
            val dest = vacant(parent, source.name)
            requireUser(!dest.toPath().startsWith(source.toPath())) { "Không thể dán vào thư mục con của chính nó" }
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
                requireUser(src.isFile) { "Không thể sao chép ${src.name}" }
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
                checkUser(bytes - start == length && dest.length() == length) { "Bản sao chưa đầy đủ" }
            }
        }
        val moved = mutableListOf<Pair<File,File>>()
        val copiedForMove = mutableListOf<File>()
        try {
            sources.zip(targets).forEach { (src, dest) ->
                checkRunning()
                if (move) {
                    try {
                        Files.move(src.toPath(), dest.toPath())
                        moved.add(src to dest)
                    } catch (e: IOException) {
                        if (e is FileAlreadyExistsException || Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) throw e
                        copy(src, dest)
                        copiedForMove.add(src)
                    }
                } else copy(src, dest)
            }
        } catch (failure: Throwable) {
            var rollbackFailed = false
            created.asReversed().forEach {
                if (runCatching { Files.deleteIfExists(checked(it).toPath()) }.isFailure) rollbackFailed = true
            }
            moved.asReversed().forEach { (src, dest) ->
                if (runCatching { Files.move(checked(dest).toPath(), checked(src).toPath()) }.isFailure) rollbackFailed = true
            }
            if (rollbackFailed) {
                throw UserFacingException(
                    "Thao tác bị gián đoạn và không thể hoàn tác đầy đủ. Hãy kiểm tra lại thư mục nguồn và đích.",
                    failure
                )
            }
            throw failure
        }
        copiedForMove.forEach { delete(it, cancellable = false) }
    }
}
