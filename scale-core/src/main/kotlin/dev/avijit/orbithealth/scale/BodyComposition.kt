package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.ring.Sex
import kotlin.math.ln

/** Which body-fat equation to use when the scale measured impedance. */
enum class FatEquation {
    /** Jebb et al. 2000: foot-to-foot BIA against a 4-compartment model, UK adults. The default. */
    JEBB_2000,
    /** Wu et al. 2015: foot-to-foot BIA against DXA, Taiwanese adults. Opt-in for East Asian users. */
    WU_2015_EAST_ASIAN,
}

/** Which basal-metabolic-rate equation to use. */
enum class BmrEquation {
    /** Mifflin-St Jeor 1990, from weight, height, age and sex. The default. */
    MIFFLIN_ST_JEOR,
    /** Cunningham 1991 from fat-free mass: opt-in for athletic people. */
    CUNNINGHAM_ATHLETIC,
}

/** How body fat was worked out for a weigh-in. */
enum class FatMethod { IMPEDANCE, WAIST, BMI }

/** What a body-composition model needs: who, and what the scale measured. */
data class BodyInput(
    val sex: Sex,
    val age: Int,
    val heightCm: Double,
    val weightKg: Double,
    /** Foot-to-foot impedance from the scale; null when it measured none. */
    val impedanceOhm: Int? = null,
    /** Waist circumference, when the user has entered one (no-impedance fallback and waist-to-height ratio). */
    val waistCm: Double? = null,
    /** The user's own additive correction to body fat, in percentage points (e.g. −1.5 after a DXA scan). */
    val fatOffsetPct: Double = 0.0,
    val fatEquation: FatEquation = FatEquation.JEBB_2000,
    val bmrEquation: BmrEquation = BmrEquation.MIFFLIN_ST_JEOR,
    /** Lee 2000's ethnicity term (−1.2 Asian, +1.4 African American, 0 otherwise). Kept at 0 for now. */
    val leeRaceTerm: Double = 0.0,
)

/**
 * One estimated number, with the published method it comes from (citation and DOI) so the screen can show "where this
 * comes from", and how far off it can be when known.
 */
data class Estimate(val value: Double, val unit: String, val source: String, val accuracy: String? = null)

/** Waist-to-height bands (NICE NG246; Ashwell 2012). */
enum class WaistBand(val label: String) { LOW("Low"), HEALTHY("Healthy"), INCREASED("Increased"), HIGH("High") }

data class WaistToHeight(val ratio: Double, val band: WaistBand, val source: String)

/**
 * Body-composition estimates for one weigh-in. The scale measures only weight and impedance; everything else is an
 * estimate from published equations. Bone mass, protein, visceral fat level and metabolic age are deliberately absent:
 * none of them can be measured by a foot-to-foot scale.
 */
data class BodyComposition(
    val bmi: Estimate,
    val fatPct: Estimate,
    val fatMassKg: Estimate,
    val fatFreeMassKg: Estimate,
    val waterPct: Estimate,
    /** Skeletal muscle; null when no equation applies (BMI 30+ without impedance). */
    val muscleMassKg: Estimate?,
    val bmrKcal: Estimate,
    /** The visceral-fat stand-in; null without a waist measurement. */
    val waistToHeight: WaistToHeight?,
    val fatMethod: FatMethod,
) {
    val usedImpedance: Boolean get() = fatMethod == FatMethod.IMPEDANCE
}

/**
 * Turns a weigh-in into body-composition estimates. Behind an interface so a better model can replace [OpenBiaModel]
 * without touching storage or screens (raw weight and impedance are stored; estimates are computed when shown).
 */
interface BodyCompositionModel {
    /** Stable id of the model and its version, e.g. "open-bia-2". */
    val id: String
    fun estimate(input: BodyInput): BodyComposition
}

/**
 * The open model, from equations validated on foot-to-foot scales where they exist (H cm, Hm metres, W kg, A years,
 * R ohms; male/female 1 or 0, averaged when sex is unspecified):
 * - Body fat with impedance: Jebb 2000 (default) or Wu 2015 (East Asian); without impedance: Woolcott 2018 from waist,
 *   else Deurenberg 1991 from BMI. Fat-free mass = W·(1 − %BF/100), plus the user's calibration offset.
 * - Water: 0.73 × fat-free mass (Wang 1999), derived, not measured.
 * - Skeletal muscle: Lee 2000 when BMI < 30, else Janssen 2000 from impedance (built on hand-to-foot BIA).
 * - BMR: Mifflin-St Jeor 1990, or Cunningham 1991 from fat-free mass (athletic, opt-in).
 * - Waist-to-height ratio and band when a waist is known.
 */
object OpenBiaModel : BodyCompositionModel {
    override val id = "open-bia-2"

    const val SRC_BMI = "Weight ÷ height² (Quetelet index, as used by the WHO)."
    const val SRC_JEBB = "Jebb SA et al. 2000, Br J Nutr, doi:10.1017/S0007114500000155. %BF = −156.1 − 89.1·ln(Hm) + " +
        "45.6·ln(W) + 0.120·A + 0.0494·R + 19.6·ln(Hm)·female (foot-to-foot BIA, 4-compartment reference)."
    const val SRC_WU = "Wu CS et al. 2015, Nutr J, doi:10.1186/s12937-015-0041-0. FFM = 13.055 + 0.204·W + 0.394·H²/R " +
        "− 0.136·A + 8.125·male (foot-to-foot BIA against DXA, Taiwanese adults)."
    const val SRC_WOOLCOTT = "Woolcott OO & Bergman RN 2018, Sci Rep, doi:10.1038/s41598-018-29362-1. " +
        "%BF = 64 − 20·(height ÷ waist) + 12·female. Used because the scale measured no impedance."
    const val SRC_DEURENBERG = "Deurenberg P et al. 1991, Br J Nutr, doi:10.1079/bjn19910073. %BF = 1.20·BMI + 0.23·A − " +
        "10.8·male − 5.4. Used because the scale measured no impedance."
    const val SRC_WATER = "Total body water = 0.73 × fat-free mass (Wang Z et al. 1999, Am J Clin Nutr, " +
        "doi:10.1093/ajcn/69.5.833). Derived from fat-free mass, not measured: it cannot show dehydration."
    const val SRC_LEE = "Lee RC et al. 2000, Am J Clin Nutr, doi:10.1093/ajcn/72.3.796. Skeletal muscle = 0.244·W + 7.80·Hm " +
        "+ 6.6·male − 0.098·A − 3.3 (for BMI under 30)."
    const val SRC_JANSSEN = "Janssen I et al. 2000, J Appl Physiol, doi:10.1152/jappl.2000.89.2.465. Skeletal muscle = " +
        "0.401·H²/R + 3.825·male − 0.071·A + 5.102. Built on hand-to-foot BIA, so approximate on a scale."
    const val SRC_MIFFLIN = "Mifflin MD et al. 1990, Am J Clin Nutr, doi:10.1093/ajcn/51.2.241. 10·W + 6.25·H − 5·A + 5 " +
        "(men) or − 161 (women), kcal per day."
    const val SRC_CUNNINGHAM = "Cunningham JJ 1991, Am J Clin Nutr, doi:10.1093/ajcn/54.6.963. 370 + 21.6 × fat-free mass, " +
        "kcal per day (athletic setting)."
    const val SRC_WHTR = "Waist ÷ height. Under 0.4 low, 0.40–0.49 healthy, 0.50–0.59 increased, 0.60 or more high " +
        "(NICE NG246; Ashwell M et al. 2012, Obes Rev, doi:10.1111/j.1467-789X.2011.00952.x)."
    const val SRC_OFFSET = " Includes your body-fat calibration offset."

    const val ACC_JEBB = "about ±4 points (SD)"
    const val ACC_WU = "about ±3 kg fat-free mass (SEE)"
    const val ACC_DEURENBERG = "about ±4 points (SEE)"
    const val ACC_MUSCLE = "about ±3 kg (SEE)"

    /** Jebb 2000 residual SD and Deurenberg 1991 SEE, in body-fat points; Wu 2015 SEE in kg of fat-free mass. */
    const val JEBB_SD_PTS = 4.1
    const val DEURENBERG_SEE_PTS = 4.1
    const val WU_SEE_KG = 3.17

    /** The kg error of fat mass and fat-free mass: a points error taken at [weightKg] ("about ±3.0 kg" at 72 kg). */
    fun kgAccuracy(pts: Double, weightKg: Double, what: String) = "about ±%.1f kg (%s)".format(java.util.Locale.UK, pts / 100 * weightKg, what)

    const val WATER_FRACTION = 0.73

    /** Impedances outside this range are treated as no reading (bare feet on a home scale read roughly 300–900 Ω). */
    val PLAUSIBLE_OHMS = 150..1500

    /** Body fat is clamped to a physiological range so a bad reading never shows an impossible number. */
    const val MIN_FAT_PCT = 3.0
    const val MAX_FAT_PCT = 70.0

    fun bmi(weightKg: Double, heightCm: Double): Double = weightKg / ((heightCm / 100) * (heightCm / 100))

    /** Jebb 2000 body fat % ([female] 1 or 0; 0.5 averages). Height in metres, as the equation needs. */
    fun jebbFatPct(heightCm: Double, weightKg: Double, age: Int, ohms: Double, female: Double): Double {
        val lnH = ln(heightCm / 100)
        return -156.1 - 89.1 * lnH + 45.6 * ln(weightKg) + 0.120 * age + 0.0494 * ohms + 19.6 * lnH * female
    }

    /** Wu 2015 fat-free mass (kg); [male] 1 or 0. */
    fun wuFfm(heightCm: Double, weightKg: Double, age: Int, ohms: Double, male: Double): Double =
        13.055 + 0.204 * weightKg + 0.394 * heightCm * heightCm / ohms - 0.136 * age + 8.125 * male

    /** Woolcott 2018 relative fat mass (body fat %) from height and waist; [female] 1 or 0. */
    fun woolcottFatPct(heightCm: Double, waistCm: Double, female: Double): Double = 64 - 20 * (heightCm / waistCm) + 12 * female

    /** Deurenberg 1991 body fat % from BMI; [male] 1 or 0. */
    fun deurenbergFatPct(bmi: Double, age: Int, male: Double): Double = 1.20 * bmi + 0.23 * age - 10.8 * male - 5.4

    /** Lee 2000 skeletal muscle (kg) without impedance; [male] 1 or 0. */
    fun leeMuscle(heightCm: Double, weightKg: Double, age: Int, male: Double, race: Double = 0.0): Double =
        0.244 * weightKg + 7.80 * (heightCm / 100) + 6.6 * male - 0.098 * age + race - 3.3

    /** Janssen 2000 skeletal muscle (kg); [male] 1 or 0. */
    fun janssenMuscle(heightCm: Double, ohms: Double, male: Double, age: Int): Double =
        0.401 * heightCm * heightCm / ohms + 3.825 * male - 0.071 * age + 5.102

    /** Mifflin-St Jeor 1990 BMR (kcal/day); [male] 1 or 0 (0.5 averages the two constants). */
    fun mifflin(weightKg: Double, heightCm: Double, age: Int, male: Double): Double =
        10 * weightKg + 6.25 * heightCm - 5 * age + (5 * male - 161 * (1 - male))

    /** Cunningham 1991 BMR (kcal/day) from fat-free mass. */
    fun cunningham(ffmKg: Double): Double = 370 + 21.6 * ffmKg

    fun waistBand(ratio: Double): WaistBand = when {
        ratio < 0.40 -> WaistBand.LOW
        ratio < 0.50 -> WaistBand.HEALTHY
        ratio < 0.60 -> WaistBand.INCREASED
        else -> WaistBand.HIGH
    }

    private fun maleFactor(sex: Sex) = when (sex) {
        Sex.MALE -> 1.0
        Sex.FEMALE -> 0.0
        Sex.UNSPECIFIED -> 0.5
    }

    override fun estimate(input: BodyInput): BodyComposition {
        require(input.heightCm > 0 && input.weightKg > 0) { "height and weight must be positive" }
        val w = input.weightKg
        val h = input.heightCm
        val male = maleFactor(input.sex)
        val female = 1 - male
        val bmi = bmi(w, h)
        val ohms = input.impedanceOhm?.takeIf { it in PLAUSIBLE_OHMS }?.toDouble()
        val waist = input.waistCm?.takeIf { it in 40.0..250.0 }

        val method: FatMethod
        val rawFat: Double
        val fatSource: String
        val fatAccuracy: String?
        val massAccuracy: String?
        when {
            ohms != null && input.fatEquation == FatEquation.WU_2015_EAST_ASIAN -> {
                method = FatMethod.IMPEDANCE
                rawFat = (1 - wuFfm(h, w, input.age, ohms, male) / w) * 100
                fatSource = SRC_WU; fatAccuracy = ACC_WU
                massAccuracy = "about ±%.1f kg (SEE)".format(java.util.Locale.UK, WU_SEE_KG)
            }
            ohms != null -> {
                method = FatMethod.IMPEDANCE
                rawFat = jebbFatPct(h, w, input.age, ohms, female)
                fatSource = SRC_JEBB; fatAccuracy = ACC_JEBB
                massAccuracy = kgAccuracy(JEBB_SD_PTS, w, "SD")
            }
            waist != null -> {
                method = FatMethod.WAIST
                rawFat = woolcottFatPct(h, waist, female)
                fatSource = SRC_WOOLCOTT; fatAccuracy = null
                massAccuracy = null
            }
            else -> {
                method = FatMethod.BMI
                rawFat = deurenbergFatPct(bmi, input.age, male)
                fatSource = SRC_DEURENBERG; fatAccuracy = ACC_DEURENBERG
                massAccuracy = kgAccuracy(DEURENBERG_SEE_PTS, w, "SEE")
            }
        }
        val offset = if (input.fatOffsetPct != 0.0) SRC_OFFSET else ""
        val fatPct = (rawFat + input.fatOffsetPct).coerceIn(MIN_FAT_PCT, MAX_FAT_PCT)
        val ffm = w * (1 - fatPct / 100)
        val fatMass = w - ffm
        val water = ffm * WATER_FRACTION

        val muscle = when {
            bmi < 30 -> Estimate(leeMuscle(h, w, input.age, male, input.leeRaceTerm), "kg", SRC_LEE, ACC_MUSCLE)
            ohms != null -> Estimate(janssenMuscle(h, ohms, male, input.age).coerceIn(0.0, ffm), "kg", SRC_JANSSEN, ACC_MUSCLE)
            else -> null
        }
        val bmr = when (input.bmrEquation) {
            BmrEquation.MIFFLIN_ST_JEOR -> Estimate(mifflin(w, h, input.age, male), "kcal", SRC_MIFFLIN)
            BmrEquation.CUNNINGHAM_ATHLETIC -> Estimate(cunningham(ffm), "kcal", "$SRC_CUNNINGHAM Fat-free mass: $fatSource")
        }
        val whtr = waist?.let { val r = it / h; WaistToHeight(r, waistBand(r), SRC_WHTR) }

        return BodyComposition(
            bmi = Estimate(bmi, "", SRC_BMI),
            fatPct = Estimate(fatPct, "%", fatSource + offset, fatAccuracy),
            fatMassKg = Estimate(fatMass, "kg", fatSource + offset, massAccuracy),
            fatFreeMassKg = Estimate(ffm, "kg", "Weight × (1 − body fat %). Body fat: $fatSource$offset", massAccuracy),
            waterPct = Estimate(water / w * 100, "%", "$SRC_WATER Fat-free mass: $fatSource"),
            muscleMassKg = muscle,
            bmrKcal = bmr,
            waistToHeight = whtr,
            fatMethod = method,
        )
    }
}
