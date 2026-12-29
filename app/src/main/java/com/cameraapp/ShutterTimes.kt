package com.cameraapp

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The exposure times on the slider. */
object ShutterTimes {
    private const val SECOND = 1_000_000_000L

    val all: List<Long> =
        listOf(1000, 500, 250, 125, 60, 30, 15, 8, 4, 2).map { SECOND / it } +
            listOf(1, 2, 3, 4, 5, 6, 8, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 300, 600).map { it * SECOND }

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
