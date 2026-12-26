package com.cobra.dev1new.data

import android.content.Context
import com.cobra.dev1new.domain.JourneyId
import com.cobra.dev1new.domain.KtxSchedule
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * Date-bound KTX tickets received from dev-3.  These are separate from the
 * manual settings; dev-3 provides editable default platform data per ticket.
 */
data class ExternalKtxTicket(
    val journeyId: JourneyId,
    val travelDate: LocalDate,
    val activateOn: LocalDate,
    val departureTime: String,
    val arrivalTime: String,
    val trainIdentifier: String,
    val platform: String,
    val car: String,
    val seat: String,
)

/**
 * A value the user corrected in this app. [base] is the dev-3 ticket it was
 * typed over, so each corrected field stays until dev-3 sends a different one.
 */
data class KtxTicketEdit(val base: ExternalKtxTicket, val edited: ExternalKtxTicket)

object KtxTicketStore {
    private const val PREFS = "external_ktx_tickets"
    private const val KEY_TICKETS = "tickets_json"
    private const val KEY_EDITS = "manual_edits_json"

    /** dev-3 tickets with the user's corrections applied. */
    fun read(context: Context): List<ExternalKtxTicket> =
        applyEdits(readReceived(context), readEdits(context))

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readReceived(context: Context): List<ExternalKtxTicket> =
        parse(prefs(context).getString(KEY_TICKETS, "[]").orEmpty())

    fun replace(context: Context, rawJson: String): List<ExternalKtxTicket> {
        val tickets = parse(rawJson)
        val canonical = JSONArray().apply { tickets.forEach { put(toJson(it)) } }
        val edits = readEdits(context).mapNotNull { edit ->
            tickets.firstOrNull { sameTrip(it, edit.base) }?.let { rebase(edit, it) }
        }
        prefs(context).edit().putString(KEY_TICKETS, canonical.toString()).apply()
        writeEdits(context, edits)
        return applyEdits(tickets, edits)
    }

    /** Remember what the user typed over the received ticket of the same date. */
    fun saveManualEdit(context: Context, journeyId: JourneyId, schedule: KtxSchedule) {
        val received = readReceived(context).firstOrNull {
            it.journeyId == journeyId && it.travelDate.toString() == schedule.travelDate
        } ?: return
        val others = readEdits(context).filterNot { sameTrip(it.base, received) }
        writeEdits(context, others + listOfNotNull(editOf(received, schedule)))
    }

    fun editOf(received: ExternalKtxTicket, schedule: KtxSchedule): KtxTicketEdit? {
        val edited = received.copy(
            departureTime = schedule.departureTime.ifBlank { received.departureTime },
            arrivalTime = schedule.arrivalTime.ifBlank { received.arrivalTime },
            trainIdentifier = schedule.trainIdentifier.ifBlank { received.trainIdentifier },
            platform = schedule.platform,
            car = schedule.car,
            seat = schedule.seat,
        )
        return if (edited == received) null else KtxTicketEdit(received, edited)
    }

    /** Drop the corrections of fields dev-3 has changed since; null when none remain. */
    fun rebase(edit: KtxTicketEdit, incoming: ExternalKtxTicket): KtxTicketEdit? {
        val (base, edited) = edit
        fun keep(before: String, typed: String, now: String) = if (now == before) typed else now
        val merged = incoming.copy(
            departureTime = keep(base.departureTime, edited.departureTime, incoming.departureTime),
            arrivalTime = keep(base.arrivalTime, edited.arrivalTime, incoming.arrivalTime),
            trainIdentifier = keep(base.trainIdentifier, edited.trainIdentifier, incoming.trainIdentifier),
            platform = keep(base.platform, edited.platform, incoming.platform),
            car = keep(base.car, edited.car, incoming.car),
            seat = keep(base.seat, edited.seat, incoming.seat),
        )
        return if (merged == incoming) null else KtxTicketEdit(incoming, merged)
    }

    fun applyEdits(
        received: List<ExternalKtxTicket>,
        edits: List<KtxTicketEdit>,
    ): List<ExternalKtxTicket> = received.map { ticket ->
        edits.firstOrNull { sameTrip(it.base, ticket) }?.let { rebase(it, ticket)?.edited } ?: ticket
    }

    private fun sameTrip(a: ExternalKtxTicket, b: ExternalKtxTicket) =
        a.journeyId == b.journeyId && a.travelDate == b.travelDate

    private fun toJson(ticket: ExternalKtxTicket): JSONObject = JSONObject()
        .put("journey_id", ticket.journeyId.name)
        .put("travel_date", ticket.travelDate.toString())
        .put("activate_on", ticket.activateOn.toString())
        .put("departure_time", ticket.departureTime)
        .put("arrival_time", ticket.arrivalTime)
        .put("train_identifier", ticket.trainIdentifier)
        .put("platform", ticket.platform)
        .put("car", ticket.car)
        .put("seat", ticket.seat)

    private fun readEdits(context: Context): List<KtxTicketEdit> = runCatching {
        val rows = JSONArray(prefs(context).getString(KEY_EDITS, "[]").orEmpty())
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val base = parse(JSONArray().put(row.getJSONObject("base")).toString()).firstOrNull()
            val edited = parse(JSONArray().put(row.getJSONObject("edited")).toString()).firstOrNull()
            if (base == null || edited == null) null else KtxTicketEdit(base, edited)
        }
    }.getOrDefault(emptyList())

    private fun writeEdits(context: Context, edits: List<KtxTicketEdit>) {
        val rows = JSONArray()
        edits.forEach { rows.put(JSONObject().put("base", toJson(it.base)).put("edited", toJson(it.edited))) }
        prefs(context).edit().putString(KEY_EDITS, rows.toString()).apply()
    }

    /**
     * Use the nearest eligible ticket for each route.  A ticket is held until
     * the day after the preceding same-direction trip, then becomes active;
     * this avoids replacing this Monday's ticket with next Monday's early.
     */
    fun mergeActiveSchedules(
        current: Map<JourneyId, KtxSchedule>,
        tickets: List<ExternalKtxTicket>,
        today: LocalDate = LocalDate.now(),
    ): Map<JourneyId, KtxSchedule> {
        val next = current.toMutableMap()
        listOf(JourneyId.COMMUTE, JourneyId.RETURN).forEach { journeyId ->
            val candidate = activeTicketFor(tickets, journeyId, today)
            val previous = next[journeyId] ?: KtxSchedule()
            if (candidate != null) {
                next[journeyId] = KtxSchedule(
                    departureTime = candidate.departureTime,
                    arrivalTime = candidate.arrivalTime,
                    trainIdentifier = candidate.trainIdentifier,
                    platform = candidate.platform.ifBlank { previous.platform },
                    car = candidate.car,
                    seat = candidate.seat,
                    travelDate = candidate.travelDate.toString(),
                )
            } else if (previous.travelDate.isNotBlank() && runCatching {
                    LocalDate.parse(previous.travelDate).isBefore(today)
                }.getOrDefault(false)) {
                // A past imported ticket must never masquerade as the next
                // week's train.  Preserve only the user's manual platform.
                next[journeyId] = KtxSchedule(platform = previous.platform)
            }
        }
        return next
    }

    /** The same ticket-selection rule used for both the saved schedule and its UI source color. */
    fun activeTicketFor(
        tickets: List<ExternalKtxTicket>,
        journeyId: JourneyId,
        today: LocalDate = LocalDate.now(),
    ): ExternalKtxTicket? = tickets.asSequence()
        .filter { it.journeyId == journeyId }
        .filter { !it.activateOn.isAfter(today) && !it.travelDate.isBefore(today) }
        .minByOrNull { it.travelDate }

    private fun parse(rawJson: String): List<ExternalKtxTicket> = runCatching {
        val rows = JSONArray(rawJson)
        buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val journeyId = runCatching { JourneyId.valueOf(row.optString("journey_id")) }.getOrNull() ?: continue
                val travelDate = runCatching { LocalDate.parse(row.optString("travel_date")) }.getOrNull() ?: continue
                val activateOn = runCatching { LocalDate.parse(row.optString("activate_on")) }.getOrNull() ?: continue
                val departure = row.optString("departure_time")
                val arrival = row.optString("arrival_time")
                val train = row.optString("train_identifier")
                if (departure.isBlank() || arrival.isBlank() || train.isBlank()) continue
                add(ExternalKtxTicket(
                    journeyId, travelDate, activateOn, departure, arrival, train,
                    row.optString("platform"), row.optString("car"), row.optString("seat"),
                ))
            }
        }.distinctBy { it.journeyId to it.travelDate }.sortedBy { it.travelDate }
    }.getOrDefault(emptyList())
}
