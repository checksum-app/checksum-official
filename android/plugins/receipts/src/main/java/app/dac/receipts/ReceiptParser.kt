package app.dac.receipts

import java.math.BigDecimal
import java.time.LocalDate

/*
 * Reading a receipt: what each row is, and what it says.
 *
 * Every row gets a kind from its words and its numbers: an item, the subtotal, a tax, a
 * charge, a discount, the round-off, a tip, the total, how it was paid, or details that
 * aren't money at all (bill number, GSTIN, date, phone). Words are matched forgivingly,
 * since recognition misreads letters ("T0TAL", "Sub-tota1"), and receipts say the same
 * thing many ways ("Net payable", "Amount due", "To pay"). Items then get their quantity
 * and name, prices split over two rows are put back together, and the whole is handed to
 * [reconcile], which checks the sums.
 *
 * Tuned against public receipt datasets (CORD, SROIE: about 800 real bills from shops and
 * restaurants) as well as the phone photos in the tests.
 */

enum class Kind { ITEM, SUBTOTAL, TOTAL, TAX, CHARGE, DISCOUNT, ROUND, TIP, PAYMENT, META, HEADER, TEXT }

/** One item as read. [amount] is the line's total (quantity × price), in minor units. */
data class ReadItem(
    val name: String,
    val amount: Long,
    val quantity: Int = 1,
    val confidence: Float = 1f,
    /** How many subtotals and totals were printed above it: a section's total covers only what's above it. */
    val after: Int = 0,
    /**
     * What the row's own rate times its quantity comes to, when that isn't [amount] ("SHAMPOO
     * 283.00  1  233.00"): one of the two is misread, and the bill's total says which.
     */
    val alt: Long? = null,
    /** Which row of the bill it's on. */
    val row: Int = -1,
    /** Its row gave a quantity or a rate, as a line for something bought does and a total doesn't. */
    val counted: Boolean = false,
)

/**
 * A line between the items and the total: tax, a charge, a discount, the round-off. [amount]
 * is signed the way it moves the total. [after] is how many totals were printed above it:
 * "Total 1,529 / CGST / SGST / Total To Pay 1,606" has its taxes after the first total and
 * before the second, so they lead to the second.
 */
data class Adjustment(val kind: Kind, val amount: Long, val after: Int = 0, val row: Int = -1)

/**
 * A sum printed on the bill, in the order printed. Labels don't agree from bill to bill
 * ("Gross Amount" is the subtotal on one and the final figure on another), so [label] is only
 * a hint: 0 for a subtotal's words, 1 for a plain total, 2 for a grand total's.
 */
data class PrintedSum(
    val amount: Long,
    val label: Int,
    /** Another way to read it: "8600" on a bill priced in paise may be 86.00 with its point lost. */
    val alt: Long? = null,
    /** Printed as a whole number, no point or paise ("Total 3322"): its paise may have been lost. */
    val whole: Boolean = false,
    val row: Int = -1,
)

/** Everything read off a receipt, before the sums are checked. Amounts in minor units. */
data class RawReceipt(
    val merchant: String? = null,
    val date: String? = null,
    val currency: String? = null,
    val items: List<ReadItem> = emptyList(),
    val subtotals: List<Long> = emptyList(),
    val taxes: List<Long> = emptyList(),
    val charges: List<Long> = emptyList(),
    val discounts: List<Long> = emptyList(),
    /** Round-off, signed. */
    val roundOff: Long = 0,
    val tips: List<Long> = emptyList(),
    /** Every amount labelled as a total, top to bottom, with how strongly it's labelled (grand/net/payable). */
    val totals: List<Pair<Long, Boolean>> = emptyList(),
    /** The receipt says its prices include tax. */
    val taxIncluded: Boolean = false,
    /** Mean recognition confidence of the rows used. */
    val ocrConfidence: Float = 1f,
    /** Tax, charges, discounts and round-off in the order printed (the parser's; [taxes] and the rest are for simpler sources). */
    val adjustments: List<Adjustment> = emptyList(),
    /** What was handed over (cash, card, UPI) and what came back: tendered less change is the total. */
    val paid: List<Long> = emptyList(),
    val change: List<Long> = emptyList(),
    /** Every subtotal and total, top to bottom; [Adjustment.after] counts these. */
    val sums: List<PrintedSum> = emptyList(),
    /** A kitchen order ticket (KOT): what was ordered, with no prices. */
    val orderSlip: Boolean = false,
    /** Priced rows left out of [items] for a word on them. */
    val aside: List<Aside> = emptyList(),
    /** Every priced row in the order printed, as the words took it, for working the bill out from its sums. */
    val entries: List<Entry> = emptyList(),
    /** Worked out from the sums ([solve]): money off that no line says, and lines that turned out not to be something bought. */
    val offer: Offer? = null,
    val left: List<ReadItem> = emptyList(),
    val mended: List<Mended> = emptyList(),
    /** Worked out from the sums: what was handed over less the change, when that isn't what the bill came to. */
    val owedOut: Long? = null,
)

/** A price the bill's sums say was misread: what it was [read] as, and what's [used]. */
data class Mended(val name: String, val read: Long, val used: Long)

/**
 * A priced row that isn't among the items because of a word on it ("Tea Time Cake 120", the
 * "time" a bill is printed with), and how many items were read above it. Nearly always it's the
 * bill's own business; when it's just what the total is short by, it was something bought.
 * Or one taken off the bill for its word, with no minus printed ("Gift voucher  500.00"): [instead]
 * is what it was read as, which goes when it's put back.
 */
data class Aside(val item: ReadItem, val at: Int, val instead: Adjustment? = null) {
    /** What the bill comes to with it bought, over what it does without. */
    val gain get() = item.amount - (instead?.amount ?: 0L)
}

// ---- words ----

/** Lowercase, digits that are really letters fixed ("t0tal" -> "total"), punctuation to spaces. */
private fun words(s: String): String =
    s.lowercase()
        // a word printed letter-spaced ("T O T A L", "T 0 T A L"): one word
        .replace(spacedOut) { m -> if (m.value.count { it in 'a'..'z' } < 3) m.value else m.value.filter { !it.isWhitespace() }.replace('0', 'o').replace('1', 'l') }
        .replace(Regex("""(?<=[a-z])0|0(?=[a-z])"""), "o")
        .replace(Regex("""(?<=[a-z])1|1(?=[a-z])"""), "l")
        .replace(Regex("""(?<=[a-z])5(?=[a-z])"""), "s")
        .replace(Regex("""[^a-z0-9%@&/ ]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

/** Four or more single letters in a row, a space or two between ("t 0 t a l"); at least three of them letters. */
private val spacedOut = Regex("""(?<![a-z0-9])(?:[a-z01]\s{1,3}){3,}[a-z01](?![a-z0-9])""")

/**
 * Words on things people buy that are one letter from a bill's own labels ("Pound cake" isn't
 * "Round", nor "USB cable" "Table"): never taken for a slip of them.
 */
private val ownWords = setOf(
    "ground", "pound", "sound", "bound", "found", "wound", "mount", "cable", "tablet", "border", "watch", "patch", "match", "catch",
    "latch", "tank", "shank", "serve", "writer", "royalty", "visor", "taken", "parcel", "bath", "hatch", "stable", "older", "quest",
    "lovers", "saver", "savers", "shaved", "mobil",
)

/**
 * Things bought whose names have a bill's label in them: a "greeting card" isn't how it was
 * paid, a "mosquito net" isn't the net amount, "table fan" isn't a table's number. Matched on
 * [words], and taken out before a row's kind is worked out, so "Greeting card  disc -10.00" is
 * still money off.
 */
private val thingsBought = Regex(
    listOf(
        """(?:greeting|birthday|anniversary|invitation|wedding|memory|sim|micro sd|sd|id|identity|playing|visiting|business|post|score|metro|graphics|trading|flash|thank you|photo) cards?""",
        """cards? (?:holder|game|reader|sleeves?|stock|board|paper|wallet)""", "cash (?:box|bag)",
        """(?:mosquito|hair|fishing|shrimp|badminton|tennis|football|cargo) net""", "net (?:bag|cloth|saree|curtain|fabric)",
        """new balance (?=(?:[a-z]+ )?(?:shoes?|sneakers?|trainers?|socks|cap|tee)\b)""", "balance (?:beam|bike|ball|board)", """colgate (?:[a-z]+ )?total""",
        // the whisky, not a tax of 69 rupees ("VAT 69.00")
        """vat 69(?= [a-z]| \d{1,2}[\do] ?ml| \d{3,}| \d+ \d+)(?! \d{2}$)""",
        """(?:offer|promo) (?:meals?|combos?|pack|box|bucket)""", "tip top", """(?:cotton|filter|nail|hookah|asparagus|beef|steak|chicken) tips?""",
        """(?:oil|battery|tyre|tire|filter|coolant|brake|plug|blade|bulb|strap) change""", "change purse",
        """(?:fry|frying|sauce|saute|tawa|grill|baking|cake|milk|non ?stick|sweet|meetha|mitha|sada|saada|banarasi|calcutta|kolkata|maghai|masala|chocolate|fire|ice|gulkand|pizza|dosa|tadka) pan""",
        """pan (?:masala|asian|cakes?|pizzas?|fried|seared|shake|kulfi|ice cream|mousse|shots?|pasand)""",
        """table (?:fan|cloth|mats?|lamp|top|runner|spoons?|knife|tennis|salt|butter|napkins?|stand)""",
        """(?:phone|mobile) (?:case|covers?|back|chargers?|stand|holder|cable|pouch|glass|guard|screen|battery|grip|adapter|strap|repair)""",
        """(?:ear|head) phones?""", """(?:mobile|pillow|car|bike|bed|seat|cushion|sofa|book|laptop|scooter|mattress|quilt|duvet|tv|fridge|back|helmet|ac) covers?""",
        """dates? (?:shake|milkshake|cake|roll|syrup|palm|bar|walnut|pudding|milk|almond|halwa|laddu|ladoo|chutney)""", """(?:arabian|kimia|medjool|ajwa) dates?""",
        "guest (?:towel|soap|slippers?)", "pin (?:cushion|board)", """(?:safety|hair|bobby|push|rolling|saree|drawing) pins?""", "time ?pass",
        """(?:bill|accounts?|receipt|invoice|order|address|cash|memo) (?:books?|pads?|cubes?)""",
        """round (?:neck|plate|table|bowl|tray|brush|bottom|cut|steak|cake|box|mirror|cushion|file|glass|tin|pot|head)""",
        """less (?:sugar|spicy|spice|ice|oil|oily|salt|sweet|fat|ghee|masala|milk|sodium)""",
        // ("Bone less chicken", "Seed less grapes": nothing off)
        """(?:bone|seed|skin|stain|sugar|fat|sleeve|seam|cord|wire|tube|strap|paper|odou?r) less""", "packing tape",
        """(?:cutting|grinding|flap|sanding|polishing|diamond|clutch|brake|hard|compact|flying) discs?""", "disc (?:brakes?|pads?|rotor|plate|player)",
        """(?:voucher|coupon) (?:books?|pads?)""",
    ).joinToString("|", """\b(?:""", """)\b"""),
)

/** [words], with the names of things bought made plain, for telling what kind of row it is. */
private fun labelWords(s: String): String = words(s).let { w -> thingsBought.replace(w, " thing ").replace(Regex("""\s+"""), " ").trim() }

private fun near(a: String, b: String): Boolean {
    if (a == b) return true
    if (b.length < 5 || kotlin.math.abs(a.length - b.length) > 1) return false
    // a word of its own ("water", one letter from "waiter"), not a slip
    if (isBillWord(a) || a in ownWords) return false
    // one edit apart
    var i = 0; var j = 0; var edits = 0
    while (i < a.length && j < b.length) {
        if (a[i] == b[j]) { i++; j++; continue }
        if (++edits > 1) return false
        when {
            a.length > b.length -> i++
            a.length < b.length -> j++
            else -> { i++; j++ }
        }
    }
    return edits + (a.length - i) + (b.length - j) <= 1
}

/** Whether [w] (already passed through [words]) contains [phrase], word by word, forgiving one typo per long word. */
private fun has(w: String, phrase: String): Boolean {
    val ws = w.split(' ')
    val ps = phrase.split(' ')
    if (ps.size > ws.size) return false
    return (0..ws.size - ps.size).any { i -> ps.indices.all { k -> near(ws[i + k], ps[k]) } }
}

private fun hasAny(w: String, phrases: List<String>) = phrases.any { has(w, it) }

/** Exact words only: for words one letter from others that mean something else ("change", "charge"). */
private fun hasExactly(w: String, phrases: List<String>) = phrases.any { p -> (" $w ").contains(" $p ") }

private val payWords = listOf("razorpay", "razor pay", "paypal", "amazon pay", "sodexo", "pluxee", "cash", "card", "visa", "mastercard", "master card", "amex", "rupay", "upi", "gpay", "google pay", "paytm", "phonepe", "phone pe", "bhim", "tendered", "cash tender", "tender amount", "paid", "amount received", "received", "refund", "credit card", "debit card", "net banking", "debit", "debet", "edc", "tunai", "payment", "cc offline", "card offline")
private val changeWords = listOf("change", "changed", "change due", "kembalian", "kembali", "balance returned", "return amount")
private val roundWords = listOf("round off", "roundoff", "rounding", "round", "r off", "rnd off", "rounded")
private val discountWords = listOf("discount", "disc", "less", "savings", "you saved", "saved", "coupon", "promo", "offer", "voucher", "cashback", "loyalty", "concession", "rebate", "waiver", "deduction")
private val taxWords = listOf("gst", "cgst", "sgst", "igst", "utgst", "vat", "tax", "taxes", "cess", "hst", "pst", "sales tax", "service tax")
private val chargeWords = listOf("service charge", "svc charge", "service chg", "serv charge", "packing", "packaging", "delivery", "convenience", "platform fee", "surcharge", "handling")
private val floorLine = Regex("""\b(?:ground|lower|upper|first|second|third|1st|2nd|3rd|\d{1,2}th) (?:floor|flr)\b""")
/** A shop's own bag or container, sold at the till; a "school bag" or a "food container" is a thing bought. */
private val carryBag = Regex("""\b(?:carry|paper|poly|polythene|plastic|shopping|cloth|jute|non woven|eco) ?bags?\b|\b(?:bags?|containers?) (?:charges?|fees?|chgs?|cost)\b|^(?:bags?|containers?)(?: \d.*)?$""")
private fun aBagCharge(w: String) = carryBag.containsMatchIn(w)
/**
 * The round-off. "Round" on its own is one only when it's the row's label or under a rupee
 * ("Round 0.40"): a "Round neck tee 499.00" is clothing, and "Round bread 5.00" bread.
 */
private fun isRoundOff(w: String, text: String): Boolean =
    hasAny(w, roundWords - "round") || has(w, "round") && ((numbersIn(fixDigits(text)).lastOrNull()?.minor ?: 0L) <= 100 ||
        w.split(' ').none { it.length >= 4 && it[0].isLetter() && !near(it, "round") && it !in setOf("amount", "diff", "difference", "adjustment", "less", "plus", "value", "bill", "cash", "total") })
private val tipWords = listOf("tip", "tips", "gratuity")
private val subtotalWords = listOf("sub total", "subtotal", "sub tot", "subtot", "subttl", "item total", "items total", "basic amount", "gross amount", "gross total", "taxable amount", "taxable value", "total before tax", "amount before tax", "net value",
    "excluding gst", "excl gst", "exclusive of gst", "excluded gst", "excluding tax", "excl tax", "before gst", "without gst", "without tax", "amt excl", "amount excl")
private val strongTotalWords = listOf(
    "grand total", "grandtotal", "net amount", "net total", "nett total", "net payable", "amount payable", "total payable", "payable", "to pay",
    "amount due", "balance due", "total due", "due", "bill amount", "total amount", "final amount", "grand tot", "g total", "total rounded",
    "rounded total", "total after", "jumlah", "un paid", "unpaid", "not paid", "to be paid", "to collect", "you pay", "please pay", "bill value", "invoice value", "final total",
    // tolls, parking, taxis: the fare is the bill
    "fare", "total fare", "total charges", "parking fee", "toll fee",
)
private val totalWords = listOf("total", "tot", "amount", "amt", "net", "balance")
/** Words that sum up a bill more often than they name a thing bought: a hint for [solve], not a label. */
private val sumHints = setOf("pay", "paid", "payable", "pybl", "bill", "billed", "collect", "collected", "final", "value", "nett", "gross", "sum", "settle", "settlement", "owed", "owing", "grand", "total", "amount", "due", "receivable", "rounded", "cost", "charged", "topay")
private val notMoneyTotals = listOf("total qty", "total quantity", "total items", "total item", "no of items", "items", "qty", "total no", "total pcs", "item count", "qty count")
private val metaWords = listOf(
    "date", "dt", "time", "bill no", "bill", "invoice", "inv", "receipt no", "order", "token", "table", "tbl", "kot", "cashier", "server",
    "steward", "waiter", "guest", "guests", "pax", "covers", "gstin", "gst no", "gst in", "fssai", "cin", "pan", "phone", "ph", "mob", "mobile",
    "tel", "email", "www", "http", "thank", "thanks", "visit", "counter", "terminal", "txn", "ref", "auth", "approval", "hsn", "sac", "trn",
    "card no", "a/c", "account", "batch", "mid", "tid", "rrn", "customer", "address", "pin", "state code", "place of supply", "memo", "cash memo",
    // how it was ordered, printed over the first item
    "dine in", "dinein", "take away", "takeaway", "eat in", "home delivery",
)
/** The same, word by word, with those that go with them on a label ("Bill No : 4821", "Table 5"). */
private val metaParts by lazy { (metaWords + payWords + headerWords).flatMap { it.split(' ') }.toSet() + setOf("number", "type", "mode", "count", "name", "id") -
    setOf("take", "away", "takeaway", "home", "delivery") }
private val headerWords = listOf("item", "items", "description", "particulars", "qty", "quantity", "rate", "price", "amount", "amt", "total", "mrp", "sl", "sno", "s no", "no", "value", "unit")
private val inclusiveWords = listOf("inclusive of", "incl of", "including", "inclusive", "incl", "includes", "include", "inc of all", "all taxes included", "prices include", "with gst", "with tax", "inc gst", "inc tax")
/** A recap of the tax printed under the total ("GST Summary  Amount  Tax"): nothing in it is new money. */
private val summaryWords = listOf("gst summary", "tax summary", "gst analysis", "tax analysis", "vat summary", "vat analysis", "tax breakup", "gst breakup", "tax details", "gst details")

// "Total Qty: 4", "(2 item)", "Items 3": a count, which can share a row with the total's amount
private val countPhrase = Regex("""(?i)\b(?:total\s+)?(?:qty|quantity|items?|item\s*count|pcs|nos)\b(?:\s*\(s\))?(?:\s+(?:tender(?:ed)?|sold|bought|purchased|ordered|billed))?\s*[:.(]?\s*\d+(?:[.,]\d+)?\s*\)?|\(?\b\d+(?:[.,]\d+)?\s*(?:items?|pcs|qty)\b\)?""")

/** "Item discount -50.00": money off, though it starts like a count of the items. */
private val itemDiscount = Regex("""^items? (?:(?:level|wise|total) )?(?:discounts?|disc|savings?|offers?|promo)\b""")
/** "Total with tip 360.00": the total, not the tip. */
private val totalWithTip = Regex("""\btotal (?:with|w|incl|including|inclusive of|after|plus|and|&) (?:\w+ )?(?:tips?|gratuity)\b""")
private val serviceCharge = Regex("""\b(?:servi[cs]e?|serv|srvc?|svc)\s*ch""")

/** A row's kind, from its words and whether it has money on it. */
fun kindOf(text: String, hasMoney: Boolean, plainLast: Boolean = true): Kind {
    val w = labelWords(text)
    if (!hasMoney) {
        val heads = w.split(' ').count { it in headerWords }
        return if (heads >= 2) Kind.HEADER else if (hasAny(w, metaWords)) Kind.META else Kind.TEXT
    }
    val totalish = hasAny(w, totalWords) || hasAny(w, strongTotalWords)
    val strong = hasAny(w, strongTotalWords)
    return when {
        hasExactly(w, changeWords) -> Kind.PAYMENT
        hasAny(w, subtotalWords) -> Kind.SUBTOTAL
        itemDiscount.containsMatchIn(w) -> Kind.DISCOUNT
        hasAny(w, notMoneyTotals) && !strong && !hasAny(w, listOf("amount", "amt")) ->
            // the count taken out, is there still an amount? ("Total (Qty 2) 60.000")
            // ("Items: 24  Qty: 27  4686.00": a supermarket's count with the bill's amount)
            if ((totalish || (has(w, "items") && has(w, "qty"))) && numbersIn(fixDigits(text.replace(countPhrase, " "))).isNotEmpty()) Kind.TOTAL else Kind.META
        strong && !hasAny(w, taxWords) && !hasAny(w, discountWords) -> Kind.TOTAL
        // "Fee : Rs. 310" on a toll slip ("Delivery fee" is a charge: it doesn't start with it)
        w == "fee" || w.startsWith("fee ") -> Kind.TOTAL
        // "Sale : Rs.951.06" on a fuel slip: what the sale came to
        w.startsWith("sale ") || w.startsWith("total sale") || w.startsWith("sale amount") -> Kind.TOTAL
        isRoundOff(w, text) -> Kind.ROUND
        totalWithTip.containsMatchIn(w) -> Kind.TOTAL
        hasAny(w, tipWords) -> Kind.TIP
        hasAny(w, chargeWords) || aBagCharge(w) || hasAny(w, listOf("container charge", "container charges")) || serviceCharge.containsMatchIn(w) -> Kind.CHARGE
        hasAny(w, taxWords) -> if (totalish && hasAny(w, inclusiveWords)) Kind.TOTAL else Kind.TAX
        // a rate on a base, the tax's name misread ("Service Tex @15.00 % On Rs. 1635.55 245.33",
        // the % read as "S"): a tax line, not a thing bought
        Regex("""(?i)(?:%|\d\s*s|\bs)\s*on\s+r[sa]\b""").containsMatchIn(text) || Regex("""\bservice\s+ta[xzk]\b""").containsMatchIn(w) -> Kind.TAX
        // money off is said up front ("Discount 20", "Less: coupon") or shown negative; "Cutting disc" is a thing bought
        hasAny(w.split(' ').take(2).joinToString(" "), discountWords) || (hasAny(w, discountWords) && Regex("""-\s*\d|%""").containsMatchIn(text)) -> Kind.DISCOUNT
        // "Total Cash 230,000": the total, paid in cash
        hasAny(w, payWords) && !strong -> if (has(w, "total")) Kind.TOTAL else Kind.PAYMENT
        totalish -> Kind.TOTAL
        // "GROUND FLOOR, NO. 4 & 6": where it is
        floorLine.containsMatchIn(w) -> Kind.META
        hasAny(w, metaWords) && plainLast -> Kind.META
        else -> Kind.ITEM
    }
}

// ---- items ----

private val leadQty = Regex("""^\s*(\d{1,3})\s*(?:[x×*]|nos?\.?|pcs?\.?|prs\.?|gls\.?|btl\.?|pkt\.?)?\s+(?=[A-Za-z])""", RegexOption.IGNORE_CASE)
// a quantity already known from the columns, still leading the name: "1", "1Prs", "2 x"
private val leadCount = Regex("""^\s*\d{1,3}\s*(?:[x×*]|nos?\.?|pcs?\.?|prs\.?|gls\.?|btl\.?|pkt\.?)?\s+(?=[A-Za-z(])""", RegexOption.IGNORE_CASE)
/** Notes about a line's price, not part of its name: "DISC ITEM -40%", "Promo". */
private val priceNoteWords = listOf("disc", "discount", "diskon", "promo", "coupon", "voucher", "saving", "savings", "offer")
private val inlineQty = Regex("""(?:\b[x×*]\s*(\d{1,3})\b|\b(\d{1,3})\s*[x×*](?=\s|\d|$)|\b(\d{1,3})\s*(?:nos?|pcs?|pieces?|plates?|cups?|glass(?:es)?|bottles?|pkts?|packets?|units?)\b)""", RegexOption.IGNORE_CASE)
/** "x 1", "× 2" at the end of a name: an explicit quantity. */
private val markedQty = Regex("""(?<=\s)[x×*]\s*(\d{1,3})\s*$""", RegexOption.IGNORE_CASE)
/** The same, anywhere on a row ("Potato Chilli Cheese x 1   299"). */
private val markedQtyOnRow = Regex("""(?:^|\s)[x×*]\s*\d{1,3}(?=\s|$)""", RegexOption.IGNORE_CASE)
/** A line given free ("Coke Zero 330ml Can x 1   FREE"). */
private val freeTail = Regex("""(?i)\bfree\s*$""")
private val serial = Regex("""^\s*(?:\d{1,3}[.)]|#\d+)\s+""")
private val itemCode = Regex("""^\s*\d{3,}\s+""")
// after a price: a tax code ("SR", "ZRL", "Z") or a currency, nothing else
private val taxCodeTail = Regex("""^\s*(?:(?:[A-Z]{1,3}|\([A-Z]{1,3}\))\s*){0,2}$""")

/** How much of something a line sold by weight is for, and where that and its rate are printed. */
internal class Weight(val kilos: BigDecimal, val at: IntRange, val rateAt: IntRange)

/**
 * The weight on "Apple  1.250  180.00  225.00": a number to three places that, times the rate, is
 * the amount. ("2 x 2.900  5.80" is two at 2.90; and "7.500" is thousands where the amount's is.)
 */
internal fun weightOn(t: String): Weight? {
    // (exact decimals: a weight times a rate is checked to the paisa, not to a float's rounding)
    val ns = Regex("""(?<![\d.,])\d[\d,]*(?:\.\d+)?(?![\d.,])""").findAll(t).mapNotNull { m -> m.value.replace(",", "").toBigDecimalOrNull()?.let { m.range to it } }.toList()
    val (last, amount) = ns.lastOrNull() ?: return null
    val places = { at: IntRange -> t.substring(at).substringAfter('.', "").length }
    if (places(last) == 3) return null
    val left = ns.dropLast(1)
    for ((w, kilos) in left) if (places(w) == 3 && kilos.signum() > 0 && kilos < THOUSAND)
        left.firstOrNull { (r, rate) -> r != w && (places(r) in 1..2 || rate >= TWENTY && r.first > w.first) && (kilos * rate - amount).abs() <= HALF }?.let { return Weight(kilos, w, it.first) }
    return null
}

/** An item from a row: its name, quantity and line amount, or null if the row isn't one. */
fun itemOf(text: String, nums: List<Num>): ReadItem? {
    if (nums.isEmpty()) return null
    var amountNum = nums.last()
    if (amountNum.minor <= 0) return null
    run {
        val before = nums.dropLast(1)
        // a decimal point the recogniser lost ("20.00 … 2000"): the amount's digits are the rate's
        // (times a quantity on the row), so it's that many paise, not that many rupees
        if (amountNum.plainInt) {
            val qtys = listOf(1L) + before.filter { it.plainInt && it.whole in 2..99 }.map { it.whole }
            if (before.any { r -> r.decimals && qtys.any { q -> amountNum.whole == r.minor * q } }) amountNum = amountNum.copy(minor = amountNum.whole, decimals = true)
        }
    }
    // the amount column cut off at the photo's edge ("Paneer Butter Masala  71.43  714" for
    // 71.43, "BUTTER PHULKA  17.14  2  14" for 34.28): a whole number shorter than the rate
    // times the quantity, when it's the start of that or the row gives its quantity, is the
    // amount cut short. The rate and quantity say it, outlined for a look.
    run {
        if (text.substring(amountNum.end).any { it.isLetter() }) return@run
        val before = nums.dropLast(1)
        val rate = before.lastOrNull { it.decimals && it.minor > 0 } ?: return@run
        // (the quantity after the rate, "71.43  1  71.43", or before it, "1  1200.00  100.00")
        val qty = before.lastOrNull { it.plainInt && it.start > rate.start && it.whole in 1..99 }
            ?: if (!amountNum.plainInt) before.lastOrNull { it.plainInt && it.start < rate.start && it.whole in 1..99 } else null
        // a whole number cut short, or an amount in paise with a digit lost: both need the row's say-so
        // and in paise only when it's below the rate: "20  7.00  14.00" is a misread quantity
        if (!amountNum.plainInt && (qty == null || amountNum.minor >= rate.minor)) return@run
        val expected = rate.minor * (qty?.whole ?: 1L)
        val shown = if (amountNum.plainInt) amountNum.whole.toString() else amountNum.minor.toString()
        val full = expected.toString()
        if ((if (amountNum.plainInt) amountNum.whole * 100 else amountNum.minor) == expected || shown.length >= full.length) return@run
        if (full.startsWith(shown) || qty != null) {
            val name = cleanName(stripPrices(text.substring(0, if (qty != null && qty.start < rate.start) qty.start else rate.start)))
            return ReadItem(name, expected, (qty?.whole ?: 1L).toInt(), confidence = 0.5f, counted = true)
        }
    }
    // a price ends its row: words after the number mean it's an address, a note, a size
    val after = text.substring(amountNum.end)
    val tail = after.replace(Regex("""(?i)\b(?:rs|inr|rm|rp|only|each|ea)\b|[^A-Za-z]"""), "")
    if (tail.length >= 2 && !taxCodeTail.matches(after.replace(Regex("""[^A-Za-z()\s]"""), " "))) return null
    // written out as "2 x 180", "4 X 45", "180 x 2", "3 × 12.50": when it multiplies out to the
    // amount, that's the quantity, and the whole expression comes out of the name
    qtyTimesRate.findAll(text.substring(0, amountNum.start)).lastOrNull()?.let { m ->
        val l = numbersIn(m.groupValues[1]).singleOrNull()
        val r = numbersIn(m.groupValues[2]).singleOrNull()
        if (l != null && r != null) {
            fun fits(q: Num, rate: Num) = q.plainInt && q.whole in 1..999 && kotlin.math.abs(q.whole * rate.minor - amountNum.minor) <= q.whole
            val q = when { fits(l, r) -> l; fits(r, l) -> r; else -> null }
            if (q != null) {
                val name = cleanName(stripPrices(text.substring(0, m.range.first) + " " + text.substring(m.range.last + 1, amountNum.start)))
                return ReadItem(name, amountNum.minor, q.whole.toInt(), counted = true)
            }
        }
    }
    // "2 X 2.20" and nothing after: the rate, with the line's amount left for the reader to work out
    Regex("""^\W*(\d{1,3})\s*[xX×*]\s*(?:@\s*)?$""").find(text.substring(0, amountNum.start))?.let { m ->
        val q = m.groupValues[1].toInt()
        if (q in 1..999 && (amountNum.decimals || amountNum.marked)) return ReadItem("", amountNum.minor * q, q, counted = true)
    }
    var qty = 1
    val before = nums.dropLast(1)
    val used = mutableListOf(amountNum)
    var qtyFromRow = false   // the row's own quantity column said it

    // quantity × rate = amount, from any two numbers left of the amount ("2 POCAI 3 111,000 222,000"):
    // the pair nearest the amount wins
    val weight = weightOn(text)
    if (weight != null) {
        used += before.filter { it.end - 1 in weight.at || it.end - 1 in weight.rateAt }; qtyFromRow = true
        // ("Maggi  2.000  56  112": a till that counts to three places)
        if (weight.kilos.stripTrailingZeros().scale() <= 0) qty = weight.kilos.toInt()
    }
    else if (before.size >= 2) {
        val target = amountNum.minor
        // (a count printed with paise, "2.00  60.00  120.00", is a count all the same)
        // ("Overhaul  2.44  225.00  549.00" is 2.44 hours at 225, not 225 at 2.44)
        fun weighed(q: Num, r: Num) = r.decimals && r.minor % 100 != 0L && r.minor < q.minor && r.start < q.start && !q.plainInt && q.whole >= 40
        fun fits(q: Num, r: Num) = q !== r && q.isCount && q.whole in 1..999 && !weighed(q, r) && kotlin.math.abs(q.whole * r.minor - target) <= q.whole
        // the smaller of the two is the quantity ("2  139  278": two at 139, not 139 at 2), unless only
        // the other is printed as a count ("15  2.00  30.00": fifteen tablets at 2.00)
        val pair = before.indices.reversed().flatMap { j -> before.indices.reversed().filter { it != j }.map { k -> before[j] to before[k] } }
            .filter { (q, r) -> fits(q, r) && (q.whole > 1 || r.minor == target) }
            .minWithOrNull(compareBy({ (q, r) -> !(q.plainInt && r.decimals && (q.start < r.start || r.whole > 1)) }, { (q, _) -> q.whole }))
        if (pair != null) { qty = pair.first.whole.toInt(); used += listOf(pair.first, pair.second); qtyFromRow = true }
        else {
            // "1 @120,000 0% 120,000": a rate equal to the amount, the quantity 1
            before.lastOrNull { it.minor == target }?.let { r ->
                used += r
                before.firstOrNull { it.plainInt && it.whole == 1L && it.start < r.start }?.let { used += it; qtyFromRow = true }
            }
                // "Vat 69 60ml  1  450.00": a name with a number of its own, then the quantity
                ?: before.last().takeIf { q ->
                    q.plainInt && q.whole in 1..50 && target % q.whole == 0L && text.substring(q.end, amountNum.start).isBlank() && before.dropLast(1).all { it.plainInt } &&
                        // (a number leading the row is the quantity itself: "1 Set 2  40.00")
                        text.substring(0, before[0].start).any { it.isLetter() } &&
                        (q.whole == 1L || text.substring(before[before.size - 2].end, q.start).any { it.isLetter() })
                }?.let { q -> qty = q.whole.toInt(); used += q; qtyFromRow = true }
        }
    } else if (before.size == 1) {
        val q = before[0]
        when {
            // "Chai 2 40": a small whole number then the amount, and the amount divides by it
            q.plainInt && q.whole in 1..50 && amountNum.minor > q.minor && amountNum.minor % q.whole == 0L -> {
                qty = q.whole.toInt(); used += q; qtyFromRow = true
            }
            // "Tea 20.00 20.00": a rate equal to the amount
            q.minor == amountNum.minor -> used += q
            // the number was part of the name ("Room 204 1500.00")
            else -> {}
        }
    }
    // the name is what's left once the numbers it used are gone (anything after the amount is dropped)
    var name = buildString {
        var at = 0
        // (two readings of one figure can overlap: "x4 245" as 4 and as 245 both used; each part of the text goes once)
        used.sortedBy { it.start }.forEach { n -> if (n.start >= at) append(text, at, n.start); append(' '); at = maxOf(at, n.end) }
    }
    // a quantity written into the name: "2 Samosa", "Samosa x2", "Maggi 2 plates"
    if (qty == 1 && !qtyFromRow) {
        serial.find(name)?.let { name = name.removeRange(it.range) }
        itemCode.find(name)?.let { name = name.removeRange(it.range) }
        leadQty.find(name)?.let { m -> m.groupValues[1].toIntOrNull()?.takeIf { it in 1..99 }?.let { qty = it; name = name.removeRange(m.range) } }
        // "Meatballs-5Pcs x 1": a quantity marked with an x says it, over a count in the name
        val marked = markedQty.find(name)
        if (marked != null) {
            marked.groupValues[1].toIntOrNull()?.takeIf { it in 1..99 }?.let { qty = it }
            name = name.removeRange(marked.range)
        } else if (qty == 1) inlineQty.find(name)?.let { m ->
            val q = (m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }).toIntOrNull()
            if (q != null && q in 1..99) { qty = q; name = name.removeRange(m.range) }
        }
    } else {
        // the quantity is known, so a number leading the name is the line's serial
        serial.find(name)?.let { name = name.removeRange(it.range) }
        itemCode.find(name)?.let { name = name.removeRange(it.range) }
        leadCount.find(name)?.let { name = name.removeRange(it.range) }
    }
    // the "x" left behind once its quantity was taken ("Potato Chilli Cheese x")
    name = name.replace(Regex("""\s[x×*]\s*$"""), " ")
    name = cleanName(stripPrices(name))
    // the rate the row prints, when it doesn't come to the amount: kept as the other reading
    val alt = before.lastOrNull { r -> r.decimals && r.minor > 0 && used.none { it === r } }?.let { r -> r.minor * qty }
        ?.takeIf { a -> amountNum.decimals && a != amountNum.minor && a * 2 >= amountNum.minor && a <= amountNum.minor * 2 }
    return ReadItem(name, amountNum.minor, qty, alt = alt, counted = qtyFromRow || qty > 1 || used.size > 1)
}

// (a number that's part of a word isn't one of them: "Notebook A5 x 2  10.00" is two, not five at 2)
private val qtyTimesRate = Regex("""(?<![\d.,])(?<![A-Za-z](?<!\b(?:[Rr][SsMmPp]|INR)))(\d{1,4}(?:[.,]\d{1,2})?)\s*[xX×*]\s*(\d{1,6}(?:[.,]\d{1,2})?)(?![\d])""")

/**
 * Prices left in a name are columns, not part of it: "@120,000", "12.50", "111,000", "0%".
 * A plain number stays ("Pocai 3", "7 Up", "Room 204"): names have those.
 */
private fun stripPrices(name: String): String {
    var s = name.replace(Regex("""@\s*\S+"""), " ")
        // a tax rate on the row ("CGST2.50% SGST2.50%"): not part of a name
        .replace(Regex("""(?i)\b(?:[csiu]|ut)?gst\s*@?\s*\d{1,2}(?:[.,]\d+)?\s*%|\bvat\s*@?\s*\d{1,2}(?:[.,]\d+)?\s*%"""), " ").replace(Regex("""(?<![\w.])\d{1,3}(?:[.,]\d+)?\s*%"""), " ")
    numbersIn(s).filter { it.decimals || it.marked || it.whole >= 1000 }.sortedByDescending { it.start }.forEach { n ->
        s = s.removeRange(n.start, n.end)
    }
    return s
}

/** A name without the clutter around it: leaders (....), dashes, colons, stray currency marks, item codes. */
fun cleanName(s: String): String = s
    .replace(Regex("""<[^<>]{0,12}>"""), " ")
    // a product code's label ("EAN: 8906035030055"), and a stock code leading the name ("Z417",
    // "LBFM330"): the code goes below, the label here
    .replace(Regex("""(?i)\b(?:EAN|HSN|SKU|UPC|PLU)\b\s*[:#.]?"""), " ")
    .replace(Regex("""^\s*[A-Z]{1,5}\d{3,}\b"""), " ")
    .replace(Regex("""(?i)\b(rs\.?|inr)\s*$"""), "")
    .replace(Regex("""[₹$€£@=:*_|~\[\]<>]+"""), " ")
    // a product or bar code ("9066468", "100100000035-", "0571-1854"): long runs of digits aren't names
    .replace(Regex("""(?<![\w])[\w-]*\d{5,}[\w-]*"""), " ")
    .replace(Regex("""^\s*\d{3,}\s*-\s*(?=[A-Za-z])"""), "")
    // a product or tax code leading the name ("6203 RP TROUSERS 32")
    .replace(Regex("""^\s*\d{4,}\s+(?=[A-Za-z]{2})"""), "")
    .replace(Regex("""\.{2,}|-{2,}"""), " ")
    // an order-type tag at the end ("Wrap - T" for takeaway, "Tea -D")
    .replace(Regex("""\s*-\s*[A-Z]\s*$"""), "")
    // (a bracket that opens what closes later stays: "(30 ML)")
    .replace(Regex("""^(?:[\s\-.,#/)]|\((?![^()]*\)))+|[\s\-.,#/(]+$"""), "")
    .replace(Regex("""\s+"""), " ")
    .trim()
    .let(::dropTail)
    .let(::lettersFromDigits)
    .let(::correctName)
    .let(::tidyCase)

/**
 * What other columns leave at the end of a name: a count ("Items/Qty 31 4"), a code ("0802"),
 * two or more stray numbers ("118 0"), a measure to three places ("1004.361"), a quantity with
 * its unit misread ("1Pl" for "1 PT"). One plain number stays: names have those ("Trousers 32").
 */
private fun dropTail(name: String): String {
    var s = name
    repeat(3) {
        val before = s
        s = s.replace(Regex("""(?i)\s+(?:[a-z]{0,3}ems?|items?|qty)\s*/\s*qty\b.*$"""), "")
            .replace(Regex("""(?<=[A-Za-z.)].{0,40})\s+0\d*$"""), "")
            .replace(Regex("""(?<=[A-Za-z.)])\s+\d+(?:[.,]\d+)?(?:\s+\d+(?:[.,]\d+)?)+$"""), "")
            .replace(Regex("""\s+\d+[.,]\d{3,}$"""), "")
            .replace(Regex("""(?i)(?<=[A-Za-z]{2})\s+\d{1,2}\s*p[tl17i]?$"""), "")
            .trim()
        if (s == before) return s.ifEmpty { name }
    }
    return s.ifEmpty { name }
}

// ---- the shop and the day ----

private val notAName = listOf("tax invoice", "invoice", "receipt", "reciept", "bill", "cash memo", "cash bill", "estimate", "welcome", "original", "duplicate", "copy", "customer copy", "merchant copy", "outslip", "out slip")

/** Words of an address: a line with them is where the shop is, not what it's called. */
private val addressWords = setOf(
    "road", "rd", "street", "st", "nagar", "marg", "main", "cross", "layout", "colony", "sector", "phase", "floor", "flr", "near", "opp",
    "behind", "complex", "building", "bldg", "plot", "village", "dist", "district", "taluk", "lane", "avenue", "ave", "highway", "hwy",
    "jalan", "jln", "taman", "lorong", "bandar", "kawasan", "lot", "no", "block", "blk", "suite", "unit", "level", "mall", "plaza", "tower",
)
/** Lines near the top that aren't the name: opening hours, how it was paid, who served. */
private val notANameWords = listOf("exit plaza", "entry plaza", "exit", "entry", "hours", "timings", "timing", "open", "payment", "cashier", "served", "operator", "member", "gst reg", "reg no", "co reg", "company no")

/** A document's own words printed beside the name ("ENGINEERS  RETAIL CASH MEMO"). */
private val docWords = Regex("""(?i)\b(?:retail\s+cash\s+memo|cash\s*/\s*credit\s+(?:memo|bill)|cash\s+memo|cash\s+bill|retail\s+invoice|tax\s+invoice|(?:adjustment|credit|debit)\s+note|invoice|receipt|reciept|outslip)\b""")
/** What's left of a line once its document words are gone, when that's only a word like them ("FARE RECIEPT"). */
private val docLeftovers = setOf("simplified", "full", "posted", "fare", "toll", "parking", "cash", "credit", "retail", "sales", "sale", "tax", "original", "duplicate", "copy", "customer", "the")

/**
 * A heading as a name: registration numbers in brackets and stray codes taken off, and what
 * shares the line with a name without being part of it: a stray number before it ("20
 * HALDIRAM ..."), "A unit of", a phone number after it, a highway's number ("NH-8"), the
 * document's words, a note in brackets ("MPEL (SPV of MSRDC)").
 */
private fun nameText(t: String): String {
    var s = t.replace(Regex("""\([^)]*\d[^)]*\)?"""), " ")
        .replace(Regex("""^\W*\d{1,3}\s{2,}(?=[A-Za-z]{2})"""), "")
        .replace(Regex("""(?i)^\W*a\s+unit\s+of\s+"""), "")
        .replace(Regex("""(?i)\s+(?:ph|phone|tel|mob|mobile|contact)\b\.?\s*(?:no\.?)?\s*[:.]?\s*[\d+][\d\s/,-]*$"""), "")
        .replace(Regex("""(?i)\b(NH)\s*-?\s*\d{1,3}[A-Z]?\b"""), "$1")
    docWords.replace(s, " ").takeIf { r -> r.trim() != s.trim() && r.count { it.isLetter() } >= 4 && !words(r).split(' ').all { it in docLeftovers } }?.let { s = it }
    // (two words or more: "(M)" in "Aeon Co. (M) Bhd" is part of the name)
    s.replace(Regex("""\(\s*[^)\s]+\s+[^)]*\)?"""), " ").takeIf { r -> r != s && r.count { it.isLetter() } >= 3 }?.let { s = it }
    return s.replace(Regex("""[\s"]+"""), " ").trim()
}

/** Where the bench collects how the heading was read, line by line (null in the app). */
internal var headTrace: MutableList<String>? = null

/** The shop: the largest plain text near the top, before the items start. */
/** A line naming the customer or guest; "tomer" with a slipped first letter or two counts. */
private val customerLine = Regex("""^\W*[a-z]{0,3}tomer|\b(?:customer|guest|cust name|billed to|bill to)\b|^\W*(?:name|mobile|phone|table|cashier|waiter|steward)\W*$""")

/**
 * Chains whose bills often name only the franchise company ("Connaught Plaza Restaurants",
 * "Sapphire Foods India") or print the brand as a logo: the name people know them by, and how
 * to spot it in the heading or the bill's web address.
 */
private val chains = listOf(
    "KFC" to Regex("""(?i)^\W*kfc\W*$|\bkfc\.|feedkfc|mykfc"""),
    "McDonald's" to Regex("""(?i)mc\s?donald'?s|mcdelivery|mcdonaldsindia|\bmcd\.com"""),
    "Domino's Pizza" to Regex("""(?i)domino'?s\s+pizza|dominos\.co"""),
    "Pizza Hut" to Regex("""(?i)pizza\s?hut"""),
    "Burger King" to Regex("""(?i)burger\s?king"""),
    "Subway" to Regex("""(?i)^\W*subway\W*$|subway\.com"""),
    "Starbucks" to Regex("""(?i)starbucks"""),
    "DMart" to Regex("""(?i)\bd[- ]?mart\b|avenue\s+supermarts"""),
    "Reliance Smart" to Regex("""(?i)reliance\s+smart"""),
    "Reliance Fresh" to Regex("""(?i)reliance\s+fresh"""),
    "Cafe Coffee Day" to Regex("""(?i)cafe\s+coffee\s+day"""),
    "Haldiram's" to Regex("""(?i)haldiram'?s\s+(?:food|restaurant|snacks)|haldiram\.com"""),
    "Barbeque Nation" to Regex("""(?i)barbe(?:que|cue)\s+nation"""),
    "Taco Bell" to Regex("""(?i)taco\s?bell"""),
    "Chaayos" to Regex("""(?i)chaayos"""),
    "Big Bazaar" to Regex("""(?i)big\s?bazaar"""),
)

/** Words that describe a place rather than name it ("Pure Veg Restaurant", "Bar & Restaurant", "Restaurant Services"). */
private val describeWords = setOf("veg", "yeg", "pure", "nonveg", "non", "family", "ac", "a/c", "services", "service", "multicuisine", "cuisine", "fine", "dining", "bar", "and", "&", "the", "n")
/** A line of such words, with at least one that says it's a business. */
private fun describes(t: String): Boolean {
    val ws = words(t).split(' ').filter { it.isNotEmpty() }
    fun biz(w: String) = w in businessWords || w in setOf("restaurent", "resturant", "restraunt", "restuarant", "restorant")
    return ws.isNotEmpty() && ws.any(::biz) && ws.all { biz(it) || it in describeWords } && ws.any { it in describeWords && it !in setOf("and", "&", "the", "n") }
}

/** Two words the same but for a letter (a brand in a logo and in small print: "BLOE" / "Blue"). */
private fun alike(a: String, b: String): Boolean {
    if (a == b) return true
    if (minOf(a.length, b.length) < 4 || kotlin.math.abs(a.length - b.length) > 1) return false
    var i = 0; var j = 0; var edits = 0
    while (i < a.length && j < b.length) {
        if (a[i] == b[j]) { i++; j++; continue }
        if (++edits > 1) return false
        when { a.length > b.length -> i++; a.length < b.length -> j++; else -> { i++; j++ } }
    }
    return edits + (a.length - i) + (b.length - j) <= 1
}

/** Web addresses that name a service, not the shop. */
private val notShopSites = setOf("gmail", "yahoo", "hotmail", "rediffmail", "outlook", "google", "paytm", "zomato", "swiggy", "facebook", "instagram", "twitter", "bhp", "team-bhp", "gov", "nic", "irctc", "phonepe")

/** The shop as its web or social address names it ("www.facebook.com/pantalons"), when no line on top does. */
private fun siteName(rows: List<Row>): String? {
    val all = rows.joinToString("\n") { it.text }
    val handle = Regex("""(?i)(?:facebook|instagram|twitter)\.com/([a-z][a-z0-9_.-]{3,30})""").find(all)?.groupValues?.get(1)
        ?: Regex("""(?i)\bwww\.([a-z][a-z0-9-]{3,24})\.""").findAll(all).map { it.groupValues[1] }.firstOrNull { it.lowercase() !in notShopSites }
        ?: Regex("""(?i)@([a-z][a-z0-9-]{3,24})\.(?:com|in|co\.in|net)""").findAll(all).map { it.groupValues[1] }.firstOrNull { it.lowercase() !in notShopSites }
    return handle?.takeIf { h -> h.lowercase() !in notShopSites }?.trimEnd('.', '_', '-')?.let { tidyCase(it.replace(Regex("""[_.-]+"""), " ")) }
}

/** A line that only says where: a city on its own ("Bangalore", "#HSR Layout Bangalore"). */
private val cities = setOf(
    "mumbai", "delhi", "new delhi", "bangalore", "bengaluru", "chennai", "kolkata", "hyderabad", "pune", "ahmedabad", "jaipur", "lucknow",
    "kanpur", "nagpur", "indore", "bhopal", "patna", "surat", "noida", "gurgaon", "gurugram", "faridabad", "ghaziabad", "chandigarh",
    "kochi", "cochin", "coimbatore", "mysore", "mysuru", "goa", "vizag", "visakhapatnam", "agra", "varanasi", "amritsar", "ludhiana",
)

/** A postal code (six digits, or three and three), not a registration number ("273500-U"). */
private val pinCode = Regex("""\b(?:\d{6}|\d{3}\s\d{3})\b(?!\s*-\s*[A-Za-z])""")
/** A door number ("8/10", "139/C1", "#37"). */
private val houseNumber = Regex("""\b\d{1,4}\s*/\s*[A-Za-z]?\d{0,4}[A-Za-z]?\b|#\s*\d{1,4}\b""")
/** Whose the shop is: "A unit of", "Owned by", "Prop." */
private val ownedBy = Regex("""(?i)\b(?:a\s+unit\s+of|owned\s+by|prop(?:rietor)?\b)""")

/** A company's legal name ("ODVJH Private Limited"): the shop's own name, when printed, is above it. */
private val companyName = Regex("""(?i)\b(?:pvt|private|ltd|limited|llp|inc|corporation)\b|\bp\.?\s*lt[dil]?\.?\s*$""")

/** "Nature of Service: RESTAURANT SERVICE": a label and its value, not a name. */
private val labelled = Regex("""^\W*[A-Za-z.]+(?:\s+[A-Za-z.]+){0,2}\s*:\s*\S""")

/** A shop's name that ends in a number: what kind of place it is, and nothing but words before it ("Dhaba 77", "Hotel Route 66"). */
private fun numberedName(t: String): Boolean = Regex("""^[A-Za-z][A-Za-z&' ]*[A-Za-z] \d{1,4}$""").matches(t.trim().replace(Regex("""\s+"""), " ")) && words(t).split(' ').any { it in businessWords }

fun merchantOf(rows: List<Row>, firstItem: Int): String? {
    // a chain: its brand, named in the heading or in its web address anywhere on the bill
    val heading = rows.take(if (firstItem > 0) firstItem else minOf(rows.size, 8))
    chains.firstOrNull { (_, p) ->
        heading.any { p.containsMatchIn(it.text) } || rows.any { r -> (r.text.contains("www", true) || r.text.contains('@') || r.text.contains(".com", true) || r.text.contains(".co.in", true)) && p.containsMatchIn(r.text) }
    }?.let { return it.first }
    // (a one-word brand read with a letter wrong: "Ghaayos")
    chains.filter { (n, _) -> n.length >= 7 && ' ' !in n }.firstOrNull { (n, _) ->
        val key = n.lowercase().filter { it.isLetter() }
        heading.any { r -> words(r.text).split(' ').any { w -> w.length >= 6 && near(w, key) } }
    }?.let { return it.first }
    // items from the first row: the top of the bill isn't in the picture, but its web page may be
    if (firstItem == 0) return siteName(rows)
    // (the first eight that say something: a screenshot's status bar leaves scraps like "KB/s")
    val top = rows.take(if (firstItem > 0) firstItem else minOf(rows.size, 6)).filter { it.text.count { c -> c.isLetter() } >= 3 }.take(8)
    fun plain(r: Row): Boolean {
        // (a number that's part of the brand, "99 SPEED MART", "10 GRAM GOURMET", isn't a code)
        val t = nameText(r.text).replace(Regex("""^\W*\d{1,3}\s+(?=[A-Za-z]{2})"""), "")
        val w = words(t)
        // whom the bill is for ("Customer: Rajkumar Verma", read as "Dustomer …"), not the shop;
        // nor how many things are on it ("10 items (15 Qty)")
        if (customerLine.containsMatchIn(w) || w.split(' ').all { it in headerWords } || hasExactly(w, listOf("points"))) return false
        val letters = t.count { it.isLetter() }
        val digits = t.count { it.isDigit() }
        // words, not codes: a GSTIN or a phone number with a letter in it isn't a name
        return letters >= 3 && (letters >= 4 * digits && numbersIn(fixDigits(t)).isEmpty() || numberedName(t)) && kindOf(t, false) == Kind.TEXT &&
            !hasAny(w, notAName) && !hasAny(w, notANameWords) && !hasAny(w, payWords) && !labelled.containsMatchIn(t) &&
            // a city alone, or with its area ("#HSR LAYOUT BANGALORE"); where it is ("Opp. K.E.M.
            // Hospital"); an e-mail or web address
            !(w.split(' ').size <= 3 && cities.any { c -> w == c || w.endsWith(" $c") }) &&
            w.split(' ').first() !in setOf("opp", "near", "behind", "beside", "nr") &&
            // a field's label with its value not read ("VEHICLE NO", "Bill No.")
            !Regex("""\s(?:no|number|num)$""").containsMatchIn(w) &&
            !Regex("""(?i)@|\bwww\b|https?|\.com\b|\.in\b|gmail""").containsMatchIn(r.text)
    }
    /** Says only what kind of place it is ("Restaurants)", "Bistro & Cafe"). */
    fun kindOnly(t: String) = words(t).split(' ').all { it in businessWords || it in setOf("and", "&", "the", "n", "super", "mini") }
    val candidates = top.withIndex().filter { plain(it.value) }
        // the top cut off, leaving only the end of the name ("Restaurants)"): nothing to name it by
        .filterIndexed { k, c -> !(k == 0 && c.index == 0 && kindOnly(nameText(c.value.text)) && c.value.text.count { it == ')' } > c.value.text.count { it == '(' }) }
    // The heading read as a form: a name, then what owns or describes it, then where it is and how
    // to reach it. Every line up there is one of those, and the name is the line that leaves the
    // others best explained. Each piece of evidence counts one, for or against, so every line
    // taken or turned down has its reasons.
    fun size(r: Row) = r.parts.map { p -> minOf(p.height, 2.4f * (p.right - p.left) / maxOf(1, p.text.trim().length)) }.sorted()[r.parts.size / 2]
    val sizes = top.map(::size)
    val names = candidates.map { it.index }
    val largest = names.maxOfOrNull { sizes[it] } ?: 0f
    fun ws(r: Row) = words(nameText(r.text)).split(' ').filter { it.isNotEmpty() }
    fun addressLike(r: Row) = (',' in r.text || ws(r).any { it in addressWords } || pinCode.containsMatchIn(nameText(r.text)) || houseNumber.containsMatchIn(r.text)) && !has(ws(r).joinToString(" "), "toll plaza")
    // a dish, not a shop ("DELUXE THALI" on a table card): most of its words are food, none says shop
    fun dish(r: Row) = ws(r).filter { it.length >= 3 }.let { w -> w.isNotEmpty() && w.none { it in businessWords } && w.count { isThing(it) } * 2 >= w.size }
    // a scrap of a logo ("ORLD", "GR  ND"): no word of five letters or more, six letters in all at most
    fun scrap(r: Row) = ws(r).none { it.length >= 5 } && letters(r.text) <= 6
    fun owner(r: Row) = companyName.containsMatchIn(r.text) || ownedBy.containsMatchIn(r.text)
    // (what it says before where it is: "PURE VEG RESTAURANT 8/10 BORA BAZAR")
    fun tag(r: Row) = nameText(r.text).let { t -> listOf(t, t.split(Regex("""\s*[#\d]""")).first()).any { it.isNotBlank() && (kindOnly(it) || describes(it)) } }
    // (a "word" of 14 letters or more is words run together by the recogniser; mostly single letters, garbled)
    fun doubtful(r: Row) = r.confidence < 0.8f || Regex("""[A-Za-z]{14,}""").containsMatchIn(r.text) ||
        nameText(r.text).split(Regex("""\s+""")).filter { it.isNotEmpty() }.let { t -> t.size >= 4 && t.count { w -> w.count { it.isLetter() } <= 1 } * 2 >= t.size }
    fun contact(r: Row) = r !in names.map { top[it] } && (r.text.count { it.isDigit() } >= 5 || Regex("""(?i)@|\bwww\b|https?|\.com\b|\.in\b|gst""").containsMatchIn(r.text))
    // its own word printed again lower down, in a web or mail address or a line of thanks
    fun namedAgain(r: Row): Boolean {
        val keys = ws(r).filter { it.length >= 5 && it !in businessWords && it !in addressWords && it !in describeWords }
        return rows.any { o -> o !== r && Regex("""(?i)@|\bwww\b|https?|\.com\b|\.in\b""").containsMatchIn(o.text) && o.text.lowercase().filter { it.isLetter() }.let { t -> keys.any { it in t } } }
    }
    // an aside to the name, wholly in brackets ("(BAR & RESTAURANT)", "(Purana Wala)")
    fun aside(r: Row) = r.text.trim().let { it.startsWith("(") && it.trimEnd('.', ' ').endsWith(")") }
    // only a company's legal ending ("SDN BHD"), the rest of the line above
    fun endingOnly(r: Row) = ws(r).let { w -> w.isNotEmpty() && w.all { it in setOf("sdn", "bhd", "pvt", "private", "ltd", "limited", "llp", "inc", "co", "corporation", "company") } }
    fun evidence(i: Int): List<Pair<Int, String>> {
        val r = top[i]; val e = mutableListOf<Pair<Int, String>>()
        if (sizes[i] >= 0.95f * largest) e += 1 to "the largest lettering among the possible names"
        top.drop(i + 1).firstOrNull { !owner(it) && !tag(it) }?.let { if (addressLike(it) || contact(it)) e += 1 to "an address or contact line follows it" }
        if (namedAgain(r)) e += 1 to "its name is printed again lower on the bill"
        if (ws(r).any { it in businessWords } && !tag(r)) e += 1 to "it says what kind of shop it is"
        if (addressLike(r)) e += -1 to "it reads like an address"
        if (owner(r) && names.any { it < i }) e += -1 to "a company's legal name below a name: the owner"
        if (ownedBy.containsMatchIn(r.text)) e += -1 to "it says whose the shop is"
        if (aside(r)) e += -1 to "it's in brackets: an aside to the name"
        if (endingOnly(r)) e += -1 to "it's only a company's legal ending"
        if (tag(r)) e += -1 to "it only says what kind of place it is"
        if (dish(r)) e += -1 to "it names a dish"
        if (doubtful(r)) e += -1 to "it was read with doubt"
        if (r.top <= 1f) e += -1 to "it runs off the top of the photo"
        // a name is printed first: a plain line above it, left unexplained, says otherwise
        // (unless it's explained otherwise: an address, a description, a dish, a scrap or the same name as a logo, cut off or
        // read with doubt, or small print)
        for (j in names) if (j < i && !addressLike(top[j]) && !tag(top[j]) && !dish(top[j]) && !scrap(top[j]) && !doubtful(top[j]) && top[j].top > 1f &&
            sizes[j] > sizes[i] / 2 && !ws(top[j]).filter { it.length >= 4 }.let { w -> w.isNotEmpty() && w.all { it in ws(r) } } && !endingOnly(top[j]) &&
            !aside(top[j]) && !ownedBy.containsMatchIn(top[j].text))
            e += -1 to "\"${top[j].text.take(30)}\" above it would be left unexplained"
        return e
    }
    val weighed = candidates.map { it to evidence(it.index) }
    val best = weighed.maxWithOrNull(compareBy<Pair<IndexedValue<Row>, List<Pair<Int, String>>>> { w -> w.second.sumOf { it.first } }.thenByDescending { it.first.index })?.first
    headTrace?.let { tr ->
        tr.clear()
        top.forEachIndexed { i, r ->
            val w = weighed.firstOrNull { it.first.index == i }
            tr += (if (w == null) "  - can't be a name (a code, a title, a label or a contact)" else "${if (w.first === best) "  TAKEN" else "  not  "} ${"%+d".format(w.second.sumOf { it.first })}: " + w.second.joinToString("; ") { "%+d %s".format(it.first, it.second) }) + "  | %.2f %.2f ".format(sizes[i] / largest, r.confidence) + r.text.take(50)
        }
    }
    if (best == null) return siteName(rows)
    var text = nameText(best.value.text)
    // "Three Stooges" over "Bistro & Cafe": a line that only says what kind of place it is
    // belongs with the name above it
    val above = candidates.lastOrNull { it.index == best.index - 1 }
    val below = candidates.firstOrNull { it.index == best.index + 1 }
    if (kindOnly(text) && above != null) text = nameText(above.value.text) + " " + text
    // ...or under it ("ALLMAART" over "SUPER MARKET"), when the name doesn't say so itself ("NIJAGUNA
    // RESIDENCY" over "Bar Restaurant"), and it isn't an aside in brackets
    else if (below != null && kindOnly(nameText(below.value.text)) && !aside(below.value) && ws(best.value).none { it in businessWords }) text = text + " " + nameText(below.value.text)
    // "SRI KRISHNA" over "Veg Restaurant", a company over "RESTAURANT SERVICES": a line describing
    // the place says what it is; the name is above it
    else if (describes(text) && above != null) text = nameText(above.value.text)
    // a brand printed large over two lines ("SMART" / "POINT", "Reliance" / "fresh"): one name,
    // when that's a chain's, or the bill prints it again in small ("Smart Point", "Blue Tokal Coff")
    else if (words(text).split(' ').size <= 2) {
        val i = top.indexOf(best.value)
        for (j in listOf(i - 1, i + 1)) {
            val other = top.getOrNull(j) ?: continue
            val o = nameText(other.text)
            if (letters(o) < 3 || words(o).split(' ').size > 2 || numbersIn(fixDigits(o)).isNotEmpty()) continue
            val joined = if (j < i) "$o $text" else "$text $o"
            chains.firstOrNull { (_, p) -> p.containsMatchIn(joined) }?.let { return it.first }
            val jw = words(joined).split(' ')
            val again = rows.any { r -> r !== other && r !== best.value && words(r.text).split(' ').let { ws -> (0..ws.size - jw.size).any { k -> jw.indices.all { m -> alike(ws[k + m], jw[m]) } } } }
            if (again) { text = joined; break }
        }
    }
    // "(Prop. : Shantisons Enterprises)": the proprietor's firm, without the wrapping
    text = text.replace(Regex("""(?i)^\W*prop(?:rietor)?\.?\s*:?\s*"""), "")
    // a short name in capitals that isn't a word ("BLND", "TGIF"): an acronym or a brand, as printed
    Regex("""^\s*([A-Z]{2,5})\s*$""").find(text)?.let { m -> if (!isBillWord(m.groupValues[1].lowercase())) return m.groupValues[1] }
    return cleanName(text).takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
}

private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

/** The first plausible date on the receipt (not in the future, not years old), as ISO. */
fun dateOf(text: String, today: LocalDate): String? {
    val t = text.lowercase()
    fun year(y: Int) = if (y < 100) 2000 + y else y
    fun ok(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(year(y), m, d) }.getOrNull()
        ?.takeIf { !it.isAfter(today.plusDays(1)) && it.isAfter(today.minusYears(3)) }
    val candidates = mutableListOf<Pair<Int, LocalDate>>()
    Regex("""\b(\d{4})[/.\-](\d{1,2})[/.\-](\d{1,2})\b""").findAll(t).forEach { m ->
        ok(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { candidates += m.range.first to it }
    }
    Regex("""\b(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})\b""").findAll(t).forEach { m ->
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); val y = m.groupValues[3].toInt()
        // day first (as in India and most places); month first only if it can't be the other way
        (ok(y, b, a) ?: ok(y, a, b))?.let { candidates += m.range.first to it }
    }
    Regex("""\b(\d{1,2})(?:st|nd|rd|th)?[\s\-/.,]*([a-z]{3})[a-z]*[\s\-/.,']*(\d{2,4})\b""").findAll(t).forEach { m ->
        val mo = months.indexOf(m.groupValues[2]) + 1
        if (mo > 0) ok(m.groupValues[3].toInt(), mo, m.groupValues[1].toInt())?.let { candidates += m.range.first to it }
    }
    // "Nov 27, 2026", "Nov 27,2026"
    Regex("""\b([a-z]{3})[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,\s*|\s+)(\d{4})\b""").findAll(t).forEach { m ->
        val mo = months.indexOf(m.groupValues[1]) + 1
        if (mo > 0) ok(m.groupValues[3].toInt(), mo, m.groupValues[2].toInt())?.let { candidates += m.range.first to it }
    }
    return candidates.minByOrNull { it.first }?.second?.toString()
}

// ---- the whole receipt ----

/**
 * Whether [next] carries on the name in [prev] rather than starting a new one: [prev] stops
 * mid-phrase ("Black coffee without", "Zinger (No") or [next] starts like a continuation.
 */
private fun carriesOn(prev: String, next: String): Boolean {
    val last = words(prev).split(' ').lastOrNull().orEmpty()
    val open = prev.count { it == '(' } > prev.count { it == ')' }
    val dangling = last in setOf("with", "without", "and", "n", "of", "in", "on", "for", "to", "w", "&", "extra", "add", "less", "no")
    val follows = next.trimStart().let { it.isNotEmpty() && (it[0].isLowerCase() || it[0] in ")&+/(") }
    return open || dangling || prev.trimEnd().endsWith('-') || prev.trimEnd().endsWith(',') || follows || brokenWord(prev, next)
}

/** The printer wrapped mid-word ("LADIES NIGH" / "T SANGRIA", "THAI GRILLE" / "D FISH"): [next] starts with the end of [prev]'s last word. */
private fun brokenWord(prev: String, next: String): Boolean =
    Regex("""[A-Za-z]{2}$""").containsMatchIn(prev.trimEnd()) && Regex("""^[B-HJ-WYZb-hj-wyz]\s+[A-Za-z]""").containsMatchIn(next.trimStart())

/** Two lines of one name, put back together (a word the printer broke is whole again). */
private fun joinName(a: String, b: String): String =
    if (brokenWord(a, b)) a.trimEnd() + b.trimStart().first() + b.trimStart().drop(1) else a.trimEnd() + " " + b.trimStart()

/** Letters that aren't a currency mark. */
private fun letters(t: String) = t.lowercase().replace(Regex("""(?<![a-z])x(?![a-z])"""), "").replace(Regex("""\b(inr|rs|usd|eur|gbp|rm|rp|myr|idr)\b"""), "").count { it.isLetter() }

/** A tax code stuck to a price ("5.90SR", "23.70Z") is split off it. */
private fun splitTaxCode(t: String) = t.replace(Regex("""(\d[.,][\dOo]{2})([A-Z]{1,3})\b"""), "$1 $2")

private val afterAmount = Regex("""(?<=\d[.,]\d{2})\s+(?=[A-Za-z]{3})""")

/**
 * A row holding two label-and-amount pairs side by side ("Total saving 0.00    Total 77.20",
 * "Qty 4    Rounding 0.00") is two rows. Only at the foot of a bill, where every piece is a
 * label with its amount: an item row ("Tea  2  40.00") has one label. The recogniser may give
 * a pair, or the lot, as one piece ("CGST 2.5% 9.00 SGST 2.5% 9.00"): it's cut after an amount.
 */
private fun splitPairs(r: Row): List<Row> {
    val parts = r.parts.flatMap { p ->
        var at = 0
        val cuts = afterAmount.findAll(p.text).toList()
        if (cuts.isEmpty()) listOf(p) else (cuts.map { it.range.first } + p.text.length).map { end ->
            val wide = (p.right - p.left) / p.text.length
            val raw = p.text.substring(at, end); val lead = raw.length - raw.trimStart().length; val part = raw.trim()
            p.copy(text = part, left = p.left + wide * at, right = p.left + wide * end).also { at = end }
        }
    }
    if (parts.size < 2) return listOf(r)
    val segs = mutableListOf(mutableListOf<OcrLine>())
    var closed = false
    for (p in parts) {
        val t = fixDigits(splitTaxCode(p.text))
        if (letters(t) >= 2 && closed) segs += mutableListOf<OcrLine>()
        segs.last() += p
        closed = numbersIn(t).isNotEmpty()
    }
    if (segs.size < 2) return listOf(r)
    val rows = segs.map { Row(it) }
    val footer = rows.all { s ->
        val t = fixDigits(splitTaxCode(s.text))
        val n = numbersIn(t)
        n.isNotEmpty() && letters(t) >= 2 && kindOf(t, true, n.last().plainInt) != Kind.ITEM
    }
    // ("Items: 24  Qty: 27  4686.00": the count and the bill's total on one row, not two counts)
    val whole = fixDigits(splitTaxCode(r.text)).let { t -> numbersIn(t).let { n -> kindOf(t, n.isNotEmpty(), n.lastOrNull()?.plainInt ?: true) } }
    if (whole == Kind.TOTAL && rows.none { s -> fixDigits(splitTaxCode(s.text)).let { t -> numbersIn(t).let { n -> n.isNotEmpty() && kindOf(t, true, n.last().plainInt) in setOf(Kind.TOTAL, Kind.SUBTOTAL) } } }) return listOf(r)
    return if (footer) rows else listOf(r)
}

/**
 * Slips a camera's text recognition makes on bills, put right with the whole bill in view:
 * the currency read as a look-alike ("RH 12.37" on a bill in RM, "S0.50" on one in $), a
 * point lost or read as something else ("024", ".02", "TOTAL 28-90"), and tax codes read in
 * lowercase or run into the price ("2.69.S", "RM3.65 s", "6.70s").
 */
fun repairOcr(rows: List<Row>): List<Row> {
    val all = rows.joinToString("\n") { it.text }
    val rm = Regex("""\bRM\s*\d""").findAll(all).count() >= 2
    val dollar = all.count { it == '$' } >= 2
    val sums = Regex("""(?i)\b(total|tota1|totai|cash|change|rounding|amount|amt|nett|net|due|paid|balance|subtotal|sub-total|gst|tax|sst|vat)\b""")
    // "−₹149.98" read as "-3149.98": the rupee sign after a minus, taken for a 3. Proven on the
    // bill when such a line comes to more than the bill's biggest printed sum but fits without
    // the 3; then it's the same glyph in the same font on every line, so every "-3…" is put right
    val biggest = rows.filter { Regex("""(?i)\btotal\b""").containsMatchIn(it.text) }
        .flatMap { r -> numbersIn(fixDigits(r.text)).filter { !it.negative }.map { it.minor } }.maxOrNull()
    val minusRupee = Regex("""-\s*3(\d[\d,]*\.\d{2})(?!\d)""")
    val rupeeAsThree = biggest != null && rows.any { r ->
        minusRupee.findAll(r.text).any { m ->
            val withThree = numbersIn("3" + m.groupValues[1]).singleOrNull()?.minor ?: 0L
            val without = numbersIn(m.groupValues[1]).singleOrNull()?.minor ?: Long.MAX_VALUE
            withThree > biggest && without <= biggest
        }
    }
    // where the prices end on the page, for a piece that's a price only by where it stands
    val priceParts = rows.flatMap { it.parts }.filter { Regex("""^\s*[$]?\d{1,6}[.,]\d{2}\s*$""").matches(it.text) }.map { it.right }.sorted()
    val priceRight = if (priceParts.size >= 3) priceParts[priceParts.size / 2] else null
    val pageW = (rows.flatMap { it.parts }.maxOfOrNull { it.right } ?: 0f) - (rows.flatMap { it.parts }.minOfOrNull { it.left } ?: 0f)
    fun fix(t: String, row: String, right: Float): String {
        var x = t
        // "Fee :45.00", "Total :₹ 45.00": a label's colon run into its amount
        // (or a piece of its own: "Fee" … ":45.00")
        x = x.replace(Regex("""(?:(?<=[A-Za-z\s])|^):(?=\s*[₹$]?\s*\d)"""), ": ")
        if (rm) x = x.replace(Regex("""\b(?:RH|RN|kM|KM)(?=\s*\d|\s*\.\d)"""), "RM")
        // (a lambda: in a replacement string "$" would mean a group)
        if (dollar) {
            x = x.replace(Regex("""(?<![A-Za-z0-9])[Ss](?=\d+[.,]\d{2}(?!\d))""")) { "$" }
            // ("S68 00": its point read as a space too; "S1224": a piece of its own, the point lost)
            x = x.replace(Regex("""(?<![A-Za-z0-9])[Ss](?=\d{1,6} \d{2}(?:\s*$|\s*\)|[.,]?\s*[A-Za-z]))""")) { "$" }
            // (only in the price column: "S102" further left is a seat or a server)
            if (priceRight != null && kotlin.math.abs(right - priceRight) <= 0.04f * pageW)
                x = x.replace(Regex("""^(\s*)[Ss](?=\d{3,6}\s*$)""")) { it.groupValues[1] + "$" }
        }
        // "$68 00": a marked price with its point read as a space (at the end, or before a word or bracket)
        x = x.replace(Regex("""(?<=[$€£₹]\s?)(\d{1,6}) (\d{2})(?=\s*$|\s*\)|[.,]?\s*[A-Za-z])""")) { "${it.groupValues[1]}.${it.groupValues[2]}" }
        // a price run into the word before it ("FILLET STEAK MED600.00"): two things
        x = x.replace(Regex("""(?<=[A-Za-z]{2})(?=\d{1,6}[.,]\d{2}(?:\s|$))""")) { " " }
        // tax codes: lowercase, doubled, or stuck on with a point
        x = x.replace(Regex("""(\d[.,]\d{2})[.]?\s*(?:[sS]{1,2}|[zZ]{1,2}|SR|ZR)\s*$"""), "$1 S")
        // a price with its point lost or misread, at the end of a money row
        // (the label can be a piece of its own: "CASH" … "486-00")
        if (sums.containsMatchIn(row)) {
            x = x.replace(Regex("""(?<![\d.,])0(\d{2})\s*$"""), "0.$1")
            x = x.replace(Regex("""(?<=\s|^)(\d{1,5})[-:](\d{2})\s*$"""), "$1.$2")
        }
        // ".02": the zero before the point not read
        x = x.replace(Regex("""(?<=\s|RM|\$)\.(\d{2})(?!\d)"""), "0.$1")
        if (rupeeAsThree) x = minusRupee.replace(x) { m -> "-₹" + m.groupValues[1] }
        // "₹O": nothing, with its zero read as a letter
        x = x.replace(Regex("""₹\s*[Oo](?![A-Za-z0-9])"""), "₹0")
        return x
    }
    return rows.map { r -> Row(r.parts.map { p -> fix(p.text, r.text, p.right).let { if (it == p.text) p else p.copy(text = it) } }) }
}

// ---- slips ----

/** Words of a fuel, toll, parking or ticket slip. */
private val slipWords = listOf("toll", "plaza", "fare", "nozzle", "nozl", "pump", "fuel", "petrol", "diesel", "volume", "vehicle", "lane", "booth",
    "journey", "density", "preset", "parking", "litre", "ltr", "ltrs", "lts", "hsd", "fastag", "fp id", "veh type", "vehicle class")
/** "Rate :", "Vehicle No.:", "Toll Plaza Name :": a field's label. */
private val fieldLabel = Regex("""^\W*[A-Za-z][A-Za-z0-9.&/()' -]{0,28}?\s*:""")
private val fuels = Regex("""(?i)\b(diesel|petrol|hsd|cng|lpg|ulp|xp ?95|xp ?100|speed|power|premium|turbojet|extra ?mile)\b""")

/** Whether the rows are a slip: mostly fields, with a slip's words. */
internal fun isSlip(rows: List<String>): Boolean {
    val w = words(rows.joinToString(" "))
    if (slipWords.count { has(w, it) } >= 2 && rows.count { fieldLabel.containsMatchIn(it) } >= 3) return true
    // a pump's slip printed without labels ("DIESEL" / "14.73L" / "AMOUNT (Rs.) 1000.00"): a
    // fuel's own name and a volume in litres (the brand words, "Speed", "Power", aren't enough)
    val fuel = Regex("""(?i)\b(?:diesel|petrol|hsd|cng|ulp|xp ?95|xp ?100)\b""").containsMatchIn(rows.joinToString("\n"))
    val litres = rows.any { Regex("""(?i)(?<![\d.,])\d{1,3}[.,]\d{1,3}\s*(?:l|ltr|ltrs|lts|litres?)\b""").containsMatchIn(it) }
    // (or with the rate and the volume in words, "Rate 104.50 / Volume 9.57 / Amount 1000.00")
    return fuel && (litres || has(w, "rate") && pumpSale(rows) != null)
}

/**
 * A slip's amount: the one labelled a total (the last firmly labelled, else the largest); or a
 * pump's sale, which is its rate times its litres; or the only amount marked as rupees.
 */
internal fun slipTotal(rows: List<String>, totals: List<Pair<Long, Boolean>>, sums: List<PrintedSum> = emptyList(), paid: List<Long> = emptyList()): Long? {
    // a total the payment bears out, as read or with its lost point put back ("TOTAL RM 8600" / "VISA RM 86.00")
    sums.filter { it.label >= 1 }.flatMap { listOfNotNull(it.amount, it.alt) }.firstOrNull { it > 0 && it in paid }?.let { return it }
    totals.lastOrNull { it.second && it.first > 0 }?.let { return it.first }
    totals.filter { it.first > 0 }.maxOfOrNull { it.first }?.let { return it }
    pumpSale(rows)?.let { return it }
    val marked = rows.flatMap { numbersIn(it) }.filter { it.marked && !it.negative && it.minor > 0 }.map { it.minor }.distinct()
    return marked.singleOrNull()
}

/** At a pump, the sale: an amount that's two other numbers (rate and litres) multiplied, the three not all on one row (an item's row holds its own). */
internal fun pumpSale(rows: List<String>): Long? {
    val dec = rows.flatMapIndexed { r, t -> Regex("""(?<![\d.,])(\d{1,6})[.,](\d{1,3})(?!\d)""").findAll(t).mapNotNull { (it.groupValues[1] + "." + it.groupValues[2]).toBigDecimalOrNull()?.let { v -> r to v } }.toList() }
    val money = rows.flatMapIndexed { r, t -> Regex("""(?<![\d.,])\d{1,6}[.,]\d{2}(?![\d.,])""").findAll(t).map { r to it.value.replace(',', '.').toBigDecimal() }.toList() }
    // (a slip is short: a long bill's many numbers multiply into one another by chance)
    if (dec.size > 14) return null
    val top = money.maxOfOrNull { it.second } ?: return null
    return money.filter { (rc, c) -> c.compareTo(top) == 0 && c >= TEN && dec.indices.any { i -> dec.indices.any { j ->
        val (ra, a) = dec[i]; val (rb, b) = dec[j]
        i < j && a > ONE_HALF && b > ONE_HALF && a.compareTo(c) != 0 && b.compareTo(c) != 0 && ra != rb && ra != rc && rb != rc && (a * b - c).abs() <= minOf(BigDecimal.ONE, c * PER_MILLE_2)
    } } }.maxOfOrNull { it.second }?.movePointRight(2)?.toLong()
}

/** What a slip was for: the fuel it names, else a toll, parking, or a fare. */
internal fun slipItem(rows: List<String>): String? {
    val all = rows.joinToString("\n")
    Regex("""(?i)\b(?:product|fuel\s*type|fuel|grade)\s*[:.]?\s*:?\s*([A-Za-z][A-Za-z0-9 -]{1,18}?)\s*$""", RegexOption.MULTILINE).find(all)
        // ("HSD Diesel": the plain name over the trade's)
        ?.groupValues?.get(1)?.let { v -> fuels.findAll(v).map { it.value }.toList().let { f -> f.firstOrNull { it.lowercase() in setOf("diesel", "petrol") } ?: f.firstOrNull() }?.let { return tidyCase(it) } }
    fuels.find(all)?.let { return tidyCase(it.value) }
    val w = words(all)
    return when {
        has(w, "toll") || has(w, "plaza") -> "Toll"
        has(w, "parking") -> "Parking"
        hasAny(w, listOf("fuel", "pump", "nozzle", "petrol")) -> "Fuel"
        has(w, "fare") -> "Fare"
        else -> null
    }
}

private val netSpeed = Regex("""(?i)[KMG]?B/s""")
/** A table of tip choices printed under the bill. */
private val suggestedTipWords = listOf("suggested tip", "suggested extra tip", "suggested gratuity", "tip guide", "tip suggestions", "tip calculation")

/** A half of GST, as Indian bills print it. */
private val gstHalf = Regex("""\b(?:cgst|sgst|utgst)\b""")
/** The first heading of a line-number column ("SL", "S.No", "Sr", "#"; "S1" as words reads it "sl"). */
private val serialHeads = setOf("sl", "s", "sno", "sr", "srno", "si", "no", "#")
/** A line number leading a row, before a word: "7  OREO SHAKE", "3. Tea". */
private val leadSerial = Regex("""^\s*\d{1,2}[.)]?(?=\s+[A-Za-z])""")

private val statusBar = Regex("""^\s*\d{1,2}:\d{2}(?:\s*[AaPp][Mm])?(?:\s|$)""")

/** A row that ends in a number with letters on it, with at most a tax code after ("FOIL 30CM*7.62M  *S", "NOTE BOOK 120'S"). */
private val sizeAtEnd = Regex("""\d['"]?[A-Za-z]+\W*(?:\s[*(]*[A-Z]{1,2}\)?)?\s*$""")

/** How many are in the pack, at the end of a name's word: "10S", "100S". */
private val packSize = Regex("""(?<=[A-Za-z'")] )\d{1,3}S(?![\w.,])""")

/** "PI12PJ11-4-6/300", "WA44-A - 12": more digits than letters, and no word among them. */
private fun stockCode(t: String) = t.count { it.isDigit() } >= maxOf(2, letters(t)) && !Regex("""(?<![A-Za-z\d])[A-Za-z]{3,}(?![A-Za-z\d])""").containsMatchIn(t)

/**
 * Reads a receipt from its rows. [today] bounds which dates are believable. [seen], when given,
 * is filled with the rows as the parser left them, for [GraphModel] (from the last pass made).
 */
fun parseReceipt(rows0: List<Row>, today: LocalDate = LocalDate.now(), seen: Seen? = null): RawReceipt {
    // a screenshot (a delivery app's order page): the phone's status bar along the top, its
    // clock with the battery or signal beside it ("3:09  518"), is no part of the bill
    val bar = rows0.take(2).indexOfFirst { statusBar.containsMatchIn(it.text) && letters(it.text) <= 3 }
    // and what wraps under it: the network speed ("KB/s") and stray icons read as symbols
    val shown = if (bar < 0) rows0 else rows0.filterIndexed { i, r ->
        !(i == bar || i in bar + 1..bar + 2 && (netSpeed.matches(r.text.trim()) || r.text.none { it.isLetterOrDigit() } || r.text.trim().length <= 2))
    }
    val rows = repairOcr(shown)
    val strict = parseRows(rows, today, paise = true, seen)
    // every price turned away as a whole number: the bill isn't priced in paise after all
    // (when the bill printed a total, only if they come near it: "AMPANG 210" over a parking
    // ticket's "Total RM7.00" is a place, not a price)
    if (strict.items.isEmpty()) parseRows(rows, today, paise = false, seen).takeIf { loose ->
        loose.items.isNotEmpty() && (strict.totals.isEmpty() || loose.items.sumOf { it.amount } <= 2 * strict.totals.maxOf { it.first })
    }?.let { return it }
    return strict
}

private fun parseRows(rows: List<Row>, today: LocalDate, paise: Boolean, seen: Seen? = null): RawReceipt {
    val all = rows.joinToString("\n") { it.text }
    /** [led]: the row began with its line number (a bill with an "SL" column), taken off [text]. */
    /** [named]: the name of the price under it, whatever words are in it. */
    data class R(val row: Row, val text: String, val nums: List<Num>, val kind: Kind, val led: Boolean = false, val named: Boolean = false)

    // A bill that prints its prices with paise ("230.00"): mostly decimals, or its totals all
    // written with paise and other prices too. On such a bill a whole number isn't a price (a
    // postcode, a pump number, a count), and a price that comes back as "180 00" or "INR 38 23"
    // is put back together.
    val firstPass = rows.map { numbersIn(fixDigits(splitTaxCode(it.text))) }
    val flat = firstPass.flatten()
    val sumNums = rows.indices.mapNotNull { i ->
        val n = firstPass[i].lastOrNull() ?: return@mapNotNull null
        n.takeIf { kindOf(fixDigits(splitTaxCode(rows[i].text)), true, n.plainInt) in setOf(Kind.TOTAL, Kind.SUBTOTAL) }
    }
    // (or its money, the amounts with a currency mark, nearly all written with cents: dates,
    // times, table numbers and counts can outnumber the prices on a short bill)
    val marked = flat.filter { it.marked }
    val paiseStyle = paise && (
        (flat.count { it.decimals } >= 3 && flat.count { it.decimals } * 10 >= flat.size * 3) ||
            (sumNums.isNotEmpty() && sumNums.all { it.decimals } && flat.count { it.decimals } - sumNums.size >= 2) ||
            (marked.count { it.decimals } >= 4 && marked.count { it.decimals } * 4 >= marked.size * 3)
        )
    fun prep(t: String): String {
        // the rate and amount printed with no gap ("3999.003999.00"): two numbers
        val f = splitTaxCode(t).let { s ->
            // ("GARBAGE BAG 10S": a pack of ten on a bill priced in paise, not 105)
            if (!paiseStyle) fixDigits(s) else buildString {
                var at = 0
                packSize.findAll(s).forEach { m -> append(fixDigits(s.substring(at, m.range.first))); append(m.value); at = m.range.last + 1 }
                append(fixDigits(s.substring(at)))
            }
        }.replace(Regex("""(\d\.\d{2})(?=\d{1,7}\.\d{1,2}(?!\d))"""), "$1 ")
            // a count printed "1-00" (its point read as a dash), in front of a price
            .replace(Regex("""(?<=^|\s)(\d{1,3})-00(?=\s+\d)"""), "$1.00")
        if (!paiseStyle) return f
        // ("71 60 S": with the tax code after it)
        val g = f.replace(Regex("""(\d) (\d{2})((?:\s+[A-Z]{1,3}){0,2})\s*$"""), "$1.$2$3")
        // a tax worked to three places ("8.380"), not eight thousand: prices here have two
        return if (weightOn(g) != null) g else g.replace(Regex("""(?<![\d.,])(\d{1,3})\.(\d{2})0(?![\d.,])"""), "$1.$2")
    }
    /** A row with a date on it says when, unless it's a total that only shares the row with one ("28-Nov-2024  Net Amount: 4800.00"). */
    fun kindAt(t: String, nums: List<Num>): Kind {
        val k = kindOf(t, nums.isNotEmpty(), nums.lastOrNull()?.plainInt ?: true)
        if (dateOf(t, today) == null) return k
        return if ((k == Kind.TOTAL || k == Kind.SUBTOTAL) && nums.lastOrNull()?.decimals == true && hasAny(words(t), strongTotalWords + subtotalWords)) k else Kind.META
    }
    var read = rows.flatMap(::splitPairs).map { r ->
        val t = prep(r.text)
        val nums = numbersIn(t)
        R(r, t, nums, kindAt(t, nums))
    }
    /** A row that's only a serial number ("5"), left over from a two-line name. */
    fun isSerial(r: R) = Regex("""^\s*\d{1,2}[.)]?\s*$""").matches(r.text)
    /** "1  KADAI PANNER": a serial and a name, with the price on the next row. */
    fun serialName(r: R): String? {
        val m = Regex("""^\s*\d{1,3}[.)]?\s+(.*[A-Za-z].*)$""").find(r.text) ?: return null
        return if (r.nums.size == 1 && r.nums[0].plainInt && r.nums[0].start <= 3 && letters(m.groupValues[1]) >= 3) m.groupValues[1] else null
    }
    /** Only a price on the row: its name is on the row(s) above. */
    // (a stock code leading it, "Z417  1.00  160.00  160.00", names nothing)
    fun priceOnly(r: R) = r.nums.isNotEmpty() && letters(r.text.replace(Regex("""(\s+[A-Z]{1,3}){1,2}\s*$"""), "").replace(Regex("""^\s*[A-Z]{1,5}\d{3,}\b"""), "")) < 2 && !isSerial(r)
    /** On a bill priced in paise, a whole number with no money mark isn't a price: a postcode, a code, a count. */
    fun notAPrice(n: Num) = paiseStyle && !n.decimals

    // the column headings ("Item  Qty  Rate  Amount"): what's above them is the shop's details
    // (read from the words alone: "S1 Item Qty" can come back with "S1" looking like a number)
    fun headerLike(r: R) = r.kind == Kind.HEADER || words(r.row.text).split(' ').count { it in headerWords } >= 3
    val firstSum = read.indexOfFirst { (it.kind == Kind.TOTAL || it.kind == Kind.SUBTOTAL) && !headerLike(it) }.let { if (it < 0) read.size else it }
    // (not a table of tax under the items, "GST  Taxable Amount  CGST  Total", with priced lines above it)
    fun priced(r: R) = r.kind == Kind.ITEM && r.nums.lastOrNull()?.decimals == true && letters(r.text) >= 2
    val header = read.withIndex().firstOrNull { (i, r) -> i < firstSum && headerLike(r) && read.take(i).count(::priced) < 2 }?.index ?: -1
    // "SL  ITEM  QTY  RATE …": the first column numbers the lines, so a number leading a row under
    // it is that ("7  OREO SHAKE  5.0%  320.00"), never a quantity; it's blanked out (positions
    // kept) and remembered, since it also says the row starts a new item
    // The same without the heading, when the priced lines are numbered 1, 2, 3 in turn (three or more:
    // two could be one of this and two of that), and the numbers aren't how many at the row's rate
    val firstHead = if (header >= 0) words(read[header].row.text).split(' ').firstOrNull() else null
    val numbered = read.withIndex().filter { (i, r) -> i > header && i < firstSum && priced(r) }.map { it.value }.takeIf { it.size >= 3 && (firstHead == null || firstHead !in setOf("qty", "quantity", "qnty", "nos")) }
        ?.withIndex()?.all { (k, r) ->
            val n = leadSerial.find(r.text)?.value?.filter { it.isDigit() }?.toLongOrNull()
            n == k + 1L && (n == 1L || r.nums.dropLast(1).drop(1).none { it.minor * n == r.nums.last().minor })
        } ?: false
    val serialCol = firstHead != null && firstHead in serialHeads || numbered
    if (serialCol) read = read.mapIndexed { i, r ->
        val m = leadSerial.find(r.text)
        if (i <= header || m == null) r else {
            val t = " ".repeat(m.range.last + 1) + r.text.substring(m.range.last + 1)
            val nums = numbersIn(t)
            R(r.row, t, nums, kindAt(t, nums), led = true)
        }
    }

    // "Dhaba 77", "Cafe 1947" heading the bill: the shop's name, not something bought for 77
    read.firstOrNull()?.let { r -> if (r.kind == Kind.ITEM && numberedName(r.text) && read.drop(1).count { it.kind == Kind.ITEM } >= 2) read = listOf(R(r.row, r.text, emptyList(), Kind.TEXT)) + read.drop(1) }

    // A row in the middle of the items that reads as a payment, a tip or a round-off ("Visa
    // sticker  120.00", "Q tips  60.00"): those come after what was bought, so with priced items
    // above it and below it, and no sum printed yet, it's one of them
    val firstSumAt = read.indexOfFirst { it.kind == Kind.TOTAL || it.kind == Kind.SUBTOTAL }.let { if (it < 0) 0 else it }
    val itemAt = read.indices.filter { it > header && it < firstSumAt && read[it].kind == Kind.ITEM && letters(read[it].text) >= 3 && read[it].nums.last().minor > 0 && (!paiseStyle || read[it].nums.last().decimals) }
    if (itemAt.size >= 2) read = read.mapIndexed { i, r ->
        if (i > itemAt.first() && i < itemAt.last() && r.kind in setOf(Kind.PAYMENT, Kind.TIP, Kind.ROUND) && r.nums.last().minor > 0 && !r.nums.last().negative && (!paiseStyle || r.nums.last().decimals) &&
            Regex("""[A-Za-z]{3,}""").findAll(r.text).count() >= 2) r.copy(kind = Kind.ITEM) else r
    }

    // "Base fare 50.00 / Distance fare 120.00 / Total 170.00", "Cab fare 200.00" among a trip's costs:
    // a fare is the whole bill only when no total under it comes to more
    fun fare(r: R) = words(r.text).split(' ').let { ws -> "fare" in ws && ws.none { it in setOf("total", "net", "grand", "payable", "amount", "due") } }
    read = read.mapIndexed { i, r ->
        if (r.kind == Kind.TOTAL && fare(r) && read.drop(i + 1).any { it.kind == Kind.TOTAL && !fare(it) && it.nums.last().minor > r.nums.last().minor }) r.copy(kind = Kind.ITEM) else r
    }

    // Each name over its price ("WOODEN TABLE" / "1 x 4500.00  4500.00"): a row of words with a price
    // alone right under it, among what was bought, is that price's name whatever its words. Passed
    // over for one of them ("table", "time"), it left its price to the next name, and every name
    // after it a price out. (Only when the items start with a name and end with a price: other
    // bills print the name under it.)
    var namesOver = false
    run {
        val end = read.indexOfFirst { (it.kind == Kind.TOTAL || it.kind == Kind.SUBTOTAL) && it.nums.isNotEmpty() }.let { if (it < 0) read.size else it }
        val zone = header + 1 until end
        // (a number in it is its size or its code, not a price: "SCHOOL GLUE 120ML", "A6 NOTE BOOK 120'S")
        fun sized(r: R) = r.nums.all(::notAPrice) || sizeAtEnd.containsMatchIn(r.row.text) && !Regex("""(?<!\S)\d+[.,]\d{2}(?!\S)""").containsMatchIn(r.row.text)
        fun own(r: R) = sized(r) && ':' !in r.text && !priceOnly(r) && !stockCode(r.text) && dateOf(r.text, today) == null && labelWords(r.text).split(' ').filter { it !in metaParts }.sumOf { w -> w.count { it.isLetter() } } >= 3
        fun price(r: R) = r.kind == Kind.ITEM && priceOnly(r) && r.nums.last().minor > 0 && !notAPrice(r.nums.last())
        val last = zone.lastOrNull { i -> read[i].kind == Kind.ITEM || own(read[i]) } ?: return@run
        val first = zone.first { i -> price(read[i]) || i == last }
        val above = (first - 1 downTo zone.first).firstOrNull { !stockCode(read[it].text) }?.let { read[it] }
        if (!price(read[last]) || above == null || letters(above.text) < 3 || above.kind == Kind.META && !own(above)) return@run
        read = read.mapIndexed { i, r ->
            // (the row under it, or the one after its stock code)
            val under = if (i in zone && i < last && own(r)) (i + 1..last).first { it == last || price(read[it]) || !stockCode(read[it].text) }.let { read[it] } else return@mapIndexed r
            if (!price(under)) return@mapIndexed r
            namesOver = true
            val k = kindOf(r.text, true, plainLast = false)
            val bought = k == Kind.ITEM || end < read.size && (k == Kind.PAYMENT || k == Kind.TOTAL && fare(r) && read[end].nums.last().minor > under.nums.last().minor)
            if (bought) r.copy(kind = Kind.TEXT, named = true) else r
        }
    }

    // the rows as read so far, and the shape of each priced one below the column titles, for the model
    seen?.let { s ->
        val skip = setOf(Kind.META, Kind.HEADER, Kind.TEXT)
        val ps = read.withIndex().filter { (i, r) -> i > header && r.kind !in skip && r.nums.isNotEmpty() && !notAPrice(r.nums.last()) }
            .map { (i, r) -> Priced(i, r.text, if (r.nums.last().negative) -r.nums.last().minor else r.nums.last().minor, r.nums, r.row) }
        s.shapes = if (ps.size < 2) emptyMap() else rowShapes(ps, read.map { it.row }).let { fs -> ps.indices.associate { ps[it].at to fs[it] } }
        s.rows = read.map { SeenRow(it.kind, it.text, it.nums, it.row) }
    }

    val items = mutableListOf<ReadItem>()
    val subtotals = mutableListOf<Long>(); val tips = mutableListOf<Long>(); val totals = mutableListOf<Pair<Long, Boolean>>()
    val adjustments = mutableListOf<Adjustment>()
    val sums = mutableListOf<PrintedSum>()
    var now = -1                 // the row being read
    fun total(amount: Long, strong: Boolean, alt: Long? = null, whole: Boolean = false) { totals += amount to strong; sums += PrintedSum(amount, if (strong) 2 else 1, alt, whole, now) }
    fun subtotal(amount: Long, alt: Long? = null) { subtotals += amount; sums += PrintedSum(amount, 0, alt, row = now) }
    /** Priced rows that aren't an item, a sum or anything added, in the order printed: what was paid and given back, and those passed over. */
    val others = mutableListOf<Entry>()
    /** On a bill priced in paise, a bare whole number of three or more digits may have lost its point ("8600", "$270"). */
    // where the prices end on the page: the right edge of the decimal amounts
    val priceEdge = read.filter { it.nums.lastOrNull()?.decimals == true }.map { it.row.parts.last().right }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
    val pageWidth = (read.maxOfOrNull { it.row.parts.last().right } ?: 0f) - (read.minOfOrNull { it.row.parts.first().left } ?: 0f)
    fun lostPoint(r: R, n: Num): Boolean = paiseStyle && !n.decimals && n.whole in 100..999_999 && n === r.nums.last() &&
        r.text.substring(n.start, n.end).none { it == ',' || it == '.' || it == '\'' } &&
        // in the price column, not a postcode or a site number further left
        priceEdge != null && kotlin.math.abs(r.row.parts.last().right - priceEdge) <= 0.03f * pageWidth
    fun signed(n: Num) = if (n.negative) -n.minor else n.minor
    /**
     * "$200" or "$1224" on a bill whose marked prices all have cents: "$2.00" and "$12.24" with
     * the point lost (a printer writes its prices one way), not two hundred dollars.
     */
    fun markedLost(r: R, n: Num): Boolean = paiseStyle && n.marked && !n.decimals && !n.negative && n.whole in 100..999_999 &&
        r.text.substring(n.start, n.end).let { t -> t.any { it in "$€£" } && t.none { it == ',' || it == '.' || it == '\'' } }
    /** What a line's amount comes to, a lost point put back. */
    fun valueOf(r: R, n: Num): Long = (if (markedLost(r, n)) n.whole else n.minor).let { if (n.negative) -it else it }
    val paid = mutableListOf<Long>(); val change = mutableListOf<Long>()
    var firstItem = -1
    var seenTotal = false        // any total: no more unnamed prices or loose names after it
    var closed = false           // a grand total: no more items at all
    var paying = false           // how it was paid: no more items, and nothing after adds to the bill
    // money off printed under the last item, and which item that is
    var offItem = 0L; var offAt = -1
    var done = false             // a tax recap under the total: the rest is repetition
    var seenSubtotal = false
    var lastItemRow = -1
    var lastItemBare = false     // the last item was a price alone, nothing to name it
    var lastNamedBelow = false   // the last item took its name from the row under it (names print under prices)
    var lastMarked = false       // the last item had its quantity marked ("x 1"): rows under it are its options
    var namedUnder = 0           // lines under the last item taken into its name
    var lastBare: Long? = null   // a price alone on the row just above ("INR 1,606" / "Total To Pay")
    var totalLabel = 0           // "Total To Pay" alone: its amount is on one of the next rows
    var lostGrandAt = -1         // ...and never found: where among the sums the grand total stood
    var lostGrandRow = -1
    var payLabel = 0             // "Cash" (1) or "Change" (2) alone, the amount below
    val used = mutableListOf<Float>()
    val pending = mutableListOf<String>()   // a name on its own row(s), waiting for its price below
    var pendingFresh = false                // ...that began with its line number: the start of an item
    var pendingRow = -1                     // ...the last of them
    var pendingStart = -1                   // ...and the first
    val gstHalves = mutableListOf<Long>()   // CGST / SGST / UTGST amounts read
    val gstBlank = mutableListOf<Pair<Int, Int>>()   // ...and their labels read with no amount (where, among the sums, and on which row)

    // where the prices of the items end on the page (its right edge, when there's nothing else to go by)
    val itemEdge = read.filter { it.kind == Kind.ITEM && letters(it.text) >= 3 && it.row.parts.size > 1 }.map { it.row.parts.last().right }.sorted().let { if (it.isEmpty()) read.maxOfOrNull { r -> r.row.parts.last().right } else it[it.size / 2] }
    val aside = mutableListOf<Aside>()
    /** Keeps a row that's no item by its words, when all else about it says it could be: a name of its own, and a price where the prices are. */
    fun setAside(r: R, nums: List<Num> = r.nums, instead: Adjustment? = null) {
        val a = nums.lastOrNull() ?: return
        if (seenTotal || seenSubtotal || paying || a.negative || notAPrice(a) || itemEdge == null || kotlin.math.abs(r.row.parts.last().right - itemEdge) > 0.05f * pageWidth) return
        val it0 = itemOf(r.text.substring(0, if (nums === r.nums) r.text.length else a.end), nums) ?: return
        if (words(it0.name).split(' ').filter { it !in metaParts }.sumOf { w -> w.count { it.isLetter() } } < 3) return
        aside += Aside(it0.copy(confidence = r.row.confidence, after = sums.size, row = now), items.size, instead)
    }

    /** Whether the rows after [i] carry on a name (more name rows, then a price alone). */
    fun nameContinuesBelow(i: Int): Boolean {
        // the printer broke a word at the end of this row ("EAGLE RIDER" / "S TENDER LAM")
        if (i + 1 < read.size && read[i + 1].kind == Kind.TEXT && brokenWord(read[i].text, read[i + 1].text)) return true
        var k = i + 1
        while (k < read.size && (isSerial(read[k]) || (read[k].kind == Kind.TEXT && read[k].nums.isEmpty()) || stockCode(read[k].text) && !priceOnly(read[k]))) k++
        return k < read.size && priceOnly(read[k])
    }

    /** A row of words: part of an item's name, above its price or under it. */
    fun asName(i: Int, text: String, fresh: Boolean = false) {
        if (seenTotal || paying || letters(text) < 2) return
        // the count of what was bought ("TOTAL QTY: 2.000"), not a name
        if (Regex("""\btotal\b""").containsMatchIn(labelWords(text))) return
        // a note on the price above ("DISC ITEM -40%"), not more of a name; a heading ("Tax Summary")
        if ('%' in text || hasExactly(labelWords(text), priceNoteWords) || hasAny(words(text), summaryWords)) return
        // led by its line number ("5  BLACK COFFE WITHOUT"): a new item starts here, whatever's above
        // (unless that's a price still without a name, and no other follows: '4 1/2" TROWEL')
        if (fresh && !(lastItemBare && lastItemRow == i - 1 && !nameContinuesBelow(i))) { pending.clear(); pending += text; pendingFresh = true; pendingRow = i; pendingStart = i; return }
        // the second line of the item above ("Zinger Double Layer (No" / "Bun) - T"), unless
        // a price alone follows, which makes it the start of the next item's name
        // (an item above with no name of its own takes it whatever follows: the bill puts names under prices)
        // (but not where names print over their prices: there it's the next one's)
        val lastNameless = items.isNotEmpty() && (items.last().name == "Item" || items.last().name.count { it.isLetter() } < 2) && !(namesOver && nameContinuesBelow(i))
        // under "Potato Chilli Cheese x 1   299" (a delivery app's order): its options and size
        // ("Parmesan Oregano", "Potato Chilli Cheese 15cm"), not more of its name
        if (lastMarked && !lastNameless && lastItemRow >= 0 && lastItemRow == i - 1 && pending.isEmpty() && !nameContinuesBelow(i)) {
            lastItemRow = i
            return
        }
        // a third line and more under an item ("5 in 1 SmokyBox  223.80" / "Plain Rice Bowl" /
        // "2pc Smoky Wings" / …): what's in the combo, not more of its name
        if (!lastNameless && namedUnder >= 1 && lastItemRow >= 0 && lastItemRow == i - 1 && pending.isEmpty() && !carriesOn(items.last().name, text)) {
            lastItemRow = i
            return
        }
        if (lastItemRow >= 0 && lastItemRow == i - 1 && pending.isEmpty() && (lastNameless || !nameContinuesBelow(i))) {
            lastItemBare = false
            if (!lastNameless) namedUnder++
            if (lastNameless) lastNamedBelow = true
            val last = items.removeAt(items.size - 1)
            // an item that had only a code for a name ("9066468  1 x 8.02") is named by the line under it
            // (and a line that's only another code, "LBFM745", names nothing: the item keeps what it had)
            val name = if (last.name == "Item" || last.name.count { it.isLetter() } < 2) cleanName(text) else cleanName(joinName(last.name, text))
            items += last.copy(name = name.ifBlank { last.name })
            lastItemRow = i
        } else if (pending.isNotEmpty() && pending.size < 3 && (pendingFresh || carriesOn(pending.last(), text))) pending += text
        // a shelf or stock code between a name and its price ("HANDKERCHIEF" / "PI12PJ11-4-6" /
        // "1 x 4.50  4.50"): the name still stands
        else if (pending.isNotEmpty() && stockCode(text) && nameContinuesBelow(i)) {}
        else {
            // "5  Mutton  1  220.00" / "Biriyani" / "Soft Drinks" / "6  1  40.00": a line right under an
            // item that the next name doesn't carry on from was the end of that item's name
            if (pending.size == 1 && !pendingFresh && items.isNotEmpty() && pendingStart == lastItemRow + 1 && pendingRow == i - 1) {
                val last = items.removeAt(items.size - 1)
                items += last.copy(name = cleanName(joinName(last.name, pending[0])).ifBlank { last.name })
            }
            pending.clear(); pending += text; pendingFresh = false; pendingStart = i
        }
        pendingRow = i
    }

    /**
     * The quantity and rate printed under an item's name and amount ("OREO SHAKE  320.00" /
     * "2  160.00"), read as one number when the space between them is lost ("2160.00"): the
     * quantity, when quantity times rate is [amount].
     */
    fun qtyUnder(r: R, amount: Long): Int? {
        val n = r.nums
        // the rate on its own ("@ 18.90" under two that came to 37.80)
        if (n.size == 1 && n[0].decimals && '@' in r.text && n[0].minor > 0 && amount % n[0].minor == 0L && amount / n[0].minor in 1..99) return (amount / n[0].minor).toInt()
        if (n.size == 2 && n[0].plainInt && n[0].whole in 2..99 && n[0].whole * n[1].minor == amount) return n[0].whole.toInt()
        if (n.size != 1 || !n[0].decimals) return null
        val digits = r.text.substring(n[0].start, n[0].end).filter { it.isDigit() }
        if (digits.length < 4) return null
        for (k in 1..2) {
            val q = digits.take(k).toLong()
            val rate = digits.drop(k).toLongOrNull() ?: continue
            if (q in 2..99 && digits[k] != '0' && q * rate == amount) return q.toInt()
        }
        return null
    }

    // A bill whose items lead with their count ("1  Panang Curry Beef Stew Soup  $20.00") prints
    // an item's options under it, indented and with no count of their own ("Spicy 3", "Shrimp
    // $2.00", "Add Chicken $2.00"): they're that item, priced ones adding to it, not more items
    // and not more of its name
    fun countLed(r: R) = r.row.parts.size >= 2 && Regex("""\d{1,2}""").matches(r.row.parts.first().text.trim()) && letters(r.row.parts[1].text) >= 2
    fun nameLeft(r: R) = r.row.parts.firstOrNull { letters(it.text) >= 2 }?.left
    val countColumn = read.count { countLed(it) && it.nums.size >= 2 } >= 2
    // where the items' names start (an item whose count wasn't read still has its name there)
    val nameColumn = read.filter { countLed(it) && it.nums.size >= 2 }.mapNotNull { nameLeft(it) }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
    var optionsFrom: Float? = null   // the left edge of the last item's name
    fun optionOfLast(r: R): Boolean {
        val from = optionsFrom ?: return false
        val left = nameLeft(r) ?: return false
        return countColumn && !seenSubtotal && !seenTotal && !paying && items.isNotEmpty() && !countLed(r) && left > from + 0.04f * pageWidth
    }

    var adjCount = 0
    var lastAdjRow = -1   // the row the latest tax, charge or tip came from
    fun pay(amount: Long) { paid += amount; others += Entry(What.PAID, now, amount) }
    fun given(amount: Long) { change += amount; others += Entry(What.CHANGE, now, amount) }
    read.forEachIndexed { i, r ->
        if (done) return@forEachIndexed
        now = i
        if (adjustments.size != adjCount) { adjCount = adjustments.size; lastAdjRow = i - 1 }
        val bare = lastBare
        lastBare = null
        if (i <= header) return@forEachIndexed
        if (isSerial(r)) return@forEachIndexed
        if (r.named && !seenTotal && !paying) {
            val numbered = serialName(r)
            asName(i, (numbered ?: r.text.replace(serial, "").replace(itemCode, "")).trim(), fresh = r.led || numbered != null)
            return@forEachIndexed
        }
        val w = words(r.text)
        if ((seenTotal || paying) && hasAny(w, summaryWords)) { done = true; return@forEachIndexed }
        // "Suggested Extra Tip: 18% (Tip 12.24, You pay 113.86)": choices, not the bill
        if ((seenTotal || seenSubtotal || items.isNotEmpty()) && hasAny(w, suggestedTipWords)) { done = true; return@forEachIndexed }
        val labelOnly = r.nums.isEmpty() && (hasAny(w, strongTotalWords) ||
            (has(w, "total") && w.split(' ').all { it in setOf("total", "amount", "amt", "rs", "inr", "rm", "rp", "bill", "net", "the", "to", "pay", "s") }))
        if (labelOnly) {
            when {
                bare != null -> { total(bare, true); seenTotal = true }
                // "22.000" / "Total.": the label under its amount
                lastItemBare && lastItemRow == i - 1 -> { total(items.removeAt(items.size - 1).amount, true); seenTotal = true }
                // every amount printed half a line above its label ("Gratuity  101.62" / "Bill
                // Total"): the amount read with the row above is the total, when it's the sum
                // printed before plus everything added since
                lastAdjRow == i - 1 && sums.isNotEmpty() && adjustments.isNotEmpty() && run {
                    val last = adjustments.last()
                    val j = sums.size - 1
                    val since = adjustments.dropLast(1).filter { it.after > j }.sumOf { it.amount }
                    last.amount > sums[j].amount && kotlin.math.abs(sums[j].amount + since - last.amount) <= 1
                } -> {
                    total(adjustments.removeAt(adjustments.size - 1).amount, true)
                    adjCount = adjustments.size
                    seenTotal = true; closed = true
                }
                else -> { totalLabel = 2; lostGrandAt = sums.size; lostGrandRow = i }
            }
            pending.clear()
            return@forEachIndexed
        }
        if (totalLabel > 0 && r.nums.isNotEmpty() && (priceOnly(r) || r.kind == Kind.PAYMENT)) {
            total(r.nums.last().minor, true); seenTotal = true; totalLabel = 0; lostGrandAt = -1
            if (r.kind == Kind.PAYMENT) { pay(r.nums.last().minor); paying = true }
            return@forEachIndexed
        }
        if (totalLabel > 0) totalLabel--
        // "Cash" / "Change" alone, the amount under it
        if (r.nums.isEmpty() && r.kind != Kind.META && letters(r.text) <= 14 && (seenTotal || items.isNotEmpty()) && labelWords(r.text).let { l -> hasAny(l, payWords) || hasExactly(l, changeWords) }) {
            payLabel = if (hasExactly(w, changeWords)) 2 else 1
            paying = true; pending.clear()
            return@forEachIndexed
        }
        if (payLabel != 0 && priceOnly(r)) {
            if (payLabel == 2) given(r.nums.last().minor) else pay(r.nums.last().minor)
            payLabel = 0
            return@forEachIndexed
        }
        payLabel = 0
        // a line given free: nothing to pay, and the rows under it are its options
        if (!seenTotal && !paying && letters(r.text) >= 3 && freeTail.containsMatchIn(r.text)) {
            pending.clear(); lastItemRow = i; lastMarked = true
            return@forEachIndexed
        }
        // "SGST" with its amount lost (read onto the row above, or not at all)
        if (!paying && r.nums.isEmpty() && gstHalf.containsMatchIn(w) && letters(r.text) <= 12) { gstBlank += sums.size to i; return@forEachIndexed }
        val nameRow = serialName(r)
        val kind = if (nameRow != null && r.kind == Kind.ITEM) Kind.TEXT else r.kind
        // priced: added to the item ("Shrimp  $2.00"); a level or choice ("Spicy 3", "Chicken"): nothing
        // to add. An option costs less than its dish: as much or more is the next dish, its count not read
        val optPrice = r.nums.lastOrNull()?.takeIf { a -> kind == Kind.ITEM && !a.negative && (!notAPrice(a) || markedLost(r, a)) }
        if ((kind == Kind.TEXT || kind == Kind.ITEM) && optionOfLast(r) && (optPrice == null || valueOf(r, optPrice) < items.last().amount)) {
            if (optPrice != null) {
                val last = items.removeAt(items.size - 1)
                items += last.copy(amount = last.amount + valueOf(r, optPrice), alt = null, confidence = minOf(last.confidence, r.row.confidence, if (markedLost(r, optPrice)) 0.5f else 1f))
                used += r.row.confidence
            }
            lastItemRow = i; pending.clear()
            return@forEachIndexed
        }
        when (kind) {
            Kind.TEXT -> { asName(i, (nameRow ?: r.text).trim(), fresh = nameRow != null || (r.led && r.nums.isEmpty())); return@forEachIndexed }
            Kind.HEADER, Kind.META -> { setAside(r); pending.clear(); return@forEachIndexed }
            // how it was paid: never something bought, and the end of the items
            Kind.PAYMENT -> {
                setAside(r)
                r.nums.lastOrNull()?.let { if (hasExactly(w, changeWords)) given(it.minor) else pay(it.minor) }
                if (seenTotal || items.isNotEmpty()) paying = true
                pending.clear(); return@forEachIndexed
            }
            else -> {}
        }
        val amount = r.nums.lastOrNull() ?: return@forEachIndexed
        used += r.row.confidence
        val after = sums.size
        // a tax or charge line that comes to the sum above with everything added since is the
        // total under a smudged label ("AmoCt Inl off Al axes  749.00" read as a tax)
        if ((kind == Kind.TAX || kind == Kind.CHARGE) && !paying && !closed && sums.isNotEmpty()) {
            val j = sums.size - 1
            val since = adjustments.filter { it.after > j }.sumOf { it.amount }
            // ("Liquor total 0.00 / CGST 3.50 / SGST 3.50": the second half of the tax, not a total)
            if (since > 0L && sums[j].amount > 0 && amount.minor > sums[j].amount && kotlin.math.abs(sums[j].amount + since - amount.minor) <= 100) {
                total(amount.minor, true); seenTotal = true; closed = true; lostGrandAt = -1; pending.clear()
                return@forEachIndexed
            }
        }
        when (kind) {
            Kind.ITEM -> {
                // after a total: prices alone are the total's or the change's; after a grand total or
                // payment, nothing more was bought. A named line under a plain total starts a new
                // section ("Total 0% supplies 7.61" / "Cr-choclt 14.40" / … / "Total payable")
                // "Total Amount 331.00 / CGST 8.28 / SGST 8.28 / Rs. 348.00": a price alone under the
                // taxes that follow a total is the bill's grand total, when it's that total with
                // them added (to the rupee the bill rounds to). Or with the tax printed above it
                // ("GST Amt 4.45 / Total Amt 89.07 / Net Amt 93.52", its label half hidden)
                if (seenTotal && !paying && letters(r.text) <= 3 && sums.isNotEmpty()) {
                    val j = sums.size - 1
                    val below = adjustments.filter { it.after > j }.ifEmpty { adjustments.filter { it.kind == Kind.TAX } }
                    if (below.isNotEmpty() && sums[j].amount > 0 && amount.minor > sums[j].amount && kotlin.math.abs(sums[j].amount + below.sumOf { it.amount } - amount.minor) <= 100) {
                        total(amount.minor, true); closed = true; pending.clear()
                        return@forEachIndexed
                    }
                }
                if (seenTotal && priceOnly(r) || closed || paying) {
                    if (priceOnly(r)) lastBare = amount.minor
                    if (!amount.negative && !notAPrice(amount)) others += Entry(What.LOOSE, i, amount.minor)
                    return@forEachIndexed
                }
                // "93.90 / Card disc -4.69 / @89.21": what the item above came to, its discount taken off
                if ('@' in r.text && letters(r.text) == 0 && offAt == items.size && items.isNotEmpty() && items.last().amount + offItem == amount.minor * items.last().quantity) return@forEachIndexed
                // a free add-on ("1 Roasted Almond 0", "Extra cheese 0.00"): nothing to pay, nothing to name
                // (or an amount with a stray 0 after it, "Seaweed Chicken  42,000 0")
                if (amount.minor == 0L) { setAside(r, r.nums.dropLast(1)); return@forEachIndexed }
                // words after the price: a name with a number in it ("0571-1854 BLUS WANITA"), not an item
                var it0 = itemOf(r.text, r.nums)
                if (it0 != null && notAPrice(amount) && it0.amount == amount.minor) {
                    // a whole number where prices have paise: kept when the row bears it out
                    // ("2  180.00  360": two at 180), read as a lost point when it's long enough
                    // ("Pork  $270" is 2.70) and outlined, else it isn't a price at all
                    val borne = r.nums.dropLast(1).any { it.decimals && (it.minor == amount.minor || it.minor * it0.quantity == amount.minor) }
                    it0 = when {
                        borne -> it0
                        markedLost(r, amount) -> it0.copy(amount = amount.whole, alt = null, confidence = 0.5f)
                        // (among the items: above them, it's an address or a code)
                        firstItem >= 0 && lostPoint(r, amount) -> it0.copy(amount = amount.whole, alt = null, confidence = 0.5f)
                        else -> it0
                    }
                }
                // a whole number on a bill priced in paise (unless it's a lost decimal point the item put right)
                if (it0 == null || (notAPrice(amount) && it0.amount == amount.minor && r.nums.dropLast(1).none { it.decimals && (it.minor == amount.minor || it.minor * it0.quantity == amount.minor) })) {
                    // a stock code and a count ("EZ10HD05 - 24") has no word in it to name anything by
                    val named = Regex("""(?<![\w])[A-Za-z]{3,}(?![\w])""").containsMatchIn(r.text)
                    if (!priceOnly(r) && letters(r.text) >= 3 && named) asName(i, r.text) else if (it0 == null && priceOnly(r)) pending.clear()
                    return@forEachIndexed
                }
                // a returned item; its amount can be printed plain, beside a quantity below zero ("2.13 … -1  2.13")
                val back = r.nums.dropLast(1).let { b -> b.lastOrNull()?.takeIf { q -> q.negative && !q.decimals && q.whole in 1..99 && b.any { it.decimals && it.minor * q.whole == amount.minor } } } != null
                if (amount.negative || back) { adjustments += Adjustment(Kind.DISCOUNT, -amount.minor, after, i); return@forEachIndexed }
                // after the subtotal and what's added to it, a line with a label too smudged to read
                // ("AmoCt Inl off Al axes  749.00") that comes to exactly that is the total
                if (seenSubtotal && sums.isNotEmpty()) {
                    val j = sums.size - 1
                    val since = adjustments.filter { it.after > j }.sumOf { it.amount }
                    if (since != 0L && amount.minor > sums[j].amount && kotlin.math.abs(sums[j].amount + since - amount.minor) <= 100) {
                        total(amount.minor, true); seenTotal = true; closed = true; lostGrandAt = -1; pending.clear()
                        return@forEachIndexed
                    }
                }
                // between the subtotal and the total, an unlabelled line is a charge ("Packing 20")
                if (seenSubtotal) { adjustments += Adjustment(Kind.CHARGE, it0.amount, after, i); return@forEachIndexed }
                val nameless = it0.name.count { c -> c.isLetter() } < 2 && pending.isEmpty()
                val prev = items.lastOrNull()
                // the rate of the item above, under the second line of its name ("2  SPICY THAI TOM  50.00" /
                // "SEAFOOD (S)" / "@RM25.00")
                if (prev != null && pending.isNotEmpty() && pendingStart == lastItemRow + 1 && pendingRow == i - 1 && '@' in r.text && priceOnly(r) &&
                    r.nums.size == 1 && prev.quantity > 1 && amount.minor * prev.quantity == prev.amount) {
                    items[items.size - 1] = prev.copy(name = cleanName(joinName(prev.name, pending.reduce(::joinName))).ifBlank { prev.name })
                    pending.clear(); lastItemRow = i; return@forEachIndexed
                }
                if (prev != null && lastItemRow == i - 1) {
                    val prevNameless = prev.name == "Item" || prev.name.count { c -> c.isLetter() } < 2
                    // its quantity and rate on the row under it ("2  160.00", or "2160.00")
                    if (nameless && !prevNameless && priceOnly(r)) qtyUnder(r, prev.amount)?.let { q ->
                        items[items.size - 1] = prev.copy(quantity = q)
                        lastItemRow = i; return@forEachIndexed
                    }
                    // the same line again: a code under it repeating its price ("2100252000358  45,000.00")
                    if (nameless && !prevNameless && !lastNamedBelow && it0.amount == prev.amount) return@forEachIndexed
                    // the name with its unit price, then the quantity and amount ("Alacarte sushi 2.80" / "2.80  2  5.60")
                    if (nameless && !prevNameless && !lastNamedBelow && it0.quantity > 1 && it0.amount == prev.amount * it0.quantity) {
                        items[items.size - 1] = prev.copy(amount = it0.amount, quantity = it0.quantity, alt = it0.alt)
                        lastItemRow = i; return@forEachIndexed
                    }
                    // the quantity and rate on one row, the name and amount on the next ("1X @11000" / "DONAT GULA 11,000")
                    if (prevNameless && !nameless && (it0.amount == prev.amount || it0.amount == prev.amount * prev.quantity)) {
                        items[items.size - 1] = it0.copy(quantity = maxOf(it0.quantity, prev.quantity), confidence = r.row.confidence, after = prev.after, row = i)
                        lastItemRow = i; lastItemBare = false
                        pending.clear(); return@forEachIndexed
                    }
                }
                val name = when {
                    it0.name.count { c -> c.isLetter() } < 2 && pending.isNotEmpty() -> cleanName(pending.reduce(::joinName))
                    // "5  BLACK COFFE WITHOUT" / "SUGAR  1  19.00": the name started on the numbered row above
                    pendingFresh && pending.isNotEmpty() -> cleanName(joinName(pending.reduce(::joinName), it0.name))
                    // "100 PIPERS" / "(30 ML)  5  1275.00", "THAI GRILLE" / "D FISH  1  375.00": the row
                    // just above starts the name this one finishes (as do two lines that run on into it)
                    pending.isNotEmpty() && pendingRow == i - 1 && (carriesOn(pending.last(), r.text) || pending.size >= 2) -> cleanName(joinName(pending.reduce(::joinName), it0.name))
                    else -> it0.name
                }
                items += it0.copy(name = name.ifEmpty { "Item" }, confidence = minOf(it0.confidence, r.row.confidence), after = sums.size, row = i)
                optionsFrom = nameLeft(r)?.takeIf { l -> countLed(r) || nameColumn != null && kotlin.math.abs(l - nameColumn) <= 0.02f * pageWidth }
                lastNamedBelow = false
                namedUnder = 0
                lastMarked = markedQtyOnRow.containsMatchIn(r.text)
                lastItemBare = nameless && priceOnly(r)
                lastItemRow = i
                // (its name on the row above it is an item's already, not the shop's)
                if (firstItem < 0) firstItem = if (name != it0.name && pendingStart in 1 until i) pendingStart else i
            }
            Kind.SUBTOTAL -> {
                subtotal(signed(amount), if (lostPoint(r, amount) || markedLost(r, amount)) amount.whole else null); seenSubtotal = true
                // how it was paid printed above the subtotal ("CC Offline 235.00 / Subtotal 223.80 /
                // CGST …"): the bill goes on below it
                if (paying && !seenTotal) paying = false
            }
            // once payment starts, nothing more is added to the bill ("You saved 40" under the total)
            Kind.TAX -> if (!paying) {
                adjustments += Adjustment(Kind.TAX, valueOf(r, amount), after, i)
                if (gstHalf.containsMatchIn(w)) gstHalves += amount.minor
            }
            Kind.CHARGE -> if (!paying) adjustments += Adjustment(Kind.CHARGE, valueOf(r, amount), after, i)
            Kind.DISCOUNT -> if (!paying) {
                val off = Adjustment(Kind.DISCOUNT, -kotlin.math.abs(valueOf(r, amount)), after, i)
                if ('%' !in r.text) setAside(r, instead = off)
                offItem = off.amount + if (offAt == items.size) offItem else 0L; offAt = items.size
                adjustments += off
            }
            Kind.TIP -> adjustments += Adjustment(Kind.TIP, valueOf(r, amount), after, i)   // often written after the printed total
            Kind.ROUND -> if (!paying) {
                // "Net 883.50 / Rounded 884.00": what the bill rounds to, not by how much
                if (amount.minor >= 1000 && sums.isNotEmpty() && kotlin.math.abs(amount.minor - sums.last().amount) <= 100) { total(amount.minor, true); seenTotal = true; pending.clear(); return@forEachIndexed }
                val v = if (amount.negative || w.contains("less")) -amount.minor else amount.minor
                adjustments += Adjustment(Kind.ROUND, v, after, i)
            }
            // a section of returns has a negative total ("Total 6% supplies -18.80")
            Kind.TOTAL -> {
                total(signed(amount), hasAny(w, strongTotalWords), if (lostPoint(r, amount) || markedLost(r, amount)) amount.whole else null, whole = !amount.decimals)
                seenTotal = true; lostGrandAt = -1
                if (hasAny(w, strongTotalWords)) closed = true
            }
            else -> {}
        }
        pending.clear()
    }

    // "Grand Total :" with its figure not read (printed large, or smudged): the sum above it with
    // the tax and charges printed between, to the rupee the way such bills round
    if (lostGrandAt > 0 && lostGrandAt <= sums.size) {
        val j = lostGrandAt - 1
        val since = adjustments.filter { it.after > j && it.after <= lostGrandAt }.sumOf { it.amount }
        val cur = currencyOf(all)
        if (since > 0L && (cur == null || cur == "INR")) {
            val v = ((sums[j].amount + since + 50) / 100) * 100
            totals += v to true; sums += PrintedSum(v, 2, row = lostGrandRow)
        }
    }
    // CGST and SGST are the two equal halves of GST: one read without its amount is the other's
    if (gstHalves.size == 1 && gstBlank.size == 1) adjustments += Adjustment(Kind.TAX, gstHalves[0], gstBlank[0].first, gstBlank[0].second)
    // a tax row that's the sum of the others ("Total GST" under CGST and SGST) is counted once
    val dropped = mutableSetOf<Int>()
    adjustments.withIndex().filter { it.value.kind == Kind.TAX }.groupBy { it.value.after }.values.forEach { g ->
        if (g.size >= 3) {
            val biggest = g.maxBy { it.value.amount }
            if (g.sumOf { it.value.amount } - biggest.value.amount == biggest.value.amount) dropped += biggest.index
        }
    }
    // the total's own row read as an item ("Total" lost or misread): it equals all the items above
    // it. So can something bought (tea 40, samosa 80, a cake at 120), and what the bill comes to
    // under it tells them apart: 240 counts the cake, 126 with the tax doesn't. When neither
    // agrees (a line missed, too), it's one more item as long as the bill comes to that much
    if (items.size >= 3) {
        val last = items.last()
        val most = sums.maxOfOrNull { it.amount }
        fun comesTo(bought: Long) = sums.withIndex().any { (j, s) ->
            val added = adjustments.filter { it.after <= j }
            last.after <= j && listOf(added, added.filter { it.kind != Kind.TAX }).any { a -> kotlin.math.abs(bought + a.sumOf { it.amount } - s.amount) <= 100 }
        } || (paid + paid.flatMap { p -> change.filter { it in 1 until p }.map { p - it } }).any { kotlin.math.abs(bought + adjustments.sumOf { a -> a.amount } - it) <= 100 }
        val counted = comesTo(2 * last.amount) || (!comesTo(last.amount) && most != null && 2 * last.amount <= most)
        if (last.amount == items.dropLast(1).sumOf { it.amount } && subtotals.isEmpty() && !counted) {
            items.removeAt(items.size - 1)
            // it sits above every sum printed after the items
            val label = if (totals.isEmpty()) 1 else 0
            if (label == 1) totals.add(0, last.amount to false) else subtotals.add(0, last.amount)
            sums.add(0, PrintedSum(last.amount, label, row = last.row))
            adjustments.replaceAll { it.copy(after = it.after + 1) }
        }
    }

    // a word with a letter lost, spelt in full in other names on the bill
    sameSpelling(items.map { it.name }).forEachIndexed { k, n -> if (n != items[k].name) items[k] = items[k].copy(name = n) }

    // A slip (fuel, a toll, parking, a ticket): one charge, and rows of "Label : value" that
    // aren't things bought ("Nozzle No : 3", "Rate : 81.08", "Vehicle No : NotEntered"). Its
    // amount is the one labelled so; or, at a pump, the one that's the rate times the litres;
    // or the only amount in rupees. It's one line, named for what was bought.
    val slip = header < 0 && isSlip(read.map { it.row.text })
    // (and a pump's slip read too poorly to tell: its sale is its rate times its litres, three
    // numbers on their own rows, when nothing else on it was labelled a total)
    val slipAmount = if (slip) slipTotal(read.map { it.text }, totals, sums, paid) else if (header < 0 && totals.isEmpty() && subtotals.isEmpty()) pumpSale(read.map { it.text }) else null
    slipAmount?.let { t ->
        val name = slipItem(read.map { it.row.text })
        items.clear(); subtotals.clear(); adjustments.clear(); sums.clear(); totals.clear()
        if (name != null) items += ReadItem(name, t)
        total(t, true)
    }

    val kept = adjustments.filterIndexed { k, _ -> k !in dropped }
    fun hint(row: Int) = read.getOrNull(row)?.let { r -> words(r.text).split(' ').any { it in sumHints } } ?: false
    fun thing(name: String) = words(name).split(' ').any(::isThing)
    val entries = if (slipAmount != null) emptyList() else (items.map { Entry(What.ITEM, it.row, it.amount, item = it, hint = hint(it.row), thing = thing(it.name)) } + kept.map { Entry(What.ADDED, it.row, it.amount, adj = it, hint = hint(it.row)) } +
        sums.map { Entry(What.SUM, it.row, it.amount, it.label, sum = it) } + aside.map { Entry(What.ASIDE, it.item.row, it.item.amount, item = it.item) } + others).sortedBy { it.row }

    return RawReceipt(
        // (a slip's first rows can hold numbers, "EXPRESSWAY NH-8": its heading is its first few rows)
        merchant = merchantOf(read.map { it.row }, if (header >= 0) header else if (slipAmount != null) -1 else firstItem),
        date = dateOf(all, today),
        currency = currencyOf(all),
        items = items,
        subtotals = subtotals,
        tips = tips,
        totals = totals,
        taxIncluded = hasAny(words(all), listOf("inclusive of all taxes", "incl of all taxes", "inclusive of taxes", "prices include", "incl taxes", "including taxes", "mrp incl")),
        ocrConfidence = if (used.isEmpty()) 1f else used.average().toFloat(),
        adjustments = kept,
        paid = paid,
        change = change,
        sums = sums,
        aside = if (slipAmount == null) aside else emptyList(),
        entries = entries,
        orderSlip = items.isEmpty() && totals.isEmpty() && Regex("""(?i)\bK\.?O\.?T\b|kitchen order""").containsMatchIn(all),
    )
}

// exact decimals for weights, rates and litres
private val HALF = BigDecimal("0.5")
private val ONE_HALF = BigDecimal("1.5")
private val TEN = BigDecimal.TEN
private val TWENTY = BigDecimal(20)
private val THOUSAND = BigDecimal(1000)
private val PER_MILLE_2 = BigDecimal("0.002")
