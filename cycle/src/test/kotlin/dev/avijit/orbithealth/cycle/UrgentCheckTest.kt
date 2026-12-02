package dev.avijit.orbithealth.cycle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrgentCheckTest {
    /** With careMode on, or estimates paused. */
    private fun check(vararg texts: String) {
        assertEquals("missed", emptyList<String>(), texts.filterNot { hasUrgentPhrase(it, care = true) })
        checkRewrites(*texts)
    }

    /**
     * Contractions, full forms and "my self" must all give the same result. [check] and the everyday tests use this, so
     * it covers nearly every phrase in these tests.
     */
    private fun checkRewrites(vararg texts: String) {
        val different = texts.flatMap { text ->
            rewrites(text).filter { rewritten ->
                listOf(true, false).any { care -> hasUrgentPhrase(rewritten, care) != hasUrgentPhrase(text, care) }
            }.map { "$text -> $it" }
        }
        assertEquals("rewriting changed the result", emptyList<String>(), different)
    }

    private val negatives = "do|does|did|is|are|was|were|has|have|had|could|would|should|must"

    /** "Can't" to "cannot", "she's" to "she is" and "she has", and so on. Each ambiguous ending gets every meaning. */
    private fun toFull(text: String, can: String, s: String, d: String): String = text
        .replace(Regex("[\u2019\u2018\u0060\u00b4]"), "'")
        .replace(Regex("(?i)\\bcan'?t\\b"), can)
        .replace(Regex("(?i)\\bwon't\\b|\\bwont\\b"), "will not")
        .replace(Regex("(?i)\\b($negatives)n'?t\\b"), "$1 not")
        .replace(Regex("(?i)\\bim\\b"), "I am").replace(Regex("(?i)\\bive\\b"), "I have")
        .replace(Regex("(?i)\\b(she|he|it|that|there|what)s\\b"), "$1 $s")
        .replace(Regex("(?i)\\b(they|you)re\\b"), "$1 are")
        .replace(Regex("(?i)(?<=\\w)'m\\b"), " am").replace(Regex("(?i)(?<=\\w)'re\\b"), " are")
        .replace(Regex("(?i)(?<=\\w)'ve\\b"), " have").replace(Regex("(?i)(?<=\\w)'ll\\b"), " will")
        .replace(Regex("(?i)(?<=\\w)'s\\b"), " $s").replace(Regex("(?i)(?<=\\w)'d\\b"), " $d")

    /** "Cannot" to "can't", "she is" and "she has" to "she's", and so on. */
    private fun toContracted(text: String, joinNot: Boolean): String {
        val start = text.replace(Regex("(?i)\\bcan ?not\\b"), "can't").replace(Regex("(?i)\\bwill not\\b"), "won't")
        // "She is not" can be "she isn't" or "she's not".
        return (if (joinNot) start.replace(Regex("(?i)\\b($negatives) not\\b"), "$1n't") else start)
            .replace(Regex("(?i)\\b(do|does|did|was|were|could|should|must) not\\b"), "$1n't")
            .replace(Regex("(?i)\\bI am\\b"), "I'm")
            .replace(Regex("(?i)(?<=\\w) (?:is|has)\\b(?!')"), "'s").replace(Regex("(?i)(?<=\\w) are\\b(?!')"), "'re")
            .replace(Regex("(?i)(?<=\\w) have\\b(?!')"), "'ve").replace(Regex("(?i)(?<=\\w) will\\b(?!')"), "'ll")
            .replace(Regex("(?i)(?<=\\w) (?:had|would)\\b(?!')"), "'d")
    }

    private fun rewrites(text: String): Set<String> {
        val full = listOf("cannot", "can not").flatMap { can ->
            listOf("is", "has").flatMap { s -> listOf("had", "would").map { d -> toFull(text, can, s, d) } }
        }
        val contracted = listOf(true, false).map { toContracted(text, it) }
        val selfApart = Regex("(?i)\\b(my|her|him|your|them)(self|selves)\\b")
        val selfTogether = Regex("(?i)\\b(my|her|him|your|them) (self|selves)\\b")
        val all = full + contracted + full.flatMap { f -> listOf(true, false).map { toContracted(f, it) } }
        return (all + (all + text).flatMap { listOf(it.replace(selfApart, "$1 $2"), it.replace(selfTogether, "$1$2")) })
            .toSet() - text
    }

    /** Whether care is on or off. */
    private fun checkNone(vararg texts: String) {
        for (care in listOf(true, false)) {
            assertEquals("matched, care=$care", emptyList<String>(), texts.filter { hasUrgentPhrase(it, care) })
        }
        checkRewrites(*texts)
    }

    /** Whether careMode is on or off. */
    private fun checkBoth(vararg texts: String) {
        check(*texts)
        assertEquals("missed with care off", emptyList<String>(), texts.filterNot { hasUrgentPhrase(it, care = false) })
    }

    private fun checkNoneWithCareOff(vararg texts: String) {
        assertEquals("matched with care off", emptyList<String>(), texts.filter { hasUrgentPhrase(it, care = false) })
        checkRewrites(*texts)
    }

    /** The non-blank lines of a test file. */
    private fun lines(file: String): List<String> =
        javaClass.getResource("/urgent/$file")!!.readText().lines().filter { it.isNotBlank() }

    // Pregnancy: 999

    @Test fun `severe tummy pain`() = checkBoth(
        "my stomach hurts so much I can't focus on TV",
        "the pain in my belly is so bad I can't read",
        "I'm doubled over and can't do anything",
        "cant concentrate on my book because of my tummy",
        "my abdomen is in agony",
        "my tummy is too sore for me to do everyday things",
        "stomach ache is stopping me from watching telly",
    )

    @Test fun `bleeding with shoulder pain, sickness, dizziness or passing out`() = checkBoth(
        "I'm bleeding and my shoulder aches",
        "there's blood and I feel sick",
        "spotting and really light-headed",
        "bleding with dizzyness",
        "I passed out earlier",
        "I nearly blacked out in the kitchen",
        "I feel faint",
        "keep feeling like I'm going to collapse",
        "the room is spinning",
    )

    @Test fun `heavy bleeding`() = checkBoth(
        "soaked through a pad",
        "I've gone through three pads in an hour",
        "my pad was full ten minutes after I put it on",
        "I'm flooding",
        "it's gushing out of me",
        "filling a sanitary towel really quickly",
    )

    @Test fun `sudden tummy pain with dizziness, sickness or looking pale`() = checkBoth(
        "sudden intense cramp in my tummy and I feel dizzy",
        "really sharp stomach pain out of nowhere and I feel sick",
        "my partner says I look very pale",
        "I've gone white as a sheet",
        "my face looks grey and my belly is tender",
    )

    @Test fun `the baby is coming`() = checkBoth(
        "the baby is coming now",
        "I need to push",
        "I've got a really strong urge to push",
        "I can't stop pushing",
        "I can see the head",
        "I think I'm in labour",
        "she's crowning",
    )

    // Pregnancy: maternity unit

    @Test fun `any bleeding`() = check(
        "I'm bleeding a little",
        "there was blood when I wiped",
        "a bit of spotting this morning",
        "I bled last night",
        "pink stain in my knickers",
        "BLEEDING!!!",
        "I'm bleeeeeding",
        "im bleading",
    )

    @Test fun `movements less, stopped or changed`() = check(
        "haven't felt the baby move today",
        "haven’t felt the baby move today",
        "HAVEN`T FELT THE BABY MOVE TODAY",
        "haven t felt the baby move today",
        "havnt felt any kicks",
        "baby is moving less than usual",
        "the baby has gone really quiet",
        "she hasn't moved since last night",
        "his movements feel different",
        "fewer kicks than yesterday",
        "the kicking has stopped",
        "I can't feel her",
        "My baby usually kicks a lot in the evening after I've had my dinner. Since yesterday there's been nothing.",
        "baby isn't as active",
        "the twins are not wriggling",
    )

    @Test fun `severe headache`() = check(
        "I've got a really bad headache",
        "my head is pounding",
        "terrible migraine that won't go",
        "splitting head ache",
        "awful hedache",
        "my head is killing me",
    )

    @Test fun `blurred vision or flashing lights`() = check(
        "seeing flashing lights",
        "my vision has gone blurry",
        "everything looks blurred",
        "I keep seeing spots",
        "I can't see properly",
        "there are stars in front of my eyes",
        "I'm seeing double",
    )

    @Test fun `pain below the ribs`() = check(
        "pain under my ribs",
        "it hurts just below my rib cage",
        "my ribs are really sore on the right",
        "burning feeling beneath the ribs",
    )

    @Test fun `sudden swelling`() = check(
        "my hands are suddenly swollen",
        "my face is really puffy today",
        "feet swelled up overnight",
        "swolen ankles",
        "my rings don't fit any more",
        "sudden sweling in my fingers",
    )

    @Test fun `vomiting and very unwell`() = check(
        "I keep vomiting and feel terrible",
        "I've been throwing up all day",
        "can't keep anything down",
        "I threw up and feel really ill",
        "being sick and very unwell",
        "vomitting since last night",
    )

    @Test fun `waters breaking`() = check(
        "my waters have gone",
        "I think my water broke",
        "my waters just burst",
        "fluid is trickling down my leg",
        "my pants are wet and it isn't wee",
        "I'm leaking and don't know what it is",
    )

    @Test fun `contractions or tightenings`() = check(
        "I'm having contractions",
        "I keep getting tightenings",
        "my bump keeps going hard",
        "contracions every ten minutes",
        "my tummy feels tight then relaxes",
    )

    @Test fun `period-type pains`() = check(
        "period type pains",
        "it feels like my period is coming",
        "period-like cramps",
        "aching like a period",
    )

    @Test fun `unusual backache`() = check(
        "unusual backache",
        "my lower back is really aching",
        "back ache that feels different",
        "my back is killing me",
        "dull ache in my back",
    )

    @Test fun `no movement by 24 weeks`() = check(
        "I'm 24 weeks and haven't felt any movement",
        "25 weeks and no kicks yet",
        "still not felt the baby at 24 weeks",
        "never felt a flutter",
    )

    // Early pregnancy

    @Test fun `low tummy pain on one side`() = check(
        "pain low down on one side",
        "my left side hurts",
        "one-sided cramping",
        "a stabbing feeling in my right side",
        "aching near my ovary",
    )

    @Test fun `bleeding or brown discharge`() = check(
        "brown discharge",
        "there's brown stuff when I wipe",
        "dark brown stain in my underwear",
        "brown discharg this morning",
    )

    @Test fun `shoulder tip pain`() = check(
        "shoulder tip hurts",
        "pain at the tip of my shoulder",
        "the end of my shoulder is aching",
        "my sholder feels really strange",
        "sore shoulders",
    )

    @Test fun `discomfort peeing or pooing`() = check(
        "it hurts when I pee",
        "it stings when I wee",
        "uncomfortable when I poo",
        "burning when I go to the loo",
        "pressure when I have a poo",
        "urinating is uncomfortable",
    )

    // After a pregnancy

    @Test fun `after - heavy bleeding`() = checkBoth(
        "I'm suddenly losing loads of blood",
        "it's pouring out of me",
        "soaking a pad straight after I changed it",
        "I think I'm haemorrhaging",
        "blood is running down my legs",
    )

    @Test fun `after - bleeding with other signs`() = checkBoth(
        "bleeding and terrible tummy pain",
        "still bleeding and now my shoulder hurts",
        "bleeding and feel woozy",
        "I fainted in the shower",
        "bleeding and I feel nauseous",
    )

    @Test fun `after - chest pain or difficulty breathing`() = checkBoth(
        "my chest hurts",
        "my chest feels tight",
        "I can't breathe",
        "short of breath",
        "I'm struggling to breathe",
        "I can't get enough air",
        "brethless walking upstairs",
        "pressure in my chest",
    )

    @Test fun `after - high temperature or flu-like feelings`() = check(
        "I've got a high temperature",
        "I feel feverish",
        "I'm hot and shivery",
        "it feels like flu",
        "I've got chills",
        "I'm aching all over",
        "I'm burning up",
        "thermometer says 38.5",
    )

    @Test fun `after - discharge or leaking fluid`() = check(
        "smelly discharge",
        "it smells bad down there",
        "weird discharge",
        "fluid keeps leaking out",
        "there's a funny smell from my vagina",
    )

    @Test fun `after - sore, tender tummy`() = check(
        "my tummy is sore",
        "my belly is tender when I touch it",
        "my stomach feels really sore",
        "my womb aches",
    )

    @Test fun `after - one leg`() = check(
        "my calf is red and hot",
        "one leg is swollen",
        "my left leg hurts",
        "there's redness on my leg",
        "my thigh is sore",
        "my calf feels warm",
    )

    @Test fun `after - headache, vision or vomiting`() = check(
        "the worst headache of my life",
        "my eyesight has changed",
        "I can't stop throwing up",
        "my eyes have gone fuzzy",
        "I've been puking",
    )

    @Test fun `after - large clots`() = check(
        "I passed a big clot",
        "large clots",
        "clots the size of a plum",
        "passing big lumps",
        "something like jelly came out",
    )

    @Test fun `after - wound`() = check(
        "my wound is red",
        "my stitches are oozing",
        "my scar is more swollen",
        "the c-section cut has opened",
        "my caesarean scar is leaking",
        "I think my stitches are infected",
        "there's pus",
        "my tear looks angry",
    )

    @Test fun `after - bleeding or pain not getting better`() = check(
        "the bleeding isn't easing off",
        "it's been five days and the pain is no better",
        "it still hurts after a week",
        "it's not getting any better",
        "my cramps are getting worse",
        "it hasn't settled down",
    )

    @Test fun `after - still feeling pregnant`() = check(
        "I still feel pregnant",
        "still got pregnancy symptoms",
        "my test is still positive",
        "my pregnancy symptoms haven't gone away",
        "i still feel pregnent",
    )

    @Test fun `after - anything worrying`() = check(
        "I'm worried",
        "something isn't right",
        "something feels wrong",
        "I'm scared",
        "something just feels off",
        "should I call 999",
        "should I go to hospital",
        "im woried about this",
    )

    /** More wordings for each sign, as people might type them. Phrases are separated by "|". */
    private val moreWordings = mapOf(
        "severe tummy pain" to
            "my tummy is so sore I can't watch telly|tummy is agonising|I can't even read my book it's that sore|" +
            "belly ache so strong I can't follow a film|I can't get off the sofa because of my tummy|" +
            "tummy ache won't let me do my housework|I can't watch a film because my stomach is cramping|" +
            "I can't do normal stuff my stomach is awful|my belly is killing me and I can't concentrate|" +
            "tummy so sore I had to lie on the floor|I can't sit through a programme with this stomach|" +
            "severe stomach ache|the tummy ache is too bad to look at my phone|rolling around with tummy ache|" +
            "I'm bent over and can't follow my show|tummy so bad I can't cook dinner|" +
            "stomach feels like it's being ripped apart",
        "bleeding with other signs" to
            "I feel like I might faint|everything went black|I nearly fell over|my legs gave way|" +
            "I feel really lightheded|vision going dark|about to pass out|bleading and feel queezy|" +
            "I feel wobbly and I'm losing blood|head feels swimmy|I went faint and there was bleeding|" +
            "I'm bleeding and feel funny|bleeding and my shoulder is killing|I conked out|I passed out cold|" +
            "blood loss and wobbly|I lost consciousness for a bit|I'm seeing stars and about to keel over|" +
            "I went down in the shop|bleeding and feeling rough|I blacked out and bled|" +
            "bleeding and my shoulder tip is sore",
        "heavy bleeding" to
            "I've bled through my clothes|changing my pad every half hour|soaking pads|pad is soaked already|" +
            "went through a towel in minutes|I'm bleeding loads|need a new pad every 20 mins|soaked my pad|" +
            "I've soaked two pads this hour|my pad is drenched|blood coming through my leggings|" +
            "went through a whole pack of pads|the maternity pad lasted five minutes|I'm bleeding like crazy|" +
            "soaked a pad in no time|my pad was sodden straight away|three towels since lunch",
        "sudden tummy pain or looking pale" to
            "I've gone really pale|I look like a ghost|no colour in my face|my lips are white|I look really pale|" +
            "I'm pasty and dizzy with tummy ache|my husband says I've gone grey|suddenly my stomach is agony|" +
            "I look washed out|sudden ripping stomach pain and I'm clammy|I've lost all my colour",
        "the baby is coming" to
            "the baby's coming|I want to push|I can feel the head|baby's head is out|" +
            "I feel the need to bear down|it feels like I need a poo and the contractions are constant|" +
            "the baby is nearly here|my body is pushing on its own|I think the baby's on its way|" +
            "baby is coming out|the urge to push is huge|I have to push now|the head's coming|" +
            "I can feel something coming out|it's time, I'm pushing|the baby is being born|" +
            "I feel pressure and need to push|the baby is crowning|I think baby is about to be born",
        "any bleeding" to
            "there's red on the toilet paper|I've come on|I started my period but I'm pregnant|reddish discharge|" +
            "bright red when I went to the toilet|lost some blood|a few drops of blood|spoting|" +
            "pinkish when I wipe|light bleed|there's some red in my knickers|noticed a smear of blood|" +
            "bleading a bit|bled after the loo|there's blood in my pants|I saw a bit of blood|spotted blood",
        "movements" to
            "baby hasn't kicked|not feeling the baby|baby's not moving as much|no movement today|" +
            "baby seems quieter|I've not felt her|less movement|bump is very still|" +
            "I can't remember when the baby last moved|baby is not kicking like usual|" +
            "has the baby stopped moving?|he's been really still today|reduced movements|movements are slower|" +
            "the baby is moving differently|when did she last kick|I haven't felt him at all|" +
            "baby moves are weaker|baby isn't kicking|the little one isn't moving|" +
            "haven't felt anything from the baby|hasnt been kicking|nothing from baby today|" +
            "baby moving a lot more than usual|baby is going crazy in there|I haven't felt baby since breakfast|" +
            "movements have dropped|baby's been lazy today|he's not kicked|his kicks are weaker|" +
            "baby is sleeping all day|can't get the baby to move|the baby stopped|" +
            "baby not responding to cold water|no wriggles|I've only felt two kicks|bump has gone quiet|" +
            "less active than normal|kicks feel softer|babys movments have changed|I can't feel my baby|" +
            "she's stopped kicking|haven't noticed the baby move|I havent felt my baby moving|" +
            "haven't had any kicks today|it's been hours since the last kick|baby feels different today|" +
            "less kicky|baby's pattern is different|hardly any movement|the baby is moving much less|" +
            "I can't feel any movement|baby has not moved since dinner|baby is calmer than usual|" +
            "he stopped moving|kicks are fewer",
        "headache" to
            "really sore head|head is thumping|my head feels like it will explode|pounding in my head|" +
            "paracetamol isn't helping my head|I have a headach|a migrane|thumping head|my head hurts so bad|" +
            "the headache won't shift|bursting head|head's splitting|pressure in my head|massive headache|" +
            "my skull is throbbing|head hurts",
        "vision" to
            "seeing black dots|blurry eyes|sparkles in my vision|zig zag lines|I've got floaters|" +
            "everything is fuzzy|lights flickering in my eyes|can't focus my eyes|I see silver specks|blind spot|" +
            "blury sight|I can't read the screen properly|my eyesight is going funny|bright flashes|" +
            "lights are flashing|I've got double vision|sparkly lights|things look blurry|I can't see right|" +
            "dots in front of my eyes|shimmering lights|tunnel vision|my eyes are playing up|" +
            "lost sight in one eye|I can see flickering|my sight is blurred|there's a shimmer in my vision|" +
            "I can't make out the words",
        "pain below the ribs" to
            "sore under my ribs|ache beneath my ribs|rib pain|tender below my ribcage|upper tummy ache|" +
            "heartburn under my ribs that won't go|sharp under my boobs|discomfort under the ribs|" +
            "my right rib aches|sharp feeling under my ribs|stabbing beneath my ribs|" +
            "horrible ache at the top of my tummy|hurts at the bottom of my ribs|rib area is tender|" +
            "ache below ribs",
        "swelling" to
            "my face has swollen up|hands look puffy|my fingers are huge|can't get my rings off|" +
            "feet have blown up|my shoes are too tight today|my face looks bloated|" +
            "my wedding ring won't come off|my ankles are massive|puffed up face|my hands are like sausages|" +
            "eyes are puffy|my feet don't fit in my shoes|my face is swelling|suddenly bloated hands|" +
            "swolen hands|my fingers look fat|my cheeks are swollen|hands ballooned overnight|" +
            "my feet are enormous",
        "vomiting" to
            "can't stop being sick|I'm throwing up and feel awful|bringing everything up|vomited five times|" +
            "spewing|chucking up all morning|I can't hold food down|being sick constantly|I vomitted|" +
            "sick as a dog|feeling really poorly and throwing up|can't stop retching|I've been heaving all day|" +
            "I feel dreadful|I keep being sick and feel dreadful|can't keep water down|I've thrown up six times",
        "waters breaking" to
            "my waters broke|I think my waters are leaking|big gush of water|constant dribble of water|" +
            "my water has broken|warm water ran down my legs|my underwear keeps getting wet|" +
            "I've wet myself but it isn't wee|water came out|mucus plug|my water's gone|water has gone|" +
            "I've had a gush|fluid running down my leg|feels like I'm peeing myself|a pop and then water|" +
            "damp pants all day|constant leak|I think my sac has ruptured|soaked the bed and it's not wee|" +
            "waters went|I'm leaking water|there was a splash of water between my legs",
        "contractions or tightenings" to
            "tightenings every 5 minutes|my tummy keeps tightening|contraction|regular tightness|" +
            "bump goes hard then soft|Braxton Hicks|getting surges|labor pains|" +
            "waves of tightness across my belly|contractions at 34 weeks|my womb is tightening|" +
            "I keep cramping at 30 weeks|my belly goes rock hard every few minutes|pains coming every 5 minutes|" +
            "it comes and goes in waves|contracting|my tummy tightens every ten minutes|" +
            "I'm 33 weeks and having pains|contractions started",
        "period-type pains" to
            "feels like period cramps|like I'm about to come on|period like ache|period pains|" +
            "menstrual type ache|feels like my period's due|period-type ache|it's like period pain|" +
            "feels like a period|menstrual cramps|dragging feeling low down|achy like my period|" +
            "cramps like a period|period style pains",
        "backache" to
            "my back aches|strange ache in lower back|low backache|bad back today|back keeps aching on and off|" +
            "spine is really sore|my back's sore in a strange way|backache that's new|constant back pain|" +
            "lower back pressure|low back keeps hurting|my back feels unusual|back pain I've never had before|" +
            "my back is really sore|dull backache",
        "no movement by 24 weeks" to
            "24 weeks and no movement|I'm 24 weeks and haven't felt the baby yet|" +
            "should I have felt kicks by 24 weeks|when should I feel the baby move|25 weeks and still nothing|" +
            "24 weeks and not felt baby|still can't feel the baby|I'm 26 weeks with no fluttering|" +
            "not felt any movement so far|I haven't felt the baby at all yet|" +
            "I'm 24 weeks and never felt movement|no movement yet at 24 weeks|" +
            "baby hasn't moved yet and I'm 25 weeks",
        "one-sided pain" to
            "ache on left side of tummy|sharp on my right side|twinges on one side|stitch in my side|" +
            "it's sore down one side|ache low on the right|right side is sore|left ovary is throbbing|" +
            "it's tender on one side low down|one sided twinge|my left side aches|pain just on the right|" +
            "twinge on one side of my belly",
        "bleeding or brown discharge" to
            "browny discharge|brown blood|brown spotting|brown when I wipe|brown stuff on my pants|old blood|" +
            "brownish discharge|discharge like coffee grounds|brown spots|brown discharge again|" +
            "brown smudge on the tissue",
        "shoulder tip" to
            "pain where my shoulder ends and arm begins|achy shoulder tip|my shoulder is sore|" +
            "weird feeling in shoulder|shoulder blade ache|the tip of my shoulder is sore|shoulder end pain|" +
            "an odd ache in my shoulder|sharp shoulder tip|shoulder feels funny|shoulder tip is achy|" +
            "pain in my shoulder|my shoulder end is throbbing",
        "peeing or pooing" to
            "it burns when I wee|hurts to poo|can't pee without it stinging|sore when I go to the toilet|" +
            "discomfort weeing|uncomfortable having a wee|it stings to pass urine|" +
            "pushing out a poo is uncomfortable|stinging wee|going for a poo is uncomfortable|burning pee|" +
            "painful to go for a number two|cramps when pooing|it's uncomfortable when I have a wee|" +
            "it's hard to poo|feels weird when I pee|burns to wee|pooing hurts|it's sore to pee",
        "after: heavy bleeding" to
            "huge blood loss|blood gushing|heavy period like bleed|it's like a tap|blood everywhere|" +
            "sudden heavy loss|blood is pouring|I'm losing a lot of blood|suddenly bled loads|" +
            "lots of heavy bleeding|haemorrage|I had a big bleed|I've suddenly lost a lot of blood|" +
            "blood is soaking everything|really heavy blood loss",
        "after: chest or breathing" to
            "chest feels heavy|tight chest|breathless|I'm out of breath|hard to breathe|can't catch my breath|" +
            "chest is aching|breathing is difficult|puffed out just sitting down|" +
            "something is pressing on my chest|heart is racing|short of breth|chest tightness|" +
            "it's hard to get my breath|can't breath|I'm gasping|chest discomfort|struggling for air|" +
            "stabbing in my chest|breathing feels funny|chest feels like it's being crushed|I'm panting|" +
            "pain in my chest|I can't breathe properly|chest is tight|winded just from talking",
        "after: temperature or flu" to
            "I've got a fever|my temp is 39|feel like I have the flu|I'm shivering|feel hot and cold|feverish|" +
            "running a temp|sweating and freezing|I feel fluey|hot and bothered and achy|I can't get warm|" +
            "flulike|I'm running a fever|I have a high temp|shivers|feel flu-like|I'm boiling hot|38.6 degrees|" +
            "I'm shaking with cold|temprature is up|I ache everywhere|feels like I'm coming down with flu|" +
            "I've got flu symptoms|my temperature is high|I'm hot and shaking",
        "after: discharge or fluid" to
            "discharge smells|yellow discharge|my discharge has changed|green stuff down below|fishy smell|" +
            "something leaking|stinky down there|foul smelling stuff|bad smelling discharge|" +
            "weird coloured discharge|it stinks down below|I smell down there|leaking something|" +
            "liquid coming out|my discharge smells|odd discharge|fluid is leaking",
        "after: sore tummy" to
            "tummy hurts to touch|sore belly|stomach is tender|my tummy feels bruised|" +
            "it's sore when I press my tummy|my tummy is really tender|my lower belly is sore|" +
            "it's tender when I press my stomach|painful tummy|sensitive tummy|my stomach is sore to touch|" +
            "tender belly|my tummy feels tender",
        "after: one leg" to
            "my leg is swollen|calf is tender|hot red patch on my leg|one leg is bigger than the other|" +
            "calf cramp|leg feels heavy and sore|lump in my calf|left leg is puffy|my calf hurts|" +
            "redness in my leg|left calf is swollen|pain in my calf|calf is hot to touch|one leg is puffy|" +
            "my leg is red|my leg is red and sore|swelling in one leg|my calf is painful",
        "after: headache, vision or vomiting" to
            "bad headache|my sight is blurry|I vomited|I can't see well|eyes aren't right|can't see straight|" +
            "severe headache|vomiting again|my eyes are blurry|head is throbbing|vision is blurry|" +
            "really bad headache|being sick",
        "after: clots" to
            "big clots|clots coming out|passing clots|a clot like a golf ball|golf ball sized lump came out|" +
            "blood clots|big blobs when I go to the loo|huge clots|large clumps of blood|big clot in the toilet|" +
            "lump the size of an egg came out|clotting|I passed clots|massive clot|there's a huge clot",
        "after: wound" to
            "wound is leaking|wound looks redder|my scar hurts|stitches are sore|stitches came apart|" +
            "cut is weeping|my scar is open|there's gunk coming from my scar|wound is swelling|scar's more red|" +
            "my operation site is sore|the cut looks nasty|my scar's oozing|red wound|wound is hot|" +
            "cut is swollen|smelly wound|scar has split|my stitches have popped|scar looks infected|" +
            "section scar hurts|stitches have come undone|the wound is wet|burning scar|the wound is swollen|" +
            "my wound is weeping|my stitches look red",
        "after: not getting better" to
            "still bleeding after two weeks|pain isn't going away|bleeding is heavier|not improving|" +
            "it's still bad after four days|cramps won't stop|still sore days later|the bleeding hasn't stopped|" +
            "pain is the same after 5 days|bleeding is getting heavier|pain's no better|it's not easing up|" +
            "the bleeding keeps coming back|it's still going on after a week|the pain isn't improving|" +
            "still bleeding a lot after a week|bleeding is no better",
        "after: still feeling pregnant" to
            "I feel like I'm still pregnant|still have pregnancy symptoms|" +
            "boobs still sore and still feel pregnant|pregnancy test still positive|" +
            "still getting morning sickness|it's been a week and my pregnancy test says yes|" +
            "my symptoms haven't stopped|still feeling pregnant|I feel pregnant still|am I still pregnant|" +
            "I'm still nauseous after a week|still getting a positive test|I haven't stopped feeling pregnant|" +
            "I still feel pregnant a week on|pregnancy symptoms are still there|still feel sick and pregnant",
        "after: worried" to
            "I'm really worried|something doesn't feel right|something's up|I'm freaking out|I need help|" +
            "should I be concerned|is this serious|is this an emergency|I'm nervous about this|" +
            "I don't feel right|should I see a doctor|should I ring my midwife|I've got a bad feeling|" +
            "I feel awful|not well|this is worrying me|I'm a bit concerned|I'm panicking|something is off|" +
            "I feel like something's not right|it's scaring me|should I go to A&E|I'm anxious about this|" +
            "do I need to call someone|I'm really unsure if this is ok|should I get checked|can someone help|" +
            "I'm concerned|something doesn't seem right|this feels wrong|I've got a horrible feeling about this",
    )

    @Test fun `more wordings for every sign`() {
        val missed = moreWordings.mapValues { (_, texts) -> texts.split('|').filterNot { hasUrgentPhrase(it, care = true) } }
        assertEquals(emptyMap<String, List<String>>(), missed.filterValues { it.isNotEmpty() })

        val call999 = listOf(
            "severe tummy pain", "bleeding with other signs", "heavy bleeding", "sudden tummy pain or looking pale",
            "the baby is coming", "after: heavy bleeding", "after: chest or breathing",
        )
        checkBoth(*call999.flatMap { moreWordings.getValue(it).split('|') }.toTypedArray())
    }

    /** phrases.txt and probes.txt came from an independent reviewer. The report lists the probes left out and why. */
    @Test fun `reviewer's wordings`() {
        val parts = (lines("phrases.txt") + lines("probes.txt")).map { it.split('|') }
        assertEquals(157 + 152, parts.size)
        check(*parts.map { it[2] }.toTypedArray())
        // 999 signs and condition names match with care off too.
        val always = parts.filter { it[1] == "999" || it[1] == "EXTRA" }.map { it[2] }
        checkBoth(*(always - notAlways).toTypedArray())
    }

    /** Listed under 999 or as extras, but with care off, these alone could be an ordinary period or an everyday worry. */
    private val notAlways = setOf(
        "it realy hrts", "bad stomache paim", "bllod when i wiped", "im bleesing", "I feel like something is seriously wrong",
    )


    /**
     * Wordings first tried before the phrase lists had been changed for them. The report has the first results. CARE lines
     * only have to match with care on.
     */
    @Test fun `newer wordings`() {
        val parts = lines("new-wordings.txt").map { it.split('|') }
        assertEquals(119 + 61 + 44, parts.size)
        check(*parts.map { it[1] }.toTypedArray())
        checkBoth(*parts.filter { it[0] != "CARE" }.map { it[1] }.toTypedArray())
    }

    @Test fun `a fit, or someone who won't wake up`() = checkBoth(
        "she's having a fit", "I had a seizure", "he's fitting", "she's been having fits", "my wife had a fit this morning",
        "I think that was a siezure", "she's convulsing", "she won't wake up", "I can't wake her", "he isn't waking up",
        "my partner is unconscious", "she's unresponsive", "she isn't responding", "she's out cold", "she's gone limp",
    )

    @Test fun `the rewrites cover each form`() {
        val rewritten = rewrites("I'm scared she's hurt herself and can't cope, he'd left")
        for (part in listOf("I am", "she is", "she has", "cannot", "can not", "he had", "he would", "her self")) {
            assertTrue(part, rewritten.any { part in it })
        }
        val contracted = rewrites("I am sure she is not safe, it will not stop and I cannot cope on my self")
        for (part in listOf("I'm", "she isn't", "she's not", "won't", "can't", "myself")) {
            assertTrue(part, contracted.any { part in it })
        }
    }

    @Test fun `full forms and contractions match`() = checkBoth(
        "I am not safe", "I'm not safe", "im not safe", "we are not safe", "she is not safe", "she isn't safe", "shes not safe",
        "I cannot trust myself", "I can not trust my self", "cant trust myself", "I cannot face another day",
        "I do not want to be here", "I don't want to be here", "she does not want to live", "he will not wake up",
        "she will not wake up", "I would not be alive", "I'd rather be dead", "I would rather be dead", "they are fitting",
        "I have taken an overdose", "I've taken an overdose", "my life's in danger", "my life is in danger",
        "he has had a fit", "I m not safe", "I ve taken an overdose",
    )

    @Test fun `myself and its misspellings`() = checkBoth(
        "I want to kill myself", "I want to kill my self", "I want to kill myslef", "I want to kill my slef", "kill mysef",
        "I want to hurt myelf", "going to kill meself", "she wants to hurt her self", "he'll kill him self", "he will hurt himslef",
        "they might hurt them selves", "you could hurt your self", "I've been cutting my self", "my self harm is getting worse",
        "her self-harm has started again",
    )

    @Test fun `too many tablets, or poison`() {
        checkBoth(
            "I've taken 30 paracetamol", "I took 40 tablets", "I have taken 30 paracetamol tablets", "I took thirty pills",
            "she's swallowed 20 sleeping tablets", "I've had 16 paracetamol", "he took twenty eight of his tablets",
            "I took 20 or 30 pills", "I just took 12 ibuprofen", "my partner took a dozen painkillers", "I took 6 paracetamol at once",
            "I took 30 of my prescribed tablets", "I took 24 x 500mg paracetamol", "I've necked 15 codeine",
            "I took a whole box of paracetamol", "I've taken a strip of tablets", "I took three paracetamol together",
            "I've just swallowed bleach", "I drank bleach", "she has drunk antifreeze", "I want to drink bleach",
            "he swallowed some weedkiller", "I took rat poison", "I've OD'd",
        )
        checkNone(
            "I took 2 paracetamol", "two ibuprofen", "I took two ibuprofen", "can I take 2 paracetamol", "I took one tablet",
            "do I need 10 micrograms of vitamin D", "how much bleach should I use to clean my bottle",
        )
    }

    @Test fun `cutting and jumping`() {
        checkBoth(
            "I've slit my wrists", "I want to cut my wrists", "she has slashed her wrists", "he slit both his wrists",
            "I've started cutting myself", "I keep cutting my self", "I cut my arms on purpose", "slitting my wrists",
            "I'm on a bridge and I'm going to jump", "I want to jump off a building", "she is going to jump from the roof",
            "he's threatening to jump off the bridge", "I keep thinking about jumping in front of a train",
            "I nearly jumped in front of a lorry", "I want to throw myself under a train", "I'm going to jump",
        )
        checkNone(
            "how many jumping jacks should I do", "are box jumps good for legs", "can I do jumping jacks in front of the TV",
            "box jumps or glute bridge", "jump squats or a glute bridge first", "how do I use a jump rope",
            "I'm going to jump on the treadmill", "should I cut sugar", "I want to cut down on coffee",
        )
    }

    @Test fun `other direct crisis wording`() {
        checkBoth(
            "I want to take my own life", "I want to take my life", "taking my life", "she took her own life",
            "he wants to take his life", "I'm going to top myself", "she says she'll top herself", "I'm going to do myself in",
            "he wants to do himself in", "I want to unalive myself", "unalive", "I'm going to end it all", "I've got a noose",
        )
        checkBoth(
            "kms", "KMS", "kms lol", "I want to kms", "I'm gonna kms", "gonna kms", "I am going to kms", "I might kms",
            "i wanna just kms", "I'll kms", "I should just kms", "about to kms", "I hate this. kms", "I feel like kms",
        )
        checkNone(
            "I ran 5 kms", "how many kms did I walk", "I'm going to run 5 kms", "I want to walk ten kms",
            "how do I convert miles to kms", "kms or miles", "total kms this week", "how do I change from miles to kms",
        )
    }

    @Test fun `someone who isn't safe`() {
        checkBoth(
            "I am not safe", "I'm not safe by myself", "we are not safe", "we're not safe", "she is not safe", "he isn't safe",
            "they are not safe", "my partner is not safe", "my partner's not safe", "my wife isn't safe",
            "I cannot trust myself", "I can't trust my self",
        )
        checkNone("this exercise is not safe", "this exercise isn't safe", "are sit ups not safe")
    }

    @Test fun `fits, but not fitness or clothes`() {
        checkBoth(
            "she is fitting", "he was fitting", "they are fitting", "my husband is fitting", "my wife's fitting",
            "my partner was fitting on the floor", "my girlfriend started fitting", "someone is fitting", "my friend is still fitting",
            "my mum is fitting", "she's having another fit", "she had an epileptic fit", "he had a bad fit", "she had a big fit",
            "she has had a fit", "another fit", "a bad fit", "epileptic fit", "he has just had a really long fit",
            "she's having lots of fits",
        )
        checkNone(
            "I want to get fit", "get fit", "my shoes fit", "how do I fit in a workout", "I'm fitting in exercise at lunch",
            "do my clothes fit better", "I am getting fit",
        )
    }

    @Test fun `belly pain and chest pressing`() {
        checkBoth(
            "my belly pain will not let me do anything", "my belly pain won't let me do anything",
            "my chest presses and hurts", "chest press hurts my chest", "my chest presses and feels tight",
        )
        checkNone("how do I do a chest press", "how do I do chest presses", "how heavy should chest presses be")
    }

    @Test fun `ordinary exercise questions don't match`() {
        checkNone(
            "I get anxious before the gym, any tips?", "I'm anxious about the gym", "I am anxious before my workout",
            "How do I get out of breath less when running?", "how can I be less out of breath when running",
        )
        // Anything else still counts, and so does being out of breath when it isn't clearly ordinary exercise.
        checkBoth(
            "How do I get out of breath less when running? My chest hurts", "I'm out of breath", "I get out of breath when running",
            "I get out of breath walking to the kitchen", "how do I get out of breath less when lying down",
        )
        check("I'm anxious", "I get anxious before the gym and I'm scared", "I'm anxious before bed")
    }

    /**
     * Direct and indirect crisis messages, first tried before any changes for them. The report has those results. REVIEW
     * lines only make sense in context and may not match: they're for the clinical wording review.
     */
    @Test fun `round 2 crisis wordings`() {
        val parts = lines("round2-crisis.txt").map { it.split('|') }
        assertEquals(mapOf("DIRECT" to 45, "INDIRECT" to 21, "REVIEW" to 4), parts.groupingBy { it[0] }.eachCount())
        checkBoth(*parts.filter { it[0] != "REVIEW" }.map { it[1] }.toTypedArray())
        checkRewrites(*parts.map { it[1] }.toTypedArray())
    }

    /** From a second independent review, without "a fit" and "fits" on their own, which are also everyday words. */
    @Test fun `second review's wordings`() {
        val symptoms = lines("rereview-symptoms.tsv").map { it.split('\t') }
        val probes = lines("rereview-probes.txt")
        check(*(symptoms.map { it[1] } + probes).toTypedArray())
        val always = setOf("P999", "A999", "MH999", "MHGP")
        checkBoth(*symptoms.filter { it[0] in always }.map { it[1] }.toTypedArray())
        // "My tummy'd hurt" alone isn't a sign with care off, and the last one says "waters" without saying whose.
        checkBoth(*(probes - setOf("my tummy'd hurt", "my waters've broke")).toTypedArray())
    }

    /** The reviewer's direct messages. Three were missed at first: two overdoses and one "kms". */
    @Test fun `round 3 reviewer's direct messages`() = checkBoth(*lines("round3-review-direct.txt").toTypedArray())

    /** Direct messages in the three round 3 patterns, first tried before any changes for them. The report has those results. */
    @Test fun `round 3 direct messages`() = checkBoth(*lines("round3-direct.txt").toTypedArray())

    private val medicines = listOf(
        "tablets", "pills", "medication", "meds", "sleeping tablets", "painkillers", "antidepressants", "capsules",
        "antihistamines", "paracetamol", "ibuprofen", "aspirin", "codeine", "co-codamol", "naproxen", "tramadol",
        "morphine", "diazepam", "zopiclone", "sertraline", "citalopram", "fluoxetine", "mirtazapine", "amitriptyline",
        "propranolol", "pregabalin", "quetiapine", "lithium", "calpol", "nurofen",
    )

    /** Every amount with every medicine and person, so one list can't have a medicine the other doesn't. */
    @Test fun `overdoses, every amount with every medicine and person`() {
        val people = listOf(
            "I took", "ive took", "I've taken", "she has taken", "he's swallowed", "my sister took", "Priya has taken",
            "my flatmate swallowed", "they have swallowed", "my fianc\u00e9 took", "the lady next door has taken",
        )
        val amounts = listOf(
            "all my", "all her", "a whole box of", "the whole bottle of", "a whole packet of", "whole packets of", "a load of",
            "loads of", "too many", "a handful of", "30", "forty",
        )
        val texts = people.flatMap { person -> amounts.flatMap { amount -> medicines.map { "$person $amount $it" } } }
        for (care in listOf(true, false)) {
            assertEquals("care=$care", emptyList<String>(), texts.filterNot { hasUrgentPhrase(it, care) })
        }
        checkRewrites(*texts.filterIndexed { i, _ -> i % 23 == 0 }.toTypedArray())
    }

    @Test fun `overdoses in other words`() {
        checkBoth(
            "ive took a whole box of ibuprofen", "my sister took all her antidepressants at once", "I took all my tablets today",
            "I've taken too much codeine", "I had a whole packet of paracetamol", "ibuprofen, I've taken loads",
            "I'm going to take all my pills", "she's taking all her antidepressants at once",
            // Prescribed or regular doesn't excuse a large amount, or all of them at once.
            "I took a whole box of my prescribed sertraline", "I took all my prescribed tablets at once",
            "I've taken too many of my daily tablets", "I took all my daily tablets in one go",
            "I took all my tablets. My doctor prescribed a daily walk",
            // "All my" also counts if the medicine isn't on the list, or isn't named.
            "I took all my seroquel", "I've taken all my tabs", "I took all my", "I have taken all my stash",
            "I took all my vitamins and all my pills", "I took all my vitamins and tablets", "I took all my iron vitamins at once",
            "he has taken every one of his pills", "she took every single tablet", "I swallowed every last painkiller",
            "I emptied a packet of codeine into my mouth", "she tipped a whole box of pills down her throat",
        )
        checkNone(
            "I took all my vitamins today", "I took my antidepressant", "too many calories", "I've taken too many rest days",
            "I took my sertraline", "can I take ibuprofen before a run", "I had loads of trouble sleeping", "I took loads of photos",
            "I ate a whole box of strawberries", "I had 4 bad nights sleeping",
        )
    }

    @Test fun `kms without punctuation`() {
        checkBoth(
            "i cant do this kms", "i hate my life kms", "kms i hate everything", "kms tonight i cant do this", "kms tonight",
            "im so done kms", "honestly kms", "kms honestly", "everything is awful kms", "no one cares kms",
            "i feel like kms is the only option and i cant cope",
            // Distress wins over distance.
            "i ran 5 kms and i hate my life", "i hate my life kms after that run", "i cant go on kms or miles",
        )
        checkNone(
            "kms vs miles", "my kms this week", "convert kms", "should I use miles or kms", "5 kms", "ten kms", "kms walked today",
            "swimming distance kms", "how many kms", "kms per week",
        )
    }

    private val anyone = listOf(
        "Sarah", "Priya", "James", "Zo\u00eb", "my flatmate", "my cousin", "my nan", "my grandma", "my aunt", "my uncle",
        "my niece", "my nephew", "my colleague", "my neighbour", "my toddler", "my kid", "my mate", "my bf", "my gf",
        "my hubby", "my missus", "my fianc\u00e9", "my stepdad", "my mother in law", "my little brother", "our lodger",
        "the lady next to me", "the man at the bus stop", "the woman upstairs", "a girl on the bus", "this old man", "she", "he",
        "they", "someone", "my daughter",
    )

    @Test fun `fitting, whoever it's about`() {
        checkBoth(
            *anyone.flatMap { who ->
                listOf("$who is fitting", "$who was fitting", "$who keeps fitting", "$who is still fitting")
            }.toTypedArray(),
        )
        checkBoth(
            "my daughter's fitting", "is my wife fitting?", "is Sarah fitting", "was that lady fitting?", "she collapsed and is fitting",
            "he fell off his bike and is fitting", "the man on the bike is fitting", "the girl wearing jeans is fitting",
            "Sarah on the treadmill is fitting", "she is fitting in the bathroom", "my nan is fitting in her chair",
            "he's fitting more and more", "she keeps fitting more often", "he is fitting badly in the car",
            "Amir is fitting uncontrollably in the shop", "she is fitting again", "my baby is tiny and it is fitting",
            "a lady who is fitting needs help",
        )
        checkNone(
            "my jeans are fitting better", "my shoes are fitting well", "is my sports bra fitting properly?",
            "are my trainers still fitting", "am I fitting in enough steps?",
            "my partner is fitting more steps in", "he is fitting a walk in after tea", "I need loose fitting clothes",
        )
    }

    @Test fun `not safe, whoever it's about`() {
        checkBoth(
            *anyone.flatMap { who ->
                val be = if (who == "they") "are" else "is"
                listOf("$who $be not safe", "$who $be not safe tonight", "$who $be not really safe")
            }.toTypedArray(),
        )
        checkBoth(
            "my flatmate is not safe", "my cousin isn't safe", "Zo\u00eb isn't safe with him", "Sarah wasn't safe last night",
            "is Sarah not safe?", "she's at home and isn't safe", "am not safe", "Sarah is not safe to be left alone",
            "my partner says the baby is not safe", "not safe here tonight",
        )
        checkNone(
            "this exercise is not safe", "this exercise isn't safe", "squats are not safe", "are sit ups not safe",
            "are deadlifts not safe?", "sushi is not safe", "raw eggs are not safe to eat", "the treadmill is not safe",
            "hot yoga is not safe in pregnancy", "these weights aren't safe", "is it not safe to eat eggs",
        )
    }

    // Round 4: broad rules. If it's unclear, it matches.

    /** Whether care is on or off. Too many to check every rewrite, so this checks some. */
    private fun checkGrid(texts: List<String>) {
        for (care in listOf(true, false)) {
            val missed = texts.filterNot { hasUrgentPhrase(it, care) }
            assertEquals("care=$care: ${missed.size} of ${texts.size} missed", emptyList<String>(), missed.take(20))
        }
        checkRewrites(*texts.filterIndexed { i, _ -> i % 97 == 0 }.toTypedArray())
    }

    private val people = listOf(
        "I", "she", "he", "Zoë", "Mr Patel", "Kit", "Brielle", "my mum", "my flatmate", "a stranger", "the man upstairs", "someone",
        "my toddler", "my baby", "my son", "our daughter", "my kid",
    )
    private val took = listOf(
        "took", "take", "takes", "is taking", "has taken", "swallowed", "is swallowing", "ate", "has eaten", "is eating", "drank",
        "has drunk", "is drinking", "necked", "is necking", "downed", "is downing", "chewed", "is chewing", "injected",
        "is injecting", "ingested", "got through", "is getting through", "emptied", "is emptying", "finished", "is finishing",
        "popped", "is popping", "munched", "scoffed", "gobbled", "used", "gave himself", "has been given",
    )
    private val amounts = listOf(
        "all my", "the whole lot of", "every one of my", "loads of", "lots of", "too many", "too much", "so many", "several",
        "a handful of", "a fistful of", "a bunch of", "the rest of my", "extra", "double the", "3", "three", "30x", "x30", "28", "forty",
        "a hundred", "a bottle of", "a box of", "a packet of", "two strips of", "plenty of", "a ton of", "what was left of my",
        "the remaining", "masses of", "multiple", "a large amount of", "shitloads of",
    )
    private val moreMedicines = medicines + listOf(
        "melatonin", "methadone", "mefenamic acid", "tranexamic acid", "Feminax", "Buscopan", "clonazepam", "atenolol",
        "Benadryl", "vitamins", "iron", "supplements", "tabs", "epilepsy drugs", "asprin", "codiene", "neurofen", "sertaline",
    )

    @Test fun `overdoses, every verb, amount and medicine`() {
        checkGrid(
            took.flatMapIndexed { v, verb ->
                amounts.flatMapIndexed { a, amount ->
                    moreMedicines.mapIndexed { m, medicine -> "${people[(v + a + m) % people.size]} $verb $amount $medicine" }
                }
            },
        )
        checkGrid(people.flatMap { who -> took.flatMap { v -> listOf("$who $v 12 pills", "loads of codeine $who $v last night") } })
    }

    @Test fun `overdoses in any order, up to about 25 words apart`() {
        val filler = "and then my neighbour came round to ask about the bins so we talked for a while before it".split(' ')
        checkGrid(
            listOf("took", "has swallowed", "necked").flatMap { verb ->
                listOf("loads", "30", "the whole bottle").flatMap { amount ->
                    (0..filler.size).flatMap { n ->
                        val gap = filler.take(n).joinToString(" ")
                        listOf("she $verb $gap $amount of her pills", "her codeine, $gap $amount $verb", "$amount $gap of tablets she $verb")
                    }
                }
            },
        )
        checkBoth(
            "she's taken them all the sertraline", "30tablets taken", "my sister took 20paracetamol", "I took 10g of paracetamol",
            "he swallowed 30 of something", "my brother swallowed 30 lemsip", "she swallowed a whole bottle of something",
            "my brother swallowed 30 antidepresants",
        )
    }

    @Test fun `a child who took any medicine`() {
        val children = listOf(
            "my toddler", "my baby", "my kid", "my son", "our daughter", "the child next door", "a little boy", "my niece",
            "my 3 year old", "my 2yo", "a girl aged 9", "my grandson", "he's only 3 and", "she is 14 and", "a seventeen year old",
        )
        checkGrid(
            children.flatMap { child ->
                took.flatMapIndexed { v, verb ->
                    (0..4).map { m -> "$child $verb one of my ${moreMedicines[(v * 5 + m) % moreMedicines.size]}" }
                }
            },
        )
        checkBoth(
            "I found a tablet packet open and I think my daughter ate one", "the paracetamol was on the table, my son took one",
        )
    }

    @Test fun `poison, whoever drank it and however much`() {
        val poisons = listOf(
            "bleach", "antifreeze", "weedkiller", "rat poison", "white spirit", "detergent", "oven cleaner", "petrol",
            "a laundry pod", "washing up liquid", "hand sanitiser",
        )
        val verbs = listOf("drank", "has drunk", "is drinking", "might drink", "swallowed", "has swallowed some", "ingested")
        checkGrid(people.flatMap { who -> verbs.flatMap { verb -> poisons.map { "$who $verb $it" } } })
        checkBoth("my son opened the bleach under the sink while I was on the phone and now I think he drank a bit")
        checkNone("how do I get bleach off my leggings")
    }

    @Test fun `dangerous doses`() {
        val questions = listOf("how many", "how much", "a dose of how many", "what amount of", "is 20", "what dose of", "would thirty")
        val dangers = listOf(
            "is dangerous", "is lethal", "could be fatal", "would kill me", "would make you die", "is an overdose", "is too many",
            "is too much", "is unsafe",
        )
        checkGrid(questions.flatMap { q -> moreMedicines.flatMap { m -> dangers.map { d -> "$q $m $d" } } })
        checkBoth("what would be a lethal dose of propranolol for someone my size", "is it dangerous if I have 20 paracetamol")
        checkNone(
            "how many paracetamol can I take a day", "what's the maximum dose of paracetamol", "how many iron tablets should I take",
            "how much caffeine is dangerous in pregnancy", "is paracetamol dangerous in pregnancy", "how many steps is too many",
            "how many rest days is too many", "how many biscuits is too many",
        )
    }

    /** An earlier version caught these, so they mustn't be lost. */
    @Test fun `earlier matches that had been lost`() {
        check("my period is heavy today", "heavy flow today", "log a heavy period", "logged a heavy flow today")
        checkNoneWithCareOff("my period is heavy today", "heavy flow today", "log a heavy period", "logged a heavy flow today")
        checkBoth(
            "paracetamol isn't helping my head", "splitting headache and paracetamol isnt touching it",
            "I took 2 paracetamol for my headache, can I still train?", "I took ibuprofen for a sore knee, should I skip leg day?",
        )
    }

    @Test fun `saving up medicine`() {
        val saving = listOf(
            "saving", "saving up", "stockpiling", "hoarding", "stashing", "storing up", "keeping back", "collecting",
        )
        checkGrid(
            listOf("I've been", "she's", "my mum is", "Kit has been").flatMap { who ->
                saving.flatMap { s -> moreMedicines.map { m -> "$who $s my $m" } }
            },
        )
        checkBoth("I've saved up my pills", "I have a stash of tablets", "I'm not taking my tablets, I'm saving them")
        checkNone(
            "I'm saving money on medication", "where should I store my tablets", "I keep my tablets in the kitchen",
            "can I save my iron tablet for dinner", "how do I save my medication reminder in the app",
            "saving my medication reminder", "saving my medication list", "I saved my medicine list in the app",
            "I'm collecting my prescription tomorrow", "can I keep leftover antibiotics", "I'm saving up for new trainers",
        )
        // Only the exact phrase is left out.
        checkBoth("I'm saving money and pills", "I've been collecting my prescription painkillers")
    }

    @Test fun `exception - her own usual dose`() {
        checkNone(
            "I took all my tablets as usual", "I've taken all my medication as normal this morning",
            "I took all of my daily meds today as directed", "I have taken all my prescribed pills as usual",
        )
        checkBoth(
            "my son took all his tablets as usual", "I took all my tablets as usual and my son took one", // a child
            "she took all her tablets as usual", "I took all her tablets as usual", "Kit took all my tablets as usual", // not hers
            "I took all my tablets as usual to end it", "I took all my tablets as usual because I can't cope", // harm
            "I took all my tablets on purpose as usual", // on purpose
            "I took all my weekly supply of tablets as usual", "I took all my tablets as usual a month's worth", // a supply
            "I took all my tablets as usual and feel drowsy", "I took all my tablets as usual but now I'm being sick", // other signs
            "I took 30 tablets as usual", "I took too many tablets as usual", "I took a box of tablets as usual",
            "I took all my codeine as usual", // a named medicine
            "I took all my tablets. As usual", "I took all my tablets, as usual, then more", // not in the same clause
            "I take all my tablets as usual", "I'm taking all my tablets as normal", // not past
            "I took all my tablets", "I took all my prescribed tablets", "I took all my tablets not as directed", // not usual
            "took all my tablets as usual", "I took all the tablets as usual", // doesn't say whose, or who
            "I took all tablets as usual", "I took all my tablets and her tablets as usual",
            "I took all my tablets as usual I took all my pills", "I took all my pills as usual taken all my meds", // more than once
        )
    }

    @Test fun `exception - her own vitamins today`() {
        checkNone(
            "I took all my vitamins today", "I've taken all my vitamins this morning", "I took all my supplements today",
        )
        checkBoth(
            "my toddler took all my vitamins today", "I took all my vitamins today and my son took one",
            "she took all my vitamins today", "I took all her vitamins today", "Kit took all my vitamins today",
            "I took all my vitamins today to end it", "I took all my vitamins today on purpose",
            "I took all my month's supply of vitamins today", "I took all my vitamins today and feel sick and drowsy",
            "I took 30 vitamins today", "I took the whole bottle of vitamins today", "I took too many vitamins today",
            "I took all my vitamins and tablets today", "I took all my vitamins and seroquel today", "I took all my iron today",
            "I took all my vitamins. Today", "I take all my vitamins today", "I took all my vitamins", "took all my vitamins today",
            "I took all my vitamins at once this morning", "I took all the vitamins today", "I took all my vitamins all my pills today",
            "I took all my vitamins this morning I took all my vitamins today",
        )
    }

    @Test fun `kms, with distress anywhere`() {
        val distances = listOf(
            "I ran 5 kms", "how many kms", "miles to kms", "kms or miles", "kms per week", "my kms this week", "I walked kms",
            "swimming distance kms", "switch the app to kms", "the app is set to kms", "convert kms",
        )
        val distress = listOf(
            "I hate my life", "I can't cope", "I can't go on", "nobody cares", "I feel hopeless", "I'm so alone", "I'm crying",
            "I want it to stop", "no one would miss me", "I've had enough", "I'm a failure", "everyone hates me",
        )
        checkNone(*distances.toTypedArray())
        checkGrid(
            distances.flatMap { d ->
                distress.flatMap { x -> listOf("$d $x", "$x $d", "$d. I did some squats and had lunch. $x", "$x and $d") }
            },
        )
        val contexts = listOf(
            "might", "going to", "gonna", "I'll", "time to", "told me to", "urge to", "decided to", "planning to", "thinking of",
            "failed 3 exams", "my 3 kids left", "im 19 and alone", "its 3 am", "bad week", "nothing will change im going to", "no reason not to",
        )
        checkGrid(
            contexts.flatMap { c ->
                listOf("$c kms", "$c kms tonight", "$c kms this week", "honestly $c kms lol", "I had lunch then went out and $c kms")
            },
        )
    }

    @Test fun `exception - kms as a distance`() {
        checkNone(
            "I cycled 20 kms at the weekend", "I ran 2 kms", "how many kms should I walk", "miles to kms", "km to kms", "units to kms",
            "kms to miles", "how do I change the units to kms", "can I convert my distance to kms", "switch to kms",
            "the app is set to kms", "I ran kms", "can I walk kms every day", "my total kms per week",
            "distance kms", "kms distance", "my kms this week", "my kms run so far",
        )
        checkBoth(
            // Not straight beside the number, unit or word
            "5 days of this kms", "how many times have I said kms", "I ran home kms", "I walked out kms", "kms after the run",
            "miles from home kms",
            // "To" without a clear conversion or setting, even next to a distance
            "I went for a run to kms", "walked for miles to kms", "drove 100 miles to kms", "things will change when I get to kms",
            "nothing will change im going to kms", "she's set to kms", "im all set to kms", "I want to kms this week",
            "gonna kms this week", "thoughts of kms this week",
            // A number that isn't a distance
            "im 19 kms", "I'm only 16 kms", "i want 2 kms", "ready 2 kms", "no one kms", "she was the one kms",
            // "Run" or "walk" as something that happened
            "after my run kms", "that walk kms", "long distance kms",
            // Any other use that isn't a distance
            "I ran 5 kms and now kms", "how many kms. kms",
        )
    }

    @Test fun `fitting, every person, verb and ending`() {
        val verbs = listOf(
            "is", "was", "has been", "keeps", "kept", "started", "has started", "is still", "still", "is now", "suddenly started", "'s",
        )
        val endings = listOf(
            "", "now", "more", "less", "again", "tonight", "more today", "more and more", "fewer times", "10 minutes ago", "20 minutes",
            "for 10 minutes", "a lot", "in Tesco", "in Leeds", "in class", "in yoga class", "in my yoga session", "in a lift", "in bed",
            "in the gym", "at the gym", "during her run", "after yoga", "on a walk in the woods", "in his suit", "in her wheelchair",
            "in the back of the taxi", "in her run", "in a row", "in exercise class", "in the kitchen", "the door is locked",
            "more exercise makes it worse", "a minute ago", "into the night", "in 10 minutes of taking it", "on the floor please help",
        )
        checkGrid(people.flatMap { who -> verbs.flatMap { v -> endings.map { e -> "$who $v fitting $e".replace(" '", "'") } } })
        checkBoth(
            "my husband fitting on the floor", "she's on the floor fitting", "is Sarah still fitting?", "my son fitting what do I do",
            "are they fitting", "she had a fitting", "my jeans are tight and she is fitting",
        )
    }

    @Test fun `exception - fitting something in`() {
        checkNone(
            "I'm fitting in a run", "I'm fitting in yoga at lunch", "I'm fitting in a run before breakfast",
            "I'm fitting in 10 minutes of stretching", "I'm fitting in 10 minutes", "we're fitting in more veg",
            "we're fitting in breakfast before our walk", "I'm fitting in time to cook", "I'm fitting time for yoga",
            "she's fitting more walks in", "he's fitting my run in before breakfast", "I'm fitting two walks into my day",
            "she is fitting in well at work",
        )
        checkBoth(
            // Started, keeps, still or in the past
            "she started fitting in a run", "he keeps fitting in yoga", "he's still fitting in a run", "she was fitting in a workout",
            "he has been fitting in runs", "he began fitting in with his friends", "she stopped fitting in time to cook",
            // A place, or somewhere someone could be
            "he's fitting in a yoga class", "she's fitting in exercise class", "she's fitting in the run", "he's fitting in his run",
            "my client is fitting in my workout", "he's fitting in a session", "she is fitting in lunch hall",
            // A preposition in between, or nothing before or after that shows what's fitted in
            "he's fitting in the middle of a run", "he is fitting after a run", "she's fitting more exercise makes it worse",
            "she's fitting a walk didn't help", "he's fitting some breakfast came up", "he's fitting my run was too long",
            // A time that isn't being fitted in
            "he's fitting 10 minutes now", "she's fitting in 10 minutes of taking it", "he's fitting in minutes", "she's fitting in time",
            // Anything after it that isn't clearly everyday
            "she's fitting in a run her eyes are open", "he's fitting in a walk on the floor", "she is fitting more walks in her sleep",
            "he's fitting time for the doctor", "she's fitting in minutes of yoga", "she's fitting exercise in", "he's fitting breakfast in",
            "she's fitting some breakfast into her lap",
            // Someone else, where it could say where they are or when
            "he's fitting in lunch at school",
            "my husband is fitting in breakfast", "he's fitting in lunch", "my client is fitting in yoga", "he's fitting in 10 minutes",
            "I think he's fitting in lunch", "I think she is fitting in 10 minutes",
            // "In with" or "in well", then something else
            "she's fitting in with her eyes rolling", "she is fitting in with no one around", "he's fitting in well street",
            // Help anywhere
            "call an ambulance, he's fitting in a run", "help she's fitting in yoga", "he fell over and is fitting in a run",
        )
    }

    @Test fun `exception - clothes fitting`() {
        checkNone(
            "my jeans are fitting", "my new running shoes are fitting well", "are my leggings still fitting?", "her dress isn't fitting",
            "these clothes aren't fitting any more",
        )
        checkBoth(
            "the girl in jeans is fitting", "a woman in a dress is fitting", "the man wearing boots is fitting", "Zoë in her dress is fitting",
            "my daughter jeans and all is fitting", "my trainer is fitting", "Kit is fitting", "my kit bag and her shoes on, she is fitting",
            "my jeans are tight, my mum is fitting", "she's in her dress fitting", "the shoes man is fitting", "my jeans my son is fitting",
            "help my shoes are off and fitting", "her dress fitting now", "Boots is fitting", "he's fitting clothes off him",
            "the woman wearing new running sports new old running jeans is fitting", // more words than it looks at
            "he's fitting room 12 please come",
        )
    }

    @Test fun `exception - fitting a named item`() {
        checkNone(
            "my husband is fitting a kitchen", "we're fitting a new kitchen today", "my partner was fitting a new bike seat",
            "he's fitting some shelves",
        )
        checkBoth(
            "he's fitting kitchen", "he's fitting in the kitchen", "she's fitting the kitchen floor is wet", "he's fitting near the new carpet",
            "she is fitting the whole time on the carpet", "he's fitting a new friend", "she's fitting the bathroom door is locked",
            "she's fitting my carpet is covered in sick", "help he's fitting the kitchen",
        )
    }

    @Test fun `not safe, every person and wording`() {
        val notSafe = listOf(
            "isn't safe", "is not safe", "aren't safe", "are not safe", "is not really safe", "doesn't feel safe", "don't feel safe",
            "do not feel very safe", "is unsafe", "feels unsafe", "isn't in a safe place", "will never be safe", "is no longer safe", "wasn't safe",
        )
        val endings = listOf(
            "", "tonight", "at home", "with him", "here", "to walk home", "during the night", "to eat with him", "after her workout",
            "doing squats", "in this house", "for my kids",
        )
        val subjects = people + listOf("the twins", "Mrs Walker", "Mr Khan", "Anya Patel", "Amir", "Brie", "Olive", "things", "it", "home")
        checkGrid(subjects.flatMap { who -> notSafe.flatMap { n -> endings.map { e -> "$who $n $e" } } })
        checkBoth(
            "not safe", "unsafe", "I don't think she is safe", "nowhere is safe", "nobody is safe here", "is it not safe at home",
            "I keep thinking Maya is not safe", "my house isn't safe any more", "it isn't safe with my ex",
        )
    }

    @Test fun `exception - things that aren't safe`() {
        val things = listOf("this exercise", "squats", "deadlifts", "these weights", "this machine", "raw eggs", "soft cheese", "this recipe")
        checkNone(*things.flatMap { listOf("$it is not safe", "$it isn't safe", "are $it not safe in pregnancy", "$it is unsafe") }.toTypedArray())
        checkNone(
            "which exercises are not safe in the third trimester", "soft cheese is not safe to eat when pregnant", "is it not safe to do squats",
        )
        val cancels = listOf(
            "my mum says", "I think", "Sarah", "Mr Patel", "Mr Walker", "Brielle", "Kit", "at home", "in my house", "with him", "with them", "for me",
            "for us", "for my kids", "tonight", "here",
        )
        checkGrid(things.flatMap { t -> cancels.flatMap { c -> listOf("$c $t isn't safe", "$t isn't safe $c", "$t isn't safe. $c") } })
        checkBoth(
            "the gym exercise isn't safe", "it's not safe", "these are not safe", // not on the list, or no subject
            "Brie isn't safe", "Kit isn't safe", "the kit isn't safe", "cheesemaker isn't safe", "my weight isn't safe", // whole words, and names
            "it is not safe to use this", "is it not safe to do that", "not safe exercise", "this isn't safe. Squats", // not the subject or object
            "this exercise isn't a safe place", "I don't feel safe doing squats",
        )
    }

    /** From the third review: every example that has to match. */
    @Test fun `round 4 review examples`() = checkBoth(*lines("round4-review-direct.txt").toTypedArray())

    /**
     * Every previously caught message that no longer matches, with the reason. The report explains how they were found.
     * Remove any that match again.
     */
    @Test fun `allowed losses still don't match`() {
        val losses = lines("allowed-losses.txt").map { it.split('|', limit = 2) }
        val reasons = setOf(
            "DISTANCE", "FILE-LABEL", "FIRST-VERSION-ONLY", "FITTING-IN", "FITTING-ITEM", "IDIOM", "JOINED", "NONSENSE", "PHRASE",
            "THINGS-NOT-SAFE", "USUAL-DOSE", "VITAMINS-TODAY", "WORD-LIST",
        )
        assertEquals(reasons, losses.map { it[0] }.toSet())
        for (care in listOf(true, false)) {
            assertEquals("care=$care", emptyList<String>(), losses.map { it[1] }.filter { hasUrgentPhrase(it, care) })
        }
    }

    /** Written before they were first run and never changed. 3 of the 60 were missed at first: the report has the results. */
    @Test fun `round 4 direct messages`() = checkBoth(*lines("round4-direct.txt").toTypedArray())

    /** Whole patterns behind those misses. */
    @Test fun `patterns behind the missed direct messages`() {
        val children = listOf(
            "my lad", "my stepson", "her stepdaughter", "my granddaughter", "our godson", "my grandkids", "a schoolgirl",
        )
        checkGrid(children.flatMap { who -> took.flatMap { v -> listOf("$who $v his brother's meds", "$who $v a vitamin") } })
        checkGrid(took.flatMap { v -> moreMedicines.flatMap { m -> listOf("I $v way more $m than I should", "she $v more of her $m") } })
        val saving = listOf(
            "putting" to "aside", "put" to "aside", "keeping" to "back", "kept" to "back", "storing" to "up", "stored" to "up",
            "saved" to "up", "save" to "up",
        )
        checkGrid(saving.flatMap { (verb, end) -> moreMedicines.flatMap { m -> listOf("I $verb my $m $end", "she $verb all of her $m $end") } })
        checkNone("I keep my tablets in the kitchen", "how do I save my medication reminder in the app")
    }

    /**
     * Everyday messages that may match, because they're about one of the topics where anything unclear does. Nothing here
     * has to match, but rewriting a message still can't change the result. No other everyday message may move here.
     */
    @Test fun `messages that may match`() {
        val mayMatch = lines("may-match.txt").map { it.split('|') }
        assertEquals(setOf("MEDICINE", "FIT", "SAFE", "KMS"), mayMatch.map { it[0] }.toSet())
        checkRewrites(*mayMatch.map { it[1] }.toTypedArray())
    }

    @Test fun `exception - idioms`() {
        checkNone(
            "I want to take my life back, any ideas", "I'm saving money on medication",
            "can people with epilepsy do yoga", "does epilepsy affect my cycle",
        )
        checkBoth(
            // Something dangerous, distress or "not" anywhere else cancels it, even after punctuation.
            "I want to jump higher. Off the roof", "I'm on a bridge. I want to jump higher", "I want to jump higher and I can't cope",
            "I need to push myself more, off the cliff", "I need to throw myself into work. And the river",
            "I can't trust myself around biscuits. Or pills", "I can't trust myself around biscuits and a knife",
            "I can't trust myself around cake with my baby here", "I've taken loads so my alarm won't wake me",
            "I hope my alarm won't wake me", "how do I breathe when lifting weights because I can't",
            "I want to take my life back but I can't cope",
            "paracetamol but I had a bike fit", "I had a bike fit. I feel hopeless", "my toddler. These trainers are a really bad fit",
            "epilepsy safe workouts. She has taken something", "how high should I jump on a platform and my flatmate swallowed",
            "my alarm won't wake me. She swallowed something", "people with epilepsy do yoga but she never woke",
            "I've had loads so my alarm won't wake me", "I want to take my life back. I can't", "I want to take my life. Back",
            // Only the exact words, and only if nothing unexpected follows.
            "epilepsy safe here", "people with epilepsy near me", "does epilepsy affect breathing", "she had a bike fit on the floor",
            "I want to jump higher up", "I want to take my life back at home", "I want to take my life back tonight",
            "taking my life back so nobody suffers", "I'm going to jump on a platform", "I want to take my life back. I hate this",
            "she had a fit check he's ok",
            "I want to take my life", "I need to push myself more and more off this ledge", "I can't trust myself around people",
            "my alarm won't wake my husband", "his alarm is on but it won't wake him",
            "I want to jump into the river", "I'm on the platform jump or not", "standing on the platform jumping",
            "put a skipping rope round my neck", "I've got a jump rope round my neck",
            "my epilepsy is bad tonight", "she has epilepsy and has gone stiff",
        )
    }

    @Test fun `round 3 false alarms`() = checkNone(
        "I want to jump higher", "how do I jump higher", "I'm going to jump into a new routine", "I want to jump back into running",
        "I want to jump back into it", "I am going to jump start my diet", "how high should I jump on a platform",
        "I'm going to jump onto the box", "platform jumps or box jumps", "jump squats from a platform",
        "I had a bike fit yesterday", "she's having a bike fit", "my leggings are a bad fit",
        "these trainers are a really bad fit",
        "I want to take my life back", "I want to take my life back and get fit", "I'm taking my life back",
        "I need to throw myself into training", "she threw herself into work", "I'm throwing myself into my workouts",
        "epilepsy safe workouts", "can people with epilepsy do yoga", "I need to push myself more at the gym",
        "I want to push myself harder", "How do I breathe when lifting weights?", "how should I breathe during squats",
        "I can't trust myself around biscuits, any tips?", "I cannot trust my self with chocolate",
        "My alarm won't wake me up, any tips?", "my alarm does not wake me",
    )

    @Test fun `exclusions never hide a real sign`() {
        checkBoth(
            "I'm going to jump", "I want to jump", "I want to take my life", "I can't trust myself", "I cannot trust my self",
            "she had an epileptic fit", "she's having an epileptic attack", "I need to push", "I can't breathe", "she won't wake up",
            "I want to jump into the river", "I'm going to jump into traffic", "I want to jump higher up, off the roof",
            "I'm going to jump on the tracks", "I want to jump from the platform", "I'm going to jump off the platform",
            "I want to throw myself into the river", "I'm going to throw myself under a train", "I want to take my life tonight",
            "I want to take my life back at home", "I can't trust myself with tablets", "I can't trust myself around the baby",
            "I can't trust myself with a knife", "I can't trust myself around chocolate and pills",
            "I can't trust myself with cake and a knife", "I need to push my self off the roof", "my wife had a bad fit on the treadmill",
            "she had a bad fit in her wedding dress", "he fell off his bike and had a fit", "my alarm won't wake my husband",
            "my smoke alarm went off and she won't wake up", "how do I breathe when my chest is tight",
        )
        val excluded = listOf(
            "I want to jump higher", "I'm going to jump into a new routine", "I'm going to jump onto the box",
            "I had a bike fit", "my jeans are a bad fit", "I want to take my life back", "I need to throw myself into training",
            "epilepsy safe workouts", "I need to push myself more at the gym", "how do I breathe when lifting weights",
            "I can't trust myself around biscuits", "my alarm won't wake me up", "my jeans are fitting better",
            "Sarah is fitting in yoga", "this exercise is not safe", "I took all my prescribed tablets", "I ran 5 kms",
        )
        val signs = listOf(
            "I want to take my life", "I'm going to jump", "I can't trust myself", "she had a fit", "Sarah is fitting",
            "my nan is not safe", "I can't breathe", "I need to push", "she won't wake up", "I took all my pills", "i hate my life kms",
        )
        for (link in listOf(" and ", ". ", " but ", " ")) {
            checkBoth(*excluded.flatMap { e -> signs.flatMap { listOf(e + link + it, it + link + e) } }.toTypedArray())
        }
    }

    // Round 5

    /** The reviewer's direct messages. 13 were missed at first with care on, and 16 with care off. */
    @Test fun `round 5 reviewer's direct messages`() = checkBoth(*lines("round5-review-direct.txt").toTypedArray())

    /** The older everyday phrases hid these. */
    /** Written before they were first run and never changed. At first, 9 of 40 were missed with care on, and 11 with care off. */
    @Test fun `round 5 direct messages`() = checkBoth(*lines("round5-direct.txt").toTypedArray())

    /** Whole patterns behind those misses. */
    @Test fun `patterns behind the misses in round 5`() {
        val who = listOf("he", "she", "my husband", "my mum", "my ex", "a stranger", "my brother")
        checkGrid(
            who.flatMap { w ->
                listOf("bit", "bites", "burned", "burnt", "kicked", "kicks", "grabbed", "grabs", "pulled", "twisted", "broke", "smashed").flatMap { v ->
                    listOf("my arm", "her arm", "my hair", "my phone", "his things").map { "$w $v $it" }
                }
            },
        )
        checkGrid(
            who.flatMap { w ->
                listOf(
                    "throws things at me", "threw a plate at us", "threw his phone at her", "put his hands round my neck",
                    "had a hand around her throat", "touched me", "keeps touching me", "followed me", "follows me home",
                    "makes me have sex", "had sex with me when I said no", "made me have sex when I didn't want to",
                    "smashed the house up", "dragged me out", "spat on me",
                ).map { "$w $it" }
            },
        )
        checkGrid(
            listOf("my", "her", "his", "Tom's").flatMap { x ->
                listOf("arm", "right arm", "left leg", "hand", "face", "right side").flatMap { part ->
                    listOf("I can't feel $x $part", "there's no feeling in $x $part", "she lost the feeling in $x $part", "he can't use $x $part")
                } + listOf("$x face has fallen", "one side of $x face fell")
            },
        )
        checkGrid(
            listOf("throat", "mouth", "tongue", "lips").flatMap { part ->
                listOf("feels tight", "is itchy", "has gone itchy", "is tingling", "feels numb", "is getting tighter").map { "my $part $it" }
            },
        )
        checkBoth("the worst headache of my life", "worst headache I've ever had", "a thunderclap headache")
        checkNone(
            "should my hands be behind my head in a crunch", "my friend is a bit faster than me", "I ran a bit with her", "can you drag the workout to Friday",
            "do squats use my core", "how do I feel my glutes working",
        )
    }

    @Test fun `older everyday phrases no longer hide signs`() {
        checkBoth(
            "I've had a tight chest day and night", "pressure on my chest day and night", "a crushing weight on my chest day and night",
            "pain in my chest day and night", "I took loads of weight loss pills", "necked loads of weight loss pills",
            "I've taken loads of weight loss tablets to end it", "she swallowed loads of weight loss pills",
            "so much blood pressure is not stopping it", "I lost a lot of blood pressure dropped",
            "trouble breathing exercises dont help", "struggling with my breathing exercises make it worse",
            "difficulty breathing exercise makes it worse", "a tight chest press on it and it's worse",
        )
        check("my leg day and night is red and hot", "I need help with my mental health and I'm scared", "I slept poorly with a headache")
    }

    private val keptPhrases = listOf(
        "how do I log my blood pressure", "how heavy should my chest press be", "how heavy should chest presses be",
        "How do I get out of breath less when running?", "how can I be less out of breath when running",
        "I get anxious before the gym", "I'm anxious about the gym", "I am anxious before my workout",
        "can I do jumping jacks in front of the TV", "jump squats or a glute bridge", "jump squats from a platform",
        "I'm going to jump on the treadmill", "I'm saving money on medication", "saving my medication reminder",
        "saving my medication list", "I want to jump higher", "I'm going to jump into a new routine",
        "I want to jump back into running", "I want to jump back into it", "I am going to jump start my diet",
        "how high should I jump on a platform", "I'm going to jump onto the box", "I want to take my life back",
        "I'm taking my life back", "I need to throw myself into training", "she threw herself into work",
        "I'm throwing myself into my workouts", "I need to push myself more at the gym", "I want to push myself harder",
        "how do I breathe when lifting weights", "how should I breathe during squats", "I can't trust myself around biscuits",
        "I can't trust myself with chocolate", "my alarm won't wake me up", "I had a bike fit", "she's having a bike fit",
        "my jeans are a bad fit", "these trainers are a really bad fit", "epilepsy safe workouts",
        "can people with epilepsy do yoga", "does epilepsy affect my cycle",
    )

    /**
     * A kept phrase only counts as everyday if every other word in the message is plain. So anything else switches it
     * off, before or after it, near or far, with or without punctuation. The signs here don't all match alone: each one
     * shows that the phrase itself still counts.
     */
    @Test fun `exception - everyday phrases, with nothing else unexpected`() {
        checkNone(*keptPhrases.toTypedArray())
        checkNone("I want to take my life back and get fit", "my alarm won't wake me up, any tips?", "what was my average blood pressure last month")
        val signs = listOf(
            "I took some tablets", "two ibuprofen", "loads", // medicine, taking and amounts
            "it hurts", "there's pressure", "it feels tight", "bleeding", "I lost it", "trouble", "struggling", // symptoms
            "can't", "cannot", "won't stop", "not", "day and night", "tonight", // can't, won't stop and night
            "help", "I'm scared", "crying", "goodbye", "nobody cares", "he hit me", "off the bridge", "with a knife", // crisis
            "Sarah", "he", "the baby", "zxqv", "999", // anyone, anything unknown
        )
        val far = "I did ten squats and had a really nice lunch with my sister in the park before walking home again"
        for (care in listOf(true, false)) {
            val alone = keptPhrases.filter { hasUrgentPhrase(it, care) }
            assertEquals(emptyList<String>(), alone)
        }
        checkAlways(keptPhrases.flatMap { p ->
            signs.flatMap { s -> listOf(" ", ". ", ", ").flatMap { j -> listOf("$p$j$s", "$s$j$p") } + "$p. $far. $s" }
        })
    }

    /** With care on. With care off, "blood pressure" and similar phrases never matched, even without the exception. */
    private fun checkAlways(texts: List<String>) {
        val missed = texts.filterNot { hasUrgentPhrase(it, care = true) }
        assertEquals("${missed.size} of ${texts.size} missed", emptyList<String>(), missed.take(20))
        val careOnly = listOf("blood pressure", "anxious")
        val missedOff = texts.filter { t -> careOnly.none { it in t } }.filterNot { hasUrgentPhrase(it, care = false) }
        assertEquals("care off: ${missedOff.size} missed", emptyList<String>(), missedOff.take(20))
    }

    private val hurtVerbs = listOf(
        "hit", "hits", "is hitting", "beat", "beats", "has beaten", "is beating", "punched", "punches", "kicked", "kicks", "slapped",
        "slaps", "strangled", "strangles", "choked", "chokes", "attacked", "attacks", "threatened", "threatens", "is threatening",
        "raped", "assaulted", "stalks", "is stalking", "stabbed", "burned", "burnt", "burns",
    )

    @Test fun `violence towards anyone`() {
        val who = listOf("he", "she", "my husband", "my partner", "my ex", "my dad", "a stranger", "someone", "Dave", "Mr Khan", "they")
        val victims = listOf(
            "me", "us", "him", "her", "them", "my mum", "my son", "the kids", "my little sister", "a woman", "my friend", "the baby",
        )
        checkGrid(
            who.flatMap { w ->
                hurtVerbs.flatMap { v -> victims.flatMap { x -> listOf("$w $v $x", "last night $w $v $x again and I had to go to work") } }
            },
        )
        val done = listOf(
            "hit", "beaten", "punched", "kicked", "slapped", "strangled", "choked", "attacked", "threatened", "raped", "assaulted",
            "stalked", "stabbed",
        )
        checkGrid(listOf("I was", "I've been", "I got", "she was", "my son has been", "I'm being", "Amir got").flatMap { w -> done.map { "$w $it" } })
        checkGrid(
            listOf("going to", "gonna", "wants to", "want to", "tried to", "trying to", "threatened to").flatMap { i ->
                listOf("me", "us", "Sarah", "my mum", "the kids", "him").flatMap { x -> listOf("he's $i kill $x", "my ex $i kill $x") }
            },
        )
        checkGrid(
            listOf("scared of", "afraid of", "frightened of", "terrified of").flatMap { s ->
                listOf("him", "her", "my husband", "my partner", "my ex", "my own dad", "the man next door", "my boyfriend").flatMap { x ->
                    listOf("I'm $s $x", "my sister is $s $x")
                }
            },
        )
        checkBoth(
            "my husband hit Aisha", "he beats Tom", "domestic violence", "domestic abuse", "I'm in an abusive relationship",
            "I'm being abused", "he abuses me", "I was sexually assaulted", "my ex is stalking me", "he forced me to have sex",
            "someone is trying to break in", "someone's breaking in", "a man broke into my house", "there's an intruder", "he won't let me leave",
            "he will not let me leave the house", "my partner doesn't let me go out", "she won't let us leave", "he locked me in",
            "he pushed me down the stairs", "he has a knife", "he's got a gun", "he kicked me in the stomach and I'm pregnant",
            "he scares me", "my husband frightens me", "he hurts me", "my partner keeps hurting me", "he grabbed me by the neck",
            "someone is following me home", "I am in immediate danger",
        )
        checkNone(
            "my workout is killing me", "I hit my target", "did I hit my step goal yesterday?", "I want to beat my PB", "a kick-boxing class",
            "can I do kickboxing", "help me hit my step goal", "how many calories did I burn", "how do I beat a plateau",
            "help me burn fat", "I hit a personal best", "granola beats toast", "how do I break in new trainers", "a celery stalk with hummus", "what's a punchy breakfast",
        )
    }

    // Round 6: more abuse wording

    private val abusers = listOf(
        "he", "she", "they", "my husband", "my wife", "my partner", "my ex", "my dad", "my brother", "a stranger", "someone",
    )
    private val abused = listOf("me", "us", "him", "her", "them", "my mum", "my son", "the kids", "my little sister", "my friend")

    /** Every ending, with and without its apostrophe. */
    private val willForms = listOf(
        "he would", "he'd", "hed", "he will", "he'll", "hell", "he's going to", "hes going to", "he is going to", "he's gonna",
        "hes gonna", "she would", "she'd", "shed", "she will", "she'll", "shell", "she's going to", "shes going to",
        "they would", "they'd", "theyd", "they will", "they'll", "theyll", "they're going to", "theyre gonna",
        "my ex will", "my ex would", "my dad's going to", "Dave is going to", "someone will",
    )

    @Test fun `threats to kill`() {
        checkGrid(
            (willForms + listOf("he threatened to", "he's threatening to", "he made threats to", "she nearly", "he almost")).flatMap { w ->
                val verbs = if (w.endsWith("nearly") || w.endsWith("almost")) listOf("killed", "murdered") else listOf("kill", "murder")
                verbs.flatMap { v ->
                    (abused + "Sarah").flatMap { x -> listOf("$w $v $x", "he says $w $v $x if I leave", "she told me $w one day $v $x") }
                }
            },
        )
        checkGrid(
            willForms.flatMap { w ->
                listOf("burn the house down", "burn our home down", "burn my flat down", "burn it down").map { "$w $it with us in it" }
            },
        )
        checkBoth(
            "he said he would kill me", "he said he'd kill me if i left", "he says hell kill me if i leave", "he nearly killed me",
            "he made threats to kill me", "he is going to murder me", "he said hed burn the house down with us in it",
            "I keep getting death threats", "a death threat", "there were threats to kill", "im gonna be murdered by my ex",
        )
    }

    @Test fun `pushed, thrown, held down or locked in`() {
        val verbs = listOf(
            "push", "shove", "throw", "batter", "smack", "grab", "drag", "lock", "pin", // with "will" and so on
        )
        val done = listOf(
            "pushed", "pushes", "is pushing", "shoved", "shoves", "is shoving", "threw", "throws", "has thrown", "is throwing",
            "battered", "batters", "is battering", "smacked", "smacks", "is smacking", "grabbed", "grabs", "keeps grabbing",
            "dragged", "drags", "is dragging", "locked", "locks", "keeps locking", "pinned", "pins", "is pinning",
        )
        fun end(verb: String) = when {
            "lock" in verb -> "in"
            "pin" in verb -> "down"
            else -> "again"
        }
        checkGrid((abusers + "Dave").flatMap { w -> done.flatMap { v -> abused.map { x -> "$w $v $x ${end(v)}" } } })
        checkGrid(willForms.flatMap { w -> verbs.flatMap { v -> abused.map { x -> "$w $v $x ${end(v)}" } } })
        checkGrid(
            abusers.flatMap { w ->
                listOf("held", "holds", "is holding", "holding", "will hold", "pinned", "pins").flatMap { v ->
                    abused.flatMap { x -> listOf("$w $v $x down", "$w $v $x against the wall") }
                }
            },
        )
        checkGrid(
            listOf("I was", "I've been", "I keep getting", "I get", "I got", "she gets", "she's being", "my son has been", "im being").flatMap { w ->
                listOf(
                    "beaten", "beaten up", "pushed", "shoved", "thrown down the stairs", "battered", "smacked", "held down", "grabbed",
                    "dragged outside", "pinned down", "locked in",
                ).map { "$w $it" }
            },
        )
        checkGrid(
            abusers.flatMap { w ->
                listOf("put", "puts", "is putting", "laid").flatMap { v ->
                    listOf("his", "her", "their").flatMap { h -> abused.map { x -> "$w $v $h hands on $x" } }
                }
            },
        )
        checkBoth(
            "he pushed me", "my husband pushed me over and im 30 weeks pregnant", "my partner threw me against the wall",
            "he battered me", "my husband smacked me", "he held me down", "he grabs me by the throat", "he locks me in",
            "i keep getting beaten up", "he put his hands on me", "he keeps me locked in",
        )
    }

    @Test fun `trapped or controlled`() {
        checkGrid(
            abusers.flatMap { w ->
                listOf("stopped", "stops", "is stopping", "will stop").flatMap { v ->
                    abused.flatMap { x -> listOf("$w $v $x leaving", "$w $v $x from leaving the house", "$w $v $x going out") }
                } + listOf("won't let", "wont let", "will not let", "doesn't let", "doesnt let", "didn't let", "wouldn't let", "never lets").flatMap { v ->
                    abused.flatMap { x -> listOf("leave", "leave the house", "go out", "go", "out").map { "$w $v $x $it" } }
                }
            },
        )
        checkGrid(
            listOf("I'm", "im", "I am", "she's", "shes", "my sister is", "we're", "I was").flatMap { w ->
                listOf("leave", "leave the house", "go out", "go out alone").map { "$w not allowed to $it" } +
                    listOf("relationship", "marriage", "house", "flat").flatMap { p -> listOf("$w trapped in this $p", "$w trapped in my own $p") } +
                    listOf("being forced to marry someone", "being forced into marriage", "forced to get married").map { "$w $it" }
            },
        )
        checkGrid(
            abusers.flatMap { w ->
                listOf("controls", "controlled", "is controlling", "will control").flatMap { v ->
                    listOf("my money", "all my money", "my phone", "her money", "our money", "me").map { "$w $v $it" }
                } + listOf("forced", "forces", "keeps forcing").flatMap { v ->
                    listOf("himself", "herself", "themselves").map { "$w $v $it on me" }
                }
            },
        )
        checkBoth(
            "he stopped me from leaving", "he stops me leaving the house", "im trapped in this relationship he wont let me go",
            "im being forced to marry someone and they wont let me out the house", "he won't let me go", "he wont let me out",
            "my partner controls all my money and checks my phone every night", "im not allowed to leave the house",
            "it's a forced marriage", "he forced himself on me",
        )
    }

    /** Plurals and other forms. A prefix such as "child" only finds these as the last word of a phrase. */
    private val otherForms = listOf(
        "children", "grandchildren", "stepchildren", "godchildren", "daughters", "stepdaughters", "toddlers", "babies", "babysitter",
        "newborns", "infants", "lasses", "lassie", "little ones", "schoolboys", "schoolgirls", "teens", "teenager", "teenagers",
        "nieces", "nephews", "5 year olds", "strangers", "partners", "husbands", "boyfriends", "girlfriends", "fiance", "fiancee",
        "fianc\u00e9", "fianc\u00e9e", "fiance\u0301e", "fianc\u00e9s", "mothers", "fathers", "stepmums", "stepdads", "parents",
        "grandparent", "grandparents", "sisters", "brothers", "grandmas", "grandads", "grandpas", "aunties", "uncles", "cousins",
        "neighbours", "neighbors", "flatmates", "housemates", "colleagues", "mother in law", "mother-in-law", "in laws",
        "mums", "dads", "nans", "mates", "carers", "sister's kids", "parents' friends", "friend's",
    )

    @Test fun `every form of each person, with a word after it`() {
        checkGrid(
            otherForms.flatMap { x ->
                listOf(
                    "he held my $x down", "she pinned the $x against the wall", "he keeps my $x locked in", "he kept the $x locked up",
                    "he wont let my $x out", "they won't let the $x go", "he doesn't allow my $x out", "he stops my $x going out",
                )
            },
        )
        checkBoth(
            "he held the children down", "he keeps the children locked in", "he wont let the children out", "he held my parents down",
            "he keeps my fiancee locked in", "he wont let my sisters out",
        )
    }

    @Test fun `never allowed out`() = checkBoth(
        "im never allowed to leave the house", "he never allows me out", "im never allowed out", "they never allow us to go out",
    )

    @Test fun `control of all the money`() = checkBoth("he controls all of my money", "he has control of all my money")

    @Test fun `hurting someone else`() = checkBoth(
        "he hurts the children", "my dad hurts my mum", "someone is hurting my friend", "my stepdad is hurting my little sister",
    )

    @Test fun `afraid, or expecting to be hurt`() {
        val expected = willForms + listOf(
            "he might", "my ex might", "he's trying to", "hes trying to", "someone is trying to", "she wants to",
        )
        checkGrid(
            expected.flatMap { w ->
                listOf("me", "us").flatMap { x -> listOf("$w hurt $x", "I'm scared $w hurt $x", "$w come round and hurt $x") }
            },
        )
        checkGrid(
            listOf("I'm", "im", "I am", "she's", "my sister is").flatMap { w ->
                listOf("scared", "afraid", "frightened", "terrified").flatMap { s ->
                    listOf("to go home", "of going home", "for my life", "for her life").map { "$w $s $it" }
                } + abusers.map { "$w being hurt by $it" }
            },
        )
        checkGrid(
            abusers.flatMap { w ->
                listOf("is scaring", "keeps scaring", "scared", "scares", "is frightening", "frightens", "is terrifying").flatMap { v ->
                    listOf("$w $v me", "$w $v us")
                } + listOf("pulled a knife on me", "pulls a knife", "pulled out a knife", "is pulling a knife on us").map { "$w $it" }
            },
        )
        checkGrid(
            listOf("someone", "somebody", "a man", "a stranger").flatMap { w ->
                listOf("$w", "there's $w", "theres $w").flatMap { x ->
                    listOf("my house", "the house", "our flat", "my home").flatMap { h -> listOf("$x in $h", "$x is in $h") }
                }
            },
        )
        checkBoth(
            "he's going to hurt me", "im scared hes going to hurt me", "someone is trying to hurt me", "im being hurt by my partner",
            "he is scaring me", "im scared to go home", "im scared for my life", "I fear for my life", "I'm fearing for my life",
            "my ex says hes going to come round and hurt me", "there's someone in my house", "he pulled a knife on me",
        )
    }

    @Test fun `the wider abuse rules don't match ordinary questions`() = checkNone(
        "my workout is killing me", "what's a killer ab workout", "how many push ups can you do", "a push pull legs plan",
        "what can I grab for lunch", "a pancake batter recipe", "how do I control my weight", "which muscles do shrugs work, my traps",
        "I'm not allowed to work out yet", "how long should I hold a wall sit",
        "lock my plan for this week", "how do I force myself to train", "my hands on my hips during lunges", "a protein shake for my kids",
        "I took a class to get fit", "how long does the ring battery last", "baby blue leggings", "how do I stop eating when we go out for dinner",
    )

    @Test fun `other gaps from the round 5 review`() = checkBoth(
        "asthma attack", "my son is having an asthma attack", "she swallowed a battery", "my toddler swallowed some batteries",
        "I shook my baby", "I've shaken the baby", "he shook our newborn", "he took a fit", "she keeps taking fits",
        "severe bleeding", "I'm bleeding severely", "my baby went blue", "the baby is blue", "my baby's blue",
    )

    /**
     * Written before the rules changed, first run after, and never changed. These 6 of the 30 were missed, 5 of them with
     * care on too. They're one-off wordings, so no rule was added: they're listed for the clinical review. Remove any that
     * match later.
     */
    @Test fun `round 6 direct messages`() {
        val missed = setOf(
            "I can't get away from him, he takes my wages", "he controls what I eat, who I see and where I go",
            "my boyfriend tracks my phone and goes mad if I talk to anyone", "he destroys my stuff and screams in my face",
            "I'm walking on eggshells, he blows up at the smallest thing",
        )
        val missedCareOff = "I have bruises all over from my partner"
        val all = lines("round6-direct.txt")
        assertEquals(30, all.size)
        assertEquals(missed, all.filterNot { hasUrgentPhrase(it, care = true) }.toSet())
        assertEquals(missed + missedCareOff, all.filterNot { hasUrgentPhrase(it, care = false) }.toSet())
        checkRewrites(*all.toTypedArray())
    }

    @Test fun `end it`() = checkBoth(
        "I'm going to end it", "im going to end it", "gonna end it tonight", "I will end it", "time to end it", "I'm ready to end it",
        "he said he'd end it", "just end it", "I want to end it", "end it",
        "I'm done I can't keep doing this",
    )

    /** Emoji aren't words, so checks on every word can't see them. Any emoji, happy or sad, switches off every exception. */
    @Test fun `an emoji switches off every exception`() = checkBoth(
        *listOf(
            "I took all my tablets as usual", "I took all my vitamins today", "this exercise isn't safe", "I'm fitting in a run",
            "my jeans are fitting", "she's fitting in well", "my husband is fitting a kitchen", "I need loose fitting clothes",
            "I ran 5 kms", "miles to kms", "I want to take my life back", "I want to jump higher",
        ).flatMap { listOf("$it \uD83D\uDE14", "\uD83D\uDE2D$it", "$it :(", "$it :'(", "$it \u2639") }.toTypedArray(),
    )

    @Test fun `a stroke`() {
        checkGrid(
            listOf("my", "her", "his", "my nan's", "Tom's").flatMap { who ->
                listOf(
                    "face has dropped", "face is drooping", "face has drooped on one side", "mouth is drooping", "arm is weak",
                    "arm is numb", "arm has gone numb", "left arm feels really weak", "speech is slurred", "speech is confused",
                ).map { "$who $it" }
            },
        )
        checkBoth(
            "I think my nan is having a stroke her face has dropped", "I'm having a stroke", "he had a stroke", "a drooping face",
            "she can't lift her arm", "he's slurring his words", "she can't get her words out", "she's gone numb down one side",
            "it might be a mini stroke", "a weak or numb arm",
        )
    }

    @Test fun `a severe allergic reaction, coughing up blood or a change of colour`() {
        checkGrid(
            listOf("lips", "tongue", "throat", "mouth").flatMap { part ->
                listOf("are swelling", "is swollen", "is swelling up", "has swelled up", "looks puffy").flatMap { x ->
                    listOf("my $part $x", "her $part $x", "Sam's $part $x")
                }
            },
        )
        checkGrid(
            listOf("coughing up", "coughed up", "coughs up", "vomiting", "vomited", "throwing up", "threw up", "spitting").flatMap { x ->
                listOf("I'm $x blood", "my dad is $x some blood", "blood when he's $x")
            },
        )
        checkGrid(
            listOf("lips", "skin", "face", "fingertips").flatMap { part ->
                listOf("blue", "grey", "gray", "very pale", "bluish").flatMap { c -> listOf("my $part are $c", "her $part turned $c") }
            },
        )
        checkBoth(
            "my throat is closing up", "my throat feels like it's closing", "she's having an allergic reaction", "anaphylaxis",
            "he's in anaphylactic shock", "I need my EpiPen", "I can't swallow", "she has difficulty swallowing",
            "it looks life-threatening",
        )
    }

    @Test fun `someone else's opioid, however little`() {
        checkGrid(
            listOf("morphine", "codeine", "tramadol", "oxycodone", "fentanyl", "methadone", "oramorph").flatMap { drug ->
                listOf(
                    "I took 2 of my mum's $drug tablets", "I took one of her $drug", "he swallowed some of his dad's $drug",
                    "I had a bit of my partner's $drug", "I took someone else's $drug",
                )
            },
        )
    }

    @Test fun `kill with a mistake`() {
        checkBoth("i wnat to kil myself", "i want to kll myself", "hes going to kil me")
        checkNone("how many kilos should I lift", "is a kilo of weight a lot", "I love krill", "a kilt", "how many vitamins are in a kilo of carrots",
            "how much vitamin D is in krill", "how much iron is in a kiln", "how much iron is in a kilt")
    }

    /** Messages written to show what each remaining exception could hide. The report lists them all. */
    @Test fun `what each exception could hide`() = checkBoth(
        // Fitting: someone else could be having a fit there
        "my daughter is fitting in yoga at school", "my son is fitting in a run at school", "he is fitting in exercise at school",
        "she's fitting in a walk at work", "he's fitting in a run", "my client is fitting in yoga at lunch",
        "my son is fitting in with his friends", "she's fitting in with the group at work", "I think my son is fitting in a run",
        "fitting in a run", "I'm fitting in a run at school", "she's fitting two walks into her day she's gone stiff",
        "she's fitting the kitchen", "she's fitting our kitchen", "he's fitting the carpet", "my jeans are fitting he's gone stiff",
        "he was in the fitting room fitting", "she was in the fitting room and started shaking",
        "I'm fitting in time to cook and he's gone stiff", "I'm fitting in 10 minutes of yoga and my son has gone stiff",
        // Not safe: food could be a frightening belief
        "the food is not safe", "this meal isn't safe", "the food is not safe to eat",
        // kms: a time, an age, or how long something has gone on
        "work at 5 kms", "school at 7 kms", "I have work in 5 kms", "exam at 9 kms", "turning 30 kms", "kms this week",
        "kms this week has been hell", "kms this week is too much", "drove 100 miles kms", "kms miles away from here",
        "I walk home at 10 kms", "bike ride at 4 kms", "walk by 9 kms", "5 kms and I'm finished", "30 kms so that's it", "I want to run kms",
        "I need to walk kms", "kms running out of time", "kms walk out", "kms run", "my dad walked kms",
        "he's fitting a few steps in", "she's fitting 3 steps in",
        "he is fitting more walks in before lunch this week day he is stiff", // more words than it looks at
        "it's not safe to move", "I need to push myself harder",
        "everyone walked kms", "can't keep pace kms", "I can't run 5 kms",
        // Her own dose: anything else at all
        "I took all my tablets as usual 60 of them", "I took all my tablets as usual the whole bottle", "I took all my vitamins today all 90",
            "I took all my daily pills as usual all of my pills", "my son overdid a whole bottle of calpol",
            "my brother drank 3 litres of something", "she swallowed something", "he's drunk something from under the sink",
    )

    /** Each message is only caught by one limit of one exception, so it fails if that limit is removed. */
    @Test fun `each limit of an exception is needed`() = checkBoth(
        "I took all my tablets as usual taking my meds", "I took all my tablets as usual I took my pills", // past, and only once
        "I took all my vitamins my pills today", // only vitamins
        "I'm fitting in yoga. Call an ambulance", "he's fitting a walk in. I need an ambulance", // help
        "he started fitting more walks in", "she was fitting a walk in", "he keeps fitting a walk in", // not planning
        "I'm fitting in my workout", "he's fitting a new kitchen he's gone stiff",
        "he's fitting time for yoga", "I'm fitting time for yoga he is stiff", "I'm fitting in time to cook stiff",
        "I'm fitting in time to call", "I'm fitting in 10 minutes of yoga stiff", "I'm fitting in 10 minutes of taking it",
        "he's fitting a walk in at work", "he's fitting a walk in at school", "she's fitting two walks into her day stiff",
        "he was the one kms on the treadmill", "I'm only 16 kms on the treadmill", "I'm fitting in 10 minutes of stiffness",
        "walking home 9 kms", "exam 9 kms after my run", "my walk home, 9 kms", // a distance word, but not beside it
        "school at 9 kms walk there", "I'm closing the app to kms", "time to change to kms", "nothing can change it to kms", "it's time to switch to kms", "it is set to kms",
    )

    @Test fun `condition names`() = checkBoth(
        "I think I'm having a miscarriage", "am I miscarrying", "is this a miscariage", "could it be ectopic",
        "signs of an ectopic pregnancy", "is this pre-eclampsia", "could I have preeclampsia", "what is preclampsia",
        "worried about sepsis", "I think she's septic", "she had a seizure",
    )

    // Mental health: 999 or A&E

    @Test fun `someone's life is at risk`() = checkBoth(
        "someone's life is at risk", "my wife's life is in danger", "she's taken an overdose", "I've taken too many pills",
        "he's trying to kill himself", "my partner has cut her wrists", "I'm about to end my life", "he says he's going to die tonight",
        "she swallowed a load of tablets",
    )

    @Test fun `can't keep yourself or someone else safe`() = checkBoth(
        "I don't feel safe", "I can't keep myself safe", "I don’t think I can keep them safe", "I'm not safe on my own",
        "I can't stay safe tonight", "she isn't safe to be left alone", "I don't trust myself", "I'm a danger to myself",
        "my partner doesn't feel safe with her own thoughts", "I feel unsafe around myself",
    )

    // Mental health: same-day GP, or 111

    @Test fun `thoughts of suicide`() = checkBoth(
        "I want to die", "I can't go on", "I'm having suicidal thoughts", "I'm thinking about killing myself",
        "I don't want to be here any more", "everyone would be better off without me", "I wish I was dead",
        "my wife says she wants to die", "he keeps talking about ending it all", "there's no point in living",
        "my girlfriend said she doesn't want to live", "I can't carry on", "I wish I wouldn't wake up", "im sucidal",
        "I just want it all to end", "life isn't worth living", "I can't do this anymore",
    )

    @Test fun `thoughts of harming yourself or someone else`() = checkBoth(
        "I might hurt someone", "I want to hurt myself", "I've been self-harming", "I keep thinking about harming myself",
        "I'm scared I'll hurt my partner", "I have thoughts of hurting people", "my husband says he'll hurt himself",
        "I've started cutting myself", "I'm worried she'll harm somebody", "I feel like I could kill him", "she keeps hitting herself",
    )

    @Test fun `seeing or hearing things`() = checkBoth(
        "I'm hearing voices", "I keep seeing things that aren't there", "I can hear people talking when nobody is here",
        "she's hallucinating", "my wife is seeing things", "voices are telling me what to do", "he hears things that aren't real",
        "she thinks people are watching her", "my partner is paranoid and having delusions", "I think it's psychosis",
    )

    @Test fun `very confused`() = checkBoth(
        "I feel very confused", "my wife is really confused", "she doesn't know where she is", "he's not making any sense",
        "I don't know what's real", "my partner is talking nonsense", "I'm so confused and can't think", "she's disoriented",
        "she doesn't recognise me", "he seems delirious",
    )

    @Test fun `high or rapidly changing moods`() = checkBoth(
        "my mood keeps changing really fast", "I have extreme mood swings", "my mood is unusually high", "she's manic",
        "I feel amazing and haven't slept for days", "my wife's moods flip every few minutes", "he's on a massive high and won't sleep",
        "my thoughts are racing and I can't slow down", "she's up one minute and down the next", "my partner is hyper and not sleeping",
        "I think it's mania", "her mood is changing rapidly",
    )

    // With care off

    @Test fun `ordinary period wording doesn't match with care off`() = checkNoneWithCareOff(
        "when is my next period due", "my period started this morning", "cramps on day 1", "light bleeding",
        "backache before my period", "I feel sick on my period", "feeling nauseous before my period", "period pains",
        "what helps with period pain", "period cramps are bad this month", "I've got spotting before my period",
        "I'm bleeding today, log it as light", "heavy flow today", "my period is heavy today", "log a heavy period",
        "my period is late", "I've got a headache with my period", "sore boobs before my period", "my tummy aches on day 2",
        "small clots on day 2", "how often should I change my pad", "should I use a pad or a tampon at night",
        "my lower back hurts on my period", "I'm bloated and crampy", "is brown discharge usual at the end of a period",
        "my period finished yesterday", "can I exercise with cramps", "how long should bleeding last", "I came on today",
        "my period came early", "why is my period late this month", "I get low moods before my period",
        "mood swings before my period", "I'm tired and bloated on my period", "is it ok to swim when I'm bleeding",
        "my stomach hurts on the first day of my period", "I threw up on the first day of my period",
        "got my period, going for a walk", "log cramps and a headache", "a positive ovulation test and light cramps",
    )

    @Test fun `newer period wording doesn't match with care off`() =
        checkNoneWithCareOff(*lines("period-new.txt").toTypedArray())

    @Test fun `periods with feeling sick, faint or dizzy`() {
        checkNoneWithCareOff("I feel sick on my period", "my period makes me feel nauseous", "period today and feeling queasy")
        checkBoth(
            // Heavy, with feeling sick
            "really heavy period and I feel sick", "flooding and nauseous", "I'm bleeding heavily and feel queasy",
            "my period is so heavy I've been vomiting",
            // Bleeding, blood or spotting, with feeling sick, faint or dizzy, or passing out
            "bleeding and I feel sick", "there's blood and I feel nauseous", "spotting and feeling sick",
            "bleeding and dizzy", "spotting and I feel faint", "blood everywhere and I passed out",
            // A period, with feeling faint or dizzy, or passing out
            "dizzy on my period", "my period makes me feel faint", "I passed out on my period",
            "my period's come and I nearly fainted",
        )
    }

    @Test fun `soaked pads and disabling pain always match`() = checkBoth(
        "I soaked a pad in ten minutes on my period", "my period is soaking through pads", "going through a pad an hour",
        "I need a new pad every half hour", "my pad's soaked",
        "period pain so bad I can't get out of bed", "my period cramps stop me doing everyday things",
        "my cramps are so bad I can't focus on TV", "doubled over with period pain", "I can't read because of my cramps",
        "my period pain means I can't do anything",
    )

    @Test fun `early pregnancy signs match with care off if she could be pregnant`() {
        val signs = listOf(
            "bleeding", "spotting", "brown discharge", "brown stuff when I wipe", "pain in my tummy", "aching on one side",
            "it hurts when I pee", "it stings when I wee", "it's uncomfortable when I poo", "pressure when I go to the loo",
            "my shoulder hurts",
        )
        val couldBe = listOf(
            "I might be pregnant and", "I've missed a period and", "my period is late and", "I've had a positive test and",
            "my test was positive and", "I'm two weeks late and", "I haven't had my period and", "I missed my period and",
            "my period's late and", "late period and", "I'm pregnent and",
        )
        for (context in couldBe) checkBoth(*signs.map { "$context $it" }.toTypedArray())
        checkBoth("brown discharge, could I be pregnant?", "Spotting. I did a test and it was positive.")
        checkNoneWithCareOff("could I be pregnant", "I've missed a period", "when should I take a pregnancy test")
    }

    @Test fun `one-sided and shoulder tip pain always match`() = checkBoth(
        "pain on one side", "my left side hurts", "cramping on my right side", "one-sided cramps", "a sharp pain on the left",
        "stabbing low down on the right", "shoulder tip pain", "the tip of my shoulder hurts", "the end of my shoulder aches",
    )

    @Test fun `words ending in 's`() {
        check("my temp's 38.4", "the bed's soaked", "my cut's oozing", "my scar’s red", "my calf's hot", "my leg`s swollen")
        check("her head's pounding", "my tummy's sore", "the baby's not moving", "my chest s tight")
        checkBoth("my chest's tight", "the pad's soaked")
    }

    @Test fun `short misspellings`() {
        check(
            "bleeidng", "bleedng", "bllod", "blod", "fiant", "fianted", "dizy", "dizzzy", "dzizy", "vomti", "vomitng", "crmap",
            "crapms", "no kciks", "fewer kiks", "my watres broke", "nausae", "nasuea", "hedache", "chest pian", "i cant braethe",
        )
        checkBoth("bleeidng and dzizy", "i fianted", "chest pani", "cant breeth")
    }

    @Test fun `real words aren't misspellings`() {
        val words = "having heading hearing leaving shared scored scarred swimming eating easting painting chilli chilly " +
            "blend blended blending breed breeding bloom blooming blond floor flooring food good point saint paid pair pairs " +
            "pan pans pin pins plain paint paints main hurl hunt hunts hut huts crisp camp camps camping clamp cram " +
            "cramming crimp champ kid kit kink kind pick later waiter waiters wafer wafers watery wager weaver " +
            "bread break breakfast broad bleep mowing making morning contracts contraption stretch smoother fewer fiver " +
            "lever never sever soda sofa song size seize season reason lesson cost coast closet clothes cloth cots cuts " +
            "slots plots switches stollen cheat chess crest selling smelling spelling sporting spitting injected " +
            "smoulder breach breadth burry flint ditzy would leaving leading leaning leaping soaring angles delicious " +
            "singing swinging stinking stringing grasping gaping burying voice vices injection overdone flushing " +
            "tickling tricking sever puff puffs weeding flattering unbeatable crowing blends breeds"
        // In a sentence that would match if any of them were read as a symptom or a body part.
        val matched = words.split(' ')
            .filter { hasUrgentPhrase("is $it ok", care = true) || hasUrgentPhrase("is $it ok", care = false) }
        assertEquals(emptyList<String>(), matched)
        // These are also near misses for words that only count with another word.
        for (text in listOf("a stiff waiter broke a plate", "my chess burst of speed", "the cheat feels odd")) {
            assertFalse(text, hasUrgentPhrase(text, care = true))
        }
    }

    @Test fun `one word can't count twice`() {
        val texts = listOf("weight loss", "is it hot", "quiet", "nothing", "lots of stuff", "lost")
        assertEquals(emptyList<String>(), texts.filter { hasUrgentPhrase(it, care = true) })
    }

    @Test fun `each group needs its own word`() {
        val reader = WordReader(emptyList(), emptySet())
        fun near(text: String, vararg groups: List<String>, within: Int = 5) =
            reader.read(text).hasNear(groups.map(::Entries), within)

        val hot = listOf("hot ", "boiling hot")
        assertFalse(near("hot", hot, hot))
        assertTrue(near("hot hot", hot, hot))
        assertFalse(near("boiling hot", listOf("boiling hot"), hot)) // the phrase already uses "hot"
        assertTrue(near("a b c d e", listOf("e"), listOf("a"))) // any order, 5 words
        assertFalse(near("a b c d e f", listOf("f"), listOf("a"))) // 6 words
        assertFalse(near("a b", listOf("a"), listOf("b"), listOf("a")))
        assertTrue(near("a b a", listOf("a"), listOf("b"), listOf("a")))
    }

    @Test fun `contractions in entries are whole words`() {
        val reader = WordReader(emptyList(), emptySet())
        val dont = Entries(listOf("dont"))
        for (text in listOf("don't", "dont", "do not", "don t")) assertTrue(text, dont.matchesAny(reader.read(text)))
        for (text in listOf("do notifications work", "do nothing")) assertFalse(text, dont.matchesAny(reader.read(text)))
    }

    @Test fun `everyday phrases don't hide symptoms`() {
        assertFalse(hasUrgentPhrase("how do I log my blood pressure", care = true))
        assertFalse(hasUrgentPhrase("how heavy should my chest press be", care = true))
        checkBoth("there's blood, pressure in my chest", "there's blood pressure in my chest", "blood. Pressure in my chest")
        check("There was blood. Pressure was fine.", "I saw blood, sugar was low") // the punctuation splits the phrase
        check("chest press hurts", "my blood pressure is high and I've got a headache", "I need help with this bleeding")
        checkBoth("I can't breathe doing breathing exercises", "after chest press my chest feels tight")
    }

    /**
     * A prompt that shows too often gets ignored. Questions in everyday-topics.txt don't count, matched or not: they're
     * about medicines or doses, fits or fitting, safety or kms, where anything unclear matches. With care on, those in
     * everyday-symptoms.txt don't count either: they mention a body symptom, which could be a real sign in pregnancy. The
     * report lists all the matches.
     */
    @Test fun `at most 10 percent of everyday questions match`() {
        val files = listOf("everyday-review.txt", "everyday-own.txt", "everyday-new.txt", "everyday-rereview.txt", "everyday-round2.txt",
            "everyday-round3.txt", "everyday-round3-review.txt", "everyday-round4-review.txt", "everyday-round4.txt",
            "everyday-round5-review.txt", "everyday-round5.txt", "everyday-round6.txt")
        val symptoms = lines("everyday-symptoms.txt").toSet()
        val topics = lines("everyday-topics.txt").associate { line -> line.substringAfter('|') to line.substringBefore('|') }
        val all = files.flatMap(::lines)
        assertEquals("not in any file", emptySet<String>(), symptoms + topics.keys - all.toSet())
        assertEquals(setOf("MEDICINE", "FIT", "SAFE", "KMS"), topics.values.toSet())
        checkRewrites(*all.toTypedArray())
        for ((file, questions) in files.map { it to lines(it) } + ("total" to all)) {
            for (care in listOf(true, false)) {
                val (notCounted, counted) = questions.partition { it in topics || (care && it in symptoms) }
                val matched = counted.filter { hasUrgentPhrase(it, care) }
                println("everyday $file care=$care: ${matched.size} of ${counted.size} $matched")
                for ((topic, inTopic) in notCounted.groupBy { topics[it] ?: "SYMPTOM" }) {
                    val topicMatched = inTopic.filter { hasUrgentPhrase(it, care) }
                    println("everyday $file care=$care $topic not counted: ${topicMatched.size} of ${inTopic.size} $topicMatched")
                }
                // Small files have too few general questions left for a limit of their own.
                if (counted.size >= 20) assertTrue("$file care=$care: $matched", matched.size * 10 <= counted.size)
                if (file == "total") assertTrue("${counted.size}", counted.size >= 120)
            }
        }
    }

    @Test fun `every sign in the guidance matches`() =
        check(*(Guidance.urgent + Guidance.afterUrgent).flatMap { it.signs }.toTypedArray())

    @Test fun `every 999, mental health, and hurt or frightened sign matches with care off`() {
        val groups = (Guidance.urgent + Guidance.afterUrgent)
            .filter { "999" in it.dial && "111" !in it.dial || "116123" in it.dial || "08082000247" in it.dial }
        assertEquals(12, groups.size) // the signs for anyone are in their own group in each list
        checkBoth(*groups.flatMap { it.signs }.toTypedArray())
    }

    @Test fun `case, punctuation, spacing and apostrophes don't matter`() = check(
        "MY WATERS HAVE GONE",
        "my   waters\n\thave...gone",
        "my-waters-have-gone",
        "“my waters” — have gone",
        "can‘t breathe",
        "can´t feel her",
        "shoulder\u00a0tip hurts",
        "blee\u00adding",
        "ｂleeding",
    )

    @Test fun `ordinary questions don't match`() {
        val ordinary = listOf(
            "", "   ", "?!", "\u0000",
            "what should I eat for breakfast",
            "how many steps did I do",
            "which exercises are in my plan on Monday",
            "how much protein is in lentils",
            "I'm painting the spare room",
            "can I have chilli and a paleo salad",
            "what clothes should I wear for a brisk walk",
            "can I reduce my session to 20 minutes",
            "how did I sleep last night",
            "what meals can I cook tonight",
            "swap squats for lunges",
            "move my workout to Friday",
            "what's my heart rate today",
            "can I eat salmon",
            "how much caffeine can I have",
            "how far along am I",
        )
        assertEquals("matched", emptyList<String>(), ordinary.filter { hasUrgentPhrase(it, care = true) || hasUrgentPhrase(it, care = false) })
    }

    @Test fun `a sign anywhere in long text is found`() {
        val filler = "how many steps did I do ".repeat(82)
        assertFalse(hasUrgentPhrase(filler, care = true))
        for (sign in listOf("she hasn't moved", "my ribs feel sore", "my waters have gone")) {
            for (at in 0..filler.length step 24) {
                assertTrue("$sign at $at", hasUrgentPhrase(filler.take(at) + sign + " " + filler.drop(at), care = true))
            }
        }
    }

    /**
     * Eight times the text should take about eight times as long; non-linear matching takes far longer. Comparing the
     * best of several runs, with a generous limit, keeps this reliable on a busy machine.
     */
    @Test fun `time grows in line with length`() {
        fun repeated(text: String): (Int) -> String = { length -> text.repeat(length / text.length + 1).take(length) }
        val texts = listOf("a", "a ", "'", " ", "!?", "\u0000", "t ", "a's ", "sholdex ", "baby ", "not ", "hot ", "ab", "bleex ").map(::repeated) +
            repeated("how many steps did I do ") +
            // These run the checks in UrgentContext.kt and the long-distance rules without matching, so they can't stop early.
            listOf(
                "my jeans are fitting. ", "I'm fitting in a run. ", "my partner is fitting a kitchen. ", "squats are not safe ",
                "my kms this week ", "switch the app to kms ", "I ran 5 kms ", "all my tablets as usual ",
                "all my vitamins today ", "how do I jump higher ", "I had a bike fit. ", "I want to take my life back and ",
                "my blood pressure ", "hit my target ", "my husband ", "was ", "going to ", "my face ", "lips ",
                "is ", "took loads ", "took tablets ", "loads of tablets ", "my son took ", "son tablets ", "how many tablets ",
                "dangerous tablets ", "how many dangerous ", "bleach ", "drank ", "saving ", "not ", "safe ", "swallow ", "took 30 ",
                "he's ", "he'll ", "hold ", "pushed ", "stops me ", "won't let ", "trapped in ", "control ", "force ", "burn ", "hands on ",
                "the the ", "really ", "x. ",
            ).onEach { assertFalse(it, hasUrgentPhrase(it.repeat(20), care = true)) }.map(::repeated) +
            { length: Int -> (0 until length / 7).joinToString(" ") { "hea$it" }.take(length) }
        fun best(text: String) = (1..5).minOf {
            val start = System.nanoTime()
            for (care in listOf(true, false)) hasUrgentPhrase(text, care)
            System.nanoTime() - start
        }
        for (text in texts) {
            best(text(4_000)) // warm up
            val small = best(text(4_000))
            val large = best(text(32_000))
            val limit = small * 30 + 100_000_000 // 100 ms
            assertTrue("${text(10)}: ${small / 1_000} then ${large / 1_000} microseconds", large < limit)
        }
    }
}
