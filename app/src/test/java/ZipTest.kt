package net.trinhdao.hdzip

import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.*
import java.nio.file.Files

class ZipTest {
    @get:Rule val tmp = TemporaryFolder()
    private val engine = ZipCore(File(requireNotNull(System.getenv("HDZIP_TEST_ENGINE")))) { false }
    private val payload = ByteArray(524289) { (it % 251).toByte() }

    private fun roundTrip(format: String, password: String) {
        val src = tmp.newFolder("in")
        val archive = File(tmp.root,"test.$format")
        val out = File(tmp.root,"out")
        File(src,"Đà Nẵng.mp4").writeBytes(payload)
        File(src,"trống").createNewFile()
        File(src,"a").mkdir()
        File(src,"a/1.txt").writeText("abc")
        engine.pack(src,archive,format,password.toCharArray())
        if (password.isNotEmpty()) {
            assertThrows(IOException::class.java) {
                engine.unpack(archive,File(tmp.root,"bad"),"wrong".toCharArray())
            }
        }
        engine.unpack(archive,out,password.toCharArray())
        assertArrayEquals(payload,File(out,"Đà Nẵng.mp4").readBytes())
        assertTrue(File(out,"trống").isFile)
        assertEquals("abc",File(out,"a/1.txt").readText())
        if (format == "zip" && password.isEmpty()) java.util.zip.ZipFile(archive).use {
            assertArrayEquals(payload,it.getInputStream(it.getEntry("Đà Nẵng.mp4")).readBytes())
        }
    }
    @Test fun zip() = roundTrip("zip","")
    @Test fun seven() = roundTrip("7z","")
    @Test fun encryptedZip() = roundTrip("zip","Viet nam 123")
    @Test fun encryptedSeven() = roundTrip("7z","Việt nam 123")
    @Test fun rejectBadNames() {
        for (name in listOf("../x","..",".","a/b","a\\b","a\n")) {
            assertThrows(IllegalArgumentException::class.java) { ZipCore.safeName(name) }
        }
    }
    @Test fun rejectLinks() {
        val folder=tmp.newFolder("check")
        Files.createSymbolicLink(File(folder,"link").toPath(),tmp.root.toPath())
        try { assertThrows(IllegalArgumentException::class.java) { engine.inspect(folder) } }
        finally { File(folder,"link").delete() }
    }
    @Test fun rejectBrokenFile() {
        val src=tmp.newFile("bad.zip")
        src.writeBytes(payload)
        assertThrows(IOException::class.java) { engine.unpack(src,File(tmp.root,"bad"),charArrayOf()) }
    }
    @Test fun cancel() {
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ZipCore(tmp.root) { true }.check()
        }
    }
    @Test fun storedRar() {
        // RAR 4 fixture with a single stored a.txt containing HDZip.
        val rar=tmp.newFile("test.rar")
        rar.writeBytes(java.util.Base64.getDecoder().decode("UmFyIRoHAM+QcwAADQAAAAAAAABPj3QAgCUABQAAAAUAAAACSyHGPwAAAAAUMAUAIAAAAGEudHh0SERaaXAEsHsAAAcA"))
        val out=File(tmp.root,"rarout")
        engine.unpack(rar,out,charArrayOf())
        assertEquals("HDZip",File(out,"a.txt").readText())
    }
    @Test fun streamingFormats() {
        val dir=tmp.newFolder()
        for (f in listOf("zip","7z","gz","bz2","xz")) {
            for(level in if(f=="zip" || f=="7z") listOf(0,1,5) else listOf(1,7)) {
                val opt=Options(f,level)
                val archive=File(tmp.root,"video-$level.$f")
                val out=ByteArrayOutputStream()
                engine.create(dir,archive,opt,charArrayOf(),"phim thử.mp4" to payload.inputStream(),
                    if(opt.writableStream) out else null)
                if(opt.writableStream) archive.writeBytes(out.toByteArray())
                val m=engine.list(archive,charArrayOf(),dir).single()
                val result=ByteArrayOutputStream()
                engine.read(archive,m,result,charArrayOf(),dir)
                assertArrayEquals("$f level $level",payload,result.toByteArray())
            }
        }
    }
    @Test fun tarFormats() {
        val input=tmp.newFolder()
        val sub=File(input,"Thư mục").apply { mkdir() }
        File(sub,"dữ liệu").writeBytes(payload)
        for(f in listOf("tar","tar.gz","tar.bz2","tar.xz")) {
            val archive=File(tmp.root,"file.$f")
            val out=ByteArrayOutputStream()
            engine.create(input,archive,Options(f),charArrayOf(),dest=out)
            archive.writeBytes(out.toByteArray())
            val tar=if(f=="tar") archive else File(tmp.root,"check.tar").also { tar ->
                val m=engine.list(archive,charArrayOf(),input).single()
                tar.outputStream().use { engine.read(archive,m,it,charArrayOf(),input) }
            }
            val entry=engine.list(tar,charArrayOf(),input).single { !it.folder }
            assertEquals("Thư mục/dữ liệu",entry.path)
            val data=ByteArrayOutputStream()
            engine.read(tar,entry,data,charArrayOf(),input)
            assertArrayEquals(payload,data.toByteArray())
        }
    }
    @Test fun selectEncrypted() {
        val input=tmp.newFolder()
        val pass="secret".toCharArray()
        val sub=File(input,"folder").apply { mkdir() }
        File(sub,"[1] a.txt").writeBytes(payload)
        File(sub,"[2] a.txt").writeText("ignored")
        for(f in listOf("7z","zip")) {
            val archive=File(tmp.root,"test.$f")
            engine.pack(input,archive,f,pass)
            val entries=engine.list(archive,pass,tmp.root)
            val selected=entries.single { it.path.endsWith("[1] a.txt") }
            val data=ByteArrayOutputStream()
            engine.read(archive,selected,data,pass,tmp.root)
            assertArrayEquals(payload,data.toByteArray())
            val out=File(tmp.root,"result$f")
            engine.unpack(archive,out,pass,listOf(selected))
            assertTrue(File(out,selected.path).isFile)
            assertFalse(File(out,"folder/[2] a.txt").exists())
        }
    }
    @Test fun largeSizesAndPaths() {
        val entries=ZipCore.parse("Path = data.bin\nSize = 21474836480\n\n","n")
        assertEquals(21474836480L,ZipCore.total(entries))
        assertThrows(IllegalArgumentException::class.java) { ZipCore.parse("Path = ../x\nSize = 12","n") }
        assertThrows(IllegalArgumentException::class.java) { ZipCore.parse("Path = x\nSize = 12\nSymbolic Link = y","n") }
        assertTrue(Options.store("test.MP4"))
        assertEquals("abc",Options.stem("abc.tar.gz"))
    }
    @Test fun smartVideoRoundTrip() {
        val folder=tmp.newFolder()
        val video=File(folder,"phim thử.mp4")
        video.writeBytes(payload)
        val archive=File(tmp.root,"HDZip-4fabc47c.zip")
        engine.pack(folder,archive,"zip",charArrayOf())
        val entries=engine.list(archive,charArrayOf(),tmp.root)
        val plan=ExtractionPlan.forSelection(entries,"HDZip-4fabc47c",false)
        assertTrue(plan.direct)
        assertEquals(video.name,plan.name)
        val out=ByteArrayOutputStream()
        engine.read(archive,entries.single(),out,charArrayOf(),tmp.root)
        assertArrayEquals(payload,out.toByteArray())
    }
    @Test fun keepOneRootOnlyOnce() {
        val root=Member("Album",0,true)
        val file=Member("Album/sub/ảnh.jpg",77)
        val plan=ExtractionPlan.forSelection(listOf(root,file),"zip",false)
        assertEquals("Album",plan.name)
        assertEquals("",plan.relative(root))
        assertEquals("sub/ảnh.jpg",plan.relative(file))
        assertEquals(plan,ExtractionPlan.forSelection(listOf(file,Member("Album/a",1)),"zip",false))
        assertEquals(plan,ExtractionPlan.forSelection(listOf(root),"zip",false))
    }
    @Test fun mixedRootsAndForcedFolder() {
        val a=Member("a/b.txt",2)
        val b=Member("aa/b.txt",3)
        val mixed=ExtractionPlan.forSelection(listOf(a,b),"Báo cáo",false)
        assertEquals("Báo cáo",mixed.name)
        assertEquals("a/b.txt",mixed.relative(a))
        assertFalse(mixed.direct)
        assertEquals("b.txt",ExtractionPlan.forSelection(listOf(a),"zip",false).name)
        val forced=ExtractionPlan.forSelection(listOf(a),"Test",true)
        assertFalse(forced.direct)
        assertEquals("Test",forced.name)
        assertEquals("a/b.txt",forced.relative(a))
        assertThrows(IllegalArgumentException::class.java) {
            ExtractionPlan.forSelection(listOf(Member("../a",0)),"zip",false)
        }
    }
}
