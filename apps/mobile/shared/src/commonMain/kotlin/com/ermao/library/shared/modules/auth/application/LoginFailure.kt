package com.ermao.library.shared.modules.auth.application

import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind

internal fun AppError.certificateRejected() =
    kind == AppErrorKind.TlsFailure && code in setOf("TLS_FAILURE", "FNOS_CERTIFICATE_FAILED")

internal fun AppError.pairingReason(): String = when (code) {
    "PAIR_INVALID", "PAIR_CLOSED", "PAIR_EXPIRED" -> "PAIR_EXPIRED"
    "SESSION_CHECK_FAILED" -> "PAIR_SESSION_FAILED"
    else -> loginReason().let { if (it == "LOGIN_FAILED") "PAIR_FAILED" else it }
}

internal fun AppError.loginReason(): String {
    if (code == "FNOS_UNEXPECTED_PAGE") return "FNOS_CONNECTION_FAILED"
    if (code == "FNOS_CERTIFICATE_FAILED") return "FNOS_TLS_FAILURE"
    if (code.startsWith("PAIR_") || code.startsWith("FNOS_")) return code
    return when (code) {
        "ACCOUNT_DISABLED", "SERVER_NOT_INITIALIZED", "LOGIN_USER_CHANGED", "INVALID_SERVER_ADDRESS",
        "SESSION_CHECK_FAILED", "LOGIN_SERVER_CHANGED", "SERVER_ALREADY_SAVED", "INVALID_CREDENTIALS" -> code
        "COOKIE_SESSION_REQUIRED", "READER_V5_REQUIRED", "BOOK_RESOURCE_ASSET_REQUIRED",
        "MOBILE_DOWNLOADS_REQUIRED" -> "FEATURE_UNAVAILABLE"
        else -> when (kind) {
            AppErrorKind.StorageFailure -> "STORAGE_FAILURE"
            AppErrorKind.RateLimited -> "RATE_LIMITED"
            AppErrorKind.Forbidden -> "ACCESS_DENIED"
            AppErrorKind.TlsFailure -> "TLS_FAILURE"
            AppErrorKind.InvalidRequest, AppErrorKind.Validation, AppErrorKind.Conflict -> "LOGIN_FAILED"
            else -> "CONNECTION_FAILED"
        }
    }
}
