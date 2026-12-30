package com.cameraapp

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Reads and shows exposure times. */
object ShutterTimes {
    private const val SECOND = 1_000_000_000L

    const val SHORTEST = SECOND / 1000
    const val LONGEST = 3600 * SECOND

    /** Reads the minute and second boxes; null if they hold no time. An empty box counts as zero. */
    fun parse(minutes: String, seconds: String, longest: Long = LONGEST): Long? {
        val min = if (minutes.isBlank()) 0.0 else minutes.toDoubleOrNull() ?: return null
        val sec = if (seconds.isBlank()) 0.0 else seconds.replace(',', '.').toDoubleOrNull() ?: return null
        val total = min * 60 + sec
        if (total <= 0) return null
        return (total * SECOND).roundToLong().coerceIn(SHORTEST, longest)
    }

    fun minutesPart(ns: Long) = (ns / (60 * SECOND)).toString()

    fun secondsPart(ns: Long): String =
        BigDecimal.valueOf(ns % (60 * SECOND), 9).setScale(3, RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString()

    /** How much time one video frame may hold. */
    val perVideoFrame: List<Long> =
        listOf(8, 4, 2).map { SECOND / it } + listOf(1, 2, 3, 4, 5, 8, 10, 15, 30).map { it * SECOND }

    fun label(ns: Long): String {
        val seconds = ns / 1e9
        return when {
            seconds < 0.6 -> "1/${(1 / seconds).roundToInt()} s"
            seconds < 10 && ns % SECOND != 0L -> "${(seconds * 10).roundToLong() / 10.0} s"
            seconds < 60 -> "${seconds.roundToInt()} s"
            else -> {
                val whole = seconds.roundToInt()
                if (whole % 60 == 0) "${whole / 60} min" else "${whole / 60}m ${whole % 60}s"
            }
        }
    }
}
