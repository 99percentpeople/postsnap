package app.postsnap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.SystemClock
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@Composable
fun FullScreenPreview() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val oldBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.systemBarsBehavior = oldBehavior
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

// Fit the whole stream to the display. No camera zoom or scaling of the analysis buffer.
fun fitCamera(available: IntSize, buffer: IntSize): IntSize {
    if (buffer == IntSize.Zero) return available
    val scale = minOf(available.width.toDouble()/buffer.width, available.height.toDouble()/buffer.height)
    return IntSize((buffer.width*scale).roundToInt(), (buffer.height*scale).roundToInt())
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraControls(val camera: Camera, private val preview: PreviewView, val buffer: IntSize,
                     val capture: ImageCapture?) {
    private val camera2 = Camera2CameraInfo.from(camera.cameraInfo)
    private val sensor = camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    private val defaultFocal = camera2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        ?.firstOrNull()
    private val intrinsics = camera2.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
    private val preCorrectionArray = camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
    private val activeArray = camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

    fun optics(
        currentFocal: Float? = null,
        scalerCrop: android.graphics.Rect? = null,
        controlZoom: Float? = null
    ): CameraOptics? {
        val cropW = scalerCrop?.width()?.takeIf { it > 0 }
        val activeW = activeArray?.width()?.takeIf { it > 0 }
        val cropScale = if (cropW != null && activeW != null && cropW <= activeW) {
            activeW.toDouble() / cropW.toDouble()
        } else 1.0
        val zoomFactor = controlZoom?.toDouble()?.takeIf { it in 0.4..12.0 } ?: zoomRatio.toDouble()
        val effectiveZoom = if (cropScale > 1.02) cropScale else zoomFactor

        // Prefer factory-calibrated LENS_INTRINSIC_CALIBRATION scaled to active zoom / crop region when valid.
        val calibratedRatio = intrinsics?.takeIf { it.size >= 2 && it[0] > 0f && it[1] > 0f }?.let { cal ->
            val refW = (preCorrectionArray?.width() ?: activeW)?.takeIf { it > 0 } ?: return@let null
            val fx = (cal[0] + cal[1]) * 0.5
            ((fx / refW.toDouble()) * effectiveZoom).takeIf { it in 0.28..6.5 }
        }

        val dimensions = sensor
        val focal = currentFocal ?: defaultFocal
        return when {
            dimensions != null && focal != null -> CameraOptics(
                focalMm = focal.toDouble() * effectiveZoom,
                widthMm = dimensions.width.toDouble(),
                heightMm = dimensions.height.toDouble(),
                calibratedFocalRatio = calibratedRatio
            )
            calibratedRatio != null -> CameraOptics(1.0, 1.0, 1.0, calibratedFocalRatio = calibratedRatio)
            else -> null
        }
    }
    private val lockSupported = camera2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
    private var lockRequested = false
    private var converged = false
    private var lastChange = SystemClock.elapsedRealtime()
    private var lastCard = 0L
    private var baseline = 0
    private var lightChanged = 0
    var nearLimit by mutableStateOf(false)
        private set
    var zoomRatio by mutableFloatStateOf(1f)
        private set
    var minZoom by mutableFloatStateOf(1f)
        private set
    var maxZoom by mutableFloatStateOf(1f)
        private set
    val canZoom: Boolean get() = maxZoom > minZoom + 0.05f

    private val zoomObserver = Observer<ZoomState> { state ->
        minZoom = state.minZoomRatio.coerceAtLeast(0.5f)
        maxZoom = minOf(state.maxZoomRatio, 6f).coerceAtLeast(minZoom)
        zoomRatio = state.zoomRatio.coerceIn(minZoom, maxZoom)
    }

    init {
        // A fixed paper bias keeps AE active without chasing each detection's histogram.
        val exposure = camera.cameraInfo.exposureState
        val step = exposure.exposureCompensationStep.toFloat()
        if (exposure.isExposureCompensationSupported && step > 0f) {
            val compensation = exposure.exposureCompensationRange.clamp((.5f / step).roundToInt())
            camera.cameraControl.setExposureCompensationIndex(compensation)
        }
        camera.cameraInfo.zoomState.value?.let { state ->
            minZoom = state.minZoomRatio.coerceAtLeast(0.5f)
            maxZoom = minOf(state.maxZoomRatio, 6f).coerceAtLeast(minZoom)
            zoomRatio = state.zoomRatio.coerceIn(minZoom, maxZoom)
        }
        camera.cameraInfo.zoomState.observeForever(zoomObserver)
    }

    fun setZoom(target: Float): Float {
        if (!canZoom) return zoomRatio
        val clamped = target.coerceIn(minZoom, maxZoom)
        zoomRatio = clamped
        camera.cameraControl.setZoomRatio(clamped)
        return clamped
    }

    fun resetZoom() {
        setZoom(1f)
    }

    fun close() {
        camera.cameraInfo.zoomState.removeObserver(zoomObserver)
    }

    fun updateWhiteBalance(state: Int?) {
        converged = state == CaptureResult.CONTROL_AWB_STATE_CONVERGED
    }

    private fun holdColors(hold: Boolean) {
        if (!lockSupported || lockRequested == hold) return
        lockRequested = hold
        lastChange = SystemClock.elapsedRealtime()
        lightChanged = 0
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK,hold).build()
        Camera2CameraControl.from(camera.cameraControl).addCaptureRequestOptions(options)
    }

    fun resetColors() {
        holdColors(false)
        lastChange = SystemClock.elapsedRealtime()
        converged = false
        lastCard = 0L
    }

    // Never lock white balance while the camera is finding a neutral point.
    // Short tracking gaps and changes in card ordering must not toggle the lock.
    fun meter(frame: Frame) {
        if (!lockSupported) return
        val stable = frame.targets.any { it.hits >= 4 }
        if (stable) lastCard = frame.time
        if (lockRequested) {
            if (kotlin.math.abs(frame.paperLevel-baseline) > 50) lightChanged++ else lightChanged = 0
            if (frame.time-lastCard > 1800L || lightChanged >= 8) resetColors()
        } else if (stable && converged && frame.time-lastChange >= 1200L) {
            baseline = frame.paperLevel
            holdColors(true)
        }
    }

    fun updateDistance(distance: Float) {
        val minimum = camera2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: return
        if (minimum > 0) nearLimit = distance >= minimum * .95f
    }

    fun focus(at: Offset, complete: (Boolean) -> Unit): Boolean {
        val point = preview.meteringPointFactory.createPoint(at.x, at.y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        if (!camera.cameraInfo.isFocusMeteringSupported(action)) return false
        resetColors()
        val future = camera.cameraControl.startFocusAndMetering(action)
        future.addListener({
            complete(runCatching { future.get().isFocusSuccessful }.getOrDefault(false))
        }, ContextCompat.getMainExecutor(preview.context))
        return true
    }


}

@Composable
fun CameraGate(onExit: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var asked by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        asked = true
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = granted()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        if (!allowed) request.launch(Manifest.permission.CAMERA)
    }
    if (allowed && Vision.loaded) content()
    else Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(if (allowed) "Scanner unavailable" else "Allow camera access to scan postcards.", color = Color.White)
        if (!allowed && asked) Button({
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)))
        }) { Text("Open settings") }
        TextButton(onExit) { Text("Go back", color = Color.White) }
    }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
@Composable
fun CameraStream(
    analyzer: FrameAnalyzer, onReady: (CameraControls?) -> Unit,
    onFailure: () -> Unit, onPause: () -> Unit,
    captureObserver: CameraCaptureSession.CaptureCallback? = null
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply {
        // TextureView mode lets Compose scale, alpha, clip, and container transitions
        // animate the live camera feed cleanly with zero SurfaceView punch-through.
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
    } }
    var streaming by remember(view) {
        mutableStateOf(view.previewStreamState.value == PreviewView.StreamState.STREAMING)
    }
    DisposableEffect(view) {
        val streamObserver = Observer<PreviewView.StreamState> { state ->
            streaming = state == PreviewView.StreamState.STREAMING
        }
        view.previewStreamState.observeForever(streamObserver)
        onDispose { view.previewStreamState.removeObserver(streamObserver) }
    }
    val curtainAlpha by animateFloatAsState(
        targetValue = if (streaming) 0f else 1f,
        animationSpec = tween(220),
        label = "cameraCurtain"
    )
    val ready by rememberUpdatedState(onReady)
    val failure by rememberUpdatedState(onFailure)
    val pause by rememberUpdatedState(onPause)
    var attached by remember { mutableStateOf(false) }
    var buffer by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val fit = fitCamera(IntSize(constraints.maxWidth, constraints.maxHeight), buffer)
        val fitted = with(LocalDensity.current) { Modifier.size(fit.width.toDp(),fit.height.toDp()) }
        AndroidView({ view }, fitted.onSizeChanged { attached = it != IntSize.Zero })
        if (curtainAlpha > 0.01f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = curtainAlpha)))
        }
    }
    if (!attached) return
    DisposableEffect(owner, view, analyzer) {
        val worker = Executors.newSingleThreadExecutor()
        val provider = ProcessCameraProvider.getInstance(context)
        var bound: ProcessCameraProvider? = null
        var active = true
        // Leave AF and AE to CameraX so touch focus and the torch can temporarily change modes.
        fun selector(width: Int, height: Int) = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(width, height),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
        val builder = Preview.Builder().setResolutionSelector(selector(3840,2160))
        val options = Camera2Interop.Extender(builder)
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        val main = ContextCompat.getMainExecutor(context)
        var current: CameraControls? = null
        options.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            private var last = 0L
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                captureObserver?.onCaptureCompleted(session,request,result)
                val now = SystemClock.elapsedRealtime()
                if (now - last < 350) return
                last = now
                val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
                val cropRegion = result.get(CaptureResult.SCALER_CROP_REGION)
                val controlZoom = if (Build.VERSION.SDK_INT >= 30) result.get(CaptureResult.CONTROL_ZOOM_RATIO) else null
                val distance = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
                val balance = result.get(CaptureResult.CONTROL_AWB_STATE)
                main.execute {
                    if (active) {
                        if (focal != null || cropRegion != null || controlZoom != null) {
                            analyzer.optics = current?.optics(focal, cropRegion, controlZoom)
                        }
                        current?.updateWhiteBalance(balance)
                        if (distance != null) current?.updateDistance(distance)
                    }
                }
            }
        })
        val preview = builder.build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(selector(1280,720))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        val capture = ImageCapture.Builder()
            .setResolutionSelector(selector(3840,2160))
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { current?.resetColors(); pause() }
        }
        owner.lifecycle.addObserver(observer)
        provider.addListener({
            if (active) {
                try {
                    val source = provider.get()
                    val viewport = requireNotNull(view.viewPort)
                    preview.setSurfaceProvider(view.surfaceProvider)
                    analysis.setAnalyzer(worker, analyzer)
                    fun bind(withCapture: Boolean): Camera {
                        val group = UseCaseGroup.Builder().setViewPort(viewport)
                            .addUseCase(preview).addUseCase(analysis)
                        if (withCapture) group.addUseCase(capture)
                        return source.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,group.build())
                    }
                    bound = source
                    val camera = try { bind(true) } catch (_: IllegalArgumentException) {
                        source.unbind(preview,analysis,capture)
                        bind(false)
                    }
                    val info = requireNotNull(preview.resolutionInfo)
                    val crop = info.cropRect
                    buffer = if (info.rotationDegrees % 180 == 0) IntSize(crop.width(),crop.height())
                        else IntSize(crop.height(),crop.width())
                    current = CameraControls(camera, view, buffer, capture.takeIf { source.isBound(it) })
                    analyzer.optics = current?.optics()
                    android.util.Log.i("PostSnapCamera","preview="+preview.resolutionInfo?.resolution+
                        " analysis="+analysis.resolutionInfo?.resolution+" onTap="+capture.resolutionInfo?.resolution+
                        " crop="+analysis.resolutionInfo?.cropRect)
                    ready(current)
                } catch (error: Exception) { android.util.Log.e("PostSnapCamera","Could not bind preview",error); failure() }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            active = false
            owner.lifecycle.removeObserver(observer)
            current?.close()
            pause()
            ready(null)
            analysis.clearAnalyzer()
            bound?.unbind(preview, analysis, capture)
            worker.shutdown()
        }
    }
}

// Only a tap requests a full-sized image. No file or gallery entry is created here.
internal suspend fun <T> ImageCapture.readOnce(read: (ImageProxy) -> T): T? =
    suspendCancellableCoroutine { continuation ->
        takePicture(Dispatchers.Default.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val value = try {
                    if (continuation.isActive) read(image) else null
                } catch (error: Exception) {
                    android.util.Log.w("PostSnapCamera","Cannot read selected frame",error)
                    null
                } finally { image.close() }
                if (continuation.isActive) continuation.resume(value)
            }
            override fun onError(exception: ImageCaptureException) {
                android.util.Log.w("PostSnapCamera","Cannot acquire selected frame",exception)
                if (continuation.isActive) continuation.resume(null)
            }
        })
    }
