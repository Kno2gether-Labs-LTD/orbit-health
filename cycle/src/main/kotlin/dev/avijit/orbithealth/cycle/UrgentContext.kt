package dev.avijit.orbithealth.cycle

/*
 * The only exceptions to the broad rules in UrgentCheck.kt. If it's unclear, it matches: a false alarm costs one tap, but
 * a missed emergency could cost a life. Each exception lists the words it allows, so any other word, such as a name,
 * cancels it. Don't use lists of words that cancel: a missing word would hide an emergency. "Fitting" and "kms" can't
 * check every word in a message, so they have narrow limits, and lists of words that cancel as well.
 */

private fun words(text: String): Set<String> = text.split(' ').toSet()

/** Only this many words are looked at on each side, so the time grows in line with the text. */
private const val NEARBY = 8

/** The words before [position] in the same clause, nearest first. */
private fun Words.before(position: Int, count: Int = NEARBY): List<String> =
    (position - 1 downTo maxOf(0, position - count)).takeWhile { !startsClause(it + 1) }.map(::text)

private fun Words.after(position: Int, count: Int = NEARBY): List<String> =
    (position + 1..minOf(size - 1, position + count)).takeWhile { !startsClause(it) }.map(::text)

private fun List<String>.startsWith(vararg start: String) = take(start.size) == start.toList()

/** The positions of words that only have an everyday meaning here. Everything else in the message still counts. */
internal fun everydayWords(words: Words): Set<Int> {
    val all = (0 until words.size).map(words::text)
    val everyday = HashSet<Int>()
    if (isUsualDose(words, all)) all.indices.filterTo(everyday) { all[it] == "all" }
    if (isOnlyAboutThings(words, all)) all.indices.filterTo(everyday) { all[it] == "safe" || all[it] == "unsafe" }
    if (!HELP.matchesAny(words)) all.indices.filterTo(everyday) { all[it] == "fitting" && isEverydayFitting(words, it) }
    everyday += everydayPhrases(words)
    return everyday
}

// Medicines

private val OWN_DOSE = words("i 've took taken all of my this morning today")
private val MEDICINE = words("prescribed daily tablets pills medication medicine medicines meds as usual normal directed")
private val VITAMINS = words("vitamins supplements")
private val AS_USUAL = Entries(listOf("as usual ", "as normal ", "as directed "))

/**
 * "I took all my tablets as usual" or "I took all my vitamins today", if that's the whole message. It has no words for
 * anyone else, harm, an amount, a supply or a named medicine, so none of those can be in the message.
 */
private fun isUsualDose(words: Words, all: List<String>): Boolean {
    if (all.firstOrNull() != "i" || "my" !in all || (0 until words.size - 1).any(words::endsClause)) return false
    if (all.count { it == "took" || it == "taken" } != 1 || all.count { it == "all" } > 1) return false
    return (all.all { it in OWN_DOSE || it in MEDICINE } && AS_USUAL.matchesAny(words)) ||
        (all.all { it in OWN_DOSE || it in VITAMINS } && all.any(VITAMINS::contains) && ("today" in all || "morning" in all))
}

// Not safe

private val BE = words("'s 're was were be been being")

/**
 * None is also a name or a place: "Brie", "Olive" and "the gym" aren't here. Neither is "food" or "meal": being sure the
 * food isn't safe can be a sign.
 */
private val THINGS = words(
    "exercise exercises workout workouts move moves lift lifts squat squats deadlift deadlifts lunge lunges ups planks " +
        "yoga machine treadmill weight weights recipe recipes cheese egg eggs sushi",
)
private val ABOUT_THINGS = THINGS + BE +
    words("not safe unsafe really very to eat do lift use the this that these those which are raw soft hot sit push heavy in when " +
        "pregnant pregnancy first second third trimester")
private val USES = words("eat do lift use")

/**
 * "Squats aren't safe" or "is it not safe to eat eggs", if every word in the message is on the list and each "safe" is
 * about a thing. So no person, name, home or place can be in the message.
 */
private fun isOnlyAboutThings(words: Words, all: List<String>): Boolean =
    all.all { it in ABOUT_THINGS || it == "it" } && all.indices.filter { all[it] == "safe" || all[it] == "unsafe" }.all { i ->
        val subject = words.before(i).firstOrNull { it !in BE && it != "not" && it != "really" && it != "very" }
        val after = words.after(i)
        subject in THINGS || (after.startsWith("to") && after.getOrNull(1) in USES && after.drop(2).take(2).any(THINGS::contains))
    }

// Fitting

/** Anything like this, anywhere, cancels every "fitting" exception. */
private val HELP = Entries(
    listOf("help", "ambulance", "999 ", "112 ", "emergency", "fell ", "fallen", "collaps", "floor", "hospital", "scared"),
)

/** "Started fitting in a run" could be a fit during the run. */
private val NOT_PLANNING = words("started start starts starting keep keeps kept still was were been began begun stopped stops again")
private val NUMBER_OF = words("some more a an few extra enough quick short another")
private val FITTED_IN = words(
    "run runs walk walks workout workouts exercise yoga pilates stretching steps sessions meal meals breakfast lunch dinner " +
        "snacks veg vegetables fruit",
)
private val TIME = words("minutes mins hour hours")

/** The only words allowed after the thing being fitted in. No places: "in yoga at school" must match. */
private val AFTER_FITTED_IN = words("before after around each every this week day lunch tea breakfast dinner our walk at")
private val AFTER_CLOTHES = words("better well properly too tightly really any more now me")

private fun isEverydayFitting(words: Words, i: Int): Boolean {
    val before = words.before(i)
    val after = words.after(i)
    if (after.size == NEARBY) return false // there could be more words after these
    return isFittingIn(before, after) || isFittingItem(after) || areClothesFitting(words, i, before, after) ||
        (after.startsWith("clothes") && before.startsWith("loose"))
}

/**
 * "I'm fitting in a run", "she's fitting more walks in" or "he's fitting in well". Only "I" and "we" can be "fitting in"
 * something else: "he's fitting in a run" could be a fit during the run.
 */
private fun isFittingIn(before: List<String>, after: List<String>): Boolean {
    if (before.any(NOT_PLANNING::contains)) return false
    val startsIn = after.startsWith("in")
    val rest = if (startsIn) after.drop(1) else after
    if (startsIn && rest.startsWith("well")) return rest.drop(1).all(words("at work")::contains)
    val isOwn = before.firstOrNull { it !in AROUND_BE } in setOf("i", "we")
    if (startsIn && !isOwn) return false
    if (rest.startsWith("time", "for")) return isOwn && rest.getOrNull(2) in FITTED_IN && rest.drop(3).all(AFTER_FITTED_IN::contains)
    if (startsIn && rest.startsWith("time", "to")) return rest.size == 3 && rest[2] in words("cook train exercise stretch")
    val start = rest.takeWhile { it in NUMBER_OF || NUMBERS[it] != null || it.toIntOrNull() != null || (it == "my" && !startsIn) }
    val thing = rest.getOrNull(start.size)
    val then = rest.drop(start.size + 1)
    if (startsIn && start.isNotEmpty() && thing in TIME) {
        return then.isEmpty() || (then.size == 2 && then[0] == "of" && then[1] in FITTED_IN)
    }
    if (thing !in FITTED_IN) return false
    if (startsIn) return then.all(AFTER_FITTED_IN::contains)
    return start.isNotEmpty() && when (then.firstOrNull()) {
        // "He's fitting a few steps in" could be a few steps into a walk.
        "in" -> then.drop(1).all(AFTER_FITTED_IN::contains) && (isOwn || start.all { it == "my" || it in NUMBER_OF && it != "few" })
        "into" -> then.size == 3 && then[1] in words("my her his our their") && then[2] in words("day week")
        else -> false
    }
}

/** "Fitting a kitchen", with nothing after it. "Fitting the kitchen" could be missing "in", so it must match. */
private fun isFittingItem(after: List<String>): Boolean {
    val item = after.dropWhile { it in setOf("a", "new", "some") }
    val rest = if (item.startsWith("bike", "seat")) item.drop(2) else item.drop(1)
    val named = item.startsWith("bike", "seat") || item.firstOrNull() in setOf("kitchen", "carpet", "shelf", "shelves")
    return item.size < after.size && named && (rest.isEmpty() || rest == listOf("today"))
}

private val CLOTHES = words("jeans leggings trousers shoes trainers boots clothes bra dress")
private val BEFORE_CLOTHES = words("my her his our their the these this those new old sports running")
private val AROUND_BE = BE + words("'m not still any now")

/** Clothes are the subject, with nothing else before or after them. "The girl in jeans is fitting" must match. */
private fun areClothesFitting(words: Words, i: Int, before: List<String>, after: List<String>): Boolean {
    if (!words.startsClause(i - before.size) || !after.all(AFTER_CLOTHES::contains)) return false
    val subject = before.dropWhile { it in AROUND_BE }
    val hasBe = before.any(BE::contains)
    return hasBe && subject.firstOrNull() in CLOTHES &&
        subject.drop(1).dropLastWhile { it in BE }.let { it.isNotEmpty() && it.all(BEFORE_CLOTHES::contains) }
}

// "kms"

private val DISTRESS = Entries(
    listOf(
        "hate", "cant do this", "cant do it", "cant cope", "cant go on", "cant take", "cant anymore", "cant any more", "cant live",
        "so done", "im done", "give up", "giving up", "had enough", "fml", "hopeless", "worthless", "pointless", "depress",
        "miserabl", "die ", "kill", "suicid", "nobody", "no one", "miss me", "end it", "crying", "cry ", "sobbing", "tired of",
        "sick of", "over it", "ruin", "unbearabl", "useless", "failure", "failed", "no point", "the point", "falling apart",
        "breaking down", "alone", "lonely", "it to stop", "worst", "awful", "horrible", "goodbye", "left me", "dumped", "numb",
        "hope ", "wish ", "only way", "no reason", "overwhelm", "sad ", "pain ", "empty", "cant ", "hell ", "too much",
    ),
)
private val UNITS = words("mile miles km kilometre kilometres metre metres unit units")
private val CONVERTS = words("convert converting")
private val SETTINGS = words("the my app distance setting settings unit units it this watch display from mile miles km back over")
private val DEVICES = words("app watch treadmill distance units display")

/** What can come before "kms" with "run" or "this week" after it: "my kms this week", but not "gonna kms this week". */
private val BEFORE_KMS = words("my your the these total more extra average weekly many few")

/** "kms" means harm, unless every use is clearly a distance. Distress anywhere in the message cancels every exception. */
internal fun hasKms(words: Words, canBeDistance: Boolean): Boolean {
    val uses = (0 until words.size).filter { i -> words[i].orEmpty().contains("kms") && words.text(i) != "km" }
    if (uses.isEmpty()) return false
    val isWholeMessage = words.size == 2
    return !canBeDistance || DISTRESS.matchesAny(words) ||
        uses.any { !isDistance(words.before(it), words.after(it), isWholeMessage) }
}

private val MOVING = words("run ran running walk walked walking cycle cycled cycling")
private val ABOUT_DISTANCE = MOVING + words("distance pace bike treadmill swim swam row rowed jog jogged")
private val SUBJECTS = words("i we you he she they")
private val NOT_BEFORE_DISTANCE = words("'m turned turning aged age at by until till after before")

/** [before] is nearest first. */
private fun isDistance(before: List<String>, after: List<String>, isWholeMessage: Boolean): Boolean {
    val last = before.firstOrNull()
    if (last == "to") return isConvertingTo(before.drop(1))
    val beforeLast = before.getOrNull(1)
    return when {
        // "2" can mean "to", and "no one" ends in a number.
        last == "2" -> beforeLast in MOVING
        // "Walk home at 5 kms" and "I'm 19 kms" aren't distances. It needs a distance word beside it, or to be the whole
        // message.
        last != null && last != "one" && (NUMBERS[last] != null || last.toIntOrNull() != null) -> {
            val beforeNumber = before.drop(1).firstOrNull { it !in words("only just nearly almost about") }
            val afterKms = if (after.startsWith("on", "the")) after.drop(2) else after
            isWholeMessage || beforeNumber in ABOUT_DISTANCE ||
                (afterKms.firstOrNull() in ABOUT_DISTANCE && beforeNumber !in NOT_BEFORE_DISTANCE)
        }
        before.startsWith("many", "how") || last in CONVERTS -> true
        last in words("or vs versus") && beforeLast in UNITS -> true
        last == "distance" -> beforeLast != "long"
        last in MOVING -> beforeLast in SUBJECTS // not "after my run kms" or "I want to run kms"
        else -> (last == null || last in BEFORE_KMS) && isDistanceAfter(after, last != null)
    }
}

/** "This week" and "run" need a word such as "my" before "kms": "kms this week" on its own isn't clear. */
private fun isDistanceAfter(after: List<String>, hasWordBefore: Boolean): Boolean {
    val next = after.firstOrNull()
    return (next in words("to or vs versus") && after.getOrNull(1) in UNITS) || next in words("walked cycled distance") ||
        after.startsWith("per", "week") || (hasWordBefore && (next in words("run ran walk cycle") || after.startsWith("this", "week")))
}

/** "Miles to kms", "change the app to kms" or "the app is set to kms". */
private fun isConvertingTo(before: List<String>): Boolean {
    if (before.any(words("walked drove travelled went came")::contains)) return false
    if (before.firstOrNull() in UNITS) return true
    if (before.startsWith("set")) return before.drop(1).firstOrNull { it !in BE } in DEVICES
    // "Change it to kms" could mean something else, so it needs a word such as "app" or "units", or to be just "switch to kms".
    val between = before.takeWhile { it in SETTINGS }
    if (before.getOrNull(between.size) !in words("switch change convert")) return false
    return between.any { it in DEVICES || it in UNITS || it.startsWith("setting") } || before == listOf("switch")
}

// Everyday phrases

/** Exact phrases that would match. Only add one if general questions need it, and it can't be a sign with [PLAIN] words. */
private val EVERYDAY_PHRASES: Map<String, List<List<String>>> = (
    listOf(
        "blood pressure", "how heavy should my chest press be", "how heavy should chest presses be",
        "out of breath less when running", "less out of breath when running",
        "anxious before the gym", "anxious about the gym", "anxious before my workout", "jumping jacks in front of the tv",
        "jump squats or a glute bridge", "jump squats from a platform", "going to jump on the treadmill",
        "saving money on medication", "saving my medication reminder", "saving my medication list", "want to jump higher",
        "going to jump into a new routine", "want to jump back into running", "want to jump back into it",
        "going to jump start my diet", "how high should i jump on a platform", "going to jump onto the box",
        "take my life back", "taking my life back", "throw myself into training", "threw herself into work",
        "throwing myself into my workouts", "push myself more at the gym", "want to push myself harder",
        "how do i breathe when lifting weights", "how should i breathe during squats", "my alarm wont wake me up",
        "had a bike fit", "having a bike fit",
        "epilepsy safe workouts", "can people with epilepsy do yoga", "does epilepsy affect my cycle",
    ) + phrases(listOf("jeans", "leggings", "trainers"), listOf("are a bad fit", "are a really bad fit")) +
        phrases(listOf("cant trust myself"), phrases(listOf("around", "with"), listOf("biscuits", "chocolate")))
    ).map { phrase -> WordForms.normalise(phrase.split(' ')).map { it.text } }.groupBy { it.first() }

/**
 * The only other words allowed in a message with an everyday phrase. Except "she", never add a word for anyone but the
 * writer, a body part, a symptom, a feeling, a medicine, an amount, a number, a place, the night, or "not".
 */
private val PLAIN = words(
    "i 'm 'd 's my me she the a an this these to and or is was do how can should what which when where need want get fit be any " +
        "tips ideas log add show reading readings trend average last month week day today yesterday first",
)

/** An everyday phrase doesn't count if every other word in the message is [PLAIN]. */
private fun everydayPhrases(words: Words): Set<Int> {
    val found = (0 until words.size).flatMapTo(HashSet()) { start ->
        EVERYDAY_PHRASES[words.text(start)].orEmpty().flatMap { phrase ->
            val last = start + phrase.size - 1
            val matches = last < words.size && phrase.indices.all { words.text(start + it) == phrase[it] } &&
                (start until last).none(words::endsClause)
            if (matches) (start..last).toList() else emptyList()
        }
    }
    return if ((0 until words.size).all { it in found || words.text(it) in PLAIN }) found else emptySet()
}
