package com.camflow.core.data.storage

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EventStorageManagerTest {

    private lateinit var photoDao: PhotoDao
    private lateinit var eventDao: EventDao
    private var vacuumCalled = false
    private lateinit var manager: EventStorageManager

    @BeforeEach
    fun setUp() {
        photoDao = mockk(relaxed = true)
        eventDao = mockk(relaxed = true)
        vacuumCalled = false
        manager = EventStorageManager(
            photoDao = photoDao,
            eventDao = eventDao,
            ioDispatcher = Dispatchers.Unconfined,
            runInTransaction = { block -> block() },
            runClearAndVacuum = { vacuumCalled = true },
        )
    }

    @Test
    fun `selectDeletableByDate skips kept pinned, thumb only, trash, and active uploads`() = runTest {
        val event = EventFolderEntity(id = 1L, name = "Wedding", isLocked = false)
        coEvery { eventDao.getById(1L) } returns event
        coEvery { photoDao.getByCaptureDateKey(1L, "2026-12-17") } returns listOf(
            photo(id = 1, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 2, uploadStatus = UploadStatus.UNREVIEWED, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 3, uploadStatus = UploadStatus.REJECTED, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 4, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED),
            photo(id = 5, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.THUMB_ONLY),
            photo(id = 6, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_TRASH),
            photo(id = 7, uploadStatus = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 8, uploadStatus = UploadStatus.UPLOADING, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 9, uploadStatus = UploadStatus.FAILED, localState = LocalStorageState.LOCAL_FULL),
        )

        val deletable = manager.selectDeletableByDate(eventId = 1L, dateKey = "2026-12-17")

        assertEquals(listOf(1L, 2L, 3L), deletable.map { it.id })
    }

    @Test
    fun `selectDeletableByDate returns empty list when event is locked`() = runTest {
        coEvery { eventDao.getById(1L) } returns EventFolderEntity(id = 1L, name = "Locked", isLocked = true)

        val deletable = manager.selectDeletableByDate(eventId = 1L, dateKey = "2026-12-17")

        assertTrue(deletable.isEmpty())
    }

    @Test
    fun `moveToTrashSafe enforces pinned, active upload, and locked event immunity`() = runTest {
        val now = 1_700_000_000_000L
        coEvery { eventDao.getById(1L) } returns EventFolderEntity(id = 1L, name = "Unlocked", isLocked = false)
        coEvery { eventDao.getById(2L) } returns EventFolderEntity(id = 2L, name = "Locked", isLocked = true)
        coEvery { photoDao.getByIds(any()) } returns listOf(
            photo(id = 10, eventId = 1L, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 11, eventId = 1L, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED),
            photo(id = 12, eventId = 1L, uploadStatus = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 13, eventId = 1L, uploadStatus = UploadStatus.UPLOADING, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 14, eventId = 1L, uploadStatus = UploadStatus.FAILED, localState = LocalStorageState.LOCAL_FULL),
            photo(id = 15, eventId = 2L, uploadStatus = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
        )

        val result = manager.moveToTrashSafe(listOf(10, 11, 12, 13, 14, 15), nowMillis = now)

        assertEquals(listOf(10L), result.movedIds)
        assertEquals(listOf(11L, 12L, 13L, 14L, 15L), result.skippedIds)
        coVerify(exactly = 1) { photoDao.moveToTrash(listOf(10L), now) }
    }

    @Test
    fun `purgeTrashOlderThan24h converts uploaded to thumb only preserving thumb and drive url, deletes non-uploaded`(
        @TempDir tempDir: Path,
    ) = runTest {
        val now = 2_000_000_000_000L
        val expectedCutoff = now - EventStorageManager.TRASH_RETENTION_MILLIS

        val uploadedFull = File(tempDir.toFile(), "uploaded_full.jpg").apply { writeBytes(ByteArray(1024)) }
        val uploadedThumb = File(tempDir.toFile(), "uploaded_thumb.jpg").apply { writeBytes(ByteArray(128)) }
        val rejectedFull = File(tempDir.toFile(), "rejected_full.jpg").apply { writeBytes(ByteArray(2048)) }
        val rejectedThumb = File(tempDir.toFile(), "rejected_thumb.jpg").apply { writeBytes(ByteArray(256)) }

        coEvery { photoDao.getExpiredTrash(expectedCutoff) } returns listOf(
            photo(
                id = 100,
                uploadStatus = UploadStatus.UPLOADED,
                localState = LocalStorageState.LOCAL_TRASH,
                localFullPath = uploadedFull.absolutePath,
                thumbPath = uploadedThumb.absolutePath,
                fullFileSizeBytes = 1024L,
                thumbFileSizeBytes = 128L,
                driveFileUrl = "https://drive.google.com/file/d/abc/view",
                trashedAtMillis = expectedCutoff - 1_000L,
            ),
            photo(
                id = 101,
                uploadStatus = UploadStatus.REJECTED,
                localState = LocalStorageState.LOCAL_TRASH,
                localFullPath = rejectedFull.absolutePath,
                thumbPath = rejectedThumb.absolutePath,
                fullFileSizeBytes = 2048L,
                thumbFileSizeBytes = 256L,
                driveFileUrl = null,
                trashedAtMillis = expectedCutoff - 5_000L,
            ),
        )

        val result = manager.purgeTrashOlderThan24h(nowMillis = now)

        assertEquals(listOf(100L), result.convertedToThumbOnlyIds)
        assertEquals(listOf(101L), result.deletedRecordIds)
        assertEquals(1024L + 2048L + 256L, result.freedBytes)

        assertFalse(uploadedFull.exists(), "Uploaded full JPG should be deleted from disk")
        assertTrue(uploadedThumb.exists(), "Uploaded thumbnail MUST be preserved for THUMB_ONLY gallery & QR")
        assertFalse(rejectedFull.exists(), "Non-uploaded full JPG should be deleted from disk")
        assertFalse(rejectedThumb.exists(), "Non-uploaded thumbnail should be deleted from disk")

        coVerify(exactly = 1) { photoDao.convertToThumbOnly(100L) }
        coVerify(exactly = 1) { photoDao.deleteById(101L) }
    }

    @Test
    fun `freedBytes only increments when physical file deletion succeeds`() = runTest {
        val failingDeleterManager = EventStorageManager(
            photoDao = photoDao,
            eventDao = eventDao,
            ioDispatcher = Dispatchers.Unconfined,
            deletePhysicalFile = { false },
        )
        coEvery { eventDao.getById(1L) } returns EventFolderEntity(id = 1L, name = "Open", isLocked = false)
        coEvery { photoDao.getUploadedLocalFullNewestFirst() } returns listOf(
            photo(id = 1, eventId = 1L, fullFileSizeBytes = 500L),
        )
        coEvery { photoDao.getTrashItems() } returns listOf(
            photo(id = 2, eventId = 1L, uploadStatus = UploadStatus.REJECTED, localState = LocalStorageState.LOCAL_TRASH, fullFileSizeBytes = 900L, thumbFileSizeBytes = 50L),
        )

        val cleanResult = failingDeleterManager.cleanUploadedToThumbOnly(keepLastN = 0)
        val emptyResult = failingDeleterManager.emptyTrashNow()

        assertEquals(0L, cleanResult.freedBytes)
        assertEquals(0L, emptyResult.freedBytes)
    }

    @Test
    fun `cleanUploadedToThumbOnly keeps newest N and skips locked events`(
        @TempDir tempDir: Path,
    ) = runTest {
        coEvery { eventDao.getById(1L) } returns EventFolderEntity(id = 1L, name = "Open", isLocked = false)
        coEvery { eventDao.getById(2L) } returns EventFolderEntity(id = 2L, name = "Locked", isLocked = true)

        val full1 = File(tempDir.toFile(), "f1.jpg").apply { writeBytes(ByteArray(500)) }
        val full2 = File(tempDir.toFile(), "f2.jpg").apply { writeBytes(ByteArray(500)) }
        val full3 = File(tempDir.toFile(), "f3.jpg").apply { writeBytes(ByteArray(500)) }
        val thumb3 = File(tempDir.toFile(), "t3.jpg").apply { writeBytes(ByteArray(64)) }
        val lockedFull = File(tempDir.toFile(), "locked.jpg").apply { writeBytes(ByteArray(500)) }

        coEvery { photoDao.getUploadedLocalFullNewestFirst() } returns listOf(
            photo(id = 1, eventId = 1L, uploadStatus = UploadStatus.UPLOADED, localFullPath = full1.absolutePath, fullFileSizeBytes = 500L),
            photo(id = 2, eventId = 1L, uploadStatus = UploadStatus.UPLOADED, localFullPath = full2.absolutePath, fullFileSizeBytes = 500L),
            photo(id = 3, eventId = 1L, uploadStatus = UploadStatus.UPLOADED, localFullPath = full3.absolutePath, thumbPath = thumb3.absolutePath, fullFileSizeBytes = 500L),
            photo(id = 4, eventId = 2L, uploadStatus = UploadStatus.UPLOADED, localFullPath = lockedFull.absolutePath, fullFileSizeBytes = 500L),
        )

        val result = manager.cleanUploadedToThumbOnly(keepLastN = 2)

        assertEquals(listOf(3L), result.convertedToThumbOnlyIds)
        assertEquals(500L, result.freedBytes)
        assertTrue(full1.exists())
        assertTrue(full2.exists())
        assertFalse(full3.exists())
        assertTrue(thumb3.exists())
        assertTrue(lockedFull.exists(), "Locked event file must not be deleted")
        coVerify(exactly = 1) { photoDao.convertToThumbOnly(3L) }
    }

    @Test
    fun `deleteEventFolder refuses locked event and active uploads`() = runTest {
        coEvery { eventDao.getById(1L) } returns EventFolderEntity(id = 1L, name = "Locked", isLocked = true)
        val lockedResult = manager.deleteEventFolder(1L)
        assertTrue(lockedResult.isFailure)

        coEvery { eventDao.getById(2L) } returns EventFolderEntity(id = 2L, name = "Busy", isLocked = false)
        coEvery { photoDao.countActiveUploadsForEvent(2L) } returns 2
        val busyResult = manager.deleteEventFolder(2L)
        assertTrue(busyResult.isFailure)
    }

    @Test
    fun `deleteEventFolder commits DB transaction before deleting physical files`(
        @TempDir tempDir: Path,
    ) = runTest {
        val fullFile = File(tempDir.toFile(), "ev_full.jpg").apply { writeBytes(ByteArray(512)) }
        val thumbFile = File(tempDir.toFile(), "ev_thumb.jpg").apply { writeBytes(ByteArray(64)) }

        coEvery { eventDao.getById(3L) } returns EventFolderEntity(id = 3L, name = "FailedTx", isLocked = false)
        coEvery { photoDao.countActiveUploadsForEvent(3L) } returns 0
        coEvery { photoDao.getByEventId(3L) } returns listOf(
            photo(id = 30, eventId = 3L, localFullPath = fullFile.absolutePath, thumbPath = thumbFile.absolutePath),
        )

        val throwingTxManager = EventStorageManager(
            photoDao = photoDao,
            eventDao = eventDao,
            ioDispatcher = Dispatchers.Unconfined,
            runInTransaction = { throw IllegalStateException("DB write failed") },
        )

        assertThrows(IllegalStateException::class.java) {
            runTest { throwingTxManager.deleteEventFolder(3L) }
        }
        assertTrue(fullFile.exists(), "Full file MUST remain intact when DB transaction throws")
        assertTrue(thumbFile.exists(), "Thumb file MUST remain intact when DB transaction throws")

        val successResult = manager.deleteEventFolder(3L)
        assertTrue(successResult.isSuccess)
        assertEquals(1, successResult.getOrNull())
        assertFalse(fullFile.exists())
        assertFalse(thumbFile.exists())
    }

    @Test
    fun `resetAndVacuumDb refuses while upload worker is active and succeeds when idle`() = runTest {
        val refusedByArg = manager.resetAndVacuumDb(activeUploadingCount = 1)
        assertTrue(refusedByArg.isFailure)
        assertTrue(refusedByArg.exceptionOrNull() is IllegalStateException)
        assertFalse(vacuumCalled)

        coEvery { photoDao.countByUploadStatus(UploadStatus.UPLOADING) } returns 1
        val refusedByDb = manager.resetAndVacuumDb(activeUploadingCount = 0)
        assertTrue(refusedByDb.isFailure)
        assertFalse(vacuumCalled)

        coEvery { photoDao.countByUploadStatus(UploadStatus.UPLOADING) } returns 0
        val ok = manager.resetAndVacuumDb(activeUploadingCount = 0)
        assertTrue(ok.isSuccess)
        assertTrue(vacuumCalled)
    }

    private fun photo(
        id: Long,
        eventId: Long = 1L,
        captureDateKey: String = "2026-12-17",
        uploadStatus: UploadStatus = UploadStatus.UPLOADED,
        localState: LocalStorageState = LocalStorageState.LOCAL_FULL,
        localFullPath: String? = "/data/camflow/$id.jpg",
        thumbPath: String? = "/cache/camflow/${id}_thumb.jpg",
        fullFileSizeBytes: Long = 1_500_000L,
        thumbFileSizeBytes: Long = 40_000L,
        driveFileUrl: String? = "https://drive.google.com/file/d/$id/view",
        trashedAtMillis: Long? = null,
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = eventId,
        fileName = "DSC_$id.JPG",
        captureDateKey = captureDateKey,
        localFullPath = localFullPath,
        thumbPath = thumbPath,
        fullFileSizeBytes = fullFileSizeBytes,
        thumbFileSizeBytes = thumbFileSizeBytes,
        uploadStatus = uploadStatus,
        localState = localState,
        driveFileUrl = driveFileUrl,
        trashedAtMillis = trashedAtMillis,
        createdAtMillis = 1_700_000_000_000L + id,
    )
}
