package org.jarsi.betascout.data.repo

import org.jarsi.betascout.domain.project
import org.jarsi.betascout.data.db.AppRow
import org.jarsi.betascout.data.db.TrackedAppEntity
import org.jarsi.betascout.data.db.BetaEventEntity
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.jarsi.betascout.data.settings.FlakyStore
import org.jarsi.betascout.data.settings.SessionCookieCipher
import org.jarsi.betascout.data.settings.SessionPrefs
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.ui.appdetail.AppDetailViewModel
import org.jarsi.betascout.ui.appdetail.CheckStatusError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.data.betadb.BetaSeedParser
import org.jarsi.betascout.data.betadb.BetaSeeder
import org.jarsi.betascout.data.betadb.CatalogSnapshot
import org.jarsi.betascout.data.db.BetaObservationDao
import org.jarsi.betascout.data.db.BetaObservationEntity
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.BetaProgramEntity
import org.jarsi.betascout.data.db.InstalledAppDao
import org.jarsi.betascout.data.db.InstalledAppEntity
import org.jarsi.betascout.data.db.UserBetaStatusDao
import org.jarsi.betascout.data.db.UserBetaStatusEntity
import org.jarsi.betascout.data.scanner.PackageScanner
import org.jarsi.betascout.data.scrape.BetaStatusScraper
import org.jarsi.betascout.data.scrape.FetchedPage
import org.jarsi.betascout.data.scrape.HttpStatusException
import org.jarsi.betascout.data.scrape.TestingPageSource
import org.jarsi.betascout.data.scrape.TestingPageParser
import org.jarsi.betascout.data.scrape.TestingPageResult
import org.jarsi.betascout.domain.BetaSource
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.domain.InstalledAppInfo
import org.jarsi.betascout.domain.KnownBetaStatus
import org.jarsi.betascout.domain.LiveBetaStatus
import org.jarsi.betascout.domain.ObservedMembership
import org.jarsi.betascout.domain.ScanEvent
import org.jarsi.betascout.domain.PageResult
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.domain.StatusTransition
import org.jarsi.betascout.domain.UserBetaState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ACCOUNT = "user@example.com"
private const val OTHER_ACCOUNT = "other@example.com"

internal class FakeInstalledAppDao(val users: FakeUserBetaStatusDao = FakeUserBetaStatusDao()) : InstalledAppDao {
    override suspend fun user(pkg: String) = users.get(pkg)
    override suspend fun saveUser(status: UserBetaStatusEntity) = users.upsert(status)
    override suspend fun saveTrack(row: TrackedAppEntity) {
        if (row.packageName !in tracks.value) tracks.value += row.packageName to row
    }
    override suspend fun forget(pkg: String) { tracks.value -= pkg }
    override suspend fun absentCount() = tracks.value.keys.count { it !in state.value }
    override suspend fun newlyConfirmed() = state.value.values.filter {
        it.packageName !in tracks.value && users.state.value[it.packageName]?.watching == true
    }
    val tracks = MutableStateFlow<Map<String, TrackedAppEntity>>(emptyMap())
    override suspend fun trackId(pkg: String) = tracks.value[pkg]?.trackId
    override suspend fun installation(pkg: String) = state.value[pkg]
    override suspend fun rows() = (state.value.keys + tracks.value.keys).map { pkg ->
        AppRow(pkg, state.value[pkg]?.label ?: tracks.value[pkg]?.labelHint ?: pkg, state.value[pkg],
            users.state.value[pkg], tracks.value[pkg]?.trackId)
    }.sortedWith(compareBy({ it.displayName.lowercase() }, { it.pkg }))
    override suspend fun storedProgram(pkg: String): BetaProgramEntity? = null
    override fun observeRows() = kotlinx.coroutines.flow.combine(state, users.state, tracks) { _, _, _ -> rows() }

    val state = MutableStateFlow<Map<String, InstalledAppEntity>>(emptyMap())

    override fun observeAll(): Flow<List<InstalledAppEntity>> =
        state.map { it.values.sortedWith(compareBy({ e -> e.label.lowercase() }, { e -> e.packageName })) }

    override suspend fun getAll(): List<InstalledAppEntity> =
        state.value.values.sortedWith(compareBy({ e -> e.label.lowercase() }, { e -> e.packageName }))

    override suspend fun upsertAll(apps: List<InstalledAppEntity>) {
        state.value = state.value + apps.associateBy { it.packageName }
    }

    override suspend fun getAllPackageNames(): List<String> = state.value.keys.toList()

    override suspend fun deleteIn(packageNames: List<String>) {
        state.value = state.value.filterKeys { it !in packageNames.toSet() }
    }
}

internal class FakeBetaProgramDao : BetaProgramDao {
    val state = MutableStateFlow<Map<String, BetaProgramEntity>>(emptyMap())

    override fun observeAll(): Flow<List<BetaProgramEntity>> = state.map { it.values.toList() }

    override suspend fun hasRemote() = getAll().any { it.source == org.jarsi.betascout.domain.BetaSource.REMOTE }
    override suspend fun getAll(): List<BetaProgramEntity> = state.value.values.toList()

    override suspend fun insertIgnoring(programs: List<BetaProgramEntity>) {
        state.value = programs.associateBy { it.packageName } + state.value
    }

    override suspend fun upsertAll(programs: List<BetaProgramEntity>) {
        state.value = state.value + programs.associateBy { it.packageName }
    }

    override suspend fun upsert(program: BetaProgramEntity) {
        state.value = state.value + (program.packageName to program)
    }

    override suspend fun getAllPackageNames(): List<String> = state.value.keys.toList()

    override suspend fun deleteIn(packageNames: List<String>) {
        state.value = state.value.filterKeys { it !in packageNames.toSet() }
    }

    override suspend fun count(): Int = state.value.size
}

internal class FakeBetaObservationDao : BetaObservationDao {
    val history = MutableStateFlow<List<BetaEventEntity>>(emptyList())
    override fun events(owner: String, pkg: String) = history.map { rows ->
        rows.filter { it.accountKey == owner && it.packageName == pkg }.reversed()
    }
    override suspend fun started(owner: String, pkg: String) =
        history.value.any { it.accountKey == owner && it.packageName == pkg }
    override suspend fun appendEvents(events: List<BetaEventEntity>) { history.value += events }
    override suspend fun prune(owner: String, pkg: String) {
        val others = history.value.filterNot { it.accountKey == owner && it.packageName == pkg }
        history.value = others + history.value.filter { it.accountKey == owner && it.packageName == pkg }.takeLast(100)
    }
    override suspend fun clearEvents() { history.value = emptyList() }
    override suspend fun discoveries(accountKey: String): List<String> = error("unexpected report")
    private data class ObservationKey(val accountKey: String, val packageName: String)

    private val state = MutableStateFlow<Map<ObservationKey, BetaObservationEntity>>(emptyMap())

    override fun observeAll(): Flow<List<BetaObservationEntity>> = state.map { it.values.toList() }

    override suspend fun getAll(): List<BetaObservationEntity> = state.value.values.toList()

    override suspend fun getAllForAccount(accountKey: String): List<BetaObservationEntity> =
        state.value.values.filter { it.accountKey == accountKey }

    override suspend fun get(accountKey: String, packageName: String): BetaObservationEntity? =
        state.value[ObservationKey(accountKey, packageName)]

    override suspend fun deleteAll() {
        state.value = emptyMap()
    }

    var beforeUpsert: suspend () -> Unit = {}
    var writeFailure: Exception? = null

    override suspend fun upsert(observation: BetaObservationEntity) {
        beforeUpsert()
        writeFailure?.let { throw it }
        state.value = state.value + (ObservationKey(observation.accountKey, observation.packageName) to observation)
    }
}

internal class FakeUserBetaStatusDao : UserBetaStatusDao {
    var beforeWrite: suspend () -> Unit = {}
    val state = MutableStateFlow<Map<String, UserBetaStatusEntity>>(emptyMap())

    override fun observeAll(): Flow<List<UserBetaStatusEntity>> = state.map { it.values.toList() }

    override suspend fun getAll(): List<UserBetaStatusEntity> = state.value.values.toList()

    override fun observe(packageName: String): Flow<UserBetaStatusEntity?> =
        state.map { it[packageName] }

    override suspend fun get(packageName: String): UserBetaStatusEntity? =
        state.value[packageName]

    override suspend fun upsert(status: UserBetaStatusEntity) {
        beforeWrite()
        state.value = state.value + (status.packageName to status)
    }

    override suspend fun insertMissing(statuses: List<UserBetaStatusEntity>) {
        state.value = statuses.associateBy { it.packageName } + state.value
    }

    override suspend fun setReminderTime(packages: List<String>, at: Long) {
        beforeWrite()
        state.value = state.value.mapValues { (pkg, row) ->
            if (pkg in packages) row.copy(lastRemindedAt = at) else row
        }
    }
}

internal class FakeScanner(
    var result: suspend () -> List<InstalledAppInfo>,
) : PackageScanner {
    var single: suspend (String) -> InstalledAppInfo? = { pkg ->
        result().firstOrNull { it.packageName == pkg }
    }
    override suspend fun lookup(pkg: String) = single(pkg)
    override suspend fun scan(): List<InstalledAppInfo> = result()
}

private fun app(
    packageName: String,
    label: String = packageName,
    isSystem: Boolean = false,
    hasLauncher: Boolean = !isSystem,
    installerPackage: String? = "com.android.vending",
) = InstalledAppInfo(
    packageName = packageName,
    label = label,
    versionName = "1.0",
    versionCode = 1L,
    installerPackage = installerPackage,
    isSystem = isSystem,
    hasLauncher = hasLauncher,
    lastScanned = 0L,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultAppRepositoryTest {

    @Test fun hiddenInstalledWatchStaysOutOfPlanAndTotals() = runTest {
        val repo = repository()
        val pkg = "org.hidden"
        userDao.edit(pkg) { it.copy(watching = true) }
        scanner.result = { listOf(app(pkg, isSystem = true, hasLauncher = false, installerPackage = null)) }
        repo.refreshApps().getOrThrow()
        observationDao.upsert(BetaObservationEntity(ACCOUNT, pkg, LiveBetaStatus.OPEN,
            ObservedMembership.JOINED, 1, null))
        assertTrue(installedDao.trackId(pkg) != null)
        val filtered = org.jarsi.betascout.ui.applist.filterApps(repo.getApps(),
            org.jarsi.betascout.ui.applist.AppFilters())
        assertTrue(filtered.isEmpty())
        assertTrue(repo.getApps().none { it.eligible })
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        assertEquals(0, repo.refreshBetaStatus(session, force = true).getOrThrow().joined)
        assertTrue(fetched.isEmpty())
    }

    @Test fun installedHiddenBeforeItsTurnCannotUseEarlierTrack() = runTest {
        val repo = repository()
        val pkg = "org.hidden"
        repo.track(pkg, null)
        scanner.result = { listOf(app("a.a")) }
        repo.refreshApps().getOrThrow()
        val fetched = mutableListOf<String>()
        onFetch = {
            fetched += it
            scanner.result = { listOf(app("a.a"), app(pkg, isSystem = true, installerPackage = null)) }
            repo.refreshApps().getOrThrow()
        }
        pageHtml = { "program is full" }
        repo.refreshBetaStatus(session, force = true).getOrThrow()
        assertEquals(listOf("a.a"), fetched)
    }

    @Test fun failedPackageRefreshCannotAdoptStaleWatchOrReportHint() = runTest {
        val repo = repository()
        val pkg = "org.old"
        scanner.result = { listOf(app(pkg)) }
        repo.refreshApps().getOrThrow()
        userDao.edit(pkg) { it.copy(watching = true) }
        scanner.result = { error("package read") }
        var failed = false
        var sent = 0
        org.jarsi.betascout.work.scanMirror(repo, 0, 100000) { failed = true }.report { sent++ }
        assertTrue(failed)
        assertNull(installedDao.trackId(pkg))
        assertEquals(0, sent)
        scanner.result = { listOf(app(pkg)) }
        org.jarsi.betascout.work.scanMirror(repo, 0, 100000) { throw it }.report { sent++ }
        assertTrue(installedDao.trackId(pkg) != null)
        assertEquals(1, sent)
    }

    @Test fun periodicCapIncludesAbsentTrackAndCountsFreshOutsideRun() = runTest {
        val repo = repository()
        repo.track("a.track", null)
        scanner.result = { (0..35).map { app("org.demo$it") } }
        repo.refreshApps().getOrThrow()
        observationDao.upsert(BetaObservationEntity(ACCOUNT, "org.demo1", LiveBetaStatus.OPEN,
            ObservedMembership.JOINED, 41, null))
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        pageHtml = { "program is full" }
        val summary = repo.refreshBetaStatus(session, cap = org.jarsi.betascout.work.BetaScanWorker.SCAN_CAP).getOrThrow()
        assertEquals(30, fetched.size)
        assertTrue("a.track" in fetched)
        assertFalse("org.demo1" in fetched)
        assertEquals(1, summary.joined)
        assertEquals(30, summary.notJoined)
    }

    @Test fun staleInstalledStarFailsWithoutCreatingDormantWatch() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("org.gone")) }
        repo.refreshApps()
        scanner.result = { emptyList() }
        assertTrue(repo.setWatching("org.gone", true).isFailure)
        assertNull(userDao.get("org.gone"))
        assertNull(installedDao.trackId("org.gone"))
    }

    @Test fun latestWatchEditSurvivesHeldWriteAndBack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (failFirst in listOf(false, true)) for (back in listOf(false, true)) {
                val store = org.jarsi.betascout.ui.applist.FakeAppRepository()
                val pkg = "org.demo"
                val row = org.jarsi.betascout.domain.AppBetaOverview(app = app(pkg))
                store.rows = listOf(row)
                val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                val writes = mutableListOf<Pair<Boolean, Int?>>()
                val repo = object : org.jarsi.betascout.domain.AppRepository by store {
                    override suspend fun setWatching(packageName: String, watching: Boolean,
                        reminderIntervalDays: Int?): Result<Unit> {
                        writes += watching to reminderIntervalDays
                        if (writes.size == 1) {
                            gate.await()
                            if (failFirst) return Result.failure(Exception("first"))
                        }
                        store.rows = listOf(row.copy(userStatus = org.jarsi.betascout.domain.UserBetaStatusInfo(
                            pkg, watching = watching, reminderIntervalDays = reminderIntervalDays ?: 7)))
                        return Result.success(Unit)
                    }
                }
                val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo,
                    SettingsRepository(FlakyStore(), SessionCookieCipher(), dispatcher))
                try {
                    runCurrent()
                    vm.setWatching(true)
                    runCurrent()
                    vm.setWatching(false)
                    runCurrent()
                    assertEquals(1, writes.size)
                    assertEquals(false, vm.uiState.value.overview?.userStatus?.watching)
                    if (back) vm.viewModelScope.cancel()
                    gate.complete(Unit)
                    runCurrent()
                    assertEquals(false to null, writes.last())
                    assertEquals(false, store.rows.single().userStatus?.watching)
                    if (!back) {
                        assertFalse(vm.uiState.value.watchFailed)
                        vm.setWatching(true, 14)
                        vm.setWatching(true, 30)
                        runCurrent()
                        assertEquals(30, vm.uiState.value.overview?.userStatus?.reminderIntervalDays)
                        assertEquals(true to 30, writes.last())
                    }
                } finally {
                    gate.complete(Unit)
                    vm.viewModelScope.cancel()
                    runCurrent()
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun switchChangesOnceAcrossLateInvalidation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val pkg = "org.demo"
        try {
            for (installed in listOf(true, false)) for (enable in listOf(true, false)) {
                val store = org.jarsi.betascout.ui.applist.FakeAppRepository()
                fun row(watching: Boolean) = org.jarsi.betascout.domain.AppBetaOverview(
                    app = if (installed) app(pkg) else org.jarsi.betascout.domain.UninstalledApp(pkg, "Demo"),
                    userStatus = org.jarsi.betascout.domain.UserBetaStatusInfo(pkg, watching = watching),
                )
                store.rows = listOf(row(!enable))
                val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                val repo = object : org.jarsi.betascout.domain.AppRepository by store {
                    override suspend fun setWatching(packageName: String, watching: Boolean,
                        reminderIntervalDays: Int?): Result<Unit> {
                        gate.await()
                        return Result.success(Unit)
                    }
                }
                val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo,
                    SettingsRepository(FlakyStore(), SessionCookieCipher(), dispatcher))
                try {
                    val seen = mutableListOf<Boolean>()
                    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        vm.uiState.collect { state ->
                            state.overview?.userStatus?.watching?.let { if (seen.lastOrNull() != it) seen += it }
                        }
                    }
                    runCurrent()
                    vm.setWatching(enable)
                    runCurrent()
                    val leaving = !enable && !installed
                    val expected = if (leaving) listOf(true) else listOf(!enable, enable)
                    assertEquals("immediate, installed=$installed", expected, seen)
                    gate.complete(Unit)
                    runCurrent()
                    assertEquals("commit before emission, installed=$installed", expected, seen)
                    store.rows = if (leaving) emptyList() else listOf(row(enable))
                    runCurrent()
                    assertEquals(expected, seen)
                    assertEquals(leaving, vm.stopped.value)
                    if (!leaving) {
                        store.rows = listOf(row(!enable))
                        runCurrent()
                        assertEquals(expected + !enable, seen)
                    }
                    job.cancel()
                } finally {
                    gate.complete(Unit)
                    vm.viewModelScope.cancel()
                    runCurrent()
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun starOutlivesDetailAndNeverWaitsForFullScan() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(main)
        val repo = repository()
        val pkg = "org.demo"
        val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo,
            SettingsRepository(FlakyStore(), SessionCookieCipher(), main))
        val full = kotlinx.coroutines.CompletableDeferred<Unit>()
        val one = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            scanner.result = { listOf(app(pkg)) }
            repo.refreshApps()
            val ui = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
            scanner.result = { full.await(); error("broken package read") }
            scanner.single = { one.await(); app(it) }
            val refresh = async { repo.refreshApps() }
            runCurrent()
            vm.setWatching(true)
            runCurrent()
            assertTrue(vm.uiState.value.overview?.userStatus?.watching == true)
            ui.cancel()
            vm.viewModelScope.cancel()
            one.complete(Unit)
            runCurrent()
            assertTrue(userDao.get(pkg)?.watching == true)
            assertTrue(installedDao.trackId(pkg) != null)
            full.complete(Unit)
            assertTrue(refresh.await().isFailure)
        } finally {
            full.complete(Unit)
            one.complete(Unit)
            vm.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun stopKeepsDetailUntilBackAndSingleCheckHasOneMessage() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(main)
        val repo = repository()
        val pkg = "org.demo"
        val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo,
            SettingsRepository(FlakyStore(), SessionCookieCipher(), main))
        try {
            repo.track(pkg, null)
            runCurrent()
            val checking = vm.uiState.value.copy(checkingStatus = true,
                overview = vm.uiState.value.overview!!.copy(checkFeedback = org.jarsi.betascout.domain.CheckFeedback.CHECKING))
            assertNull(checking.extraFeedback)
            assertEquals("CHECKING", checking.copy(checkingStatus = false).extraFeedback?.name)
            vm.setWatching(false)
            runCurrent()
            assertTrue(vm.stopped.value)
            assertTrue(repo.getApps().isEmpty())
            assertEquals(pkg, vm.uiState.value.overview?.app?.packageName)
        } finally {
            vm.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun newerStarSurvivesOlderEmptyPackageSnapshot() = runTest {
        val repo = repository()
        val pkg = "org.new"
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        scanner.result = { gate.await(); emptyList() }
        val refresh = async { repo.refreshApps().getOrThrow() }
        runCurrent()
        scanner.single = { app(pkg) }
        val tap = async { repo.setWatching(pkg, true).getOrThrow() }
        runCurrent()
        val immediate = tap.isCompleted
        gate.complete(Unit)
        tap.await()
        refresh.await()
        assertTrue(immediate)
        assertEquals(pkg, repo.getApps().single().installation?.packageName)
    }

    @Test fun newerAbsenceSurvivesOlderInstalledSnapshot() = runTest {
        val repo = repository()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        scanner.result = { gate.await(); listOf(app("org.inspect"), app("org.track"), app("org.keep")) }
        val refresh = async { repo.refreshApps().getOrThrow() }
        runCurrent()
        scanner.single = { null }
        val actions = async {
            repo.inspect("org.inspect")
            assertEquals("ADDED", repo.track("org.track", null).name)
        }
        runCurrent()
        val immediate = actions.isCompleted
        gate.complete(Unit)
        actions.await()
        refresh.await()
        assertTrue(immediate)
        assertEquals(listOf("org.keep"), repo.getApps().mapNotNull { it.installation?.packageName })
        assertTrue(repo.getApps().any { it.app.packageName == "org.track" && it.trackId != null })
    }

    @Test fun packageReadsCannotOvertakeOneAnother() = runTest {
        val repo = repository()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        scanner.result = {
            if (++calls == 1) {
                gate.await()
                listOf(app("old.app"))
            } else listOf(app("new.app"))
        }
        val slow = async { repo.refreshApps().getOrThrow() }
        val recent = async { repo.refreshApps().getOrThrow() }
        runCurrent()
        assertEquals(1, calls)
        gate.complete(Unit)
        slow.await()
        recent.await()
        assertEquals("new.app", repo.getApps().single().app.packageName)
    }

    @Test fun freshInstallationIsRequiredAndStopSurvivesReinstall() = runTest {
        val repo = repository()
        val pkg = "old.app"
        userDao.upsert(UserBetaStatusEntity(pkg, UserBetaState.UNKNOWN, true, 7, null, null, 2))
        repo.setUserNote(pkg, "memo")
        installedDao.upsertAll(listOf(org.jarsi.betascout.data.db.InstalledAppEntity(
            pkg, "old", null, 1, null, false, true, 0)))
        repo.refreshApps().getOrThrow()
        assertTrue(repo.getApps().isEmpty())
        scanner.result = { listOf(app(pkg, "Name")) }
        repo.refreshApps().getOrThrow()
        val id = requireNotNull(repo.getApps().single().trackId)
        scanner.result = { emptyList() }
        repo.refreshApps().getOrThrow()
        assertEquals(id, repo.getApps().single().trackId)
        assertEquals("Name", repo.observeApps().first().single().app.label)
        assertEquals("EXISTS", repo.track(pkg, null).name)
        scanner.result = { listOf(app(pkg)) }
        repo.refreshApps().getOrThrow()
        repo.setWatching(pkg, false).getOrThrow()
        scanner.result = { emptyList() }
        repo.refreshApps().getOrThrow()
        assertTrue(repo.getApps().isEmpty())
        assertEquals("ADDED", repo.track(pkg, "New name").name)
        assertTrue(repo.getApps().single().trackId != id)
        assertEquals("memo", repo.getApps().single().userStatus?.userNote)
    }

    @Test fun limitIsAtomicAndNeverEvicts() = runTest {
        val repo = repository()
        repeat(49) { assertEquals("ADDED", repo.track("org.app$it", null).name) }
        val adds = listOf("a.a", "b.b").map { pkg -> async { repo.track(pkg, null).name } }
        assertEquals(setOf("LIMIT", "ADDED"), adds.map { it.await() }.toSet())
        assertEquals("EXISTS", repo.track("org.app0", null).name)
        scanner.result = { listOf(app("org.app0")) }
        assertEquals("INSTALLED", repo.track("org.app0", null).name)
        assertEquals("ADDED", repo.track("another.app", null).name)
        scanner.result = { emptyList() }
        repo.refreshApps().getOrThrow()
        assertEquals(51, repo.getApps().size)
        assertEquals("LIMIT", repo.track("extra.app", null).name)
    }

    @Test fun stoppedMiddleTargetDoesNotShiftTheLastPage() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("a.a"), app("c.c")) }
        repo.refreshApps()
        installedDao.tracks.value = listOf("b.b", "a.a").associateWith { TrackedAppEntity(it, null, it) }
        assertEquals(3, repo.getApps().size)
        assertEquals(repo.getApps(), repo.observeApps().first())
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it
            if (it == "a.a") installedDao.tracks.value -= "b.b"
        }
        pageHtml = { "program is full" }
        var frame = org.jarsi.betascout.domain.ScanFrame()
        repo.refreshBetaStatus(session, force = true) { frame = frame.next(it, 123) }.getOrThrow()
        assertEquals(listOf("a.a", "c.c"), fetched)
        assertEquals(2, frame.done)
        assertEquals(3, frame.cursor)
        assertEquals(listOf("FULL", null, "FULL"), frame.project().results.map { it?.name })
    }

    @Test fun cancelledFailureIsAlreadyStamped() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("a.b"), app("c.d")) }
        repo.refreshApps().getOrThrow()
        pageHtml = { "program is full" }
        repo.refreshSingleBetaStatus(session, "a.b").getOrThrow()
        failingPackages += "a.b"
        val interrupted = runCatching {
            repo.refreshBetaStatus(session, force = true) {
                if (it is org.jarsi.betascout.domain.ScanEvent.Page) throw kotlinx.coroutines.CancellationException()
            }
        }
        assertTrue(interrupted.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(observationDao.get(ACCOUNT, "a.b")?.lastError != null)
    }

    @Test fun busyPublicationIsInsideTheRefusal() {
        val order = Any()
        val lock = kotlinx.coroutines.sync.Mutex(locked = true)
        val start = java.util.concurrent.CountDownLatch(1)
        val releasing = java.util.concurrent.CountDownLatch(1)
        var busy = false
        val owner = kotlin.concurrent.thread {
            start.await()
            releasing.countDown()
            synchronized(order) {
                busy = false
                lock.unlock()
            }
        }
        try {
            assertFalse(lock.trySingleCheck(order) {
                start.countDown()
                assertTrue(releasing.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(Thread.holdsLock(order))
                busy = true
            })
        } finally {
            start.countDown()
            owner.join(5000)
        }
        assertFalse(owner.isAlive)
        assertFalse(busy)
        assertTrue(lock.trySingleCheck(order) { error("free") })
        lock.unlock()
    }

    @Test fun releasingOneOwnerCannotClearTheNextOwnersRefusal() = runTest {
        val pkg = "org.demo"
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = repository(dispatcher = dispatcher)
        repo.track(pkg, null)
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        val refused = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            repo.withScanLock {
                // A suspended waiter can resume inline during unlock.
                launch(dispatcher) {
                    repo.withScanLock {
                        repo.refreshSingleBetaStatus(session, pkg)
                        refused.complete(Unit)
                        hold.await()
                    }
                }
            }
            refused.await()
            assertEquals("BUSY", repo.getApps().single().checkFeedback?.name)
        } finally {
            hold.complete(Unit)
        }
        runCurrent()
        assertNull(repo.getApps().single().checkFeedback)
    }

    @Test fun refusalEndsWithLockOrDeadline() = runTest {
        val pkg = "org.demo"
        val repo = repository()
        repo.track(pkg, null)
        repo.withScanLock {
            repo.refreshSingleBetaStatus(session, pkg)
            assertEquals("BUSY", repo.getApps().single().checkFeedback?.name)
        }
        assertNull(repo.getApps().single().checkFeedback)
    }

    @Test fun blockedRowUpdatesWithoutAnotherWrite() = runTest {
        val repo = repository(blockedUntil = { 142 })
        val pkg = "org.demo"
        repo.track(pkg, null)
        repo.refreshSingleBetaStatus(session, pkg)
        val seen = mutableListOf<String?>()
        backgroundScope.launch { repo.observeApps().collect { seen += it.single().checkFeedback?.name } }
        runCurrent()
        assertEquals("BLOCKED", seen.last())
        advanceTimeBy(101)
        runCurrent()
        assertNull(seen.last())
    }

    @Test fun blockedAddFeedbackNeedsNoObservationAndStaysWithTheWatch() = runTest {
        val repo = repository(blockedUntil = { Long.MAX_VALUE })
        val pkg = "org.example"
        repo.track(pkg, null)
        assertTrue(repo.refreshSingleBetaStatus(session, pkg).isFailure)
        assertEquals("BLOCKED", repo.observeApps().first().single().checkFeedback?.name)
        assertNull(repo.getApps().single().observation)
        currentAccountKey.value = "other"
        assertNull(repo.getApps().single().checkFeedback)
        currentAccountKey.value = ACCOUNT
        repo.setWatching(pkg, false)
        repo.track(pkg, null)
        assertNull(repo.getApps().single().checkFeedback)
    }

    @Test fun detailClearsEventsOnExpiryAndSignOutBeforeObservationUpdates() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val store = FlakyStore()
        val settings = SettingsRepository(store, SessionCookieCipher(), main)
        val pkg = "org.demo"
        val repo = repository()
        repo.track(pkg, null)
        observationDao.record(BetaObservationEntity(ACCOUNT, pkg, LiveBetaStatus.FULL,
            ObservedMembership.NOT_JOINED, 1, null))
        Dispatchers.setMain(main)
        val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo, settings)
        try {
            for (expire in listOf(true, false)) {
                store.edit { SessionPrefs.signIn(it, ACCOUNT, "SID=fixture") }
                runCurrent()
                assertEquals(1, vm.uiState.value.history.size)
                if (expire) {
                    val read = settings.readPlaySession() as org.jarsi.betascout.data.settings.SessionRead.Present
                    settings.expirePlaySession(read.session)
                } else settings.clearPlaySession()
                runCurrent()
                assertTrue(vm.uiState.value.history.isEmpty())
                assertNull(vm.uiState.value.overview!!.observation)
            }
        } finally {
            vm.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun detailKeepsRowAcrossPauseAndClearsAccountFactsOnly() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val store = FlakyStore()
        val settings = SettingsRepository(store, SessionCookieCipher(), main)
        fun login(email: String) = launch { store.edit { SessionPrefs.signIn(it, email, "SID=fixture") } }
        login(ACCOUNT)
        val pkg = "org.demo"
        val repo = repository()
        scanner.result = { listOf(app(pkg)) }
        repo.refreshApps().getOrThrow()
        observationDao.record(BetaObservationEntity(ACCOUNT, pkg, LiveBetaStatus.FULL,
            ObservedMembership.NOT_JOINED, 1, null))
        Dispatchers.setMain(main)
        val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to pkg)), repo, settings)
        val seen = mutableListOf<org.jarsi.betascout.ui.appdetail.AppDetailUiState>()
        fun observe() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { seen += it }
        }
        try {
            val first = observe()
            runCurrent()
            assertEquals(1, vm.uiState.value.history.size)
            first.cancel()
            runCurrent()
            seen.clear()
            observe()
            runCurrent()
            assertFalse(seen.any { it.isLoading })
            login("other@example.org")
            runCurrent()
            assertTrue(vm.uiState.value.history.isEmpty())
            assertNull(vm.uiState.value.overview!!.observation)
            assertTrue(seen.none { it.isLoading || it.overview == null })
        } finally {
            vm.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun historyBoundIsPerOwnerAndPackageAndSurvivesStop() = runTest {
        val repo = repository()
        val key = "x.y"
        val first = BetaObservationEntity(ACCOUNT, key, LiveBetaStatus.CLOSED, ObservedMembership.NOT_JOINED, 1, null)
        observationDao.record(first.copy(accountKey = "another"))
        observationDao.record(first.copy(packageName = "a.b"))
        repo.track(key, null)
        repeat(103) {
            observationDao.record(first.copy(liveStatus = if (it % 2 == 0) LiveBetaStatus.FULL else LiveBetaStatus.CLOSED))
        }
        repo.setWatching(key, false).getOrThrow()
        assertEquals(100, repo.history(ACCOUNT, key).first().size)
        assertEquals("FILLED", repo.history(ACCOUNT, key).first().first().kind.name)
        assertEquals("FIRST", repo.history("another", key).first().single().kind.name)
        assertEquals(1, repo.history(ACCOUNT, "a.b").first().size)
        repo.clearAllObservations().getOrThrow()
        assertTrue(repo.history("another", key).first().isEmpty())
    }

    @Test fun everyStatusAndMembershipPairOnBothPaths() = runTest {
        val pkg = "org.table"
        val repo = repository()
        scanner.result = { listOf(app(pkg)) }
        repo.refreshApps().getOrThrow()
        // Rows and columns follow UNKNOWN, OPEN, FULL, CLOSED, NO_PROGRAM.
        val programme = listOf(
            listOf("", "", "", "", ""),
            listOf("", "", "FILLED", "CLOSED", ""),
            listOf("", "OPENED", "", "CLOSED", ""),
            listOf("", "OPENED", "FILLED", "", ""),
            listOf("", "NEW_BETA", "NEW_BETA", "NEW_BETA", ""),
        )
        val members = mapOf(
            (ObservedMembership.NOT_JOINED to ObservedMembership.JOINED) to "MEMBER",
            (ObservedMembership.JOINED to ObservedMembership.NOT_JOINED) to "LEFT",
        )
        val states = LiveBetaStatus.entries.flatMap { status ->
            ObservedMembership.entries.map { membership -> TestingPageResult(status, membership, false) }
        }
        for (batch in listOf(false, true)) for (before in states) for (after in states) {
            repo.clearAllObservations().getOrThrow()
            val old = BetaObservationEntity(ACCOUNT, pkg, before.liveStatus, before.membership, 1, null)
            observationDao.record(old.copy(liveStatus = LiveBetaStatus.FULL))
            observationDao.upsert(old)
            reading = after
            if (batch) repo.refreshBetaStatus(session, force = true).getOrThrow()
            else {
                val result = repo.refreshSingleBetaStatus(session, pkg)
                assertEquals(after == states.first(), result.isFailure)
            }
            val expected = mutableListOf("FIRST")
            val kind = programme[before.liveStatus.ordinal][after.liveStatus.ordinal]
            if (kind.isNotBlank() && (kind != "OPENED" || after.membership == ObservedMembership.NOT_JOINED)) {
                expected += kind
            }
            if (before.liveStatus != LiveBetaStatus.UNKNOWN && after.liveStatus !in
                listOf(LiveBetaStatus.UNKNOWN, LiveBetaStatus.NO_PROGRAM)) {
                members[before.membership to after.membership]?.let { expected += it }
            }
            assertEquals("batch=$batch $before -> $after", expected, observationDao.history.value.map { it.kind })
        }
    }

    @Test fun historyOnBothPathsAndAcrossGaps() = runTest {
        val repo = repository()
        val pkg = "org.fixture"
        scanner.result = { listOf(app(pkg)) }
        repo.refreshApps().getOrThrow()
        for (batch in listOf(true, false)) {
            repo.clearAllObservations().getOrThrow()
            assertTrue(observationDao.history.value.isEmpty())
            observationDao.upsert(BetaObservationEntity(ACCOUNT, pkg, LiveBetaStatus.FULL,
                ObservedMembership.NOT_JOINED, 1, null))
            val join = "<form id='joinForm'></form>"
            val leave = "<form id='leaveForm'></form>"
            val expected = mutableListOf<String>()
            for ((html, added) in listOf(
                join to "FIRST", join to "", "program is full" to "FILLED",
                "testing program is closed" to "CLOSED", join to "OPENED",
                "program is full" to "FILLED", leave to "MEMBER", join to "LEFT",
                "not found" to "", leave to "NEW_BETA", "program is full" to "FILLED LEFT",
                "unreadable" to "", join to "", "not found" to "", "program is full" to "NEW_BETA",
                "not found" to "", "testing program is closed" to "NEW_BETA",
            )) {
                pageHtml = { "<html><body>$html</body></html>" }
                val changes = mutableListOf<String>()
                if (batch) {
                    repo.refreshBetaStatus(session, force = true) { event ->
                        if (event is org.jarsi.betascout.domain.ScanEvent.Page) {
                            (event.result as? org.jarsi.betascout.domain.PageResult.Stored)?.change?.let {
                                changes += it.name
                            }
                        }
                    }.getOrThrow()
                    assertEquals(added.split(" ").filter { it in listOf("OPENED", "CLOSED", "FILLED", "NEW_BETA") }, changes)
                } else {
                    assertEquals(html != "unreadable", repo.refreshSingleBetaStatus(session, pkg).isSuccess)
                }
                expected += added.split(" ").filter { it.isNotBlank() }
                assertEquals(html, expected, observationDao.history.value.map { it.kind })
            }
        }
    }

    private val userDao = FakeUserBetaStatusDao()
    private val installedDao = FakeInstalledAppDao(userDao)
    private val betaDao = FakeBetaProgramDao()
    private val observationDao = FakeBetaObservationDao()
    private val scanner = FakeScanner { emptyList() }
    private val currentAccountKey = MutableStateFlow<String?>(ACCOUNT)
    private val session = PlaySession(accountEmail = ACCOUNT, cookieHeader = "SID=abc")

    /** Which sign-in the stored session is ([PlaySession.generation]). */
    private var signedInGeneration = session.generation

    /** HTML the fake testing-page source returns per package (empty page by default). */
    private var reading: TestingPageResult? = null
    private var pageHtml: (String) -> String = { "<html><body></body></html>" }

    /** Packages whose page fetch fails (simulated transient network error). */
    private val failingPackages = mutableSetOf<String>()

    /** Packages whose page fetch fails with HTTP 429 (Google throttling). */
    private val rateLimitedPackages = mutableSetOf<String>()

    /** What the repository persisted via setScanBlockedUntil, if anything. */
    private var savedBlockedUntil: Long? = null

    /** Runs inside every fake page fetch; tests use it to observe scan concurrency. */
    private var onFetch: suspend (String) -> Unit = {}

    /** Scan tickets handed to the repository so far. */
    private val diagnostics = mutableListOf<String>()
    private var ticketsIssued = 0L

    private fun kotlinx.coroutines.test.TestScope.repository(
        seedJson: () -> String = { """{"programs":[]}""" },
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
        now: Long = 42L,
        blockedUntil: suspend () -> Long? = { null },
        ownsSession: suspend (PlaySession) -> Boolean = {
            it.accountKey == currentAccountKey.value && it.generation == signedInGeneration
        },
    ) = DefaultAppRepository(
        scanner = scanner,
        installedAppDao = installedDao,
        betaProgramDao = betaDao,
        betaObservationDao = observationDao,
        userBetaStatusDao = userDao,
        seeder = BetaSeeder(
            readCatalog = {
                val json = seedJson()
                CatalogSnapshot(
                    programs = BetaSeedParser.parse(json, BetaSource.REMOTE),
                    source = BetaSource.REMOTE,
                )
            },
            markApplied = {},
            dao = betaDao,
        )::seed,
        scraper = BetaStatusScraper(
            parse = { reading ?: TestingPageParser.parse(it) },
            source = TestingPageSource { pkg, _ ->
                onFetch(pkg)
                when {
                    pkg in rateLimitedPackages -> Result.failure(HttpStatusException(429))
                    pkg in failingPackages -> Result.failure(RuntimeException("network error"))
                    else -> Result.success(FetchedPage(pageHtml(pkg)))
                }
            },
            clock = { now },
            delayFn = {},
        ),
        currentAccountKey = currentAccountKey,
        sessionIsCurrent = ownsSession,
        io = dispatcher,
        clock = { now + testScheduler.currentTime },
        scanBlockedUntil = blockedUntil,
        setScanBlockedUntil = { savedBlockedUntil = it },
        scanTicket = { ++ticketsIssued },
        logFailure = { diagnostics.add(it) },
    )

    @Test
    fun `detail recheck reports an expiry write failure and can retry`() = runTest {
        val store = FlakyStore()
        pageHtml = { "<input id='identifierId'>" }
        checkDetail(store) { vm ->
            store.failingWrites = true
            vm.checkStatusNow()
            runCurrent()
            assertEquals(CheckStatusError.FAILED, vm.uiState.value.checkError)
            assertTrue(vm.uiState.value.signedIn)
            assertFalse(vm.uiState.value.checkingStatus)

            store.failingWrites = false
            vm.checkStatusNow()
            runCurrent()
            assertFalse(vm.uiState.value.signedIn)
            assertNull(vm.uiState.value.checkError)
        }
    }

    @Test
    fun `detail recheck reports an unreadable owner and never fetches with that session`() = runTest {
        val store = FlakyStore()
        var fetched = false
        onFetch = { fetched = true }
        checkDetail(store, beforeOwnershipRead = { store.failingReads = 1 }) { vm ->
            vm.checkStatusNow()
            runCurrent()
            assertEquals(CheckStatusError.FAILED, vm.uiState.value.checkError)
            assertTrue(vm.uiState.value.signedIn)
            assertFalse(fetched)
        }
    }

    private suspend fun TestScope.checkDetail(
        store: FlakyStore,
        beforeOwnershipRead: () -> Unit = {},
        check: (AppDetailViewModel) -> Unit,
    ) {
        val main = StandardTestDispatcher(testScheduler)
        store.edit { SessionPrefs.signIn(it, ACCOUNT, "SID=fixture") }
        val settings = SettingsRepository(store, SessionCookieCipher(), main)
        val repo = repository(ownsSession = {
            beforeOwnershipRead()
            settings.holdsPlaySession(it)
        })
        Dispatchers.setMain(main)
        try {
            val vm = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to "example.app")), repo, settings)
            val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
            try {
                runCurrent()
                check(vm)
            } finally {
                observer.cancel()
                vm.viewModelScope.cancel()
                runCurrent()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `detail reports a failed initial session read and releases the recheck button`() = runTest {
        val store = FlakyStore()
        var fetched = false
        onFetch = { fetched = true }
        checkDetail(store) { vm ->
            store.failingReads = 1
            vm.checkStatusNow()
            runCurrent()
            assertEquals(CheckStatusError.FAILED, vm.uiState.value.checkError)
            assertFalse(vm.uiState.value.checkingStatus)
            assertFalse(fetched)
        }
    }

    @Test
    fun `a batch scan with an unreadable owner returns the retriable session error`() = runTest {
        var fetched = false
        onFetch = { fetched = true }
        val repo = repository(ownsSession = { throw java.io.IOException("disk") })
        val result = repo.refreshBetaStatus(session)
        assertTrue(result.exceptionOrNull() is DataError.UnreadableSession)
        assertFalse(fetched)
        assertFalse(repo.scanRunning.value)
    }

    @Test
    fun `getApps returns the combined snapshot without collecting the flow`() = runTest {
        // Workers need a one-shot read: a Room flow's initial emission can be lost
        // to the invalidation-tracker race, after which first() suspends forever.
        val repo = repository()
        scanner.result = { listOf(app("com.whatsapp", "WhatsApp")) }
        repo.refreshApps()
        repo.setUserState("com.whatsapp", UserBetaState.JOINED)

        val rows = repo.getApps()

        val whatsapp = rows.single { it.app.packageName == "com.whatsapp" }
        assertEquals(UserBetaState.JOINED, whatsapp.userStatus?.state)
    }

    @Test
    fun `observeApps combines installed apps with beta info and user status`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.whatsapp", "WhatsApp"), app("com.example", "Example")) }
        repo.refreshApps()
        betaDao.upsert(
            BetaProgramEntity(
                packageName = "com.whatsapp",
                appName = "WhatsApp Messenger",
                testingUrl = null,
                knownStatus = KnownBetaStatus.OFTEN_FULL,
                notes = null,
                source = BetaSource.BUNDLED,
            )
        )
        repo.setUserState("com.whatsapp", UserBetaState.JOINED)

        val rows = repo.observeApps().first()

        assertEquals(2, rows.size)
        val whatsapp = rows.single { it.app.packageName == "com.whatsapp" }
        assertEquals(KnownBetaStatus.OFTEN_FULL, whatsapp.betaProgram?.knownStatus)
        assertEquals(UserBetaState.JOINED, whatsapp.userStatus?.state)
        val example = rows.single { it.app.packageName == "com.example" }
        assertNull(example.betaProgram)
        assertNull(example.userStatus)
    }

    @Test
    fun `observeApps includes the scraped observation for an app`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.whatsapp", "WhatsApp")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.whatsapp",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1000L,
                lastError = null,
            )
        )

        val whatsapp = repo.observeApps().first().single { it.app.packageName == "com.whatsapp" }

        assertEquals(LiveBetaStatus.OPEN, whatsapp.observation?.liveStatus)
        assertEquals(ObservedMembership.JOINED, whatsapp.observation?.observedMembership)
    }

    @Test
    fun `observeApps ignores scraped observations from another account`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.whatsapp", "WhatsApp")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = OTHER_ACCOUNT,
                packageName = "com.whatsapp",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1000L,
                lastError = null,
            )
        )

        val whatsapp = repo.observeApps().first().single { it.app.packageName == "com.whatsapp" }

        assertNull(whatsapp.observation)
    }

    @Test
    fun `refreshBetaStatus scrapes due installed apps and records observations`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { pkg ->
            if (pkg == "com.a") """<html><body><form id="leaveForm"></form></body></html>"""
            else """<html><body><form id="joinForm"></form></body></html>"""
        }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(2, summary.checked)
        assertEquals(1, summary.joined)
        assertEquals(false, summary.needsLogin)
        assertEquals(ObservedMembership.JOINED, observationDao.get(ACCOUNT, "com.a")!!.observedMembership)
        assertEquals(ObservedMembership.NOT_JOINED, observationDao.get(ACCOUNT, "com.b")!!.observedMembership)
        assertEquals(LiveBetaStatus.OPEN, observationDao.get(ACCOUNT, "com.b")!!.liveStatus)
    }

    @Test
    fun `refreshBetaStatus ignores another account observation when choosing due apps`() = runTest {
        val repo = repository(now = 10_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = OTHER_ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 10_000L,
                lastError = null,
            )
        )
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(1, summary.checked)
        assertEquals(ObservedMembership.NOT_JOINED, observationDao.get(ACCOUNT, "com.a")!!.observedMembership)
        assertEquals(ObservedMembership.JOINED, observationDao.get(OTHER_ACCOUNT, "com.a")!!.observedMembership)
    }

    @Test
    fun `refreshBetaStatus includes launchable and store-updated system apps, skips framework packages`() = runTest {
        val repo = repository()
        scanner.result = {
            listOf(
                app("com.user"),
                app("com.google.android.gm", isSystem = true, hasLauncher = true),
                // Store-updated but no launcher icon (WebView, Play services…).
                app(
                    "com.google.android.webview",
                    isSystem = true,
                    hasLauncher = false,
                    installerPackage = "com.android.vending",
                ),
                app(
                    "com.android.providers.media",
                    isSystem = true,
                    hasLauncher = false,
                    installerPackage = null,
                ),
                // Updated by an OEM updater, not the Play Store: no testing page.
                app(
                    "com.oem.component",
                    isSystem = true,
                    hasLauncher = false,
                    installerPackage = "com.oem.updater",
                ),
            )
        }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(3, summary.checked)
        assertNull(observationDao.get(ACCOUNT, "com.android.providers.media"))
        assertNull(observationDao.get(ACCOUNT, "com.oem.component"))
        assertEquals(
            ObservedMembership.NOT_JOINED,
            observationDao.get(ACCOUNT, "com.google.android.gm")!!.observedMembership,
        )
        assertEquals(
            ObservedMembership.NOT_JOINED,
            observationDao.get(ACCOUNT, "com.google.android.webview")!!.observedMembership,
        )
    }

    @Test
    fun `refreshBetaStatus counts pages that could not be fetched as failed`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.ok"), app("com.broken")) }
        repo.refreshApps()
        failingPackages += "com.broken"
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(1, summary.checked)
        assertEquals(1, summary.failed)
        assertEquals("RuntimeException: network error", summary.failures["com.broken"])
        // The failed package keeps no observation, so the next run retries it first.
        assertNull(observationDao.get(ACCOUNT, "com.broken"))
    }

    @Test
    fun `a fetch failure stamps the reason on the existing observation without touching its status`() = runTest {
        val repo = repository(now = 100 * 3_600_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1_000L,
                lastError = null,
            )
        )
        failingPackages += "com.a"

        val summary = repo.refreshBetaStatus(session, force = true).getOrThrow()

        assertEquals(1, summary.failed)
        val observation = observationDao.get(ACCOUNT, "com.a")!!
        assertEquals("RuntimeException: network error", observation.lastError)
        // Status and freshness stay intact: the blip must not overwrite a good
        // status, and the stale checkedAt keeps the package due on the next run.
        assertEquals(LiveBetaStatus.OPEN, observation.liveStatus)
        assertEquals(ObservedMembership.JOINED, observation.observedMembership)
        assertEquals(1_000L, observation.checkedAt)
    }

    @Test
    fun `a successful re-check clears a previously recorded fetch error`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 0L,
                lastError = "SocketTimeoutException: read timed out",
            )
        )
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }

        repo.refreshBetaStatus(session, force = true).getOrThrow()

        assertNull(observationDao.get(ACCOUNT, "com.a")!!.lastError)
    }

    @Test
    fun `refreshBetaStatus counts apps without a beta program in the account totals`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.gone")) }
        repo.refreshApps()
        pageHtml = { pkg ->
            if (pkg == "com.gone") """<html><body>The requested URL was not found.</body></html>"""
            else """<html><body><form id="joinForm"></form></body></html>"""
        }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(2, summary.checked)
        assertEquals(1, summary.notJoined)
        assertEquals(1, summary.noProgram)
        assertEquals(LiveBetaStatus.NO_PROGRAM, observationDao.get(ACCOUNT, "com.gone")!!.liveStatus)
    }

    @Test
    fun `refreshBetaStatus skips fresh observations unless forced`() = runTest {
        val repo = repository(now = 10_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.NOT_JOINED,
                checkedAt = 9_000L,
                lastError = null,
            )
        )
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }

        val throttled = repo.refreshBetaStatus(session).getOrThrow()
        assertEquals(0, throttled.checked)

        // The user may have joined or left a beta outside the app, so a manual
        // "Scan now" must re-check even a fresh observation.
        val forced = repo.refreshBetaStatus(session, force = true).getOrThrow()
        assertEquals(1, forced.checked)
        assertEquals(ObservedMembership.JOINED, observationDao.get(ACCOUNT, "com.a")!!.observedMembership)
    }

    @Test
    fun `refreshSingleBetaStatus re-checks one app immediately even when its observation is fresh`() = runTest {
        val repo = repository(now = 10_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        // Fresh observation, well inside the TTL — a batch scan would skip it,
        // but the user just visited the beta page so it must be re-read now.
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.NOT_JOINED,
                checkedAt = 9_999L,
                lastError = null,
            )
        )
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }

        val result = repo.refreshSingleBetaStatus(session, "com.a")

        assertTrue(result.isSuccess)
        val observation = observationDao.get(ACCOUNT, "com.a")!!
        assertEquals(ObservedMembership.JOINED, observation.observedMembership)
        assertEquals(10_000L, observation.checkedAt)
    }

    @Test
    fun `refreshSingleBetaStatus stamps a fetch failure without touching the stored status`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1_000L,
                lastError = null,
            )
        )
        failingPackages += "com.a"

        val result = repo.refreshSingleBetaStatus(session, "com.a")

        assertTrue(result.exceptionOrNull() is DataError.Local)
        val observation = observationDao.get(ACCOUNT, "com.a")!!
        assertEquals("RuntimeException: network error", observation.lastError)
        assertEquals(ObservedMembership.JOINED, observation.observedMembership)
        assertEquals(1_000L, observation.checkedAt)
    }

    @Test
    fun `refreshSingleBetaStatus is rejected while a full scan holds the lock`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        var single: Result<Unit>? = null
        onFetch = {
            if (single == null) single = repo.refreshSingleBetaStatus(session, "com.a")
        }

        repo.refreshBetaStatus(session).getOrThrow()

        assertTrue(single!!.exceptionOrNull() is DataError.ScanInProgress)
    }

    @Test
    fun `refreshBetaStatus excludes removed packages from new account totals`() = runTest {
        val repo = repository(now = 10_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        // A dormant observation must not inflate new totals.
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.earlier",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 9_999L,
                lastError = null,
            )
        )
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session, force = true).getOrThrow()

        assertEquals(1, summary.checked)
        assertEquals(0, summary.joined)
        assertEquals(1, summary.notJoined)
    }

    @Test
    fun `refreshBetaStatus reports a transition when a full program opens`() = runTest {
        val repo = repository(now = 100 * 3_600_000L)
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = ACCOUNT,
                packageName = "com.a",
                liveStatus = LiveBetaStatus.FULL,
                observedMembership = ObservedMembership.NOT_JOINED,
                checkedAt = 0L,
                lastError = null,
            )
        )
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        // com.b is a first sighting, not a change, so only com.a transitions.
        assertEquals(
            listOf(StatusTransition("com.a", LiveBetaStatus.FULL, LiveBetaStatus.OPEN)),
            summary.transitions,
        )
    }

    @Test
    fun `refreshBetaStatus scans all due apps in one run when uncapped`() = runTest {
        val repo = repository()
        scanner.result = { (1..35).map { app("com.app$it") } }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(35, summary.checked)
    }

    @Test
    fun `refreshBetaStatus caps a run when a cap is given`() = runTest {
        val repo = repository()
        scanner.result = { (1..35).map { app("com.app$it") } }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }

        val summary = repo.refreshBetaStatus(session, cap = 10).getOrThrow()

        assertEquals(10, summary.checked)
    }

    @Test
    fun `second full fetch and labels stay in list order including equal labels`() = runTest {
        val first = listOf(app("z", "Zulu"), app("a", "Alpha"), app("sys", isSystem = true, installerPackage = null))
        scanner.result = { first }
        pageHtml = { """<form id="leaveForm"></form>""" }
        repository(now = 1).apply {
            refreshApps()
            assertEquals(2, refreshBetaStatus(session, force = true).getOrThrow().checked)
        }
        val repo = repository(now = 100_000_000)
        repo.refreshSingleBetaStatus(session, "a").getOrThrow()
        val new = (10..41).map { app("m$it", "Middle") }
        scanner.result = { first + new.reversed() }
        repo.refreshApps()
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        val labels = mutableListOf<String>()
        repo.refreshBetaStatus(session, force = true) { event ->
            if (event is ScanEvent.Plan) labels += event.targets.map { it.label }
        }.getOrThrow()
        assertEquals(listOf("a") + new.map { it.packageName } + "z", fetched)
        assertEquals(listOf("Alpha") + new.map { it.label } + "Zulu", labels)
    }

    @Test
    fun `incremental selection leaves fresh out and caps only periodic work`() = runTest {
        val repo = repository(now = 100_000_000)
        val new = (10..41).map { "m$it" }
        scanner.result = { (new + listOf("a", "z")).reversed().map { app(it) } }
        repo.refreshApps()
        pageHtml = { """<form id="leaveForm"></form>""" }
        repository(now = 1).refreshSingleBetaStatus(session, "z").getOrThrow()
        repo.refreshSingleBetaStatus(session, "a").getOrThrow()
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        val expected = new + "z"
        repo.refreshBetaStatus(session).getOrThrow()
        assertEquals(expected, fetched)
        observationDao.deleteAll()
        repository(now = 1).refreshSingleBetaStatus(session, "z").getOrThrow()
        repo.refreshSingleBetaStatus(session, "a").getOrThrow()
        fetched.clear()
        repo.refreshBetaStatus(session, cap = 30).getOrThrow()
        assertEquals(expected.take(30), fetched)
    }

    @Test
    fun `refreshBetaStatus reports scan progress with app labels`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a", "Alpha"), app("com.b", "Beta")) }
        repo.refreshApps()
        val events = mutableListOf<ScanEvent>()
        repo.refreshBetaStatus(session) { events += it }.getOrThrow()
        val plan = events.filterIsInstance<ScanEvent.Plan>().single()
        assertEquals(listOf("Alpha", "Beta"), plan.targets.map { it.label })
        assertEquals(plan.targets.map { it.packageName }, events.filterIsInstance<ScanEvent.Page>().map { it.packageName })
    }

    @Test
    fun `batch publishes the fixed list then only committed pages and the last failure`() = runTest {
        val events = mutableListOf<ScanEvent>()
        val repo = repository(ownsSession = { assertTrue(events.isEmpty()); true })
        scanner.result = { listOf(app("a", " "), app("b", "Beta"), app("c", "Charlie")) }
        repo.refreshApps()
        pageHtml = { if (it == "a") "<form id=leaveForm>" else "<form id=joinForm>" }
        failingPackages += "c"
        val writes = mutableListOf<Int>()
        observationDao.beforeUpsert = { writes += events.size }
        val summary = repo.refreshBetaStatus(session, onEvent = { events += it }).getOrThrow()
        assertEquals(ScanEvent.Admitted, events.firstOrNull())
        assertEquals(listOf("a", "Beta", "Charlie"), (events[1] as ScanEvent.Plan).targets.map { it.label })
        assertEquals(listOf(2, 3), writes)
        assertEquals(listOf(
            PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.JOINED),
            PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED),
            PageResult.Failed,
        ), events.filterIsInstance<ScanEvent.Page>().map { it.result })
        assertEquals(2, summary.checked)
        assertNull(observationDao.get(ACCOUNT, "c"))
        assertEquals(ScanEvent.Sealed, events.last())
    }

    @Test
    fun `no events on refusals and no invented success on write failure or login`() = runTest {
        val events = mutableListOf<ScanEvent>()
        val sink: (ScanEvent) -> Unit = { events += it }
        repository(blockedUntil = { 100 }).refreshBetaStatus(session, onEvent = sink)
        repository(ownsSession = { false }).refreshBetaStatus(session, onEvent = sink)
        assertTrue(events.isEmpty())
        val repo = repository()
        scanner.result = { listOf(app("a")) }
        repo.refreshApps()
        onFetch = {
            val before = events.size
            repo.refreshBetaStatus(session, onEvent = sink)
            assertEquals(before, events.size)
        }
        observationDao.writeFailure = java.io.IOException()
        pageHtml = { "<form id=joinForm>" }
        assertTrue(repo.refreshBetaStatus(session, onEvent = sink).isFailure)
        assertEquals(ScanEvent.Admitted, events.firstOrNull())
        pageHtml = { "<input id=identifierId>" }
        repo.refreshBetaStatus(session, onEvent = sink).getOrThrow()
        assertTrue(events.none { it is ScanEvent.Page })
        assertTrue(events.contains(ScanEvent.Expired))
    }

    @Test
    fun `cancel during the accepted write keeps the open transition and releases the scan lock`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("a"), app("b")) }
        repo.refreshApps()
        observationDao.upsert(BetaObservationEntity(ACCOUNT, "a", LiveBetaStatus.FULL,
            ObservedMembership.NOT_JOINED, 1, null))
        pageHtml = { "<form id=joinForm>" }
        val run = org.jarsi.betascout.work.ScanAttempt(java.util.UUID.randomUUID(), 0, false, false)
        val store = org.jarsi.betascout.work.ScanRunStore()
        observationDao.beforeUpsert = {
            assertTrue(run.cancel())
            delay(10)
        }
        var changes = emptyList<StatusTransition>()
        val summary = run.periodicPages(onStopped = {
            assertFalse(repo.scanRunning.value)
            changes = it
        }) {
            repo.refreshBetaStatus(session, force = true) { store.publish(run, it, 1) }
        }
        assertNull(summary)
        assertEquals(LiveBetaStatus.OPEN, observationDao.get(ACCOUNT, "a")?.liveStatus)
        assertNull(observationDao.get(ACCOUNT, "b"))
        assertEquals(1, run.frame.value.done)
        assertEquals(listOf(StatusTransition("a", LiveBetaStatus.FULL, LiveBetaStatus.OPEN)), changes)
    }

    @Test
    fun `blocked final page carries the reason and keeps the cooldown`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("a")) }
        repo.refreshApps()
        rateLimitedPackages += "a"
        val events = mutableListOf<ScanEvent>()
        repo.refreshBetaStatus(session, onEvent = { events += it }).getOrThrow()
        assertTrue(events.contains(ScanEvent.Page("a", PageResult.Failed, ScanEnd.BLOCKED)))
        assertEquals(42L + 3_600_000, savedBlockedUntil)
    }

    @Test
    fun `records each observation as soon as it is scraped`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        val seenDuringScan = mutableListOf<String?>()
        onFetch = { pkg ->
            // What com.a looks like in the DB while com.b is still being fetched.
            if (pkg == "com.b") seenDuringScan += observationDao.get(ACCOUNT, "com.a")?.packageName
        }

        repo.refreshBetaStatus(session).getOrThrow()

        assertEquals(listOf<String?>("com.a"), seenDuringScan)
    }

    @Test
    fun `a run that dies mid-scan keeps the observations recorded so far`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        onFetch = { pkg -> if (pkg == "com.b") throw IllegalStateException("boom") }

        val result = repo.refreshBetaStatus(session)

        assertTrue(result.exceptionOrNull() is DataError.Local)
        assertEquals(
            ObservedMembership.NOT_JOINED,
            observationDao.get(ACCOUNT, "com.a")!!.observedMembership,
        )
        assertNull(observationDao.get(ACCOUNT, "com.b"))
    }

    @Test
    fun `a cancelled scan keeps completed observations and releases the scan lock`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        lateinit var job: Job
        onFetch = { pkg ->
            if (pkg == "com.b") {
                job.cancel()
                // First suspension point after the cancel → CancellationException here.
                delay(1)
            }
        }
        job = launch { repo.refreshBetaStatus(session) }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(
            ObservedMembership.NOT_JOINED,
            observationDao.get(ACCOUNT, "com.a")!!.observedMembership,
        )
        assertNull(observationDao.get(ACCOUNT, "com.b"))
        // The finally block released the lock: a follow-up scan must not be rejected.
        assertTrue(repo.refreshBetaStatus(session, force = true).isSuccess)
    }

    @Test
    fun `scanRunning reflects the scan lock across a cancelled run`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        assertEquals(false, repo.scanRunning.value)
        val seenWhileScanning = mutableListOf<Boolean>()
        lateinit var job: Job
        onFetch = { pkg ->
            seenWhileScanning += repo.scanRunning.value
            if (pkg == "com.b") {
                job.cancel()
                delay(1)
            }
        }
        job = launch { repo.refreshBetaStatus(session) }
        job.join()

        // True during the run, false again once the cancelled run has unwound —
        // the account screen gates its scan buttons on this.
        assertEquals(listOf(true, true), seenWhileScanning)
        assertEquals(false, repo.scanRunning.value)
    }

    @Test
    fun `clearAllObservations deletes every account's observations including orphaned keys`() = runTest {
        // Cookie-hash fallback keys change across re-logins, so rows can be
        // orphaned under keys no caller knows anymore; sign-out wipes them all.
        val repo = repository()
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = "a@example.com",
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1L,
                lastError = null,
            )
        )
        observationDao.upsert(
            BetaObservationEntity(
                accountKey = "cookie:0123abcd",
                packageName = "com.a",
                liveStatus = LiveBetaStatus.OPEN,
                observedMembership = ObservedMembership.JOINED,
                checkedAt = 1L,
                lastError = null,
            )
        )

        val result = repo.clearAllObservations()

        assertTrue(result.isSuccess)
        assertNull(observationDao.get("a@example.com", "com.a"))
        assertNull(observationDao.get("cookie:0123abcd", "com.a"))
    }

    @Test
    fun `an active Google-block cooldown rejects the scan without any fetch`() = runTest {
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        val repo = repository(now = 1_000L, blockedUntil = { 2_000L })
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()

        val result = repo.refreshBetaStatus(session)

        assertTrue(result.exceptionOrNull() is DataError.ScanBlocked)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `an expired block cooldown does not reject the scan`() = runTest {
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        val repo = repository(now = 1_000L, blockedUntil = { 500L })
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()

        val result = repo.refreshBetaStatus(session)

        assertTrue(result.isSuccess)
        assertEquals(listOf("com.a"), fetched)
    }

    @Test
    fun `a rate-limited run persists the block cooldown`() = runTest {
        val repo = repository(now = 1_000L)
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        rateLimitedPackages += "com.a"

        repo.refreshBetaStatus(session)

        assertEquals(1_000L + 60 * 60 * 1_000L, savedBlockedUntil)
    }

    @Test
    fun `an active block cooldown rejects the single-app re-check too`() = runTest {
        val fetched = mutableListOf<String>()
        onFetch = { fetched += it }
        val repo = repository(now = 1_000L, blockedUntil = { 2_000L })

        val result = repo.refreshSingleBetaStatus(session, "com.a")

        assertTrue(result.exceptionOrNull() is DataError.ScanBlocked)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `a rate-limited single-app re-check persists the block cooldown`() = runTest {
        val repo = repository(now = 1_000L)
        rateLimitedPackages += "com.a"

        repo.refreshSingleBetaStatus(session, "com.a")

        assertEquals(1_000L + 60 * 60 * 1_000L, savedBlockedUntil)
    }

    @Test
    fun `withScanLock waits for the running scan and rejects scans started meanwhile`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        var lockCompletedDuringScan: Boolean? = null
        onFetch = {
            // Probed from inside the scan: the lock is held, so a waiter must
            // still be suspended.
            val probe = async { repo.withScanLock { } }
            lockCompletedDuringScan = probe.isCompleted
            probe.cancel()
        }

        repo.refreshBetaStatus(session).getOrThrow()
        var scanDuringLock: Result<*>? = null
        repo.withScanLock {
            // A scan attempted while sign-out holds the lock must bounce off
            // instead of running against a half-wiped account.
            scanDuringLock = repo.refreshBetaStatus(session)
        }

        assertEquals(false, lockCompletedDuringScan)
        assertTrue(scanDuringLock!!.exceptionOrNull() is DataError.ScanInProgress)
    }

    @Test
    fun `refreshApps replaces cache and drops uninstalled apps`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.old")) }
        repo.refreshApps()
        scanner.result = { listOf(app("com.new")) }

        val result = repo.refreshApps()

        assertTrue(result.isSuccess)
        assertEquals(listOf("com.new"), installedDao.state.value.keys.toList())
    }

    @Test
    fun `refreshApps maps scanner failure to DataError`() = runTest {
        val repo = repository()
        scanner.result = { throw RuntimeException("boom") }

        val result = repo.refreshApps()

        assertTrue(result.exceptionOrNull() is DataError.Scan)
    }

    @Test
    fun `setUserState creates status row with defaults when missing`() = runTest {
        val repo = repository()

        repo.setUserState("com.whatsapp", UserBetaState.FULL)

        val status = userDao.get("com.whatsapp")!!
        assertEquals(UserBetaState.FULL, status.state)
        assertEquals(false, status.watching)
        assertEquals(7, status.reminderIntervalDays)
    }

    @Test
    fun `setWatching updates interval but preserves other fields`() = runTest {
        scanner.result = { listOf(app("com.whatsapp")) }
        val repo = repository()
        repo.setUserState("com.whatsapp", UserBetaState.JOINED)
        repo.setUserNote("com.whatsapp", "my note")

        repo.setWatching("com.whatsapp", watching = true, reminderIntervalDays = 14)

        val status = userDao.get("com.whatsapp")!!
        assertEquals(UserBetaState.JOINED, status.state)
        assertEquals("my note", status.userNote)
        assertEquals(true, status.watching)
        assertEquals(14, status.reminderIntervalDays)
    }

    @Test
    fun `setWatching keeps previous interval when none given`() = runTest {
        scanner.result = { listOf(app("com.whatsapp")) }
        val repo = repository()
        repo.setWatching("com.whatsapp", watching = true, reminderIntervalDays = 14)

        repo.setWatching("com.whatsapp", watching = false)

        assertEquals(14, userDao.get("com.whatsapp")!!.reminderIntervalDays)
    }

    @Test
    fun `markCheckedNow stamps current time`() = runTest {
        val repo = repository(now = 123L)

        repo.markCheckedNow("com.whatsapp")

        assertEquals(123L, userDao.get("com.whatsapp")!!.lastCheckedByUser)
    }

    @Test
    fun `a single re-check aborts inside the scan lock once the account has signed out`() = runTest {
        // The detail screen reads the session before it reaches the scan lock, and
        // sign-out (which cancels only the WorkManager scans) can complete its wipe
        // in that window. The re-check must then stop instead of fetching Google
        // with the dead cookies and writing a membership row for the signed-out
        // account back into the freshly emptied table.
        val repo = repository()
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }
        var fetches = 0
        onFetch = { fetches++ }
        currentAccountKey.value = null

        val result = repo.refreshSingleBetaStatus(session, "com.whatsapp")

        // StaleSession, not NeedsLogin: the detail screen clears the stored session
        // on NeedsLogin, which here would wipe whatever account signed in meanwhile.
        assertTrue("expected StaleSession, was ${result.exceptionOrNull()}", result.exceptionOrNull() is DataError.StaleSession)
        assertEquals(0, fetches)
        assertTrue(observationDao.getAll().isEmpty())
    }

    @Test
    fun `a scan refused while another runs is placed before that scan's end`() = runTest {
        // The refused run's caller records "did not run" some time later; the
        // running scan's caller records "got through" some time later too. Which
        // came first is settled here, at the lock: the refusal, always — or it
        // would outlive the very scan that answers it.
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        var refused: Result<*>? = null
        onFetch = { refused = repo.refreshBetaStatus(session) }

        val summary = repo.refreshBetaStatus(session).getOrThrow()

        val refusal = refused!!.exceptionOrNull() as DataError.ScanInProgress
        assertTrue("no ticket for the refusal", refusal.scanTicket > 0)
        assertTrue(
            "refused at ${refusal.scanTicket}, ended at ${summary.ticket}",
            refusal.scanTicket < summary.ticket,
        )
    }

    @Test
    fun `a scan refused after another ended is placed after it`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()

        val summary = repo.refreshBetaStatus(session).getOrThrow()
        var refused: Result<*>? = null
        // Something else holds the lock now (a sign-out, a single re-check).
        repo.withScanLock { refused = repo.refreshBetaStatus(session) }

        val refusal = refused!!.exceptionOrNull() as DataError.ScanInProgress
        assertTrue(
            "ended at ${summary.ticket}, refused at ${refusal.scanTicket}",
            summary.ticket in 1 until refusal.scanTicket,
        )
    }

    @Test
    fun `a scan refused for the cooldown says when, and a failed one when it ended`() = runTest {
        val blocked = repository(now = 1_000L, blockedUntil = { 5_000L }).refreshBetaStatus(session)
        assertTrue((blocked.exceptionOrNull() as DataError.ScanBlocked).scanTicket > 0)

        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        onFetch = { throw IllegalStateException("boom") }
        val failed = repo.refreshBetaStatus(session)
        val ticket = (failed.exceptionOrNull() as? DataError)?.scanTicket
        // Either the page failure was absorbed into the summary, or the run
        // failed as a whole: both say when the lock was let go.
        assertTrue(
            "was $failed",
            failed.getOrNull()?.ticket?.let { it > 0 } ?: (ticket != null && ticket > 0),
        )
    }

    @Test
    fun `a scan aborts inside the scan lock once the account has signed out`() = runTest {
        // A pull-to-refresh can enqueue its scan after sign-out has cancelled
        // the scans. That run reads the session while it is still stored and
        // reaches the scan lock only after the cleanup, which holds the lock,
        // is through. It must then stop: no fetch with the old cookies, and no
        // observation written back for the account that has just been wiped.
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }
        var fetches = 0
        onFetch = { fetches++ }
        currentAccountKey.value = null

        val result = repo.refreshBetaStatus(session)

        assertTrue(
            "expected StaleSession, was ${result.exceptionOrNull()}",
            result.exceptionOrNull() is DataError.StaleSession,
        )
        assertEquals(0, fetches)
        assertTrue(observationDao.getAll().isEmpty())
        // The lock is free again for whoever signs in.
        assertFalse(repo.scanRunning.value)
        currentAccountKey.value = ACCOUNT
        assertEquals(1, repo.refreshBetaStatus(session).getOrThrow().checked)
    }

    @Test
    fun `a scan for a different signed-in account is refused too`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        var fetches = 0
        onFetch = { fetches++ }
        currentAccountKey.value = OTHER_ACCOUNT

        val result = repo.refreshBetaStatus(session)

        assertTrue(result.exceptionOrNull() is DataError.StaleSession)
        assertEquals(0, fetches)
        assertTrue(observationDao.getAll().isEmpty())
    }

    @Test
    fun `a scan made for an earlier sign-in of the same account stops inside the scan lock`() = runTest {
        // A background run read its session and was on its way to the scan
        // lock when the user signed in again, as the same account. The account
        // matches; the session is another one. The run must not fetch with the
        // old cookies, and must not sit on the lock while the scan started by
        // the new sign-in is turned away.
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="leaveForm"></form></body></html>""" }
        var fetches = 0
        onFetch = { fetches++ }
        signedInGeneration = session.generation + 1

        val result = repo.refreshBetaStatus(session)

        assertTrue(
            "expected StaleSession, was ${result.exceptionOrNull() ?: result.getOrNull()}",
            result.exceptionOrNull() is DataError.StaleSession,
        )
        assertEquals(0, fetches)
        // The lock is free for the new sign-in's own scan.
        assertFalse(repo.scanRunning.value)
        val current = session.copy(generation = signedInGeneration)
        assertEquals(1, repo.refreshBetaStatus(current).getOrThrow().checked)
    }

    @Test
    fun `a single re-check made for an earlier sign-in of the same account is refused too`() = runTest {
        val repo = repository()
        var fetches = 0
        onFetch = { fetches++ }
        signedInGeneration = session.generation + 1

        val result = repo.refreshSingleBetaStatus(session, "com.whatsapp")

        assertTrue(
            "expected StaleSession, was ${result.exceptionOrNull() ?: result.getOrNull()}",
            result.exceptionOrNull() is DataError.StaleSession,
        )
        assertEquals(0, fetches)
        assertTrue(observationDao.getAll().isEmpty())
    }

    @Test
    fun `a single re-check for a different signed-in account is refused too`() = runTest {
        val repo = repository()
        var fetches = 0
        onFetch = { fetches++ }
        currentAccountKey.value = OTHER_ACCOUNT

        val result = repo.refreshSingleBetaStatus(session, "com.whatsapp")

        assertTrue(result.exceptionOrNull() is DataError.StaleSession)
        assertEquals(0, fetches)
    }

    @Test
    fun `ensureSeeded loads seed into beta dao`() = runTest {
        val repo = repository(seedJson = {
            """{"programs":[{"packageName":"com.whatsapp","appName":"WhatsApp"}]}"""
        })

        val result = repo.ensureSeeded()

        assertTrue(result.isSuccess)
        assertEquals(1, betaDao.count())
    }

    @Test
    fun `ensureSeeded maps failure to DataError`() = runTest {
        val repo = repository(seedJson = { throw IllegalStateException("asset missing") })

        val result = repo.ensureSeeded()

        assertTrue(result.exceptionOrNull() is DataError.Local)
    }

    @Test
    fun `enabling watch stamps lastRemindedAt so the first reminder waits a full interval`() = runTest {
        scanner.result = { listOf(app("com.whatsapp")) }
        val repo = repository(now = 500L)

        repo.setWatching("com.whatsapp", watching = true)

        assertEquals(500L, userDao.get("com.whatsapp")!!.lastRemindedAt)
    }

    @Test
    fun `re-enabling a watch restarts the reminder interval`() = runTest {
        scanner.result = { listOf(app("com.whatsapp")) }
        repository(now = 500L).setWatching("com.whatsapp", watching = true)
        repository(now = 600L).setWatching("com.whatsapp", watching = false)

        repository(now = 9_000L).setWatching("com.whatsapp", watching = true)

        // The reminder clock restarts on re-activation, so the next reminder
        // waits a full interval instead of firing on the next daily run.
        assertEquals(9_000L, userDao.get("com.whatsapp")!!.lastRemindedAt)
    }

    @Test
    fun `changing the interval while watching does not restart the reminder clock`() = runTest {
        scanner.result = { listOf(app("com.whatsapp")) }
        repository(now = 500L).setWatching("com.whatsapp", watching = true)

        repository(now = 900L).setWatching("com.whatsapp", watching = true, reminderIntervalDays = 14)

        assertEquals(500L, userDao.get("com.whatsapp")!!.lastRemindedAt)
    }

    @Test
    fun `an overlapping scan is rejected instead of running in parallel`() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a"), app("com.b")) }
        repo.refreshApps()
        pageHtml = { """<html><body><form id="joinForm"></form></body></html>""" }
        var active = 0
        var maxActive = 0
        onFetch = {
            active++
            maxActive = maxOf(maxActive, active)
            // A real suspension (yield() is a no-op on an unconfined dispatcher)
            // so the other scan gets a chance to interleave its fetches.
            delay(1)
            active--
        }

        // The manual and the periodic worker can fire simultaneously; both go
        // through this shared repository instance.
        val manual = async { repo.refreshBetaStatus(session, force = true) }
        val periodic = async { repo.refreshBetaStatus(session, cap = 30) }
        val manualResult = manual.await()
        val periodicResult = periodic.await()

        assertTrue(manualResult.isSuccess)
        // The loser is rejected outright: queueing it would re-hit Google with a
        // second full pass right after the first one finishes.
        assertTrue(periodicResult.exceptionOrNull() is DataError.ScanInProgress)
        assertEquals(1, maxActive)
    }

    @Test
    fun `a reminder preserves a note saved while its write is pending`() = runTest {
        val pkg = "example.app"
        val repo = repository(now = 900L)
        repo.setUserNote(pkg, "before").getOrThrow()
        userDao.beforeWrite = {
            userDao.beforeWrite = {}
            repo.setUserNote(pkg, "after").getOrThrow()
        }
        repo.markReminded(listOf(pkg)).getOrThrow()
        assertEquals("after", userDao.get(pkg)?.userNote)
        assertEquals(900L, userDao.get(pkg)?.lastRemindedAt)
    }

    @Test
    fun `competing scan cannot fetch between reading the cooldown and entering the lock`() = runTest {
        for (batchFirst in listOf(true, false)) {
            val read = kotlinx.coroutines.CompletableDeferred<Unit>()
            val proceed = kotlinx.coroutines.CompletableDeferred<Unit>()
            savedBlockedUntil = null
            val repo = repository(blockedUntil = {
                val snapshot = savedBlockedUntil
                if (!read.isCompleted) {
                    read.complete(Unit)
                    proceed.await()
                }
                snapshot
            })
            val pkg = "example.app"
            scanner.result = { listOf(app(pkg)) }
            repo.refreshApps().getOrThrow()
            rateLimitedPackages += pkg
            var fetches = 0
            onFetch = { fetches++ }
            val first = async {
                if (batchFirst) repo.refreshBetaStatus(session, force = true)
                else repo.refreshSingleBetaStatus(session, pkg)
            }
            read.await()
            if (batchFirst) repo.refreshSingleBetaStatus(session, pkg)
            else repo.refreshBetaStatus(session, force = true)
            proceed.complete(Unit)
            first.await()
            assertEquals(1, fetches)
            assertTrue(savedBlockedUntil != null)
        }
    }

    @Test
    fun `markReminded stamps lastRemindedAt for all given packages`() = runTest {
        val repo = repository(now = 900L)
        repo.setUserState("com.whatsapp", UserBetaState.JOINED)

        val result = repo.markReminded(listOf("com.whatsapp", "com.other"))

        assertTrue(result.isSuccess)
        assertEquals(900L, userDao.get("com.whatsapp")!!.lastRemindedAt)
        assertEquals(900L, userDao.get("com.other")!!.lastRemindedAt)
        assertEquals(UserBetaState.JOINED, userDao.get("com.whatsapp")!!.state)
    }

    @Test
    fun admissionChecksNeverAdvertiseARunningScan() = runTest {
        for (result in listOf("blocked", "stale", "unreadable", "admitted")) {
            val cooldown = kotlinx.coroutines.CompletableDeferred<Long?>()
            val ownership = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val repo = repository(
                blockedUntil = { cooldown.await() },
                ownsSession = { ownership.await() },
            )
            val run = async { repo.refreshBetaStatus(session, force = true) }
            testScheduler.runCurrent()
            assertFalse(run.isCompleted)
            assertFalse(repo.scanRunning.value)
            cooldown.complete(if (result == "blocked") 999L else null)
            testScheduler.runCurrent()
            assertFalse(repo.scanRunning.value)
            if (result == "unreadable") ownership.completeExceptionally(java.io.IOException())
            else ownership.complete(result == "admitted")
            val error = run.await().exceptionOrNull()
            when (result) {
                "blocked" -> assertTrue(error is DataError.ScanBlocked)
                "stale" -> assertTrue(error is DataError.StaleSession)
                "unreadable" -> assertTrue(error is DataError.UnreadableSession)
                else -> assertTrue(error == null)
            }
            assertFalse(repo.scanRunning.value)
        }
    }

    @Test
    fun failedObservationWriteKeepsTheTicketAndLogsOnlySafeLocalDetails() = runTest {
        val repo = repository()
        scanner.result = { listOf(app("com.a")) }
        repo.refreshApps()
        pageHtml = { """<form id="joinForm"></form>""" }
        for (message in listOf("No space left on device", "test@example.test SID=secret token=value <html>")) {
            observationDao.writeFailure = java.io.IOException(message)
            val failure = repo.refreshBetaStatus(session).exceptionOrNull() as DataError.Local
            assertTrue(failure.scanTicket > 0)
        }
        assertEquals(listOf("IOException: No space left on device", "IOException"), diagnostics)
    }
}
