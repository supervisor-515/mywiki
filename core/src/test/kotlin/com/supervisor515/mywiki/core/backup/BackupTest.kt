package com.supervisor515.mywiki.core.backup

import com.supervisor515.mywiki.core.FakeDrive
import com.supervisor515.mywiki.core.SampleWiki
import com.supervisor515.mywiki.core.wiki.Archive
import com.supervisor515.mywiki.core.wiki.BadArchive
import com.supervisor515.mywiki.core.wiki.SavedDraft
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Seoul")
    private val server = FakeDrive()
    private val rejected = ArrayList<String>()
    private val drive = Drive(OkHttpClient(), server.url) { old ->
        if (old != null) rejected += old
        if (old == null) "token-1" else "token-2"
    }

    @After fun close() = server.close()

    private val archive = SampleWiki.archive.copy(
        format = 2, rules = listOf("규칙"), drafts = listOf(SavedDraft(0, "쓰던 글", listOf("a-1.img"))),
    )

    private fun Archive.bytes() = ByteArrayOutputStream().also { out ->
        writeTo(out, zone) { name -> "사진 $name".byteInputStream().takeIf { name == "a-1.img" } }
    }.toByteArray()

    private fun reason(bytes: ByteArray) = assertThrows(BadArchive::class.java) { Archive.read(bytes.inputStream()) }.reason

    private fun file(text: String): File = folder.newFile().apply { writeText(text) }

    @Test fun `쓴 파일을 그대로 읽는다`() {
        val photos = HashMap<String, String>()
        assertEquals(archive, Archive.read(archive.bytes().inputStream()) { name, input -> photos[name] = input.readBytes().decodeToString() })
        assertEquals("사진 a-1.img", photos["a-1.img"])
        val print = archive.writeTo(ByteArrayOutputStream(), zone) { null }
        assertEquals(print, archive.writeTo(ByteArrayOutputStream(), zone) { null })
        assertTrue(print != archive.copy(rules = emptyList()).writeTo(ByteArrayOutputStream(), zone) { null })
    }

    /** 앞선 버전에서 내보낸 파일에는 새 항목과 끝 표시가 없다. */
    @Test fun `예전에 내보낸 파일도 읽는다`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(SampleWiki::class.java.getResource("/sample-wiki.json")!!.readText().replaceFirst("{", """{"format":1,""").toByteArray())
        }
        assertEquals(SampleWiki.archive.documents, Archive.read(out.toByteArray().inputStream()).documents)
    }

    @Test fun `어디가 잘리거나 깨져도 되살리지 않는다`() {
        val bytes = archive.bytes()
        for (length in 0 until bytes.size step 97) {
            // 뒤의 목차만 잘린 파일은 내용이 온전하다.
            val read = runCatching { Archive.read(bytes.copyOf(length).inputStream()) }
            if (read.isSuccess) assertEquals(archive, read.getOrThrow()) else assertTrue("$length", read.exceptionOrNull() is BadArchive)
        }
        for (at in 60 until bytes.size step 211) {
            val broken = bytes.copyOf().also { it[at] = (it[at].toInt() xor 0x55).toByte() }
            val read = runCatching { Archive.read(broken.inputStream()) }
            if (read.isSuccess) assertEquals(archive, read.getOrThrow()) else assertTrue("$at", read.exceptionOrNull() is BadArchive)
        }
        assertEquals(BadArchive.Reason.NOT_ARCHIVE, reason("그냥 글".toByteArray()))
        assertEquals(BadArchive.Reason.NEWER, reason(archive.copy(format = 99).bytes()))
    }

    @Test fun `앞뒤가 맞지 않으면 되살리지 않는다`() {
        val doc = archive.documents.first()
        val broken = listOf(
            archive.copy(revisions = archive.revisions.drop(1)),
            archive.copy(documents = archive.documents.drop(1)),
            archive.copy(documents = archive.documents + doc.copy(id = 999)),
            archive.copy(documents = archive.documents.drop(1) + doc.copy(parentId = 12345)),
            archive.copy(documents = archive.documents.drop(1) + doc.copy(content = doc.content.copy(body = "다른 글"))),
            archive.copy(redirects = mapOf("없음" to 12345L)),
            archive.copy(memos = archive.memos + archive.memos.first()),
            archive.copy(drafts = listOf(SavedDraft(0, "", listOf("../../databases/wiki.db")))),
        )
        broken.forEachIndexed { i, it -> assertEquals("$i", BadArchive.Reason.DAMAGED, reason(it.bytes())) }
    }

    @Test fun `올리고 찾고 받는다`() = runBlocking {
        assertEquals("tester@example.com", drive.email())
        val home = drive.folder("Autopedia 백업", "folder")
        assertEquals(home, drive.folder("Autopedia 백업", "folder"))
        val file = file("내용")
        repeat(5) { drive.upload(file, "백업 $it.zip", "application/zip", "backup", home, mapOf("at" to "$it")) }
        server.pageSize = 2
        val found = drive.list("backup")
        assertEquals((0..4).map { "$it" }, found.map { it.tags["at"] })
        val to = File(folder.root, "받은 것")
        drive.download(found[0], to)
        assertEquals("내용", to.readText())
        drive.trash(found[0].id)
        assertEquals(4, drive.list("backup").size)
        // 사용자가 폴더를 지웠으면 새로 만든다.
        server.items.getValue(home).trashed = true
        assertTrue(drive.folder("Autopedia 백업", "folder") != home)
    }

    @Test fun `앱 이름이 바뀌기 전의 폴더는 이름만 바꿔 이어 쓴다`() = runBlocking {
        val old = drive.folder("마이위키 백업", "folder")
        drive.upload(file("내용"), "백업.zip", "application/zip", "backup", old)
        assertEquals(old, drive.folder("Autopedia 백업", "folder", was = "마이위키 백업"))
        assertEquals("Autopedia 백업", server.items.getValue(old).name)
        assertEquals(1, drive.list("backup").size)
        server.items.getValue(old).let { it.meta = kotlinx.serialization.json.JsonObject(it.meta + ("name" to kotlinx.serialization.json.JsonPrimitive("내 백업"))) }
        assertEquals(old, drive.folder("Autopedia 백업", "folder", was = "마이위키 백업"))
        assertEquals("직접 지은 이름은 그대로 둔다", "내 백업", server.items.getValue(old).name)
    }

    @Test fun `토큰이 낡았으면 새것으로 한 번만 다시 한다`() = runBlocking {
        server.token = "token-2"
        assertEquals("tester@example.com", drive.email())
        assertEquals(listOf("token-1"), rejected)
        server.token = "token-3"
        assertEquals(DriveProblem.Kind.SIGN_IN, kind { drive.email() })
    }

    private suspend fun kind(block: suspend () -> Unit): DriveProblem.Kind? = try {
        block()
        null
    } catch (e: DriveProblem) {
        e.kind
    }

    @Test fun `문제마다 까닭을 가른다`() = runBlocking {
        fun answer(status: Int, reason: String) { server.before = { FakeDrive.error(status, reason) } }
        answer(403, "storageQuotaExceeded")
        assertEquals(DriveProblem.Kind.FULL, kind { drive.email() })
        answer(403, "accessNotConfigured")
        assertEquals(DriveProblem.Kind.NOT_SET_UP, kind { drive.email() })
        answer(403, "userRateLimitExceeded")
        assertEquals(DriveProblem.Kind.TEMPORARY, kind { drive.email() })
        answer(503, "backendError")
        assertEquals(DriveProblem.Kind.TEMPORARY, kind { drive.email() })
        answer(403, "insufficientPermissions")
        assertEquals(DriveProblem.Kind.SIGN_IN, kind { drive.email() })
        server.close()
        assertEquals(DriveProblem.Kind.TEMPORARY, kind { drive.email() })
    }

    @Test fun `올린 것이 원래와 다르면 백업으로 치지 않는다`() = runBlocking {
        val home = drive.folder("Autopedia 백업", "folder")
        server.damage = { it.copyOf(it.size - 1) }
        assertEquals(DriveProblem.Kind.DAMAGED, kind { drive.upload(file("내용"), "a", "application/zip", "backup", home) })
        assertEquals(emptyList<DriveFile>(), drive.list("backup"))
        server.damage = { it }
        val ok = drive.upload(file("내용"), "a", "application/zip", "backup", home)
        server.items.getValue(ok.id).bytes = "다른 것".toByteArray()
        val to = File(folder.root, "받은 것")
        assertEquals(DriveProblem.Kind.DAMAGED, kind { drive.download(ok, to) })
        server.before = { FakeDrive.cut(ByteArray(300_000)) }
        assertEquals(DriveProblem.Kind.TEMPORARY, kind { drive.download(ok, to) })
        assertFalse(to.exists() || File(to.path + ".part").exists())
    }

    @Test fun `최근 7일과 4주와 12개월을 남긴다`() {
        fun backup(day: LocalDate, hour: Int = 9, install: String = "a") =
            Backup(DriveFile("$day $hour $install", "", 0, null, emptyMap()), day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(), 1, 1, install)
        val today = LocalDate.of(2026, 12, 25)
        // 매일 백업하고 그때마다 정리한다.
        var all = listOf(backup(LocalDate.of(2020, 1, 1), install = "예전 폰"))
        for (back in 500L downTo 0) {
            all = all + backup(today.minusDays(back)) + backup(today.minusDays(back), 21)
            all = all - expired(all, "a", zone).toSet()
        }
        val days = all.filter { it.install == "a" }.map { it.file.id.take(10) }
        assertEquals((6L downTo 0).map { "${today.minusDays(it)}" }, days.takeLast(7))
        assertTrue("$days", days.size in 18..21 && days.first() == "2026-01-31")
        assertTrue(all.none { it.file.id.contains(" 9 a") })
        assertTrue(all.any { it.install == "예전 폰" })
    }

    @Test fun `하루에 한 번 한다`() {
        val hour = 3_600_000L
        assertTrue(isDue(null, 0))
        assertFalse(isDue(100 * hour, 119 * hour))
        assertTrue(isDue(100 * hour, 121 * hour))
        // 폰 시계가 거꾸로 갔을 때
        assertTrue(isDue(100 * hour, 50 * hour))
    }
}
