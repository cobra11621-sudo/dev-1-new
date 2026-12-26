package com.cobra.dev1new.data

import com.cobra.dev1new.domain.JourneyId
import com.cobra.dev1new.domain.KtxSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class KtxTicketStoreTest {
    private fun ticket(
        journey: JourneyId,
        travel: String,
        activate: String,
        train: String,
    ) = ExternalKtxTicket(
        journeyId = journey,
        travelDate = LocalDate.parse(travel),
        activateOn = LocalDate.parse(activate),
        departureTime = if (journey == JourneyId.COMMUTE) "07:04" else "18:49",
        arrivalTime = if (journey == JourneyId.COMMUTE) "07:54" else "19:35",
        trainIdentifier = train,
        platform = if (journey == JourneyId.COMMUTE) "12" else "11",
        car = "7",
        seat = "4A",
    )

    @Test
    fun manual_correction_survives_until_dev3_changes_that_field() {
        val received = ticket(JourneyId.COMMUTE, "2026-12-28", "2026-12-22", "KTX 123")
        val typed = KtxSchedule(
            received.departureTime, received.arrivalTime, received.trainIdentifier,
            received.platform, "15", received.seat, "2026-12-28"
        )
        val edit = KtxTicketStore.editOf(received, typed)!!

        // The same dev-3 value arriving again must not undo the correction.
        assertEquals("15", KtxTicketStore.applyEdits(listOf(received), listOf(edit)).single().car)
        // Another field changed by dev-3 is taken, the corrected car stays.
        val newSeat = KtxTicketStore.applyEdits(listOf(received.copy(seat = "9C")), listOf(edit)).single()
        assertEquals("9C", newSeat.seat)
        assertEquals("15", newSeat.car)
        // A new car number from dev-3 replaces the correction for good.
        assertEquals(null, KtxTicketStore.rebase(edit, received.copy(car = "3")))
        // Saving without changes keeps nothing.
        assertEquals(null, KtxTicketStore.editOf(received, typed.copy(car = received.car)))
    }

    @Test
    fun next_commute_ticket_is_not_activated_before_the_tuesday_handoff() {
        val manual = KtxSchedule(platform = "12A")
        val imported = ticket(JourneyId.COMMUTE, "2026-11-09", "2026-11-03", "KTX 123")

        val before = KtxTicketStore.mergeActiveSchedules(
            mapOf(JourneyId.COMMUTE to manual), listOf(imported), LocalDate.parse("2026-11-02")
        )
        assertEquals(manual, before[JourneyId.COMMUTE])

        val after = KtxTicketStore.mergeActiveSchedules(
            mapOf(JourneyId.COMMUTE to manual), listOf(imported), LocalDate.parse("2026-11-03")
        )[JourneyId.COMMUTE]!!
        assertEquals("2026-11-09", after.travelDate)
        assertEquals("KTX 123", after.trainIdentifier)
        assertEquals("12", after.platform)
    }

    @Test
    fun next_return_ticket_is_not_activated_before_the_saturday_handoff() {
        val imported = ticket(JourneyId.RETURN, "2026-11-13", "2026-11-07", "KTX 456")
        val before = KtxTicketStore.mergeActiveSchedules(
            emptyMap(), listOf(imported), LocalDate.parse("2026-11-06")
        )
        assertTrue(before[JourneyId.RETURN] == null)

        val after = KtxTicketStore.mergeActiveSchedules(
            emptyMap(), listOf(imported), LocalDate.parse("2026-11-07")
        )[JourneyId.RETURN]!!
        assertEquals("2026-11-13", after.travelDate)
        assertEquals("18:49", after.departureTime)
    }
}
