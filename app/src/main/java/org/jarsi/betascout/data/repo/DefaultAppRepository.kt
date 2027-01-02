package org.jarsi.betascout.data.repo

import java.io.IOException
import org.jarsi.betascout.domain.AddResult
import org.jarsi.betascout.domain.isPackageName
import org.jarsi.betascout.domain.isRelevantApp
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.delay
import org.jarsi.betascout.domain.CheckFeedback
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jarsi.betascout.data.db.BetaObservationDao
import org.jarsi.betascout.data.db.BetaObservationEntity
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.BetaProgramEntity
import org.jarsi.betascout.data.db.InstalledAppDao
import org.jarsi.betascout.data.db.InstalledAppEntity
import org.jarsi.betascout.data.db.UserBetaStatusDao
import org.jarsi.betascout.data.db.toDomain
import org.jarsi.betascout.data.db.toEntity
import org.jarsi.betascout.data.scanner.PackageScanner
import org.jarsi.betascout.data.scrape.BetaStatusScraper
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.localFailureText
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.domain.LiveBetaStatus
import org.jarsi.betascout.domain.ObservedMembership
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.domain.ScanCandidate
import org.jarsi.betascout.domain.ScanPolicy
import org.jarsi.betascout.domain.ScanEvent
import org.jarsi.betascout.domain.ScanSummary
import org.jarsi.betascout.domain.StatusTransition
import org.jarsi.betascout.domain.UserBetaState
import org.jarsi.betascout.domain.UserBetaStatusInfo

internal fun Mutex.trySingleCheck(order: Any, busy: () -> Unit): Boolean = synchronized(order) {
    tryLock().also { acquired -> if (!acquired) busy() }
}

class DefaultAppRepository(
    private val scanner: PackageScanner,
    private val installedAppDao: InstalledAppDao,
    private val betaProgramDao: BetaProgramDao,
    private val betaObservationDao: BetaObservationDao,
    private val userBetaStatusDao: UserBetaStatusDao,
    private val seeder: suspend () -> Unit,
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
    private val packages = Mutex()
    // Single-package reads never queue behind enumeration. Serialize only the
    // writes and overlay any newer facts on the in-flight full snapshot.
    private val mirrorWrites = Mutex()
    private var duringRead: MutableMap<String, InstalledAppEntity?>? = null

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
        unlock()
        scanTicket()
    }

    override suspend fun withScanLock(block: suspend () -> Unit) {
        scanMutex.lock()
        try {
            block()
        } finally {
            unlock()
        }
    }

    private fun unlock() = synchronized(lockOrder) {
        feedback.update { entries -> entries.filterValues { it.value != CheckFeedback.BUSY } }
        scanMutex.unlock()
    }

    private suspend fun sessionError(session: PlaySession): DataError? = try {
        if (sessionIsCurrent(session)) null else DataError.StaleSession()
    } catch (e: IOException) {
        DataError.UnreadableSession(e)
    }

    // A refused first check has no observation on which to display a failure.
    // Keep only transient UI feedback. A new watch never inherits it.
    private data class Feedback(val owner: String, val track: String, val value: CheckFeedback, val until: Long?)
    private val feedback = MutableStateFlow<Map<String, Feedback>>(emptyMap())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val liveFeedback = feedback.transformLatest { messages ->
        emit(messages)
        for (until in messages.values.mapNotNull { it.until }.distinct().sorted()) {
            delay(until - clock())
            emit(messages.filterValues { it.until == null || it.until > until })
        }
    }

    override fun observeApps(): Flow<List<AppBetaOverview>> = combine(
        installedAppDao.observeRows(),
        betaProgramDao.observeAll(),
        betaObservationDao.observeAll(),
        currentAccountKey, liveFeedback,
    ) { apps, programs, observations, accountKey, feedback ->
        buildOverviews(apps, programs, observations, accountKey, feedback)
    }

    override suspend fun getApps(): List<AppBetaOverview> = withContext(io) {
        buildOverviews(
            apps = installedAppDao.rows(),
            programs = betaProgramDao.getAll(),
            observations = betaObservationDao.getAll(),
            accountKey = currentAccountKey.first(),
        )
    }

    private fun buildOverviews(
        apps: List<org.jarsi.betascout.data.db.AppRow>,
        programs: List<BetaProgramEntity>,
        observations: List<BetaObservationEntity>,
        accountKey: String?,
        messages: Map<String, Feedback> = feedback.value,
    ): List<AppBetaOverview> {
        val programsByPkg = programs.associateBy { it.packageName }
        // Only the signed-in account's observations are surfaced; when signed out
        // (accountKey null) none are shown.
        val observationsByPkg = if (accountKey == null) {
            emptyMap()
        } else {
            observations.filter { it.accountKey == accountKey }.associateBy { it.packageName }
        }
        return apps.map { row ->
            AppBetaOverview(
                app = row.identity(),
                betaProgram = programsByPkg[row.pkg]?.toDomain(),
                userStatus = row.user?.toDomain(),
                observation = observationsByPkg[row.pkg]?.toDomain(),
                trackId = row.trackId,
                checkFeedback = messages[row.pkg]?.takeIf {
                    it.owner == accountKey && it.track == row.trackId && row.installation == null &&
                        (it.until == null || it.until > clock())
                }?.value,
            )
        }
    }

    override suspend fun ensureSeeded(): Result<Unit> = try {
        seeder()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(wrapLocal(e))
    }

    private suspend fun readPackages() {
        val changes = mutableMapOf<String, InstalledAppEntity?>()
        mirrorWrites.withLock { duringRead = changes }
        try {
            val snapshot = scanner.scan().associateTo(linkedMapOf()) { it.packageName to it.toEntity() }
            mirrorWrites.withLock {
                for ((pkg, row) in changes) {
                    if (row == null) snapshot.remove(pkg) else snapshot[pkg] = row
                }
                installedAppDao.reconcile(snapshot.values.toList())
            }
        } finally {
            withContext(NonCancellable) { mirrorWrites.withLock { duringRead = null } }
        }
    }

    private suspend fun <T> confirmPackage(pkg: String, write: suspend (InstalledAppEntity?) -> T): T {
        val current = scanner.lookup(pkg)?.toEntity()
        return mirrorWrites.withLock {
            write(current).also { duringRead?.put(pkg, current) }
        }
    }

    override suspend fun refreshApps(): Result<Unit> = runCatchingData(DataError::Scan) {
        packages.withLock { readPackages() }
    }

    override suspend fun inspect(pkg: String) = withContext(io) {
        confirmPackage(pkg) { installedAppDao.syncPackage(pkg, it) }
        installedAppDao.storedProgram(pkg)?.toDomain()
    }

    override suspend fun track(pkg: String, hint: String?): AddResult {
        if (!isPackageName(pkg) || pkg == org.jarsi.betascout.BuildConfig.APPLICATION_ID) return AddResult.FAILED
        var result = AddResult.FAILED
        runCatchingData(::wrapLocal) {
            result = confirmPackage(pkg) { installedAppDao.addChecked(pkg, hint, clock(), it) }
        }
        return result
    }

    override suspend fun setUserState(packageName: String, state: UserBetaState): Result<Unit> =
        updateStatus(packageName) { it.copy(state = state) }

    override fun history(owner: String, pkg: String) = betaObservationDao.events(owner, pkg).map { events ->
        events.map { row ->
            org.jarsi.betascout.domain.BetaEvent(row.observedAt,
                org.jarsi.betascout.domain.BetaChange.valueOf(row.kind), row.liveStatus, row.observedMembership)
        }
    }

    override suspend fun clearAllObservations(): Result<Unit> =
        runCatchingData(::wrapLocal) {
            betaObservationDao.clearAccountData()
            feedback.value = emptyMap()
        }

    private suspend fun failure(session: PlaySession, pkg: String, stop: org.jarsi.betascout.domain.ScanEnd?,
        reason: String, publish: () -> Unit = {}) = withContext(NonCancellable) {
        try {
            if (stop == org.jarsi.betascout.domain.ScanEnd.BLOCKED) {
                setScanBlockedUntil(clock() + BLOCK_COOLDOWN_MS)
            }
        } finally {
            betaObservationDao.stamp(session.accountKey, pkg, reason)
        }
        publish()
    }

    override suspend fun refreshBetaStatus(
        session: PlaySession,
        cap: Int?,
        force: Boolean,
        onEvent: (ScanEvent) -> Unit,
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
                val plan = installedAppDao.rows().filter { it.eligible }
                val targets = plan.map { it.identity() }
                val tracks = plan.associate { it.pkg to it.trackId }
                val observed = betaObservationDao.getAllForAccount(session.accountKey)
                    .associateBy { it.packageName }
                android.util.Log.d(TAG, "refreshBetaStatus: observed=${observed.size}")
                val candidates = targets.map { app ->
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
                val labels = targets.associate { it.packageName to it.label.ifBlank { it.packageName } }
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
                    shouldFetch = { pkg ->
                        val keep = installedAppDao.installation(pkg)?.toDomain()?.isRelevantApp ?:
                            (tracks[pkg] != null && installedAppDao.trackId(pkg) == tracks[pkg])
                        if (!keep) onEvent(ScanEvent.Page(pkg, PageResult.Skipped))
                        keep
                    },
                    onFailure = { pkg, stop, reason ->
                        failure(session, pkg, stop, reason) { onEvent(ScanEvent.Page(pkg, PageResult.Failed, stop)) }
                    },
                ) { observation ->
                    val pkg = observation.packageName
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        val committed = betaObservationDao.record(observation.toEntity())
                        feedback.update { it - pkg }
                        val transition = committed.previous?.takeIf { it != observation.liveStatus }
                            ?.let { StatusTransition(pkg, it, observation.liveStatus, tracks[pkg]) }
                        if (transition != null) transitions += transition
                        val page = PageResult.Stored(observation.liveStatus, observation.observedMembership, committed.change)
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
                val eligible = installedAppDao.rows().filter { it.eligible }.mapTo(hashSetOf()) { it.pkg }
                val accountObservations = betaObservationDao.getAllForAccount(session.accountKey)
                    .filter { it.packageName in eligible }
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
        val track = try {
            installedAppDao.trackId(packageName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Result.failure(DataError.Local(e))
        }
        fun report(value: CheckFeedback?, until: Long? = null) {
            if (track == null) return
            feedback.update { old ->
                if (value == null) old - packageName
                else old + (packageName to Feedback(session.accountKey, track, value, until))
            }
        }
        report(CheckFeedback.CHECKING)
        try {
            // Publish a refusal while the holder is still responsible for clearing it.
            if (!scanMutex.trySingleCheck(lockOrder) { report(CheckFeedback.BUSY) }) {
                return@withContext Result.failure(DataError.ScanInProgress())
            }
            val result = try {
                checkPage(session, packageName)
            } finally {
                unlock()
            }
            report(when (result.exceptionOrNull()) {
                null, is DataError.StaleSession, is DataError.NeedsLogin -> null
                is DataError.ScanBlocked -> CheckFeedback.BLOCKED
                else -> CheckFeedback.FAILED
            }, (result.exceptionOrNull() as? DataError.ScanBlocked)?.until)
            result
        } catch (e: CancellationException) {
            report(null)
            throw e
        }
    }

    private suspend fun checkPage(session: PlaySession, packageName: String): Result<Unit> {
        return try {
            checkNotBlocked()?.let { return Result.failure(it) }
            // The caller read its session before reaching the lock, and sign-out
            // (which cancels only the WorkManager scans) may have wiped or
            // replaced the account inside the lock meanwhile. Re-checked here so
            // a superseded session never fetches Google or writes a membership
            // row back for an account that is no longer signed in. By sign-in,
            // as in the full scan above.
            sessionError(session)?.let { return Result.failure(it) }
            val outcome = scraper.scrape(listOf(packageName), session,
                onFailure = { pkg, stop, reason -> failure(session, pkg, stop, reason) },
            ) { observation ->
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) { betaObservationDao.record(observation.toEntity()) }
            }
            if (outcome.needsLogin) {
                return Result.failure(DataError.NeedsLogin())
            }
            val failure = outcome.failures[packageName]
            if (failure != null) {
                return Result.failure(DataError.Local(Exception(failure)))
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(DataError.Local(e))
        }
    }

    override suspend fun setWatching(
        packageName: String,
        watching: Boolean,
        reminderIntervalDays: Int?,
    ): Result<Unit> = runCatchingData(::wrapLocal) {
        if (watching) confirmPackage(packageName) {
            installedAppDao.watch(packageName, true, reminderIntervalDays, clock(), it)
        } else {
            installedAppDao.watch(packageName, false, reminderIntervalDays, clock())
            feedback.update { it - packageName }
        }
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
