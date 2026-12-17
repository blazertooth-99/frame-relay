package com.camflow.core.hardware

/**
 * ISO 15740 / PIMA 15740 Picture Transfer Protocol (PTP) and USB class constants.
 * Pure JVM constants with zero Android framework dependencies.
 */
object PtpConstants {
    const val HEADER_SIZE: Int = 12

    // Container types
    const val TYPE_COMMAND: Int = 1
    const val TYPE_DATA: Int = 2
    const val TYPE_RESPONSE: Int = 3
    const val TYPE_EVENT: Int = 4

    // Operation codes
    const val OP_OPEN_SESSION: Int = 0x1002
    const val OP_CLOSE_SESSION: Int = 0x1003
    const val OP_GET_OBJECT_INFO: Int = 0x1008
    const val OP_GET_OBJECT: Int = 0x1009

    // Event codes
    const val EVENT_OBJECT_ADDED: Int = 0x4002

    // Response codes
    const val RESP_OK: Int = 0x2001
    const val RESP_SESSION_ALREADY_OPEN: Int = 0x201E

    // Object format codes
    const val FORMAT_EXIF_JPEG: Int = 0x3801
    const val FORMAT_JFIF: Int = 0x3808

    // USB interface classes
    const val USB_CLASS_STILL_IMAGE: Int = 6
    const val USB_CLASS_MASS_STORAGE: Int = 8
}
