package dev.avijit.orbithealth.prefs

import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.BmrEquation
import dev.avijit.orbithealth.scale.BodyInput
import dev.avijit.orbithealth.scale.FatEquation
import dev.avijit.orbithealth.scale.ScaleUser
import java.time.LocalDate
import java.time.Period

/** The paired body-composition scale: its family (re-opens it), BLE address and the model matched at pairing. */
data class PairedScale(val familyId: String, val address: String, val modelName: String? = null) {
    /** Stored with each weigh-in ("renpho55:AA:BB:…"). */
    val deviceId: String get() = "$familyId:$address"
}

/**
 * What a weigh-in needs to know about the person, built from settings: the ring's profile (height, weight, sex) plus
 * the birthday and the body-composition preferences.
 */
data class BodyProfile(
    val sex: Sex,
    val birthDate: LocalDate,
    val heightCm: Double,
    val weightKg: Double,
    val waistCm: Double? = null,
    val fatOffsetPct: Double = 0.0,
    val eastAsian: Boolean = false,
    val athletic: Boolean = false,
) {
    fun age(today: LocalDate): Int = Period.between(birthDate, today).years.coerceAtLeast(0)

    /** The model input for a weigh-in of [kg] / [impedanceOhm] on [today]. */
    fun input(kg: Double, impedanceOhm: Int?, today: LocalDate) = BodyInput(
        sex = sex, age = age(today), heightCm = heightCm, weightKg = kg, impedanceOhm = impedanceOhm, waistCm = waistCm,
        fatOffsetPct = fatOffsetPct,
        fatEquation = if (eastAsian) FatEquation.WU_2015_EAST_ASIAN else FatEquation.JEBB_2000,
        bmrEquation = if (athletic) BmrEquation.CUNNINGHAM_ATHLETIC else BmrEquation.MIFFLIN_ST_JEOR,
    )

    /** Who is weighing, for the scale's handshake (always the guest slot). [baseKg]: the latest known weight. */
    fun scaleUser(baseKg: Double?): ScaleUser = ScaleUser(sex, birthDate, heightCm, baseKg ?: weightKg)

    /** What the weigh-in's short "About you" step still has to ask. */
    enum class Missing { HEIGHT, BIRTHDAY }

    companion object {
        /** The profile from [s], or null while a [missing] field is unanswered. */
        fun from(s: SettingsSnapshot): BodyProfile? {
            val p = s.profile ?: return null
            val bday = s.birthDate ?: return null
            return BodyProfile(
                sex = p.sex, birthDate = bday, heightCm = p.heightCm.toDouble(), weightKg = p.weightKg.toDouble(),
                waistCm = s.waistCm, fatOffsetPct = s.fatOffsetPct, eastAsian = s.fatEquationEastAsian, athletic = s.bmrAthletic,
            )
        }

        fun missing(s: SettingsSnapshot): Set<Missing> = buildSet {
            if (s.profile == null) add(Missing.HEIGHT)
            if (s.birthDate == null) add(Missing.BIRTHDAY)
        }

        /** A first guess at the birthday from the stored age (1 January), for prefilling the question. */
        fun guessBirthDate(s: SettingsSnapshot, today: LocalDate): LocalDate =
            s.birthDate ?: LocalDate.of(today.year - (s.profile?.age ?: 35), 1, 1)
    }
}
