package r3.quorum.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import r3.quorum.android.BitmapBridge
import r3.quorum.android.CaptureArchive
import r3.quorum.android.PayloadFileHelper
import r3.quorum.core.codec.QuorumCodec
import r3.quorum.core.codec.QuorumDecodeResult
import r3.quorum.core.container.QuorumPayload
import r3.quorum.core.diag.RealWorldDiagnosticReport
import r3.quorum.core.diag.RealWorldDiagnostics
import r3.quorum.core.diag.TestProfile
import r3.quorum.core.diag.TestProfiles
import r3.quorum.core.image.RgbImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val LOG_TAG = "QuorumDiag"

@Composable
fun ScanDiagnoseScreen(
    selectedProfile: TestProfile,
    onSelectProfile: (TestProfile) -> Unit,
    inFullScreenCamera: Boolean,
    onSetFullScreenCamera: (Boolean) -> Unit,
    onSwitchToGenerate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
    }

    val cameraExecutor: ExecutorService = remember { Executors.newSingleThreadExecutor() }
    val resolutionSelector4x3 = remember {
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
    }
    val imageCapture = remember(resolutionSelector4x3) {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(resolutionSelector4x3)
            .build()
    }

    DisposableEffect(Unit) {
        onDispose {
            cameraExecutor.shutdown()
        }
    }

    var scanMode by remember { mutableIntStateOf(0) } // 0 = Auto Decode Quorum, 1 = Diagnose Test Pattern
    var isBusy by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf("") }
    var busyProgress by remember { mutableStateOf<Float?>(null) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var autoSaveCaptures by remember { mutableStateOf(true) }
    var lastWorkingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lastWorkingFrames by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var lastOverlayBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lastAutoResult by remember { mutableStateOf<QuorumDecodeResult?>(null) }
    var lastReport by remember { mutableStateOf<RealWorldDiagnosticReport?>(null) }
    var lastLogText by remember { mutableStateOf("") }
    var lastSavedBundleName by remember { mutableStateOf<String?>(null) }
    var archiveCount by remember { mutableIntStateOf(CaptureArchive.listBundles(context).size) }
    var showOverlay by remember { mutableStateOf(true) }
    var pendingSavePayload by remember { mutableStateOf<QuorumPayload?>(null) }
    var pendingSaveFilename by remember { mutableStateOf("quorum_decoded.bin") }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val payload = pendingSavePayload ?: lastAutoResult?.payload
        val chosenName = pendingSaveFilename
        pendingSavePayload = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                PayloadFileHelper.writeBytesToUri(context, uri, payload.data)
            }
            Toast.makeText(
                context,
                if (ok) "Saved $chosenName" else "Failed to save $chosenName",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val hasAnyResult = lastAutoResult != null || lastReport != null

    fun saveCurrentBundle(
        frames: List<Bitmap>,
        overlay: Bitmap?,
        mode: Int,
        autoRes: QuorumDecodeResult?,
        diagRep: RealWorldDiagnosticReport?,
        profile: TestProfile,
        logText: String
    ): File? {
        val modeTag = if (mode == 0) "auto" else "pattern"
        val statusTag = if (mode == 0) {
            if (autoRes?.succeeded == true) "ok" else (autoRes?.failureStage ?: "fail")
        } else {
            if (diagRep?.succeeded == true) "ok" else (diagRep?.alignmentAttempt?.failureStage ?: "fail")
        }
        val saved = CaptureArchive.saveCaptureBundle(
            context = context,
            workingFrames = frames,
            overlay = overlay,
            mode = modeTag,
            statusTag = statusTag,
            profileId = if (mode == 1) profile.id else autoRes?.header?.constellation?.name,
            reportText = logText
        )
        if (saved != null) {
            Log.i(LOG_TAG, "Saved capture bundle: ${saved.absolutePath}")
        }
        return saved
    }

    fun runCapturePipeline(bitmaps: List<Bitmap>, profile: TestProfile, mode: Int) {
        scope.launch {
            try {
                isBusy = true
                // Release prior large working frames before decoding a new capture or burst.
                lastWorkingBitmap = null
                lastWorkingFrames = emptyList()
                lastOverlayBitmap = null

                busyProgress = if (mode == 0) 0.02f else null
                busyMessage = if (mode == 0) {
                    if (bitmaps.size == 1) "Preparing linear image..." else "Preparing ${bitmaps.size} linear frames..."
                } else {
                    if (bitmaps.size == 1) "Analyzing snapshot..." else "Fusing & analyzing ${bitmaps.size} frames..."
                }

                val converted = withContext(Dispatchers.Default) {
                    val linearFrames = ArrayList<RgbImage>(bitmaps.size)
                    val workingFrames = ArrayList<Bitmap>(bitmaps.size)
                    for (bmp in bitmaps) {
                        val (lin, work) = BitmapBridge.fromBitmapToLinear(bmp)
                        linearFrames.add(lin)
                        workingFrames.add(work)
                    }
                    linearFrames to workingFrames
                }
                val (linearFrames, workingFrames) = converted
                val refWorking = workingFrames.firstOrNull()

                if (mode == 0) {
                    var lastProgressEmitMs = 0L
                    var lastStageLabel = ""
                    val res = withContext(Dispatchers.Default) {
                        val decoded = QuorumCodec.decode(linearFrames) { p ->
                            val now = SystemClock.uptimeMillis()
                            if (p.stage != lastStageLabel || now - lastProgressEmitMs >= 50L || p.fraction >= 0.99f) {
                                lastProgressEmitMs = now
                                lastStageLabel = p.stage
                                mainHandler.post {
                                    if (isBusy) {
                                        busyProgress = p.fraction
                                        busyMessage = p.stage
                                    }
                                }
                            }
                        }
                        val overlay = refWorking?.let { work ->
                            val m = decoded.mesh
                            if (m != null) {
                                BitmapBridge.renderMeshOverlay(
                                    workingBitmap = work,
                                    mesh = m,
                                    cellPitchPx = decoded.geometry?.estimatedCellPitchPx?.toFloat() ?: 4f
                                )
                            } else null
                        }
                        val logText = decoded.formatLogReport()
                        for (line in logText.lines()) Log.i(LOG_TAG, line)
                        Triple(decoded, overlay, logText)
                    }
                    val (decoded, overlay, logText) = res
                    val saved = if (autoSaveCaptures) {
                        withContext(Dispatchers.IO) {
                            saveCurrentBundle(workingFrames, overlay, mode, decoded, null, profile, logText)
                        }
                    } else null
                    lastAutoResult = decoded
                    lastReport = null
                    lastWorkingBitmap = refWorking
                    lastWorkingFrames = workingFrames
                    lastOverlayBitmap = overlay
                    lastLogText = logText
                    lastSavedBundleName = saved?.name
                    archiveCount = withContext(Dispatchers.IO) { CaptureArchive.listBundles(context).size }
                } else {
                    val res = withContext(Dispatchers.Default) {
                        val report = if (linearFrames.size == 1) {
                            RealWorldDiagnostics.analyzeSingle(linearFrames[0], profile)
                        } else {
                            RealWorldDiagnostics.analyzeBurst(linearFrames, profile)
                        }
                        val overlay = refWorking?.let { BitmapBridge.renderDiagnosticOverlay(it, report) }
                        val logText = report.formatLogReport()
                        for (line in logText.lines()) Log.i(LOG_TAG, line)
                        Triple(report, overlay, logText)
                    }
                    val (report, overlay, logText) = res
                    val saved = if (autoSaveCaptures) {
                        withContext(Dispatchers.IO) {
                            saveCurrentBundle(workingFrames, overlay, mode, null, report, profile, logText)
                        }
                    } else null
                    lastReport = report
                    lastAutoResult = null
                    lastWorkingBitmap = refWorking
                    lastWorkingFrames = workingFrames
                    lastOverlayBitmap = overlay
                    lastLogText = logText
                    lastSavedBundleName = saved?.name
                    archiveCount = withContext(Dispatchers.IO) { CaptureArchive.listBundles(context).size }
                }
                isBusy = false
                busyMessage = ""
                busyProgress = null
                onSetFullScreenCamera(false)
            } catch (t: OutOfMemoryError) {
                isBusy = false
                busyMessage = ""
                busyProgress = null
                Log.e(LOG_TAG, "Out of memory processing capture/burst", t)
                Toast.makeText(context, "Out of memory processing burst; try Single Shot.", Toast.LENGTH_LONG).show()
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            busyMessage = "Loading image..."
            val bmp = withContext(Dispatchers.IO) {
                BitmapBridge.loadBitmapFromUri(context, uri)
            }
            if (bmp == null) {
                isBusy = false
                busyMessage = ""
                Toast.makeText(context, "Could not decode selected image", Toast.LENGTH_SHORT).show()
            } else {
                runCapturePipeline(listOf(bmp), selectedProfile, scanMode)
            }
        }
    }

    fun triggerSnap() {
        scope.launch {
            try {
                isBusy = true
                busyMessage = "Capturing photo..."
                val raw = captureBitmap(imageCapture, cameraExecutor)
                val scaled = withContext(Dispatchers.Default) {
                    BitmapBridge.scaleToMaxLongSide(raw, maxLongSide = 2400, recycleOriginal = true)
                }
                runCapturePipeline(listOf(scaled), selectedProfile, scanMode)
            } catch (e: Exception) {
                isBusy = false
                busyMessage = ""
                Log.e(LOG_TAG, "Snap failed", e)
                Toast.makeText(context, "Capture failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun triggerBurst() {
        scope.launch {
            try {
                isBusy = true
                val frames = ArrayList<Bitmap>(3)
                for (i in 1..3) {
                    busyMessage = "Burst $i / 3..."
                    val raw = captureBitmap(imageCapture, cameraExecutor)
                    val scaled = withContext(Dispatchers.Default) {
                        BitmapBridge.scaleToMaxLongSide(raw, maxLongSide = 2400, recycleOriginal = true)
                    }
                    frames.add(scaled)
                    if (i < 3) delay(160)
                }
                runCapturePipeline(frames, selectedProfile, scanMode)
            } catch (e: Exception) {
                isBusy = false
                busyMessage = ""
                Log.e(LOG_TAG, "Burst failed", e)
                Toast.makeText(context, "Burst failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun triggerGallery() {
        galleryLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    BackHandler(enabled = inFullScreenCamera && hasAnyResult && !isBusy) {
        onSetFullScreenCamera(false)
    }

    if (inFullScreenCamera) {
        FullScreenCameraCapture(
            hasCameraPerm = hasCameraPerm,
            onRequestCameraPerm = { permLauncher.launch(Manifest.permission.CAMERA) },
            resolutionSelector4x3 = resolutionSelector4x3,
            imageCapture = imageCapture,
            scanMode = scanMode,
            onSelectScanMode = { scanMode = it },
            selectedProfile = selectedProfile,
            onSelectProfile = onSelectProfile,
            hasResult = hasAnyResult,
            isBusy = isBusy,
            busyMessage = busyMessage,
            busyProgress = busyProgress,
            onSnap = ::triggerSnap,
            onBurst = ::triggerBurst,
            onGallery = ::triggerGallery,
            onShowResults = { onSetFullScreenCamera(false) },
            onSwitchToGenerate = onSwitchToGenerate,
            modifier = modifier
        )
    } else {
        ScanResultsView(
            scanMode = scanMode,
            onSelectScanMode = { scanMode = it },
            selectedProfile = selectedProfile,
            onSelectProfile = onSelectProfile,
            isBusy = isBusy,
            busyMessage = busyMessage,
            busyProgress = busyProgress,
            lastAutoResult = lastAutoResult,
            lastReport = lastReport,
            lastWorkingBitmap = lastWorkingBitmap,
            lastOverlayBitmap = lastOverlayBitmap,
            showOverlay = showOverlay,
            onToggleOverlay = { showOverlay = it },
            lastLogText = lastLogText,
            autoSaveCaptures = autoSaveCaptures,
            onToggleAutoSave = { autoSaveCaptures = it },
            savedBundleName = lastSavedBundleName,
            archiveCount = archiveCount,
            canManualSave = lastWorkingFrames.isNotEmpty() && lastSavedBundleName == null,
            onManualSave = {
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        saveCurrentBundle(
                            lastWorkingFrames,
                            lastOverlayBitmap,
                            if (lastAutoResult != null) 0 else 1,
                            lastAutoResult,
                            lastReport,
                            selectedProfile,
                            lastLogText
                        )
                    }
                    if (saved != null) {
                        lastSavedBundleName = saved.name
                        archiveCount = withContext(Dispatchers.IO) { CaptureArchive.listBundles(context).size }
                        Toast.makeText(context, "Saved ${saved.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onClearArchives = {
                scope.launch {
                    val removed = withContext(Dispatchers.IO) { CaptureArchive.clearAll(context) }
                    lastSavedBundleName = null
                    archiveCount = 0
                    Toast.makeText(context, "Cleared $removed saved captures", Toast.LENGTH_SHORT).show()
                }
            },
            onOpenCamera = { onSetFullScreenCamera(true) },
            onGallery = ::triggerGallery,
            onSavePayloadAs = { payload, filename ->
                pendingSavePayload = payload
                pendingSaveFilename = filename
                saveDocumentLauncher.launch(filename)
            },
            modifier = modifier
        )
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun FullScreenCameraCapture(
    hasCameraPerm: Boolean,
    onRequestCameraPerm: () -> Unit,
    resolutionSelector4x3: ResolutionSelector,
    imageCapture: ImageCapture,
    scanMode: Int,
    onSelectScanMode: (Int) -> Unit,
    selectedProfile: TestProfile,
    onSelectProfile: (TestProfile) -> Unit,
    hasResult: Boolean,
    isBusy: Boolean,
    busyMessage: String,
    busyProgress: Float?,
    onSnap: () -> Unit,
    onBurst: () -> Unit,
    onGallery: () -> Unit,
    onShowResults: () -> Unit,
    onSwitchToGenerate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var cameraBound by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var focusTapPos by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var profileMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(focusTapPos) {
        if (focusTapPos != null) {
            delay(1200)
            focusTapPos = null
        }
    }

    // Track physical sensor rotation continuously so landscape captures save upright (2400px long-side).
    DisposableEffect(context, imageCapture) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (imageCapture.targetRotation != rotation) {
                    imageCapture.targetRotation = rotation
                }
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
        }
        onDispose {
            listener.disable()
            cameraProviderRef?.unbindAll()
            boundCamera = null
            cameraBound = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (hasCameraPerm) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        // FIT_CENTER renders 100% of the 4:3 sensor frame with zero edge cropping.
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    }
                    previewView.setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_UP && !isBusy) {
                            val pt = previewView.meteringPointFactory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(
                                pt,
                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                            )
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build()
                            boundCamera?.cameraControl?.startFocusAndMetering(action)
                            focusTapPos = event.x to event.y
                        }
                        true
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        try {
                            val provider = cameraProviderFuture.get()
                            cameraProviderRef = provider
                            val preview = Preview.Builder()
                                .setResolutionSelector(resolutionSelector4x3)
                                .build()
                                .also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                            provider.unbindAll()
                            boundCamera = provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageCapture
                            )
                            cameraBound = true
                        } catch (e: Exception) {
                            Log.e(LOG_TAG, "Full-screen CameraX bind failed", e)
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )

            // Tap-to-focus visual ring overlay
            val tap = focusTapPos
            if (tap != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(tap.first, tap.second)
                    drawCircle(
                        color = Color(0x88000000),
                        radius = 30.dp.toPx(),
                        center = center,
                        style = Stroke(width = 4.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFF00E5FF),
                        radius = 28.dp.toPx(),
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Camera permission needed for full-screen capture", color = Color.White)
                Button(onClick = onRequestCameraPerm) {
                    Text("Grant Camera Permission")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onGallery) {
                        Text("Pick from Gallery")
                    }
                    OutlinedButton(onClick = onSwitchToGenerate) {
                        Text("Generate")
                    }
                }
            }
        }

        // Shared HUD controls positioned inside letterbox bars without obstructing the 4:3 viewfinder
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(10.dp)
        ) {
            if (!isLandscape) {
                // PORTRAIT HUD: Top mode/tools bar + Bottom shutter bar
                Column(
                    modifier = Modifier.align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color(0xAA101016))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HudPillButton(
                            label = "Auto",
                            selected = scanMode == 0,
                            enabled = !isBusy,
                            onClick = { onSelectScanMode(0) }
                        )
                        HudPillButton(
                            label = "Pattern",
                            selected = scanMode == 1,
                            enabled = !isBusy,
                            onClick = { onSelectScanMode(1) }
                        )
                        if (scanMode == 1) {
                            Box {
                                HudPillButton(
                                    label = "Profile ▾",
                                    selected = false,
                                    enabled = !isBusy,
                                    onClick = { profileMenuExpanded = true }
                                )
                                ProfileDropdownMenu(
                                    expanded = profileMenuExpanded,
                                    selectedProfile = selectedProfile,
                                    onDismiss = { profileMenuExpanded = false },
                                    onSelect = {
                                        onSelectProfile(it)
                                        profileMenuExpanded = false
                                    }
                                )
                            }
                        }
                        HudPillButton(
                            label = "Generate",
                            selected = false,
                            enabled = !isBusy,
                            onClick = onSwitchToGenerate
                        )
                    }
                    if (hasCameraPerm) {
                        Text(
                            text = if (scanMode == 0) {
                                "Full 4:3 frame · Auto Quorum · Tap to focus"
                            } else {
                                "Full 4:3 · ${selectedProfile.label} · Tap to focus"
                            },
                            color = Color(0xCCFFFFFF),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x88000000))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }

                if (hasCameraPerm) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .background(Color(0xAA101016))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HudPillButton(
                            label = "Gallery",
                            selected = false,
                            enabled = !isBusy,
                            onClick = onGallery
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ShutterButton(
                                enabled = cameraBound && !isBusy,
                                onClick = onSnap
                            )
                            HudPillButton(
                                label = "3× Burst",
                                selected = true,
                                enabled = cameraBound && !isBusy,
                                onClick = onBurst
                            )
                        }
                        if (hasResult) {
                            HudPillButton(
                                label = "Results",
                                selected = false,
                                enabled = !isBusy,
                                onClick = onShowResults
                            )
                        } else {
                            Spacer(modifier = Modifier.width(58.dp))
                        }
                    }
                }
            } else {
                // LANDSCAPE HUD: Left controls rail + Right shutter rail inside 16:9->4:3 letterbox bars
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xAA101016))
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.SpaceEvenly,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    HudPillButton(
                        label = "Auto",
                        selected = scanMode == 0,
                        enabled = !isBusy,
                        onClick = { onSelectScanMode(0) }
                    )
                    HudPillButton(
                        label = "Pattern",
                        selected = scanMode == 1,
                        enabled = !isBusy,
                        onClick = { onSelectScanMode(1) }
                    )
                    if (scanMode == 1) {
                        Box {
                            HudPillButton(
                                label = "Profile ▾",
                                selected = false,
                                enabled = !isBusy,
                                onClick = { profileMenuExpanded = true }
                            )
                            ProfileDropdownMenu(
                                expanded = profileMenuExpanded,
                                selectedProfile = selectedProfile,
                                onDismiss = { profileMenuExpanded = false },
                                onSelect = {
                                    onSelectProfile(it)
                                    profileMenuExpanded = false
                                }
                            )
                        }
                    }
                    HudPillButton(
                        label = "Generate",
                        selected = false,
                        enabled = !isBusy,
                        onClick = onSwitchToGenerate
                    )
                    if (hasResult) {
                        HudPillButton(
                            label = "Results",
                            selected = false,
                            enabled = !isBusy,
                            onClick = onShowResults
                        )
                    }
                }

                if (hasCameraPerm) {
                    Text(
                        text = if (scanMode == 0) {
                            "Full 4:3 · Auto · Tap to focus"
                        } else {
                            "Full 4:3 · ${selectedProfile.label}"
                        },
                        color = Color(0xCCFFFFFF),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x88000000))
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color(0xAA101016))
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        HudPillButton(
                            label = "Gallery",
                            selected = false,
                            enabled = !isBusy,
                            onClick = onGallery
                        )
                        ShutterButton(
                            enabled = cameraBound && !isBusy,
                            onClick = onSnap
                        )
                        HudPillButton(
                            label = "3×",
                            selected = true,
                            enabled = cameraBound && !isBusy,
                            onClick = onBurst
                        )
                    }
                }
            }
        }

        if (isBusy) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xB0000000))
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(280.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1A1A22))
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (busyProgress != null) {
                        val clamped = busyProgress.coerceIn(0f, 1f)
                        Text(
                            text = "${(clamped * 100).toInt()}%",
                            color = Color(0xFF00E5FF),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        LinearProgressIndicator(
                            progress = { clamped },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                    Text(
                        text = busyMessage,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun HudPillButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        !enabled -> Color(0x4433333E)
        selected -> Color(0xFF00BFA5)
        else -> Color(0xFF282834)
    }
    val fg = when {
        !enabled -> Color(0x77FFFFFF)
        selected -> Color(0xFF081412)
        else -> Color.White
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun ShutterButton(
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(62.dp)
            .clip(CircleShape)
            .border(3.dp, if (enabled) Color.White else Color(0x66FFFFFF), CircleShape)
            .padding(5.dp)
            .clip(CircleShape)
            .background(if (enabled) Color.White else Color(0x66FFFFFF))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "SNAP",
            color = Color(0xFF101016),
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun ProfileDropdownMenu(
    expanded: Boolean,
    selectedProfile: TestProfile,
    onDismiss: () -> Unit,
    onSelect: (TestProfile) -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        for (profile in TestProfiles.all) {
            DropdownMenuItem(
                text = {
                    val prefix = if (profile.id == selectedProfile.id) "✓ " else "   "
                    Text(prefix + profile.label, fontSize = 13.sp)
                },
                onClick = { onSelect(profile) }
            )
        }
    }
}

@Composable
private fun ScanResultsView(
    scanMode: Int,
    onSelectScanMode: (Int) -> Unit,
    selectedProfile: TestProfile,
    onSelectProfile: (TestProfile) -> Unit,
    isBusy: Boolean,
    busyMessage: String,
    busyProgress: Float?,
    lastAutoResult: QuorumDecodeResult?,
    lastReport: RealWorldDiagnosticReport?,
    lastWorkingBitmap: Bitmap?,
    lastOverlayBitmap: Bitmap?,
    showOverlay: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
    lastLogText: String,
    autoSaveCaptures: Boolean,
    onToggleAutoSave: (Boolean) -> Unit,
    savedBundleName: String?,
    archiveCount: Int,
    canManualSave: Boolean,
    onManualSave: () -> Unit,
    onClearArchives: () -> Unit,
    onOpenCamera: () -> Unit,
    onGallery: () -> Unit,
    onSavePayloadAs: (QuorumPayload, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Scan & Diagnose",
                style = MaterialTheme.typography.titleLarge
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOpenCamera,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text("Open Camera")
                }
                OutlinedButton(
                    onClick = onGallery,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("Gallery")
                }
            }
        }

        // ADB Capture Archive bar
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-save captures for ADB ($archiveCount)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = savedBundleName?.let { "Saved: $it" } ?: "Saves frame PNGs + report.txt",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canManualSave) {
                        OutlinedButton(
                            onClick = onManualSave,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Save", fontSize = 12.sp)
                        }
                    }
                    if (archiveCount > 0) {
                        OutlinedButton(
                            onClick = onClearArchives,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Clear", fontSize = 12.sp)
                        }
                    }
                    Switch(checked = autoSaveCaptures, onCheckedChange = onToggleAutoSave)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = scanMode == 0,
                onClick = { onSelectScanMode(0) },
                label = { Text("Decode Quorum (Auto)") }
            )
            FilterChip(
                selected = scanMode == 1,
                onClick = { onSelectScanMode(1) },
                label = { Text("Diagnose Pattern") }
            )
        }

        if (scanMode == 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (profile in TestProfiles.all) {
                    FilterChip(
                        selected = profile.id == selectedProfile.id,
                        onClick = { onSelectProfile(profile) },
                        label = { Text(profile.label) }
                    )
                }
            }
        }

        if (isBusy) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (busyProgress != null) {
                        val clamped = busyProgress.coerceIn(0f, 1f)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(busyMessage, modifier = Modifier.weight(1f))
                            Text(
                                text = "${(clamped * 100).toInt()}%",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        LinearProgressIndicator(
                            progress = { clamped },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp))
                            Text(busyMessage)
                        }
                    }
                }
            }
        }

        if (lastAutoResult != null) {
            AutoDecodeResultsSection(
                result = lastAutoResult,
                workingBitmap = lastWorkingBitmap,
                overlayBitmap = lastOverlayBitmap,
                showOverlay = showOverlay,
                onToggleOverlay = onToggleOverlay,
                logText = lastLogText,
                onCopyLog = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Quorum Decode Log", lastLogText))
                    Toast.makeText(context, "Decode log copied", Toast.LENGTH_SHORT).show()
                },
                onCopyContent = { text ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Quorum Payload", text))
                    Toast.makeText(context, "Decoded content copied", Toast.LENGTH_SHORT).show()
                },
                onSaveToDownloads = { payload, filename, mimeType ->
                    scope.launch {
                        val savedUri = withContext(Dispatchers.IO) {
                            PayloadFileHelper.saveToDownloads(context, payload.data, filename, mimeType)
                        }
                        Toast.makeText(
                            context,
                            if (savedUri != null) "Saved $filename to Downloads/Quorum" else "Failed to save $filename",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onSaveAs = onSavePayloadAs,
                onOpenFile = { payload, filename, mimeType ->
                    val ok = PayloadFileHelper.openDecodedFile(context, payload.data, filename, mimeType)
                    if (!ok) {
                        Toast.makeText(context, "No app installed to open $filename", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } else if (lastReport != null) {
            DiagnosticResultsSection(
                report = lastReport,
                workingBitmap = lastWorkingBitmap,
                overlayBitmap = lastOverlayBitmap,
                showOverlay = showOverlay,
                onToggleOverlay = onToggleOverlay,
                logText = lastLogText,
                onCopyLog = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Quorum Diagnostic Log", lastLogText))
                    Toast.makeText(context, "Diagnostic log copied", Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("No captures yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Tap Open Camera to use the full-screen 4:3 viewfinder in portrait or landscape.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun AutoDecodeResultsSection(
    result: QuorumDecodeResult,
    workingBitmap: Bitmap?,
    overlayBitmap: Bitmap?,
    showOverlay: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
    logText: String,
    onCopyLog: () -> Unit,
    onCopyContent: (String) -> Unit,
    onSaveToDownloads: (QuorumPayload, String, String) -> Unit,
    onSaveAs: (QuorumPayload, String) -> Unit,
    onOpenFile: (QuorumPayload, String, String) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val statusColor = if (result.succeeded) Color(0xFF69F0AE) else Color(0xFFFF5252)
            val hdr = result.header
            val statusTitle = if (result.succeeded) {
                val p = result.payload!!
                val resolvedName = PayloadFileHelper.resolveFilename(p.metadata)
                "DECODED · SHA-256 VERIFIED · $resolvedName (${PayloadFileHelper.formatByteSize(p.data.size.toLong())})"
            } else {
                "FAILED AT ${result.failureStage ?: "UNKNOWN"}"
            }
            Text(
                text = statusTitle,
                color = statusColor,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall
            )
            if (hdr != null && result.geometry != null) {
                Text(
                    text = String.format(
                        "%s · FEC %s (%d/%d blk, %d bits fixed) | SNR %.1f dB | %d ms",
                        hdr.constellation.label,
                        hdr.fecRate.label,
                        result.fecBlocksConverged,
                        result.fecBlocksTotal,
                        result.fecCorrectedBits,
                        result.anchorSnrDb ?: 0.0,
                        result.totalElapsedMs
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Text(
                    text = "${result.failureDetail ?: "No detail"} | ${result.totalElapsedMs} ms",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    val payload = result.payload
    if (payload != null) {
        val resolvedName = remember(payload) { PayloadFileHelper.resolveFilename(payload.metadata) }
        val resolvedMime = remember(payload, resolvedName) {
            PayloadFileHelper.resolveMimeType(resolvedName, payload.metadata.mimeType)
        }
        val extBadge = remember(resolvedName) {
            resolvedName.substringAfterLast('.', "FILE").uppercase().take(6)
        }
        val decodedBmp = remember(payload, resolvedMime) {
            if (resolvedMime.lowercase().startsWith("image/")) {
                BitmapFactory.decodeByteArray(payload.data, 0, payload.data.size)
            } else null
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF00BFA5))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = extBadge,
                            color = Color(0xFF081412),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = resolvedName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        val compTag = if (payload.compressedOnWire) "Deflate ${PayloadFileHelper.formatByteSize(payload.wireByteSize.toLong())}" else "Raw"
                        Text(
                            text = "$resolvedMime · ${PayloadFileHelper.formatByteSize(payload.data.size.toLong())} ($compTag)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (decodedBmp != null) {
                    Image(
                        bitmap = decodedBmp.asImageBitmap(),
                        contentDescription = "Decoded image payload",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .aspectRatio(decodedBmp.width.toFloat() / decodedBmp.height.coerceAtLeast(1))
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit
                    )
                    if (resolvedMime.equals("image/gif", ignoreCase = true)) {
                        Text(
                            text = "Animated GIF preserved cleanly — tap Save or Open to play animation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (PayloadFileHelper.isTextLike(resolvedName, resolvedMime)) {
                    val decodedText = remember(payload) { payload.data.toString(Charsets.UTF_8) }
                    val previewText = remember(decodedText) {
                        if (decodedText.length > 8000) {
                            decodedText.take(8000) + "\n… (preview truncated; save file to view all ${decodedText.length} chars)"
                        } else {
                            decodedText
                        }
                    }
                    Text(
                        text = previewText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF1A1A20))
                            .padding(10.dp)
                    )
                    OutlinedButton(onClick = { onCopyContent(decodedText) }) {
                        Text("Copy Text")
                    }
                } else {
                    val hexPreview = remember(payload) {
                        payload.data.take(24).joinToString(" ") { "%02X".format(it) }
                    }
                    Text(
                        text = "Binary file ready (${payload.data.size} B) · header bytes: $hexPreview",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Unified Save / Open actions for all file types (.jpg, .gif, .mp3, .docx, .pdf, .txt, etc.)
                Button(
                    onClick = { onSaveToDownloads(payload, resolvedName, resolvedMime) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save $resolvedName to Downloads")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onSaveAs(payload, resolvedName) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save As...")
                    }
                    OutlinedButton(
                        onClick = { onOpenFile(payload, resolvedName, resolvedMime) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Open / View")
                    }
                }
            }
        }
    }

    val displayBmp = if (showOverlay) overlayBitmap ?: workingBitmap else workingBitmap
    if (displayBmp != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (showOverlay) "Detected Anchor Mesh" else "Captured Image",
                style = MaterialTheme.typography.titleSmall
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Overlay", style = MaterialTheme.typography.bodySmall)
                Switch(checked = showOverlay, onCheckedChange = onToggleOverlay)
            }
        }
        Image(
            bitmap = displayBmp.asImageBitmap(),
            contentDescription = "Auto decode preview",
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .aspectRatio(displayBmp.width.toFloat() / displayBmp.height.coerceAtLeast(1))
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit
        )
    }

    if (result.insights.isNotEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Insights", style = MaterialTheme.typography.titleSmall)
                for (ins in result.insights) {
                    Text("• $ins", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Full Decode Log", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = onCopyLog) {
            Text("Copy Log")
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = logText,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(10.dp)
        )
    }
}

@Composable
private fun DiagnosticResultsSection(
    report: RealWorldDiagnosticReport,
    workingBitmap: Bitmap?,
    overlayBitmap: Bitmap?,
    showOverlay: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
    logText: String,
    onCopyLog: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val statusColor = if (report.succeeded) Color(0xFF69F0AE) else Color(0xFFFF5252)
            val statusTitle = if (report.succeeded) {
                val dec = report.decode!!
                String.format(
                    "LOCKED · %.2f%% cells correct (%d/%d) · BER %.4f",
                    dec.correctCells * 100.0 / dec.totalDataCells.coerceAtLeast(1),
                    dec.correctCells,
                    dec.totalDataCells,
                    dec.berEqualized
                )
            } else {
                "FAILED AT ${report.alignmentAttempt.failureStage}"
            }
            Text(
                text = statusTitle,
                color = statusColor,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall
            )
            val repGeom = report.geometry
            val repCal = report.calibration
            val repDec = report.decode
            if (repGeom != null && repCal != null && repDec != null) {
                Text(
                    text = String.format(
                        "Anchors: %d/%d | Pitch: %.2f px | Anchor SNR: %.1f dB | Est Net: %.1f KB/MP | %d ms",
                        repGeom.detectedAnchors,
                        repGeom.totalAnchors,
                        repGeom.estimatedCellPitchPx,
                        repCal.anchorSnrDb,
                        repDec.estimatedNetKbPerMp,
                        report.totalElapsedMs
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Text(
                    text = "Raw candidates: ${report.alignmentAttempt.rawCandidateCount} | Clustered: ${report.alignmentAttempt.clusteredCandidateCount} | Placed: ${report.alignmentAttempt.placedNodeCount} | ${report.totalElapsedMs} ms",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    val displayBmp = if (showOverlay) overlayBitmap ?: workingBitmap else workingBitmap
    if (displayBmp != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (showOverlay) "Mesh & Error Overlay" else "Captured Image",
                style = MaterialTheme.typography.titleSmall
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Overlay", style = MaterialTheme.typography.bodySmall)
                Switch(checked = showOverlay, onCheckedChange = onToggleOverlay)
            }
        }
        Image(
            bitmap = displayBmp.asImageBitmap(),
            contentDescription = "Diagnostic capture preview",
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .aspectRatio(displayBmp.width.toFloat() / displayBmp.height.coerceAtLeast(1))
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit
        )
    }

    val dec = report.decode
    if (dec != null) {
        Text("3×3 Spatial Error Map (SER %)", style = MaterialTheme.typography.titleSmall)
        val labels = arrayOf(
            arrayOf("TL", "TC", "TR"),
            arrayOf("ML", "MC", "MR"),
            arrayOf("BL", "BC", "BR")
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (zy in 0 until 3) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (zx in 0 until 3) {
                        val ser = dec.zoneSer3x3[zy][zx]
                        val bg = when {
                            ser == 0.0 -> Color(0xFF1B5E20)
                            ser < 0.01 -> Color(0xFF2E7D32)
                            ser < 0.05 -> Color(0xFFF57F17)
                            else -> Color(0xFFB71C1C)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(bg)
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = String.format("%s %.2f%%", labels[zy][zx], ser * 100.0),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }

    if (report.insights.isNotEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Insights", style = MaterialTheme.typography.titleSmall)
                for (ins in report.insights) {
                    Text("• $ins", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Full Diagnostic Log", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = onCopyLog) {
            Text("Copy Log")
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = logText,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(10.dp)
        )
    }
}

private suspend fun captureBitmap(
    imageCapture: ImageCapture,
    executor: ExecutorService
): Bitmap = suspendCancellableCoroutine { cont ->
    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val raw = image.toBitmap()
                    val rot = image.imageInfo.rotationDegrees
                    val rotated = BitmapBridge.rotateBitmap(raw, rot)
                    if (rotated !== raw) raw.recycle()
                    image.close()
                    if (cont.isActive) cont.resume(rotated)
                } catch (e: Exception) {
                    image.close()
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                if (cont.isActive) cont.resumeWithException(exception)
            }
        }
    )
}
