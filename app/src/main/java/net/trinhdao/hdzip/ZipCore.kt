package net.trinhdao.hdzip

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

// The official 7zz executable runs in the app sandbox, without a shell.
class ZipCore(private val binary: File, private val stopped: () -> Boolean) {
    companion object {
        const val MAX_BYTES = 16L * 1024 * 1024 * 1024
        const val RESERVE = 128L * 1024 * 1024
        fun safeName(name: String): String {
            require(name.isNotBlank() && name != "." && name != ".." &&
                name.toByteArray().size <= 255 && name.none { it in "/\\:" || it.isISOControl() }) {
                "Tên tệp không hợp lệ"
            }
            return name
        }
    }

    fun check() {
        if (stopped()) throw CancellationException()
    }

    // Walk without following links, including when removing failed extractions.
    fun inspect(root: File) {
        var total = 0L
        var count = 0
        val paths = hashSetOf<String>()
        fun visit(dir: File, depth: Int) {
            check()
            require(depth <= 48) { "Quá nhiều cấp thư mục" }
            val children = dir.listFiles() ?: throw IOException("Không đọc được thư mục tạm")
            for (f in children) {
                safeName(f.name)
                require(++count <= 10000 && paths.add(f.path.lowercase())) { "Quá nhiều mục hoặc trùng tên" }
                require(!Files.isSymbolicLink(f.toPath())) { "Không hỗ trợ liên kết" }
                if (f.isDirectory) visit(f,depth+1)
                else {
                    require(f.isFile && f.length() <= MAX_BYTES - total) { "Dữ liệu vượt 16 GiB hoặc không hợp lệ" }
                    total += f.length()
                }
            }
        }
        visit(root,0)
    }

    private fun run(dir: File, args: List<String>, password: CharArray, destination: File?) {
        check()
        require(binary.canExecute()) { "Không thể chạy 7-Zip trên thiết bị này" }
        require(password.none { it == '\n' || it == '\r' || it == '\u0000' }) { "Mật khẩu không hợp lệ" }
        val builder = ProcessBuilder(listOf(binary.absolutePath,"-bso0","-bse0","-bsp0","-mmt=2","-sccUTF-8") + args)
            .directory(dir).redirectErrorStream(true)
        builder.environment()["LANG"] = "C.UTF-8"
        builder.environment()["TMPDIR"] = dir.absolutePath
        val child = builder.start()
        try {
            // Read passwords interactively on stdin. An unencrypted file can close the pipe early.
            try {
                child.outputStream.bufferedWriter(Charsets.UTF_8).use {
                    if (password.isNotEmpty()) { it.write(password); it.newLine() }
                }
            } catch (_: IOException) { /* exit status checked below */ }
            var tick = 0
            while (!child.waitFor(200,TimeUnit.MILLISECONDS)) {
                check()
                require(dir.usableSpace > RESERVE) { "Thiếu dung lượng bộ nhớ trong" }
                if (destination != null && ++tick % 5 == 0) inspect(destination)
            }
            check()
            if (child.exitValue() != 0) throw IOException(
                if (child.exitValue()==8) "Không đủ RAM"
                else "7-Zip không hoàn tất (mã ${child.exitValue()}). Kiểm tra mật khẩu, tệp và dung lượng trống."
            )
        } finally {
            if (child.isAlive) { child.destroyForcibly(); child.waitFor() }
            child.inputStream.close()
            child.errorStream.close()
        }
    }

    fun pack(input: File, archive: File, format: String, password: CharArray) {
        require(format == "zip" || format == "7z")
        require(format != "zip" || password.all { it.code in 32..126 }) { "Mật khẩu ZIP cần ký tự ASCII. Chọn 7Z để dùng tiếng Việt có dấu." }
        inspect(input)
        val args = mutableListOf("a","-t$format","-mx=3")
        if (format == "zip") args.add("-mcu=on")
        if (password.isNotEmpty()) {
            args.add("-p")
            args.add(if (format=="zip") "-mem=AES256" else "-mhe=on")
        }
        run(input,args + listOf("--", archive.absolutePath,"."),password,null)
        require(archive.isFile && archive.length()>0) { "Không tạo được tệp nén" }
    }

    fun unpack(archive: File, output: File, password: CharArray) {
        require(output.mkdir()) { "Không tạo được thư mục tạm" }
        run(output,listOf("x","-y","-aou","-snl-","-snh-","-o${output.absolutePath}",
            "--",archive.absolutePath),password,output)
        inspect(output)
    }
}
