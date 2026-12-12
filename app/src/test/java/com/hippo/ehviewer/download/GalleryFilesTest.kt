/* Copyright 2026 haorengg12. Licensed under GPL-3.0-or-later. */
package com.hippo.ehviewer.download

import com.hippo.ehviewer.dao.DownloadDirname
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryFilesTest {
    private class Fixture {
        val roots = mutableMapOf("one" to MemoryGalleryFile("root"), "two" to MemoryGalleryFile("root2"))
        val records = mutableMapOf<Long, DownloadDirname>()
        var commitFails = false
        var saveFails = false
        var sequence = 0
        val files = GalleryFiles(
            { records[it]?.copy() },
            {
                if (saveFails) throw IOException("Location write failed")
                records[it.gid] = it.copy()
            },
            {
                if (commitFails) throw IOException("Database commit failed")
                records[it.gid] = it.copy()
            },
            { roots[it] },
            { it.openInputStream().use { stream -> stream.read() == 1 } },
            { "%06x".format(sequence++) },
        )
        fun start(cbz: Boolean = true): MemoryGalleryFile = (files.prepare(12, 2, "one", cbz) as MemoryGalleryFile).also {
            it.put("00000001.jpg")
            it.put("00000002.png", byteArrayOf(1, 4, 5))
        }
        fun target(): MemoryGalleryFile = roots.getValue("one").children.getValue("doujinshi").children.getValue("12")

        fun imported(cbz: Boolean = true): DownloadDirname {
            start(cbz)
            files.finish(12, 2)
            return records.getValue(12).copy(rootUri = null).also { records[12] = it }
        }

        fun reconnect(selected: () -> String? = { "one" }) = files.reconnectImported(12, selected, { _, _ -> false }, {})
    }

    @Test
    fun mappedReaderSkipsExtractionForPrefetchAndReopensAfterReplacement() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        var opens = 0
        var reads = 0
        var closes = 0
        val reader = CbzReader(12, f.files) { archive ->
            opens++
            object : CbzMapping {
                override fun read(index: Int, name: String): ByteBuffer {
                    reads++
                    val out = java.io.ByteArrayOutputStream()
                    assertTrue(GalleryArchive.copyPage(archive.openInputStream(), index) { out })
                    return ByteBuffer.wrap(out.toByteArray())
                }

                override fun close() {
                    closes++
                }
            }
        }
        assertNull(f.files.imageDirectory(12))
        assertEquals("00000001.jpg", reader.name(0))
        assertEquals("00000002.png", reader.name(1))
        assertEquals(0, reads)
        val original = reader.read(1)!!
        assertEquals(1, opens)
        val page = MemoryGalleryFile("refresh").put("page", byteArrayOf(1, 5, 2))
        reader.refresh {
            assertEquals(1, closes)
            f.files.refreshArchivePage(12, 1, "00000002.webp", page) {}
        }
        assertEquals("00000002.webp", reader.name(1))
        assertEquals(ByteBuffer.wrap(page.data), reader.read(1))
        assertEquals(ByteBuffer.wrap(byteArrayOf(1, 4, 5)), original)
        assertEquals(2, opens)
        reader.close()
        reader.close()
        assertEquals(2, closes)
        assertThrows(IllegalStateException::class.java) { reader.read(0) }
    }

    @Test
    fun mappedReaderRejectsCorruptionAndAllowsStreamFallbackForUnsupportedStorage() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        CbzReader(12, f.files) { null }.use { reader ->
            assertNull(reader.read(1))
            assertEquals("00000002.png", reader.name(1))
            assertThrows(IndexOutOfBoundsException::class.java) { reader.read(2) }
        }
        CbzReader(12, f.files) {
            object : CbzMapping {
                override fun read(index: Int, name: String): ByteBuffer = ByteBuffer.wrap(byteArrayOf(99))
                override fun close() {}
            }
        }.use { reader -> assertThrows(IllegalStateException::class.java) { reader.read(0) } }
    }

    @Test
    fun looseImagesKeepTheirDirectoryAndNeverOpenAnArchive() {
        val f = Fixture()
        val temp = f.start(false)
        assertEquals(temp, f.files.imageDirectory(12))
        f.files.finish(12, 2)
        assertEquals(f.target(), f.files.imageDirectory(12))
        assertNull(f.files.withArchive<Unit>(12) { _, _, _ -> error("Unexpected archive read") })
        val page = f.target().findFile("00000002.png")!!
        assertTrue(page.data.contentEquals(byteArrayOf(1, 4, 5)))
        assertTrue(f.files.verify(f.records.getValue(12)))
    }

    @Test
    fun importedArchiveAndImagesReconnectOnlyAfterSelectingTheirRoot() {
        for (cbz in listOf(true, false)) {
            val f = Fixture()
            val imported = f.imported(cbz)
            val original = f.target().children.mapValues { it.value.data.toList() }
            assertThrows(IOException::class.java) { f.reconnect { null } }
            assertThrows(IOException::class.java) { f.reconnect { "two" } }
            assertEquals(imported, f.records[12])
            assertTrue(f.roots.getValue("two").children.isEmpty())
            assertEquals(2, f.reconnect())
            assertEquals(imported.copy(rootUri = "one", tempPath = null), f.records[12])
            assertTrue(f.files.verify(f.records.getValue(12)))
            assertNull(f.reconnect { "two" })
            assertEquals("one", f.records[12]?.rootUri)
            assertEquals(original, f.target().children.mapValues { it.value.data.toList() })
        }
    }

    @Test
    fun matchingMarkerSkipsReadingContentButStillRequiresAllFiles() {
        for (cbz in listOf(true, false)) {
            val f = Fixture()
            val imported = f.imported(cbz)
            val directory = f.target()
            assertNull(f.files.reconnectImported(12, { "one" }, { _, _ -> false }, {}, quickOnly = true))
            assertEquals(imported, f.records[12])
            val name = if (cbz) "12.cbz" else "00000002.png"
            val file = directory.children.remove(name)!!
            fun quickCheck() = f.files.reconnectImported(12, { "one" }, { _, _ -> true }, {})
            assertThrows(IllegalStateException::class.java) { quickCheck() }
            assertEquals(imported, f.records[12])
            directory.children[name] = file
            val reads = directory.children.values.sumOf { it.readCount }
            assertEquals(2, quickCheck())
            assertEquals(reads, directory.children.values.sumOf { it.readCount })
        }
    }

    @Test
    fun wrongContentAndConflictingIdentityNeverBindAnImportedDownload() {
        for (cbz in listOf(true, false)) {
            val f = Fixture()
            val imported = f.imported(cbz)
            assertThrows(IllegalStateException::class.java) {
                f.files.reconnectImported(12, { "one" }, { _, _ -> error("Conflicting token") }, {})
            }
            val file = f.target().children.getValue(if (cbz) "12.cbz" else "00000002.png")
            val bytes = file.data
            file.data = byteArrayOf(1, 9, 9)
            assertThrows(IllegalStateException::class.java) { f.reconnect() }
            file.data = bytes
            f.records[12] = imported.copy(expectedPages = 3)
            assertThrows(IllegalStateException::class.java) { f.reconnect() }
            assertNull(f.records[12]?.rootUri)
        }
    }

    @Test
    fun rootChangeOrFailedCommitAllowsRetryWithoutRewritingTheArchive() {
        val f = Fixture()
        val imported = f.imported()
        val archive = f.target().children.getValue("12.cbz")
        val original = archive.data.clone()
        var selected = "one"
        assertThrows(IllegalStateException::class.java) { f.reconnect { selected.also { selected = "two" } } }
        f.commitFails = true
        assertThrows(IOException::class.java) { f.reconnect() }
        assertEquals(imported, f.records[12])
        f.commitFails = false
        assertEquals(2, f.reconnect())
        assertTrue(original.contentEquals(archive.data))
    }

    @Test
    fun incompleteDownloadsAndUnsafePathsAreNeverReconnectedAsComplete() {
        val f = Fixture()
        assertNull(f.reconnect())
        val imported = f.imported(false)
        f.records[12] = imported.copy(phase = "downloading")
        assertNull(f.reconnect())
        f.records[12] = imported.copy(actualPath = "../12")
        assertThrows(IllegalStateException::class.java) { f.reconnect() }
        f.records[12] = imported
        f.target().children.getValue("00000002.png").isSymbolicLink = true
        assertThrows(IllegalStateException::class.java) { f.reconnect() }
        assertNull(f.records[12]?.rootUri)
    }

    @Test
    fun refreshUpdatesOnlyOneArchiveEntryAndSurvivesAReadWithoutCache() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        val page = MemoryGalleryFile("staging").put("page", byteArrayOf(1, 9, 7))
        val original = f.target().findFile("12.cbz")!!.data.clone()
        var deliveries = 0
        f.files.refreshArchivePage(12, 0, "00000001.webp", page) {
            deliveries++
            assertTrue(f.target().findFile("12.cbz")!!.data.contentEquals(original))
            assertTrue(f.target().findFile("12.cbz.refresh-part")!!.data.isEmpty())
        }
        assertEquals(1, deliveries)
        val expected = f.records.getValue(12)
        assertTrue(f.files.verify(expected))
        assertEquals("complete", expected.phase)
        assertTrue(f.target().findFile(".thumb")!!.data.contentEquals(page.data))
        f.files.withArchive(12) { _, _, archive ->
            val content = java.io.ByteArrayOutputStream()
            assertTrue(GalleryArchive.copyPage(archive.openInputStream(), "00000001.webp", content, GalleryArchive.digest(page.openInputStream())))
            assertTrue(content.toByteArray().contentEquals(page.data))
            val second = java.io.ByteArrayOutputStream()
            assertTrue(GalleryArchive.copyPage(archive.openInputStream(), 1) { second })
            assertTrue(second.toByteArray().contentEquals(byteArrayOf(1, 4, 5)))
        }
    }

    @Test
    fun cancelledBeforeDisplayKeepsTheOriginalArchive() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        val original = f.target().findFile("12.cbz")!!.data.clone()
        val page = MemoryGalleryFile("staging").put("page", byteArrayOf(1, 8))
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            f.files.refreshArchivePage(12, 1, "00000002.jpg", page) {
                throw java.util.concurrent.CancellationException()
            }
        }
        assertTrue(f.target().findFile("12.cbz")!!.data.contentEquals(original))
        assertNull(f.target().findFile("12.cbz.refresh-part"))
        assertTrue(f.files.verify(f.records.getValue(12)))
    }

    @Test
    fun concurrentRefreshesPreserveBothPagesAndReplaceTheCachedImage() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        val cache = GalleryReadCache { root -> f.roots[root] }
        fun cached(index: Int): ByteArray = f.files.withArchive(12) { record, _, archive ->
            val (name, hash) = record.manifest!!.lines()[index].split(':')
            cache.page("one", 12, name, hash) { out ->
                check(GalleryArchive.copyPage(archive.openInputStream(), name, out, hash))
            }.openInputStream().use { it.readBytes() }
        }!!
        val before = cached(0)
        val images = listOf(byteArrayOf(1, 6), byteArrayOf(1, 7))
        val names = listOf("00000001.jpg", "00000002.png")
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val jobs = images.mapIndexed { i, image ->
                pool.submit {
                    start.await()
                    val page = MemoryGalleryFile("staging").put("page", image)
                    f.files.refreshArchivePage(12, i, names[i], page) {}
                }
            }
            start.countDown()
            jobs.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertFalse(before.contentEquals(cached(0)))
        images.forEachIndexed { i, image -> assertTrue(image.contentEquals(cached(i))) }
    }

    @Test
    fun failedRefreshPreservesOriginalArchiveManifestAndCover() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        val dir = f.target()
        val old = dir.findFile("12.cbz")!!.data.clone()
        val cover = dir.findFile(".thumb")!!.data.clone()
        val original = f.records.getValue(12)
        val page = MemoryGalleryFile("staging").put("page", byteArrayOf(1, 7))
        f.saveFails = true
        assertThrows(IOException::class.java) { f.files.refreshArchivePage(12, 0, "00000001.jpg", page) {} }
        assertTrue(old.contentEquals(dir.findFile("12.cbz")!!.data))
        assertTrue(cover.contentEquals(dir.findFile(".thumb")!!.data))
        assertEquals(original.manifest, f.records.getValue(12).manifest)
        assertTrue(f.files.verify(original))
        f.saveFails = false
        page.data = byteArrayOf(0)
        assertThrows(IllegalStateException::class.java) { f.files.refreshArchivePage(12, 0, "00000001.jpg", page) {} }
        assertTrue(old.contentEquals(dir.findFile("12.cbz")!!.data))
    }

    @Test
    fun interruptedSwapRecoversUsingTheCommittedManifest() {
        val f = Fixture()
        f.start()
        f.files.finish(12, 2)
        val dir = f.target()
        val original = f.records.getValue(12)
        val bytes = dir.findFile("12.cbz")!!.data.clone()
        val page = MemoryGalleryFile("staging").put("page", byteArrayOf(1, 7))
        f.files.refreshArchivePage(12, 1, "00000002.jpeg", page) {}
        val updated = f.records.getValue(12)
        dir.put("12.cbz.refresh-bak", bytes)
        assertTrue(f.files.verify(updated))
        assertNull(dir.findFile("12.cbz.refresh-bak"))
        dir.put("12.cbz.refresh-bak", bytes)
        f.records[12] = original
        assertTrue(f.files.verify(original))
        assertTrue(bytes.contentEquals(dir.findFile("12.cbz")!!.data))
    }

    @Test
    fun publishCbzThenReadVerifyAndRepeat() {
        val fixture = Fixture()
        fixture.start()
        fixture.files.finish(12, 2)
        val record = fixture.records.getValue(12)
        assertEquals("complete", record.phase)
        assertEquals("doujinshi/12/12.cbz", record.actualPath)
        assertTrue(fixture.files.verify(record))
        assertNotNull(fixture.target().findFile(".thumb"))
        assertNull(fixture.target().findFile("12_000000_tmp"))
        fixture.files.finish(12, 2)
        assertEquals(1, fixture.target().children.keys.count { it.endsWith(".cbz") })
    }

    @Test
    fun largeGalleryPublishesInOrderAndDeletesTemporaryDirectoryAfterOnePageScan() {
        val fixture = Fixture()
        val stage = fixture.start()
        val random = java.util.Random(225)
        for (index in 224 downTo 2) {
            val bytes = ByteArray(1024).also(random::nextBytes)
            bytes[0] = 1
            stage.put(DownloadLayout.page(index, "jpg"), bytes)
        }
        stage.put("notes.txt")
        val pages = stage.children.values.toList()
        fixture.files.finish(12, 225)
        assertEquals(1, stage.listCount)
        assertEquals(1, stage.deleteCount)
        assertTrue(pages.all { it.deleteCount == 0 })
        assertNull(fixture.target().findFile(stage.name))
        val archive = fixture.target().findFile("12.cbz")!!.data
        val manifest = GalleryArchive.manifest(archive.inputStream())
        assertEquals(225, manifest.size)
        assertEquals(DownloadLayout.page(224, "jpg"), manifest.keys.last())
        assertThrows(IllegalStateException::class.java) { GalleryArchive.manifest(archive.copyOf(archive.size - 1).inputStream()) }
    }

    @Test
    fun completedImagesRetryOnlyTheirTemporaryDirectory() {
        val fixture = Fixture()
        val stage = fixture.start(false)
        val sibling = fixture.target().createDirectory("12_123abc_tmp")!!
        sibling.put("saved.txt")
        stage.createDirectory("extra")!!.put("notes.txt")
        stage.failDelete = true
        fixture.files.finish(12, 2)
        assertEquals("complete", fixture.records.getValue(12).phase)
        assertNotNull(fixture.target().findFile(stage.name))
        stage.failDelete = false
        stage.failList = true
        fixture.files.finish(12, 2)
        assertEquals(1, stage.listCount)
        assertNull(fixture.target().findFile(stage.name))
        assertNotNull(fixture.target().findFile(sibling.name)?.findFile("saved.txt"))
        assertTrue(fixture.files.verify(fixture.records.getValue(12)))
    }

    @Test
    fun duplicatePageNumberWithAnotherExtensionKeepsTemporaryFiles() {
        val fixture = Fixture()
        val stage = fixture.start()
        stage.children.remove("00000002.png")
        stage.put("00000001.png")
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 2) }
        assertEquals(2, stage.children.size)
        assertNull(fixture.target().findFile("12.cbz"))
    }

    @Test
    fun pauseAndRootSwitchKeepTaskIdentityAndFormat() {
        val fixture = Fixture()
        val stage = fixture.start(false)
        val resumed = fixture.files.prepare(12, 4, "two", true)
        assertTrue(stage === resumed)
        assertEquals("images", fixture.records.getValue(12).format)
        assertEquals("one", fixture.records.getValue(12).rootUri)
        fixture.files.finish(12, 2)
        assertEquals("doujinshi/12", fixture.records.getValue(12).actualPath)
        assertNotNull(fixture.target().findFile("00000001.jpg"))
        assertTrue(fixture.roots.getValue("two").children.isEmpty())
    }

    @Test
    fun providerNormalizedJpegIsRenamedAndCanRetryAfterRenameFailure() {
        val fixture = Fixture()
        val stage = fixture.start(false)
        stage.put("00000003.jpeg")
        val target = fixture.target()
        target.normalizeJpeg = true
        target.failRename = true
        repeat(2) {
            assertThrows(IOException::class.java) { fixture.files.finish(12, 3) }
            assertNull(target.findFile("00000003.jpg"))
            assertNotNull(stage.findFile("00000003.jpeg"))
        }
        target.failRename = false
        fixture.files.finish(12, 3)
        assertNotNull(target.findFile("00000003.jpeg"))
        assertTrue(fixture.files.verify(fixture.records.getValue(12)))
    }

    @Test
    fun retryScatteredJpegWithOldSafPlaceholderPreservesManifestAndOtherFiles() {
        val fixture = Fixture()
        val stage = fixture.start(false)
        stage.put("00000003.jpeg", byteArrayOf(1, 7, 3))
        fixture.target().failOutput = true
        assertThrows(IOException::class.java) { fixture.files.finish(12, 3) }
        val manifest = fixture.records.getValue(12).manifest
        val target = fixture.target()
        target.failOutput = false
        val alias = target.put("00000003.jpg", byteArrayOf(99))
        target.put("00000003 (1).jpg", byteArrayOf(42))
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 3) }
        assertTrue(alias.data.contentEquals(byteArrayOf(99)))
        alias.data = byteArrayOf()
        alias.failRename = true
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 3) }
        assertNotNull(stage.findFile("00000003.jpeg"))
        alias.failRename = false
        fixture.files.finish(12, 3)
        val record = fixture.records.getValue(12)
        assertEquals("complete", record.phase)
        assertEquals(manifest, record.manifest)
        assertTrue(fixture.files.verify(record))
        assertTrue(target.findFile("00000003.jpeg")!!.data.contentEquals(byteArrayOf(1, 7, 3)))
        assertNull(target.findFile("00000003.jpg"))
        assertTrue(target.findFile("00000003 (1).jpg")!!.data.contentEquals(byteArrayOf(42)))
    }

    @Test
    fun writtenTargetWithFailedDatabaseCommitCanResume() {
        val fixture = Fixture()
        val stage = fixture.start()
        fixture.commitFails = true
        assertThrows(IOException::class.java) { fixture.files.finish(12, 2) }
        assertEquals("publishing", fixture.records.getValue(12).phase)
        assertNotNull(stage.findFile("00000001.jpg"))
        val archive = fixture.target().findFile("12.cbz")!!.data.clone()
        fixture.commitFails = false
        fixture.files.finish(12, 2)
        assertTrue(archive.contentEquals(fixture.target().findFile("12.cbz")!!.data))
        assertTrue(fixture.files.verify(fixture.records.getValue(12)))
    }

    @Test
    fun spacePermissionAndCancellationFailuresRetainSource() {
        val fixture = Fixture()
        val stage = fixture.start()
        fixture.target().failOutput = true
        assertThrows(IOException::class.java) { fixture.files.finish(12, 2) }
        assertNotNull(stage.findFile("00000002.png"))
        assertFalse(fixture.records.getValue(12).phase == "complete")
        fixture.target().failOutput = false
        val root = fixture.roots.remove("one")!!
        assertThrows(IOException::class.java) { fixture.files.finish(12, 2) }
        fixture.roots["one"] = root
        assertThrows(InterruptedException::class.java) { fixture.files.finish(12, 2) { throw InterruptedException("Cancelled") } }
        fixture.files.finish(12, 2)
        assertTrue(fixture.files.verify(fixture.records.getValue(12)))
    }

    @Test
    fun missingUnreadableAndConflictingContentCannotComplete() {
        val fixture = Fixture()
        val stage = fixture.start()
        stage.children.remove("00000002.png")
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 2) }
        stage.put("00000002.png", byteArrayOf(0))
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 2) }
        stage.put("00000002.png")
        fixture.target().put("12.cbz", byteArrayOf(8))
        assertThrows(IllegalStateException::class.java) { fixture.files.finish(12, 2) }
        assertTrue(fixture.target().findFile("12.cbz")!!.data.contentEquals(byteArrayOf(8)))
    }

    @Test
    fun deletionRemovesEntireGalleryDirectoryAndProtectsOtherGalleries() {
        val fixture = Fixture()
        val category = fixture.roots.getValue("one").createDirectory("doujinshi")!!
        val directory = category.createDirectory("12")!!
        directory.createDirectory("12_000000_tmp")!!.put("unrelated.txt")
        val other = category.createDirectory("13")!!.also { it.put("00000001.jpg") }
        fixture.start(false)
        assertEquals("doujinshi/12/12_000001_tmp", fixture.records.getValue(12).tempPath)
        fixture.files.finish(12, 2)
        directory.put("notes.txt")
        assertTrue(fixture.files.deleteFiles(12))
        assertNull(category.findFile("12"))
        assertNotNull(other.findFile("00000001.jpg"))
        assertTrue(category.children.containsKey("13"))
        assertTrue(fixture.records.containsKey(12))
    }

    @Test
    fun scatteredPublicationRetriesAfterCommitFailureWithoutRemovingUnknownContent() {
        val fixture = Fixture()
        val stage = fixture.start(false)
        fixture.commitFails = true
        assertThrows(IOException::class.java) { fixture.files.finish(12, 2) }
        assertNotNull(stage.findFile("00000001.jpg"))
        fixture.target().put("notes.txt")
        fixture.commitFails = false
        fixture.files.finish(12, 2)
        assertTrue(fixture.files.verify(fixture.records.getValue(12)))
        fixture.target().put("12.cbz", byteArrayOf(9))
        fixture.files.deleteFiles(12)
        assertNull(fixture.roots.getValue("one").children.getValue("doujinshi").findFile("12"))
    }

    @Test
    fun foreignGalleryPathCannotBeReadOrDeleted() {
        val fixture = Fixture()
        fixture.start()
        fixture.records[12] = fixture.records.getValue(12).copy(dirname = "doujinshi/13")
        assertThrows(IllegalStateException::class.java) { fixture.files.deleteFiles(12) }
        assertThrows(IllegalStateException::class.java) { fixture.files.prepare(12, 2, "one", true) }
    }

    @Test
    fun failedRecursiveDeleteKeepsLocationForRetry() {
        val fixture = Fixture()
        fixture.start()
        fixture.files.finish(12, 2)
        val directory = fixture.target()
        directory.createDirectory("attachments")!!.put("notes.txt")
        directory.failDelete = true
        assertFalse(fixture.files.deleteFiles(12))
        assertTrue(fixture.records.containsKey(12))
        assertNotNull(fixture.roots.getValue("one").findFile("doujinshi"))
        directory.failDelete = false
        assertTrue(fixture.files.deleteFiles(12))
        assertTrue(fixture.records.containsKey(12))
        assertNull(fixture.roots.getValue("one").children.getValue("doujinshi").findFile("12"))
    }
}
