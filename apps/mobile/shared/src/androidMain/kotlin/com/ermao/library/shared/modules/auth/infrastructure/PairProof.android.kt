package com.ermao.library.shared.modules.auth.infrastructure

import java.security.MessageDigest
import java.security.SecureRandom

internal actual fun secureProofBytes(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
internal actual fun digestProof(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
