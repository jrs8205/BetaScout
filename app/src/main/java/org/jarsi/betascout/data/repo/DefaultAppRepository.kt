package org.jarsi.betascout.data.repo

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jarsi.betascout.domain.ScanTarget
import org.jarsi.betascout.domain.PageResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jarsi.betascout.data.betadb.BetaSeeder
import org.jarsi.betascout.data.db.BetaObservationDao
import org.jarsi.betascout.data.db.BetaObservationEntity
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.BetaProgramEntity
import org.jarsi.betascout.data.db.InstalledAppDao
import org.jarsi.betascout.data.db.InstalledAppEntity
import org.jarsi.betascout.data.db.UserBetaStatusDao
import org.jarsi.betascout.data.db.UserBetaStatusEntity
import org.jarsi.betascout.data.db.toDomain
import org.jarsi.betascout.data.db.toEntity
import org.jarsi.betascout.data.scanner.PackageScanner
import org.jarsi.betascout.data.scrape.BetaStatusScraper
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.localFailureText
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.domain.LiveBetaStatus
import org.jarsi.betascout.domain.isRelevantApp
import org.jarsi.betascout.domain.ObservedMembership
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.domain.ScanCandidate
import org.jarsi.betascout.domain.ScanPolicy
import org.jarsi.betascout.domain.ScanEvent
import org.jarsi.betascout.domain.ScanProgress
import org.jarsi.betascout.domain.ScanSummary
import org.jarsi.betascout.domain.StatusTransition
import org.jarsi.betascout.domain.UserBetaState
import org.jarsi.betascout.domain.UserBetaStatusInfo

class DefaultAppRepository(
    private val scanner: PackageScanner,
    private val installedAppDao: InstalledAppDao,
    private val betaProgramDao: BetaProgramDao,
    private val betaObservationDao: BetaObservationDao,
    private val userBetaStatusDao: UserBetaStatusDao,
    private val seeder: BetaSeeder,
    private val scraper: BetaStatusScraper,
    private val currentAccountKey: Flow<String?>,
    /** Whether a session is still the signed-in one: that very sign-in, not
     *  only that account (the settings store's check in the app). */
    private val sessionIsCurrent: suspend (PlaySession) -> Boolean,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    /** Persisted Google-block cooldown (epoch millis), or null when not blocked.
     *  Injected as lambdas so this class stays free of the settings store. */
    private val scanBlockedUntil: suspend () -> Long? = { null },
    private val setScanBlockedUntil: suspend (Long) -> Unit = {},
    /** Hands out the tickets that put scan events in order (the settings
     *  store's sequence in the app). */
    private val scanTicket: () -> Long = { 0L },
    private val logFailure: (String) -> Unit = { android.util.Log.w(TAG, "Batch scan failed: $it") },
) : AppRepository {

    /** The manual and the periodic worker share this singleton; a single scan lock
     *  prevents interleaved Google requests (doubled rate-limit exposure) and two
     *  runs racing over the same observations and last-scan summary. */
    private val scanMutex = Mutex()

    private val _scanRunning = MutableStateFlow(false)
    override val scanRunning: StateFlow<Boolean> = _scanRunning.asStateFlow()

    /** Makes "the lock was refused" / "the lock was let go", and the ticket
     *  that says when, one step. Without it a refused run could be told of the
     *  refusal, and the run that held the lock could finish and take its ticket,
     *  before the refused one got round to taking its own: the refusal would
     *  then count as the later event and outlive the scan that answered it. */
    private val lockOrder = Any()

    /** Takes the scan lock; or, if it is held, returns the ticket of this
     *  refusal — taken while the lock is still held by the other. */
    private fun takeScanLock(): Long? = synchronized(lockOrder) {
        if (scanMutex.tryLock()) null else scanTicket()
    }

    /** Lets go of the scan lock and returns the ticket of that moment. */
    private fun releaseScanLock(): Long = synchronized(lockOrder) {
        scanMutex.unlock()
        scanTicket()
    }

    override suspend fun withScanLock(block: suspend () -> Unit) {
        scanMutex.withLock { block() }
    }

    private suspend fun sessionError(session: PlaySession): DataError? = try {
        if (sessionIsCurrent(session)) null else DataError.StaleSession()
    } catch (e: IOException) {
        DataError.UnreadableSession(e)
    }

    override fun observeApps(): Flow<List<AppBetaOverview>> = combine(
        installedAppDao.observeAll(),
        betaProgramDao.observeAll(),
        betaObservationDao.observeAll(),
        userBetaStatusDao.observeAll(),
        currentAccountKey,
    ) { apps, programs, observations, statuses, accountKey ->
        buildOverviews(apps, programs, observations, statuses, accountKey)
    }

    override suspend fun getApps(): List<AppBetaOverview> = withContext(io) {
        buildOverviews(
            apps = installedAppDao.getAll(),
            programs = betaProgramDao.getAll(),
            observations = betaObservationDao.getAll(),
            statuses = userBetaStatusDao.getAll(),
            accountKey = currentAccountKey.first(),
        )
    }

    private fun buildOverviews(
        apps: List<InstalledAppEntity>,
        programs: List<BetaProgramEntity>,
        observations: List<BetaObservationEntity>,
        statuses: List<UserBetaStatusEntity>,
        accountKey: String?,
    ): List<AppBetaOverview> {
        val programsByPkg = programs.associateBy { it.packageName }
        // Only the signed-in account's observations are surfaced; when signed out
        // (accountKey null) none are shown.
        val observationsByPkg = if (accountKey == null) {
            emptyMap()
        } else {
            observations.filter { it.accountKey == accountKey }.associateBy { it.packageName }
        }
        val statusesByPkg = statuses.associateBy { it.packageName }
        return apps.map { app ->
            AppBetaOverview(
                app = app.toDomain(),
                betaProgram = programsByPkg[app.packageName]?.toDomain(),
                userStatus = statusesByPkg[app.packageName]?.toDomain(),
                observation = observationsByPkg[app.packageName]?.toDomain(),
            )
        }
    }

    override suspend fun ensureSeeded(): Result<Unit> = runCatchingData(::wrapLocal) {
        seeder.seed()
    }

    override suspend fun refreshApps(): Result<Unit> = runCatchingData(DataError::Scan) {
        val scanned = scanner.scan()
        installedAppDao.replaceAll(scanned.map { it.toEntity() })
    }

    override suspend fun setUserState(packageName: String, state: UserBetaState): Result<Unit> =
        updateStatus(packageName) { it.copy(state = state) }

    override suspend fun clearAllObservations(): Result<Unit> =
        runCatchingData(::wrapLocal) {
            betaObservationDao.deleteAll()
        }

    override suspend fun refreshBetaStatus(
        session: PlaySession,
        cap: Int?,
        force: Boolean,
        onEvent: (ScanEvent) -> Unit,
        onProgress: suspend (ScanProgress) -> Unit,
    ): Result<ScanSummary> = withContext(io) {
        // tryLock, not lock(): a scan queued behind a long manual run would re-hit
        // Google right after it finishes. The loser is rejected instead — the
        // periodic worker skips its slot and a manual tap gets told in the UI.
        takeScanLock()?.let { refusedAt ->
            return@withContext Result.failure(DataError.ScanInProgress(refusedAt))
        }
        var releasedAt = 0L
        val run = try {
            try {
                checkNotBlocked()?.let { return@withContext Result.failure(it) }
                // The caller read its session before reaching the lock. Sign-out
                // wipes the account inside this lock, and a run enqueued just
                // after sign-out cancelled the scans (a pull-to-refresh whose
                // list refresh ended at that moment) gets here only once the
                // wipe is through. Re-checked before anything is fetched or
                // written, as the single re-check below does: a superseded
                // session must not put observations back for an account that
                // is no longer signed in. The sign-in is checked, not just the
                // account: a run that read its session before the same account
                // signed in again would otherwise fetch with the old cookies,
                // and hold this lock while the scan the new sign-in starts is
                // turned away.
                sessionError(session)?.let { return@withContext Result.failure(it) }
                _scanRunning.value = true
                onEvent(ScanEvent.Admitted)
                android.util.Log.d(TAG, "refreshBetaStatus: start force=$force")
                // One-shot suspend queries, NOT observeAll().first(): a flow's initial
                // emission can be lost to an invalidation-tracker race, after which
                // first() suspends forever because nothing rewrites these tables.
                val installed = installedAppDao.getAll().map { it.toDomain() }
                    .filter { it.isRelevantApp }
                android.util.Log.d(TAG, "refreshBetaStatus: installed=${installed.size}")
                val observed = betaObservationDao.getAllForAccount(session.accountKey)
                    .associateBy { it.packageName }
                android.util.Log.d(TAG, "refreshBetaStatus: observed=${observed.size}")
                val candidates = installed.map { app ->
                    val previous = observed[app.packageName]
                    ScanCandidate(
                        packageName = app.packageName,
                        lastStatus = previous?.liveStatus ?: LiveBetaStatus.UNKNOWN,
                        checkedAt = previous?.checkedAt,
                    )
                }
                val due = ScanPolicy
                    .selectDue(candidates, clock(), cap = cap ?: candidates.size, ignoreTtl = force)
                    .map { it.packageName }
                android.util.Log.d(TAG, "refreshBetaStatus: due=${due.size} $due")
                val labels = installed.associate { it.packageName to it.label.ifBlank { it.packageName } }
                onEvent(ScanEvent.Plan(due.map { ScanTarget(it, labels.getValue(it)) }))
                // Persisted per page, not per run: a cancelled or dying run keeps
                // everything checked so far, and the next incremental scan continues
                // from the remainder. A transition only exists where a previous
                // observation is overwritten; a first sighting is not a change and
                // must not fire notifications.
                val transitions = mutableListOf<StatusTransition>()
                val outcome = scraper.scrape(
                    due,
                    session,
                    onProgress = { index, total, packageName ->
                        onProgress(ScanProgress(index, total, labels[packageName] ?: packageName))
                    },
                    onFailure = { pkg, stop -> onEvent(ScanEvent.Page(pkg, PageResult.Failed, stop)) },
                ) { observation ->
                    val pkg = observation.packageName
                    val transition = observed[pkg]?.liveStatus?.takeIf { it != observation.liveStatus }
                        ?.let { StatusTransition(pkg, it, observation.liveStatus) }
                    currentCoroutineContext().ensureActive()
                    // Cancellation must not separate an accepted write from its row and slot transition.
                    withContext(NonCancellable) {
                        betaObservationDao.upsert(observation.toEntity())
                        if (transition != null) transitions += transition
                        val page = PageResult.Stored(observation.liveStatus, observation.observedMembership)
                        onEvent(ScanEvent.Page(pkg, page, transition = transition))
                    }
                    currentCoroutineContext().ensureActive()
                }
                if (outcome.needsLogin) onEvent(ScanEvent.Expired)
                onEvent(ScanEvent.Sealed)
                android.util.Log.d(
                    TAG,
                    "refreshBetaStatus: scraped=${outcome.observations.size} needsLogin=${outcome.needsLogin}",
                )
                if (outcome.blocked) {
                    // Google throttled/blocked mid-run: freeze every scan entry point
                    // for the cooldown so a retry cannot slam the account straight
                    // back into the block. The pages already checked are kept.
                    withContext(NonCancellable) { setScanBlockedUntil(clock() + BLOCK_COOLDOWN_MS) }
                }
                // Stamp the failure reason onto the app's existing observation so the
                // detail view can explain a stale status. Its checkedAt is left untouched,
                // keeping the observation stale so the next run retries it. Never-observed
                // packages get no placeholder row — absence already retries them first.
                outcome.failures.forEach { (packageName, reason) ->
                    betaObservationDao.get(session.accountKey, packageName)?.let { previous ->
                        betaObservationDao.upsert(previous.copy(lastError = reason))
                    }
                }
                val accountObservations = betaObservationDao.getAllForAccount(session.accountKey)
                Result.success(
                    ScanSummary(
                        checked = outcome.observations.size,
                        joined = accountObservations
                            .count { it.observedMembership == ObservedMembership.JOINED },
                        notJoined = accountObservations
                            .count { it.observedMembership == ObservedMembership.NOT_JOINED },
                        needsLogin = outcome.needsLogin,
                        noProgram = accountObservations
                            .count { it.liveStatus == LiveBetaStatus.NO_PROGRAM },
                        failures = outcome.failures,
                        transitions = transitions,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure(localFailureText(e))
                Result.failure(DataError.Local(e))
            }
        } finally {
            _scanRunning.value = false
            releasedAt = releaseScanLock()
        }
        // Whoever records this run is told when it ended: at the release of
        // the lock, not whenever its caller gets to look.
        run.fold(
            onSuccess = { Result.success(it.copy(ticket = releasedAt)) },
            onFailure = { e ->
                Result.failure(if (e is DataError.Local) DataError.Local(e.cause ?: e, releasedAt) else e)
            },
        )
    }

    /** Shares the scan lock with full runs but deliberately does NOT flip
     *  [scanRunning]: this is a sub-second, detail-screen-local re-check, and
     *  raising the global flag would flash the scan UI on the other screens. */
    override suspend fun refreshSingleBetaStatus(
        session: PlaySession,
        packageName: String,
    ): Result<Unit> = withContext(io) {
        if (!scanMutex.tryLock()) return@withContext Result.failure(DataError.ScanInProgress())
        try {
            try {
                checkNotBlocked()?.let { return@withContext Result.failure(it) }
                // The caller read its session before reaching the lock, and sign-out
                // (which cancels only the WorkManager scans) may have wiped or
                // replaced the account inside the lock meanwhile. Re-checked here so
                // a superseded session never fetches Google or writes a membership
                // row back for an account that is no longer signed in. By sign-in,
                // as in the full scan above.
                sessionError(session)?.let { return@withContext Result.failure(it) }
                val outcome = scraper.scrape(listOf(packageName), session) { observation ->
                    betaObservationDao.upsert(observation.toEntity())
                }
                if (outcome.blocked) {
                    setScanBlockedUntil(clock() + BLOCK_COOLDOWN_MS)
                }
                if (outcome.needsLogin) {
                    return@withContext Result.failure(DataError.NeedsLogin())
                }
                val failure = outcome.failures[packageName]
                if (failure != null) {
                    // Same policy as the batch scan: a failed fetch keeps the previous
                    // status but stamps the reason so the detail view can explain it.
                    betaObservationDao.get(session.accountKey, packageName)?.let { previous ->
                        betaObservationDao.upsert(previous.copy(lastError = failure))
                    }
                    return@withContext Result.failure(DataError.Local(Exception(failure)))
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(DataError.Local(e))
            }
        } finally {
            scanMutex.unlock()
        }
    }

    override suspend fun setWatching(
        packageName: String,
        watching: Boolean,
        reminderIntervalDays: Int?,
    ): Result<Unit> = updateStatus(packageName) {
        it.copy(
            watching = watching,
            reminderIntervalDays = reminderIntervalDays ?: it.reminderIntervalDays,
            // Turning the watch on (also back on after a pause) restarts the reminder
            // clock so the first reminder arrives a full interval later, not
            // immediately. Interval changes while watching keep the running clock.
            lastRemindedAt = if (watching && !it.watching) clock() else it.lastRemindedAt,
        )
    }

    override suspend fun setUserNote(packageName: String, note: String?): Result<Unit> =
        updateStatus(packageName) { it.copy(userNote = note) }

    override suspend fun markCheckedNow(packageName: String): Result<Unit> =
        updateStatus(packageName) { it.copy(lastCheckedByUser = clock()) }

    override suspend fun markReminded(packageNames: List<String>): Result<Unit> =
        runCatchingData(::wrapLocal) {
            userBetaStatusDao.markReminded(packageNames, clock())
        }

    private suspend fun updateStatus(
        packageName: String,
        transform: (UserBetaStatusInfo) -> UserBetaStatusInfo,
    ): Result<Unit> = runCatchingData(::wrapLocal) {
        userBetaStatusDao.edit(packageName, transform)
    }

    private fun wrapLocal(cause: Throwable): DataError = DataError.Local(cause)

    private suspend fun runCatchingData(
        wrap: (Throwable) -> DataError,
        block: suspend () -> Unit,
    ): Result<Unit> = withContext(io) {
        try {
            block()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DataError) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(wrap(e))
        }
    }

    /** Returns the active Google-block error, or null when scanning is allowed. */
    private suspend fun checkNotBlocked(): DataError.ScanBlocked? {
        val until = scanBlockedUntil() ?: return null
        return if (until > clock()) DataError.ScanBlocked(until, scanTicket()) else null
    }

    private companion object {
        const val TAG = "BetaScout"

        /** How long every scan entry point stays frozen after a 429/403. */
        const val BLOCK_COOLDOWN_MS = 60 * 60 * 1_000L
    }
}
