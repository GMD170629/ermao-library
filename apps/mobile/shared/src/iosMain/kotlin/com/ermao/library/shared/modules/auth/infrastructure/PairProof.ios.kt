@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.ermao.library.shared.modules.auth.infrastructure

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

internal actual fun secureProofBytes(): ByteArray = ByteArray(32).also { bytes ->
    bytes.usePinned {
        check(SecRandomCopyBytes(kSecRandomDefault, bytes.size.convert(), it.addressOf(0)) == errSecSuccess)
    }
}

internal actual fun digestProof(bytes: ByteArray): ByteArray = ByteArray(32).also { digest ->
    bytes.usePinned { input ->
        digest.usePinned { output ->
            CC_SHA256(input.addressOf(0), bytes.size.convert(), output.addressOf(0).reinterpret())
        }
    }
}
