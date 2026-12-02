package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.content.ExerciseDef
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A typed change the coach brain suggests. The phone validates it ([validate]) against its own catalogue, kit and
 * limits, applies small ones per the user's setting and asks for big ones, and keeps the pre-image so every
 * applied proposal can be undone ([undo]). On the wire (`EngineJson`) each carries `"kind"`: `swap_session`,
 * `replace_exercise`, `change_load`, `add_rest_day`, `replace_program`, `move_meal`, `remember_fact`, `update_kit`, `add_treadmill_session`.
 * Whether a proposal is big is decided here ([isBig]), never by the sender: a `"big"` field on the wire is ignored.
 */
@Serializable
sealed interface Proposal {
    val id: String
    val summary: String
}

/** Swap whatever is planned on [fromDate] and [toDate] (a session or rest), for those dates only. */
@Serializable @SerialName("swap_session")
data class SwapSession(
    override val id: String,
    override val summary: String,
    @Serializable(LocalDateSerializer::class) val fromDate: LocalDate,
    @Serializable(LocalDateSerializer::class) val toDate: LocalDate,
) : Proposal

/** In session [sessionId] (every week), [toId] replaces [fromId], keeping sets, reps and rest. */
@Serializable @SerialName("replace_exercise")
data class ReplaceExercise(
    override val id: String,
    override val summary: String,
    val sessionId: String,
    val fromId: String,
    val toId: String,
) : Proposal

/** Sets the working load of [exerciseId] wherever it is planned. */
@Serializable @SerialName("change_load")
data class ChangeLoad(
    override val id: String,
    override val summary: String,
    val exerciseId: String,
    val loadKg: Double,
) : Proposal

/** Makes [date] a rest day. */
@Serializable @SerialName("add_rest_day")
data class AddRestDay(
    override val id: String,
    override val summary: String,
    @Serializable(LocalDateSerializer::class) val date: LocalDate,
) : Proposal

/** A whole new programme (an AI draft). */
@Serializable @SerialName("replace_program")
data class ReplaceProgram(override val id: String, override val summary: String, val program: Program) : Proposal

/** Puts meal template [mealTemplateId] on [date]'s [meal] ("breakfast", "lunch", "dinner", "snack"). The meal plan applies it. */
@Serializable @SerialName("move_meal")
data class MoveMeal(
    override val id: String,
    override val summary: String,
    @Serializable(LocalDateSerializer::class) val date: LocalDate,
    val meal: String,
    val mealTemplateId: String,
) : Proposal

/** A fact for the coach's memory (shown as "Remembered", editable and forgettable). The memory store applies it. */
@Serializable @SerialName("remember_fact")
data class RememberFact(
    override val id: String,
    override val summary: String,
    val text: String,
) : Proposal

/**
 * Kit gained or lost at a place: [add] and [remove] are equipment ids (the catalogue's, or `custom:<slug>`). The place
 * is [placeId] when given and known, else the first place of [placeKind], created when there is none. The place store
 * applies it ([applyKitUpdate]); it is always big, so it is never applied without the user's tap.
 */
@Serializable @SerialName("update_kit")
data class UpdateKit(
    override val id: String,
    override val summary: String,
    val placeId: String? = null,
    val placeKind: PlaceKind,
    val add: List<String> = emptyList(),
    val remove: List<String> = emptyList(),
) : Proposal

/**
 * A guided treadmill walk on [date]: [programmeId] is one of the content pack's cardio programmes (kind "treadmill").
 * Always big. Applying it only plans the walk (the phone keeps the applied proposal); the programme is unchanged and
 * the belt only ever starts from the user's tap on the treadmill screen.
 */
@Serializable @SerialName("add_treadmill_session")
data class AddTreadmillSession(
    override val id: String,
    override val summary: String,
    @Serializable(LocalDateSerializer::class) val date: LocalDate,
    val programmeId: String,
) : Proposal

sealed interface ValidationResult {
    val ok: Boolean

    /**
     * [proposal] is the checked proposal with its free text normalised ([cleanText]): store and apply this one, never
     * the one that came in, so what was validated is exactly what is kept.
     */
    data class Valid(val proposal: Proposal) : ValidationResult {
        override val ok = true
    }

    /** [problems] are short developer-facing reasons (ids and numbers, no health data). */
    data class Invalid(val problems: List<String>) : ValidationResult {
        override val ok = false
    }
}

const val MAX_LOAD_KG = 300.0
val SETS_RANGE = 1..8
val REPS_RANGE = 1..50
val HOLD_SECONDS = 1..600
val WEEKS_RANGE = 1..52
const val MAX_FACT_CHARS = 500
const val MAX_SUMMARY_CHARS = 200
const val MAX_NAME_CHARS = 80
/** A ChangeLoad moving the load by more than this fraction, or more than [BIG_LOAD_STEP_KG], is big. */
const val BIG_LOAD_FRACTION = 0.10
const val BIG_LOAD_STEP_KG = 5.0
/** At most this many equipment ids (added and removed together) in one [UpdateKit]. */
const val MAX_KIT_CHANGES = 20
/** Place ids as the phone makes them ("gym", "home", a short uid). */
val PLACE_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** Code points that are in an allowed category but render as nothing (fillers, joiners, selectors). */
private fun invisible(cp: Int): Boolean =
    cp == 0x3164 || cp == 0x115F || cp == 0x1160 || cp == 0xFFA0 || cp == 0x2800 || cp == 0x034F ||
        cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || cp in 0xE0000..0xE007F || cp in 0x180B..0x180F

private const val ZWJ = 0x200D
private const val VS15 = 0xFE0E
private const val VS16 = 0xFE0F

private fun isSymbol(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
    Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
    else -> false
}

private fun allowed(cp: Int): Boolean {
    if (cp == '\n'.code) return true
    if (invisible(cp)) return false
    return when (Character.getType(cp).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
        Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
        Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
        Character.SPACE_SEPARATOR -> true
        else -> false
    }
}

/**
 * Free text from a proposal as it will be stored, or null when it must be rejected. Works on code points with an
 * allowlist: Unicode categories L, M, N, P, S and Zs, plus `\n` (`\r\n` and `\r` count as `\n`, a tab as a space).
 * Emoji sequences are kept: a variation selector (U+FE0E, U+FE0F) right after a symbol, and a zero-width joiner
 * between two symbols (or a symbol + selector and a symbol). Anything else (other format characters such as bidi
 * overrides, stray joiners and selectors, tag characters, controls, unpaired surrogates) and invisible fillers
 * (U+3164, U+115F, U+2800, ...) reject the whole text rather than being stripped. Runs of spaces collapse to one,
 * runs of newlines to one, and the result is trimmed.
 */
fun cleanText(raw: String): String? {
    val cps = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ').codePoints().toArray()
    val out = StringBuilder()
    for (k in cps.indices) {
        val cp = cps[k]
        val prev = cps.getOrNull(k - 1)
        when {
            cp == VS15 || cp == VS16 -> {
                if (prev == null || !isSymbol(prev)) return null
                out.appendCodePoint(cp)
            }
            cp == ZWJ -> {
                val next = cps.getOrNull(k + 1) ?: return null
                val afterSymbol = prev != null && (isSymbol(prev) || ((prev == VS15 || prev == VS16) && k >= 2 && isSymbol(cps[k - 2])))
                if (!afterSymbol || !isSymbol(next)) return null
                out.appendCodePoint(cp)
            }
            !allowed(cp) -> return null
            cp != '\n'.code && Character.getType(cp).toByte() == Character.SPACE_SEPARATOR ->
                if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
            cp == '\n'.code -> {
                while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
                if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
            }
            else -> out.appendCodePoint(cp)
        }
    }
    return out.toString().trim()
}

/**
 * Whether [p] needs the user's tap, decided on the phone. Always big: [ReplaceProgram], [ReplaceExercise],
 * [SwapSession], [RememberFact], [UpdateKit] (kit is never changed without a tap). A [ChangeLoad] is judged on every planned item it touches: big when there is none
 * (or no programme), when any has no load, when any moves by more than 5 kg or 10% of its own old load, or when it
 * raises any load in a deload week ([today]'s programme week). [AddRestDay] and [MoveMeal] are small.
 */
fun isBig(p: Proposal, program: Program?, today: LocalDate? = null): Boolean = when (p) {
    is ReplaceProgram, is ReplaceExercise, is SwapSession, is RememberFact, is UpdateKit, is AddTreadmillSession -> true
    is AddRestDay, is MoveMeal -> false
    is ChangeLoad -> {
        val instances = program?.sessions?.flatMap { it.items }?.filter { it.exerciseId == p.exerciseId }.orEmpty()
        val deload = today != null && program != null && isDeloadWeek(program.weekOf(today))
        !p.loadKg.isFinite() || instances.isEmpty() || instances.any { item ->
            val old = item.loadKg ?: return@any true
            val diff = kotlin.math.abs(p.loadKg - old)
            diff > BIG_LOAD_STEP_KG || diff > old * BIG_LOAD_FRACTION || (deload && p.loadKg > old)
        }
    }
}
val MEALS = setOf("breakfast", "lunch", "dinner", "snack")
/** Programme, template, session and exercise ids. */
val ID_PATTERN = Regex("[a-z0-9_]{1,64}")
/** A programme from a proposal must start between this many days ago and [START_AHEAD_DAYS] ahead. */
const val START_BACK_DAYS = 14L
const val START_AHEAD_DAYS = 30L
/** A treadmill walk may be planned from yesterday up to this many days ahead (the server's window too). */
const val TREADMILL_DAYS_AHEAD = 60L

/**
 * Checks [p] before it is shown or applied (Review Focus 2). Exercise ids must be in [catalog] and eligible for the
 * session's place with [kit] and [limits]; loads 0..300 kg; sets 1..8; reps "a-b"/"n" within 1..50 or holds "Ns"
 * within 1..600 s. With [program] (the one it would change), references to sessions, planned exercises and dates
 * are checked too. A new programme must start within 14 days before or 30 days after [today], use ids matching
 * [ID_PATTERN], put each session on its own day and have overrides inside it that name its own sessions. An
 * [UpdateKit] names 1..[MAX_KIT_CHANGES] ids, each in [equipment] (the pack's equipment catalogue; the catalogue's own
 * equipment names always count) or a well-formed `custom:<slug>`, none both added and removed.
 */
fun validate(
    p: Proposal, catalog: List<ExerciseDef>, kit: Kit, limits: Limits, program: Program? = null, today: LocalDate = LocalDate.now(),
    equipment: Set<String> = EquipmentCatalog.BUILT_IN.ids,
    /** The pack's treadmill programme ids an [AddTreadmillSession] may name (null: only the id's shape is checked). */
    cardio: Set<String>? = null,
): ValidationResult {
    val problems = mutableListOf<String>()
    val byId = catalog.associateBy { it.id }
    fun eligibleAt(id: String, where: Where?): Boolean {
        val e = byId[id] ?: return false.also { problems += "unknown exercise $id" }
        val places = where?.let { listOf(it) } ?: Where.entries
        return places.any { w -> eligible(listOf(e), w, kit, limits).isNotEmpty() }.also { if (!it) problems += "$id is not possible with this kit or limits" }
    }
    fun inProgram(date: LocalDate) {
        if (program != null && program.weekOf(date) == null) problems += "$date is outside the programme"
    }
    fun text(raw: String, what: String, max: Int): String {
        val t = cleanText(raw)
        when {
            t == null -> problems += "$what has hidden formatting characters"
            t.isEmpty() || t.length > max -> problems += "$what must be 1..$max characters"
        }
        return t ?: raw
    }
    if (p.id.isBlank()) problems += "blank id"
    val summary = text(p.summary, "summary", MAX_SUMMARY_CHARS)
    var normalised: Proposal = p
    when (p) {
        is SwapSession -> {
            if (p.fromDate == p.toDate) problems += "swap needs two different dates"
            inProgram(p.fromDate); inProgram(p.toDate)
        }
        is AddRestDay -> inProgram(p.date)
        is ReplaceExercise -> {
            val session = program?.let { it.session(p.sessionId) ?: null.also { problems += "unknown session ${p.sessionId}" } }
            if (session != null && session.items.none { it.exerciseId == p.fromId }) problems += "${p.fromId} is not in ${p.sessionId}"
            if (program == null || session != null) eligibleAt(p.toId, session?.where)
        }
        is ChangeLoad -> {
            if (p.exerciseId !in byId) problems += "unknown exercise ${p.exerciseId}"
            if (!(p.loadKg >= 0.0 && p.loadKg <= MAX_LOAD_KG)) problems += "load ${p.loadKg} kg outside 0..$MAX_LOAD_KG"
            if (program != null && program.sessions.none { s -> s.items.any { it.exerciseId == p.exerciseId } }) problems += "${p.exerciseId} is not planned"
        }
        is ReplaceProgram -> {
            validateProgram(p.program, today, problems, ::eligibleAt)
            val name = text(p.program.name, "programme name", MAX_NAME_CHARS)
            val sessions = p.program.sessions.map { it.copy(name = text(it.name, "session name", MAX_NAME_CHARS)) }
            normalised = p.copy(program = p.program.copy(name = name, sessions = sessions))
        }
        is MoveMeal -> {
            if (p.meal !in MEALS) problems += "unknown meal ${p.meal}"
            if (p.mealTemplateId.isBlank()) problems += "blank meal template"
        }
        is RememberFact -> normalised = p.copy(text = text(p.text, "fact", MAX_FACT_CHARS))
        is UpdateKit -> {
            val known = equipment + catalog.flatMap { it.equipment }
            val add = p.add.distinct()
            val remove = p.remove.distinct()
            if (p.placeId != null && !PLACE_ID.matches(p.placeId)) problems += "place id '${p.placeId.take(20)}' is not a place id"
            if (add.isEmpty() && remove.isEmpty()) problems += "no kit to add or remove"
            if (add.size + remove.size > MAX_KIT_CHANGES) problems += "more than $MAX_KIT_CHANGES kit changes"
            for (id in add + remove) if (id !in known && !EquipmentCatalog.isCustom(id)) problems += "unknown equipment '${id.take(40)}'"
            if ((add intersect remove.toSet()).isNotEmpty()) problems += "kit both added and removed"
            normalised = p.copy(add = add, remove = remove)
        }
        is AddTreadmillSession -> {
            if (!ID_PATTERN.matches(p.programmeId)) problems += "programme id '${p.programmeId.take(20)}' must match ${ID_PATTERN.pattern}"
            else if (cardio != null && p.programmeId !in cardio) problems += "unknown treadmill programme ${p.programmeId}"
            if (p.date < today.minusDays(1) || p.date > today.plusDays(TREADMILL_DAYS_AHEAD)) problems += "${p.date} is not within $TREADMILL_DAYS_AHEAD days"
        }
    }
    if (problems.isNotEmpty()) return ValidationResult.Invalid(problems)
    return ValidationResult.Valid(
        when (val n = normalised) {
            is SwapSession -> n.copy(summary = summary)
            is ReplaceExercise -> n.copy(summary = summary)
            is ChangeLoad -> n.copy(summary = summary)
            is AddRestDay -> n.copy(summary = summary)
            is ReplaceProgram -> n.copy(summary = summary)
            is MoveMeal -> n.copy(summary = summary)
            is RememberFact -> n.copy(summary = summary)
            is UpdateKit -> n.copy(summary = summary)
            is AddTreadmillSession -> n.copy(summary = summary)
        },
    )
}

private fun validateProgram(program: Program, today: LocalDate, problems: MutableList<String>, eligibleAt: (String, Where?) -> Boolean) {
    fun id(value: String, what: String) {
        if (!ID_PATTERN.matches(value)) problems += "$what id '${value.take(20)}' must match ${ID_PATTERN.pattern}"
    }
    id(program.id, "programme"); id(program.templateId, "template")
    if (program.weeks !in WEEKS_RANGE) problems += "weeks ${program.weeks} outside $WEEKS_RANGE"
    if (program.startDate < today.minusDays(START_BACK_DAYS) || program.startDate > today.plusDays(START_AHEAD_DAYS)) {
        problems += "start ${program.startDate} must be within $START_BACK_DAYS days before or $START_AHEAD_DAYS after $today"
    }
    if (program.sessions.isEmpty()) problems += "no sessions"
    if (program.sessions.map { it.id }.toSet().size != program.sessions.size) problems += "duplicate session ids"
    if (program.sessions.map { it.dayOfWeek }.toSet().size != program.sessions.size) problems += "two sessions on one day"
    val ids = program.sessions.map { it.id }.toSet()
    if (program.overrides.map { it.date }.toSet().size != program.overrides.size) problems += "two overrides for one date"
    for (o in program.overrides) {
        if (program.weeks in WEEKS_RANGE && program.weekOf(o.date) == null) problems += "override ${o.date} is outside the programme"
        if (o.sessionId != null && o.sessionId !in ids) problems += "override ${o.date} names unknown session ${o.sessionId.take(20)}"
    }
    for (s in program.sessions) {
        id(s.id, "session")
        if (s.dayOfWeek !in 1..7) problems += "${s.id}: day ${s.dayOfWeek} outside 1..7"
        if (s.items.isEmpty()) problems += "${s.id}: no exercises"
        for (i in s.items) {
            if (ID_PATTERN.matches(i.exerciseId)) eligibleAt(i.exerciseId, s.where) else id(i.exerciseId, "exercise")
            if (i.sets !in SETS_RANGE) problems += "${i.exerciseId}: ${i.sets} sets outside $SETS_RANGE"
            if (!validReps(i.reps)) problems += "${i.exerciseId}: reps '${i.reps.take(20)}'"
            i.loadKg?.let { if (!(it >= 0.0 && it <= MAX_LOAD_KG)) problems += "${i.exerciseId}: load $it kg outside 0..$MAX_LOAD_KG" }
            if (i.restSec !in 0..600) problems += "${i.exerciseId}: rest ${i.restSec} s outside 0..600"
        }
    }
}

/** "8-12" / "10" within [REPS_RANGE] (low ≤ high), or a hold "45s" within [HOLD_SECONDS]. */
fun validReps(reps: String): Boolean {
    val t = reps.trim()
    Regex("""(\d{1,4})s""").matchEntire(t)?.let { return it.groupValues[1].toInt() in HOLD_SECONDS }
    if (!Regex("""\d{1,3}(\s*-\s*\d{1,3})?""").matches(t)) return false
    val r = repRange(t) ?: return false
    return r.first in REPS_RANGE && r.last in REPS_RANGE && r.first <= r.last
}

/**
 * [program] with [p] applied and its version raised by one. Validate first: references that don't resolve are left
 * alone. A replaced exercise starts without a load (the old exercise's load means nothing for the new one). [MoveMeal],
 * [RememberFact] and [UpdateKit] don't touch the programme (the meal plan, memory and places apply them), so the same
 * instance comes back.
 */
fun apply(program: Program, p: Proposal): Program {
    val next = when (p) {
        is SwapSession -> {
            val a = program.sessionOn(p.fromDate)?.id
            val b = program.sessionOn(p.toDate)?.id
            program.copy(overrides = program.overrides.filter { it.date != p.fromDate && it.date != p.toDate } + DateOverride(p.fromDate, b) + DateOverride(p.toDate, a))
        }
        is AddRestDay -> program.copy(overrides = program.overrides.filter { it.date != p.date } + DateOverride(p.date, null))
        is ReplaceExercise -> program.copy(
            sessions = program.sessions.map { s ->
                if (s.id != p.sessionId) s else s.copy(items = s.items.map { if (it.exerciseId == p.fromId) it.copy(exerciseId = p.toId, loadKg = null) else it })
            },
        )
        is ChangeLoad -> program.copy(
            sessions = program.sessions.map { s -> s.copy(items = s.items.map { if (it.exerciseId == p.exerciseId) it.copy(loadKg = p.loadKg) else it }) },
        )
        is ReplaceProgram -> p.program
        is MoveMeal, is RememberFact, is UpdateKit, is AddTreadmillSession -> return program
    }
    return next.copy(version = program.version + 1)
}

sealed interface UndoResult {
    data class Undone(val program: Program) : UndoResult
    /** The programme changed after the proposal was applied; [reason] says so. Nothing was changed. */
    data class Refused(val reason: String) : UndoResult
}

/**
 * Restores the pre-image [before] kept when a proposal was applied and produced version [appliedVersion]. Refused
 * unless [current] is still that version (a later change would otherwise be silently lost). The restored programme
 * gets the next version after [current], so sync and the UI see a newer programme.
 */
fun undo(before: Program, appliedVersion: Int, current: Program): UndoResult =
    if (current.version != appliedVersion) {
        UndoResult.Refused("The programme has changed since (version ${current.version}, not $appliedVersion): undo the later change first")
    } else {
        UndoResult.Undone(before.copy(version = current.version + 1))
    }

/** A proposal from JSON, or null when it can't be read (bad JSON, unknown kind, a malformed date). */
fun decodeProposal(json: String): Proposal? = try {
    EngineJson.decodeFromString(Proposal.serializer(), json)
} catch (e: kotlinx.serialization.SerializationException) {
    null
} catch (e: IllegalArgumentException) {
    null
}

/** [decodeProposal] then [validate]: unreadable input is an [ValidationResult.Invalid], never an exception. */
fun parseAndValidate(
    json: String, catalog: List<ExerciseDef>, kit: Kit, limits: Limits, program: Program? = null, today: LocalDate = LocalDate.now(),
    equipment: Set<String> = EquipmentCatalog.BUILT_IN.ids, cardio: Set<String>? = null,
): ValidationResult = decodeProposal(json)?.let { validate(it, catalog, kit, limits, program, today, equipment, cardio) }
    ?: ValidationResult.Invalid(listOf("unreadable proposal"))

/** What [applyKitUpdate] did: the [places] after it, the place as it was ([before], null: created) and as it is now. */
data class KitUpdate(val places: List<Place>, val before: Place?, val after: Place)

/**
 * The place [p] changes, as the card names it and [applyKitUpdate] changes it: the place [UpdateKit.placeId] names,
 * else the first place of [UpdateKit.placeKind]; null when it would create a new place of that kind.
 */
fun kitTarget(places: List<Place>, p: UpdateKit): Place? =
    if (p.placeId != null) places.firstOrNull { it.id == p.placeId } else places.firstOrNull { it.kind == p.placeKind }

/**
 * Why [p] can't be applied to [places] (null: it can). A [UpdateKit.placeId] must name a stored place of
 * [UpdateKit.placeKind], so what the user is asked about is exactly what changes.
 */
fun kitTargetProblem(places: List<Place>, p: UpdateKit): String? {
    val id = p.placeId ?: return null
    val named = places.firstOrNull { it.id == id } ?: return "unknown place"
    return if (named.kind != p.placeKind) "the place is a ${named.kind}, not a ${p.placeKind}" else null
}

/**
 * [places] with [p] applied to its [kitTarget], or to a new place of [UpdateKit.placeKind] ([newId], named
 * [defaultName]) added at the end when there is none. The kit gains [UpdateKit.add] and loses [UpdateKit.remove].
 * Validate first ([validate], [kitTargetProblem]): a placeId naming no place of that kind is refused here too.
 */
fun applyKitUpdate(places: List<Place>, p: UpdateKit, newId: () -> String, defaultName: (PlaceKind) -> String): KitUpdate {
    kitTargetProblem(places, p)?.let { throw IllegalArgumentException(it) }
    val target = kitTarget(places, p)
    val base = target ?: Place(newId(), defaultName(p.placeKind), p.placeKind, emptySet())
    val after = base.copy(kit = (base.kit - p.remove.toSet()) + p.add)
    val next = if (target == null) places + after else places.map { if (it.id == after.id) after else it }
    return KitUpdate(next, target, after)
}

/**
 * Undoing an [applyKitUpdate]: the place [current] (as stored now) with [before]'s kit back, or, for a place the update
 * created ([before] null), null: remove it (the store keeps it when it is the last place).
 */
fun undoKitUpdate(current: Place, before: Place?): Place? = before?.let { current.copy(kit = it.kit) }
