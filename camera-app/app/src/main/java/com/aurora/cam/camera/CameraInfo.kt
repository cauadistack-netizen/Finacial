package com.aurora.cam.camera

import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import android.util.SizeF
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min

/** Tudo o que a câmera expõe via Camera2, num formato fácil de usar. */
class CameraInfo(val id: String, val chars: CameraCharacteristics) {
    val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraMetadata.LENS_FACING_BACK
    val isFront get() = facing == CameraMetadata.LENS_FACING_FRONT
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: -1
    private val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet() ?: emptySet()
    val manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
    val manualPost = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps
    val raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps
    val burst = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in caps
    val logicalMulti = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
    val physicalIds: Set<String> = if (Build.VERSION.SDK_INT >= 28) chars.physicalCameraIds else emptySet()

    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
    val activeArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)
    val maxAeRegions: Int = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    val maxAfRegions: Int = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    val pixelArray: Size? = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val physicalSize: SizeF? = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)

    val isoRange: Range<Int> = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200)
    val expRange: Range<Long> = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(100_000L, 100_000_000L)
    val maxFrameDuration: Long = chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: 1_000_000_000L
    val minFocusDist: Float = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    val evRange: Range<Int> = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
    val evStep: Float = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 1f
    val flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val awbModes = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet() ?: emptySet()
    val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet() ?: emptySet()
    val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toSet() ?: emptySet()
    val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.toSet() ?: emptySet()
    val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toSet() ?: emptySet()
    val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toSet() ?: emptySet()
    val fpsRanges: Array<Range<Int>> = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
    val focalLengths: FloatArray = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: floatArrayOf(0f)
    val apertures: FloatArray = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES) ?: floatArrayOf(0f)
    val maxDigitalZoom: Float = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
    val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= 30)
        chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, maxDigitalZoom)
    else Range(1f, maxDigitalZoom)
    val supportsZoomRatio = Build.VERSION.SDK_INT >= 30 && chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null

    val hasAeLock = chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true

    /** Campo de visão horizontal aproximado (graus) — ajuda a identificar ultra-wide/tele. */
    val fovDeg: Float get() {
        val ps = physicalSize ?: return 0f
        val f = focalLengths.firstOrNull() ?: return 0f
        if (f <= 0f) return 0f
        return Math.toDegrees(2.0 * atan(max(ps.width, ps.height) / (2.0 * f))).toFloat()
    }

    val hwLevelName get() = when (hwLevel) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "?"
    }

    private fun sizes(format: Int): List<Size> {
        val normal = map.getOutputSizes(format)?.toList() ?: emptyList()
        val high = if (Build.VERSION.SDK_INT >= 23) map.getHighResolutionOutputSizes(format)?.toList() ?: emptyList() else emptyList()
        return (normal + high).distinct().sortedByDescending { it.width.toLong() * it.height }
    }

    private val sensorAspect = activeArray.width().toFloat() / activeArray.height()

    private fun closeAspect(s: Size, a: Float) = kotlin.math.abs(s.width.toFloat() / s.height - a) < 0.02f

    fun aspectFor(ratio169: Boolean) = if (ratio169) 16f / 9f else 4f / 3f

    /** Maior JPEG (pode ser 50 MP se o fabricante liberar). */
    fun jpegSize(ratio169: Boolean, allowHighRes: Boolean): Size {
        val a = aspectFor(ratio169)
        val list = if (allowHighRes) sizes(ImageFormat.JPEG) else map.getOutputSizes(ImageFormat.JPEG).sortedByDescending { it.width.toLong() * it.height }
        return list.firstOrNull { closeAspect(it, a) } ?: list.first()
    }

    /** Tamanho YUV para o burst: o maior até ~13 MP (o binning 4-em-1 do sensor de 50 MP). */
    fun yuvBurstSize(ratio169: Boolean, maxPixels: Long = 13_000_000L): Size {
        val a = aspectFor(ratio169)
        val list = map.getOutputSizes(ImageFormat.YUV_420_888).sortedByDescending { it.width.toLong() * it.height }
        return list.firstOrNull { closeAspect(it, a) && it.width.toLong() * it.height <= maxPixels }
            ?: list.firstOrNull { it.width.toLong() * it.height <= maxPixels } ?: list.last()
    }

    fun yuvFallbackSizes(ratio169: Boolean): List<Size> {
        val a = aspectFor(ratio169)
        return map.getOutputSizes(ImageFormat.YUV_420_888)
            .filter { closeAspect(it, a) && it.width.toLong() * it.height <= 13_000_000L }
            .sortedByDescending { it.width.toLong() * it.height }
    }

    /**
     * Tamanhos para o fluxo contínuo da Live Photo, do melhor para o mais seguro:
     * ~1080p (1440x1080 em 4:3) e um ~960 px de reserva.
     */
    fun liveSizes(ratio169: Boolean): List<Size> {
        val a = aspectFor(ratio169)
        val list = map.getOutputSizes(ImageFormat.YUV_420_888).filter { closeAspect(it, a) }
        val hi = list.filter { it.width.toLong() * it.height <= 1_650_000L && it.width >= 1200 }
            .maxByOrNull { it.width.toLong() * it.height }
        val lo = list.filter { it.width in 640..1100 }.minByOrNull { kotlin.math.abs(it.width - 960) }
        return listOfNotNull(hi, lo).distinct()
    }

    val rawSize: Size? get() = if (!raw) null else map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }

    fun previewSize(ratio169: Boolean, maxW: Int = 1920, maxH: Int = 1440): Size {
        val a = aspectFor(ratio169)
        val list = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)
            .filter { it.width <= maxW && it.height <= maxH }
            .sortedByDescending { it.width.toLong() * it.height }
        return list.firstOrNull { closeAspect(it, a) } ?: list.firstOrNull() ?: Size(1280, 720)
    }

    fun videoSizes(): List<Size> {
        val list = map.getOutputSizes(MediaRecorder::class.java)?.toList() ?: emptyList()
        return listOf(Size(3840, 2160), Size(2560, 1440), Size(1920, 1080), Size(1280, 720)).filter { it in list }
    }

    fun supportsFps(size: Size, fps: Int): Boolean {
        val minDur = try { map.getOutputMinFrameDuration(MediaRecorder::class.java, size) } catch (_: Exception) { 0L }
        val okDur = minDur == 0L || minDur <= 1_000_000_000L / fps + 1_000_000L
        val okRange = fpsRanges.any { it.upper >= fps && it.lower <= fps }
        return okDur && okRange
    }

    fun bestFpsRange(fps: Int, video: Boolean): Range<Int>? {
        val fixed = fpsRanges.filter { it.upper == fps }
        if (fixed.isEmpty()) return null
        return if (video) fixed.maxByOrNull { it.lower } else fixed.minByOrNull { it.lower }
    }

    fun describe(): String = buildString {
        appendLine("ID $id · ${if (isFront) "frontal" else "traseira"} · nível $hwLevelName")
        appendLine("Sensor: ${activeArray.width()}x${activeArray.height()}" + (physicalSize?.let { " · %.2fx%.2f mm".format(it.width, it.height) } ?: ""))
        appendLine("Focal: ${focalLengths.joinToString { "%.2f".format(it) }} mm · f/${apertures.joinToString { "%.1f".format(it) }} · FOV ~%.0f°".format(fovDeg))
        appendLine("RAW: ${if (raw) "sim" else "não"} · Manual: ${if (manualSensor) "sim" else "não"} · Burst: ${if (burst) "sim" else "não"}")
        appendLine("ISO ${isoRange.lower}–${isoRange.upper} · Obturador ${fmtExposure(expRange.lower)}–${fmtExposure(expRange.upper)}")
        appendLine("Zoom ${"%.1f".format(zoomRange.lower)}x–${"%.1f".format(zoomRange.upper)}x · OIS: ${if (CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in oisModes) "sim" else "não"}")
        if (physicalIds.isNotEmpty()) appendLine("Câmeras físicas: ${physicalIds.joinToString()}")
        val maxJ = jpegSize(false, true)
        append("JPEG máx: ${maxJ.width}x${maxJ.height} (${"%.1f".format(maxJ.width * maxJ.height / 1e6)} MP)")
    }

    companion object {
        /**
         * Lista todas as câmeras, incluindo IDs "escondidos" que alguns fabricantes
         * (como a Xiaomi) não colocam em cameraIdList mas aceitam abrir.
         */
        fun enumerate(cm: CameraManager): List<CameraInfo> {
            val ids = LinkedHashSet<String>()
            ids += cm.cameraIdList
            for (i in 0..15) ids += i.toString()
            val out = ArrayList<CameraInfo>()
            for (id in ids) {
                try {
                    val c = cm.getCameraCharacteristics(id)
                    if (c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) == null) continue
                    out += CameraInfo(id, c)
                } catch (_: Exception) { }
            }
            return out
        }

        fun fmtExposure(ns: Long): String = if (ns >= 500_000_000L) "%.1fs".format(ns / 1e9)
        else if (ns >= 1_000_000_000L / 3) "%.2fs".format(ns / 1e9)
        else "1/${(1e9 / ns).toInt()}"

        fun clampLong(v: Long, r: Range<Long>) = min(max(v, r.lower), r.upper)
        fun clampInt(v: Int, r: Range<Int>) = min(max(v, r.lower), r.upper)
    }
}
