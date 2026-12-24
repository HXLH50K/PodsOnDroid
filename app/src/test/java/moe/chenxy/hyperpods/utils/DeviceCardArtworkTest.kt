package moe.chenxy.hyperpods.utils

import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import moe.chenxy.hyperpods.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.Inflater

class DeviceCardArtworkTest {
    @Test fun airPods4And5UsePaddedStemProductArtworkInControlCenter() {
        for (number in listOf("A3053", "A3056", "A3531", "A3439")) {
            val model = requireNotNull(AirPodsModels.getModelByModelNumber(number))
            assertEquals(R.drawable.device_card_airpods_stem, DeviceCardArtwork.resourceId(model))
        }
    }

    @Test fun airPodsProAndEarlierModelsUsePaddedProProductArtworkInControlCenter() {
        for (number in listOf("A1523", "A2032", "A2565", "A2084", "A2931", "A3047", "A3063")) {
            val model = requireNotNull(AirPodsModels.getModelByModelNumber(number))
            assertEquals(R.drawable.device_card_airpods_pro, DeviceCardArtwork.resourceId(model))
        }
    }

    @Test fun everyRegisteredModelUsesDedicatedSquarePaddedCardArtwork() {
        val dedicated = setOf(R.drawable.device_card_airpods_stem, R.drawable.device_card_airpods_pro)
        AirPodsModels.models.forEach { model ->
            assertTrue("Expected dedicated card artwork for ${model.name}",
                DeviceCardArtwork.resourceId(model) in dedicated)
        }
    }

    @Test fun dedicatedControlCenterAssetsAreSquareWithNativeStylePadding() {
        for (name in listOf("device_card_airpods_stem.png", "device_card_airpods_pro.png")) {
            val file = File("src/main/res/drawable-nodpi/$name")
            assertTrue("Missing $name", file.isFile)
            val png = decodeRgbaPng(file.readBytes())
            assertEquals("$name should be square", png.width, png.height)
            var minX = png.width
            var minY = png.height
            var maxX = -1
            var maxY = -1
            for (y in 0 until png.height) {
                for (x in 0 until png.width) {
                    val alpha = png.rgba[(y * png.width + x) * 4 + 3].toInt() and 0xFF
                    if (alpha > 0) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            val contentWidthRatio = (maxX - minX + 1).toFloat() / png.width
            val topPadRatio = minY.toFloat() / png.height
            val bottomPadRatio = (png.height - 1 - maxY).toFloat() / png.height
            assertTrue("$name width ratio out of target range: $contentWidthRatio",
                contentWidthRatio in 0.65f..0.75f)
            assertTrue("$name top padding too small: $topPadRatio", topPadRatio >= 0.20f)
            assertTrue("$name bottom padding too small: $bottomPadRatio", bottomPadRatio >= 0.20f)
        }
    }

    @Test fun dedicatedArtworkLoadsDirectlyWhileUnknownModelsFallbackToInsetDrawable() {
        val resources = mock(Resources::class.java)
        val stemDrawable = mock(Drawable::class.java)
        val customDrawable = mock(Drawable::class.java)
        `when`(resources.getDrawable(R.drawable.device_card_airpods_stem, null)).thenReturn(stemDrawable)
        `when`(resources.getDrawable(99999, null)).thenReturn(customDrawable)

        val airPods5 = requireNotNull(AirPodsModels.getModelByModelNumber("A3439"))
        assertSame(stemDrawable, DeviceCardArtwork.load(resources, airPods5))

        val future = AirPodsBase(
            modelNumber = listOf("A9999"),
            name = "Future",
            budCaseRes = 0,
            budsRes = 99999,
            leftBudsRes = 0,
            rightBudsRes = 0,
            caseRes = 0,
            capabilities = emptySet(),
        )
        assertTrue(DeviceCardArtwork.load(resources, future) is InsetDrawable)
    }

    private data class RgbaPng(val width: Int, val height: Int, val rgba: ByteArray)

    private fun decodeRgbaPng(bytes: ByteArray): RgbaPng {
        val buf = ByteBuffer.wrap(bytes)
        buf.position(8) // skip 8-byte PNG signature
        var width = 0
        var height = 0
        val idat = ByteArrayOutputStream()
        while (buf.remaining() >= 12) {
            val len = buf.int
            val type = ByteArray(4).also(buf::get).toString(Charsets.US_ASCII)
            val dataStart = buf.position()
            when (type) {
                "IHDR" -> {
                    width = buf.int
                    height = buf.int
                    assertEquals("Expected 8-bit RGBA PNG", 8, buf.get().toInt() and 0xFF)
                    assertEquals("Expected RGBA color type 6", 6, buf.get().toInt() and 0xFF)
                }
                "IDAT" -> idat.write(bytes, dataStart, len)
            }
            buf.position(dataStart + len + 4) // skip data + CRC
            if (type == "IEND") break
        }
        val stride = width * 4
        val raw = ByteArray((stride + 1) * height)
        val inflater = Inflater()
        try {
            inflater.setInput(idat.toByteArray())
            assertEquals(raw.size, inflater.inflate(raw))
        } finally {
            inflater.end()
        }
        val rgba = ByteArray(stride * height)
        for (y in 0 until height) {
            val rowStart = y * (stride + 1)
            val filter = raw[rowStart].toInt() and 0xFF
            val outRow = y * stride
            val prevRow = (y - 1) * stride
            for (i in 0 until stride) {
                val x = raw[rowStart + 1 + i].toInt() and 0xFF
                val a = if (i >= 4) rgba[outRow + i - 4].toInt() and 0xFF else 0
                val b = if (y > 0) rgba[prevRow + i].toInt() and 0xFF else 0
                val c = if (y > 0 && i >= 4) rgba[prevRow + i - 4].toInt() and 0xFF else 0
                val value = when (filter) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + ((a + b) ushr 1)
                    4 -> x + paeth(a, b, c)
                    else -> error("Unsupported PNG filter: $filter")
                }
                rgba[outRow + i] = (value and 0xFF).toByte()
            }
        }
        return RgbaPng(width, height, rgba)
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }
}
