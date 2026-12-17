package com.ermao.library.shared.modules.auth.infrastructure

import com.ermao.library.shared.modules.auth.application.PairProof
import kotlin.io.encoding.Base64

internal expect fun secureProofBytes(): ByteArray
internal expect fun digestProof(bytes: ByteArray): ByteArray

internal fun newPairProof(): PairProof {
    val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val verifier = codec.encode(secureProofBytes())
    return PairProof(verifier, codec.encode(digestProof(verifier.encodeToByteArray())))
}
