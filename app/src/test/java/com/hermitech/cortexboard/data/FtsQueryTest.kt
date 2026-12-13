package com.hermitech.cortexboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FtsQueryTest {
    @Test fun stripsOperatorsAndPrefixesEveryWord() {
        assertEquals("visa* run*", FtsQuery.allPrefixes("visa-run"))
        // Uppercase OR would be an FTS operator; it is searched as a plain word instead.
        assertEquals("tokyo* or* 2027*", FtsQuery.allPrefixes("\"Tokyo\" OR: 2027*"))
        assertNull(FtsQuery.allPrefixes("-- \"\" **"))
    }

    @Test fun keepsUnicodeLetters() {
        assertEquals("郑州* café*", FtsQuery.allPrefixes("郑州 Café"))
    }

    @Test fun keywordsDropStopWordsAndDuplicates() {
        val k = FtsQuery.keywords("What did I write about the Tokyo trip? tokyo TRIP plans")
        assertEquals(listOf("write", "tokyo", "trip", "plans"), k)
        assertEquals("write* OR tokyo* OR trip* OR plans*", FtsQuery.anyOf(k))
        assertNull(FtsQuery.anyOf(FtsQuery.keywords("show me my notes")))
    }

    @Test fun capsTermCount() {
        assertEquals(FtsQuery.MAX_TERMS, FtsQuery.allPrefixes((1..20).joinToString(" ") { "w$it" })!!.split(' ').size)
    }
}
