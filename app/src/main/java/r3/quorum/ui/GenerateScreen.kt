package r3.quorum.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import r3.quorum.android.AttachedFile
import r3.quorum.android.BitmapBridge
import r3.quorum.android.PayloadFileHelper
import r3.quorum.core.codec.CapacityTier
import r3.quorum.core.codec.EncodedQuorum
import r3.quorum.core.codec.QuorumCodec
import r3.quorum.core.codec.QuorumEncodeEstimate
import r3.quorum.core.container.QuorumMetadata
import r3.quorum.core.diag.TestProfile
import r3.quorum.core.diag.TestProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SAMPLE_TEXT_BODY =
    "# Quorum Optical Note\n" +
        "This code stores self-describing metadata, Deflate compression, SHA-256 verification, and soft QC-LDPC error correction inside a hexagonal color grid."

private const val SAMPLE_HTML_BODY =
    "<!doctype html><html><body>" +
        "<h2>Quorum Interactive Document</h2>" +
        "<p>Encoded with <b>QCF v1</b> + <b>QC-LDPC</b> on a hexagonal lattice.</p>" +
        "<ul><li>Zero giant corner finders</li><li>Multi-frame glare fusion</li><li>SHA-256 verified</li></ul>" +
        "</body></html>"

@Composable
fun GenerateScreen(
    selectedProfile: TestProfile,
    onSelectProfile: (TestProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var genMode by remember { mutableIntStateOf(0) } // 0 = Encode File/Text, 1 = Test Patterns

    // Content source state
    var attachedFile by remember { mutableStateOf<AttachedFile?>(null) }
    var useTextMode by remember { mutableStateOf(false) }
    var noteFilename by remember { mutableStateOf("note.txt") }
    var textInput by remember { mutableStateOf(SAMPLE_TEXT_BODY) }

    // Pre-flight size & capacity estimate state
    var estimate by remember { mutableStateOf<QuorumEncodeEstimate?>(null) }
    var isEstimating by remember { mutableStateOf(false) }

    // Explicit user-triggered generation output
    var encodedResult by remember { mutableStateOf<EncodedQuorum?>(null) }
    var encodedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var encodedFilenameStem by remember { mutableStateOf("quorum_code") }
    var isGenerating by remember { mutableStateOf(false) }
    var generateError by remember { mutableStateOf<String?>(null) }

    // Test patterns preview state
    var patternBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isRenderingPattern by remember { mutableStateOf(false) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { PayloadFileHelper.readAttachedFile(context, uri) }
            if (loaded == null) {
                Toast.makeText(context, "Could not read selected file", Toast.LENGTH_SHORT).show()
            } else {
                attachedFile = loaded
                useTextMode = false
            }
        }
    }

    // Recompute lightweight pre-flight wire size + required grid whenever input changes.
    LaunchedEffect(genMode, attachedFile, useTextMode, noteFilename, textInput) {
        if (genMode != 0) return@LaunchedEffect
        encodedResult = null
        encodedBitmap = null
        generateError = null

        val file = attachedFile
        if (!useTextMode && file == null) {
            estimate = null
            isEstimating = false
            return@LaunchedEffect
        }
        if (file != null && !useTextMode && file.exceededReadCap) {
            estimate = null
            isEstimating = false
            return@LaunchedEffect
        }

        val dataBytes = if (!useTextMode && file != null) {
            file.bytes ?: ByteArray(0)
        } else {
            textInput.toByteArray(Charsets.UTF_8)
        }
        if (dataBytes.isEmpty()) {
            estimate = null
            isEstimating = false
            return@LaunchedEffect
        }

        val effectiveName = if (!useTextMode && file != null) {
            file.filename
        } else {
            PayloadFileHelper.sanitizeFilename(noteFilename.ifBlank { "note.txt" })
        }
        val effectiveMime = if (!useTextMode && file != null) {
            file.mimeType
        } else {
            PayloadFileHelper.resolveMimeType(effectiveName, "")
        }
        val metadata = QuorumMetadata(mimeType = effectiveMime, filename = effectiveName)

        isEstimating = true
        val est = withContext(Dispatchers.Default) {
            QuorumCodec.estimate(
                data = dataBytes,
                metadata = metadata,
                options = QuorumCodec.MONITOR_CONSERVATIVE_OPTIONS
            )
        }
        estimate = est
        isEstimating = false
    }

    // Render diagnostic test pattern when in Test Patterns tab.
    LaunchedEffect(genMode, selectedProfile) {
        if (genMode != 1) return@LaunchedEffect
        isRenderingPattern = true
        val bmp = withContext(Dispatchers.Default) {
            val linear = selectedProfile.renderLinearImage(quietZoneWhite = true)
            BitmapBridge.toSrgbBitmap(linear)
        }
        patternBitmap = bmp
        isRenderingPattern = false
    }

    fun triggerGenerate() {
        val file = attachedFile
        val dataBytes = if (!useTextMode && file != null) {
            file.bytes ?: return
        } else {
            textInput.toByteArray(Charsets.UTF_8)
        }
        if (dataBytes.isEmpty()) return

        val effectiveName = if (!useTextMode && file != null) {
            file.filename
        } else {
            PayloadFileHelper.sanitizeFilename(noteFilename.ifBlank { "note.txt" })
        }
        val effectiveMime = if (!useTextMode && file != null) {
            file.mimeType
        } else {
            PayloadFileHelper.resolveMimeType(effectiveName, "")
        }
        val metadata = QuorumMetadata(mimeType = effectiveMime, filename = effectiveName)

        scope.launch {
            isGenerating = true
            generateError = null
            val res = withContext(Dispatchers.Default) {
                try {
                    val enc = QuorumCodec.encode(
                        data = dataBytes,
                        metadata = metadata,
                        options = QuorumCodec.MONITOR_CONSERVATIVE_OPTIONS
                    )
                    val bmp = BitmapBridge.toSrgbBitmap(enc.linearImage)
                    Result.success(enc to bmp)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            if (res.isSuccess) {
                val (enc, bmp) = res.getOrThrow()
                encodedResult = enc
                encodedBitmap = bmp
                encodedFilenameStem = "quorum_${effectiveName.substringBeforeLast('.').ifBlank { "code" }}"
            } else {
                generateError = res.exceptionOrNull()?.message ?: "Encoding failed"
            }
            isGenerating = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Generate Quorum Code",
            style = MaterialTheme.typography.titleLarge
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = genMode == 0,
                onClick = { genMode = 0 },
                label = { Text("Encode File / Text") }
            )
            FilterChip(
                selected = genMode == 1,
                onClick = { genMode = 1 },
                label = { Text("Test Patterns") }
            )
        }

        if (genMode == 0) {
            // Monitor smart default summary banner
            Text(
                text = "Monitor Reliable Preset · RGB-8 · HEX · LDPC 3/4 · Auto Deflate · Up to ${PayloadFileHelper.formatByteSize(QuorumCodec.MONITOR_MAX_CONTAINER_BYTES.toLong())} compressed",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Step 1: Content selection
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    enabled = !isGenerating,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (attachedFile != null && !useTextMode) "Change File" else "Attach File")
                }
                OutlinedButton(
                    onClick = { useTextMode = true },
                    enabled = !isGenerating,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Text Note")
                }
            }

            val file = attachedFile
            if (!useTextMode && file != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.filename,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${file.mimeType} · ${PayloadFileHelper.formatByteSize(file.rawSizeBytes)} (${file.rawSizeBytes} B)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { attachedFile = null },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Clear")
                        }
                    }
                }
            } else if (useTextMode) {
                OutlinedTextField(
                    value = noteFilename,
                    onValueChange = { noteFilename = it },
                    label = { Text("Filename (with extension, e.g. note.txt, page.html)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = {
                        noteFilename = "note.md"
                        textInput = SAMPLE_TEXT_BODY
                    }) {
                        Text("Sample Note")
                    }
                    OutlinedButton(onClick = {
                        noteFilename = "page.html"
                        textInput = SAMPLE_HTML_BODY
                    }) {
                        Text("Sample HTML")
                    }
                }
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    label = {
                        val byteLen = textInput.toByteArray(Charsets.UTF_8).size.toLong()
                        Text("Text / HTML Content (${PayloadFileHelper.formatByteSize(byteLen)})")
                    },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Attach any file (.jpg, .gif, .mp3, .docx, .pdf, .txt, etc.) or tap Text Note to check size and generate a Quorum code.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // Step 2: Pre-flight size & capacity feedback
            if (!useTextMode && file != null && file.exceededReadCap) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF3B181A))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Too large for a single Quorum code",
                            color = Color(0xFFFF8A80),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${file.filename} is ${PayloadFileHelper.formatByteSize(file.rawSizeBytes)}. Single handheld monitor codes support up to ${PayloadFileHelper.formatByteSize(QuorumCodec.MONITOR_MAX_CONTAINER_BYTES.toLong())} after compression.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                    }
                }
            } else if (isEstimating) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Text("Checking compressed size & grid fit...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                val est = estimate
                if (est != null) {
                    val containerBg = when (est.tier) {
                        CapacityTier.COMPACT -> Color(0xFF103028)
                        CapacityTier.COMFORTABLE -> Color(0xFF172B38)
                        CapacityTier.TOO_LARGE -> Color(0xFF3B181A)
                    }
                    val badgeColor = when (est.tier) {
                        CapacityTier.COMPACT -> Color(0xFF69F0AE)
                        CapacityTier.COMFORTABLE -> Color(0xFF80D8FF)
                        CapacityTier.TOO_LARGE -> Color(0xFFFF8A80)
                    }
                    val badgeTitle = when (est.tier) {
                        CapacityTier.COMPACT -> "Compact · Easy Handheld Scan"
                        CapacityTier.COMFORTABLE -> "Reliable Handheld · Ready"
                        CapacityTier.TOO_LARGE -> "Too large for a single Quorum code"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = containerBg)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = badgeTitle,
                                color = badgeColor,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall
                            )
                            val compTag = if (est.compressedOnWire && est.rawByteSize > 0) {
                                val savedPct = ((est.rawByteSize - est.containerByteSize) * 100.0 / est.rawByteSize).coerceAtLeast(0.0)
                                String.format("Deflate saved %.0f%%", savedPct)
                            } else {
                                "Stored raw (already compressed/binary)"
                            }
                            Text(
                                text = "Original: ${PayloadFileHelper.formatByteSize(est.rawByteSize.toLong())} -> QCF Wire: ${PayloadFileHelper.formatByteSize(est.containerByteSize.toLong())} ($compTag)",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White
                            )
                            val capFrac = (est.containerByteSize.toFloat() / est.maxContainerBytes.coerceAtLeast(1)).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { capFrac },
                                color = badgeColor,
                                modifier = Modifier.fillMaxWidth()
                            )
                            val estSpec = est.spec
                            if (est.fits && estSpec != null) {
                                val pct = (est.containerByteSize * 100.0 / est.maxContainerBytes.coerceAtLeast(1))
                                Text(
                                    text = String.format(
                                        "Required code: %d×%d HEX (%d anchors, %d LDPC blk) · %d×%d px PNG · %.0f%% of reliable monitor cap",
                                        estSpec.cols, estSpec.rows, estSpec.totalAnchors, est.fecBlockCount,
                                        est.imageWidthPx, est.imageHeightPx, pct
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFD0D8DC)
                                )
                            } else {
                                val overBytes = (est.containerByteSize - est.maxContainerBytes).toLong()
                                Text(
                                    text = "Compressed size ${PayloadFileHelper.formatByteSize(est.containerByteSize.toLong())} exceeds the ${PayloadFileHelper.formatByteSize(est.maxContainerBytes.toLong())} handheld monitor limit by ${PayloadFileHelper.formatByteSize(overBytes)}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFFCDD2)
                                )
                            }
                        }
                    }

                    Button(
                        onClick = ::triggerGenerate,
                        enabled = est.fits && !isGenerating,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Generating Quorum Code...")
                        } else {
                            Text("Generate Quorum Code")
                        }
                    }
                }
            }

            if (generateError != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Encode error: $generateError",
                        color = Color(0xFFFF5252),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Step 3: Generated Quorum code output + Save / Share actions
            val bmp = encodedBitmap
            val enc = encodedResult
            if (bmp != null && enc != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Ready · ${enc.spec.cols}×${enc.spec.rows} HEX · ${bmp.width}×${bmp.height} px",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(bmp.width.toFloat() / bmp.height.coerceAtLeast(1))
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Generated Quorum code",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val name = "${encodedFilenameStem}_${System.currentTimeMillis()}"
                                    val ok = BitmapBridge.savePngToGallery(
                                        context = context,
                                        bitmap = bmp,
                                        displayName = name
                                    )
                                    Toast.makeText(
                                        context,
                                        if (ok) "Saved PNG to Pictures/Quorum" else "Failed to save PNG",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Save to Gallery", fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    val ok = PayloadFileHelper.shareQuorumPng(context, bmp, encodedFilenameStem)
                                    if (!ok) {
                                        Toast.makeText(context, "Could not share PNG", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Share PNG", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        } else {
            // Diagnostic Test Patterns mode (preserved for engineering & print calibration)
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

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val spec = selectedProfile.spec
                    val modemName = selectedProfile.constellation?.name ?: selectedProfile.blockModem?.name ?: ""
                    Text(
                        text = "Medium: ${selectedProfile.medium} | Lattice: ${spec.type} ${spec.cols}×${spec.rows}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Modulation: $modemName | Anchors: ${spec.totalAnchors} (${spec.anchorCols}×${spec.anchorRows}) | Data cells: ${selectedProfile.dataCellCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = String.format(
                            "Raw payload: %.2f KB (%d bits) | Render pitch: %d px/cell | Seed: %d",
                            selectedProfile.rawBits / 8.0 / 1024.0,
                            selectedProfile.rawBits,
                            selectedProfile.renderPitchPx,
                            selectedProfile.seed
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(
                        patternBitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) } ?: 1.25f
                    )
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                val bmp = patternBitmap
                if (isRenderingPattern || bmp == null) {
                    CircularProgressIndicator()
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Test pattern",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None
                    )
                }
            }

            Button(
                onClick = {
                    val bmp = patternBitmap ?: return@Button
                    val ok = BitmapBridge.savePngToGallery(
                        context = context,
                        bitmap = bmp,
                        displayName = "quorum_${selectedProfile.id}"
                    )
                    Toast.makeText(
                        context,
                        if (ok) "Saved PNG to Pictures/Quorum" else "Failed to save PNG",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                enabled = patternBitmap != null && !isRenderingPattern,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save PNG to Gallery (${patternBitmap?.width ?: 0}×${patternBitmap?.height ?: 0})")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
