package net.trinhdao.hdzip

import java.io.*
import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod

object ZipCore {
    fun parts(path: String): List<String> {
        val name = path.replace('\\','/').removeSuffix("/")
        val items = name.split('/')
        require(items.size <= 48 && items.all { it.isNotBlank() && it != "." && it != ".." &&
            it.length <= 255 && ':' !in it && it.none { c -> c.isISOControl() } }) {
            "Tên hoặc đường dẫn không an toàn"
        }
        return items
    }

    private fun pump(input: InputStream, output: OutputStream, progress: (Int) -> Unit) {
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            progress(n)
            output.write(buffer,0,n)
        }
    }

    fun pack(out: OutputStream, password: CharArray, sources: List<Pair<String, () -> InputStream>>,
             progress: (Int) -> Unit) {
        val names = mutableSetOf<String>()
        ZipOutputStream(out,password).use { zip ->
            for ((name,open) in sources) {
                require(parts(name).singleOrNull() == name && names.add(name.lowercase())) {
                    "Tên tệp trùng hoặc không hợp lệ"
                }
                val params = ZipParameters().apply {
                    fileNameInZip = name
                    if (password.isNotEmpty()) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                    }
                }
                zip.putNextEntry(params)
                open().use { pump(it,zip,progress) }
                zip.closeEntry()
            }
        }
    }

    fun unpack(input: InputStream, password: CharArray, progress: (Int) -> Unit,
               target: (List<String>,Boolean) -> OutputStream?) {
        ZipInputStream(input,password).use { zip ->
            var count = 0
            val seen = mutableSetOf<String>()
            while (true) {
                val header = zip.nextEntry ?: break
                require(++count <= 10000) { "Bản thử nghiệm hỗ trợ tối đa 10.000 mục" }
                val path = parts(header.fileName)
                require(seen.add(path.joinToString("/").lowercase())) { "Trùng tên trong ZIP" }
                progress(0)
                val stream = target(path,header.isDirectory)
                if (!header.isDirectory) requireNotNull(stream).use { pump(zip,it,progress) }
            }
            require(count > 0) { "ZIP rỗng hoặc không đọc được" }
        }
    }
}
