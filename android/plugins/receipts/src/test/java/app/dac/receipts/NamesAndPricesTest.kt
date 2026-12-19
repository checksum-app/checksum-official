package app.dac.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Each thing bought keeps its own name, its own price and how many there were, whatever words are
 * in its name and whichever line the price is on. All of these were read wrong before, on real
 * bills or on made-up ones printed the same way.
 */
class NamesAndPricesTest {
    private fun read(text: String) = reconcile(parseReceipt(rowsOfText(text.trimIndent()), LocalDate.of(2026, 12, 14)), "test", "INR").draft
    private fun read(vararg rows: String) = read(rows.joinToString("\n"))
    /** "2 x Tea 40.00", line by line. */
    private fun app.dac.plugin.ExpenseDraft.bought() = lines.joinToString("\n") { "${it.quantity} x ${it.label} ${it.amount / 100}.${(it.amount % 100).toString().padStart(2, '0')}" }
    private fun check(bill: String, bought: String, total: String, tax: Long = 0, off: Long = 0): app.dac.plugin.ExpenseDraft {
        val d = read(bill)
        assertEquals(bought.trimIndent(), d.bought())
        assertEquals(total.replace(".", "").toLong(), d.total ?: d.computed)
        assertEquals(total.replace(".", "").toLong(), d.computed)
        assertEquals("tax", tax, d.tax); assertEquals("off", off, d.discount); assertEquals("unread", 0L, d.unread)
        return d
    }

    /** One name with a label's word in it ("table", "pan") was passed over, and every price after it went to the next name. */
    @Test fun namesOverTheirPrices() {
        val d = check("""
            D MART
            TOOR DAL 1KG
            1 x 142.00  142.00
            WOODEN TABLE
            1 x 999.00  999.00
            DUST PAN
            2 x 45.00  90.00
            GIFT CARD
            1 x 500.00  500.00
            COLGATE TOTAL
            1 x 110.00  110.00
            MILK 500ML
            2 x 28.00  56.00
            Items: 6
            Total 1897.00""", """
            1 x Toor Dal 1kg 142.00
            1 x Wooden Table 999.00
            2 x Dust Pan 90.00
            1 x Gift Card 500.00
            1 x Colgate Total 110.00
            2 x Milk 500ml 56.00""", "1897.00")
        assertEquals("DMart", d.title)
        // one that can't be named leaves the others alone
        check("MINI MART\nTOOR DAL\n1 x 142.00  142.00\nDISCOUNT COUPON\n1 x 50.00  50.00\nMILK\n2 x 28.00  56.00\nTotal 248.00",
            "1 x Toor Dal 142.00\n1 x Item 50.00\n2 x Milk 56.00", "248.00")
    }

    /** The shop's name isn't the first item's. */
    @Test fun theShopOverANameOverItsPrice() {
        assertEquals("Green Leaf", read("GREEN LEAF\n12, Lake Road, Pune\nPotato\n1 x 35.00  35.00\nOnion\n1 x 40.00  40.00\nTotal 75.00").title)
    }

    /** A stock code between the name and its price, and a size at the end of the name that looks like one. */
    @Test fun stockCodesAndSizes() {
        check("""
            TOOL HOUSE
            ALUMINIUM FOIL 30CM*7.62M  *S
            BJ41-52 - 24
            9069295  1 X 5.50  5.50
            GARBAGE BAG 89CM 10S  *S
            WA58 - 16
            9557002  5 X 9.50  47.50
            DOOR GUARD  *S
            TJ12 - 10/100
            9002148  3 X 4.50  13.50
            Total 66.50""".trimIndent().replace("*S", ""), """
            1 x Aluminium Foil 30cm 7.62 M 5.50
            5 x Garbage Bag 89cm 10S 47.50
            3 x Door Guard 13.50""", "66.50")
    }

    /** The other way about: names under their prices stay with the price above. */
    @Test fun namesUnderTheirPrices() {
        check("""
            ASIA MART
            ITEM  QTY  PRICE  AMOUNT
            9556641320027  2  0.90  1.80
            DELICIA CHOCOLATE
            9556231110045  1  3.55  3.55
            WOODEN SPOON
            1604  1  10.07  10.07
            4 1/2" PLASTERING TROWEL
            Total 15.42""", """
            2 x Delicia Chocolate 1.80
            1 x Wooden Spoon 3.55
            1 x 1/2" Plastering Trowel 10.07""", "15.42")
    }

    /** "Disc", "less", "voucher", "fare", "round", "packing" in the name of something bought. */
    @Test fun labelsInNames() {
        check("TOOL HOUSE\nCutting Disc 120.00\nPacking Tape 45.00\nRound Bread 30.00\nSpray Paint 250.00\nBone Less Chicken 320.00\nTotal 765.00",
            "1 x Cutting Disc 120.00\n1 x Packing Tape 45.00\n1 x Round Bread 30.00\n1 x Spray Paint 250.00\n1 x Bone Less Chicken 320.00", "765.00")
        // a voucher sold, not used: the bill comes to that much more
        check("GIFT SHOP\nPhoto Frame 350.00\nGift Voucher 500.00\nGreeting Card 60.00\nTotal 910.00",
            "1 x Photo Frame 350.00\n1 x Gift Voucher 500.00\n1 x Greeting Card 60.00", "910.00")
        check("GIFT SHOP\nPhoto Frame 350.00\nGreeting Card 60.00\nGift Voucher 100.00\nTotal 310.00",
            "1 x Photo Frame 350.00\n1 x Greeting Card 60.00", "310.00", off = 10000)
        check("CITY TAXI\nBase Fare 50.00\nDistance Fare 120.00\nWaiting Charge 20.00\nTotal 190.00",
            "1 x Base Fare 50.00\n1 x Distance Fare 120.00\n1 x Waiting Charge 20.00", "190.00")
        // on a bill in whole rupees a "table 4500" could be a table's number, until the total says not
        check("HOME STORE\nWooden Table 4500\nPillow 300\nTea Time Cake 120\nTotal 4920",
            "1 x Wooden Table 4500.00\n1 x Pillow 300.00\n1 x Tea Time Cake 120.00", "4920.00")
        check("HOME STORE\nTable 7\nPillow 300\nLamp 120\nTotal 420", "1 x Pillow 300.00\n1 x Lamp 120.00", "420.00")
    }

    /** A line left out for its word is what's missing, sooner than a tax misread by a digit (53.75 for 83.75). */
    @Test fun whatIsMissingIsTheLineLeftOut() {
        check("TEST CAFE\nToor Dal 300.00\nPlum Cake 1820.00\nGift Card 30.00\nSub Total 2150.00\nCGST 2.5% 53.75\nSGST 2.5% 53.75\nRound Off 0.50\nNet Payable 2258.00",
            "1 x Toor Dal 300.00\n1 x Plum Cake 1820.00\n1 x Gift Card 30.00", "2258.00", tax = 10800)
    }

    /** Words put right only when they're wrong. */
    @Test fun wordsLeftAsPrinted() {
        val names = listOf("Spray Paint", "Broad Beans", "Snake Gourd", "Chicken Cesar Salad", "Potato Wafer", "Lip Gloss", "Hindi Book", "Ice Cream", "Veg Fried Rice", "Jeera Rice", "Bath Soap")
        val d = read("COCO OUTLET\n" + names.mapIndexed { i, n -> "$n ${50 + i}.00" }.joinToString("\n") + "\nTotal ${names.indices.sumOf { 50 + it }}.00")
        assertEquals(names, d.lines.map { it.label })
        assertEquals("Coco Outlet", d.title)
        // and still put right when they are
        assertEquals(listOf("Paneer Tikka", "Filter Coffee"), read("CAFE\nPANNER TIKKA 240.00\nFILTER COFFE 40.00\nTotal 280.00").lines.map { it.label })
    }

    @Test fun howMany() {
        check("MEDPLUS\nItem Qty MRP Amount\nDolo 650  15  2.00  30.00\nTelma 40  30  7.50  225.00\nTotal 255.00",
            "15 x Dolo 650 30.00\n30 x Telma 40 225.00", "255.00")
        check("STATIONERS\nNotebook A5 x 2 10.00\nPen Drive 16 GB 400.00\nBrush 2 inch 80.00\nTotal 490.00",
            "2 x Notebook A5 10.00\n1 x Pen Drive 16 GB 400.00\n1 x Brush 2 Inch 80.00", "490.00")
        // the rate under the amount, with the name's second line between
        check("THAI HOUSE\n2  STIR RED CURRY  37.80\n@RM18.90\n2  SPICY TOM YAM  50.00\nSEAFOOD (S)\n@RM25.00\n1  FRIED KAILAN  18.90\nTotal 106.70",
            "2 x Stir Red Curry 37.80\n2 x Spicy Tom Yam Seafood (S) 50.00\n1 x Fried Kailan 18.90", "106.70")
    }

    /** A line taken back prints its amount plain, beside a quantity of -1; and a free thing's 0 after the price says nothing. */
    @Test fun takenBack() {
        check("BREAD CO\nO.C. White  2.13  0  1  0  -1  2.13\nWholemeal  2.78  0  5  0  5  13.90\nJumbo  2.97  0  3  0  3  8.91\nTotal 20.68",
            "5 x Wholemeal 13.90\n3 x Jumbo 8.91", "20.68", off = 213)
        check("KOREAN BBQ\n1  Seaweed Chicken  42,000 0\nITEMS:  1  42,000\nTotal 42,000", "1 x Seaweed Chicken 42000.00", "42000.00")
    }

    /** The tax is in the prices, and a size was read as one: both put right together, and said. */
    @Test fun taxInThePricesAndALineTooMany() {
        val d = read("IRON WORKS\nITEM  QTY  PRICE  AMOUNT\n0139  6  18.02  108.12\nROD Y 10\n100135  4  8.48  33.92\nROD R 5.50\n101756  15  17.49  262.35\nCEMENT\nTotal GST 22.89\nTotal 404.39")
        assertEquals(40439L, d.computed)
        assertEquals(0L, d.tax)
        assertTrue("${d.notes}", d.notes.any { "include tax" in it })
    }

    /** 200 on a bill of 250 is a line of 50 not read, not a 0 read as a 5. */
    @Test fun theTotalIsNotTalkedDown() {
        val d = read("TEST CAFE\nMasala Tea 80.00\nSamosa 120.00\nTotal 250.00")
        assertEquals(25000L, d.total); assertEquals(25000L, d.computed); assertEquals(5000L, d.unread)
    }

    /** A line sold by weight is one thing bought, not 180 apples at 1.25. */
    @Test fun aWeightIsntACount() {
        read("Fruit Cart", "Apple 1.250 180.00 225.00", "Banana 0.500 60.00 30.00", "Prawns 1100.00 0.450 495.00", "Total 750.00").let { d ->
            assertEquals(listOf("Apple" to 1, "Banana" to 1, "Prawns" to 1), d.lines.map { it.label to it.quantity }); assertEquals(75000L, d.computed)
        }
        // whole rupees, and a till that counts to three places
        read("Fruit Cart", "Apple 1.250 180 225", "Maggi 2.000 56 112", "Total 337").let { d -> assertEquals(listOf("Apple" to 1, "Maggi" to 2), d.lines.map { it.label to it.quantity }) }
        // counts all the same: sweets at 0.72, tablets, a price to three places
        read("Daily Bakers", "Cream Roll 0.72 20 14.40", "Dolo Tab 15 2.00 30.00", "Order Pad 2 X 2.900 5.80", "Total 50.20").let { d -> assertEquals(listOf(20, 15, 2), d.lines.map { it.quantity }) }
    }

    /** "3 Vicks  1  85.00" third on a numbered list is one, not three. */
    @Test fun linesNumberedInTurnArentQuantities() {
        read("City Medicals", "1 Dolo 650 Tab 15 30.00", "2 Cough Syrup 1 45.50", "3 Balm 25ml 1 85.00", "Total 160.50").let { d ->
            assertEquals(listOf("Dolo 650 Tab" to 15, "Cough Syrup" to 1, "Balm 25ml" to 1), d.lines.map { it.label to it.quantity })
        }
        // one of this, two of that and three of the other, as their rates say; or just not in turn
        read("Corner Cafe", "1 Tea 20.00 20.00", "2 Coffee 30.00 60.00", "3 Roti 10.00 30.00", "Total 110.00").let { d -> assertEquals(listOf(1, 2, 3), d.lines.map { it.quantity }) }
        read("Corner Cafe", "1 Tea 20.00", "2 Coffee 60.00", "1 Roti 10.00", "Total 90.00").let { d -> assertEquals(listOf(1, 2, 1), d.lines.map { it.quantity }) }
    }

    @Test fun aShopsNameCanEndInANumber() {
        read("Dhaba 77", "Aloo Paratha 2 120", "Curd 1 40", "Total 160").let { d -> assertEquals("Dhaba 77", d.title); assertEquals(listOf("Aloo Paratha", "Curd"), d.lines.map { it.label }); assertEquals(emptyList<String>(), d.notes) }
        assertEquals("Chai Point", read("Chai Point", "Cutting Chai 2 30.00 60.00", "Bun Maska 1 45.00 45.00", "Total 105.00").title)
        // ("Room 204" further down is still something paid for)
        assertEquals(listOf("Room 204", "Breakfast"), read("Hotel Residency", "Room 204 2 2500.00 5000.00", "Breakfast 2 250.00 500.00", "Total 5500.00").lines.map { it.label })
    }

    /** A pump's slip with its rate and volume in words. */
    @Test fun aShortPetrolSlipIsOneLine() {
        read("Highway Fuels", "Petrol", "Rate 104.50", "Volume 9.57", "Amount 1000.00").let { d -> assertEquals(listOf("Petrol" to 100000L), d.lines.map { it.label to it.amount }); assertEquals(0L, d.unread) }
    }
}
