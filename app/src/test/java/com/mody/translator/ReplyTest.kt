package com.mody.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyTest {
    @Test
    fun arabicToEnglish() {
        val reply = Reply.parse("HEARD: عايز أروح المطار\nOUT: I want to go to the airport")!!
        assertEquals("عايز أروح المطار", reply.heard)
        assertEquals("I want to go to the airport", reply.translation)
        assertFalse(reply.isArabic)
    }

    @Test
    fun englishToArabicWithBrandName() {
        val reply = Reply.parse("```\nHEARD: Where is the BYD showroom?\nOUT: فين معرض BYD؟\n```")!!
        assertEquals("فين معرض BYD؟", reply.translation)
        assertTrue(reply.isArabic)
    }

    @Test
    fun silenceGivesNothing() {
        assertNull(Reply.parse("HEARD:\nOUT:"))
        assertNull(Reply.parse(""))
    }
}
