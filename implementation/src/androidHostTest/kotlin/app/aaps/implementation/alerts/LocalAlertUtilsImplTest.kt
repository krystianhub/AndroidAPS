package app.aaps.implementation.alerts

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.smsCommunicator.SmsCommunicator
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.implementation.alerts.keys.LocalAlertLongKey
import app.aaps.shared.tests.TestBase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class LocalAlertUtilsImplTest : TestBase() {

    @Mock lateinit var preferences: Preferences
    @Mock lateinit var rh: ResourceHelper
    @Mock lateinit var activePlugin: ActivePlugin
    @Mock lateinit var profileFunction: ProfileFunction
    @Mock lateinit var smsCommunicator: SmsCommunicator
    @Mock lateinit var config: Config
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var notificationManager: NotificationManager
    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var pump: PumpWithConcentration
    @Mock lateinit var pumpDescription: PumpDescription

    private val testScope = CoroutineScope(Dispatchers.Unconfined)
    private lateinit var localAlertUtils: LocalAlertUtilsImpl

    private val now = 100000000L

    companion object {

        @JvmStatic
        @BeforeAll
        fun initializeEnums() {
            // Force enum initialization before any tests run to avoid circular dependency
            // This must happen at class load time, before test methods try to use IntKey
            try {
                // Initialize in dependency order: BooleanKey and StringKey first, then IntKey
                Class.forName("app.aaps.core.keys.BooleanKey")
                Class.forName("app.aaps.core.keys.StringKey")
                Class.forName("app.aaps.core.keys.IntKey")
            } catch (e: Throwable) {
                // Swallow initialization errors - they'll surface in actual test execution
                System.err.println("Warning: Enum initialization failed in test setup: ${e.message}")
            }
        }
    }

    @BeforeEach
    fun setup() {
        localAlertUtils = LocalAlertUtilsImpl(
            aapsLogger,
            preferences,
            rh,
            activePlugin,
            profileFunction,
            smsCommunicator,
            config,
            persistenceLayer,
            dateUtil,
            notificationManager,
            { uiInteraction },
            testScope
        )
        whenever(dateUtil.now()).thenReturn(now)
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.pumpDescription).thenReturn(pumpDescription)
        whenever(pumpDescription.hasCustomUnreachableAlertCheck).thenReturn(false)
        whenever(config.appName).thenReturn(TextRef.Literal("AAPS"))
        whenever(rh.gs(any<TextRef>())).thenReturn("AAPS")
        whenever(rh.gs(any<TextRef>(), any())).thenReturn("Lantus injection overdue")
        runTest {
            whenever(persistenceLayer.insertPumpTherapyEventIfNewByTimestamp(any(), any(), any(), any(), any(), any()))
                .thenReturn(PersistenceLayer.TransactionResult())
        }
    }

    @Test
    fun `preSnoozeAlarms sets next missed readings alarm when expired`() {
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now - 1000)

        localAlertUtils.preSnoozeAlarms()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + 5 * 60 * 1000)
    }

    @Test
    fun `preSnoozeAlarms does not update next missed readings alarm when not expired`() {
        val futureTime = now + 10000
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(futureTime)

        localAlertUtils.preSnoozeAlarms()

        verify(preferences, never()).put(eq(LocalAlertLongKey.NextMissedReadingsAlarm), any())
    }

    @Test
    fun `preSnoozeAlarms sets next pump disconnected alarm when expired`() {
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now + 1000)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now - 1000)

        localAlertUtils.preSnoozeAlarms()

        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now + 5 * 60 * 1000)
    }

    @Test
    fun `preSnoozeAlarms does not update pump disconnected alarm when not expired`() {
        val futureTime = now + 10000
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(futureTime)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(futureTime)

        localAlertUtils.preSnoozeAlarms()

        verify(preferences, never()).put(eq(LocalAlertLongKey.NextPumpDisconnectedAlarm), any())
    }

    @Test
    fun `preSnoozeAlarms updates both alarms when both expired`() {
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now - 1000)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now - 2000)

        localAlertUtils.preSnoozeAlarms()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + 5 * 60 * 1000)
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now + 5 * 60 * 1000)
    }

    @Test
    fun `shortenSnoozeInterval limits missed readings alarm to threshold`() {
        val thresholdMinutes = 30
        val farFutureAlarm = now + T.hours(5).msecs()

        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(farFutureAlarm)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now + 1000)
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(30)

        localAlertUtils.shortenSnoozeInterval()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + T.mins(thresholdMinutes.toLong()).msecs())
    }

    @Test
    fun `shortenSnoozeInterval does not change alarm if already within threshold`() {
        val thresholdMinutes = 30
        val alarmTime = now + T.mins(10).msecs()

        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(alarmTime)
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(30)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(alarmTime)

        localAlertUtils.shortenSnoozeInterval()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, alarmTime)
    }

    @Test
    fun `shortenSnoozeInterval limits pump disconnected alarm to threshold`() {
        val thresholdMinutes = 20
        val farFutureAlarm = now + T.hours(10).msecs()

        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(30)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now + 1000)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(farFutureAlarm)

        localAlertUtils.shortenSnoozeInterval()

        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now + T.mins(thresholdMinutes.toLong()).msecs())
    }

    @Test
    fun `shortenSnoozeInterval handles both alarms correctly`() {
        val missedReadingsThreshold = 25
        val pumpUnreachableThreshold = 35

        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(missedReadingsThreshold)
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(pumpUnreachableThreshold)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now + T.hours(1).msecs())
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now + T.hours(2).msecs())

        localAlertUtils.shortenSnoozeInterval()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + T.mins(missedReadingsThreshold.toLong()).msecs())
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now + T.mins(pumpUnreachableThreshold.toLong()).msecs())
    }

    @Test
    fun `reportPumpStatusRead updates alarm when profile is available`() = runTest {
        val lastDataTime = now - T.mins(5).msecs()
        val thresholdMinutes = 30
        val profile = org.mockito.kotlin.mock<app.aaps.core.interfaces.profile.EffectiveProfile>()

        whenever(profileFunction.getProfile()).thenReturn(profile)
        whenever(pump.lastDataTime).thenReturn(MutableStateFlow(lastDataTime))
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now - 1000)

        localAlertUtils.reportPumpStatusRead()

        val expectedAlarmTime = lastDataTime + T.mins(thresholdMinutes.toLong()).msecs()
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, expectedAlarmTime)
    }

    @Test
    fun `reportPumpStatusRead does not update alarm when profile is null`() = runTest {
        whenever(profileFunction.getProfile()).thenReturn(null)

        localAlertUtils.reportPumpStatusRead()

        verify(preferences, never()).put(any<LocalAlertLongKey>(), any<Long>())
    }

    @Test
    fun `reportPumpStatusRead does not decrease alarm time`() = runTest {
        val lastDataTime = now - T.mins(5).msecs()
        val thresholdMinutes = 30
        val futureAlarmTime = now + T.hours(2).msecs()
        val profile = org.mockito.kotlin.mock<app.aaps.core.interfaces.profile.EffectiveProfile>()

        whenever(profileFunction.getProfile()).thenReturn(profile)
        whenever(pump.lastDataTime).thenReturn(MutableStateFlow(lastDataTime))
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(futureAlarmTime)

        localAlertUtils.reportPumpStatusRead()

        // Should not update because futureAlarmTime is already later than earliestAlarmTime
        verify(preferences, never()).put(eq(LocalAlertLongKey.NextPumpDisconnectedAlarm), any())
    }

    @Test
    fun `preSnoozeAlarms uses exact 5 minute snooze`() {
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now - 1000)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now - 1000)

        localAlertUtils.preSnoozeAlarms()

        val expectedSnooze = now + 5 * 60 * 1000
        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, expectedSnooze)
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, expectedSnooze)
    }

    @Test
    fun `shortenSnoozeInterval handles edge case with zero threshold`() {
        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(0)
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(0)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(now + 1000)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(now + 1000)

        localAlertUtils.shortenSnoozeInterval()

        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now)
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now)
    }

    @Test
    fun `shortenSnoozeInterval uses minimum of current alarm and threshold`() {
        val thresholdMinutes = 30
        val currentAlarmClose = now + T.mins(10).msecs()
        val currentAlarmFar = now + T.mins(50).msecs()

        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(thresholdMinutes)

        // Test with close alarm - should keep it
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(currentAlarmClose)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(currentAlarmClose)
        localAlertUtils.shortenSnoozeInterval()
        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, currentAlarmClose)
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, currentAlarmClose)

        // Test with far alarm - should shorten it
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(currentAlarmFar)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(currentAlarmFar)
        localAlertUtils.shortenSnoozeInterval()
        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + T.mins(thresholdMinutes.toLong()).msecs())
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, now + T.mins(thresholdMinutes.toLong()).msecs())
    }

    @Test
    fun `reportPumpStatusRead calculates earliest alarm time correctly`() = runTest {
        val lastDataTime = now - T.mins(10).msecs()
        val thresholdMinutes = 40
        val currentAlarmTime = now + T.mins(5).msecs()
        val profile = org.mockito.kotlin.mock<app.aaps.core.interfaces.profile.EffectiveProfile>()

        whenever(profileFunction.getProfile()).thenReturn(profile)
        whenever(pump.lastDataTime).thenReturn(MutableStateFlow(lastDataTime))
        whenever(preferences.get(IntKey.AlertsPumpUnreachableThreshold)).thenReturn(thresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextPumpDisconnectedAlarm)).thenReturn(currentAlarmTime)

        localAlertUtils.reportPumpStatusRead()

        val expectedEarliestAlarm = lastDataTime + T.mins(thresholdMinutes.toLong()).msecs()
        verify(preferences).put(LocalAlertLongKey.NextPumpDisconnectedAlarm, expectedEarliestAlarm)
    }

    // -------------------------------------------------------------------------------------------
    // checkStaleBGAlert
    //
    // This is what `PeriodicMaintenance` runs, and on its very first pass. The alarm asks "how old
    // is the newest reading I have stored", which silently assumes the app has been running all
    // along to store them. Android keeps running, so that holds. A platform that suspends the whole
    // process - iOS - or one that is simply started cold reads its own downtime as a CGM outage,
    // which is nightscout/AndroidAPS#5495. The guard against it is the startup pre-snooze, so these
    // tests pin both sides of that gate.
    // -------------------------------------------------------------------------------------------

    private val staleThresholdMinutes = 30

    /** A stored reading [ageMinutes] old, with the snooze gate opening at [nextAlarmAt]. */
    private fun stubStaleCheck(ageMinutes: Long, nextAlarmAt: Long) {
        val timestamp = now - T.mins(ageMinutes).msecs()
        whenever(preferences.get(BooleanKey.AlertMissedBgReading)).thenReturn(true)
        whenever(preferences.get(BooleanKey.NsClientCreateAnnouncementsFromErrors)).thenReturn(false)
        whenever(preferences.get(IntKey.AlertsStaleDataThreshold)).thenReturn(staleThresholdMinutes)
        whenever(preferences.get(LocalAlertLongKey.NextMissedReadingsAlarm)).thenReturn(nextAlarmAt)
        whenever(dateUtil.isOlderThan(timestamp, 5)).thenReturn(ageMinutes > 5)
        runTest {
            whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(
                GV(raw = 0.0, noise = 0.0, value = 100.0, timestamp = timestamp, sourceSensor = SourceSensor.UNKNOWN, trendArrow = TrendArrow.FLAT)
            )
        }
    }

    @Test
    fun `checkStaleBGAlert raises the alarm when the newest reading is older than the threshold`() = runTest {
        stubStaleCheck(ageMinutes = 45, nextAlarmAt = now - 1)

        localAlertUtils.checkStaleBGAlert()

        // Re-arming the snooze happens inside the branch that posts the alarm and nowhere else, so
        // this is that branch - and it also shows the next one is held off for a full threshold.
        verify(preferences).put(LocalAlertLongKey.NextMissedReadingsAlarm, now + T.mins(staleThresholdMinutes.toLong()).msecs())
        verify(notificationManager, never()).dismiss(NotificationId.BG_READINGS_MISSED)
    }

    @Test
    fun `checkStaleBGAlert stays quiet while the startup pre-snooze is still running`() = runTest {
        // Exactly the state `preSnoozeAlarms` leaves behind: the gate opens five minutes from now.
        // This is the whole fix for a cold start - the first maintenance pass sees a database that
        // is stale only because the app was not running, and must not call that a missed reading.
        stubStaleCheck(ageMinutes = 45, nextAlarmAt = now + T.mins(5).msecs())

        localAlertUtils.checkStaleBGAlert()

        verify(preferences, never()).put(eq(LocalAlertLongKey.NextMissedReadingsAlarm), any<Long>())
        verifyNoInteractions(notificationManager)
    }

    @Test
    fun `checkStaleBGAlert clears a raised alarm once a fresh reading has arrived`() = runTest {
        // The issue reported that nothing ever clears this alarm. It does clear, on the next pass
        // after the data comes back - which is up to five minutes later, because that is how often
        // `PeriodicMaintenance` runs.
        stubStaleCheck(ageMinutes = 2, nextAlarmAt = now - 1)

        localAlertUtils.checkStaleBGAlert()

        verify(notificationManager).dismiss(NotificationId.BG_READINGS_MISSED)
    }

    @Test
    fun `checkStaleBGAlert does nothing at all when the alert is switched off`() = runTest {
        stubStaleCheck(ageMinutes = 45, nextAlarmAt = now - 1)
        whenever(preferences.get(BooleanKey.AlertMissedBgReading)).thenReturn(false)

        localAlertUtils.checkStaleBGAlert()

        // Not even a dismiss: an old reading with the alert off falls through both branches.
        verifyNoInteractions(notificationManager)
    }

    // -------------------------------------------------------------------------------------------
    // checkMissedLantusReminder
    // -------------------------------------------------------------------------------------------

    private fun lantusNote(timestamp: Long, note: String? = "Lantus 20 U"): TE =
        TE(timestamp = timestamp, type = TE.Type.NOTE, note = note, glucoseUnit = GlucoseUnit.MGDL)

    private fun stubReminderEnabled(enabled: Boolean) {
        whenever(preferences.get(BooleanKey.MdiMissedLantusReminderEnabled)).thenReturn(enabled)
        if (enabled) stubReminderTimings()
    }

    private fun stubReminderTimings(
        graceMinutes: Int = 120,
        reRaiseIntervalMinutes: Int = 60,
        lookbackDays: Int = 5
    ) {
        whenever(preferences.get(IntKey.MdiMissedLantusGracePeriodMinutes)).thenReturn(graceMinutes)
        whenever(preferences.get(IntKey.MdiMissedLantusReRaiseIntervalMinutes)).thenReturn(reRaiseIntervalMinutes)
        whenever(preferences.get(IntKey.MdiMissedLantusLookbackDays)).thenReturn(lookbackDays)
    }

    private fun stubNextReminder(time: Long) =
        whenever(preferences.get(LocalAlertLongKey.NextMissedLantusReminderAlarm)).thenReturn(time)

    private fun stubTherapyEvents(events: List<TE>) = runTest {
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.NOTE), eq(false))).thenReturn(events)
    }

    @Test
    fun `checkMissedLantusReminder raises the full-screen alarm when overdue`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(0L)
        stubTherapyEvents(listOf(lantusNote(now - T.hours(27).msecs())))

        localAlertUtils.checkMissedLantusReminder()

        verify(uiInteraction).runMissedLantusAlarm(status = "Lantus injection overdue", title = "AAPS")
        verify(uiInteraction, never()).stopMissedLantusAlarm(any())
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, now + T.hours(1).msecs())
    }

    @Test
    fun `checkMissedLantusReminder does not alert within 24 h + the grace period of the last dose`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(0L)
        stubTherapyEvents(listOf(lantusNote(now - T.hours(25).msecs())))

        localAlertUtils.checkMissedLantusReminder()

        verifyNoInteractions(uiInteraction)
        verify(preferences, never()).put(eq(LocalAlertLongKey.NextMissedLantusReminderAlarm), any())
    }

    @Test
    fun `checkMissedLantusReminder does not re-alert within the configured interval window`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(now + T.mins(30).msecs())
        stubTherapyEvents(listOf(lantusNote(now - T.hours(27).msecs())))

        localAlertUtils.checkMissedLantusReminder()

        verifyNoInteractions(uiInteraction)
    }

    @Test
    fun `checkMissedLantusReminder reminds again after the configured interval`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        val nextAlarm = now + T.hours(1).msecs()
        stubNextReminder(nextAlarm)
        stubTherapyEvents(listOf(lantusNote(now - T.hours(27).msecs())))
        whenever(dateUtil.now()).thenReturn(nextAlarm + T.mins(1).msecs())

        localAlertUtils.checkMissedLantusReminder()

        verify(uiInteraction).runMissedLantusAlarm(status = "Lantus injection overdue", title = "AAPS")
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, nextAlarm + T.mins(1).msecs() + T.hours(1).msecs())
    }

    @Test
    fun `checkMissedLantusReminder dismisses the alarm when a dose was recorded recently`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(now + T.mins(30).msecs())
        stubTherapyEvents(listOf(lantusNote(now - T.hours(2).msecs())))

        localAlertUtils.checkMissedLantusReminder()

        verify(uiInteraction).stopMissedLantusAlarm("Missed Lantus reminder no longer due")
        verify(uiInteraction, never()).runMissedLantusAlarm(any(), any())
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, 0L)
    }

    @Test
    fun `checkMissedLantusReminder dismisses the alarm when disabled`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(false)
        stubNextReminder(now + T.mins(30).msecs())

        localAlertUtils.checkMissedLantusReminder()

        verify(uiInteraction).stopMissedLantusAlarm("Missed Lantus reminder no longer due")
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, 0L)
    }

    @Test
    fun `checkMissedLantusReminder dismisses the alarm on a pump`() = runTest {
        whenever(pump.isMDI()).thenReturn(false)
        stubNextReminder(now + T.mins(30).msecs())

        localAlertUtils.checkMissedLantusReminder()

        verify(uiInteraction).stopMissedLantusAlarm("Missed Lantus reminder no longer due")
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, 0L)
    }

    @Test
    fun `checkMissedLantusReminder does not nag a user who never recorded a dose`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(0L)
        stubTherapyEvents(emptyList())

        localAlertUtils.checkMissedLantusReminder()

        verifyNoInteractions(uiInteraction)
        verify(preferences, never()).put(eq(LocalAlertLongKey.NextMissedLantusReminderAlarm), any())
    }

    @Test
    fun `checkMissedLantusReminder keeps nagging when the dose aged out of the lookback window`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubNextReminder(now - 1)
        stubTherapyEvents(emptyList())

        localAlertUtils.checkMissedLantusReminder()

        // A running cycle must survive the last dose leaving the window: "no dose in the window"
        // still means the user is overdue, only by at least the window.
        verify(uiInteraction).runMissedLantusAlarm(status = "Lantus injection overdue", title = "AAPS")
    }

    @Test
    fun `checkMissedLantusReminder honours a custom grace period`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubReminderTimings(graceMinutes = 30)
        stubNextReminder(0L)
        stubTherapyEvents(listOf(lantusNote(now - T.hours(25).msecs())))

        localAlertUtils.checkMissedLantusReminder()

        // 25 h > 24 h + 30 min but < the 26 h default, so the custom grace period triggers it.
        verify(uiInteraction).runMissedLantusAlarm(status = "Lantus injection overdue", title = "AAPS")
        verify(preferences).put(LocalAlertLongKey.NextMissedLantusReminderAlarm, now + T.mins(60).msecs())
    }

    @Test
    fun `checkMissedLantusReminder honours a custom lookback window`() = runTest {
        whenever(pump.isMDI()).thenReturn(true)
        stubReminderEnabled(true)
        stubReminderTimings(lookbackDays = 10)
        stubNextReminder(0L)
        stubTherapyEvents(emptyList())

        localAlertUtils.checkMissedLantusReminder()

        verify(persistenceLayer).getTherapyEventDataFromTime(now - T.days(10).msecs(), TE.Type.NOTE, false)
    }
}
