package com.ermao.library.shared.core.interop

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** Own both sides of each copy. No pinned pointer outlives the native call. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
object IosBinaryData {
    fun data(bytes: ByteArray): NSData {
        if (bytes.isEmpty()) return NSData()
        return bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.convert())
        }
    }

    @Throws(IllegalArgumentException::class)
    fun bytes(data: NSData): ByteArray {
        require(data.length <= Int.MAX_VALUE.toULong()) { "Input exceeds ByteArray capacity" }
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), data.bytes, data.length) }
        }
        return bytes
    }
}
