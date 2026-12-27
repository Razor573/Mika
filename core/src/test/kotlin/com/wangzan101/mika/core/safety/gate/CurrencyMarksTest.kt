package com.wangzan101.mika.core.safety.gate

import org.junit.Assert.assertEquals
import org.junit.Test

/** 币种按 Unicode 货币符号类认,不逐个列:付款闸、金额复核、核查共用这一处。 */
class CurrencyMarksTest {
    private fun amounts(text: String) = CurrencyMarks.AMOUNT.findAll(text).map(CurrencyMarks::value).toList()

    @Test fun anyCurrencySymbolBeforeOrAfterTheNumberCounts() {
        for (symbol in listOf("¥", "￥", "$", "＄", "€", "£", "₩", "₹", "₽", "฿")) {
            assertEquals(symbol, listOf("39.90"), amounts("合计 $symbol 39.90"))
            assertEquals(symbol, listOf("25"), amounts("Total 25 $symbol"))
        }
        assertEquals(listOf("35"), amounts("共 35 元"))
    }

    @Test fun numbersWithoutCurrencyAreNotAmounts() {
        assertEquals(emptyList<String>(), amounts("已售25件 满25减3 TOP 100"))
    }

    @Test fun symbolBelongsToTheNumberThatFollowsIt() {
        assertEquals(listOf("25"), amounts("×3 ¥25"))
        assertEquals(listOf("25", "30"), amounts("¥25 ¥30"))
    }
}
