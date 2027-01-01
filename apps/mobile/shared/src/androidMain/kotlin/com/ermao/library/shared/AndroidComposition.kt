package com.ermao.library.shared

import android.content.Context
import com.ermao.library.shared.core.network.AndroidEncryptedCookieVault
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.application.DefaultMobileRuntime
import com.ermao.library.shared.modules.auth.application.VerifiedSessionRepository
import com.ermao.library.shared.modules.auth.infrastructure.KtorAuthGateway
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.infrastructure.KtorContentRepository
import com.ermao.library.shared.modules.personalsettings.PersonalSettingsRepository
import com.ermao.library.shared.modules.personalsettings.infrastructure.KtorPersonalSettingsRepository
import com.ermao.library.shared.modules.administrativesettings.AdministrativeSettingsRepository
import com.ermao.library.shared.modules.administrativesettings.infrastructure.KtorAdministrativeSettingsRepository
import com.ermao.library.shared.modules.servers.application.ServerProfileRepository
import com.ermao.library.shared.modules.servers.infrastructure.KtorServerProbe
import com.ermao.library.shared.modules.reader.application.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.application.ReaderPositionServerPort
import com.ermao.library.shared.modules.reader.application.PdfRangeServerPort
import com.ermao.library.shared.modules.reader.application.ReaderPdfTextPort
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderPdfTextPort
import com.ermao.library.shared.modules.reader.application.ComicPageServerPort
import com.ermao.library.shared.modules.reader.application.ReaderBootstrapGateway
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderBootstrapGateway
import com.ermao.library.shared.modules.audio.AudioMediaTransport
import com.ermao.library.shared.modules.audio.infrastructure.KtorAudioMediaTransport
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderPositionSyncPort
import com.ermao.library.shared.modules.reader.infrastructure.KtorPdfRangeServerPort
import com.ermao.library.shared.modules.reader.infrastructure.KtorComicPageServerPort
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderBookmarkSyncPort
import com.ermao.library.shared.modules.shelf.application.ShelfRepository
import com.ermao.library.shared.modules.shelf.infrastructure.KtorShelfRepository
import com.ermao.library.shared.modules.workmanagement.WorkManagementRepository
import com.ermao.library.shared.modules.workmanagement.KtorWorkManagementRepository
import com.ermao.library.shared.modules.servers.domain.ServerProfile

fun createAndroidMobileRuntime(
    context: Context,
    profileRepository: ServerProfileRepository,
    verifiedSessionRepository: VerifiedSessionRepository,
): MobileRuntime {
    val applicationContext = context.applicationContext
    val cookieVault = AndroidEncryptedCookieVault(applicationContext)
    val clients = ApiClientFactory(
        cookieVault = cookieVault,
        requestTimeoutMillis = 15_000,
        connectTimeoutMillis = 5_000,
    )
    return DefaultMobileRuntime(
        profileRepository = profileRepository,
        cookieVault = cookieVault,
        verifiedSessionRepository = verifiedSessionRepository,
        serverProbe = KtorServerProbe(clientProvider = clients::createProbe),
        authGateway = KtorAuthGateway(clients),
    )
}

fun createAndroidOfflineLibrary(context: Context) =
    com.ermao.library.shared.modules.offline.OfflineLibrary(
        context.noBackupFilesDir.resolve("mobile-catalog.sqlite").absolutePath,
        ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
    )

fun createAndroidContentRepository(context: Context): ContentRepository {
    val cookieVault = AndroidEncryptedCookieVault(context.applicationContext)
    return KtorContentRepository(
        clients = ApiClientFactory(cookieVault),
    )
}

fun createAndroidShelfRepository(context: Context): ShelfRepository =
    KtorShelfRepository(
        ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
    )

fun createAndroidShelfCatalogRepository(context: Context): com.ermao.library.shared.modules.shelf.ShelfCatalogRepository =
    com.ermao.library.shared.modules.shelf.infrastructure.KtorShelfCatalogRepository(
        ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
    )

fun createAndroidWorkManagementRepository(context: Context): WorkManagementRepository =
    KtorWorkManagementRepository(
        ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
    )

/** Independent personal-settings composition; authenticated cookies remain in encrypted storage. */
fun createAndroidPersonalSettingsRepository(context: Context): PersonalSettingsRepository {
    val cookieVault = AndroidEncryptedCookieVault(context.applicationContext)
    return KtorPersonalSettingsRepository(ApiClientFactory(cookieVault))
}

/** Native administrative settings use the authenticated Cookie vault and never route through Web UI. */
fun createAndroidAdministrativeSettingsRepository(context: Context): AdministrativeSettingsRepository {
    val cookieVault = AndroidEncryptedCookieVault(context.applicationContext)
    return KtorAdministrativeSettingsRepository(ApiClientFactory(cookieVault))
}

fun createAndroidReaderBootstrapGateway(context: Context): ReaderBootstrapGateway =
    KtorReaderBootstrapGateway(
        ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
    )

fun createAndroidAudioMediaTransport(
    context: Context,
    profile: ServerProfile,
): AudioMediaTransport = KtorAudioMediaTransport(
    profile,
    ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
)

fun createAndroidPdfRangeServerPort(
    context: Context,
    profile: ServerProfile,
): PdfRangeServerPort = KtorPdfRangeServerPort(
    profile,
    ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
)

fun createAndroidPdfTextPort(
    context: Context,
    profile: ServerProfile,
): ReaderPdfTextPort = KtorReaderPdfTextPort(
    profile,
    ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext))::create,
)

fun createAndroidComicPageServerPort(
    context: Context,
    profile: ServerProfile,
): ComicPageServerPort = KtorComicPageServerPort(
    profile,
    ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
)

fun createAndroidReaderPositionSyncPort(
    context: Context,
    profile: ServerProfile,
): ReaderPositionServerPort =
    KtorReaderPositionSyncPort(
        clients = ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
        profile = profile,
    )

fun createAndroidReaderBookmarkSyncPort(
    context: Context,
    profile: ServerProfile,
): ReaderBookmarkSyncPort =
    KtorReaderBookmarkSyncPort(
        clients = ApiClientFactory(AndroidEncryptedCookieVault(context.applicationContext)),
        profile = profile,
    )
