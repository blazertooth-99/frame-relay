package com.camflow.core.display

import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.UploadMode
import java.util.concurrent.atomic.AtomicLong
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DisplayStateBroadcasterTest {

    private val clock = AtomicLong(1_700_000_000_000L)

    private fun newBroadcaster(): DisplayStateBroadcaster =
        DisplayStateBroadcaster(nowMillis = { clock.addAndGet(100L) })

    private fun samplePhoto(
        id: Long = 1L,
        fileName: String = "DSC00001.JPG",
        uploadStatus: UploadStatus = UploadStatus.PENDING,
        localState: LocalStorageState = LocalStorageState.LOCAL_FULL,
        isStarred: Boolean = false,
        driveFileUrl: String? = null,
        exifJson: String? = """{"cameraModel":"ILCE-7M4","focalLength":"50mm","aperture":"f/1.8","shutterSpeed":"1/250s","iso":"400"}""",
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = 10L,
        fileName = fileName,
        captureDateKey = "2026-04-17",
        localFullPath = "/tmp/originals/$fileName",
        thumbPath = "/tmp/thumbs/$fileName",
        fullFileSizeBytes = 2_048_000L,
        thumbFileSizeBytes = 40_960L,
        exifJson = exifJson,
        uploadStatus = uploadStatus,
        localState = localState,
        isStarred = isStarred,
        driveFileUrl = driveFileUrl,
    )

    @Test
    fun `auto all mode pushes immediately on capture with GENERATING then updates to READY on upload`() {
        val broadcaster = newBroadcaster()
        broadcaster.applySettings(AppSettings(uploadMode = UploadMode.AUTO_SOOC, offlineTetherMode = false))
        assertEquals(DisplaySyncMode.AUTO_ALL, broadcaster.state.value.syncMode)

        val captured = samplePhoto(id = 42L, uploadStatus = UploadStatus.PENDING)
        broadcaster.onPhotoCaptured(captured)

        val afterCapture = broadcaster.state.value
        assertNotNull(afterCapture.photo)
        assertEquals(42L, afterCapture.photo?.photoId)
        assertTrue(afterCapture.showQrPanel)
        assertEquals(DisplayQrStatus.GENERATING, afterCapture.qrStatus)
        assertNull(afterCapture.photo?.driveFileUrl)

        val uploaded = captured.copy(
            uploadStatus = UploadStatus.UPLOADED,
            driveFileId = "drv_42",
            driveFileUrl = "https://drive.google.com/file/d/drv_42/view",
        )
        broadcaster.onPhotoUploaded(uploaded)

        val afterUpload = broadcaster.state.value
        assertEquals(42L, afterUpload.photo?.photoId)
        assertTrue(afterUpload.showQrPanel)
        assertEquals(DisplayQrStatus.READY, afterUpload.qrStatus)
        assertEquals("https://drive.google.com/file/d/drv_42/view", afterUpload.photo?.driveFileUrl)

        broadcaster.applySettings(AppSettings(uploadMode = UploadMode.AUTO_PRESET, offlineTetherMode = false))
        assertEquals(DisplaySyncMode.AUTO_ALL, broadcaster.state.value.syncMode)
    }

    @Test
    fun `photoVersion stays stable when upload completes so imageUrl does not bust browser cache`() {
        val broadcaster = newBroadcaster()
        val captured = samplePhoto(id = 42L, uploadStatus = UploadStatus.PENDING)
        broadcaster.onPhotoCaptured(captured)

        val captureState = broadcaster.state.value
        val captureJson = DisplayJsonCodec.encodeState(captureState)
        assertEquals(1L, captureState.photoVersion)
        assertTrue(captureJson.contains(""""imageUrl":"/api/photo/42?v=1""""))
        assertTrue(captureJson.contains(""""qrSvgUrl":null"""))

        val uploaded = captured.copy(
            uploadStatus = UploadStatus.UPLOADED,
            driveFileId = "drv_42",
            driveFileUrl = "https://drive.google.com/file/d/drv_42/view",
        )
        broadcaster.onPhotoUploaded(uploaded)

        val uploadState = broadcaster.state.value
        val uploadJson = DisplayJsonCodec.encodeState(uploadState)
        assertEquals(captureState.photoVersion, uploadState.photoVersion)
        assertTrue(uploadState.updatedAtMillis > captureState.updatedAtMillis)
        assertTrue(uploadJson.contains(""""imageUrl":"/api/photo/42?v=1""""))
        assertTrue(uploadJson.contains(""""qrSvgUrl":"/api/qr/42?v=${uploadState.updatedAtMillis}""""))

        // Pushing a new photo increments photoVersion
        broadcaster.onPhotoCaptured(samplePhoto(id = 43L, fileName = "DSC00043.JPG"))
        assertEquals(2L, broadcaster.state.value.photoVersion)
    }

    @Test
    fun `setOfflineMode and applySettings are no-ops when effective state is unchanged`() {
        val broadcaster = newBroadcaster()
        val initialTimestamp = broadcaster.state.value.updatedAtMillis

        broadcaster.setOfflineMode(false)
        assertEquals(initialTimestamp, broadcaster.state.value.updatedAtMillis)

        broadcaster.applySettings(AppSettings(uploadMode = UploadMode.AUTO_SOOC, offlineTetherMode = false))
        assertEquals(initialTimestamp, broadcaster.state.value.updatedAtMillis)

        broadcaster.setOfflineMode(true)
        val offlineTimestamp = broadcaster.state.value.updatedAtMillis
        assertTrue(offlineTimestamp > initialTimestamp)

        broadcaster.setOfflineMode(true)
        assertEquals(offlineTimestamp, broadcaster.state.value.updatedAtMillis)

        broadcaster.applySettings(AppSettings(uploadMode = UploadMode.AUTO_PRESET, offlineTetherMode = true))
        assertEquals(offlineTimestamp, broadcaster.state.value.updatedAtMillis)
    }

    @Test
    fun `upload failure transitions displayed photo QR status to ERROR`() {
        val broadcaster = newBroadcaster()
        val photo = samplePhoto(id = 88L, uploadStatus = UploadStatus.UPLOADING)
        broadcaster.onPhotoCaptured(photo)
        assertEquals(DisplayQrStatus.GENERATING, broadcaster.state.value.qrStatus)

        broadcaster.onPhotoUpdated(photo.copy(uploadStatus = UploadStatus.FAILED, lastError = "HTTP 503"))
        assertEquals(DisplayQrStatus.ERROR, broadcaster.state.value.qrStatus)
        assertTrue(broadcaster.state.value.showQrPanel)
    }

    @Test
    fun `offline tether mode hides QR panel while keeping photo visible and restores READY when back online`() {
        val broadcaster = newBroadcaster()
        broadcaster.setOfflineMode(true)

        val photo = samplePhoto(
            id = 7L,
            uploadStatus = UploadStatus.UPLOADED,
            driveFileUrl = "https://drive.google.com/file/d/drv_7/view",
        )
        broadcaster.onPhotoCaptured(photo)

        val offlineState = broadcaster.state.value
        assertEquals(7L, offlineState.photo?.photoId)
        assertTrue(offlineState.offlineMode)
        assertFalse(offlineState.showQrPanel)
        assertEquals(DisplayQrStatus.HIDDEN_OFFLINE, offlineState.qrStatus)

        broadcaster.setOfflineMode(false)

        val onlineState = broadcaster.state.value
        assertEquals(7L, onlineState.photo?.photoId)
        assertFalse(onlineState.offlineMode)
        assertTrue(onlineState.showQrPanel)
        assertEquals(DisplayQrStatus.READY, onlineState.qrStatus)
    }

    @Test
    fun `manual only mode ignores auto capture but pushes on explicit push or approval and updates only current photo`() {
        val broadcaster = newBroadcaster()
        broadcaster.applySettings(AppSettings(uploadMode = UploadMode.MANUAL_QUICK_EDIT))
        assertEquals(DisplaySyncMode.MANUAL_ONLY, broadcaster.state.value.syncMode)

        val first = samplePhoto(id = 1L, uploadStatus = UploadStatus.UNREVIEWED)
        val second = samplePhoto(id = 2L, uploadStatus = UploadStatus.PENDING)

        broadcaster.onPhotoCaptured(first)
        assertNull(broadcaster.state.value.photo)

        broadcaster.onPhotoUploaded(
            second.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileUrl = "https://drive.google.com/file/d/drv_2/view",
            ),
        )
        assertNull(broadcaster.state.value.photo)

        broadcaster.pushPhotoToDisplay(first)
        assertEquals(1L, broadcaster.state.value.photo?.photoId)
        assertEquals(DisplayQrStatus.GENERATING, broadcaster.state.value.qrStatus)

        broadcaster.onPhotoApprovedForUpload(second)
        assertEquals(2L, broadcaster.state.value.photo?.photoId)

        broadcaster.onPhotoUploaded(
            second.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileUrl = "https://drive.google.com/file/d/drv_2/view",
            ),
        )
        assertEquals(2L, broadcaster.state.value.photo?.photoId)
        assertEquals(DisplayQrStatus.READY, broadcaster.state.value.qrStatus)
    }

    @Test
    fun `starred only mode ignores unstarred capture and upload while pushing starred photos`() {
        val broadcaster = newBroadcaster()
        broadcaster.setSyncMode(DisplaySyncMode.STARRED_ONLY)

        val unstarred = samplePhoto(id = 10L, isStarred = false)
        val starred = samplePhoto(id = 11L, isStarred = true)

        broadcaster.onPhotoCaptured(unstarred)
        assertNull(broadcaster.state.value.photo)

        broadcaster.onPhotoUploaded(
            unstarred.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileUrl = "https://drive.google.com/file/d/drv_10/view",
            ),
        )
        assertNull(broadcaster.state.value.photo)

        broadcaster.onPhotoStarred(starred)
        assertEquals(11L, broadcaster.state.value.photo?.photoId)
        assertEquals(DisplayQrStatus.GENERATING, broadcaster.state.value.qrStatus)

        broadcaster.onPhotoUploaded(
            unstarred.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileUrl = "https://drive.google.com/file/d/drv_10/view",
            ),
        )
        assertEquals(11L, broadcaster.state.value.photo?.photoId)
    }

    @Test
    fun `trashing or rejecting currently displayed photo clears display back to idle`() {
        val broadcaster = newBroadcaster()
        val photo = samplePhoto(id = 55L, uploadStatus = UploadStatus.PENDING)
        broadcaster.onPhotoCaptured(photo)
        assertEquals(55L, broadcaster.state.value.photo?.photoId)

        broadcaster.onPhotoUpdated(photo.copy(localState = LocalStorageState.LOCAL_TRASH))
        assertNull(broadcaster.state.value.photo)

        broadcaster.pushPhotoToDisplay(photo)
        assertEquals(55L, broadcaster.state.value.photo?.photoId)

        broadcaster.onPhotoUpdated(photo.copy(uploadStatus = UploadStatus.REJECTED))
        assertNull(broadcaster.state.value.photo)
    }

    @Test
    fun `DisplayJsonCodec rejects malformed exifJson payloads safely and falls back to null`() {
        val malformedPayloads = listOf(
            "{broken}",
            "{[}]}",
            """{"a":}""",
            """{"a":"\x"}""",
            """{"a":"\u123"}""",
            """{"a":1,}""",
            """[1,2,3]""",
            """{"a":1} trailing""",
        )

        for (badExif in malformedPayloads) {
            assertFalse(DisplayJsonCodec.isValidJsonObject(badExif), "Expected invalid JSON: $badExif")
            val json = DisplayJsonCodec.encodeState(
                DisplayFrameState(
                    photo = DisplayedPhoto(
                        photoId = 5L,
                        fileName = "BAD.JPG",
                        captureDateKey = "2026-04-17",
                        uploadStatus = UploadStatus.PENDING,
                        isStarred = false,
                        driveFileUrl = null,
                        exifJson = badExif,
                        localFullPath = "/tmp/bad.jpg",
                        thumbPath = null,
                    ),
                    photoVersion = 1L,
                    updatedAtMillis = 100L,
                ),
            )
            assertTrue(json.contains(""""exif":null"""), "Expected exif:null for $badExif, got $json")
        }

        val validExif = """{"cameraModel":"Sony \u03B17IV","iso":400,"nested":{"ok":true,"arr":[1,-2.5e3,null,false]}}"""
        assertTrue(DisplayJsonCodec.isValidJsonObject(validExif))
    }

    @Test
    fun `DisplayJsonCodec escapes special characters hides qrSvgUrl when generating or offline and emits crisp SVG`() {
        val photo = DisplayedPhoto(
            photoId = 99L,
            fileName = """SHOT "A" \01.JPG""",
            captureDateKey = "2026-04-17",
            uploadStatus = UploadStatus.UPLOADED,
            isStarred = true,
            driveFileUrl = "https://drive.google.com/file/d/abc123/view",
            exifJson = """{"cameraModel":"Sony \"A7IV\"","iso":"800"}""",
            localFullPath = "/tmp/a.jpg",
            thumbPath = "/tmp/t.jpg",
        )

        val readyJson = DisplayJsonCodec.encodeState(
            DisplayFrameState(
                photo = photo,
                offlineMode = false,
                syncMode = DisplaySyncMode.AUTO_ALL,
                showQrPanel = true,
                qrStatus = DisplayQrStatus.READY,
                photoVersion = 7L,
                updatedAtMillis = 123456L,
            ),
        )
        assertTrue(readyJson.contains(""""type":"display_state""""))
        assertTrue(readyJson.contains(""""state":"PHOTO""""))
        assertTrue(readyJson.contains(""""fileName":"SHOT \"A\" \\01.JPG""""))
        assertTrue(readyJson.contains(""""imageUrl":"/api/photo/99?v=7""""))
        assertTrue(readyJson.contains(""""qrSvgUrl":"/api/qr/99?v=123456""""))
        assertTrue(readyJson.contains(""""driveFileUrl":"https://drive.google.com/file/d/abc123/view""""))
        assertTrue(readyJson.contains(""""exif":{"cameraModel":"Sony \"A7IV\"","iso":"800"}"""))

        val generatingJson = DisplayJsonCodec.encodeState(
            DisplayFrameState(
                photo = photo.copy(uploadStatus = UploadStatus.PENDING, driveFileUrl = null),
                offlineMode = false,
                showQrPanel = true,
                qrStatus = DisplayQrStatus.GENERATING,
                photoVersion = 7L,
                updatedAtMillis = 123457L,
            ),
        )
        assertTrue(generatingJson.contains(""""qrSvgUrl":null"""))
        assertTrue(generatingJson.contains(""""driveFileUrl":null"""))

        val offlineJson = DisplayJsonCodec.encodeState(
            DisplayFrameState(
                photo = photo,
                offlineMode = true,
                showQrPanel = false,
                qrStatus = DisplayQrStatus.HIDDEN_OFFLINE,
                photoVersion = 7L,
                updatedAtMillis = 123458L,
            ),
        )
        assertTrue(offlineJson.contains(""""showQrPanel":false"""))
        assertTrue(offlineJson.contains(""""qrSvgUrl":null"""))
        assertTrue(offlineJson.contains(""""driveFileUrl":null"""))

        val svg = DisplayJsonCodec.encodeQrSvg("https://drive.google.com/file/d/abc123/view")
        assertTrue(svg.startsWith("<svg "))
        assertTrue(svg.contains("""fill="#FFFFFF""""))
        assertTrue(svg.contains("""fill="#09090B""""))
        assertTrue(svg.contains("""shape-rendering="crispEdges""""))
        assertTrue(svg.endsWith("</svg>"))

        // Verify HDMI layout ratio and color invariants
        assertEquals(0.65f, HdmiPresentationManager.PHOTO_WEIGHT)
        assertEquals(0.35f, HdmiPresentationManager.QR_WEIGHT)
        assertEquals(0xFFFFFFFF.toInt(), HdmiPresentationManager.QR_BG_COLOR)
        assertEquals(0xFF18181B.toInt(), HdmiPresentationManager.DARK_BG_COLOR)
    }
}
