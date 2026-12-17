package com.camflow.core.hardware

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class PtpObjectInfo(
    val objectHandle: Int,
    val objectFormat: Int,
    val compressedSize: Long,
    val fileName: String,
)

/**
 * Pure JVM little-endian PTP container encoder/decoder (zero Android imports).
 */
object PtpPacketCodec {
    private const val OBJECT_INFO_FORMAT_OFFSET = 4
    private const val OBJECT_INFO_COMPRESSED_SIZE_OFFSET = 8
    private const val OBJECT_INFO_FILENAME_OFFSET = 52
    private const val OBJECT_INFO_MIN_SIZE = PtpConstants.HEADER_SIZE + OBJECT_INFO_FILENAME_OFFSET + 1

    fun encodeCommand(opcode: Int, transactionId: Int, vararg params: Int): ByteArray {
        val totalLength = PtpConstants.HEADER_SIZE + params.size * 4
        val buffer = ByteBuffer.allocate(totalLength).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(totalLength)
        buffer.putShort(PtpConstants.TYPE_COMMAND.toShort())
        buffer.putShort(opcode.toShort())
        buffer.putInt(transactionId)
        for (param in params) {
            buffer.putInt(param)
        }
        return buffer.array()
    }

    fun decodeContainerLength(bytes: ByteArray): Int? {
        if (bytes.size < 4) return null
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
    }

    fun decodeContainerType(bytes: ByteArray): Int? {
        if (bytes.size < PtpConstants.HEADER_SIZE) return null
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt() and 0xFFFF
    }

    fun decodeResponseCode(bytes: ByteArray): Int? {
        if (bytes.size < PtpConstants.HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = buffer.getShort(4).toInt() and 0xFFFF
        if (type != PtpConstants.TYPE_RESPONSE) return null
        return buffer.getShort(6).toInt() and 0xFFFF
    }

    fun decodeObjectAddedHandle(eventBytes: ByteArray): Int? {
        if (eventBytes.size < PtpConstants.HEADER_SIZE + 4) return null
        val buffer = ByteBuffer.wrap(eventBytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = buffer.getShort(4).toInt() and 0xFFFF
        val code = buffer.getShort(6).toInt() and 0xFFFF
        if (type != PtpConstants.TYPE_EVENT || code != PtpConstants.EVENT_OBJECT_ADDED) {
            return null
        }
        return buffer.getInt(PtpConstants.HEADER_SIZE)
    }

    fun decodeObjectInfo(objectHandle: Int, dataContainerBytes: ByteArray): PtpObjectInfo? {
        if (dataContainerBytes.size < OBJECT_INFO_MIN_SIZE) return null
        val buffer = ByteBuffer.wrap(dataContainerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = buffer.getShort(4).toInt() and 0xFFFF
        if (type != PtpConstants.TYPE_DATA) return null

        val payloadStart = PtpConstants.HEADER_SIZE
        val objectFormat = buffer.getShort(payloadStart + OBJECT_INFO_FORMAT_OFFSET).toInt() and 0xFFFF
        val compressedSize =
            buffer.getInt(payloadStart + OBJECT_INFO_COMPRESSED_SIZE_OFFSET).toLong() and 0xFFFF_FFFFL

        val numChars = dataContainerBytes[payloadStart + OBJECT_INFO_FILENAME_OFFSET].toInt() and 0xFF
        val stringStart = payloadStart + OBJECT_INFO_FILENAME_OFFSET + 1
        val stringByteLen = numChars * 2
        if (stringStart + stringByteLen > dataContainerBytes.size) return null

        val fileName = if (numChars == 0) {
            ""
        } else {
            String(dataContainerBytes, stringStart, stringByteLen, Charsets.UTF_16LE)
                .trimEnd('\u0000')
        }

        return PtpObjectInfo(
            objectHandle = objectHandle,
            objectFormat = objectFormat,
            compressedSize = compressedSize,
            fileName = fileName,
        )
    }

    fun extractDataPayload(dataContainerBytes: ByteArray): ByteArray? {
        if (dataContainerBytes.size < PtpConstants.HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(dataContainerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = buffer.getShort(4).toInt() and 0xFFFF
        if (type != PtpConstants.TYPE_DATA) return null
        val declaredLength = buffer.getInt(0)
        val endIndex = if (declaredLength in PtpConstants.HEADER_SIZE..dataContainerBytes.size) {
            declaredLength
        } else {
            dataContainerBytes.size
        }
        return dataContainerBytes.copyOfRange(PtpConstants.HEADER_SIZE, endIndex)
    }
}
