package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.content.Gender
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The coaching setup in its own preferences file (`coach_setup.preferences_pb`). Until the user saves one (onboarding
 * v3), [fallback] answers: bodyweight at home, no limits, the athlete matching the user's sex, Mon/Wed/Fri.
 */
class DataStoreCoachSetupStore(
    private val store: DataStore<Preferences>,
    private val fallback: suspend () -> CoachSetup = { CoachSetupDefaults.of(null) },
) : CoachSetupStore {
    constructor(context: Context, fallback: suspend () -> CoachSetup) :
        this(PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("coach_setup") }), fallback)

    constructor(file: File, fallback: suspend () -> CoachSetup = { CoachSetupDefaults.of(null) }) :
        this(PreferenceDataStoreFactory.create(produceFile = { file }), fallback)

    override val setup: Flow<CoachSetup> = store.data.map { p -> read(p) ?: fallback() }

    /** The [programKey] of the setup the programme was last built from by [finishSetup]. */
    suspend fun builtKey(): String? = store.data.first()[BUILT]

    suspend fun markBuilt(key: String) { store.edit { it[BUILT] = key } }

    /** Whether the user ever saved a setup (the upgrade path builds from defaults when not). */
    val saved: Flow<Boolean> = store.data.map { it[SAVED] == true }

    override suspend fun save(setup: CoachSetup) {
        store.edit { p ->
            p[SAVED] = true
            p[KIT_GYM] = setup.kit.gym
            p[KIT_HOME] = setup.kit.home
            p[LIMITS] = buildSet {
                if (setup.limits.knees) add("knees")
                if (setup.limits.back) add("back")
                if (setup.limits.wrists) add("wrists")
                if (setup.limits.noJumping) add("no_jumping")
            }
            p[WHERE] = setup.defaultWhere.name
            p[ATHLETE] = setup.athlete.name
            p[DAYS] = setup.trainingDays.filter { it in 1..7 }.map { it.toString() }.toSet()
            if (setup.preferredTime != null) p[TIME] = setup.preferredTime else p.remove(TIME)
            p[AUTO_SMALL] = setup.autoApplySmall
            p[LEARN] = setup.learnFromChats
        }
    }

    private fun read(p: Preferences): CoachSetup? {
        if (p[SAVED] != true) return null
        val limits = p[LIMITS].orEmpty()
        return CoachSetup(
            kit = Kit(p[KIT_GYM].orEmpty(), p[KIT_HOME].orEmpty()),
            limits = Limits("knees" in limits, "back" in limits, "wrists" in limits, "no_jumping" in limits),
            defaultWhere = Where.entries.firstOrNull { it.name == p[WHERE] } ?: Where.HOME,
            athlete = Gender.entries.firstOrNull { it.name == p[ATHLETE] } ?: Gender.FEMALE,
            trainingDays = p[DAYS].orEmpty().mapNotNull { it.toIntOrNull() }.filter { it in 1..7 }.toSet().ifEmpty { CoachSetupDefaults.DAYS },
            preferredTime = p[TIME],
            autoApplySmall = p[AUTO_SMALL] ?: false, // off until the user turns it on in Coach setup
            learnFromChats = p[LEARN] ?: true,
        )
    }

    private companion object {
        val SAVED = booleanPreferencesKey("saved")
        val KIT_GYM = stringSetPreferencesKey("kit_gym")
        val KIT_HOME = stringSetPreferencesKey("kit_home")
        val LIMITS = stringSetPreferencesKey("limits")
        val WHERE = stringPreferencesKey("where")
        val ATHLETE = stringPreferencesKey("athlete")
        val DAYS = stringSetPreferencesKey("training_days")
        val TIME = stringPreferencesKey("preferred_time")
        val AUTO_SMALL = booleanPreferencesKey("auto_apply_small")
        val LEARN = booleanPreferencesKey("learn_from_chats")
        val BUILT = stringPreferencesKey("built_key")
    }
}

object CoachSetupDefaults {
    val DAYS: Set<Int> = setOf(1, 3, 5)

    /** The setup before the user chose one: bodyweight at home, no limits, the athlete matching [male] when known; small changes wait. */
    fun of(male: Boolean?): CoachSetup = CoachSetup(
        kit = Kit.NONE, limits = Limits.NONE, defaultWhere = Where.HOME,
        athlete = if (male == true) Gender.MALE else Gender.FEMALE,
        trainingDays = DAYS, preferredTime = null, autoApplySmall = false, learnFromChats = true,
    )

    /**
     * The kit a programme is built with: what the user listed, or, when they listed nothing for the place they train,
     * the default for that place ([Kit.FULL_GYM] at a gym, [Kit.NONE] at home or outdoors).
     */
    fun kitFor(setup: CoachSetup): Kit =
        if (setup.defaultWhere == Where.GYM && setup.kit.gym.isEmpty()) setup.kit.copy(gym = Kit.FULL_GYM.gym) else setup.kit
}

/**
 * This setup with its kit taken from the saved [places] ([kitFromPlaces]: the first gym's kit, and the first home's,
 * else hotel's, else outdoor's); a kind with no place keeps the old kit. Places are where kit is edited from 0.9.
 */
fun CoachSetup.withKitFrom(places: List<dev.avijit.orbithealth.coach.engine.Place>): CoachSetup =
    copy(kit = dev.avijit.orbithealth.coach.engine.kitFromPlaces(places, kit))

/** What a programme is built from (kit, limits, athlete, place, days): a change means the programme is out of date. */
fun CoachSetup.programKey(): String = listOf(
    kit.gym.sorted().joinToString(","), kit.home.sorted().joinToString(","),
    "${limits.knees}${limits.back}${limits.wrists}${limits.noJumping}", athlete.name, defaultWhere.name, trainingDays.sorted().joinToString(","),
).joinToString("|")

/**
 * Onboarding v3 finished (or was put off, or resumed and finished): the setup it showed is saved, and the programme is
 * (re)built when there is none or the kit, limits, athlete, place or days changed since [builtKey] last recorded.
 * Returns the new programme, or null when nothing needed building (or building failed: Today then offers to build).
 */
suspend fun CoachPlatform.finishSetup(builtKey: suspend () -> String? = { null }, markBuilt: suspend (String) -> Unit = {}): dev.avijit.orbithealth.coach.engine.Program? {
    val setup = setupStore.setup.first()
    setupStore.save(setup)
    val key = setup.programKey()
    if (builtKey() == key && training.activeProgram.first() != null) return null
    return try {
        training.buildProgram().also { markBuilt(key) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
