package app.chompass.ui.components

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import app.chompass.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChompassMarkGeometryTest {
    private val resources = RuntimeEnvironment.getApplication().resources

    @Test
    fun mascotPreservesTheWideLuliDrawing() {
        val mascot = BitmapFactory.decodeResource(resources, R.drawable.luli_mascot)
        assertTrue(mascot.width > 0)
        assertEquals(300 * mascot.height, 260 * mascot.width)
    }

    @Test
    fun launcherLayersFitTheAdaptiveSafeCircle() {
        for (id in listOf(R.drawable.luli_splash, R.drawable.ic_launcher_monochrome)) {
            val layer = BitmapFactory.decodeResource(resources, id)
            assertEquals(layer.width, layer.height)
            val center = layer.width / 2
            val radius = layer.width * 33 / 108
            assertTrue(Color.alpha(layer.getPixel(center, center)) > 0)
            val pixels = IntArray(layer.width * layer.height)
            layer.getPixels(pixels, 0, layer.width, 0, 0, layer.width, layer.height)
            for ((index, pixel) in pixels.withIndex()) {
                if (Color.alpha(pixel) == 0) continue
                val dx = index % layer.width - center
                val dy = index / layer.width - center
                assertTrue(dx * dx + dy * dy <= radius * radius)
            }
        }
    }
}
