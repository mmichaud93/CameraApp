package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetsTest {
    private val second = Settings.SECOND
    private val stars = Settings(
        Mode.LONG, 2.5f, Focus.FAR, true, 10, TiltWidth.WIDE, 0.25f, 90 * second, 400, Blend.TRAILS, Output.BUILD_UP,
        8 * second,
    )

    private var stored: String? = null
    private fun list() = PresetList(stored) { stored = it }

    @Test fun `a saved preset survives a restart`() {
        list().save("Stars - Basic", stars)
        assertEquals(listOf(Preset("Stars - Basic", stars)), list().mine)
        list().save("Auto", Settings(Mode.LAPSE, everyNs = second / 2, lapseNs = 600 * second))
        assertEquals(listOf("Stars - Basic", "Auto"), list().mine.map { it.name })
        assertNull(list().mine[1].settings.iso)
        assertEquals(600 * second, list().mine[1].settings.lapseNs)
    }

    @Test fun `built-in presets survive storage too`() {
        for (preset in PresetList.builtIn) {
            list().save(preset.name, preset.settings)
            assertEquals(preset.settings, list().find(preset.name)!!.settings)
        }
    }

    @Test fun `save replaces, rename keeps the place, delete removes`() {
        val list = list()
        list.save("A", stars)
        list.save("B", Settings())
        list.save("a", stars.copy(iso = 100))
        assertEquals(2, list.mine.size)
        assertEquals(100, list.find("A")!!.settings.iso)
        list.rename(list.mine[0], "C")
        list.delete(list.find("B")!!)
        assertEquals(listOf("C"), list().mine.map { it.name })
    }

    @Test fun `only what the mode uses counts`() {
        val clouds = PresetList.builtIn.first { it.name == "Clouds" }.settings
        val now = clouds.copy(zoom = 3f, timeNs = 77 * second, blend = Blend.ADD, iso = 200)
        assertTrue(clouds.matches(now))
        assertFalse(clouds.matches(now.copy(everyNs = second)))
        assertTrue(stars.matches(stars.copy(everyNs = 9 * second)))
        assertFalse(stars.matches(stars.copy(zoom = 1f)))
    }

    @Test fun `damaged or older text does no harm`() {
        for (text in listOf("", "nonsense", "{}", "[1]")) assertTrue(PresetList(text) {}.mine.isEmpty())
        val old = PresetList("""[{"name":"Old","settings":{"mode":"LONG","blend":"GONE"}}]""") {}
        assertEquals(Settings(Mode.LONG), old.mine.single().settings)
    }

    @Test fun `built-in presets can run`() {
        val limits = SensorLimits(26_000, 8_300_000_000, 48, 1142, 33_333_333)
        assertEquals(PresetList.builtIn.size, PresetList.builtIn.map { it.name }.toSet().size)
        for ((name, s) in PresetList.builtIn) {
            assertEquals(name, s, s.trimmed())
            println("$name: ${s.summary()}")
            if (s.mode == Mode.LONG && s.output != Output.PHOTO) {
                val clip = Clip(s.timeNs, s.eachNs, s.output == Output.BUILD_UP)
                assertTrue(name, clip.videoFrames >= 150)
                assertTrue(name, s.eachNs in ShutterTimes.perVideoFrame)
                assertEquals(name, s.eachNs, clip.exposure(s.iso, null, limits, s.blend).frameNs)
            }
            if (s.lapseNs != null) assertTrue(name, s.lapseNs!! / s.everyNs >= 150)
        }
    }
}
