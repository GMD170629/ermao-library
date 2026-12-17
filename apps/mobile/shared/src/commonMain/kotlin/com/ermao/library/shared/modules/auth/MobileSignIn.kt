package com.ermao.library.shared.modules.auth

import com.ermao.library.shared.modules.auth.application.PhoneInvitation

/** Scanner preflight uses the same parser as sign-in. A match is not authorization. */
fun isMobileInvitation(text: String): Boolean = PhoneInvitation.parse(text) != null

/** Inputs from the native scanner, photo picker, paste button or FN Connect form. */
class MobileSignInRequest(
    val invitation: String,
    val deviceName: String,
    val fnosAddress: String,
    val addressOnly: Boolean,
    val preferLocal: Boolean,
)

/** Not a data class: never render cookies in a debug description. */
class FnosWebSession(val baseUrl: String, internal val cookies: String)

fun interface PairingObserver {
    fun onCode(code: String)
}
