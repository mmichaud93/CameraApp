package com.cameraapp

import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Everything a preset holds. The lens is left out: a preset works on whichever is in use. */
data class Settings(
    val mode: Mode = Mode.PHOTO,
    /** Null leaves the zoom where it is. */
    val zoom: Float? = null,
    val focus: Focus = Focus.AUTO,
    val stabilise: Boolean = false,
    val timerSeconds: Int = 0,
    val tilt: TiltWidth = TiltWidth.OFF,
    val tiltCentre: Float = 0.5f,
    val timeNs: Long = 4 * SECOND,
    /** Null means auto. */
    val iso: Int? = null,
    val blend: Blend = Blend.SMOOTH,
    val output: Output = Output.PHOTO,
    val eachNs: Long = SECOND,
    val everyNs: Long = 2 * SECOND,
    /** Null runs until stopped. */
    val lapseNs: Long? = null,
    /** For manual focus, in parts of a metre. */
    val distance: Float = 0f,
) {
    /** Resets what this mode does not use, so that loading a preset leaves other modes alone. */
    fun trimmed(): Settings {
        val plain = Settings()
        var kept = this
        if (mode != Mode.LONG) {
            kept = kept.copy(timeNs = plain.timeNs, iso = null, blend = plain.blend, output = plain.output)
        }
        if (mode != Mode.LONG || output == Output.PHOTO) kept = kept.copy(eachNs = plain.eachNs)
        if (mode != Mode.LAPSE) kept = kept.copy(everyNs = plain.everyNs, lapseNs = null)
        if (tilt == TiltWidth.OFF) kept = kept.copy(tiltCentre = plain.tiltCentre)
        if (focus != Focus.MANUAL) kept = kept.copy(distance = plain.distance)
        return kept
    }

    /** True if [now], the settings in use, are what this preset would set. */
    fun matches(now: Settings) = trimmed() == now.trimmed().copy(zoom = if (zoom == null) null else now.zoom)

    fun summary(): String = buildList {
        when (mode) {
            Mode.PHOTO -> add("Photo")
            Mode.LONG -> {
                add("Long exposure")
                add(ShutterTimes.label(timeNs))
                add(blend.label)
                add(if (iso == null) "ISO auto" else "ISO $iso")
                if (output == Output.BLUR_VIDEO) add("blur video, ${ShutterTimes.label(eachNs)} each frame")
                if (output == Output.BUILD_UP) add("build-up video, ${ShutterTimes.label(eachNs)} each frame")
            }
            Mode.LAPSE -> {
                add("Time-lapse")
                add("every ${BigDecimal.valueOf(everyNs, 9).stripTrailingZeros().toPlainString()}s")
                add(if (lapseNs == null) "until you stop" else "for ${ShutterTimes.label(lapseNs)}")
            }
        }
        if (focus == Focus.FAR) add("focus far")
        if (focus == Focus.MANUAL) add("focus ${FocusScale.label(distance).lowercase()}")
        if (stabilise) add("steady")
        if (timerSeconds > 0) add("${timerSeconds}s timer")
        if (tilt != TiltWidth.OFF) add("tilt-shift")
        if (zoom != null) add(String.format(java.util.Locale.US, "%.1fx zoom", zoom))
    }.joinToString(", ")

    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.name).put("zoom", zoom?.toDouble()).put("focus", focus.name)
        .put("distance", distance.toDouble())
        .put("stabilise", stabilise).put("timer", timerSeconds)
        .put("tilt", tilt.name).put("tiltCentre", tiltCentre.toDouble())
        .put("time", timeNs).put("iso", iso).put("blend", blend.name)
        .put("output", output.name).put("each", eachNs)
        .put("every", everyNs).put("lapse", lapseNs)

    companion object {
        const val SECOND = 1_000_000_000L

        /** Fills anything missing or unknown with the usual value, so old presets keep loading. */
        fun fromJson(json: JSONObject): Settings {
            val plain = Settings()
            return Settings(
                mode = json.pick("mode", plain.mode),
                zoom = if (json.isNull("zoom")) null else json.getDouble("zoom").toFloat(),
                focus = json.pick("focus", plain.focus),
                distance = json.optDouble("distance", 0.0).toFloat(),
                stabilise = json.optBoolean("stabilise"),
                timerSeconds = json.optInt("timer"),
                tilt = json.pick("tilt", plain.tilt),
                tiltCentre = json.optDouble("tiltCentre", 0.5).toFloat(),
                timeNs = json.optLong("time", plain.timeNs),
                iso = if (json.isNull("iso")) null else json.getInt("iso"),
                blend = json.pick("blend", plain.blend),
                output = json.pick("output", plain.output),
                eachNs = json.optLong("each", plain.eachNs),
                everyNs = json.optLong("every", plain.everyNs),
                lapseNs = if (json.isNull("lapse")) null else json.getLong("lapse"),
            )
        }

        private inline fun <reified T : Enum<T>> JSONObject.pick(key: String, usual: T): T =
            enumValues<T>().firstOrNull { it.name == optString(key) } ?: usual
    }
}

data class Preset(val name: String, val settings: Settings)

/** The presets, newest first. [write] stores them as text. */
class PresetList(stored: String?, private val write: (String) -> Unit) {

    var all: List<Preset> = read(stored)
        private set

    /** Adds the ready-made presets, once; after that they are the user's to change or delete. */
    fun addReadyMade() = change(all + readyMade.filter { find(it.name) == null })

    fun find(name: String) = all.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Adds a preset, or replaces the one with that name. */
    fun save(name: String, settings: Settings) {
        val preset = Preset(name, settings.trimmed())
        val old = find(name)
        change(if (old == null) listOf(preset) + all else all.map { if (it == old) preset else it })
    }

    fun rename(preset: Preset, name: String) = change(all.map { if (it == preset) it.copy(name = name) else it })

    fun delete(preset: Preset) = change(all - preset)

    private fun change(next: List<Preset>) {
        all = next
        val json = JSONArray()
        for (preset in next) json.put(JSONObject().put("name", preset.name).put("settings", preset.settings.toJson()))
        write(json.toString())
    }

    private fun read(stored: String?): List<Preset> {
        if (stored == null) return emptyList()
        return try {
            val json = JSONArray(stored)
            List(json.length()) { i ->
                val entry = json.getJSONObject(i)
                Preset(entry.getString("name"), Settings.fromJson(entry.getJSONObject("settings")))
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    companion object {
        private const val SECOND = Settings.SECOND
        private const val MINUTE = 60 * SECOND

        /** Starting points. The star ones want a tripod and a dark sky. */
        val readyMade = listOf(
            // Longer than about 20 s and stars turn into short lines.
            Preset("Stars - Photo", long(16 * SECOND, 800, Blend.ADD, focus = Focus.FAR)),
            Preset("Stars - Video", long(30 * MINUTE, 800, Blend.SMOOTH, Output.BLUR_VIDEO, 8 * SECOND, Focus.FAR)),
            Preset("Star trails - Photo", long(20 * MINUTE, 800, Blend.TRAILS, focus = Focus.FAR)),
            Preset("Star trails - Video", long(30 * MINUTE, 800, Blend.TRAILS, Output.BUILD_UP, 8 * SECOND, Focus.FAR)),
            Preset("Car lights", long(20 * SECOND, null, Blend.TRAILS)),
            Preset("Fireworks", long(4 * SECOND, 100, Blend.TRAILS, focus = Focus.FAR)),
            Preset("Smooth water", long(8 * SECOND, null, Blend.SMOOTH)),
            Preset("Fade out crowds", long(2 * MINUTE, null, Blend.SMOOTH)),
            Preset("Clouds", Settings(Mode.LAPSE, focus = Focus.FAR, everyNs = 3 * SECOND)),
            Preset("Sunset", Settings(Mode.LAPSE, focus = Focus.FAR, everyNs = 5 * SECOND, lapseNs = 60 * MINUTE)),
            Preset(
                "Tiny city",
                Settings(Mode.LAPSE, focus = Focus.FAR, tilt = TiltWidth.MEDIUM, everyNs = SECOND, lapseNs = 5 * MINUTE),
            ),
        )

        private fun long(
            timeNs: Long, iso: Int?, blend: Blend, output: Output = Output.PHOTO, eachNs: Long = SECOND,
            focus: Focus = Focus.AUTO,
        ) = Settings(
            Mode.LONG, focus = focus, timerSeconds = 2, timeNs = timeNs, iso = iso, blend = blend, output = output,
            eachNs = eachNs,
        )
    }
}
