package dev.avijit.orbithealth.cycle

/** [url] is an NHS page or a charity's `tel:` number. It's null after a pregnancy, because the address could hint at what happened. */
data class GuidanceItem(val id: String, val title: String, val body: String, val url: String?)

/**
 * Signs that need the same [contact]. Any one of them is enough. [url] is an NHS page, and null after a pregnancy.
 * [dial] has the national numbers in [contact], in the same order, for call buttons: empty if the only number
 * is a local one. The 55 to press during a 999 call isn't one. Show [note] with the signs.
 */
data class UrgentGroup(
    val contact: String,
    val signs: List<String>,
    val url: String?,
    val dial: List<String>,
    val note: String? = null,
)

private const val NHS = "https://www.nhs.uk"
private const val EXERCISE_PAGE = "$NHS/pregnancy/keeping-well/exercise/"
private const val FOODS_PAGE = "$NHS/pregnancy/keeping-well/foods-to-avoid/"
private const val VITAMINS_PAGE = "$NHS/pregnancy/keeping-well/pregnancy-vitamins-and-supplements/"
private const val MOVEMENTS_PAGE = "$NHS/pregnancy/keeping-well/your-babys-movements/"
private const val TRYING_PAGE = "$NHS/pregnancy/trying-for-a-baby/trying-to-get-pregnant/"
private const val BLEEDING_PAGE = "$NHS/pregnancy/common-symptoms/vaginal-bleeding/"
private const val ECTOPIC_PAGE = "$NHS/conditions/ectopic-pregnancy/"
private const val PRE_ECLAMPSIA_PAGE = "$NHS/conditions/pre-eclampsia/"
private const val STROKE_PAGE = "$NHS/conditions/stroke/symptoms/"

private const val MENTAL_HEALTH_PAGE =
    "$NHS/nhs-services/mental-health-services/where-to-get-urgent-help-for-mental-health/"

private const val DOMESTIC_ABUSE_PAGE = "$NHS/live-well/getting-help-for-domestic-violence/"

private const val FOLIC_ACID = "Take 400 micrograms of folic acid a day, ideally from 3 months before trying and for the first " +
    "12 weeks of pregnancy. Some people need 5 mg, which is on prescription, so ask your GP."

/**
 * 999 for anyone, so the same signs are in both lists, in their own group straight after the main 999 one. From
 * /conditions/stroke/symptoms/, /conditions/anaphylaxis/ and /conditions/shortness-of-breath/. 999 is our more cautious choice for the first one: the NHS pages we read don't say
 * who to call for a fit or not waking up.
 */
private val ANYONE_999 = listOf(
    "A fit (seizure), or someone who won't wake up",
    "Signs of a stroke (a drooping face, a weak or numb arm, or slurred or confused speech, even if they've stopped)",
    "Signs of a severe allergic reaction (a swollen mouth, lips, tongue or throat, or difficulty breathing or swallowing)",
    "Lips or skin turning blue, grey or very pale",
    "Anything else that seems life-threatening",
)

private const val WORRIED_ABOUT_SOMEONE =
    "The person may not realise they're ill, so if you're worried about someone, call for them."

/**
 * The same text in both lists, so it never mentions a baby. Keep the two groups together. Also from
 * /conditions/post-partum-psychosis/ and /mental-health/conditions/post-natal-depression/overview/.
 */
private fun mentalHealth(url: String?) = listOf(
    UrgentGroup(
        "Call 999 or go to A&E. Don't drive yourself",
        // The only text that can say "safe". Everywhere else it could sound like a promise.
        listOf("Someone's life is at risk, or you don't feel you can keep yourself or someone else safe"),
        url,
        dial = listOf("999"),
        note = WORRIED_ABOUT_SOMEONE,
    ),
    UrgentGroup(
        "Get an urgent same-day GP appointment, or call 111 and choose the mental health option. You can also call " +
            "Samaritans on 116 123, day or night",
        listOf(
            "Thoughts of suicide, or of harming yourself or someone else",
            "Seeing or hearing things that aren't there",
            "Feeling very confused",
            "Unusually high or rapidly changing moods",
        ),
        url,
        dial = listOf("111", "116123"),
        note = WORRIED_ABOUT_SOMEONE,
    ),
)

private const val PRIVATE_CALLS =
    "If someone might check your phone, use another one if you can. Calls can show in your call history."

/**
 * The same text in both lists. It never says who the person might be. From [DOMESTIC_ABUSE_PAGE],
 * /live-well/sexual-health/help-after-rape-and-sexual-assault/ and gov.uk/guidance/domestic-abuse-how-to-get-help.
 * No hours are shown if the page we read gave none, or if we only have them from one page.
 * The Wales number is from gov.wales/live-fear-free/contact-live-fear-free, which runs the helpline, and matches Welsh
 * Women's Aid. On 1 Dec 2026, the GOV.UK page had it wrong, as 0808 80 10 100: don't copy it from there, or link to it.
 */
private fun hurtOrFrightened(url: String?) = listOf(
    UrgentGroup(
        "Call 999. If you can't speak, listen to the operator. Cough or tap the handset if you can. On a mobile, press 55 " +
            "when asked. This doesn't let the police track your location.",
        listOf("Someone hurting or frightening you, if you're in immediate danger"),
        url,
        dial = listOf("999"),
        note = PRIVATE_CALLS,
    ),
    UrgentGroup(
        "Free advice, even if it's not an emergency: England 0808 2000 247 (24 hours), Scotland 0800 027 1234, Wales " +
            "0808 80 10 800 (24 hours), Northern Ireland 0808 802 1414; Men's Advice Line 0808 801 0327; rape and sexual " +
            "abuse support in England and Wales 0808 500 2222 (24 hours). You can also tell your GP or midwife.",
        listOf("Someone hurting or frightening you"),
        url,
        dial = listOf("08082000247", "08000271234", "08088010800", "08088021414", "08088010327", "08085002222"),
        note = PRIVATE_CALLS,
    ),
)

/**
 * Fixed health text, checked against the linked NHS pages and the sources in comments on [CHECKED]. Never AI, and it
 * works offline. Don't change urgent text without checking its pages: never make it less urgent, drop a sign or change
 * its contact.
 */
object Guidance {
    const val CHECKED = "30 Nov 2026"

    /** Show this wherever [afterUrgent] is shown. [afterNotes] already include it. */
    const val NHS_ADVICE = "Based on NHS advice."

    /** Show this wherever the numbers are shown. */
    const val UK_ONLY = "These numbers only work in the UK. Anywhere else, use your local emergency services."

    const val FOOD_SAFETY = "Use pasteurised dairy, wash fruit, veg and salad, and cook meat, fish and eggs all the way through."

    /** Shown with every session. It also shows after a pregnancy ends, so it never mentions one. */
    val exercise: List<String> = listOf(
        "Stop if you feel uncomfortable, too hot or unwell.",
        "Don't lie flat on your back for more than a few minutes.",
        "Avoid sports with a risk of falling or being hit.",
    )

    val preparing: List<GuidanceItem> = listOf(
        GuidanceItem("preparing_folic_acid", "Folic acid", FOLIC_ACID, VITAMINS_PAGE), // and TRYING_PAGE
        GuidanceItem(
            "preparing_trying",
            "When to try",
            "Try every 2 to 3 days. Talk to your GP sooner if you have a known condition or any concern.",
            TRYING_PAGE,
        ),
    )

    val pregnancy: List<GuidanceItem> = listOf(
        GuidanceItem("pregnancy_folic_acid", "Folic acid", FOLIC_ACID, VITAMINS_PAGE),
        GuidanceItem(
            "pregnancy_vitamins",
            "Vitamin D and vitamin A",
            "Take 10 micrograms of vitamin D a day from October to March. Some people need it all year. Don't take " +
                "supplements containing vitamin A (retinol).",
            VITAMINS_PAGE,
        ),
        GuidanceItem("pregnancy_caffeine", "Caffeine", "Have at most 200 mg of caffeine a day.", FOODS_PAGE),
        GuidanceItem("pregnancy_alcohol_liver", "Alcohol and liver", "Avoid alcohol and liver.", FOODS_PAGE),
        GuidanceItem(
            "pregnancy_foods",
            "Foods to avoid or limit",
            "Not the full list: see the NHS page. Avoid unpasteurised dairy, raw or undercooked meat, liver pâté, raw fish or " +
                "shellfish, cold-smoked or cured fish, and shark, swordfish and marlin. Only eat mould-ripened soft cheese " +
                "and cured meats if they're thoroughly cooked or steaming hot. " +
                "Each week, have at most 4 cans or 2 steaks of tuna, and at most 2 portions of oily fish.",
            FOODS_PAGE,
        ),
        GuidanceItem(
            "pregnancy_doppler",
            "Home heartbeat dopplers",
            "Never use a home heartbeat doppler to check your baby.",
            MOVEMENTS_PAGE,
        ),
        GuidanceItem(
            "pregnancy_exercise",
            "Exercise",
            "Ask your midwife or doctor if exercise is OK for you. " + exercise.joinToString(" "),
            EXERCISE_PAGE,
        ),
    )

    /** 999 for a fit or someone who won't wake up is our more cautious choice: see [ANYONE_999]. */
    val urgent: List<UrgentGroup> = listOf(
        // Also ECTOPIC_PAGE, and /pregnancy/labour-and-birth/signs-of-labour/premature-labour-and-birth/ and
        // /pregnancy/labour-and-birth/signs-that-labour-has-begun/.
        UrgentGroup(
            "Call 999",
            listOf(
                "Severe tummy pain that stops you doing everyday things, or focusing on TV or reading",
                "Bleeding with shoulder pain, or with feeling sick, faint or dizzy, or passing out",
                "Heavy bleeding that soaks a pad soon after putting it on",
                "Sudden intense tummy pain with feeling very dizzy or fainting, feeling sick or looking very pale",
                "The baby is coming now with a strong urge to push",
            ),
            BLEEDING_PAGE,
            dial = listOf("999"),
        ),
        // Also the other pages in ANYONE_999's comment.
        UrgentGroup("Call 999", ANYONE_999, STROKE_PAGE, dial = listOf("999")),
        *mentalHealth(MENTAL_HEALTH_PAGE).toTypedArray(),
        *hurtOrFrightened(DOMESTIC_ABUSE_PAGE).toTypedArray(),
        // Also BLEEDING_PAGE, MOVEMENTS_PAGE and the two labour pages above.
        UrgentGroup(
            "Call your maternity unit now, day or night (111 if you can't reach them)",
            listOf(
                "Any bleeding (under 20 weeks, an early pregnancy unit can also help)",
                "Your baby's movements are less than usual, have stopped or have changed (don't wait until tomorrow)",
                "A severe headache",
                "Blurred vision or flashing lights",
                "Pain below the ribs",
                "Sudden swelling of the face, hands or feet",
                "Vomiting with feeling very unwell",
                "Your waters breaking",
                "Before 37 weeks: contractions or tightenings",
                "Before 37 weeks: period-type pains",
                "Before 37 weeks: unusual backache",
            ),
            PRE_ECLAMPSIA_PAGE,
            dial = listOf("111"),
        ),
        // Also BLEEDING_PAGE.
        UrgentGroup(
            "Early pregnancy (or a missed period and possibly pregnant, even without a positive test): call your GP " +
                "or 111. Call 999 for anything in the 999 list",
            listOf(
                "Low tummy pain on one side",
                "Bleeding or brown discharge",
                "Pain in the tip of your shoulder",
                "Discomfort when you pee or poo",
            ),
            ECTOPIC_PAGE,
            dial = listOf("111", "999"),
        ),
        UrgentGroup("Tell your midwife", listOf("No movement felt by 24 weeks"), MOVEMENTS_PAGE, dial = emptyList()),
    )

    // The "after" text never asks or hints what happened, so it has no links. Each sign uses the most urgent advice on
    // these pages, or something more cautious:
    //   /pregnancy/labour-and-birth/your-body/
    //   /tests-and-treatments/caesarean-section/recovery/
    //   /conditions/miscarriage/
    //   /tests-and-treatments/abortion/recovery/
    //   /conditions/baby/support-and-services/keeping-fit-and-healthy-with-a-baby/ (exercise)

    /**
     * Show with [NHS_ADVICE] and [afterNotes]. 999 for all chest pain and breathing difficulty is our more cautious
     * choice: NHS pages say 999 for the more serious forms (/conditions/chest-pain/ and /conditions/shortness-of-breath/),
     * and the after-birth page says to tell your midwife, health visitor or GP straight away. So is 999 for a fit or
     * someone who won't wake up: see [ANYONE_999].
     */
    val afterUrgent: List<UrgentGroup> = listOf(
        UrgentGroup(
            "Call 999. Don't drive yourself",
            listOf(
                "Heavy bleeding that soaks a pad soon after putting it on, or sudden very heavy blood loss",
                "Bleeding with severe tummy pain, shoulder pain, feeling sick, faint or dizzy, or passing out",
                "Chest pain or difficulty breathing",
            ),
            url = null,
            dial = listOf("999"),
        ),
        UrgentGroup("Call 999. Don't drive yourself", ANYONE_999, url = null, dial = listOf("999")),
        *mentalHealth(url = null).toTypedArray(),
        *hurtOrFrightened(url = null).toTypedArray(),
        UrgentGroup(
            "Call your midwife, maternity unit or GP straight away (111 if you can't reach them)",
            listOf(
                "A high temperature or flu-like feelings",
                "Unusual or smelly discharge, or leaking fluid",
                "A sore, tender tummy",
                "Pain, swelling or redness in one leg",
                "A severe headache, changes in your vision or vomiting",
                "Large clots",
                "A wound that's more red, painful or swollen, or leaking",
                "Bleeding or pain that isn't getting better after a few days",
                "Still feeling pregnant after about a week",
                "Anything that worries you",
            ),
            url = null,
            dial = listOf("111"),
        ),
    )

    /** Show with [afterUrgent]. */
    val afterNotes: List<GuidanceItem> = listOf(
        GuidanceItem(
            "after_bleeding",
            "Bleeding",
            "Bleeding can last for days or weeks, and isn't always a period. $NHS_ADVICE",
            url = null,
        ),
        GuidanceItem(
            "after_periods",
            "Before your periods come back",
            "You can get pregnant again before your periods come back. $NHS_ADVICE",
            url = null,
        ),
        GuidanceItem(
            "after_exercise",
            "Exercise",
            "For exercise, ask your midwife, GP or physio first. $NHS_ADVICE",
            url = null,
        ),
    )

    /** Goes under "If you'd like someone to talk to", which is never expanded by default. The only text naming charities. */
    val support: List<GuidanceItem> = listOf(
        GuidanceItem("support_midwife_gp", "Your midwife or GP", "You can talk to your midwife or GP.", url = null),
        GuidanceItem("support_miscarriage_uk", "Miscarriage UK", "Call 0303 003 6464.", "tel:03030036464"),
        GuidanceItem("support_tommys", "Tommy's", "Call 0800 0147 800.", "tel:08000147800"),
    )
}
