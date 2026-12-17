package com.camflow.core.hardware

/**
 * Vendor-specific PTP/MTP camera timing quirks and USB mode recovery hints.
 * Per SKILL.md Playbook C: extend this registry instead of branching inside [UsbPtpEngine].
 */
data class CameraVendorProfile(
    val vendorId: Int,
    val name: String,
    val objectAddedDelayMs: Long,
    val pcRemoteHint: String,
) {
    companion object {
        val SONY = CameraVendorProfile(
            vendorId = 0x054C,
            name = "Sony",
            objectAddedDelayMs = 120L,
            pcRemoteHint = "Set USB Connection to PC Remote or MTP (disable Mass Storage).",
        )

        val CANON = CameraVendorProfile(
            vendorId = 0x04A9,
            name = "Canon",
            objectAddedDelayMs = 80L,
            pcRemoteHint = "Enable PTP / PC Connect mode and disable Wi-Fi lock.",
        )

        val NIKON = CameraVendorProfile(
            vendorId = 0x04B0,
            name = "Nikon",
            objectAddedDelayMs = 80L,
            pcRemoteHint = "Open Setup Menu -> USB -> select MTP/PTP (not Mass Storage).",
        )

        val FUJIFILM = CameraVendorProfile(
            vendorId = 0x04CB,
            name = "Fujifilm",
            objectAddedDelayMs = 150L,
            pcRemoteHint = "Open Connection Setting -> USB Mode -> USB Tether Shooting Auto / MTP.",
        )

        val GENERIC = CameraVendorProfile(
            vendorId = 0x0000,
            name = "Generic PTP Camera",
            objectAddedDelayMs = 100L,
            pcRemoteHint = "Switch camera USB mode from Mass Storage (MSC) to MTP / PTP / PC Remote.",
        )

        val ALL: List<CameraVendorProfile> = listOf(SONY, CANON, NIKON, FUJIFILM)

        fun fromVendorId(vendorId: Int): CameraVendorProfile =
            ALL.firstOrNull { it.vendorId == vendorId } ?: GENERIC
    }
}
