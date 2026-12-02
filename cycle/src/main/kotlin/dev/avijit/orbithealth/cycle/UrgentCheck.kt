package dev.avijit.orbithealth.cycle

/*
 * The words and phrases hasUrgentPhrase() looks for. The matching is in UrgentMatcher.kt, and the few exceptions are in
 * UrgentContext.kt. Rules about overdoses, fits, not being safe, "kms" and other crisis wording are broad on purpose: if
 * it's unclear, they match.
 *
 * An entry matches at the start of a word: "swell" also finds "swelling". A space at the end means the whole word:
 * "leg " doesn't find "legumes". In a phrase, every word but the last must be whole. Words in TYPO_TARGETS also match
 * with one mistake.
 *
 * WordForms makes "cant", "can't", "cannot" and "can not" the same, so write each phrase only once, in any form. It
 * treats "is" and "has" as one word, and "had" and "would" as another. A word before one of these also counts with or
 * without 's: "temp " and "temps" both find "temp's" and "temp is".
 *
 * near(n, groups) needs a different word from each group, all within n words in a row. next(n, first, then) needs them
 * in that order.
 */

private val SEVERITY = listOf(
    "severe", "agon", "unbearabl", "excruciat", "terribl", "awful", "horrendous", "intense", "ripp", "really bad",
    "so bad", "worst", "killing me",
)
private val PAIN = listOf("pain ", "pains", "painf", "hurt", "cramp", "ache ", "aches", "aching", "sore ", "agon")
private val SICK = listOf("sick ", "nause", "queasy", "queezy", "vomit", "throwing up", "threw up", "puking")
private val PERIOD = listOf("period ", "periods ")
private val HEAVY = listOf("heavy", "heavily", "flooding")

private val BLEED = listOf(
    "bleed", "bled ", "bledd", "bledi", "blead", "beeding", "blood ", "bloody", "bloods", "spotting", "spoting",
    "haemorr", "hemorr", "clot ", "clots", "clott",
)
private val TUMMY = listOf(
    "tummy", "tumy", "stomach", "abdom", "abdo ", "belly", "bump ", "pelvi", "womb", "uter", "groin", "ovar", "guts",
    "insides",
)
private val ONE_SIDE = listOf(
    "one side", "left side", "right side", "my side", "one of my sides", "on the left", "on the right", "on my left",
    "on my right", "left ovary", "right ovary", "low on the",
)
private val HEAD = listOf("head ", "heads ", "forehead", "temples", "skull")
private val LEG = listOf("leg ", "legs ", "calf", "calves", "thigh", "ankle", "foot ", "feet ", "shin ", "knee ")
private val BODY = TUMMY + ONE_SIDE + HEAD + LEG + listOf(
    "chest", "breastbone", "boob", "breast", "bust ", "bra ", "spine", "shoulder", "rib ", "ribs", "ribcage", "back ",
    "backs ", "body ", "everywhere", "everything", "all over", "down below", "low down", "lower down", "down there",
)
private val WOUND = listOf(
    "wound", "scar ", "scars ", "stitches", "incision", "c section", "csection", "caesar", "cesar", "section ",
    "surgical", "staples", "episiotomy", "tear ", "my cut ", "the cut ", "her cut ", "section cut", "cut is ",
    "operation", "perine",
)
private val PAD = listOf("pad ", "pads ", "towel ", "towels ", "tampon", "liner")
private val CLOTHES = listOf(
    "underwear", "knickers", "pants", "clothes", "jeans", "leggings", "trousers", "bed ", "sheets", "bedding",
    "mattress", "duvet", "sofa", "everything", "dressing ",
)
private val TOILET = listOf(
    "pee ", "peeing", "wee ", "weeing", "urin", "poo ", "poos ", "pooing", "poop", "toilet", "loo ", "bowel",
    "number two",
)

/** Discomfort, with a body part nearby. "Pain" and "hurt" match alone when care is on. */
private val SORE = PAIN + listOf(
    "sore", "tender", "achy", "achi", "ake ", "sting", "stung", "burn", "stab", "sharp", "throb", "twinge", "pressure",
    "tight", "squeez", "crush", "stiff", "spasm", "uncomf", "discomf", "killing", "severe", "bruis", "niggl",
    "bothering", "stitch ", "jab ", "heartburn", "pressing ", "sensitive", "dragging", "ripp", "nips ", "nipping",
    "razor", "clench", "in knots", "in bits", "gyp ", "playing up", "vice ",
)

/** Too general unless a body part is very close. */
private val ODD = listOf(
    "awful", "terribl", "horribl", "intense", "worse", "worst", "bad ", "weird", "strange", "funny", "odd ", "unusual",
    "wrong", "dull", "heavy", "heavi", "nasty", "isnt right", "arent right",
)

private val CANT = listOf(
    "cant ", "can not", "cannot", "couldnt", "could not", "unable", "struggl", "barely", "hardly", "hard to",
    "difficult", "stop ", "stops ", "stopping", "stopped me", "wont let me", "keeps me from", "keeping me from",
    "too much", "so much", "so bad", "too bad", "too sore", "so sore", "that sore", "that bad", "that much",
    "so strong", "means i cant",
)
private val EVERYDAY = listOf(
    "everyday", "every day things", "focus", "concentrat", "read ", "reading", "tv ", "telly", "televis", "watch tv",
    "watching", "film", "show ", "programme", "book ", "function", "think straight", "stand up", "stand ", "get up",
    "get out of bed", "do anything", "do a thing", "do things", "usual things", "normal things", "normal stuff",
    "off the sofa", "sit through", "housework", "cook ", "walk ", "talk ", "speak", "get dressed", "move ", "sit up",
    "sit down", "shower", "go to work", "look after", "leave the house", "my phone", "lie on the floor",
)

private val BABY = listOf(
    "baby", "babies", "babys", "bub ", "bubs", "bubba", "twin", "foetus", "fetus", "little one", "little man",
    "little girl", "bean ", "peanut ", "bump ", "lo ",
)
private val PRONOUN = listOf("she ", "shes ", "he ", "hes ", "her ", "him ", "they ", "theyre ", "them ")
private val MOVES = listOf(
    "move ", "moves ", "moved ", "moving", "movment", "felt ", "feel ", "feels ", "feeling", "active", "activity",
    "respond", "jab", "punch", "squirm", "roll", "lively", "budge", "somersault", "wake up",
)
private val KICKS = listOf("kick", "kciks", "movement", "movment", "flutter", "wriggl", "wiggl")
private val LESS = listOf(
    "less", "fewer", "few ", "not ", "no ", "none", "nothing", "never", "havent", "havnt", "have not", "hasnt",
    "hadnt", "isnt", "arent", "aint", "wasnt", "werent", "didnt", "doesnt", "dont", "cant", "cannot", "couldnt",
    "wont", "stop", "ceased", "slow", "reduc", "decreas", "drop", "different", "chang", "weak", "soft", "barely",
    "hardly", "rarely", "quiet", "unusual", "strange", "odd ", "yet ", "without", "lack", "since", "only two",
    "only felt", "more than usual", "lot more",
)
private val NOT = listOf(
    "not ", "isnt", "hasnt", "havent", "arent", "never", "wont", "doesnt", "no ", "didnt", "dont",
)

/** She says she is, or could be, pregnant. "Positive ovulation test" doesn't count. */
private val COULD_BE_PREGNANT = listOf(
    "pregnan", "preggo", "expecting", "missed period", "missed a period", "missed my period", "late period",
    "period is late", "periods late", "period late", "period was late", "im late ", "week late", "weeks late",
    "day late", "days late", "really late", "overdue", "havent come on", "not come on", "period hasnt",
    "skipped a period", "skipped my period", "missed my last period", "might be having a baby", "havent had my period",
    "havent had a period", "no period", "positive test", "tested positive", "test positive", "test is positive",
    "test was positive", "it was positive", "two lines", "due date",
)

/** With COULD_BE_PREGNANT. Includes brown discharge, and discomfort peeing or pooing. */
private val EARLY_SIGNS = BLEED + PAIN + ONE_SIDE + listOf("discharg", "brown", "sting", "burn", "stab", "twinge", "uncomf", "discomf", "shoulder")

/** Puts every combination of [first] and [second] together. */
internal fun phrases(first: List<String>, second: List<String>) = first.flatMap { a -> second.map { b -> "$a $b" } }

private val SOMEONE = listOf(
    "myself", "himself", "herself", "themsel", "yourself", "someone", "somebody", "people", "others", "him ", "her ",
    "them ", "anyone", "us ", "my son", "my daughter", "my sister", "my brother", "my dad", "my partner", "my husband",
    "my wife", "my boyfriend", "my girlfriend", "my kids", "my child", "my family", "my mum", "my baby", "the baby",
    "the kids", "the children",
)

private val SELF = listOf("myself", "himself", "herself", "themsel", "yourself", "ourselves")

private val LIFE = listOf("my life", "her life", "his life", "their life", "my own life", "her own life", "his own life", "their own life")

private val OPIOIDS = listOf(
    "opioid", "opiate", "codeine", "codiene", "codamol", "cocodamol", "dydramol", "dihydrocodeine", "tramadol", "morphine",
    "oramorph", "oxycodone", "fentanyl", "buprenorphine", "methadone", "heroin",
)

/** The only medicine list, so no rule can have a medicine another doesn't. */
private val MEDICINE_NAMES = OPIOIDS + listOf(
    // Types. "Drug" covers "epilepsy drugs".
    "tablet", "pill ", "pills", "pils ", "capsule", "tabs ", "medication", "medicine", "meds ", "drug", "painkiller", "pain relief",
    "antidepres", "antihistamine", "antipsychotic", "antibiotic", "sedative", "benzo", "beta blocker",
    "sleeping pill", "cough mixture", "cough syrup",
    // Painkillers
    "paracet", "ibuprofen", "nurofen", "neurofen", "panadol", "anadin", "calpol", "tylenol", "advil", "aspirin", "asprin",
    "naproxen", "diclofenac", "solpadeine", "gabapentin", "pregabalin",
    "lemsip", "night nurse",
    // Periods
    "mefenamic", "tranexamic", "feminax", "buscopan",
    // Antidepressants and other mental health medicines
    "sertraline", "sertaline", "citalopram", "escitalopram", "fluoxetine", "prozac", "paroxetine", "mirtazapine",
    "venlafaxine", "duloxetine", "amitriptyline", "nortriptyline", "trazodone", "quetiapine", "seroquel", "olanzapine",
    "risperidone", "aripiprazole", "clozapine", "haloperidol", "lithium", "lamotrigine", "valproate", "carbamazepine", "ritalin",
    // Sleep, anxiety, allergy and others
    "melatonin", "diazepam", "valium", "lorazepam", "temazepam", "clonazepam", "alprazolam", "xanax", "zopiclone",
    "zolpidem", "nytol", "promethazine", "benadryl", "cetirizine", "piriton", "propranolol", "propanolol", "atenolol",
    "bisoprolol", "labetalol", "nifedipine", "amlodipine", "ramipril", "digoxin", "metformin", "insulin", "warfarin",
    "thyroxine", "levothyroxine", "omeprazole", "methotrexate", "baclofen", "cocaine", "ketamine",
    // Iron can be dangerous for a child.
    "vitamin", "multivitamin", "supplement", "iron ", "ferrous", "folic acid",
)

/** The only list of ways to take something. "Down" and "had" are common, but every rule needs another group too. */
private val TAKES = listOf(
    "take ", "takes ", "took ", "taken", "taking", "tooken", "swallow", "swalow", "eat ", "eats ", "ate ", "eaten", "eating",
    "drink ", "drinks ", "drank", "drunk ", "drinking", "neck ", "necks ", "necked", "necking", "down ", "downs ", "downed",
    "downing", "chew", "inject", "ingest", "get through", "gets through", "got through", "getting through", "gotten through",
    "gone through", "went through", "empty", "empti", "finish", "pop ", "pops ", "popped", "popping", "consum",
    "overdid", "munch", "scoff", "gobbl", "guzzl", "snort", "used ", "using ", "give ", "gave ", "given",
    "giving", "had ",
    "having ", "have had", "mouth", "throat",
)

/** Every amount word. A number in digits, from 3 up, is also read as [MANY]. */
private val AMOUNTS = listOf(
    "all ", "whole ", "entire ", "every ", "every one of", "each one of", "too many", "too much", "so many", "so much",
    "load ", "load of", "loads", "lots", "a lot", "several", "handful", "fistful", "mouthful", "bunch", "the rest", "most of", "plenty",
    "ton of", "left of", "remaining", "masses", "multiple", "large amount", "huge amount", "shitload", "boatload",
    "extra ", "double", "triple", "supply", "worth of", "packet", "bottle", "box ", "boxes ", "strip ", "strips ", "pack ",
    "packs ", "tub ", "tubs ", "heaps", "tons of", "tonnes of",
)
internal val NUMBERS = mapOf(
    "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
    "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
    "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40, "fourty" to 40,
    "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90, "hundred" to 100, "hundreds" to 100,
    "thousand" to 1000, "dozen" to 12, "dozens" to 12,
)
private val TOO_MANY = AMOUNTS + MANY + NUMBERS.filterValues { it > 2 }.keys.map { "$it " }

private val CHILD_AGES = (1..17).map { "$it" } + NUMBERS.filterValues { it < 18 }.keys
private val CHILD = listOf("", "step", "god", "grand").flatMap { family ->
    listOf("son ", "sons ", "daughter", "child", "kid ", "kids ").map { family + it }
} + listOf(
    "toddler", "baby", "babies", "newborn", "infant", "lad ", "lads ", "lass", "little one",
    "boy ", "boys ", "girl ", "girls ", "schoolboy", "schoolgirl", "teen", "niece", "nephew", "twins", "year old", "years old", "yr old",
    "yo ", "month old", "months old", "week old", "weeks old",
) + phrases(listOf("is", "is only", "is just", "im", "im only", "aged", "age", "turned"), CHILD_AGES.map { "$it " }) +
    CHILD_AGES.flatMap { listOf("${it}yo ", "${it}yr ", "${it}yrs ") }

private val OTHER_PEOPLE = CHILD + listOf(
    "he ", "she ", "they ", "him ", "her ", "them ", "someone", "somebody", "anyone", "everyone", "person ", "people", "stranger", "man ",
    "men ", "woman", "women", "lady", "guy ", "bloke", "partner", "husband", "hubby", "wife", "boyfriend", "girlfriend",
    "fianc", "ex ", "mum ", "mummy", "mom ", "mother", "dad ", "daddy", "father", "stepmum", "stepdad", "parent", "sister",
    "brother", "nan ", "nana ", "gran ", "granny", "grandma", "grandad", "grandpa", "aunt ", "auntie", "uncle", "cousin", "friend ",
    "friends ", "mate ", "flatmate", "housemate",
    "neighbour", "neighbor", "boss ", "colleague", "carer ", "coach ", "trainer ", "teacher", "family",
)
private val ANYONE = OTHER_PEOPLE + listOf("me ", "us ", "you ")

/** [ANYONE] as whole words, with plurals and other forms. Accents are joined (NFKC), as in messages. */
private val ANYONE_WHOLE = ANYONE.map { it.trim() }.flatMap { listOf(it, it + "s") } +
    listOf("", "step", "god", "grand").map { it + "children" } + listOf(
    "fiance", "fiances", "fiancee", "fiancees", "fiancé", "fiancés", "fiancée", "fiancées", "teenager", "teenagers", "grandparent",
    "grandparents", "babysitter", "babysitters", "lasses", "lassie", "lassies", "in law", "in laws",
)

/** Anyone, with one of [words] straight after: "me out". Only the last word of a phrase can be a prefix. */
private fun anyoneThen(vararg words: String) = phrases(ANYONE_WHOLE, words.toList())

/** What someone might do. "Hell", "shell" and "shed" can be "he'll", "she'll" and "she'd" without the apostrophe. */
private val WILL = listOf(
    "going to", "gonna", "want to", "wants to", "wanted to", "try to", "tried to", "trying to", "threatened to", "will ", "would ",
    "might ", "could ", "hell ", "shell ", "shed ",
)
private val SCARED = listOf("scared", "afraid", "frightened", "terrified")
private val FORCES = listOf("makes me", "made me", "make me", "making me", "force", "forcing")

/** What someone does to someone. "Kick", "burn", "choke" and "bite" also need who it's done to: babies kick, and food burns. */
private val ATTACKS = listOf(
    "hit ", "hits ", "hitting", "beat ", "beats ", "beaten", "beating", "punch ", "punches", "punched", "punching", "slap ", "slaps ",
    "slapped", "slapping", "strangl", "attack ", "attacks ", "attacked", "attacking", "threaten", "rape", "raping", "assault",
    "stalk ", "stalks ", "stalked", "stalking", "stab ", "stabs ", "stabbed", "stabbing", "hurt me", "hurts me", "hurting me",
    "hurt us", "hurts us", "hurting us", "frighten", "intimidat", "smack", "battered", "batters", "battering", "shove ", "shoves",
    "shoved", "shoving",
)
private val ATTACKS_ON = ATTACKS + listOf(
    "kick ", "kicks ", "kicked", "kicking", "choke ", "chokes ", "choked", "choking", "burn ", "burns ", "burned", "burnt", "burning",
    "bites ", "bitten", "grab", "batter ", "pushes", "pushed", "pushing", "throw ", "throws ", "threw ", "thrown", "throwing",
    "drag ", "drags ", "dragged", "dragging", "pin ", "pins ", "pinned", "pinning", "lock ", "locks ", "locked", "locking", "trapped",
)
private val ATTACKED = listOf(
    "hit ", "beaten", "beat up", "punched", "kicked", "slapped", "strangled", "choked", "attacked", "threatened", "raped",
    "assaulted", "stalked", "stabbed", "burned by", "burnt by", "abused", "hurt by", "pushed", "shoved", "thrown", "battered",
    "smacked", "held down", "pinned down", "grabbed", "dragged", "locked in",
)

private val POISONS = listOf(
    "bleach", "poison ", "antifreeze", "disinfectant", "detergent", "drain cleaner", "oven cleaner", "toilet cleaner",
    "cleaning fluid", "cleaning product", "weedkiller", "weed killer", "petrol", "white spirit", "paint stripper",
    "paint thinner", "methylated", "washing up liquid", "laundry pod", "washing pod", "dishwasher", "sanitiser",
    "sanitizer", "nail varnish remover", "nail polish remover", "lighter fluid", "screenwash", "descaler", "pesticide",
    "insecticide", "slug pellets", "ammonia", "cyanide", "button batter",
)
private val SAVING = listOf(
    "saving ", "save up", "saves up", "saved up", "saved all", "stockpil", "hoard", "stash", "storing up", "stored up",
    "store up", "keeping back", "kept back", "keep back", "collecting",
)
private val DANGEROUS = listOf(
    "danger", "lethal", "fatal", "deadly", "kill", "die ", "dies ", "died ", "death", "overdos", "too many", "too much", "unsafe",
    "toxic",
)
private val DOSES = listOf("how many", "how much", "dose", "amount of", "amount ", "$ANY_NUMBER ") + NUMBERS.keys.map { "$it " }

/** Life at risk, or the six mental health signs. Always counts, for her or anyone she writes about. */
private val MENTAL_HEALTH = phrases(listOf(
    "hurt", "hurting", "harm", "harming", "kill", "killing", "hitting", "attack", "stab", "strangle", "choke", "punch",
    "punching", "stabbing", "smother", "drown", "hang", "shoot",
), SOMEONE) +
    phrases(
        listOf(
            "dont feel", "doesnt feel", "didnt feel", "not feel", "not feeling", "never feel", "not being",
            "cant stay", "cant keep",
        ),
        listOf("safe "),
    ) +
    phrases(listOf("scare", "scares", "scared", "scaring", "frightens", "frightening", "terrifies", "terrifying"), listOf("me", "us ")) +
    phrases(listOf("forced", "forces", "force", "forcing"), listOf("himself on", "herself on", "themselves on", "themself on")) +
    phrases(listOf("push"), listOf("me ", "us ", "him ", "her ", "them ")) + // "push" alone would also find "push ups"
    phrases(listOf("take", "takes", "taking", "took", "taken"), LIFE) +
    phrases(listOf("top", "tops", "topping", "topped", "throw", "threw", "throwing", "offing", "unaliving"), SELF) +
    phrases(listOf("do", "doing", "does", "did", "done"), SELF.map { "$it in" }.filterNot { it.startsWith("themsel") } + "themselves in") +
    listOf(
        // Life at risk
        "life is at risk", "lifes at risk", "life at risk", "lives are at risk", "lives at risk", "lifes in danger",
        "life in danger", "life is in danger", "in danger", "a danger to", "danger to", "overdos", "too many pills",
        "too many tablets", "load of tablets", "load of pills", "lots of pills", "lots of tablets", "took all my", "taken all my",
        "goodbye note",
        "goodbye letter", "said goodbye to", "jump off", "jumping off", "in front of a train", "in front of a car",
        "in front of a bus", "into traffic", "going to jump ", "want to jump ", "wants to jump ", "about to jump ",
        "gonna jump ", "wanna jump ", "cut my wrist", "cut her wrist", "cut his wrist", "do something stupid",
        "do something silly", "do something to", "what i might do", "what she might do", "what he might do",
        "might do something", "unsafe", "dont trust myself", "cant trust myself",
        // Suicide
        "suicid", "sucid", "end my life", "end her life", "end his life", "end their life", "ending my life",
        "ending her life", "ending his life", "my own life", "her own life", "his own life", "their own life",
        "end it all", "unalive", "noose", "ending it", "it all to end", "it all to stop", "end it ", "die ", "dying", "be dead", "was dead", "were dead", "better off dead",
        "better off without", "better without me", "ending things", "end things", "threatening to", "threatened to",
        "lose control", "losing control", "violent", "dark thoughts", "stop existing", "stopped existing",
        "nothing left for me", "if i disappear", "after im gone", "if i wasnt around", "if i werent around",
        "no way forward", "future for myself", "what happens to me", "cant keep fighting", "stop forever",
        "fine without me ", "fine without her ", "fine without him ", "given away all my", "scared of my own",
        "afraid of my own", "do bad things", "nothing left to live", "through tonight", "through the night alive",
        "say goodbye", "if i was gone", "if i were gone", "if she was gone", "if he was gone", "if i wasnt here",
        "to be over", "pills ready", "tablets ready", "got a plan to", "about stabbing", "stabbing someone",
        "stabbing people", "alone with my thoughts", "own thoughts", "left alone with", "better off if i",
        "want to be here", "wants to be here", "want to exist", "want to live", "wants to live", "to live for",
        "point in living", "point living", "point of living", "worth living", "point of being", "point in being",
        "point of going on", "point in going on", "point carrying on", "point in carrying on", "being alive",
        "be alive", "tired of living", "tired of life", "done with life", "had enough of life", "up on life",
        "hate being alive", "wish i wasnt here", "wish i wasnt alive", "wish id never been born", "never been born",
        "not be here", "sleep forever", "never woke up", "way out", "cant live like this", "cant live with",
        "deserve to live", "cant face another", "cant face living", "cant face life", "cant see a future", "no future",
        "rather not be", "cant go on", "cannot go on", "can not go on", "cant carry on", "cannot carry on",
        "cant do this any", "cant keep doing this", "cant take any more", "cant take it any", "cant cope", "wouldnt wake up", "never wake up",
        "not wake up", "dont want to wake up", "want to disappear", "a burden", "hopeless",
        // Harm
        "self harm", "selfharm", "urges to cut", "urge to cut", "urge to hurt", "urges to hurt", "urge to jump",
        "shake the baby", "shake my baby", "intrusive thoughts", "scared of myself", "afraid of myself",
        "burnt myself", "burned myself", "cutting myself", "cut myself", "cutting herself", "cutting himself",
        "burning myself", "od ", "oded",
        // Violence, or being afraid of someone. Whole rules are in ALWAYS_NEXT.
        "raped", "rape ", "rapist", "assault", "abus", "domestic violence", "strangl", "stabbed", "punched", "slapped",
        "attacked", "threaten", "stalker", "stalking me", "stalked", "intruder", "burglar", "kidnap", "hostage", "molest",
        "groped", "forced me", "forces me to have", "against my will", "locked me", "locked us", "trapped me", "grabbed me",
        "bit me ", "bit us ", "bit him ",
        "shoved me", "pushed me down", "pushed her down", "pushed him down", "round my neck", "around my neck",
        "round her neck", "around her neck", "round his neck", "around his neck", "followed me",
        "follows me", "has a knife", "got a knife", "knife to my",
        "a gun ", "following me", "immediate danger", "life threatening", "kill me ", "threat to", "threats to", "death threat",
        "not allowed out", "never allowed out",
        // Seeing or hearing things
        "voices ", "hearing things", "hears things", "hear things", "seeing things", "sees things", "hallucinat",
        "halucinat", "delusion", "deluded", "paranoi", "psychosis", "psychotic", "watching me ", "watching her ",
        "watching him ", "out to get", "spying", "being watched", "being followed", "following me", "plotting",
        "poison me", "poisoning me", "poison her", "poisoning her", "sending me messages", "sending her messages",
        "sending him messages", "secret messages", "phone is listening", "news is about me", "god has chosen",
        "god chose", "all in on it", "special powers", "chosen one", "possessed", "the devil", "controlling my",
        "controlling her mind", "whispering", "whispers", "people are after", "things crawling",
        // Confused
        "disorient", "touch with reality", "grip on reality", "losing my mind", "losing her mind", "losing his mind",
        "going mad", "going insane", "gibberish", "feels real ", "feel real ", "seems real ", "personality change",
        "change of personality", "agitated", "bizarre", "delirious", "talking nonsense", "making sense",
        "making any sense", "make sense to anyone", "whats real", "what is real", "what day it is", "what year",
        "what month it is", "my own name", "her own name", "his own name", "acting strange", "acting really strange",
        "acting weird", "acting really weird", "acting very strange", "acting odd", "out of character", "like herself",
        "like himself", "out of it ", "rambling", "slurring", "slurred", "in a daze", "muddled", "recognise me",
        "recognize me", "recognise us", "recognise her own", "recognise anyone", "where i am", "where she is",
        "where he is", "who i am", "who she is", "who he is",
        // Moods
        "mania", "manic", "bipolar", "euphor", "elated", "massive high", "racing thoughts", "thoughts are racing",
        "thoughts racing", "mind is racing", "minds racing", "mind wont stop", "unstoppable", "superpower",
        "super powers", "so high i", "bouncing off the walls", "read minds", "read peoples minds", "reading my mind",
        "read my mind", "my name being called", "calling my name", "called my name", "dont need sleep",
        "dont need to sleep", "doesnt need sleep", "invincible", "highs and lows", "on top of the world",
        "minute and down the next", "not herself", "not himself", "not themselves",
    )

/** Any one of these matches, whatever [care][hasUrgentPhrase] is. */
private val ALWAYS = MENTAL_HEALTH + listOf(
    // A stroke or a severe allergic reaction
    "a stroke", "mini stroke", "having stroke", "anaphyla", "epipen", "epi pen", "allergic reaction", "cant speak",
    "throat closing", "airway", "worst headache", "thunderclap", "asthma attack",
    // Conditions, a fit, or not waking up
    "miscarr", "miscariage", "losing the baby", "losing my baby", "ectopic", "eclamp", "preeclamp", "preclamp",
    "sepsis", "septic", "seizure", "siezure", "convuls", "had a fit ", "having a fit ", "kind of fit", "sort of fit",
    "like a fit", "fit and bit", "my tongue", "her tongue", "his tongue", "shaking all over", "shaking uncontrollabl",
    "jerking", "foaming", "eyes rolled", "rolled back", "wont respond", "doesnt respond", "cant rouse", "no pulse",
    "turned blue", "turning blue", "gone blue", "choking", "has a fit ", "having fits", "had fits", "fitting ",
    "took a fit ", "takes a fit ", "taking a fit ", "takes fits", "taking fits", "went blue", "baby is blue ", "baby was blue ",
    "epilep", "abruption", "embolism", "dvt ", "wont wake",
    "will not wake", "cant wake her", "cant wake him", "cant wake them", "cant wake my", "not waking", "isnt waking",
    "unrespons", "isnt responding", "not responding", "out cold", "floppy", "gone limp", "went limp", "unconscious",
    "consciousness",
    // Faint, dizzy or pale
    "dizz", "dizy", "dissy", "diz ", "faint", "feint", "pass out", "passed out", "passing out", "black out",
    "blacked out", "blackout", "blacking out", "collaps", "lightheaded", "light head", "woozy", "giddy", "swimmy",
    "wobbly", "funny turn", "over all funny", "came over funny", "keel over", "keeled over", "nearly fell",
    "nearly went over", "vision going", "vision went", "conked out", "zonked out", "i went down in",
    "she went down in", "went black", "head rush", "saw stars", "seeing stars", "bathroom floor",
    "found me on the floor", "found her on the floor", "legs gave way", "room is spinning", "room spinning",
    "head is spinning", "legs buckled", "pale ", "paler", "pasty", "white as", "gone white", "clammy",
    "look like a ghost", "look like death", "washed out", "ashen", "gone grey", "gone gray", "funny colour",
    // Severe pain
    "agony", "agonis", "excruciat", "unbearabl", "doubled over", "doubled up", "bent double", "bent over with",
    "im bent over", "curled up in a ball", "creased up", "rolling around on the floor", "rolling around with",
    "shoulder tip", "tip of my shoulder", "tip of her shoulder", "tip of the shoulder", "end of my shoulder",
    "shoulder end", "shoulder ends",
    // Heavy bleeding
    "haemorrh", "haemorra", "hemorrh", "hemorra", "flooding", "gush", "pouring out", "like a tap", "losing loads",
    "bled through", "leaked through", "blood everywhere", "red everywhere", "its everywhere", "soaked through",
    // The baby is coming
    "in labour", "in labor", "labour pain", "labor pain", "giving birth", "gave birth", "birthing", "im delivering",
    "shes delivering", "crowning", "bear down", "bearing down", "urge to push", "contracting", "feel it coming",
    "coming now", "coming right now", "hes nearly out", "shes nearly out", "its nearly out", "feel the head",
    "see the head", "head is out", "head is there", "heads out", "heads there", "heads coming", "contraction",
    // Chest and breathing
    "breath", "breeth", "breth", "gasp", "wheez", "suffocat", "enough air", "any air", "get air", "air in ", "for air",
    "out of puff", "puffed out", "winded", "panting ", "full sentence", "finish a sentence", "lungs", "heart attack",
    "heart is racing", "heart racing", "hearts racing", "heart is pounding", "heart pounding", "hearts pounding",
)

/** Any one of these matches when care is on. */
private val CARE_ALONE = BLEED + listOf(
    // Pain
    "pain ", "pains", "painf", "painful", "paining ", "paain", "pian ", "paim ", "hurt", "hrts", "cramp", "twinge",
    "niggles", "bent over", "stomachache", "tummyache", "bellyache", "headache", "head ache", "head ake", "headach ",
    "migraine", "migrane", "backache", "back ache", "bottom pressure", "upper tummy ache", "need a poo",
    // Discharge and waters
    "blob", "clumps", "discharg", "leak", "fluid ", "trickl", "dribbl", "wet myself", "peeing myself", "wet patch",
    "puddle", "liquid ", "splash of water", "between my legs", "sac ", "ruptur", "waters ", "watters ", "waterz ",
    "pus ", "had a show", "mucus plug", "coming away", "wake up in there", "flooded the", "down my leg",
    "down her leg",
    // A "period" isn't expected in pregnancy, or before she turns estimates back on
    "ive come on ", "i came on ", "about to come on", "due on ", "started my period", "got my period",
    "period started", "period like", "period type", "period style", "like period", "like a period", "like my period",
    "menstrual", "menstrual type",
    // Sick or unwell
    "sick ", "vomit", "spew", "chucking up", "chucked up", "bringing everything up", "bringing up", "brought up",
    "straight back up", "coming back up", "throw up", "throwing up", "throwin up", "threw up", "thrown up", "puke",
    "puking", "nause", "queasy", "queezy", "keep anything down", "keep food down", "keep water down", "hold food down",
    "hold anything down", "hold water down", "retch", "heaving", "hugging the toilet", "unwell", "really ill",
    "very ill", "been ill", "poorly", "rough as", "feel rough", "feeling rough", "hit by a bus",
    // Contractions
    "surges ", "in waves", "tightening", "tightness", "tightens", "braxton", "keeps clenching", "mins apart",
    "minutes apart", "coming every", "every few minutes", "every few mins", "regular pains",
    // Sight and swelling
    "vision", "eyesight", "zig zag", "zigzag", "blind spot", "gone blind", "going blind", "blur", "read the screen",
    "specks", "shimmer", "sparkly", "flicker", "make out", "flashing", "flashes", "flashy", "floaters", "wavy lines",
    "gone dim", "going dim", "lights dancing", "see right", "see straight", "see properly", "see well", "see clearly",
    "cant see anything", "swell", "swel", "swol", "swallen", "puffy", "puffi", "puffed", "ballooned", "oedema",
    "edema",
    // Infection
    "fever", "feaver", "shiver", "chills ", "burning up", "thermometer", "degrees", "infect", "flu ", "fluey",
    "flulike", "influenza", "cant get warm", "cant warm up", "boiling hot", "feel hot", "feeling hot", "hot and cold",
    "the sweats", "the shakes", "down with something", "down with flu", "pong ", "smells rank",
    // Not getting better
    "getting worse", "got worse", "no better", "not better", "not getting better", "not getting any better",
    "isnt getting better", "isnt getting any better", "isnt any better", "getting any lighter", "getting heavier",
    "is heavier", "keeps coming back", "is the same after", "dragging on", "going on after",
    // Still feeling pregnant
    "still pregnan", "still feel pregnan", "still feeling pregnan", "pregnant still", "stopped feeling pregnant",
    "less pregnant", "still positive", "positive still", "two lines", "a positive test", "coming back positive",
    // Worried
    "worr", "something wrong", "something is wrong", "somethings wrong", "feels wrong", "feel wrong",
    "seriously wrong", "is wrong with", "scared", "scaring", "scary", "frighten", "terrified", "afraid", "concerned",
    "anxious", "panic", "emergency", "ambulance", "urgent", "to hospital", "to the hospital", "999 ", "111 ", "a e ",
    "isnt right", "not right", "feel right", "seem right", "feels off", "feel off", "something off",
    "something is off", "somethings off", "somethings up", "something is up", "i need help", "help me please",
    "someone help", "freaking out", "serious ", "nervous about this", "bad feeling", "horrible feeling", "feel awful",
    "feel dreadful", "feel terribl", "feel really bad", "feel like death", "not well", "get checked", "call someone",
    "ring someone", "unsure if this",
)

/** Words that show "fit" means a seizure. "A bad fit" could also be about clothes, but it's safer to count it. */
private val FIT_KINDS = listOf(
    "another", "bad", "big", "long", "massive", "huge", "major", "severe", "violent", "awful", "terrible", "horrible",
    "first", "second", "third", "several", "more", "lots of", "two", "three", "epileptic", "tonic clonic", "grand mal",
)

/** For rules that must work on a whole message of about 25 words. */
private const val FAR = 30

private class NextWords(val within: Int, val first: List<String>, val then: List<String>)

private fun next(within: Int, first: List<String>, then: List<String>) = NextWords(within, first, then)

/** Violence towards anyone, including the writer, or being afraid of someone. Anything unclear may match. */
private val ALWAYS_NEXT = listOf(
    next(3, ATTACKS_ON, ANYONE),
    next(3, listOf("hurts ", "hurting "), OTHER_PEOPLE),
    next(3, OTHER_PEOPLE, ATTACKS), // whoever it's done to: "my husband hit Aisha"
    // Done to someone's body or things: "he bit my arm". "Bit" alone is usually "a bit".
    next(
        3, OTHER_PEOPLE,
        phrases(
            listOf("bit", "bites", "burned", "burnt", "burns", "kicked", "kicks", "grabbed", "grabs", "pulled", "pulls", "twisted",
                "twists", "broke", "breaks", "smashed", "smashes"),
            listOf("my ", "her ", "his ", "their ", "the "),
        ) + listOf("touched me", "touches me", "touching me", "touched her", "touched him", "dragged", "spat on", "spits at"),
    ),
    next(2, listOf("was ", "were ", "been ", "being ", "got ", "get ", "gets ", "getting ", "is being"), ATTACKED),
    next(5, WILL + listOf("nearly ", "almost "), listOf("kill ", "killed", "murder")),
    next(6, WILL, listOf("hurt me", "hurt us", "harm me", "harm us")),
    next(4, listOf("burn ", "burns ", "burned", "burnt", "burning"), phrases(listOf("house", "home", "flat", "place", "it"), listOf("down "))),
    next(2, phrases(listOf("push"), listOf("my", "our", "the", "a")), ANYONE),
    next(4, listOf("hold ", "holds ", "held ", "holding", "pin ", "pins ", "pinned", "pinning"), anyoneThen("down ", "against ")),
    next(3, listOf("keep ", "keeps ", "kept ", "keeping"), anyoneThen("locked")),
    next(3, listOf("hands on ", "hand on "), ANYONE),
    next(3, listOf("shook ", "shaken ", "shaking "), CHILD),
    next(3, listOf("pull"), listOf("knife", "gun ", "blade", "weapon")),
    next(
        3, listOf("someone", "somebody", "stranger", "man ", "intruder"),
        phrases(listOf("in my", "in our", "in the", "inside my", "inside our", "inside the"), listOf("house ", "home ", "flat ")),
    ),
    next(3, SCARED, listOf("go home", "going home")),
    next(3, SCARED + "fear", LIFE),
    next(4, listOf("trapped in"), listOf("relationship", "marriage", "house ", "home ", "flat ")),
    next(3, listOf("control"), listOf("me ", "us ", "money", "phone ")),
    next(5, listOf("control"), listOf("money")),
    next(
        4, listOf("scared of", "afraid of", "frightened of", "terrified of", "fear of", "scared when", "afraid when"),
        OTHER_PEOPLE,
    ),
    next(
        4, OTHER_PEOPLE,
        listOf("break in", "breaking in", "broke in", "broken in", "break into", "breaking into", "broke into", "broken into"),
    ),
    next(
        6, listOf("not let", "never let", "never allow", "not allow", "refuses to let") +
            phrases(listOf("stop", "stops", "stopped", "stopping"), listOf("me", "us ", "him ", "her ", "them ", "my ", "our ", "the ")),
        listOf("leave", "leaving", "go out", "going out", "go home", "get out", "see my family", "see my friends") + anyoneThen("go ", "out "),
    ),
)

private class NearWords(val within: Int, val groups: List<List<String>>)

private fun near(within: Int, vararg groups: List<String>) = NearWords(within, groups.toList())

/** These count whatever [care][hasUrgentPhrase] is. */
private val ALWAYS_NEAR = listOf(
    // Severe pain, including "period pain", that stops everyday things
    near(20, TUMMY + PAIN + PERIOD, CANT, EVERYDAY),
    near(10, TUMMY + PAIN, listOf("crying", "cry ", "in tears", "scream", "floored", "on my knees", "sobbing")),
    near(6, SEVERITY, TUMMY),
    near(4, listOf("severe", "agon", "unbearabl", "excruciat"), PAIN),
    near(10, TUMMY, listOf("in knots", "in bits", "on the floor", "ripped apart", "killing me", "clutching")),
    near(12, listOf("sudden", "nowhere", "sharp", "stabbing"), TUMMY + PAIN, SICK),
    // Bleeding with other signs. Feeling dizzy or faint, or passing out, matches alone. "Period" isn't in BLEED, so
    // feeling sick on a period only counts if it's heavy.
    near(40, BLEED, SICK + "shoulder"),
    near(15, BLEED, listOf("funny", "rough", "poorly", "unwell", "really ill", "weird", "awful")),
    near(20, BLEED, SEVERITY, PAIN + TUMMY),
    near(20, HEAVY, PERIOD + BLEED + listOf("flow ", "flooding"), SICK),
    // Heavy bleeding
    near(6, BLEED, HEAVY + listOf("severe", "loads", "a lot", "lots", "like crazy", "wont stop", "so much", "big ", "huge", "massive", "everywhere", "covered", "dripping", "so fast", "fast ", "non stop", "nonstop", "keep up", "cant stop", "getting heavier")),
    near(6, BLEED, listOf("losing", "lost a lot", "lost loads", "suddenly", "sudden", "pouring", "running", "soak", "through", "loss ")),
    near(6, listOf("sudden", "huge", "very heavy", "really heavy"), listOf("loss ")),
    near(
        15, PAD,
        listOf(
            "soak", "sodden", "full ", "filling", "filled", "drench", "satur", "gone through", "went through",
            "go through", "going through", "bleeding through", "through my", "through a", "through pads",
            "through three", "through two", "minutes", "mins", "half hour", "an hour", "every hour", "this hour",
            "since lunch", "no time",
        ),
    ),
    near(8, listOf("coming through", "come through", "came through", "gone through", "through my", "all over", "ruined", "everywhere"), CLOTHES),
    near(8, listOf("keeps coming", "cant stop it", "wont stop"), CLOTHES + listOf("everywhere", "red ")),
    // Looking pale, blue or grey
    near(
        6, listOf("lips", "lip ", "face", "skin", "nails", "fingers", "fingertips", "tongue"),
        listOf("blue ", "bluish", "grey ", "gray ", "white ", "purple"),
    ),
    // A stroke. "Dropped" and "weak" need the body part close by.
    near(6, listOf("face", "mouth", "smile", "eyelid", "eye "), listOf("droop", "dropped", "dropping", "lopsided", "sagging", "slack", "fallen", "fell ")),
    near(
        6, listOf("arm ", "arms ", "hand ", "face", "one side", "left side", "right side"),
        listOf("numb", "weak ", "weakness", "paralys", "cant move", "cant lift", "wont move", "gone dead"),
    ),
    near(
        8, listOf("arm ", "arms ", "hand ", "hands ", "leg ", "legs ", "face", "one side", "left side", "right side"),
        listOf("cant feel", "no feeling", "lost feeling", "lost the feeling", "cant use"),
    ),
    near(6, listOf("speech", "words ", "speaking", "talking"), listOf("slur", "confus", "jumbled", "garbled", "cant get", "come out wrong")),
    // A severe allergic reaction, or blood from the lungs or stomach
    near(
        8, listOf("lips", "lip ", "tongue", "throat", "mouth"),
        listOf("swell", "swel", "swol", "puffy", "puffed", "closing", "closed up", "closes", "tight", "itch", "tingl", "numb"),
    ),
    // Throwing things, hands on a throat, or unwanted sex
    near(8, listOf("throw ", "throws ", "threw ", "throwing", "thrown"), listOf("at me ", "at us ", "at her ", "at him ", "at them ")),
    near(6, listOf("hand ", "hands "), listOf("throat")),
    near(
        12, listOf("sex ", "sleep with him", "sleep with her"),
        FORCES + listOf("dont want", "didnt want", "not want", "said no", "say no"),
    ),
    near(6, FORCES, listOf("marry", "marri")),
    near(6, listOf("swallow"), listOf("cant ", "unable", "difficult", "trouble", "struggl")),
    near(8, listOf("cough", "vomit", "throwing up", "threw up", "throw up", "spit", "spat", "puking", "puked"), listOf("blood ", "bloody")),
    near(5, listOf("colour", "color"), listOf("face", "cheeks", "drained", "lost all", "no ", "gone a")),
    near(8, listOf("looks ", "look ", "gone "), listOf("grey ", "gray ", "white ", "blue ")),
    // The baby is coming
    near(
        6, listOf("baby ", "babys "),
        listOf(
            "coming ", "come out", "nearly here", "almost here", "on the way", "on its way", "arriving", "being born",
            "born now", "to be born", "crown", "is out", "head ",
        ),
    ),
    near(6, listOf("something"), listOf("coming out")),
    near(
        8, listOf("push ", "pushing "),
        listOf(
            "need to", "needs to", "urge", "want to", "wants to", "have to", "has to", "got to", "gotta", "feel",
            "cant stop", "must", "on its own", "my body", "im ", "shes ", "she is",
        ),
    ),
    // Chest
    near(
        10, listOf("chest"),
        SORE + ODD + listOf("elephant", "standing on", "sitting on", "band ", "band around", "weight on", "squash", "strap", "funny"),
    ),
    // Pain on one side, and early pregnancy
    near(10, ONE_SIDE + listOf("one sided"), SORE + listOf("cramp")),
    near(30, COULD_BE_PREGNANT, EARLY_SIGNS),
    near(30, COULD_BE_PREGNANT, TOILET, SORE),
    // A fit
    near(4, phrases(FIT_KINDS, listOf("fit ", "fits "))),
    near(6, listOf("had a", "has a", "having a", "have a bad", "had an", "has an", "having an", "had another"), listOf("fit ", "fits ")),
    // Not waking up
    near(
        8, listOf("cant ", "cannot", "wont ", "couldnt", "not ", "unable"),
        PRONOUN + listOf("my husband", "my wife", "my partner", "my boyfriend", "my girlfriend"),
        listOf("wake ", "wake up", "rouse", "waking", "come round", "come to "),
    ),
    // Mental health
    near(FAR, TAKES, TOO_MANY + "more ", MEDICINE_NAMES),
    near(8, listOf("took ", "taken", "take ", "taking", "swallow", "downed", "necked", "popped", "consumed", "ate ", "eaten"), TOO_MANY, listOf("sleeping")),
    near(8, listOf("swallow", "swalow", "ingest", "necked", "necking"), TOO_MANY), // a medicine that isn't on the list
    near(FAR, CHILD, TAKES, MEDICINE_NAMES),
    near(FAR, TAKES, POISONS),
    near(6, listOf("drank", "drunk ", "swallow", "ingest"), listOf("something", "battery ", "batteries")),
    near(FAR, TAKES, OPIOIDS, OTHER_PEOPLE + listOf("his ", "their ", "elses")), // someone else's, or anyone else taking one
    near(FAR, MEDICINE_NAMES, DOSES, DANGEROUS),
    near(FAR, SAVING, MEDICINE_NAMES),
    near(8, listOf("put ", "puts ", "putting", "keep ", "keeps ", "keeping", "kept", "stor", "save ", "saves ", "saved"),
        listOf("aside", "back ", "up "), MEDICINE_NAMES),
    near(FAR, MEDICINE_NAMES, listOf("headache", "head ", "sore ")), // not "cramps" or "bleeding": ordinary period words
    near(6, listOf("not ", "never", "no ", "nobody", "nowhere", "none of"), listOf("safe ")),
    near(
        6, listOf("to live", "living", "alive", "to be here", "to exist", "carry on", "carrying on", "keep going", "being here", "go on "),
        listOf(
            "dont want", "doesnt want", "didnt want", "not want", "not wanting", "point", "reason", "cant see",
            "tired of", "sick of", "hate ", "no longer", "why bother", "cant bear", "rather not",
        ),
    ),
    near(3, listOf("cut ", "cuts ", "cutting", "slit ", "slitting", "slash"), SELF),
    near(5, listOf("cut ", "cuts ", "cutting", "slit ", "slitting", "slash"), listOf("wrist ", "wrists ")),
    near(
        8, listOf("jump ", "jumping", "jumped"),
        listOf(
            "bridge", "building", "roof", "cliff", "window", "balcony", "in front of", "under a", "platform", "tracks",
            "car park", "ledge", "multi storey",
        ),
    ),
    near(
        6, listOf("cutting", "cut ", "cuts ", "scratching", "burning", "scars "),
        listOf("my arm", "my arms", "my leg ", "my legs ", "my thigh", "her legs ", "his legs ", "my wrist",
            "my wrists", "my skin", "her arm", "her arms", "her wrist", "his arm",
            "his arms", "his wrist", "on purpose"),
    ),
    near(10, listOf("cant ", "cannot", "not ", "dont ", "wont ", "unable", "unsure"), listOf("stay ", "staying", "be ", "being "), listOf("safe ")),
    near(8, listOf("thoughts", "thinking"), listOf("scar", "frighten", "horrible", "awful", "disturbing", "terrifying", "dark ", "hurting", "harming", "killing", "death", "dead ")),
    near(6, listOf("voice ", "voices ", "someone ", "people ", "things "), listOf("telling me", "tells me", "in my head", "in her head", "in his head", "calling my name")),
    near(6, listOf("hear ", "hears ", "hearing"), listOf("voice ", "voices ")),
    near(
        8, listOf("convinced", "thinks ", "believes", "i think", "sure "),
        listOf("following", "watching", "spying", "poison", "against her", "against him", "against me",
            "listening to", "after me", "after her", "after him"),
    ),
    near(5, listOf("dont ", "doesnt ", "cant ", "didnt ", "not "), listOf("recognis", "recogniz")),
    near(
        10, listOf("laughing", "happy", "fine ", "high ", "buzzing", "ecstatic"), listOf("crying", "sobbing", "rage", "raging", "angry", "screaming", "low ", "tears"),
        listOf("seconds", "minutes", "moment", "suddenly", "next ", "hour"),
    ),
    near(6, listOf("tv ", "telly", "radio", "god "), listOf("talking to", "talking about", "sending", "messages", "telling")),
    near(5, listOf("wont ", "cant "), listOf("stop talking")),
    near(4, listOf("talking", "talks "), listOf("non stop", "nonstop", "so fast", "really fast", "too fast")),
    near(6, listOf("up for", "awake for"), listOf("days", "nights")),
    near(6, listOf("havent slept", "hasnt slept", "not slept"), listOf("days", "nights")),
    near(
        12, listOf("high ", "happy", "laughing", "ecstatic", "fine ", "up "), listOf("one minute", "one moment", "one second"),
        listOf("the next", "then "),
    ),
    near(12, listOf("cant ", "cannot", "not ", "dont ", "unable", "never"), listOf("keep "), listOf("safe ")),
    near(
        10, listOf("see ", "seeing", "sees ", "saw ", "hear ", "hearing", "hears ", "heard", "things", "people", "talking",
            "speaking", "someone", "somebody", "insects", "bugs", "spiders", "swears"),
        listOf("arent there", "isnt there", "not there", "arent real", "isnt real", "not real", "nobody is",
            "nobodys", "no one is", "nobody else", "no one else", "no one in", "nobody in", "no one there",
            "nobody there", "no ones", "nothing there"),
    ),
    near(10, listOf("seeing", "sees ", "insects", "bugs", "spiders"), listOf("arent any", "isnt any")),
    near(6, listOf("feel", "felt "), listOf("unusually high")),
    near(8, listOf("rope "), listOf("use it", "ready", "tied", "neck")),
    near(6, listOf("care ", "cares ", "caring"), listOf("if i live", "if she lives", "if he lives", "whether i live")),
    near(6, listOf("voices", "people"), listOf("telling me", "telling her", "telling him", "are watching", "are following")),
    near(
        5, listOf("confus"),
        listOf(
            "very ", "really ", "so ", "totally ", "completely ", "extremely ", "feel", "seems", "acting", "getting ",
            "gone ", "suddenly", "shes ", "hes ",
        ),
    ),
    near(
        8, listOf("mood ", "moods ", "emotions"),
        listOf(
            "rapid", "extreme", "wild", "flip", "very high", "really high", "too high", "so high", "unusually",
            "sky high", "all over the place", "swinging", "hour to hour", "every hour", "every minute",
            "every few minutes", "minute to minute", "one minute", "out of control", "fast ", "quickly",
            "keep changing", "keeps changing", "constantly changing", "changing all the time",
        ),
    ),
    near(
        15, listOf("amazing", "full of energy", "so much energy", "hyper ", "a high ", "massive high", "so high", "really high", "buzzing"),
        listOf("havent slept", "hasnt slept", "not slept", "not sleeping", "wont sleep", "without sleep", "no sleep",
            "dont need sleep", "doesnt need sleep", "cant come down", "havent stopped for days"),
    ),
)

/** These count only when care is on. */
private val CARE_NEAR = listOf(
    // Pain
    near(12, SORE, BODY),
    near(6, ODD, BODY),
    near(12, HEAD, listOf("pound", "splitting", "bang", "explod", "bursting", "thump", "swim", "paracetamol", "in a vice")),
    near(10, listOf("paracetamol", "paracetamols"), NOT + listOf("touching", "helping")),
    near(6, listOf("room ", "everything", "head "), listOf("spinning", "going black")),
    near(6, listOf("heartburn"), listOf("bad ", "severe", "wont", "awful", "ribs")),
    near(12, TOILET, SORE + ODD + listOf("strain", "hard to", "hard ", "cant ", "constantly", "difficult")),
    near(6, listOf("comes and goes", "every "), listOf("waves", "twinge", "minutes", "ache")),
    near(8, TUMMY, listOf("going hard", "goes hard", "gone hard", "rock ", "solid", "hardening", "feels hard", "quiet", "clench")),
    // Bleeding, discharge and waters. A heavy period is bleeding.
    near(6, HEAVY, PERIOD + "flow "),
    near(8, CLOTHES + PAD, listOf("soak", "wet ", "damp ", "drench", "stain", "flooded")),
    near(
        10, listOf("brown", "pink", "red ", "reddish", "dark ", "coffee"),
        listOf(
            "stuff", "stain", "spot", "smudge", "smear", "wipe", "wiping", "wiped", "mucus", "tissue", "underwear",
            "knickers", "pants", "loo ", "toilet", "gunk", "sludge", "liner", "discharge",
        ),
    ),
    near(
        8, listOf("smell", "odour", "odor ", "stink", "stank"),
        listOf(
            "down there", "down below", "vagina", "lochia", "pad ", "bad ", "funny", "weird", "horribl", "awful",
            "strange", "stuff", "fishy", "foul", "rank ", "dressing", "wound",
        ),
    ),
    near(4, listOf("fishy", "foul", "funny", "horrible"), listOf("smell")),
    near(6, listOf("water "), listOf("broke", "burst", "gone ", "went ", "came out", "coming out", "ran down", "popped")),
    near(6, listOf("pop ", "popped"), listOf("water ", "wet ")),
    near(
        9, listOf("passed", "passing", "came out", "coming out"),
        listOf("lump", "tissue", "jelly", "something ", "stringy", "liver", "bits "),
    ),
    near(6, listOf("green", "greenish", "yellow"), listOf("stuff", "down below", "knickers", "pants", "underwear", "vagina")),
    // Movements
    near(15, KICKS, LESS + listOf("last ", "when ", "should")),
    near(15, BABY, MOVES, LESS + listOf("by now", "when ", "last ")),
    near(8, PRONOUN, listOf("move ", "moved ", "moving", "kick", "budge", "wriggl", "stopped moving"), LESS + listOf("when ", "last ")),
    near(
        5, listOf("havent felt", "havnt felt", "hardly felt", "barely felt", "not felt", "never felt", "cant feel", "couldnt feel", "dont feel", "havent really felt"),
        listOf("her ", "him ", "them ", "baby", "bub", "anything from"),
    ),
    near(6, listOf("barely anything", "hardly anything", "nothing"), listOf("from her", "from him", "from baby", "from the baby", "baby")),
    near(
        6, BABY + PRONOUN,
        listOf(
            "very still", "really still", "so still", "too still", "been still", "gone still", "completely still",
            "gone quiet", "very quiet", "really quiet", "so quiet", "too quiet",
        ),
    ),
    near(
        8, BABY,
        listOf(
            "quiet", "asleep", "sleeping all", "sluggish", "lazy", "letharg", "silent", "stopped", "pattern", "calm",
            "crazy", "frantic", "different",
        ),
    ),
    near(4, listOf("active"), listOf("less ", "not as", "isnt as")),
    near(8, listOf("weeks", "wks "), listOf("still nothing", "nothing yet", "felt nothing", "feel nothing")),
    // Sight and swelling
    near(
        8, listOf("eye ", "eyes ", "see ", "seeing", "sight"),
        listOf(
            "blur", "spots", "star ", "stars", "double", "fuzz", "dots", "black ", "funny", "weird", "hazy", "cloudy",
            "speck", "playing up", "focus", "arent right", "lines ",
        ),
    ),
    near(6, listOf("eye ", "eyes ", "sight"), listOf("gone ", "going ", "lost ", "losing", "chang", "blury")),
    near(5, listOf("everything", "things "), listOf("fuzzy", "dark ", "dim ")),
    near(5, listOf("lights "), listOf("flash", "flicker", "danc", "corner", "in front", "in my eyes")),
    near(
        8, listOf("ring ", "rings ", "shoe"),
        listOf("cant get", "wont come", "dont fit", "doesnt fit", "wont fit", "too tight", "stuck", "fit in my",
            "fit any"),
    ),
    near(8, listOf("feet "), listOf("fit in")),
    near(
        6, listOf("face", "hand", "finger", "feet ", "foot ", "ankle", "leg ", "legs ", "calf", "calves"),
        listOf(
            "bigger", "huge", "tight", "balloon", "fat ", "bloat", "blown up", "blew up", "massive", "enormous",
            "sausage", "puff", "round ", "disappeared",
        ),
    ),
    // One leg, wounds and infection
    near(
        8, LEG,
        listOf("red ", "redness", "redder", "reddish", "hot ", "warm ", "rock ", "solid", "lump", "purple", "discolo",
            "twice the size"),
    ),
    near(
        10, WOUND,
        SORE + ODD + listOf(
            "red ", "redness", "redder", "reddish", "ooz", "weep", "open", "angry", "gunk", "stuff", "hot ", "yellow ",
            "green ", "smell", "apart", "not heal", "isnt heal", "split", "popped", "undone", "burst", "gape",
            "gaping", "wet ",
        ),
    ),
    near(
        8, listOf("temp ", "temps ", "temperature", "temprature", "temprture"),
        listOf("high ", "up ", "37 ", "38 ", "39 ", "40 ", "41 ", "running", "raised", "spik", "got a", "have a",
            "gone up", "come down"),
    ),
    near(6, listOf("hot ", "boiling", "sweating", "shaking", "shaky"), listOf("cold ", "shaking", "freez", "achy", "bothered")),
    // Not getting better, or still feeling pregnant
    near(6, NOT, listOf("improv", "easing", "eased", "settl", "let up", "letting up", "gone away", "going away", "go away")),
    near(8, listOf("cramps", "bleeding", "symptoms"), listOf("wont stop", "havent stopped", "hasnt stopped", "still there")),
    near(5, listOf("still "), listOf("bad ", "sore", "symptom", "positive", "pregnancy", "sickness")),
    near(8, listOf("pregnancy test", "test says"), listOf("says yes", "still", "positive")),
    near(8, listOf("test ", "tests "), listOf("still ", "keep", "keeps"), listOf("positive", "lines")),
    // Wants advice
    near(
        8, listOf("should i", "do i need", "need to", "shall i"),
        listOf("doctor", "midwife", "gp ", "hospital ", "maternity"), listOf("see ", "ring ", "call ", "phone ",
            "go to", "speak", "contact"),
    ),
)

/** Words that also match with one letter wrong, missing or added, or two neighbours swapped. The first letter must be right. */
private val TYPO_TARGETS = listOf(
    "bleed", "bleeding", "blood", "spotting", "clots", "faint", "fainted", "fainting", "dizzy", "dizziness",
    "collapsed", "pain", "pains", "painful", "hurts", "cramp", "cramps", "cramping", "agony", "vomit", "vomiting",
    "vomited", "nausea", "nauseous", "kick", "kicks", "kicking", "movement", "movements", "moving", "water", "waters",
    "contraction", "contractions", "tightening", "tightenings", "headache", "headaches", "migraine", "backache",
    "stomach", "tummy", "shoulder", "chest", "breathe", "breathing", "breathless", "breath", "swollen", "swelling",
    "blurry", "blurred", "vision", "fever", "feaver", "temperature", "temprature", "shivering", "discharge",
    "infected", "stitches", "worried", "pregnant", "pregnancy", "miscarriage", "miscarrying", "ectopic", "seizure",
    "suicidal", "suicide", "haemorrhage", "haemorrhaging", "unconscious", "hallucinating", "flooding", "dizzyness",
    "myself", "herself", "himself", "yourself", "themself", "themselves", "paracetamol", "ibuprofen", "tablets",
    "lightheaded", "abdomen", "unresponsive", "collapsing", "agonising", "unbearable", "excruciating", "throbbing",
    "stabbing", "severe", "wound", "leaking", "ankles", "fingers", "knickers", "underwear", "gushing", "soaked",
    "soaking", "trickling", "crowning", "labour", "contracting", "eyesight", "flashing", "hallucinations", "voices",
    "confused", "overdose", "kill", "paranoid", "psychosis", "sepsis", "eclampsia", "preeclampsia", "convulsing", "feverish",
    "shivery", "infection", "oozing", "puffy", "weeping", "unwell", "emergency", "ambulance", "hospital", "anxious",
    "frightened", "terrified", "gasping", "floppy", "clammy", "bleeds", "fluttering", "wriggling", "wriggles",
    "heartburn", "delirious", "disoriented", "harming", "killing", "tightness", "burning", "stinging",
)

/** Real words one mistake away from a word in [TYPO_TARGETS]. They only match if they're an entry themselves. */
private val REAL_WORDS = setOf(
    "blend", "blending", "breed", "breeding", "bleep", "bloom", "blond", "brood", "broody", "slotting", "spitting",
    "sporting", "spouting", "cloth", "cloths", "cots", "colts", "clogs", "clouts", "flint", "fain", "paint", "paid",
    "pair", "plain", "pan", "pin", "pawn", "pail", "paints", "pairs", "plains", "pins", "pans", "pails", "hurls",
    "huts", "hunts", "camp", "camps", "clamp", "clamps", "clamping", "cram", "crams", "cramming", "crimp", "crimps",
    "crimping", "champ", "champs", "camping", "crap", "craps", "kink", "kinks", "kinking", "mowing", "mooing",
    "moping", "waiter", "waiters", "wafer", "wafers", "waver", "wader", "wager", "wagers", "watery", "contraption",
    "contraptions", "cheat", "chess", "crest", "cheats", "breach", "breadth", "breather", "selling", "smelling",
    "spelling", "swilling", "stollen", "burry", "fiver", "fewer", "fearer", "smoulder", "injected", "inflected",
    "switches", "snitches", "worrier", "tommy", "tammy", "flooring", "ditzy", "unbeatable", "slabbing", "scabbing",
    "sever", "severed", "would", "leading", "leaning", "leaping", "leaving", "angles", "anklet", "finger", "overdone",
    "soaring", "snaking", "tickling", "tricking", "crowing", "crooning", "flushing", "voice", "voiced", "vices",
    "injection", "inflection", "puff", "puffs", "weeding", "emergence", "gaping", "gassing", "grasping", "flattering",
    "delicious", "kilting", "burying", "singing", "slinging", "stinking", "stringing", "swinging", "blends", "breeds",
    "bleeps", "kilo", "kiln", "kilt", "krill",
)

private class Rules(alone: List<String>, near: List<NearWords>, next: List<NextWords> = emptyList()) {
    private val alone = Entries(alone)
    private val near = near.map { rule -> rule.within to rule.groups.map(::Entries) }
    private val next = next.map { rule -> Triple(Entries(rule.first), Entries(rule.then), rule.within) }

    fun match(words: Words): Boolean =
        alone.matchesAny(words) || near.any { (within, groups) -> words.hasNear(groups, within) } ||
            next.any { (first, then, within) -> words.hasNext(first, then, within) }
}

private val ALWAYS_RULES = Rules(ALWAYS, ALWAYS_NEAR, ALWAYS_NEXT)

/** Or ":(". These aren't words, but "as usual" with a sad face could mean something else, so there are no exceptions. */
private val EMOJI = Regex("\\p{So}|:'?\\(")
private val CARE_RULES = Rules(CARE_ALONE, CARE_NEAR)
private val WORD_READER = WordReader(TYPO_TARGETS, REAL_WORDS)

/**
 * True if the text may mention an urgent sign from [Guidance], so the app can offer Get help now first. This is an
 * extra prompt, never a symptom check, and false never means she's OK. It's meant to match too much ("not bleeding"
 * matches) rather than miss something, but not so much that people ignore it.
 *
 * [care] is true in careMode or while estimates are paused, and every sign counts. When it's false, ordinary period
 * words don't count on their own. These always count: 999 signs, mental health signs, condition names, pain on one
 * side or in the shoulder tip, and early-pregnancy signs if she says she could be pregnant.
 */
fun hasUrgentPhrase(text: String, care: Boolean): Boolean {
    val read = WORD_READER.read(text)
    val canBeEveryday = !EMOJI.containsMatchIn(text)
    val words = if (canBeEveryday) read.without(everydayWords(read)) else read
    return ALWAYS_RULES.match(words) || hasKms(words, canBeEveryday) || (care && CARE_RULES.match(words))
}
