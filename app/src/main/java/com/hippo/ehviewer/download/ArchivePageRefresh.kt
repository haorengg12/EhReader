/* Copyright 2026 haorengg12. Licensed under GPL-3.0-or-later. */
package com.hippo.ehviewer.download

/** SAF 不能原地替换 ZIP 条目。保留旧包直到新包验证并提交清单，以主库清单决定中断后的恢复方向。 */
internal class ArchivePageRefresh(private val directory: GalleryFile, gid: Long) {
    private val name = "$gid.cbz"
    private val backupName = "$name.refresh-bak"
    private val pendingName = "$name.refresh-part"

    private fun file(name: String): GalleryFile? = directory.findFile(name)?.also {
        check(it.name == name && !it.isDirectory && !it.isSymbolicLink) { "Invalid archive refresh file" }
    }

    private fun create(name: String): GalleryFile = checkNotNull(directory.createFile(name)).also {
        check(it.name == name && !it.isDirectory && !it.isSymbolicLink) { "Cannot create $name" }
    }

    private fun matches(archive: GalleryFile, expected: Map<String, String>) = archive.openInputStream().use(GalleryArchive::manifest) == expected

    private fun restoreCover(archive: GalleryFile, expected: Map<String, String>) {
        val first = expected.entries.first()
        val thumb = file(".thumb") ?: create(".thumb")
        if (runCatching { thumb.openInputStream().use(GalleryArchive::digest) }.getOrNull() == first.value) return
        thumb.openOutputStream().use { out ->
            check(GalleryArchive.copyPage(archive.openInputStream(), first.key, out, first.value)) { "Missing cover page" }
        }
        check(thumb.openInputStream().use(GalleryArchive::digest) == first.value) { "Cannot update gallery cover" }
    }

    fun recover(manifest: () -> Map<String, String>) {
        file(pendingName)?.delete()
        val backup = file(backupName) ?: return
        val expected = manifest()
        val current = file(name)
        if (current != null && runCatching { matches(current, expected) }.getOrDefault(false)) {
            restoreCover(current, expected)
            backup.delete()
        } else {
            check(matches(backup, expected)) { "Neither archive matches the saved manifest" }
            restoreCover(backup, expected)
            if (current != null) check(current.delete()) { "Cannot discard uncommitted archive" }
            check(backup.renameTo(name) && backup.name == name) { "Cannot restore previous archive" }
        }
    }

    fun replace(old: Map<String, String>, index: Int, newName: String, page: GalleryFile, onPageReady: () -> Unit, save: (Map<String, String>) -> Unit) {
        val names = old.keys.toList()
        require(index in names.indices)
        require(DownloadLayout.pagePattern.matches(newName) && newName.substringBefore('.').toInt() == index + 1)
        check(file(backupName) == null) { "Previous archive backup is still in use" }
        val digest = page.openInputStream().use(GalleryArchive::digest)
        val updated = names.mapIndexed { i, entry -> if (i == index) newName to digest else entry to old.getValue(entry) }.toMap()
        GalleryArchive.validateNames(updated.keys.toList())
        val original = checkNotNull(file(name)) { "Missing completed archive" }
        file(pendingName)?.let { check(it.delete()) { "Cannot discard interrupted refresh" } }
        val pending = create(pendingName)
        try {
            // 新页已通过校验，先交给阅读器。此后即使翻页或关闭阅读器也完成本次换包。
            onPageReady()
            original.openInputStream().use { input ->
                pending.openOutputStream().use { GalleryArchive.replacePage(input, it, names, index, newName, page) }
            }
            check(matches(pending, updated)) { "Refreshed archive verification failed" }
            check(original.renameTo(backupName) && original.name == backupName) { "Cannot preserve old archive" }
            try {
                check(pending.renameTo(name) && pending.name == name) { "Cannot publish refreshed archive" }
                if (index == 0) restoreCover(pending, updated)
                save(updated)
            } catch (failure: Exception) {
                runCatching { recover { old } }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            original.delete()
        } finally {
            if (pending.name == pendingName) pending.delete()
        }
    }
}
