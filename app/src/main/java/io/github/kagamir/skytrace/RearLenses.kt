package io.github.kagamir.skytrace

import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider

/** A physical output must be requested through its parent logical camera. */
internal data class RearLens(
    val id: String, val focalPx: Float?, val activeWidth: Int?, val parentId: String? = null,
    val activeHeight: Int? = null
) {
    // Compare fields of view, not focal lengths in mm across differently sized sensors.
    val normalized = if (focalPx != null && activeWidth != null && activeWidth > 0) {
        focalPx / activeWidth
    } else null

    fun bufferScale(width: Int, height: Int): Float? {
        if (activeWidth == null || activeHeight == null || activeWidth <= 0 || activeHeight <= 0) return null
        return maxOf(width.toFloat() / activeWidth, height.toFloat() / activeHeight)
    }
}

internal data class LensChoice(
    val lens: RearLens,
    val label: String,
    val ratio: Float,
    val parent: RearLens? = null,
    val zoom: Float = 1f
) {
    val key = if (zoom == 1f) lens.id else "${lens.id}/zoom/$zoom"

    // The parent and physical sensors may need different crops for the same buffer.
    fun sensorFocalPx(width: Int, height: Int): Float? {
        val focal = lens.focalPx ?: return null
        if (parent == null) return focal * zoom
        val childScale = lens.bufferScale(width, height)
        val parentScale = parent.bufferScale(width, height)
        if (childScale != null && parentScale != null && parentScale > 0) {
            return focal * childScale / parentScale
        }
        return parent.activeWidth?.let { lens.normalized?.times(it) }
    }
}

/** The first entry is CameraX's default back camera. Keep that as the 1× reference. */
internal fun lensChoices(
    cameras: List<RearLens>, systemZoom: ClosedFloatingPointRange<Float>? = null,
    unavailable: Set<String> = emptySet()
): List<LensChoice> {
    val main = cameras.firstOrNull() ?: return emptyList()
    val choices = mutableListOf<LensChoice>()
    fun label(ratio: Float) = ratio.toDouble().dec(1).removeSuffix(".0") + "×"
    // Some devices expose the same module separately and inside a logical camera.
    for (lens in cameras.sortedBy { it.parentId != null }.distinctBy { it.id }) {
        if (lens != main && lens.id in unavailable) continue
        val parent = cameras.firstOrNull { it.id == lens.parentId }
        val ratio = when {
            lens == main -> 1f
            lens.normalized != null && main.normalized != null -> lens.normalized / main.normalized
            else -> null
        }
        if (parent?.normalized != null && lens.normalized != null &&
            lens.normalized / parent.normalized in 0.95f..1.05f) continue
        val name = ratio?.let(::label)?.takeUnless { name -> choices.any { it.label == name } }
            ?: "后摄${choices.size + 1}"
        choices.add(LensChoice(lens, name, ratio ?: 1f, parent))
    }
    // Some logical multi-cameras expose only zoom controls. Never label these as lenses.
    if (systemZoom != null && choices.size == 1) {
        val wide = systemZoom.start
        val tele = minOf(3f, systemZoom.endInclusive)
        for (zoom in listOf(wide, tele)) {
            if (zoom !in systemZoom || zoom <= 0f || zoom in 0.95f..1.05f) continue
            val option = LensChoice(main, "${label(zoom)}\n变焦", zoom, zoom = zoom)
            if (option.key !in unavailable) choices.add(option)
        }
    }
    return choices.sortedBy { it.ratio }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun CameraInfo.rearLens(parentId: String? = null): RearLens {
    val info = Camera2CameraInfo.from(this)
    val active = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    val pixels = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val intrinsic = info.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        ?.firstOrNull()?.takeIf { it.isFinite() && it > 0f }
    val focal = intrinsic ?: run {
        val mm = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull() ?: return@run null
        val width = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?.width ?: return@run null
        val count = pixels?.width ?: active?.width() ?: return@run null
        (mm * count / width).takeIf { it.isFinite() && it > 0f }
    }
    return RearLens(info.cameraId, focal, active?.width() ?: pixels?.width, parentId, active?.height() ?: pixels?.height)
}

internal class RearLenses(provider: ProcessCameraProvider, unavailable: Set<String>) {
    private val cameras = CameraSelector.DEFAULT_BACK_CAMERA.filter(provider.availableCameraInfos)
    private val selectors = mutableMapOf<String, CameraSelector>()
    val defaultKey: String
    val choices: List<LensChoice>

    init {
        val lenses = mutableListOf<RearLens>()
        for (camera in cameras) {
            val lens = runCatching { camera.rearLens() }.getOrNull() ?: continue
            selectors[lens.id] = camera.cameraSelector
            lenses.add(lens)
            if (Build.VERSION.SDK_INT >= 28) {
                val children = runCatching { camera.physicalCameraInfos }.getOrDefault(emptySet())
                lenses.addAll(children.mapNotNull { runCatching { it.rearLens(lens.id) }.getOrNull() }
                    .sortedBy { it.id })
            }
        }
        if (lenses.isEmpty()) lenses.add(RearLens("default", null, null))
        defaultKey = lenses.first().id
        val main = cameras.firstOrNull()
        val zoom = main?.zoomState?.value
        val range = if (zoom != null && (zoom.minZoomRatio < 1f || main.isLogicalMultiCameraSupported)) {
            zoom.minZoomRatio..zoom.maxZoomRatio
        } else null
        choices = lensChoices(lenses, range, unavailable)
    }

    fun selector(lens: RearLens) = selectors[lens.parentId ?: lens.id] ?: CameraSelector.DEFAULT_BACK_CAMERA

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun preview(lens: RearLens, surface: Preview.SurfaceProvider): Preview {
        val builder = Preview.Builder()
        if (Build.VERSION.SDK_INT >= 28 && lens.parentId != null) {
            Camera2Interop.Extender(builder).setPhysicalCameraId(lens.id)
        }
        return builder.build().apply { setSurfaceProvider(surface) }
    }
}
