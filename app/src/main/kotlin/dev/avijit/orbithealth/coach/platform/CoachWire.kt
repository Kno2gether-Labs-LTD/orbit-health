package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.engine.EngineJson
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.decodeProposal
import dev.avijit.orbithealth.coach.engine.eligible
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.ProgramTemplate
import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachProfileDto
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.KitDto
import dev.avijit.orbithealth.sync.LimitsDto
import dev.avijit.orbithealth.sync.PlannedExerciseDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProgramTemplateDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.RecentTrainingDto
import dev.avijit.orbithealth.sync.SessionPlanDto
import dev.avijit.orbithealth.sync.SessionTemplateDto
import dev.avijit.orbithealth.sync.SlotDto
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Translations between the coach engine's types (what the phone stores and applies) and the server's wire DTOs
 * (`sync-protocol` CoachDtos). The engine writes places lower-case ("gym") and kinds as `"kind": "swap_session"`;
 * the wire uses GYM and SWAP_SESSION.
 */
object CoachWire {
    fun Where.wireCode(): String = name

    fun whereOf(code: String?): Where = Where.entries.firstOrNull { it.name.equals(code, ignoreCase = true) } ?: Where.HOME

    fun Program.toDto(): ProgramDto = ProgramDto(
        id, templateId, name, startDate.toString(), weeks,
        sessions.map { s ->
            SessionPlanDto(s.id, s.name, s.dayOfWeek, s.where.wireCode(), s.items.map { PlannedExerciseDto(it.exerciseId, it.sets, it.reps, it.restSec, it.loadKg) })
        },
        version,
    )

    /** A wire programme as an engine one, or null when its start date can't be read. Validate before use. */
    fun ProgramDto.toProgram(): Program? {
        val start = runCatching { java.time.LocalDate.parse(startDate) }.getOrNull() ?: return null
        return Program(
            id, templateId, name, start, weeks,
            sessions.map { s ->
                SessionPlan(s.id, s.name, s.dayOfWeek, whereOf(s.where), s.items.map { PlannedExercise(it.exerciseId, it.sets, it.reps, it.restSec, it.loadKg) })
            },
            version,
        )
    }

    /**
     * A server proposal as an engine [Proposal] (not yet validated), or null when it can't be read. The payload is
     * rebuilt into the engine's shape: `kind` lower-case beside `id` and `summary`, a REPLACE_PROGRAM's programme
     * converted from the wire form. A `big` on the wire is ignored (the phone decides).
     */
    fun ProposalDto.toProposal(): Proposal? {
        if (kind !in ProposalDto.KINDS) return null
        val fields = LinkedHashMap<String, JsonElement>()
        for ((k, v) in payload) if (k != "kind" && k != "id" && k != "summary" && k != "big") fields[k] = v
        // Older servers sent meals in upper case ("LUNCH"); the engine reads lower case.
        if (kind == ProposalDto.MOVE_MEAL) (fields["meal"] as? JsonPrimitive)?.takeIf { it.isString }?.let { fields["meal"] = JsonPrimitive(it.content.lowercase()) }
        if (kind == ProposalDto.UPDATE_KIT) (fields["placeKind"] as? JsonPrimitive)?.takeIf { it.isString }?.let { fields["placeKind"] = JsonPrimitive(it.content.uppercase()) }
        if (kind == ProposalDto.REPLACE_PROGRAM) {
            val wire = fields["program"] as? JsonObject ?: return null
            val dto = runCatching { EngineJson.decodeFromJsonElement(ProgramDto.serializer(), wire) }.getOrNull() ?: return null
            val program = dto.toProgram() ?: return null
            fields["program"] = EngineJson.encodeToJsonElement(Program.serializer(), program)
        }
        val obj = buildJsonObject {
            put("kind", JsonPrimitive(kind.lowercase()))
            put("id", JsonPrimitive(id))
            put("summary", JsonPrimitive(summary))
            for ((k, v) in fields) put(k, v)
        }
        return decodeProposal(obj.toString())
    }

    /** Engine `"replace_program"` → wire `REPLACE_PROGRAM`. */
    fun Proposal.wireKind(): String = when (this) {
        is dev.avijit.orbithealth.coach.engine.SwapSession -> ProposalDto.SWAP_SESSION
        is dev.avijit.orbithealth.coach.engine.ReplaceExercise -> ProposalDto.REPLACE_EXERCISE
        is dev.avijit.orbithealth.coach.engine.ChangeLoad -> ProposalDto.CHANGE_LOAD
        is dev.avijit.orbithealth.coach.engine.AddRestDay -> ProposalDto.ADD_REST_DAY
        is dev.avijit.orbithealth.coach.engine.ReplaceProgram -> ProposalDto.REPLACE_PROGRAM
        is dev.avijit.orbithealth.coach.engine.MoveMeal -> ProposalDto.MOVE_MEAL
        is dev.avijit.orbithealth.coach.engine.RememberFact -> ProposalDto.REMEMBER_FACT
        is dev.avijit.orbithealth.coach.engine.UpdateKit -> ProposalDto.UPDATE_KIT
        is dev.avijit.orbithealth.coach.engine.AddTreadmillSession -> ProposalDto.ADD_TREADMILL_SESSION
    }

    fun encode(p: Proposal): String = EngineJson.encodeToString(Proposal.serializer(), p)

    fun encode(p: Program): String = EngineJson.encodeToString(Program.serializer(), p)

    fun ProgramTemplate.toDto() = ProgramTemplateDto(
        id, name, goal, weeks, minDays, maxDays, sessions.map { s -> SessionTemplateDto(s.name, s.slots.map { SlotDto(it.pattern, it.sets, it.reps, it.restSec) }) },
    )

    /**
     * What the brain may plan with: the profile, kit and limits, and the exercises eligible at the user's usual place
     * (the server drops anything else). Only training facts; no health values.
     */
    fun context(
        setup: CoachSetup, goals: CoachGoals, catalog: List<ExerciseDef>, kit: Kit, recent: RecentTrainingDto?,
        mode: dev.avijit.orbithealth.sync.CoachModeDto? = null, diet: List<String> = emptyList(),
        session: dev.avijit.orbithealth.sync.SessionContextDto? = null,
    ): CoachContextDto {
        val pool = eligible(catalog, setup.defaultWhere, kit, setup.limits)
        return CoachContextDto(
            profile = CoachProfileDto(
                goals = goals.kinds.map { it.name }.sorted(), daysPerWeek = setup.trainingDays.size.coerceIn(1, 7),
                trainingDays = setup.trainingDays.sorted(), where = setup.defaultWhere.wireCode(),
            ),
            kit = KitDto(kit.gym, kit.home),
            limits = setup.limits.let { LimitsDto(it.knees, it.back, it.wrists, it.noJumping) },
            eligible = pool.map { EligibleExerciseDto(it.id, it.pattern, it.equipment.sorted(), it.level.name, station = dev.avijit.orbithealth.coach.engine.stationOf(it)) },
            recent = recent,
            mode = mode,
            session = session,
            diet = diet,
        )
    }

    /** The mode as the brain sees it (explain-only: the phone enforces the rules). Strikes are this ISO week's misses. */
    fun dev.avijit.orbithealth.coach.engine.ModeState.toDto(today: java.time.LocalDate): dev.avijit.orbithealth.sync.CoachModeDto =
        dev.avijit.orbithealth.sync.CoachModeDto(mode.name, lockedUntil?.toString(), paused, dev.avijit.orbithealth.coach.engine.missesThisWeek(this, today))

    /**
     * [this] request with only what the paired server's scopes allow: goals only with COACH, injury limits only with
     * TRAINING (the server still gets the eligible list, which the limits already shaped).
     */
    fun dev.avijit.orbithealth.sync.CoachProgramRequest.withinScopes(scopes: Set<String>): dev.avijit.orbithealth.sync.CoachProgramRequest =
        copy(context = context.withinScopes(scopes))

    /** The same rule for any coach context (programme drafts and the weekly review). */
    fun dev.avijit.orbithealth.sync.CoachContextDto.withinScopes(scopes: Set<String>): dev.avijit.orbithealth.sync.CoachContextDto {
        val goals = dev.avijit.orbithealth.sync.Scope.COACH.wire in scopes
        val limits = dev.avijit.orbithealth.sync.Scope.TRAINING.wire in scopes
        // Food preferences are coach-memory facts on the phone: they travel only with that scope.
        val food = dev.avijit.orbithealth.sync.Scope.COACH_MEMORY.wire in scopes
        return copy(
            profile = if (goals) profile else profile.copy(goals = emptyList()),
            limits = if (limits) this.limits else LimitsDto(),
            diet = if (food) diet else emptyList(),
        )
    }

    /**
     * The context a coach moment is worded with: the mode only, plus what the scopes allow. With `training`: recent
     * training, today's session (place kind and minutes only) and the training days; goals only with `coach`, limits
     * only with `training`, diet only with `coach_memory` (as [withinScopes]). Never kit, eligible exercises, place ids
     * or busy stations: wording a sentence needs none of them.
     */
    fun momentContext(
        scopes: Set<String>,
        mode: dev.avijit.orbithealth.sync.CoachModeDto?,
        goals: List<String> = emptyList(),
        trainingDays: List<Int> = emptyList(),
        limits: Limits = Limits.NONE,
        diet: List<String> = emptyList(),
        recent: RecentTrainingDto? = null,
        session: dev.avijit.orbithealth.sync.SessionContextDto? = null,
    ): CoachContextDto {
        val training = dev.avijit.orbithealth.sync.Scope.TRAINING.wire in scopes
        val coach = dev.avijit.orbithealth.sync.Scope.COACH.wire in scopes
        val memory = dev.avijit.orbithealth.sync.Scope.COACH_MEMORY.wire in scopes
        return CoachContextDto(
            profile = CoachProfileDto(
                goals = if (coach) goals.sorted() else emptyList(),
                trainingDays = if (training) trainingDays.sorted() else emptyList(),
                daysPerWeek = if (training) trainingDays.size.coerceIn(1, 7) else CoachProfileDto().daysPerWeek,
            ),
            limits = if (training) limits.let { LimitsDto(it.knees, it.back, it.wrists, it.noJumping) } else LimitsDto(),
            recent = if (training) recent else null,
            session = if (training) session?.let { dev.avijit.orbithealth.sync.SessionContextDto(placeId = "", placeKind = it.placeKind, minutes = it.minutes, hour = it.hour) } else null,
            mode = mode,
            diet = if (memory) diet else emptyList(),
        )
    }

    fun Limits.isNone() = this == Limits.NONE
}
