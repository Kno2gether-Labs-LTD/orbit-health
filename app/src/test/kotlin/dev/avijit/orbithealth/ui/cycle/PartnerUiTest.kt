package dev.avijit.orbithealth.ui.cycle

import android.content.Context
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.PartnerRepository
import dev.avijit.orbithealth.cycle.RoomCareGate
import dev.avijit.orbithealth.cycle.ShareChoices
import dev.avijit.orbithealth.cycle.sendUpdate
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.security.LockPrivacy
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The sharing and partner screens on a real (in-memory) database. One phone plays both roles, which the app allows (one
 * link of each). Made-up names, dates and logs only.
 */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class PartnerUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()

    @Volatile private var today = LocalDate.of(2026, 12, 1)
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = Instant.parse("${today}T12:00:00Z")
    }
    private val birthday = MutableStateFlow<LocalDate?>(LocalDate.of(1993, 7, 8))
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val cycle = CycleRepository(db, gate, birthday, clock) { ZoneOffset.UTC }
    private val partners = PartnerRepository(db, cycle, clock, { ZoneOffset.UTC })
    private val dates = MutableStateFlow(today)
    private val shared = MutableStateFlow<String?>(null)
    private val lock = mutableStateOf(LockPrivacy())
    private var helpOpened = 0

    init { db.openHelper.writableDatabase }

    @After fun close() {
        scenario.close()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun vm() = PartnerViewModel(
        PartnerDeps({ partners }, { cycle.settings }, dates, { birthday.value = it }), scope,
    )

    private fun show(content: @Composable () -> Unit) {
        scenario.onActivity { it.setContent { CompositionLocalProvider(LocalLockPrivacy provides lock.value) { content() } } }
        rule.waitForIdle()
    }

    private fun share(vm: PartnerViewModel = vm()) = vm.also { show { ShareScreen(it, ShareLinks({}, { helpOpened++ })) } }
    private fun partner(vm: PartnerViewModel = vm()) = vm.also { show { PartnerScreen(it, PartnerLinks({}, { helpOpened++ }, {}), shared) } }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun assertShown(text: String) = assertTrue("missing: $text", count(text) > 0)
    private fun assertHidden(text: String) = assertEquals("shown: $text", 0, count(text))
    private fun waitFor(text: String) = rule.waitUntil(5_000) { count(text) > 0 }
    private fun waitUntil(check: () -> Boolean) = rule.waitUntil(5_000, check)
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction() and !hasAnyAncestor(isDialog())).performScrollTo().performClick()
    private fun tapInDialog(text: String) = rule.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog())).performScrollTo().performClick()
    private fun allText(): String = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .joinToString("\n") { it.config.toString() }
    /** Every text and description on screen, in order: what anyone looking at the phone could read. */
    private fun texts(): List<String> = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { n ->
            n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }.orEmpty().map { it.text } +
                n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }.orEmpty()
        }
    private fun window(): Window { lateinit var w: Window; scenario.onActivity { w = it.window }; return w }

    private suspend fun tracking() {
        for (start in listOf(LocalDate.of(2026, 10, 3), LocalDate.of(2026, 10, 31), LocalDate.of(2026, 11, 28))) {
            for (i in 0L..3L) cycle.saveDay(CycleDay(start.plusDays(i), flow = Bleeding.MEDIUM))
        }
        cycle.update { it.copy(enabled = true, usualLength = 28, fertileEstimates = true) }
        gate.awaitFirstRead()
    }

    /** Her link to herself: she shares, and this phone also receives. */
    private suspend fun paired(name: String = "Jo") {
        val invite = partners.createInvite(name, ShareChoices())
        partners.acceptInvite(invite)
        partners.confirmInvite()
    }

    private fun rows(): Int = db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM partner_links WHERE role != 'PARTNER'").use { it.moveToFirst(); it.getInt(0) }

    // ---- stopping ----

    @Test fun stoppingHasTheWorriedLinkNeverAsksWhyAndDeletesTheKeyEvenIfTheLastUpdateIsntSent(): Unit = runBlocking {
        tracking()
        paired()
        partners.sendUpdate(today)
        val until = partners.owner.first()!!.lastSentExpires!!
        share()
        waitFor(PartnerCopy.STOP)
        assertShown(PartnerCopy.WORRIED)
        tap(PartnerCopy.STOP)
        waitFor(PartnerCopy.STOP_BODY)
        assertFalse("never asks why", Regex("why|reason", RegexOption.IGNORE_CASE) in allText())
        tapInDialog(PartnerCopy.STOP)
        waitFor(PartnerCopy.STOPPED_TITLE)
        assertShown(PartnerCopy.stoppedUntil(until))
        assertShown("by 5 January 2027")
        assertEquals("the key is gone before she chooses to send", 0, rows())
        tapInDialog(PartnerCopy.DONE)
        waitFor(PartnerCopy.CLOSE_UNSENT)
        tapInDialog(PartnerCopy.DONE)
        assertEquals(0, rows())
        assertNull(partners.owner.first())
        // The worried link opens Guidance's existing advice.
        waitFor(PartnerCopy.SHOW_CODE)
    }

    @Test fun theWorriedLinkShowsTheExistingAbuseAdvice() = runBlocking {
        tracking()
        paired()
        share()
        waitFor(PartnerCopy.WORRIED)
        tap(PartnerCopy.WORRIED)
        waitFor("Someone hurting or frightening you")
        assertTrue(worriedGroups.size == 2)
        worriedGroups.forEach { assertShown(it.contact.take(30)) }
    }

    // ---- what he sees ----

    @Test fun stoppedExpiredAndEmptyLookTheSame(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partner()
        waitFor(PartnerCopy.NOTHING)
        val empty = texts()

        partners.receive(partners.nextUpdate(today), today)
        waitFor("Likely fertile days")
        assertShown(CycleCopy.NOT_CONTRACEPTION)
        assertShown("Try every 2 to 3 days")

        // Expired.
        today = today.plusDays(36)
        dates.value = today
        waitFor(PartnerCopy.NOTHING)
        val expired = texts()

        // Stopped.
        today = LocalDate.of(2026, 12, 1)
        dates.value = today
        partners.receive(partners.stopSharing(today)!!, today)
        waitFor(PartnerCopy.NOTHING)
        val stopped = texts()
        assertEquals(empty, expired)
        assertEquals(empty, stopped)
    }

    @Test fun aLockedAppShowsNoSharedContentAndSharedTextWaitsForTheUnlock(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.receive(partners.nextUpdate(today), today)
        val next = partners.nextUpdate(today)
        lock.value = LockPrivacy(locked = true)
        shared.value = next
        partner()
        rule.waitForIdle()
        Thread.sleep(300)
        rule.waitForIdle()
        assertHidden("Likely fertile days")
        assertHidden("Jo")
        assertEquals("not read while locked", next, shared.value)
        assertEquals(1L, partners.partner.first()!!.seq)

        lock.value = LockPrivacy(locked = false)
        partner()
        waitFor(PartnerCopy.RECEIVED)
        assertNull("cleared once read", shared.value)
        assertEquals(2L, partners.partner.first()!!.seq)
        assertShown("Likely fertile days")
    }

    @Test fun herSharingScreenShowsNothingWhileLocked(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today)
        lock.value = LockPrivacy(locked = true)
        share()
        rule.waitForIdle()
        Thread.sleep(300)
        rule.waitForIdle()
        assertHidden("Jo")
        assertHidden("Likely fertile days")
        assertHidden(PartnerCopy.STOP)
        lock.value = LockPrivacy(locked = false)
        share()
        waitFor(PartnerCopy.STOP)
        assertShown("Likely fertile days")
    }

    @Test fun aSharedOrdinaryLinkOrPairingCodeChangesNothing(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.receive(partners.nextUpdate(today), today)
        val before = partners.partner.first()
        shared.value = "https://example.com/made-up"
        partner()
        waitFor(PartnerCopy.NOT_ORBIT)
        tapInDialog("OK")
        shared.value = partners.createInvite("Someone", ShareChoices())
        partner()
        waitFor(PartnerCopy.NOT_ORBIT)
        assertEquals(before, partners.partner.first())
    }

    @Test fun pastedBadDatesSayToCheckBothPhones(): Unit = runBlocking {
        tracking()
        paired()
        today = today.plusDays(3)
        val ahead = partners.nextUpdate(today)
        today = LocalDate.of(2026, 12, 1)
        val vm = partner()
        waitFor(PartnerCopy.PASTE_ADD)
        vm.editPaste(ahead)
        tap(PartnerCopy.PASTE_ADD)
        waitFor(PartnerCopy.BAD_DATES)
        assertEquals(0L, partners.partner.first()!!.seq)
    }

    @Test fun namesAreWrappedSoTheyCantChangeTheTextAroundThem(): Unit = runBlocking {
        paired("דנה")
        partner()
        waitFor(PartnerCopy.NOTHING)
        val heading = rule.onAllNodesWithText("From", substring = true).fetchSemanticsNodes().single()
            .config.toString()
        assertTrue(heading, heading.contains('‫') || heading.contains('⁧'))
        assertEquals(PartnerCopy.from("דנה"), "From " + PartnerCopy.bidi("דנה"))
    }

    @Test fun replacingAPartnerLinkAsksFirst(): Unit = runBlocking {
        paired("Jo")
        val vm = partner()
        waitFor(PartnerCopy.NOTHING)
        val other = dev.avijit.orbithealth.cycle.PartnerCodec.inviteText(
            dev.avijit.orbithealth.cycle.PartnerInvite(dev.avijit.orbithealth.cycle.PartnerCodec.newKey(), "Lee"),
        )
        scenario.onActivity { vm.scanned(other) }
        waitFor(PartnerCopy.REPLACE_TITLE)
        assertEquals("Jo", partners.partner.first()!!.name)
        tapInDialog(PartnerCopy.GO_BACK)
        assertEquals("Jo", partners.partner.first()!!.name)
        scenario.onActivity { vm.scanned(other) }
        waitFor(PartnerCopy.REPLACE_CONFIRM)
        tapInDialog(PartnerCopy.REPLACE_CONFIRM)
        waitUntil { runBlocking { partners.partner.first()?.name } == "Lee" }
    }

    /**
     * Important 4: the scanner is its own activity, so the screen isn't collecting when the result comes back. The
     * question still comes first.
     */
    @Test fun replacingAPartnerLinkAsksFirstEvenWithNothingCollecting(): Unit = runBlocking {
        paired("Jo")
        val vm = vm() // never shown: nothing subscribes to its state
        val other = dev.avijit.orbithealth.cycle.PartnerCodec.inviteText(
            dev.avijit.orbithealth.cycle.PartnerInvite(dev.avijit.orbithealth.cycle.PartnerCodec.newKey(), "Lee"),
        )
        vm.scanned(other)
        waitUntil { vm.ask.value != null || vm.message.value != null }
        assertTrue(vm.ask.value is PartnerAsk.Replace)
        assertEquals("the name comes with the question (fix round 2, Minor 7)", "Jo", (vm.ask.value as PartnerAsk.Replace).name)
        assertEquals("Jo", partners.partner.first()!!.name)
    }

    /** Minor 11: pairing can't be pasted, so the camera message doesn't suggest it. */
    @Test fun theCameraMessageDoesntSuggestPasting() {
        assertFalse("paste" in PartnerCopy.CAMERA.lowercase())
    }

    // ---- pairing ----

    @Test fun aNameTheInviteRejectsShowsAnErrorUnderTheField(): Unit = runBlocking {
        val vm = share()
        waitFor(PartnerCopy.SHOW_CODE)
        vm.editName("a".repeat(41))
        tap(PartnerCopy.SHOW_CODE)
        waitFor(PartnerCopy.NAME_ERROR)
        assertNull(vm.invite.value)
        assertFalse(partners.invitePending.first())
    }

    /** Minor 11: an age refusal isn't shown as a name error. */
    @Test fun anAgeRefusalHasItsOwnMessage(): Unit = runBlocking {
        val vm = vm()
        vm.editName("Jo")
        birthday.value = LocalDate.of(2010, 6, 1)
        vm.showCode()
        waitUntil { vm.message.value != null || vm.name.value.error != null }
        assertEquals(PartnerCopy.UNDER_18, vm.message.value!!.text)
        assertNull(vm.name.value.error)
        assertFalse(partners.invitePending.first())
    }

    /** Minor 9: the pairing code stays hidden after a fold or rotation, because the view model holds that. */
    @Test fun aHiddenCodeStaysHiddenWhenTheScreenIsRecreated(): Unit = runBlocking {
        val vm = share()
        waitFor(PartnerCopy.SHOW_CODE)
        vm.editName("Jo")
        tap(PartnerCopy.SHOW_CODE)
        waitFor(PartnerCopy.CODE_DONE)
        assertTrue(rule.onAllNodes(SemanticsMatcher("qr") { n ->
            n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }?.contains(PartnerCopy.PAIRING_QR) == true
        }).fetchSemanticsNodes().isNotEmpty())
        // Leaving the app hides it; the activity is then recreated (a fold) with the same view model.
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        scenario.recreate()
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        share(vm)
        waitFor(PartnerCopy.CODE_HIDDEN)
        tap(PartnerCopy.SHOW_AGAIN)
        waitFor(PartnerCopy.CODE_DONE)
        assertHidden(PartnerCopy.CODE_HIDDEN)
    }

    @Test fun theCodeShowsUntilSheConfirmsAndTheScreenIsPrivate(): Unit = runBlocking {
        val vm = share()
        waitFor(PartnerCopy.SHOW_CODE)
        assertTrue(window().attributes.flags and FLAG_SECURE != 0)
        vm.editName("Jo")
        tap(PartnerCopy.SHOW_CODE)
        waitFor(PartnerCopy.CODE_DONE)
        assertShown(PartnerCopy.WARNING)
        assertNotNull(vm.invite.value)
        assertNull("not a link until confirmed", partners.owner.first())
        tap(PartnerCopy.CODE_DONE)
        waitFor(PartnerCopy.SEND)
        assertNotNull(partners.owner.first())
        assertNull(vm.invite.value)
    }

    /**
     * R124: read as a phone camera's scanner reads it (no "pure barcode" shortcut). About 1 code in 100 can't be found
     * that way, so invites are made again until theirs reads; 100 random invites all read.
     */
    @Test fun theQrCodeReadsBackAsTheInvite(): Unit = runBlocking {
        repeat(100) {
            val invite = partners.createInvite("Jo", ShareChoices())
            val image = qrBitmap(invite)
            val pixels = image.toPixelMap()
            val argb = IntArray(image.width * image.height) { i -> pixels[i % image.width, i / image.width].toArgb() }
            val source = com.google.zxing.RGBLuminanceSource(image.width, image.height, argb)
            val read = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
            assertEquals(invite, read.text)
            assertNotNull(dev.avijit.orbithealth.cycle.PartnerCodec.parseInvite(read.text))
        }
    }

    /** R124: a 4-module quiet zone and medium error correction, read from the image itself. */
    @Test fun theQrCodeHasAWideQuietZoneAndMediumCorrection(): Unit = runBlocking {
        val invite = partners.createInvite("Jo", ShareChoices())
        val image = qrBitmap(invite)
        val pixels = image.toPixelMap()
        val black = androidx.compose.ui.graphics.Color.Black.toArgb()
        fun isBlack(x: Int, y: Int) = pixels[x, y].toArgb() == black
        val top = (0 until image.height).first { y -> (0 until image.width).any { isBlack(it, y) } }
        val left = (0 until image.width).first { isBlack(it, top) }
        // The top-left corner's square is 7 modules wide.
        val module = ((left until image.width).first { !isBlack(it, top) } - left) / 7.0
        assertTrue("left margin ${left / module}", left / module >= 4.0)
        assertTrue("top margin ${top / module}", top / module >= 4.0)
        val argb = IntArray(image.width * image.height) { i -> pixels[i % image.width, i / image.width].toArgb() }
        val source = com.google.zxing.RGBLuminanceSource(image.width, image.height, argb)
        val read = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
        assertEquals("M", read.resultMetadata[com.google.zxing.ResultMetadataType.ERROR_CORRECTION_LEVEL])
    }

    @Test fun eachRoleNeedsAnAdultBirthday(): Unit = runBlocking {
        paired()
        birthday.value = LocalDate.of(2010, 6, 1)
        share()
        waitFor(PartnerCopy.UNDER_18)
        assertHidden(PartnerCopy.SEND)
        assertShown(PartnerCopy.STOP) // Minor 3: she can always stop
        partner()
        waitFor(PartnerCopy.UNDER_18)
        assertHidden(PartnerCopy.SCAN)
        assertShown(PartnerCopy.REMOVE) // removing always works

        birthday.value = null
        partner()
        waitFor(PartnerCopy.NEEDS_BIRTHDAY)
        assertShown(PregnancyCopy.BIRTHDAY_LABEL)
    }

    // ---- after the week is cleared (Important 1) ----

    @Test fun afterTheWeekIsClearedSheIsToldHerPartnerMayStillSeeIt(): Unit = runBlocking {
        paired("Jo")
        cycle.startPregnancy(dev.avijit.orbithealth.cycle.PregnancyInfo(today.plusDays(150), fromScan = true))
        partners.setChoices(ShareChoices(fertile = false, week = true))
        partners.sendUpdate(today)
        cycle.endPregnancy()
        share()
        waitFor(PartnerCopy.mayStillSee(today.plusDays(7)))
        assertEquals("Your partner may still see your last update until 8 December 2026. Send an update to clear it.", PartnerCopy.mayStillSee(today.plusDays(7)))
        assertShown(PartnerCopy.SUGGEST_TITLE)
        assertHidden("Pregnancy week")
        assertHidden(PartnerCopy.NOTHING)
    }

    @Test fun theOffersButtonOpensTheOutgoingUpdateDirectly(): Unit = runBlocking {
        paired("Jo")
        val sendNow = MutableStateFlow(true)
        val vm = vm()
        show { ShareScreen(vm, ShareLinks({}, {}), sendNow) }
        waitFor(PartnerCopy.OUT_TITLE)
        assertFalse("used once", sendNow.value)
        assertEquals(1L, partners.owner.first()!!.seq)
    }

    // ---- only a share counts as sent (fix round 2, Important 1) ----

    /** A week she shared, then the pregnancy ended: her partner may still see it until the 7th day. */
    private suspend fun weekSentThenEnded() {
        paired("Jo")
        cycle.startPregnancy(dev.avijit.orbithealth.cycle.PregnancyInfo(today.plusDays(150), fromScan = true))
        partners.setChoices(ShareChoices(fertile = false, week = true))
        partners.sendUpdate(today)
        cycle.endPregnancy()
    }

    private val stillSee get() = PartnerCopy.mayStillSee(today.plusDays(7))

    private fun assertTheEmptyUpdateSaysItClears() {
        rule.onNode(hasText(PartnerCopy.NOTHING_TO_SHARE) and hasAnyAncestor(isDialog())).assertExists()
        rule.onNode(hasText(PartnerCopy.SENDING_CLEARS) and hasAnyAncestor(isDialog())).assertExists()
        assertEquals("Sending it clears what your partner has.", PartnerCopy.SENDING_CLEARS)
    }

    private fun closeByBack(vm: PartnerViewModel) {
        scenario.onActivity { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        waitUntil { vm.outgoing.value == null }
    }

    /** The line, the prompt and the end offer are all still there. */
    private fun assertStillMayShow() {
        waitFor(stillSee)
        assertShown(PartnerCopy.SUGGEST_TITLE)
        assertShown(PartnerCopy.SUGGEST_BODY) // R123: what she shared has a cleared week, so it has changed
        assertTrue("the end offer stays", runBlocking { partners.weekMayShow(today) })
    }

    private fun assertCleared() {
        waitUntil { count(stillSee) == 0 }
        assertHidden(PartnerCopy.SUGGEST_TITLE)
        assertFalse(runBlocking { partners.weekMayShow(today) })
    }

    @Test fun anUpdateClosedUnsentLeavesTheLineAndThePrompt(): Unit = runBlocking {
        weekSentThenEnded()
        val vm = share()
        waitFor(stillSee)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        assertTheEmptyUpdateSaysItClears()
        closeByBack(vm)
        assertStillMayShow()
    }

    @Test fun anUpdateSharedClearsTheLineAndThePrompt(): Unit = runBlocking {
        weekSentThenEnded()
        val vm = share()
        waitFor(stillSee)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        tapInDialog(PartnerCopy.SHARE_TEXT)
        waitUntil { runBlocking { partners.owner.first()?.mayStillShowUntil } == null }
        tapInDialog(PartnerCopy.DONE)
        waitUntil { vm.outgoing.value == null }
        assertCleared()
    }

    @Test fun showingTheUpdateAsAQrCodeAlsoCountsAsSent(): Unit = runBlocking {
        weekSentThenEnded()
        val vm = share()
        waitFor(stillSee)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        tapInDialog(PartnerCopy.SHOW_QR)
        waitUntil { runBlocking { partners.owner.first()?.mayStillShowUntil } == null }
        closeByBack(vm)
        assertCleared()
    }

    @Test fun theOffersUpdateClosedUnsentLeavesTheLineAndThePrompt(): Unit = runBlocking {
        weekSentThenEnded()
        val vm = vm()
        show { ShareScreen(vm, ShareLinks({}, {}), MutableStateFlow(true)) }
        waitFor(PartnerCopy.OUT_TITLE)
        assertTheEmptyUpdateSaysItClears()
        closeByBack(vm)
        assertStillMayShow()
    }

    @Test fun theOffersUpdateSharedClearsTheLineAndThePrompt(): Unit = runBlocking {
        weekSentThenEnded()
        val vm = vm()
        show { ShareScreen(vm, ShareLinks({}, {}), MutableStateFlow(true)) }
        waitFor(PartnerCopy.OUT_TITLE)
        tapInDialog(PartnerCopy.SHARE_TEXT)
        waitUntil { runBlocking { partners.owner.first()?.mayStillShowUntil } == null }
        tapInDialog(PartnerCopy.DONE)
        waitUntil { vm.outgoing.value == null }
        assertCleared()
    }

    /** Fix round 2, Minor 1: leaving before the offer's update is made clears the flag, so a later visit doesn't make one. */
    @Test fun theOffersFlagIsClearedWhenSheLeavesFirst(): Unit = runBlocking {
        paired("Jo")
        lock.value = LockPrivacy(locked = true)
        val sendNow = MutableStateFlow(true)
        val here = mutableStateOf(true)
        val vm = vm()
        show { if (here.value) ShareScreen(vm, ShareLinks({}, {}), sendNow) }
        Thread.sleep(300)
        rule.waitForIdle()
        assertTrue("never used while locked", sendNow.value)
        scenario.onActivity { here.value = false }
        rule.waitForIdle()
        assertFalse("cleared when she left", sendNow.value)
        assertEquals("nothing was made", 0L, partners.owner.first()!!.seq)
    }

    /** Fix round 2, Minor 6: nothing of hers is read behind the lock screen. */
    @Test fun herSharingScreenReadsNothingWhileLocked(): Unit = runBlocking {
        paired("Jo")
        lock.value = LockPrivacy(locked = true)
        val vm = share()
        Thread.sleep(300)
        rule.waitForIdle()
        assertEquals(PageStatus.LOADING, vm.state.value.status)
        lock.value = LockPrivacy(locked = false)
        share(vm)
        waitUntil { vm.state.value.status == PageStatus.READY }
    }

    /** Fix round 2, Minor 5: a carried date that has passed leaves only "Sharing has stopped." */
    @Test fun stoppingOnceACarriedDateHasPassedSaysOnlyThatSharingHasStopped(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today) // expires today + 35
        partners.createInvite("Jo", ShareChoices())
        partners.confirmInvite()
        today = today.plusDays(40)
        dates.value = today
        share()
        waitFor(PartnerCopy.STOP)
        tap(PartnerCopy.STOP)
        tapInDialog(PartnerCopy.STOP)
        waitFor(PartnerCopy.STOPPED_SHORT)
        rule.onNode(hasText(PartnerCopy.STOPPED_SHORT) and hasAnyAncestor(isDialog())).assertExists()
        assertHidden(PartnerCopy.STOPPED_NOTHING)
        assertHidden("keeps the dates")
    }

    // ---- reset (Important 2) ----

    @Test fun resetSaysWhatTheOldCodeKeepsAndOffersAStopFirst(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today)
        val vm = share()
        waitFor(PartnerCopy.RESET)
        tap(PartnerCopy.RESET)
        waitFor(PartnerCopy.keptUntil(today.plusDays(35)))
        assertEquals("Anyone who scanned the old code keeps the dates they already have until 5 January 2027.", PartnerCopy.keptUntil(today.plusDays(35)))
        // Fix round 2, Minor 3: under that button, it says the old link stops at once.
        assertEquals("This stops the old link straight away.", PartnerCopy.RESET_STOPS_NOW)
        val t = texts()
        assertEquals(t.indexOf(PartnerCopy.RESET_STOP_FIRST) + 1, t.indexOf(PartnerCopy.RESET_STOPS_NOW))
        tapInDialog(PartnerCopy.RESET_STOP_FIRST)
        waitFor(PartnerCopy.STOPPED_TITLE)
        assertNotNull("the new code is ready behind it", vm.invite.value)
        assertNull("the old link is gone", partners.owner.first())
        assertTrue(partners.invitePending.first())
    }

    @Test fun stoppingAfterAResetSaysWhatTheOldCodeKeeps(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today)
        partners.createInvite("Jo", ShareChoices())
        partners.confirmInvite()
        share()
        waitFor(PartnerCopy.STOP)
        tap(PartnerCopy.STOP)
        tapInDialog(PartnerCopy.STOP)
        waitFor(PartnerCopy.keptUntil(today.plusDays(35)))
        assertHidden(PartnerCopy.STOPPED_NOTHING)
    }

    // ---- the STOP can't be lost (Important 3) ----

    @Test fun theStopDialogIgnoresBackAndOutsideTaps(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today)
        val vm = share()
        // Control: an ordinary question closes on back.
        waitFor(PartnerCopy.RESET)
        tap(PartnerCopy.RESET)
        waitFor(PartnerCopy.RESET_BODY)
        scenario.onActivity { org.robolectric.shadows.ShadowDialog.getLatestDialog().let { (it as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } }
        waitUntil { vm.ask.value == null }

        tap(PartnerCopy.STOP)
        tapInDialog(PartnerCopy.STOP)
        waitFor(PartnerCopy.STOPPED_TITLE)
        scenario.onActivity { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        scenario.onActivity {
            val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val outside = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0)
            d.onTouchEvent(outside)
            val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, -10f, -10f, 0)
            val up = android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, -10f, -10f, 0)
            d.onTouchEvent(down)
            d.onTouchEvent(up)
        }
        rule.waitForIdle()
        assertNotNull("still open", vm.outgoing.value)
        assertShown(PartnerCopy.STOPPED_TITLE)

        // Done asks once.
        tapInDialog(PartnerCopy.DONE)
        waitFor(PartnerCopy.CLOSE_UNSENT)
        assertEquals("Close without sending? This update can't be made again.", PartnerCopy.CLOSE_UNSENT)
        // Fix round 2, Minor 4: announced, so TalkBack users hear the question before a second Done.
        rule.onNode(hasText(PartnerCopy.CLOSE_UNSENT)).assert(
            SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion, androidx.compose.ui.semantics.LiveRegionMode.Polite),
        )
        assertNotNull(vm.outgoing.value)
        tapInDialog(PartnerCopy.DONE)
        waitUntil { vm.outgoing.value == null }
    }

    @Test fun anOrdinaryOutgoingUpdateStillClosesOnBackOrOutside(): Unit = runBlocking {
        paired("Jo")
        val vm = share()
        waitFor(PartnerCopy.SEND)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        scenario.onActivity { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        waitUntil { vm.outgoing.value == null }
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        scenario.onActivity {
            val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            d.onTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0))
        }
        waitUntil { vm.outgoing.value == null }
    }

    // ---- what she's told (Minors 4, 5 and 11) ----

    @Test fun theOutgoingUpdateListsWhatItHolds(): Unit = runBlocking {
        tracking()
        paired("Jo")
        share()
        waitFor(PartnerCopy.SEND)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        val v = cycle.view().first()
        val shownRange = "Likely fertile days: " +
            java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK).format(v.fertile!!.from)
        rule.onNode(hasText(shownRange, substring = true) and hasAnyAncestor(isDialog())).assertExists()
        assertHidden(PartnerCopy.NOTHING_TO_SHARE)
    }

    @Test fun anEmptyOutgoingUpdateSaysNothingToShare(): Unit = runBlocking {
        paired("Jo")
        share()
        waitFor(PartnerCopy.SEND)
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        rule.onNode(hasText(PartnerCopy.NOTHING_TO_SHARE) and hasAnyAncestor(isDialog())).assertExists()
        assertEquals("Nothing to share", PartnerCopy.NOTHING_TO_SHARE)
    }

    @Test fun theStopAndExpiryTextsSayWhatTheyCantRemove() {
        val line = "It can't remove anything they've already seen or copied."
        assertTrue(PartnerCopy.STOPPED_SEND.endsWith(" $line"))
        assertTrue(PartnerCopy.SHARE_INTRO.endsWith(" $line"))
    }

    @Test fun beforeAnyUpdateItDoesntSayAnythingChanged(): Unit = runBlocking {
        tracking()
        paired("Jo")
        val vm = share()
        waitFor(PartnerCopy.SUGGEST_TITLE)
        assertHidden(PartnerCopy.SUGGEST_BODY)
        assertShown(PartnerCopy.NOT_SENT)
        // R123: an update made but closed unsent is still "nothing sent", so nothing can have changed since.
        tap(PartnerCopy.SEND)
        waitFor(PartnerCopy.OUT_TITLE)
        closeByBack(vm)
        assertTrue("made", partners.owner.first()!!.seq > 0)
        waitFor(PartnerCopy.SUGGEST_TITLE)
        assertHidden(PartnerCopy.SUGGEST_BODY)
        assertShown(PartnerCopy.NOT_SENT)
        assertHidden(PartnerCopy.NOTHING)
    }

    @Test fun aStopNeverPrintsAPastDate(): Unit = runBlocking {
        tracking()
        paired("Jo")
        partners.sendUpdate(today)
        today = today.plusDays(40)
        dates.value = today
        share()
        waitFor(PartnerCopy.STOP)
        tap(PartnerCopy.STOP)
        tapInDialog(PartnerCopy.STOP)
        waitFor(PartnerCopy.STOPPED_TITLE)
        assertHidden("Dates your partner already has")
    }

    @Test fun hisPhoneShowsTheEstimatesLineWithAWeek(): Unit = runBlocking {
        paired("Jo")
        cycle.startPregnancy(dev.avijit.orbithealth.cycle.PregnancyInfo(today.plusDays(150), fromScan = true))
        partners.setChoices(ShareChoices(fertile = false, week = true))
        partners.receive(partners.nextUpdate(today), today)
        partner()
        waitFor("Pregnancy week")
        assertShown(CycleCopy.NOT_CONTRACEPTION)
    }

    @Test fun orbitIsLeftOutOfItsOwnShareSheet() {
        val chooser = shareChooser(ctx, "ORBIT1.made-up")
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(android.content.Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList()
        assertTrue(android.content.ComponentName(ctx, dev.avijit.orbithealth.MainActivity::class.java) in excluded)
    }

    // ---- the cycle screen ----

    @Test fun theCycleScreenOffersPartnerUpdatesInEveryState() {
        var opened = 0
        val ready = FakeCycle(FakeCycle.OFF)
        val loading = ready.deps().let { d ->
            CycleDeps(
                settings = { flow<CycleSettings> { awaitCancellation() } }, view = d.view, prompts = d.prompts, days = d.days,
                ageCheck = d.ageCheck, today = d.today, update = d.update, saveDay = d.saveDay, clearDay = d.clearDay,
                dismissPrompt = d.dismissPrompt, resume = d.resume, saveBirthday = d.saveBirthday,
            )
        }
        for (deps in listOf(ready.deps(), loading)) {
            val vm = CycleViewModel(deps, scope)
            show { CycleScreen(vm, CycleLinks({}, {}, {}, share = {}, partner = { opened++ })) }
            rule.waitForIdle()
            tap(PartnerCopy.TITLE)
        }
        assertEquals(2, opened)
    }

    // ---- after a pregnancy ends ----

    @Test fun endingAPregnancyWithASharedWeekOffersOneUpdateThatsEasyToIgnore() = runBlocking {
        for (shared in listOf(true, false)) {
            val fake = OfferPregnancy()
            val pvm = PregnancyViewModel(fake.deps(weekShared = { shared }), scope)
            pvm.confirm(PregnancyAsk.End.also { pvm.askEnd() })
            waitUntil { fake.ended }
            Thread.sleep(100)
            assertEquals(shared, pvm.offerUpdate.value)
            pvm.dismissOffer()
            assertFalse(pvm.offerUpdate.value)
        }
    }

    @Test fun theOfferComesBackUntilAnUpdateIsActuallySent() = runBlocking {
        val may = java.util.concurrent.atomic.AtomicBoolean(true)
        val fake = OfferPregnancy()
        val pvm = PregnancyViewModel(fake.deps(weekShared = { may.get() }), scope)
        pvm.confirm(PregnancyAsk.End.also { pvm.askEnd() })
        waitUntil { pvm.offerUpdate.value }
        // She opened the update and closed it unsent: the week may still show, so the offer stays.
        pvm.recheckOffer()
        Thread.sleep(100)
        assertTrue(pvm.offerUpdate.value)
        // Sent: the week no longer shows, so the offer goes.
        may.set(false)
        pvm.recheckOffer()
        waitUntil { !pvm.offerUpdate.value }
        // A failed read keeps it: better one more offer than a missed one.
        val failing = PregnancyViewModel(OfferPregnancy().deps(weekShared = { if (may.get()) true else error("unreadable") }), scope)
        may.set(true)
        failing.confirm(PregnancyAsk.End.also { failing.askEnd() })
        waitUntil { failing.offerUpdate.value }
        may.set(false)
        failing.recheckOffer()
        Thread.sleep(100)
        assertTrue(failing.offerUpdate.value)
    }
}

/** Just enough of the pregnancy page's dependencies for the offer. */
private class OfferPregnancy {
    @Volatile var ended = false
    fun deps(weekShared: suspend () -> Boolean) = PregnancyDeps(
        settings = { MutableStateFlow(FakeCycle.OFF) }, ageCheck = { AgeCheck.ADULT }, today = MutableStateFlow(FakeCycle.TODAY),
        start = {}, end = { ended = true }, removeMistaken = {}, returnToUsual = {}, setExerciseCleared = {}, saveBirthday = {},
        weekShared = weekShared,
    )
}
