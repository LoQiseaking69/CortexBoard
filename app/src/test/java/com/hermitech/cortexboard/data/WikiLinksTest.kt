package com.hermitech.cortexboard.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WikiLinksTest {
    @Test fun extractsLinksWithAliasesAndHeadings() {
        assertEquals(listOf("Plan", "Trip notes"), WikiLinks.links("See [[Plan]], [[Trip notes|trip]] and [[Plan#Goals]]."))
    }

    @Test fun extractsTagsButNotUrlsOrHeadings() {
        assertEquals(listOf("work", "proj/alpha"), WikiLinks.inlineTags("#Work and #proj/alpha but not a/#b or # heading or #1"))
    }

    @Test fun normalizesTags() {
        assertEquals("deep-work", WikiLinks.normalizeTag(" #Deep Work "))
    }
}
