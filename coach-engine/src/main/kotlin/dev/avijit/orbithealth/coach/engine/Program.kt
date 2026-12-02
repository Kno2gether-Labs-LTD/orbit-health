package dev.avijit.orbithealth.coach.engine

import java.time.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/** One exercise in a session. [reps] is "8-12", "10" or a hold/interval such as "30s"; [loadKg] null is bodyweight. */
@Serializable
data class PlannedExercise(val exerciseId: String, val sets: Int, val reps: String, val restSec: Int, val loadKg: Double?)

/** A weekly session: it repeats on ISO [dayOfWeek] (1 = Monday … 7 = Sunday) for every week of the programme. */
@Serializable
data class SessionPlan(val id: String, val name: String, val dayOfWeek: Int, val where: Where, val items: List<PlannedExercise>)

/**
 * A one-off change to one date: [sessionId] runs that day instead of the weekly plan, or null makes it a rest day.
 * Written by proposals (swap session, add rest day).
 */
@Serializable
data class DateOverride(@Serializable(LocalDateSerializer::class) val date: LocalDate, val sessionId: String?)

/**
 * The user's programme: [sessions] are one week, repeated from [startDate] for [weeks] weeks, with dated [overrides].
 * [extras] are dated one-off sessions after the day's own (Commander make-ups, from [makeupFor]); older programmes
 * without them parse. [version] goes up with every applied change (proposal apply or undo, a make-up added).
 */
@Serializable
data class Program(
    val id: String,
    val templateId: String,
    val name: String,
    @Serializable(LocalDateSerializer::class) val startDate: LocalDate,
    val weeks: Int,
    val sessions: List<SessionPlan>,
    val version: Int,
    val overrides: List<DateOverride> = emptyList(),
    val extras: List<DateExtra> = emptyList(),
) {
    val endDateExclusive: LocalDate get() = startDate.plusWeeks(weeks.toLong())

    fun session(id: String): SessionPlan? = sessions.firstOrNull { it.id == id }

    /** 1-based programme week of [date], or null outside the programme. */
    fun weekOf(date: LocalDate): Int? =
        if (date < startDate || date >= endDateExclusive) null else (java.time.temporal.ChronoUnit.DAYS.between(startDate, date) / 7).toInt() + 1

    /** The session planned for [date] (overrides first), or null for a rest day or a date outside the programme. */
    fun sessionOn(date: LocalDate): SessionPlan? {
        if (weekOf(date) == null) return null
        overrides.lastOrNull { it.date == date }?.let { o -> return o.sessionId?.let(::session) }
        return sessions.firstOrNull { it.dayOfWeek == date.dayOfWeek.value }
    }

    companion object {
        fun parse(text: String): Program = EngineJson.decodeFromString(serializer(), text)
    }
}

/** ISO-8601 dates ("2026-11-23") on the wire. */
object LocalDateSerializer : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("dev.avijit.orbithealth.coach.engine.LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = try {
        LocalDate.parse(decoder.decodeString())
    } catch (e: java.time.format.DateTimeParseException) {
        throw kotlinx.serialization.SerializationException("bad date")
    }
}

/** JSON for programmes and proposals (phone storage and the server contract): proposals carry `"kind"`. */
val EngineJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
    classDiscriminator = "kind"
}
