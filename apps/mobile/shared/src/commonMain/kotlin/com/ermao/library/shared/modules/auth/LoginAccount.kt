package com.ermao.library.shared.modules.auth

const val MIN_NEW_PASSWORD_LENGTH = 6

/** Count Unicode code points, including supplementary characters, once each. */
fun isValidNewAccount(value: String): Boolean {
    val normalized = value.trim().lowercase()
    return normalized.count { !it.isLowSurrogate() } in 1..16
}
