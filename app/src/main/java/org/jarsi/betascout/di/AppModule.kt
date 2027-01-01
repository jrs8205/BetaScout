package org.jarsi.betascout.di

import android.content.Context
import android.webkit.CookieManager
import androidx.room.Room
import androidx.work.WorkManager
import androidx.work.await
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.jarsi.betascout.data.betadb.CatalogService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jarsi.betascout.data.betadb.CatalogFiles
import org.jarsi.betascout.data.crowd.DiscoveryReporter
import org.jarsi.betascout.data.remote.CatalogTransport
import org.jarsi.betascout.data.betadb.CatalogProvider
import org.jarsi.betascout.data.scrape.BetaStatusScraper
import org.jarsi.betascout.data.scrape.HttpTestingPageSource
import org.jarsi.betascout.data.db.AppDatabase
import org.jarsi.betascout.data.db.BetaObservationDao
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.InstalledAppDao
import org.jarsi.betascout.data.db.UserBetaStatusDao
import org.jarsi.betascout.data.repo.DefaultAppRepository
import org.jarsi.betascout.data.scanner.AndroidInstalledPackagesSource
import org.jarsi.betascout.data.scanner.DefaultPackageScanner
import org.jarsi.betascout.data.scanner.PackageScanner
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.SignOutUseCase
import org.jarsi.betascout.work.BetaScanScheduler

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private const val SEED_ASSET = "beta_programs.json"

    @Provides
    @Singleton
    fun provideDiscoveryReporter(
        @ApplicationContext context: Context,
        settings: SettingsRepository,
        betaObservationDao: BetaObservationDao,
        transport: CatalogTransport,
    ): DiscoveryReporter = DiscoveryReporter(
        read = settings::destination,
        candidates = betaObservationDao::discoveries,
        installed = { pkg ->
            try {
                context.packageManager.getApplicationInfo(pkg, 0)
                true
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                false
            }
        },
        mark = settings::acknowledge,
        post = transport::post,
        io = Dispatchers.IO,
    )

    @Provides
    @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager =
        WorkManager.getInstance(context)

    @Provides
    fun provideSignOutUseCase(
        workManager: WorkManager,
        settings: SettingsRepository,
        repository: AppRepository,
    ): SignOutUseCase = SignOutUseCase(
        cancelScanWork = {
            workManager.cancelUniqueWork(BetaScanScheduler.MANUAL_WORK_NAME).await()
            workManager.cancelUniqueWork(BetaScanScheduler.WORK_NAME).await()
        },
        withScanLock = { repository.withScanLock(it) },
        clearObservations = repository::clearAllObservations,
        clearSession = settings::clearPlaySession,
        clearWebViewCookies = {
            val cookieManager = CookieManager.getInstance()
            // removeAllCookies is asynchronous; resume only once the cookie store
            // confirms the removal so a login opened right after sign-out cannot
            // capture the old session's cookies.
            suspendCancellableCoroutine { continuation ->
                cookieManager.removeAllCookies { continuation.resume(Unit) }
            }
            cookieManager.flush()
        },
        rescheduleBackgroundScans = { BetaScanScheduler.schedule(workManager, delayFirst = it) },
    )

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "betascout.db")
            .addMigrations(*org.jarsi.betascout.data.db.APP_MIGRATIONS)
            .build()

    @Provides
    fun provideInstalledAppDao(db: AppDatabase): InstalledAppDao = db.installedAppDao()

    @Provides
    fun provideBetaProgramDao(db: AppDatabase): BetaProgramDao = db.betaProgramDao()

    @Provides
    fun provideBetaObservationDao(db: AppDatabase): BetaObservationDao = db.betaObservationDao()

    @Provides
    fun provideUserBetaStatusDao(db: AppDatabase): UserBetaStatusDao = db.userBetaStatusDao()

    @Provides
    @Singleton
    fun providePackageScanner(@ApplicationContext context: Context): PackageScanner =
        DefaultPackageScanner(
            source = AndroidInstalledPackagesSource(context.packageManager),
            ownPackageName = context.packageName,
            clock = System::currentTimeMillis,
        )

    @Provides
    @Singleton
    fun provideTransport() = CatalogTransport()

    @Provides
    @Singleton
    fun provideCatalog(
        @ApplicationContext context: Context,
        dao: BetaProgramDao,
        transport: CatalogTransport,
    ) = CatalogProvider(
        dao, CatalogFiles(context.noBackupFilesDir, context.filesDir),
        { context.assets.open(SEED_ASSET).bufferedReader().use { it.readText() } },
        transport::fetch, android.os.SystemClock::elapsedRealtime,
    )

    @Provides
    @Singleton
    fun provideCatalogService(settings: SettingsRepository, provider: CatalogProvider) =
        CatalogService(settings, provider, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    @Provides
    @Singleton
    fun provideAppRepository(
        catalog: CatalogService,
        scanner: PackageScanner,
        installedAppDao: InstalledAppDao,
        betaProgramDao: BetaProgramDao,
        betaObservationDao: BetaObservationDao,
        userBetaStatusDao: UserBetaStatusDao,
        settings: SettingsRepository,
    ): AppRepository {
        return DefaultAppRepository(
            scanner = scanner,
            installedAppDao = installedAppDao,
            betaProgramDao = betaProgramDao,
            betaObservationDao = betaObservationDao,
            userBetaStatusDao = userBetaStatusDao,
            seeder = { catalog.refresh() },
            scraper = BetaStatusScraper(
                source = HttpTestingPageSource(),
                clock = System::currentTimeMillis,
            ),
            // distinctUntilChanged avoids re-decrypting the cookie and re-filtering the
            // whole observation list on every unrelated DataStore emission.
            currentAccountKey = settings.playSession.map { it?.accountKey }.distinctUntilChanged(),
            sessionIsCurrent = settings::holdsPlaySession,
            io = Dispatchers.IO,
            clock = System::currentTimeMillis,
            scanBlockedUntil = settings::readScanBlockedUntil,
            setScanBlockedUntil = settings::setScanBlockedUntil,
            scanTicket = settings::scanTicket,
        )
    }
}
