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

    private data class ZipSpec(
        val name:String,
        val data:ByteArray,
        val comment:String="",
        val createSystem:Int=3,
        val externalAttr:Int=0x81800000.toInt()
    )

    private fun writeStoredZip(dest:File, specs:List<ZipSpec>) {
        fun u16(out:OutputStream, v:Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun u32(out:OutputStream, v:Int) {
            out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
        }
        val body=ByteArrayOutputStream()
        val cd=ByteArrayOutputStream()
        for(s in specs) {
            val nameBytes=s.name.toByteArray(Charsets.UTF_8)
            val commentBytes=s.comment.toByteArray(Charsets.UTF_8)
            val crc=java.util.zip.CRC32().apply { update(s.data) }.value.toInt()
            val offset=body.size()
            u32(body, 0x04034b50)
            u16(body, 20); u16(body, 0x0800); u16(body, 0)
            u16(body, 0); u16(body, 0)
            u32(body, crc); u32(body, s.data.size); u32(body, s.data.size)
            u16(body, nameBytes.size); u16(body, 0)
            body.write(nameBytes); body.write(s.data)

            u32(cd, 0x02014b50)
            u16(cd, (s.createSystem shl 8) or 20)
            u16(cd, 20); u16(cd, 0x0800); u16(cd, 0)
            u16(cd, 0); u16(cd, 0)
            u32(cd, crc); u32(cd, s.data.size); u32(cd, s.data.size)
            u16(cd, nameBytes.size); u16(cd, 0); u16(cd, commentBytes.size)
            u16(cd, 0); u16(cd, 0); u32(cd, s.externalAttr); u32(cd, offset)
            cd.write(nameBytes); cd.write(commentBytes)
        }
        val cdBytes=cd.toByteArray()
        val cdOffset=body.size()
        FileOutputStream(dest).use { out ->
            out.write(body.toByteArray())
            out.write(cdBytes)
            u32(out, 0x06054b50)
            u16(out, 0); u16(out, 0)
            u16(out, specs.size); u16(out, specs.size)
            u32(out, cdBytes.size); u32(out, cdOffset)
            u16(out, 0)
        }
    }

    private data class TarSpec(
        val name:String,
        val type:Char,
        val mode:Int=0b110_100_100,
        val data:ByteArray=ByteArray(0),
        val linkName:String=""
    )

    private fun writeTar(dest:File, specs:List<TarSpec>) {
        FileOutputStream(dest).use { out ->
            for(s in specs) {
                val h=ByteArray(512)
                fun putStr(off:Int, maxLen:Int, v:String) {
                    val b=v.toByteArray(Charsets.UTF_8)
                    System.arraycopy(b, 0, h, off, minOf(b.size, maxLen))
                }
                fun putOct(off:Int, len:Int, v:Long) {
                    val str=v.toString(8).padStart(len-1, '0')
                    putStr(off, len-1, str)
                }
                putStr(0, 100, s.name)
                putOct(100, 8, s.mode.toLong())
                putOct(108, 8, 0); putOct(116, 8, 0)
                putOct(124, 12, if(s.type=='0') s.data.size.toLong() else 0L)
                putOct(136, 12, 0)
                for(i in 148 until 156) h[i]=' '.code.toByte()
                h[156]=s.type.code.toByte()
                putStr(157, 100, s.linkName)
                putStr(257, 6, "ustar")
                putStr(263, 2, "00")
                var sum=0
                for(b in h) sum+=b.toInt() and 0xFF
                val chk=sum.toString(8).padStart(6, '0')
                putStr(148, 6, chk)
                h[154]=0; h[155]=' '.code.toByte()
                out.write(h)
                if(s.type=='0' && s.data.isNotEmpty()) {
                    out.write(s.data)
                    val rem=s.data.size % 512
                    if(rem!=0) out.write(ByteArray(512-rem))
                }
            }
            out.write(ByteArray(1024))
        }
    }

    @Test fun parseMultilineCommentAndRejectTrailingBlocks() {
        val valid="Path = note.txt\nSize = 4\nComment = line1\ncontinuation\nfoo = bar\nCRC = 12345678\n\n"
        val parsed=ZipCore.parse(BufferedReader(StringReader(valid)), "fallback")
        assertEquals(listOf(Member("note.txt", 4L)), parsed)

        val badInputs=listOf(
            "Path = a.txt\nSize = 5\nComment = ok\nPath = fake.txt\nSize = 9\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\nSymbolic Link = /etc/passwd\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\nHard Link = a.txt\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\nAttributes = L\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\nMode = lrwxrwxrwt\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\nCRC = 12345678\n\n",
            "Path = a.txt\nSize = 5\nComment = ok\n\ntrailing\n\n"
        )
        for(bad in badInputs) {
            assertThrows(IllegalArgumentException::class.java) { ZipCore.parse(bad, "fb") }
        }

        val zip=File(tmp.root, "comment.zip")
        writeStoredZip(zip, listOf(ZipSpec("real.txt", "hello".toByteArray(), "line1\n\nPath = fake.txt\nSize = 5\nSymbolic Link = /etc/passwd")))
        val entries=engine.list(zip, charArrayOf(), tmp.root)
        assertEquals(listOf("real.txt"), entries.map { it.path })
    }

    @Test fun rejectLinksAndSpecialEntries() {
        val badParse=listOf(
            "Path = x\nSize = 1\nAttributes =  lrwsrwxrwx\n\n",
            "Path = x\nSize = 1\nAttributes =  lrwxrwxrwt\n\n",
            "Path = x\nSize = 1\nAttributes = L\n\n",
            "Path = x\nSize = 1\nAttributes = D L\n\n",
            "Path = x\nSize = 1\nMode = crw-r--r--\n\n",
            "Path = x\nSize = 1\nMode = brw-r--r--\n\n",
            "Path = x\nSize = 1\nMode = prw-r--r--\n\n",
            "Path = x\nSize = 1\nMode = srw-r--r--\n\n",
            "Path = x\nSize = 1\nLink = other\n\n",
            "Path = x\nSize = 1\nCopy Link = other\n\n",
            "Path = x\nSize = 1\nAlternate Stream = +\n\n"
        )
        for(s in badParse) {
            assertThrows(s, IllegalArgumentException::class.java) { ZipCore.parse(s, "fb") }
        }

        val zipSym=File(tmp.root, "zipsym.zip")
        writeStoredZip(zipSym, listOf(ZipSpec("zsym", "../outside".toByteArray(), createSystem=3, externalAttr=(0b1010_001_111_111_111 shl 16))))
        assertThrows(IllegalArgumentException::class.java) { engine.list(zipSym, charArrayOf(), tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { engine.unpack(zipSym, File(tmp.root, "out-zsym"), charArrayOf()) }

        val zipReparse=File(tmp.root, "reparse.zip")
        writeStoredZip(zipReparse, listOf(ZipSpec("rep", "target".toByteArray(), createSystem=0, externalAttr=0x400)))
        assertThrows(IllegalArgumentException::class.java) { engine.list(zipReparse, charArrayOf(), tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { engine.unpack(zipReparse, File(tmp.root, "out-rep"), charArrayOf()) }

        val tarSym=File(tmp.root, "sym.tar")
        writeTar(tarSym, listOf(TarSpec("sym", '2', mode=0b111_111_111_111, linkName="../outside")))
        assertThrows(IllegalArgumentException::class.java) { engine.list(tarSym, charArrayOf(), tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { engine.unpack(tarSym, File(tmp.root, "out-tsym"), charArrayOf()) }

        val tarHard=File(tmp.root, "hard.tar")
        writeTar(tarHard, listOf(
            TarSpec("good.txt", '0', data="ok".toByteArray()),
            TarSpec("hard.txt", '1', linkName="good.txt")
        ))
        assertThrows(IllegalArgumentException::class.java) { engine.list(tarHard, charArrayOf(), tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { engine.unpack(tarHard, File(tmp.root, "out-thard"), charArrayOf()) }

        val tarFifo=File(tmp.root, "fifo.tar")
        writeTar(tarFifo, listOf(TarSpec("pipe", '6', mode=0b001_000_110_100_100)))
        assertThrows(IllegalArgumentException::class.java) { engine.list(tarFifo, charArrayOf(), tmp.root) }
        assertThrows(IllegalArgumentException::class.java) { engine.unpack(tarFifo, File(tmp.root, "out-tfifo"), charArrayOf()) }
    }

    @Test fun specialNamesRoundTripWithReal7zz() {
        val specs=listOf(
            ZipSpec("@atfile.txt", "at-content".toByteArray()),
            ZipSpec("-dash.txt", "dash-content".toByteArray()),
            ZipSpec("a*b.txt", "star-exact".toByteArray()),
            ZipSpec("axxxb.txt", "other-file".toByteArray()),
            ZipSpec(" lead.txt", "lead-space".toByteArray()),
            ZipSpec("trail.txt ", "trail-space".toByteArray()),
            ZipSpec("a\"b.txt", "quote-content".toByteArray()),
            ZipSpec("dir/ sub.txt", "nested-space".toByteArray())
        )
        val zip=File(tmp.root, "special.zip")
        writeStoredZip(zip, specs)
        val entries=engine.list(zip, charArrayOf(), tmp.root)
        assertEquals(specs.map { it.name }.toSet(), entries.map { it.path }.toSet())

        for(spec in specs) {
            val m=entries.single { it.path==spec.name }
            val out=ByteArrayOutputStream()
            engine.read(zip, m, out, charArrayOf(), tmp.root)
            assertArrayEquals("read ${spec.name}", spec.data, out.toByteArray())
        }

        val unpacked=File(tmp.root, "special-out")
        engine.unpack(zip, unpacked, charArrayOf(), selected=entries)
        for(spec in specs) {
            assertArrayEquals("unpack ${spec.name}", spec.data, File(unpacked, spec.name).readBytes())
        }
    }

    @Test fun createDoesNotCreateTempInInput() {
        val src=tmp.newFolder("src-clean")
        File(src, "doc.txt").writeText("clean")
        val archive=File(tmp.root, "clean.zip")
        engine.create(src, archive, Options("zip"), charArrayOf())
        assertEquals(listOf("doc.txt"), src.list()?.toList())
        assertEquals(listOf("doc.txt"), engine.list(archive, charArrayOf(), tmp.root).map { it.path })
    }

    @Test fun streamAndBatchSizeLimits() {
        val src=tmp.newFolder("bomb-src")
        val big=ByteArray(5*1024*1024)
        File(src, "zeros.bin").writeBytes(big)
        val archive=File(tmp.root, "zeros.zip")
        engine.pack(src, archive, "zip", charArrayOf())
        val entry=engine.list(archive, charArrayOf(), tmp.root).single()

        assertThrows(IOException::class.java) {
            engine.read(archive, entry, ByteArrayOutputStream(), charArrayOf(), tmp.root, maxBytes=1024L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.unpack(archive, File(tmp.root, "bomb-out"), charArrayOf(), maxTotalBytes=1024L)
        }
        var chunks=0
        val out=ByteArrayOutputStream()
        val written=engine.read(archive, entry, out, charArrayOf(), tmp.root, onChunk={ chunks++ })
        assertEquals(big.size.toLong(), written)
        assertTrue(chunks>=1)
    }

    @Test fun caseInsensitiveFoldersAndFileDirConflict() {
        val merged=ZipCore.parse("Path = Folder/a.txt\nSize = 1\n\nPath = folder/b.txt\nSize = 2\n\n", "fb")
        assertEquals(2, merged.size)
        val plan=ExtractionPlan.forSelection(merged, "out", false)
        assertTrue(plan.stripRoot)
        assertEquals("Folder", plan.name)

        assertThrows(IllegalArgumentException::class.java) {
            ZipCore.parse("Path = Folder\nSize = 1\n\nPath = folder/a.txt\nSize = 2\n\n", "fb")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZipCore.parse("Path = Folder\nFolder = +\nSize = 0\n\nPath = folder\nSize = 2\n\n", "fb")
        }
    }

    @Test fun rejectControlCharsInPassword() {
        val src=tmp.newFolder("pw-src")
        File(src, "a.txt").writeText("hi")
        val archive=File(tmp.root, "pw.7z")
        for(bad in listOf("a\nb", "a\rb", "a\u0000b")) {
            val ex=assertThrows(IllegalArgumentException::class.java) {
                engine.pack(src, archive, "7z", bad.toCharArray())
            }
            assertTrue(ex.message.orEmpty().contains("Mật khẩu"))
        }
    }

    @Test fun classifyErrorsViaReal7zzStderrAndKeepProgress() {
        val src=tmp.newFolder("err-src")
        val bigData=ByteArray(4*1024*1024) { ((it*31) % 251).toByte() }
        File(src, "data.bin").writeBytes(bigData)

        // Encrypted 7Z (-mhe=on): wrong password vs empty password
        val enc7z=File(tmp.root, "enc.7z")
        engine.pack(src, enc7z, "7z", "secret7z".toCharArray())
        val wrong7z=assertThrows(UserFacingException::class.java) {
            engine.list(enc7z, "wrong".toCharArray(), tmp.root)
        }
        assertTrue("Expected wrong-password message, got: ${wrong7z.userMessage}",
            wrong7z.userMessage.contains("Sai mật khẩu"))
        assertFalse(wrong7z.userMessage.contains(tmp.root.path))

        val empty7z=assertThrows(UserFacingException::class.java) {
            engine.list(enc7z, charArrayOf(), tmp.root)
        }
        assertTrue("Expected password-protected message, got: ${empty7z.userMessage}",
            empty7z.userMessage.contains("mật khẩu", ignoreCase=true))
        assertFalse(empty7z.userMessage.contains(tmp.root.path))

        // Encrypted ZIP (-mem=AES256): wrong password on read/unpack
        val encZip=File(tmp.root, "enc.zip")
        engine.pack(src, encZip, "zip", "secretzip".toCharArray())
        val zipEntry=engine.list(encZip, "secretzip".toCharArray(), tmp.root).single()
        val wrongZipRead=assertThrows(UserFacingException::class.java) {
            engine.read(encZip, zipEntry, ByteArrayOutputStream(), "wrong".toCharArray(), tmp.root)
        }
        assertTrue("Expected wrong-password message, got: ${wrongZipRead.userMessage}",
            wrongZipRead.userMessage.contains("Sai mật khẩu"))
        assertFalse(wrongZipRead.userMessage.contains(tmp.root.path))

        val wrongZipUnpack=assertThrows(UserFacingException::class.java) {
            engine.unpack(encZip, File(tmp.root, "bad-zip-out"), "wrong".toCharArray())
        }
        assertTrue("Expected wrong-password message, got: ${wrongZipUnpack.userMessage}",
            wrongZipUnpack.userMessage.contains("Sai mật khẩu"))
        assertFalse(wrongZipUnpack.userMessage.contains(tmp.root.path))

        // Corrupt / non-archive file must NOT report wrong password or leak path
        val badZip=tmp.newFile("corrupt.zip").apply { writeBytes(payload) }
        val badEx=assertThrows(UserFacingException::class.java) {
            engine.list(badZip, charArrayOf(), tmp.root)
        }
        assertFalse("Should not blame password: ${badEx.userMessage}",
            badEx.userMessage.contains("Sai mật khẩu"))
        assertTrue("Expected corrupt/unsupported message, got: ${badEx.userMessage}",
            badEx.userMessage.contains("bị hỏng") || badEx.userMessage.contains("chưa được hỗ trợ"))
        assertFalse(badEx.userMessage.contains(tmp.root.path))

        // Corrupted encrypted ZIP payload with valid password
        val damaged=File(tmp.root, "damaged-enc.zip")
        val bytes=encZip.readBytes()
        val mid=bytes.size/2
        bytes[mid]=(bytes[mid].toInt() xor 0xFF).toByte()
        bytes[mid+1]=(bytes[mid+1].toInt() xor 0xAA).toByte()
        damaged.writeBytes(bytes)
        val dmgEntry=engine.list(damaged, "secretzip".toCharArray(), tmp.root).single()
        val dmgEx=assertThrows(UserFacingException::class.java) {
            engine.read(damaged, dmgEntry, ByteArrayOutputStream(), "secretzip".toCharArray(), tmp.root)
        }
        assertTrue("Expected password/data error message, got: ${dmgEx.userMessage}",
            dmgEx.userMessage.contains("Sai mật khẩu") || dmgEx.userMessage.contains("bị hỏng"))
        assertFalse(dmgEx.userMessage.contains(tmp.root.path))

        // Normal extraction/compression still delivers progress % without deadlock
        val seenPercents=java.util.Collections.synchronizedList(mutableListOf<Int>())
        val progressEngine=ZipCore(File(requireNotNull(System.getenv("HDZIP_TEST_ENGINE")))) { false }
        progressEngine.percent={ seenPercents.add(it) }
        val normalOut=File(tmp.root, "progress-out")
        progressEngine.unpack(encZip, normalOut, "secretzip".toCharArray())
        assertArrayEquals(bigData, File(normalOut, "data.bin").readBytes())
        assertTrue("Expected at least one progress percentage in 1..100, got $seenPercents",
            seenPercents.any { it in 1..100 })
    }

    @Test fun cancelWithBlockedSourceStreamDoesNotHang() {
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
        val workDir=tmp.newFolder("cancel-src")
        val archive=File(tmp.root, "cancel.zip")
        val blocked=object:InputStream() {
            override fun read():Int = read(ByteArray(1), 0, 1)
            override fun read(b:ByteArray, off:Int, len:Int):Int {
                entered.countDown()
                val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
                while(System.nanoTime()<deadline) {
                    try {
                        if(release.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) break
                    } catch(_:InterruptedException) {
                        // Deliberately ignore interrupt to simulate a stuck SAF binder stream.
                    }
                }
                return -1
            }
            override fun close() {
                // Deliberately ignore close() to verify bounded join timeout.
            }
        }
        val cancelEngine=ZipCore(File(requireNotNull(System.getenv("HDZIP_TEST_ENGINE")))) { stopped.get() }
        val startNs=System.nanoTime()
        try {
            val flipper=kotlin.concurrent.thread(isDaemon=true) {
                entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
                Thread.sleep(150)
                stopped.set(true)
            }
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                cancelEngine.create(
                    workDir, archive, Options("zip", 1), charArrayOf(),
                    "blocked.bin" to blocked, ByteArrayOutputStream()
                )
            }
            val elapsedMs=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-startNs)
            assertTrue("Cancel hung too long: ${elapsedMs}ms", elapsedMs<5000L)
            flipper.join(1000)
        } finally {
            release.countDown()
        }
    }

    @Test fun formatUserErrorNeverLeaksInternalPaths() {
        val leaked=listOf(
            "/data/user/0/",
            "/data/data/",
            "/storage/emulated/",
            "hdzip-123",
            "Failed requirement",
            "long overflow",
            "ENOSPC"
        )
        val cases=listOf<Throwable>(
            java.nio.file.NoSuchFileException("/data/user/0/net.trinhdao.hdzip/cache/hdzip-123/out/a"),
            java.nio.file.AccessDeniedException("/storage/emulated/0/Android/data/x"),
            SecurityException("/data/data/net.trinhdao.hdzip/files/secret"),
            IllegalArgumentException("Failed requirement."),
            ArithmeticException("long overflow"),
            IOException("/data/user/0/net.trinhdao.hdzip/cache/hdzip-123: ENOSPC"),
            OutOfMemoryError("Java heap space"),
            UserFacingException("Lỗi ở /data/user/0/net.trinhdao.hdzip/cache/hdzip-123/a.zip"),
            UserInputException("Tên không hợp lệ hoặc quá dài")
        )
        for(err in cases) {
            val msg=formatUserError(err)
            assertTrue("Message must not be blank for $err", msg.isNotBlank())
            for(marker in leaked) {
                assertFalse("Message '$msg' leaked '$marker' for $err", msg.contains(marker, ignoreCase=true))
            }
        }
        assertEquals("Tên không hợp lệ hoặc quá dài", formatUserError(UserInputException("Tên không hợp lệ hoặc quá dài")))
        assertEquals("Đã hủy", formatUserError(java.util.concurrent.CancellationException("cancelled")))
        assertEquals("Không có quyền truy cập tệp hoặc thư mục", formatUserError(SecurityException("denied")))
        assertEquals("Không đủ dung lượng trống để hoàn tất", formatUserError(IOException("write failed: ENOSPC")))
    }

    private fun wrapZstdRawFrame(payload:ByteArray):ByteArray {
        require(payload.size < (1 shl 17))
        val out=ByteArrayOutputStream()
        // RFC 8878 Zstandard frame magic (little-endian 0xFD2FB528)
        out.write(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte()))
        // Frame_Header_Descriptor: Single_Segment_Flag=1, FCS_Field_Size=2 (4-byte LE FCS)
        out.write(0xA0)
        val len=payload.size
        out.write(len and 0xFF)
        out.write((len ushr 8) and 0xFF)
        out.write((len ushr 16) and 0xFF)
        out.write((len ushr 24) and 0xFF)
        // Block_Header (3 bytes LE): Last_Block=1, Block_Type=0 (Raw), Block_Size=len
        val bh=1 or (len shl 3)
        out.write(bh and 0xFF)
        out.write((bh ushr 8) and 0xFF)
        out.write((bh ushr 16) and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    @Test fun tarZstTwoLayerExtractionWithReal7zz() {
        val innerContent="Hello Zstd TAR from HDZip!\n".toByteArray(Charsets.UTF_8)
        val innerTar=File(tmp.root, "fixture.tar")
        writeTar(innerTar, listOf(TarSpec("dir/hello.txt", '0', data=innerContent)))
        val tarBytes=innerTar.readBytes()
        val zstBytes=wrapZstdRawFrame(tarBytes)

        for(name in listOf("sample.tar.zst", "sample.tzst")) {
            assertTrue(Storage.isCompressedTarName(name))
            assertEquals("sample", Options.stem(name))
            val archive=File(tmp.root, name).apply { writeBytes(zstBytes) }
            val outerEntries=engine.list(archive, charArrayOf(), tmp.root)
            assertEquals(1, outerEntries.size)
            assertFalse(outerEntries[0].folder)
            assertTrue("Expected stream=true for $name", outerEntries[0].stream)

            val extractedTar=File(tmp.root, "extracted-$name.tar")
            extractedTar.outputStream().use { out ->
                engine.read(archive, outerEntries[0], out, charArrayOf(), tmp.root)
            }
            assertArrayEquals(tarBytes, extractedTar.readBytes())

            val innerEntries=engine.list(extractedTar, charArrayOf(), tmp.root)
            val fileEntry=innerEntries.single { !it.folder }
            assertEquals("dir/hello.txt", fileEntry.path)
            val out=ByteArrayOutputStream()
            engine.read(extractedTar, fileEntry, out, charArrayOf(), tmp.root)
            assertArrayEquals(innerContent, out.toByteArray())
        }
    }
}
