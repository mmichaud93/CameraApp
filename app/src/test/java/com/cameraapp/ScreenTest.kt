package com.cameraapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** Opens the camera screen in each mode, both ways up. Pictures land in build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreenTest {

    @Test @Config(qualifiers = "w411dp-h891dp-port-xhdpi") fun upright() = show("upright")

    @Test @Config(qualifiers = "w891dp-h411dp-land-xhdpi") fun sideways() = show("sideways")

    private fun show(name: String) {
        for (mode in Mode.entries) {
            Robolectric.buildActivity(MainActivity::class.java).use { screen ->
                screen.get().getPreferences(Context.MODE_PRIVATE).edit()
                    .putInt("mode", mode.ordinal).putInt("output", 2).putInt("tilt", 2).putBoolean("focusManual", true)
                    .putBoolean("lapseEnds", true).commit()
                screen.setup()
                ShadowLooper.idleMainLooper()
                val root = screen.get().findViewById<View>(R.id.root)
                val panel = screen.get().findViewById<View>(R.id.panel)
                root.saveTo("$name-$mode.png")
                val zoom = screen.get().findViewById<View>(R.id.lensRows)
                val picture = screen.get().findViewById<View>(R.id.stage)
                assertTrue("$name $mode zoom covers the picture", zoom.top >= picture.bottom || zoom.left >= picture.right)
                if (mode != Mode.PHOTO) {
                    assertTrue("$name $mode zoom covers the settings", zoom.top >= panel.bottom)
                    assertTrue("$mode panel starts at ${panel.top}", panel.top >= 0 && panel.bottom <= root.height)
                    val stage = screen.get().findViewById<View>(R.id.stage)
                    assertTrue("$name $mode settings cover the picture", panel.top >= stage.bottom || panel.left >= stage.right)
                }
                checkText(root, "$name $mode")
                val shutter = screen.get().findViewById<View>(R.id.shutter)
                val spot = IntArray(2).also(shutter::getLocationInWindow)
                assertTrue("$mode shutter is off the screen", spot[1] + shutter.height <= root.height)
            }
        }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-port-xhdpi") fun presets() {
        Robolectric.buildActivity(MainActivity::class.java).use { screen ->
            val list = PresetList(null) { text ->
                screen.get().getPreferences(Context.MODE_PRIVATE).edit().putString("presets", text).commit()
            }
            list.save("Stars - Basic", PresetList.readyMade[1].settings.copy(zoom = 1f, iso = 400))
            screen.setup()
            screen.get().findViewById<View>(R.id.presets).performClick()
            ShadowLooper.idleMainLooper()
            ShadowDialog.getLatestDialog().window!!.decorView.saveTo("presets.png")
            assertNotNull(PresetList(screen.get().getPreferences(Context.MODE_PRIVATE).getString("presets", null)) {}
                .find("stars - basic"))
        }
    }

    /** Every visible label must fit its box. */
    private fun checkText(view: View, where: String) {
        if (view.visibility != View.VISIBLE) return
        if (view is ViewGroup) for (i in 0 until view.childCount) checkText(view.getChildAt(i), where)
        val words = (view as? TextView)?.layout ?: return
        val room = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
        for (line in 0 until words.lineCount) {
            assertTrue("$where: '${view.text}' is too wide", words.getLineWidth(line) <= room + 1)
        }
        assertTrue("$where: '${view.text}' is too tall", words.height <= view.height)
        val lines = view.text.lines().size
        assertTrue("$where: '${view.text}' wraps", words.lineCount <= lines)
    }

    private fun View.saveTo(name: String) {
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(picture))
        File("build/screens").apply { mkdirs() }.resolve(name).outputStream()
            .use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
