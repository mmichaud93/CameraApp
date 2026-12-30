package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShutterTimesTest {
    private val second = 1_000_000_000L

    @Test fun `reads minutes and seconds`() {
        assertEquals(150 * second, ShutterTimes.parse("2", "30"))
        assertEquals(90 * second, ShutterTimes.parse("", "90"))
        assertEquals(60 * second, ShutterTimes.parse("1", ""))
        assertEquals(second / 2, ShutterTimes.parse("0", "0,5"))
        assertEquals(second / 2, ShutterTimes.parse("0", ".5"))
    }

    @Test fun `ignores what is not a time and keeps to the limits`() {
        for ((m, s) in listOf("" to "", "0" to "0", "" to ".")) assertNull(ShutterTimes.parse(m, s))
        assertEquals(3600 * second, ShutterTimes.parse("999", "0"))
        assertEquals(second / 1000, ShutterTimes.parse("0", "0.0001"))
    }

    @Test fun `shows what was typed`() {
        for ((m, s) in listOf("2" to "30", "0" to "0.5", "0" to "0.001", "10" to "0", "0" to "10", "60" to "0")) {
            val ns = ShutterTimes.parse(m, s)!!
            assertEquals(m, ShutterTimes.minutesPart(ns))
            assertEquals(s, ShutterTimes.secondsPart(ns))
        }
    }
}
