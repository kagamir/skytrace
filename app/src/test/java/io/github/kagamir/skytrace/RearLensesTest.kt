package io.github.kagamir.skytrace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RearLensesTest {
    private val main = RearLens("0", 3000f, 4000)
    private val wide = RearLens("4", 3600f, 8000, main.id)
    private val tele = RearLens("5", 2250f, 1200, main.id)

    @Test fun preferIndependentCameraAndSkipMainEquivalentChild() {
        val child = RearLens("2", 4500f, 2000, main.id)
        val independent = child.copy(parentId = null)
        val sameView = RearLens("3", 1530f, 2000, main.id)
        val choices = lensChoices(listOf(main, child, sameView, independent))
        assertEquals(listOf(main, independent), choices.map { it.lens })
        assertEquals(4500f, choices.last().sensorFocalPx(1280, 720)!!, 0.01f)
    }

    @Test fun sortByFieldOfViewAndProjectInParentPixels() {
        val choices = lensChoices(listOf(main, tele, wide))
        assertEquals(listOf(wide, main, tele), choices.map { it.lens })
        assertEquals(listOf("0.6×", "1×", "2.5×"), choices.map { it.label })
        assertEquals(1800f, choices.first().sensorFocalPx(1280, 720)!!, 0.01f)
        assertEquals(7500f, choices.last().sensorFocalPx(1280, 720)!!, 0.01f)
        assertTrue(choices.all { it.zoom == 1f })
    }

    @Test fun firstTapUsesMainPreviewForBothAdvertisedStops() {
        // A 0.58× estimate can be just below the hardware minimum of 0.6×.
        val cameras = listOf(main, wide.copy(focalPx = 3480f), tele.copy(focalPx = 2232f))
        val choices = lensChoices(cameras, 0.6f..8f)
        assertEquals(listOf("0.6×\n变焦", "1×", "2.5×\n变焦"), choices.map { it.label })
        assertEquals(listOf(0.6f, 1f, 2.5f), choices.map { it.zoom })
        assertTrue(choices.all { it.lens == main && it.parent == null })
        assertEquals(1800f, choices.first().sensorFocalPx(1280, 720)!!, 0.01f)
        assertEquals(7500f, choices.last().sensorFocalPx(1280, 720)!!, 0.01f)
    }

    @Test fun duplicateCameraIdRetainsLogicalMembershipAndDirectFallback() {
        val independent = tele.copy(parentId = null)
        val cameras = listOf(main, independent, tele)
        val first = lensChoices(cameras, 0.6f..8f)
        assertEquals(2, first.size)
        assertEquals(2.5f, first.last().zoom)
        assertEquals(independent.id, first.last().fallbackKey)
        val retry = lensChoices(cameras, 0.6f..8f, setOf(first.last().key)).last()
        assertEquals(independent, retry.lens)
        assertNull(retry.fallbackKey)
    }

    @Test fun onlyMatchingStopsUseLogicalZoom() {
        val independent = tele.copy(parentId = null)
        val cameras = listOf(main, wide, independent)
        val choices = lensChoices(cameras, 1f..8f)
        assertEquals(listOf(wide, main, independent), choices.map { it.lens })
        assertNull(choices.first().fallbackKey)
        val retry = lensChoices(cameras, 1f..8f, setOf(independent.id))
        assertEquals(choices.last().fallbackKey, retry.last().key)
        assertEquals(2.5f, retry.last().zoom)
        assertEquals(choices.first(), retry.first())
    }

    @Test fun aRejectedPhysicalOutputFallsBackWithoutRemovingOtherLenses() {
        val cameras = listOf(main, wide, tele)
        val first = lensChoices(cameras, 1f..8f, preferLogicalZoom = false)
        assertEquals(tele, first.last().lens)
        val retry = lensChoices(cameras, 1f..8f, setOf(tele.id), preferLogicalZoom = false)
        assertEquals(first.last().fallbackKey, retry.last().key)
        assertEquals(listOf("0.6×", "1×", "2.5×\n变焦"), retry.map { it.label })
        assertNull(retry.last().fallbackKey)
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
        val fallback = lensChoices(listOf(main), 0.5f..8f, setOf(choices.last().key))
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
