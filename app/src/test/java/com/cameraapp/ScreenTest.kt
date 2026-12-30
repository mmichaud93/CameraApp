package com.cameraapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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
                    .putInt("mode", mode.ordinal).putInt("output", 1).putInt("tilt", 2).commit()
                screen.setup()
                ShadowLooper.idleMainLooper()
                val root = screen.get().findViewById<View>(R.id.root)
                val panel = screen.get().findViewById<View>(R.id.panel)
                root.saveTo("$name-$mode.png")
                assertTrue("$mode panel starts at ${panel.top}", panel.top >= 0 && panel.bottom <= root.height)
                val shutter = screen.get().findViewById<View>(R.id.shutter)
                val spot = IntArray(2).also(shutter::getLocationInWindow)
                assertTrue("$mode shutter is off the screen", spot[1] + shutter.height <= root.height)
            }
        }
    }

    private fun View.saveTo(name: String) {
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(picture))
        File("build/screens").apply { mkdirs() }.resolve(name).outputStream()
            .use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
