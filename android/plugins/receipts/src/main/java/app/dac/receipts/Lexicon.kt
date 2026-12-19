package app.dac.receipts

/*
 * Words that turn up on bills, for putting names right.
 *
 * Text recognition gets most letters of a word and slips on one ("PANNER", "COFFE", "lomon",
 * "Wor ld"). A name is only ever nudged to a word in this list when exactly one word here is a
 * single slip away (or two pieces join into one): anything unusual is left as printed, since a
 * shop's own dish names are often spelt their own way and that's what the person will recognise.
 */

private val menuWords = """
    a la al and with without no extra less more add on of in the plain special regular large medium small half full single double triple
    combo meal plate plates piece pieces pcs cup cups glass bottle can pack box bowl portion mini jumbo family
    veg nonveg non vegetarian egg chicken mutton lamb beef pork fish prawn prawns crab squid seafood paneer tofu mushroom mushrooms
    soya potato aloo gobi cauliflower peas mattar matar palak spinach corn baby bhindi okra brinjal baingan cabbage carrot beans onion tomato
    garlic ginger chilli chili pepper capsicum lemon lime mint coriander cheese butter ghee cream curd yogurt yoghurt malai makhani masala
    tikka tandoori tandoor kadai kadhai karahi handi do pyaza dopiaza korma kofta vindaloo rogan josh keema kheema kebab kabab seekh shami
    reshmi hariyali achari afghani lababdar jalfrezi chettinad kolhapuri hyderabadi lucknowi awadhi mughlai punjabi kashmiri malabar kerala
    goan bengali madras amritsari peshawari manchurian chilly schezwan szechuan sichuan hakka kung pao sweet sour garlic honey crispy dry gravy
    fried fry roast roasted grilled grill steamed boiled baked smoked stuffed spicy hot cold iced chilled fresh salted classic house signature
    biryani biriyani pulao pulav rice jeera fried noodles noodle chowmein chow mein hakka chopsuey choupsy momo momos dimsum dumpling dumplings
    spring roll rolls wrap wraps shawarma burger burgers sandwich sandwiches toast pizza pasta penne spaghetti alfredo arrabbiata lasagne
    fries wedges nuggets wings strips popcorn zinger bucket bun buns bread pav bhaji vada idli dosa masala uttapam upma pongal sambar chutney
    rasam appam puttu parotta paratha porotta roti chapati chapathi naan nan kulcha bhatura puri poori phulka rumali lachha laccha missi
    dal daal dhal tadka fry makhani rajma chole chana chhole kadhi pakora pakoda samosa kachori dhokla khaman thali meals mini lunch dinner
    breakfast brunch soup salad starter starters main course dessert desserts sweet sweets ice icecream sundae brownie cake pastry muffin
    cookie cookies donut doughnut waffle pancake gulab jamun rasgulla rasmalai kheer halwa kulfi falooda payasam jalebi ladoo laddu barfi
    tea chai coffee cappuccino latte espresso americano mocha macchiato filter cold brew milkshake shake shakes smoothie lassi buttermilk
    chaas juice juices soda lemonade mojito cooler water mineral soft drink drinks coke pepsi sprite fanta thums limca mirinda beer wine
    whisky vodka rum gin cocktail mocktail oreo kitkat chocolate vanilla strawberry mango pineapple watermelon orange apple banana grape
    guava papaya chikoo sapota coconut tender badam almond kesar pista dry fruit fruits nut nuts caramel hazelnut blueberry butterscotch
    omelette omelet bhurji boiled poached scrambled sunny side up english continental chinese indian italian mexican thai tandoori arabian
    nachos tacos burrito quesadilla salsa hummus falafel pita mayo mayonnaise ketchup sauce dip extra topping toppings cheesy loaded peri
    service charge packing delivery parcel takeaway dine table water bottle
    black white green red sugar salt sugarfree american roast lemon cutlet fingers platter sizzler tikki
    """

private val shopWords = """
    restaurant restaurants cafe cafeteria coffee house hotel hotels bar pub brewpub brewery bistro diner kitchen dhaba mess canteen bakery
    bakers sweets sweet shop stall stores store mart supermarket hypermarket market fresh foods food world court plaza mall centre center
    pharmacy medical medicals chemist general provision provisions traders enterprises bhavan bhawan bhojanalaya vilas sagar palace
    grand inn lodge lodging resort residency tea juice chaat corner point junction express hub point lounge grill grills biryani
    """

private val words: Set<String> = (menuWords + " " + shopWords).split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()

/** A word bills use for food, drink or a shop: never a misread of some other label ("Water" isn't "Waiter"). */
internal fun isBillWord(w: String) = w in menu

/** A word that names something bought, as a label for a sum doesn't ("Coffee", not "Extra" or "Service"). */
internal fun isThing(w: String) = w.length >= 3 && w in menu && w !in describing
private val describing = setOf("and", "with", "without", "extra", "less", "more", "add", "the", "plain", "special", "regular", "large", "medium", "small", "half", "full", "single", "double", "triple", "pack", "box",
    "portion", "family", "fresh", "classic", "house", "signature", "cold", "hot", "dry", "side", "main", "course", "service", "charge", "packing", "delivery", "parcel", "takeaway", "dine", "table", "top", "shake", "down")

private val menu: Set<String> = menuWords.split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()

/** Words that mark a shop's name ("… Restaurant", "… Cafe", "… Stores"). */
internal val businessWords: Set<String> = shopWords.split(Regex("""\s+""")).filter { it.length >= 3 }.toSet() - setOf("tea", "coffee", "fresh", "sweet", "point", "grand", "world")

/** Spellings fixed whole (common menu misspellings and recogniser favourites). */
private val respell = mapOf("panner" to "paneer", "koftha" to "kofta", "chapathi" to "chapati", "biriyani" to "biryani", "porotta" to "parotta", "coffe" to "coffee")

/**
 * Letters a recogniser mistakes for each other (round letters, thin strokes, n/m/h). A slip
 * between two others is a different word, not a misreading: "Sambal" isn't a misread "Sambar",
 * nor "Gulai" of "Gulab", and both are real dishes.
 */
private val lookAlike = setOf("ao", "oe", "ce", "co", "il", "lt", "it", "ij", "nm", "nh", "uv", "vy", "bh", "gq", "ft", "ck", "kx", "cl")
private fun alike(x: Char, y: Char) = "$x$y" in lookAlike || "$y$x" in lookAlike

private fun oneSlip(a: String, b: String): Boolean {
    if (a == b) return false
    if (kotlin.math.abs(a.length - b.length) > 1) return false
    if (a.length == b.length) {
        val diff = a.indices.filter { a[it] != b[it] }
        // one letter misread as one that looks like it, or two neighbours swapped (handwriting)
        return (diff.size == 1 && alike(a[diff[0]], b[diff[0]])) ||
            (diff.size == 2 && diff[1] == diff[0] + 1 && a[diff[0]] == b[diff[1]] && a[diff[1]] == b[diff[0]])
    }
    // a letter lost or doubled, next to its twin or a look-alike ("Coffe", "Stal", "Tripple", "Chiken"); "Creamy" isn't "Cream"
    val (s, l) = if (a.length < b.length) a to b else b to a
    var i = 0
    while (i < s.length && s[i] == l[i]) i++
    if (s.substring(i) != l.substring(i + 1)) return false
    fun twin(k: Int) = k in l.indices && (l[i] == l[k] || alike(l[i], l[k]))
    return twin(i - 1) || twin(i + 1)
}

/** Keeps the way the original was written: CAPS, Capitalised or lower. */
private fun likeCase(original: String, word: String): String = when {
    original.length > 1 && original == original.uppercase() -> word.uppercase()
    original.first().isUpperCase() -> word.replaceFirstChar { it.uppercase() }
    else -> word
}

/** The single listed word one slip from [w] (lowercase), if there's exactly one. */
private fun closest(w: String): String? {
    respell[w]?.let { return it }
    if (w in words || w.length < 4 || w in wholeWords) return null
    // short words only ever grow into a shop word ("Stal" -> "Stall")
    if (w.length == 4) return businessWords.filter { it.length == 5 && oneSlip(w, it) }.singleOrNull()
    // a plural of a listed word is a word too ("Apples", "Momos")
    if ((w.endsWith("s") && w.dropLast(1) in words) || (w.endsWith("es") && w.dropLast(2) in words)) return null
    val hits = words.filter { kotlin.math.abs(it.length - w.length) <= 1 && it.length >= 4 && oneSlip(w, it) }
    return hits.singleOrNull()
}

/**
 * Whether the 1 at [at] in [s] is a number: in "B1G1" (buy one, get one), after a letter on its
 * own ("Vitamin B1", but "500 m1" is ml), or after a whole word ("Combo1"); not a misread l ("Al1", "Natura1").
 */
private fun numbered(s: String, at: Int): Boolean {
    val from = (at downTo 1).firstOrNull { !s[it - 1].isLetterOrDigit() } ?: 0
    val to = (at until s.length).firstOrNull { !s[it].isLetterOrDigit() } ?: s.length
    val word = s.substring(from, to)
    if (Regex("""(?i)(?:[a-z]\d){2,}""").matches(word)) return true
    if (at != to - 1) return false
    val before = word.dropLast(1)
    return (before.length == 1 && before.uppercase() !in setOf("A", "I", "M")) || before.lowercase() in words && before.length > 2
}

/** Digits standing in for letters inside a word: "NO0DLES" → "NOODLES", "Al1" → "All". */
fun lettersFromDigits(s: String): String = s
    // (not a size: "500ml" keeps its zeros)
    .replace(Regex("""(?<=[A-Z])0|(?<!\d)0(?=[A-Z]{2})"""), "O")
    .replace(Regex("""(?<=[a-z])0|(?<!\d)0(?=[a-z]{2})"""), "o")
    .replace(Regex("""(?<=[A-Za-z])1(?=[A-Za-z]|\b)""")) { m -> if (numbered(s, m.range.first)) "1" else "l" }
    .replace(Regex("""(?<=[A-Za-z])5(?=[A-Za-z])"""), "s")

/**
 * [name] with recognition slips put right: digits inside words read back as letters
 * ("NO0DLES"), split words joined ("Wor ld"), and words one slip from a listed word fixed.
 */
fun correctName(name: String): String {
    var s = lettersFromDigits(name)
    val parts = s.split(' ').filter { it.isNotEmpty() }.toMutableList()
    // two pieces of one word
    var i = 0
    while (i < parts.size - 1) {
        val a = parts[i]; val b = parts[i + 1]
        val joined = (a + b).lowercase()
        if (a.all { it.isLetter() } && b.all { it.isLetter() } && joined in words && a.lowercase() !in words && b.lowercase() !in words) {
            parts[i] = likeCase(a, joined); parts.removeAt(i + 1)
        } else i++
    }
    s = parts.joinToString(" ") { p ->
        val m = Regex("""^([^A-Za-z]*)([A-Za-z]+)([^A-Za-z]*)$""").find(p) ?: return@joinToString p
        val (pre, core, post) = m.destructured
        val fix = closest(core.lowercase()) ?: return@joinToString p
        pre + likeCase(core, fix) + post
    }
    return s
}

/** Little words that stay lowercase inside a name ("Dal Fry with Rice", "Cup of Tea"). */
private val joiners = setOf("and", "with", "of", "in", "on", "the", "for", "or", "to", "n", "a")
/** Short capitals that are abbreviations, kept as printed. */
private val keptCaps = setOf("kfc", "mrp", "gst", "cgst", "sgst", "igst", "bbq", "xl", "xxl", "ac", "tv", "usb", "led", "evm", "mfy", "hd", "pu", "pvc", "dj", "ii", "iii", "iv", "nh")
/** Sizes after a number: "500ML" and "500Ml" are both "500ml". */
private val sizeUnit = Regex("""^(\d+(?:[.,]\d+)?)(ml|l|ltr|g|gm|gms|kg|kgs|pcs|pc|cm|mm|oz)$""", RegexOption.IGNORE_CASE)

/**
 * One way of writing every name, whatever the bill did: each word capitalised ("TANDOORI
 * chicken" and "Tandoori CHICKEN" both become "Tandoori Chicken"), little joining words in
 * lowercase, abbreviations ("KFC", "BBQ", "PP") and names with their own capitals ("McSpicy")
 * kept, sizes in lowercase ("500ml", "1kg").
 */
fun tidyCase(name: String): String {
    var first = true
    return name.split(' ').joinToString(" ") { token ->
        if (token.isEmpty()) return@joinToString token
        val out = token.split('-').joinToString("-") { piece -> tidyWord(piece, first) }
        if (token.any { it.isLetterOrDigit() }) first = false
        out
    }
}

private fun tidyWord(piece: String, first: Boolean): String {
    val m = Regex("""^([^A-Za-z0-9]*)([A-Za-z0-9'.&]*?)([^A-Za-z0-9]*)$""").find(piece) ?: return piece
    val (pre, core, post) = m.destructured
    if (core.isEmpty()) return piece
    sizeUnit.find(core)?.let { u ->
        val unit = u.groupValues[2].lowercase().let { if (it == "l") "L" else it }
        return pre + u.groupValues[1] + unit + post
    }
    val letters = core.filter { it.isLetter() }
    if (letters.isEmpty() || core.any { it.isDigit() }) return piece
    val lower = core.lowercase()
    val allUpper = letters.all { it.isUpperCase() }
    val allLower = letters.all { it.isLowerCase() }
    // its own capitals inside it ("McSpicy", "MahaMac", "iPhone"): written that way on purpose
    if (!allUpper && !allLower && !(letters.first().isUpperCase() && letters.drop(1).all { it.isLowerCase() })) return piece
    val word = when {
        !first && lower in joiners -> lower
        allUpper && lower in keptCaps -> core
        // two capitals ("PP", "HT", "BU"): an abbreviation, unless it's a word
        allUpper && letters.length <= 2 && lower !in setOf("of", "in", "on", "to", "do", "da", "de", "la", "al", "up", "no") -> core
        // three with no vowel ("CBD", "PCH", "SML"): an abbreviation
        allUpper && letters.length == 3 && letters.none { it.lowercaseChar() in "aeiouy" } && !isBillWord(lower) -> core
        else -> lower.replaceFirstChar { it.uppercase() }
    }
    return pre + word + post
}

/**
 * Words of their own one letter from a listed one, and not a slip of it: "Old" beside "Gold" and
 * "Cod", and things sold and shops' names ("Spray paint" isn't "point", "Broad beans" "bread",
 * "Snake gourd" "shake", nor a "Coco Outlet" a "cutlet").
 */
private val wholeWords = (
    "back cab cod din hand hose inner late man men old our past pit raw range ream sake set wig " +
        "bengal bindi broad butler centro cesar cheer enter fable fender filler gloss hindi karma manga meats organ outlet paint " +
        "popper scour slide snake snakes vials villas wafer waiter walter"
    ).split(' ').toSet()

/**
 * A word in one name that's another name's word with a letter lost ("Panang Curry Beef Stew Sop"
 * on a bill that prints "Noodle Soup" twice): the bill's own spelling. Only a lost letter, and
 * only toward a listed word the bill prints more often, so a dish spelt its own way stays as it
 * is ("Sop Buntut" on a bill with no "Soup"), and a word of its own does too ("Ice Cream" beside
 * two kinds of "Rice", "Hair Oil" beside two chairs).
 */
fun sameSpelling(names: List<String>): List<String> {
    val seen = names.flatMap { n -> n.split(' ').filter { w -> w.length >= 4 && w.all { it.isLetter() } }.map { it.lowercase() } }
        .groupingBy { it }.eachCount()
    fun lostOne(short: String, long: String) = long.length == short.length + 1 && long.indices.any { k -> long.removeRange(k, k + 1) == short }
    return names.map { n ->
        n.split(' ').joinToString(" ") { w ->
            val lw = w.lowercase()
            if (w.length < 3 || !w.all { it.isLetter() } || lw in seen || lw in words || lw in wholeWords) return@joinToString w
            // (not a plural: "Taco" beside "Tacos" is one of them)
            val hit = seen.filter { (word, count) -> count >= 2 && word in words && lostOne(lw, word) && word != lw + "s" }.keys.singleOrNull() ?: return@joinToString w
            likeCase(w, hit)
        }
    }
}
