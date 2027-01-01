package org.jarsi.betascout.domain

import androidx.lifecycle.SavedStateHandle
import org.jarsi.betascout.R
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.work.SlotEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun overview(
    packageName: String,
    watching: Boolean = true,
    membership: ObservedMembership = ObservedMembership.NOT_JOINED,
) = AppBetaOverview(
    app = InstalledAppInfo(
        packageName = packageName,
        label = packageName,
        versionName = "1.0",
        versionCode = 1L,
        installerPackage = null,
        isSystem = false,
        hasLauncher = true,
        lastScanned = 0L,
    ),
    userStatus = UserBetaStatusInfo(packageName = packageName, watching = watching),
    observation = BetaObservation(
        accountKey = "user@example.com",
        packageName = packageName,
        liveStatus = LiveBetaStatus.OPEN,
        observedMembership = membership,
        checkedAt = 0L,
    ),
)

private fun opened(packageName: String, from: LiveBetaStatus = LiveBetaStatus.FULL) =
    StatusTransition(packageName, from = from, to = LiveBetaStatus.OPEN)

class SlotOpenPolicyTest {
    @Test fun reminderDeliveryRefreshesPostsAndStampsOnlyInstalledApps() = kotlinx.coroutines.test.runTest {
        var success = false
        val posted = mutableListOf<String>()
        val stamped = mutableListOf<String>()
        val repo = object : AppRepository by org.jarsi.betascout.ui.applist.FakeAppRepository() {
            override suspend fun refreshApps() =
                if (success) Result.success(Unit) else Result.failure(Exception("mirror"))
            override suspend fun getApps() = listOf(overview("x.a"),
                overview("x.b").copy(app = UninstalledApp("x.b", "B"), trackId = "id"))
            override suspend fun markReminded(packageNames: List<String>): Result<Unit> {
                stamped.addAll(packageNames)
                return Result.success(Unit)
            }
        }
        suspend fun run() = org.jarsi.betascout.work.deliverReminders(repo, { Long.MAX_VALUE }, { true }) {
            pkg, _, _ -> posted += pkg
        }
        assertTrue(!run())
        assertTrue(posted.isEmpty() && stamped.isEmpty())
        success = true
        assertTrue(run())
        assertEquals(listOf("x.a"), posted)
        assertEquals(posted, stamped)
    }

    @Test fun slotTapChecksIdentityOnlyOnEntryAndAllowsCurrentFacts() = kotlinx.coroutines.test.runTest {
        val session = PlaySession("user@example.com", "fixture", 7)
        val current = overview("x.a").copy(trackId = "id", app = UninstalledApp("x.a", "A"))
        suspend fun accepts(row: AppBetaOverview?, owner: PlaySession? = session) =
            SlotEntry(SavedStateHandle()).validate("id", "7", { row }, { owner }, { null }) == null
        assertTrue(accepts(current))
        assertTrue(!accepts(null))
        assertTrue(!accepts(current.copy(trackId = "new")))
        assertTrue(!accepts(current, null))
        assertTrue(!accepts(current, PlaySession("new@example.com", "other", 8)))
        assertTrue(accepts(current.copy(observation = null)))
        assertTrue(accepts(current.copy(observation = current.observation!!.copy(liveStatus = LiveBetaStatus.FULL))))
    }

    @Test fun expiredSlotShowsSignInAndDoesNotSaveAdmission() = kotlinx.coroutines.test.runTest {
        val current = overview("x.a").copy(trackId = "id")
        val entry = SlotEntry(SavedStateHandle())
        assertEquals(R.string.account_relogin, entry.validate("id", "7", { current }, { null }) { SessionStanding.EXPIRED })
        assertEquals(R.string.account_signin, entry.validate("id", "7", { current }, { null }) { SessionStanding.SIGNED_OUT })
        assertEquals(R.string.app_not_found, entry.validate("id", "7", { null }, { null }) { SessionStanding.EXPIRED })
    }

    @Test fun joinedAfterTapRecreatesWithoutSecondLookup() = kotlinx.coroutines.test.runTest {
        val handle = SavedStateHandle()
        val session = PlaySession("user@example.com", "fixture", 7)
        val current = overview("x.a").copy(trackId = "id")
        assertEquals(null, SlotEntry(handle).validate("id", "7", { current }, { session }) { null })
        val restored = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
        val joined = overview("x.a", membership = ObservedMembership.JOINED).copy(trackId = "id")
        var reads = 0
        assertEquals(null, SlotEntry(restored).validate("id", "7", { reads++; joined }, { session }) { null })
        assertEquals(0, reads)
    }

    @Test fun installedStarAfterPlanningStillNotifies() {
        val row = overview("x.y").copy(trackId = "new")
        assertEquals(listOf(row), SlotOpenPolicy.notifiable(listOf(opened("x.y")), listOf(row)))
    }

    @Test fun stoppedThenAddedIsADifferentWatch() {
        val row = overview("x.y").copy(app = UninstalledApp("x.y", "X"), trackId = "current")
        fun notify(id: String) = SlotOpenPolicy.notifiable(listOf(opened("x.y").copy(trackId = id)), listOf(row))
        assertEquals(listOf(overview("x.z")), org.jarsi.betascout.work.reminderRows(listOf(row, overview("x.z"))))
        assertTrue(notify("old").isEmpty())
        assertEquals(listOf(row), notify("current"))
    }


    @Test
    fun `notifies for a watched app whose full program opened`() {
        val result = SlotOpenPolicy.notifiable(
            transitions = listOf(opened("com.a")),
            rows = listOf(overview("com.a")),
        )

        assertEquals(listOf("com.a"), result.map { it.app.packageName })
    }

    @Test
    fun `ignores apps the user does not watch`() {
        val result = SlotOpenPolicy.notifiable(
            transitions = listOf(opened("com.a")),
            rows = listOf(overview("com.a", watching = false)),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `ignores transitions that do not end open`() {
        val result = SlotOpenPolicy.notifiable(
            transitions = listOf(
                StatusTransition("com.a", from = LiveBetaStatus.OPEN, to = LiveBetaStatus.FULL),
            ),
            rows = listOf(overview("com.a")),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `ignores apps the scan already sees as joined`() {
        // Joining can happen in the same moment the program opens (leaveForm implies
        // OPEN); telling a tester that space is available would be noise.
        val result = SlotOpenPolicy.notifiable(
            transitions = listOf(opened("com.a")),
            rows = listOf(overview("com.a", membership = ObservedMembership.JOINED)),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `ignores transitions for apps missing from the overview`() {
        val result = SlotOpenPolicy.notifiable(
            transitions = listOf(opened("com.gone")),
            rows = emptyList(),
        )

        assertTrue(result.isEmpty())
    }
}
