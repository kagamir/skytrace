package io.github.kagamir.skytrace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RearLensesTest {
    private val main = RearLens("0", 3000f, 4000)

    @Test fun preferIndependentCameraAndSkipMainEquivalentChild() {
        val child = RearLens("2", 4500f, 2000, main.id)
        val independent = child.copy(parentId = null)
        val sameView = RearLens("3", 1530f, 2000, main.id)
        val choices = lensChoices(listOf(main, child, sameView, independent))
        assertEquals(listOf(main, independent), choices.map { it.lens })
        assertEquals(4500f, choices.last().sensorFocalPx(1280, 720)!!, 0.01f)
    }

    @Test fun sortByFieldOfViewAndProjectInParentPixels() {
        val wide = RearLens("4", 3600f, 8000, main.id)
        val tele = RearLens("5", 2250f, 1200, main.id)
        val choices = lensChoices(listOf(main, tele, wide), 0.5f..8f)
        assertEquals(listOf(wide, main, tele), choices.map { it.lens })
        assertEquals(listOf("0.6×", "1×", "2.5×"), choices.map { it.label })
        assertEquals(1800f, choices.first().sensorFocalPx(1280, 720)!!, 0.01f)
        assertEquals(7500f, choices.last().sensorFocalPx(1280, 720)!!, 0.01f)
        assertTrue(choices.all { it.zoom == 1f })
    }

    @Test fun physicalLensAccountsForDifferentSensorCrops() {
        val wide = RearLens("2", 1200f, 4000, main.id, 2250)
        val choice = lensChoices(listOf(main.copy(activeHeight = 3000), wide)).first()
        assertEquals(1600f, choice.sensorFocalPx(640, 480)!!, 0.01f)
        assertEquals(1200f, choice.sensorFocalPx(1280, 720)!!, 0.01f)
    }

    @Test fun logicalOnlyZoomPresetsRespectRangeAndKeepSeparateKeys() {
        val choices = lensChoices(listOf(main), 0.5f..8f)
        assertEquals(listOf(0.5f, 1f, 3f), choices.map { it.zoom })
        assertEquals(listOf("0.5×\n变焦", "1×", "3×\n变焦"), choices.map { it.label })
        assertEquals(3, choices.map { it.key }.distinct().size)
        assertTrue(choices.all { it.lens == main && it.sensorFocalPx(1280, 720) == 3000f * it.zoom })
        assertEquals(listOf(1f, 2f), lensChoices(listOf(main), 1f..2f).map { it.zoom })
        val failed = RearLens("3", 6000f, 4000, main.id)
        val fallback = lensChoices(listOf(main, failed), 0.5f..8f, setOf(failed.id, choices.last().key))
        assertEquals(listOf(0.5f, 1f), fallback.map { it.zoom })
    }

    @Test fun singleCameraAndMissingMetadataDoNotInventLensesOrRatios() {
        assertTrue(lensChoices(emptyList()).isEmpty())
        assertEquals(main, lensChoices(listOf(main)).single().lens)
        val unknown = RearLens("7", null, null)
        val only = lensChoices(listOf(unknown)).single()
        assertEquals("1×", only.label)
        assertNull(only.sensorFocalPx(1280, 720))
        val extra = lensChoices(listOf(main, unknown)).last()
        assertEquals("后摄2", extra.label)
        assertNull(extra.sensorFocalPx(1280, 720))
    }
}
