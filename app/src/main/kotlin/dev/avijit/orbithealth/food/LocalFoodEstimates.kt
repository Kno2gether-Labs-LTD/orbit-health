package dev.avijit.orbithealth.food

import dev.avijit.orbithealth.content.MealTemplate
import kotlin.math.roundToInt

/** A calorie and macro guess for a typed food: from the paired server's model or from the phone's own table. */
data class FoodGuess(
    val kcal: Int,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    val source: Source,
) {
    enum class Source { SERVER, LOCAL }

    /** "≈ 420 kcal · estimate" */
    val label: String get() = "≈ $kcal kcal · estimate"
}

/**
 * One common food at a typical portion ([portion], about [grams] g or ml) and what that portion holds. [terms] are the
 * words people type for it; the first is its name.
 */
data class LocalFood(
    val terms: List<String>,
    val portion: String,
    val grams: Int,
    val kcal: Int,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
)

/**
 * The offline guess for manual entries: a meal template from the content pack when the name is one, else the
 * common foods in the text ("2 slices of toast with butter" → 2 × toast + butter), each scaled by its quantity
 * ("2", "half", "a bowl", "150 g") and the whole by the portion. Null when nothing in the text is known.
 */
object LocalFoodEstimates {

    fun estimate(name: String, portion: String = "", templates: List<MealTemplate> = emptyList()): FoodGuess? {
        val n = name.trim()
        if (n.isEmpty()) return null
        val portionScale = portionScale(portion, null)
        template(n, templates)?.let { t ->
            val s = portionScale
            return FoodGuess((t.kcal * s).roundToInt(), r1(t.proteinG * s), r1(t.carbsG * s), r1(t.fatG * s), FoodGuess.Source.LOCAL)
        }
        var kcal = 0.0; var p = 0.0; var c = 0.0; var f = 0.0
        var matchedAny = false
        val parts = splitParts(n)
        val singleFood = parts.flatMap { matches(it) }.singleOrNull()
        for (part in parts) {
            val foods = matches(part)
            if (foods.isEmpty()) continue
            matchedAny = true
            val q = if (foods.size == 1) quantity(part, foods.first()) else quantity(part, null)
            for (food in foods) {
                kcal += food.kcal * q; p += food.proteinG * q; c += food.carbsG * q; f += food.fatG * q
            }
        }
        if (!matchedAny) return null
        val s = portionScale(portion, singleFood)
        return FoodGuess((kcal * s).roundToInt(), r1(p * s), r1(c * s), r1(f * s), FoodGuess.Source.LOCAL)
    }

    // ---- matching ----

    private val STOP = setOf("with", "and", "a", "an", "the", "of", "on", "in", "some", "my", "plus", "&")

    /** The pack meal this name is: the same words, or all of its words within a template with few others. */
    internal fun template(name: String, templates: List<MealTemplate>): MealTemplate? {
        val words = contentWords(name)
        if (words.size < 2) return null
        return templates.map { it to contentWords(it.name) }
            .filter { (_, tw) -> tw.containsAll(words) && words.size.toDouble() / tw.size >= 0.6 }
            .maxByOrNull { (_, tw) -> words.size.toDouble() / tw.size }?.first
    }

    private fun contentWords(s: String): Set<String> = words(s).filter { it !in STOP }.toSet()

    /** "Toast with butter, 2 eggs and a latte" → ["toast", "butter", "2 eggs", "a latte"] (as stemmed words). */
    private fun splitParts(s: String): List<String> =
        s.lowercase().split(Regex("""\s*(,|;|\+|&|\bwith\b|\band\b(?!\s+a\s+half)|\bplus\b)\s*""")).map { it.trim() }.filter { it.isNotEmpty() }

    /** The foods named in [part], longest phrase first, without overlaps ("chicken curry" beats "chicken"). */
    internal fun matches(part: String): List<LocalFood> {
        val w = words(part)
        val taken = BooleanArray(w.size)
        val found = mutableListOf<Pair<Int, LocalFood>>()
        for ((term, food) in TERMS) {
            val t = term
            var i = 0
            while (i + t.size <= w.size) {
                if ((0 until t.size).all { k -> !taken[i + k] && w[i + k] == t[k] }) {
                    (0 until t.size).forEach { k -> taken[i + k] = true }
                    if (found.none { it.second === food }) found += i to food
                    i += t.size
                } else i++
            }
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    private fun words(s: String): List<String> =
        s.lowercase().replace("½", " half ").replace(Regex("""[^a-z0-9./ ]"""), " ").split(' ').filter { it.isNotBlank() }.map(::stem)

    /** A plural-blind word: eggs → egg, berries → berry, potatoes → potato. */
    private fun stem(w: String): String = when {
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 4 && w.endsWith("oes") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") -> w.dropLast(1)
        else -> w
    }

    // ---- quantities ----

    private val NUMBER_WORDS = mapOf(
        "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "six" to 6.0, "seven" to 7.0,
        "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "dozen" to 12.0,
        "couple" to 2.0, "few" to 3.0, "double" to 2.0, "quarter" to 0.25,
    )
    private val GRAMS = Regex("""(\d+(?:[.,]\d+)?)\s*(g|gram|grams|ml|millilitre|millilitres|milliliter|milliliters)\b""")

    /**
     * How many typical portions [text] says: "2" → 2, "half" → 0.5, "one and a half" → 1.5, "a bowl" → 1, "1/2" → 0.5,
     * "large" × 1.3, "small" × 0.7. "150 g" scales [food]'s typical weight when one food is known. Kept to 0.1–20.
     */
    fun quantity(text: String, food: LocalFood? = null): Double {
        val t = text.lowercase().replace("½", " half ").trim()
        if (food != null) {
            GRAMS.find(t)?.let { m ->
                val g = m.groupValues[1].replace(',', '.').toDoubleOrNull()
                if (g != null && g > 0) return (g / food.grams).coerceIn(0.1, 20.0)
            }
        }
        val tokens = GRAMS.replace(t, " ").replace(Regex("""(\d)\s*x\b"""), "$1 ").replace(Regex("""\bx\s*(\d)"""), " $1")
            .split(Regex("""[^a-z0-9./]+""")).filter { it.isNotEmpty() }
        var n: Double? = null
        for (tok in tokens) {
            if (GRAMS.matches(tok)) continue
            val v = when {
                Regex("""\d+/\d+""").matches(tok) -> tok.split('/').let { (a, b) -> b.toDouble().takeIf { it > 0 }?.let { a.toDouble() / it } }
                Regex("""\d+(\.\d+)?""").matches(tok) -> tok.toDouble()
                else -> NUMBER_WORDS[tok]
            }
            if (v != null) { n = v; break }
        }
        val half = Regex("""\bhalf\b""").containsMatchIn(t)
        var q = when {
            half && n != null && Regex("""\band a half\b""").containsMatchIn(t) -> n + 0.5
            half && n == null -> 0.5
            n != null -> n
            else -> 1.0
        }
        if (Regex("""\b(large|big|huge)\b""").containsMatchIn(t)) q *= 1.3
        if (Regex("""\b(small|little|mini)\b""").containsMatchIn(t)) q *= 0.7
        return q.coerceIn(0.1, 20.0)
    }

    /** The portion field's scale (blank or "1 portion" → 1). */
    private fun portionScale(portion: String, food: LocalFood?): Double = if (portion.isBlank()) 1.0 else quantity(portion, food)

    private fun r1(d: Double) = (d * 10).roundToInt() / 10.0

    // ---- the table ----

    private fun f(portion: String, grams: Int, kcal: Int, p: Double, c: Double, fat: Double, vararg terms: String) =
        LocalFood(terms.toList(), portion, grams, kcal, p, c, fat)

    /** About 90 common foods at a typical portion (UK-leaning; values rounded from public nutrition tables). */
    val FOODS: List<LocalFood> = listOf(
        // breakfast and bread
        f("1 slice", 35, 95, 3.5, 16.0, 1.2, "toast", "bread", "slice of bread", "white bread", "brown bread", "wholemeal bread", "sourdough"),
        f("1 tsp", 10, 72, 0.1, 0.0, 8.1, "butter", "margarine", "spread"),
        f("1 tbsp", 15, 40, 0.0, 10.0, 0.0, "jam", "marmalade"),
        f("1 tbsp", 21, 64, 0.1, 17.0, 0.0, "honey"),
        f("1 tbsp", 16, 95, 4.0, 3.0, 8.0, "peanut butter", "almond butter"),
        f("1 egg", 50, 72, 6.3, 0.4, 4.8, "egg", "boiled egg", "poached egg"),
        f("1 egg", 46, 90, 6.3, 0.4, 7.0, "fried egg"),
        f("1 egg", 60, 100, 6.8, 1.0, 7.5, "scrambled egg"),
        f("2 eggs", 120, 200, 13.0, 1.0, 15.0, "omelette", "omelet"),
        f("1 rasher", 25, 60, 6.0, 0.0, 4.0, "bacon", "rasher", "bacon rasher"),
        f("1 sausage", 50, 150, 7.0, 5.0, 11.0, "sausage", "banger"),
        f("half a tin", 200, 160, 9.5, 26.0, 0.6, "baked bean", "bean"),
        f("1 bowl", 250, 220, 7.0, 35.0, 5.0, "porridge", "oatmeal", "oat"),
        f("1 bowl", 40, 150, 3.0, 33.0, 1.0, "cereal", "cornflake", "bran flake", "weetabix"),
        f("1 bowl", 50, 180, 5.0, 32.0, 3.0, "muesli"),
        f("1 bowl", 50, 225, 5.0, 30.0, 9.0, "granola"),
        f("1 pot", 150, 120, 8.0, 10.0, 5.0, "yoghurt", "yogurt", "greek yoghurt", "greek yogurt"),
        f("1 glass", 250, 120, 8.5, 12.0, 4.5, "milk", "glass of milk"),
        f("1 croissant", 60, 245, 5.0, 26.0, 13.0, "croissant", "pain au chocolat"),
        f("1 bagel", 90, 250, 10.0, 49.0, 1.5, "bagel"),
        f("1 pancake", 40, 90, 2.5, 12.0, 3.5, "pancake", "crepe"),
        f("1 waffle", 75, 220, 6.0, 25.0, 11.0, "waffle"),
        f("1 crumpet", 55, 100, 3.5, 20.0, 0.5, "crumpet"),
        f("1 muffin", 110, 400, 6.0, 52.0, 19.0, "muffin"),
        // fruit and veg
        f("1 banana", 120, 105, 1.3, 27.0, 0.4, "banana"),
        f("1 apple", 180, 95, 0.5, 25.0, 0.3, "apple"),
        f("1 orange", 150, 70, 1.3, 17.0, 0.2, "orange"),
        f("1 satsuma", 70, 35, 0.6, 8.5, 0.1, "satsuma", "clementine", "tangerine", "mandarin"),
        f("1 pear", 170, 100, 0.6, 26.0, 0.2, "pear"),
        f("1 handful", 80, 40, 0.6, 9.0, 0.3, "berry", "strawberry", "blueberry", "raspberry"),
        f("1 handful", 80, 55, 0.6, 14.0, 0.1, "grape"),
        f("half", 75, 120, 1.5, 6.0, 11.0, "avocado"),
        f("1 portion", 80, 30, 2.0, 5.0, 0.3, "vegetable", "veg", "broccoli", "carrot", "green", "green bean", "spinach", "salad leave"),
        f("1 portion", 80, 65, 4.5, 9.0, 1.0, "pea", "sweetcorn", "corn"),
        f("1 bowl", 200, 120, 4.0, 10.0, 7.0, "salad", "side salad"),
        // potatoes, grains, pasta
        f("1 potato", 250, 230, 6.0, 50.0, 0.4, "jacket potato", "baked potato"),
        f("1 portion", 175, 150, 3.5, 33.0, 0.2, "potato", "boiled potato", "new potato"),
        f("1 portion", 200, 200, 3.5, 30.0, 8.0, "mash", "mashed potato"),
        f("1 portion", 150, 400, 5.0, 52.0, 19.0, "chip", "fry", "french fry"),
        f("1 portion", 180, 300, 4.5, 45.0, 12.0, "roast potato"),
        f("1 bag", 25, 130, 1.5, 13.0, 8.0, "crisp", "packet of crisp"),
        f("1 portion", 180, 235, 4.5, 51.0, 0.5, "rice", "white rice", "brown rice", "boiled rice", "basmati"),
        f("1 portion", 250, 420, 9.0, 60.0, 15.0, "fried rice", "egg fried rice"),
        f("1 plate", 220, 350, 12.0, 70.0, 2.0, "pasta", "spaghetti", "penne", "macaroni", "fusilli"),
        f("1 plate", 400, 600, 30.0, 70.0, 20.0, "spaghetti bolognese", "bolognese", "spag bol"),
        f("1 portion", 350, 550, 28.0, 45.0, 28.0, "lasagne", "lasagna"),
        f("1 portion", 200, 280, 8.0, 50.0, 5.0, "noodle"),
        f("1 bowl", 500, 500, 25.0, 60.0, 17.0, "ramen", "pho"),
        f("1 naan", 90, 260, 8.0, 45.0, 5.0, "naan"),
        f("1 wrap", 60, 180, 5.0, 30.0, 4.5, "tortilla", "plain wrap"),
        f("1 portion", 150, 180, 7.0, 35.0, 1.0, "couscous", "quinoa"),
        // mains and lunches
        f("1 sandwich", 180, 400, 18.0, 40.0, 17.0, "sandwich", "sarnie", "toastie", "panini"),
        f("1 baguette", 250, 550, 24.0, 65.0, 20.0, "baguette", "sub"),
        f("1 wrap", 200, 420, 20.0, 45.0, 16.0, "wrap"),
        f("1 bowl", 300, 180, 6.0, 22.0, 7.0, "soup"),
        f("1 slice", 100, 270, 11.0, 33.0, 10.0, "pizza", "slice of pizza"),
        f("1 burger", 220, 550, 28.0, 40.0, 30.0, "burger", "hamburger", "cheeseburger"),
        f("1 hot dog", 150, 300, 11.0, 25.0, 17.0, "hot dog", "hotdog"),
        f("1 breast", 150, 245, 46.0, 0.0, 5.0, "chicken", "chicken breast", "grilled chicken", "roast chicken"),
        f("1 nugget", 17, 50, 2.5, 3.0, 3.0, "nugget", "chicken nugget"),
        f("1 steak", 200, 500, 50.0, 0.0, 32.0, "steak"),
        f("1 fillet", 130, 270, 27.0, 0.0, 18.0, "salmon", "salmon fillet"),
        f("1 fillet", 180, 400, 25.0, 25.0, 22.0, "fish", "battered fish", "cod", "haddock", "fish finger"),
        f("1 tin", 110, 120, 27.0, 0.0, 1.0, "tuna"),
        f("1 portion", 100, 100, 20.0, 1.0, 1.5, "prawn", "shrimp"),
        f("1 portion", 350, 450, 25.0, 20.0, 28.0, "curry", "chicken curry", "tikka masala", "korma", "jalfrezi"),
        f("1 bowl", 350, 400, 28.0, 30.0, 17.0, "chilli", "chili", "chilli con carne"),
        f("1 plate", 350, 400, 28.0, 40.0, 13.0, "stir fry", "stirfry"),
        f("1 plate", 600, 750, 45.0, 70.0, 30.0, "roast dinner", "sunday roast"),
        f("1 portion", 400, 500, 24.0, 45.0, 24.0, "shepherd pie", "cottage pie"),
        f("1 pie", 200, 500, 15.0, 40.0, 30.0, "pie", "pasty", "sausage roll"),
        f("1 slice", 150, 400, 13.0, 25.0, 28.0, "quiche"),
        f("1 burrito", 350, 650, 30.0, 75.0, 24.0, "burrito"),
        f("1 kebab", 400, 700, 35.0, 60.0, 35.0, "kebab", "doner"),
        f("1 piece", 30, 45, 2.0, 8.0, 0.3, "sushi", "maki", "nigiri"),
        f("1 dumpling", 25, 45, 2.0, 6.0, 1.5, "dumpling", "gyoza"),
        f("1 falafel", 17, 57, 2.3, 5.5, 3.0, "falafel"),
        f("2 tbsp", 30, 80, 2.4, 4.5, 6.0, "hummus", "houmous"),
        f("1 bowl", 250, 300, 18.0, 45.0, 5.0, "dal", "dhal", "lentil"),
        f("1 portion", 100, 145, 15.0, 3.0, 8.5, "tofu"),
        f("1 slice", 30, 120, 7.5, 0.0, 10.0, "cheese", "cheddar", "mozzarella", "feta", "halloumi"),
        f("1 slice", 30, 35, 5.5, 0.5, 1.2, "ham", "turkey slice"),
        f("1 tbsp", 15, 100, 0.2, 0.2, 11.0, "mayonnaise", "mayo"),
        f("1 tbsp", 17, 20, 0.2, 4.5, 0.0, "ketchup", "brown sauce"),
        f("1 tbsp", 14, 120, 0.0, 0.0, 14.0, "olive oil", "oil"),
        f("1 tsp", 4, 16, 0.0, 4.0, 0.0, "sugar"),
        // snacks and sweets
        f("1 bar", 45, 230, 3.0, 28.0, 12.0, "chocolate", "chocolate bar", "mars bar", "snicker", "kitkat", "twix"),
        f("1 biscuit", 13, 60, 0.8, 8.5, 2.7, "biscuit", "cookie", "digestive", "hobnob"),
        f("1 slice", 80, 300, 3.5, 40.0, 14.0, "cake", "brownie", "cheesecake"),
        f("1 doughnut", 75, 280, 4.0, 33.0, 15.0, "doughnut", "donut"),
        f("1 scone", 70, 250, 5.0, 37.0, 9.0, "scone"),
        f("1 flapjack", 80, 350, 4.5, 45.0, 17.0, "flapjack"),
        f("1 handful", 30, 180, 6.0, 5.0, 15.0, "nut", "almond", "peanut", "cashew", "walnut", "mixed nut"),
        f("1 bar", 60, 220, 20.0, 22.0, 7.0, "protein bar"),
        f("1 bar", 30, 120, 2.0, 20.0, 4.0, "cereal bar", "granola bar"),
        f("1 bag", 30, 150, 2.5, 18.0, 7.0, "popcorn"),
        f("1 scoop", 60, 120, 2.0, 14.0, 6.5, "ice cream"),
        // drinks
        f("1 regular", 350, 190, 10.0, 15.0, 10.0, "latte"),
        f("1 regular", 250, 130, 7.0, 10.0, 7.0, "cappuccino", "flat white"),
        f("1 cup", 250, 2, 0.3, 0.0, 0.0, "coffee", "black coffee", "americano", "espresso"),
        f("1 mug", 250, 20, 1.0, 1.5, 0.8, "tea", "cuppa", "cup of tea"),
        f("1 mug", 250, 200, 8.0, 27.0, 7.0, "hot chocolate"),
        f("1 glass", 250, 110, 1.7, 26.0, 0.5, "orange juice", "apple juice", "juice"),
        f("1 bottle", 250, 140, 1.5, 32.0, 0.5, "smoothie"),
        f("1 can", 330, 140, 0.0, 35.0, 0.0, "cola", "coke", "fizzy drink", "soda", "lemonade"),
        f("1 shake", 300, 200, 25.0, 12.0, 5.0, "protein shake", "shake"),
        f("1 pint", 568, 240, 2.0, 20.0, 0.0, "beer", "lager", "ale", "pint", "cider"),
        f("1 glass", 175, 160, 0.1, 5.0, 0.0, "wine", "red wine", "white wine", "prosecco"),
    )

    /** Every term as stemmed words, longest first, so "chicken curry" is tried before "chicken". */
    private val TERMS: List<Pair<List<String>, LocalFood>> =
        FOODS.flatMap { food -> food.terms.map { words(it) to food } }.sortedByDescending { it.first.size }
}
