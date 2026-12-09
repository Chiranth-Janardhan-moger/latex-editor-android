package com.example.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.LruCache
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.CompileState
import com.example.ui.theme.BrandLavender
import com.example.ui.theme.BrandPurple
import com.example.ui.theme.ConsoleBackground
import com.example.ui.theme.ConsoleError
import com.example.ui.theme.ConsoleSuccess
import com.example.ui.theme.ConsoleText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

private val PdfCanvasBackground = Color(0xFF0D1117)
private val PdfCanvasTextPrimary = Color(0xFFF1F5F9)
private val PdfCanvasTextMuted = Color(0xFF94A3B8)

// Non-cancellable scope solely for closing ParcelFileDescriptor + PdfRenderer cleanly on DisposableEffect.onDispose
private val PdfCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal data class PdfFileKey(
    val path: String,
    val lastModified: Long,
    val length: Long
)

internal object PdfPageBitmapCache {
    private val maxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 4L)
        .toInt()
        .coerceIn(16 * 1024, 96 * 1024)

    private val lru = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun get(key: String): Bitmap? = lru.get(key)

    fun put(key: String, bitmap: Bitmap) {
        lru.put(key, bitmap)
    }

    fun clear() {
        lru.evictAll()
    }
}

internal class PdfDocumentSession(
    private val file: File,
    val key: PdfFileKey
) {
    private val renderMutex = Mutex()
    private val aspectRatioCache = ConcurrentHashMap<Int, Float>()

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var isClosed = false

    var pageCount: Int = 0
        private set

    suspend fun open(): Boolean = renderMutex.withLock {
        if (isClosed) return false
        if (renderer != null) return true
        return try {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val pdfRenderer = PdfRenderer(descriptor)
            pfd = descriptor
            renderer = pdfRenderer
            pageCount = pdfRenderer.pageCount
            true
        } catch (e: Exception) {
            Log.e("PdfDocumentSession", "Failed to open PDF: ${file.absolutePath}", e)
            closeInternal()
            false
        }
    }

    fun getCachedBitmap(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        return PdfPageBitmapCache.get(cacheKey(pageIndex, targetWidthPx))
    }

    fun getCachedAspectRatio(pageIndex: Int): Float? = aspectRatioCache[pageIndex]

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        val cacheId = cacheKey(pageIndex, targetWidthPx)
        PdfPageBitmapCache.get(cacheId)?.let { return it }

        return renderMutex.withLock {
            if (isClosed) return null
            PdfPageBitmapCache.get(cacheId)?.let { return it }

            val activeRenderer = renderer ?: return null
            if (pageIndex < 0 || pageIndex >= activeRenderer.pageCount) return null

            var page: PdfRenderer.Page? = null
            try {
                val startNs = System.nanoTime()
                page = activeRenderer.openPage(pageIndex)
                val aspect = page.width.toFloat() / page.height.toFloat().coerceAtLeast(1f)
                aspectRatioCache[pageIndex] = aspect

                val destWidth = targetWidthPx.coerceIn(240, 2200)
                val destHeight = (destWidth / aspect).roundToInt().coerceAtLeast(1)

                val bmp = Bitmap.createBitmap(destWidth, destHeight, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                PdfPageBitmapCache.put(cacheId, bmp)
                val renderMs = (System.nanoTime() - startNs) / 1_000_000L
                Log.i("LatexTiming", "renderPage page=$pageIndex size=${destWidth}x$destHeight renderMs=$renderMs")
                bmp
            } catch (e: Exception) {
                Log.e("PdfDocumentSession", "Failed rendering page $pageIndex", e)
                null
            } finally {
                try {
                    page?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    suspend fun close() {
        renderMutex.withLock {
            isClosed = true
            closeInternal()
        }
    }

    private fun closeInternal() {
        try {
            renderer?.close()
        } catch (_: Exception) {
        }
        try {
            pfd?.close()
        } catch (_: Exception) {
        }
        renderer = null
        pfd = null
    }

    internal fun cacheKey(pageIndex: Int, targetWidthPx: Int): String {
        return "${key.path}:${key.lastModified}:${key.length}:$pageIndex:$targetWidthPx"
    }
}

@Composable
fun PDFPreviewView(
    compileState: CompileState,
    compileStage: String,
    pdfFile: File?,
    compileLog: String,
    listState: LazyListState = rememberLazyListState(),
    onRetryCompile: () -> Unit,
    onSwitchToEdit: () -> Unit
) {
    var isLogExpanded by remember { mutableStateOf(false) }
    var logHeight by remember { mutableStateOf(160.dp) }
    val coroutineScope = rememberCoroutineScope()

    val pdfKey = remember(pdfFile, compileState) {
        if (compileState is CompileState.Success && pdfFile != null && pdfFile.exists()) {
            PdfFileKey(pdfFile.absolutePath, pdfFile.lastModified(), pdfFile.length())
        } else {
            null
        }
    }

    var session by remember(pdfKey) { mutableStateOf<PdfDocumentSession?>(null) }
    var pageCount by remember(pdfKey) { mutableStateOf(0) }
    var openFailed by remember(pdfKey) { mutableStateOf(false) }

    DisposableEffect(pdfKey) {
        val currentFile = pdfFile
        val currentKey = pdfKey
        var activeSession: PdfDocumentSession? = null
        val job = if (currentKey != null && currentFile != null) {
            val created = PdfDocumentSession(currentFile, currentKey)
            activeSession = created
            coroutineScope.launch(Dispatchers.IO) {
                val opened = created.open()
                if (!isActive) {
                    created.close()
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    if (opened && created.pageCount > 0) {
                        session = created
                        pageCount = created.pageCount
                        openFailed = false
                    } else {
                        openFailed = true
                    }
                }
            }
        } else {
            session = null
            pageCount = 0
            openFailed = false
            null
        }

        onDispose {
            job?.cancel()
            activeSession?.let { toClose ->
                PdfCleanupScope.launch {
                    toClose.close()
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PdfCanvasBackground)
            .clipToBounds()
    ) {
        val maxPanelHeight = (maxHeight - 96.dp).coerceAtLeast(140.dp)

        Crossfade(
            targetState = compileState,
            animationSpec = tween(durationMillis = 220),
            label = "CompileStateCrossfade",
            modifier = Modifier.fillMaxSize()
        ) { state ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                when (state) {
                    is CompileState.Idle -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Build,
                                contentDescription = null,
                                tint = BrandLavender,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Ready to Compile",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = PdfCanvasTextPrimary
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Tap the Compile button at the top to render your PDF.",
                                style = MaterialTheme.typography.bodyMedium.copy(color = PdfCanvasTextMuted),
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    is CompileState.Compiling -> {
                        CompilingStatusView(stage = compileStage)
                    }

                    is CompileState.Success -> {
                        val activeSession = session
                        if (activeSession != null && pageCount > 0) {
                            ZoomablePdfPageList(
                                session = activeSession,
                                pageCount = pageCount,
                                listState = listState
                            )
                        } else if (!openFailed && pdfFile != null && pdfFile.exists()) {
                            CircularProgressIndicator(color = BrandLavender)
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = ConsoleError,
                                    modifier = Modifier.size(56.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = if (openFailed) "Unable to Open PDF" else "PDF Not Generated",
                                    style = MaterialTheme.typography.titleMedium.copy(color = PdfCanvasTextPrimary)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                OutlinedButton(
                                    onClick = onRetryCompile,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandLavender),
                                    border = BorderStroke(1.dp, BrandLavender)
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }

                    is CompileState.Error -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = ConsoleError,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "LaTeX Compile Failed",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = PdfCanvasTextPrimary
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Open the compile log below to inspect the exact TeX error.",
                                style = MaterialTheme.typography.bodySmall.copy(color = PdfCanvasTextMuted),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp)
                            ) {
                                Button(
                                    onClick = onSwitchToEdit,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = BrandPurple)
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Edit Code", fontSize = 13.sp)
                                }
                                OutlinedButton(
                                    onClick = onRetryCompile,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandLavender),
                                    border = BorderStroke(1.dp, BrandLavender)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Retry", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingCompileLog(
            compileState = compileState,
            compileLog = compileLog,
            isExpanded = isLogExpanded,
            logHeight = logHeight.coerceIn(110.dp, maxPanelHeight),
            onToggleExpand = { isLogExpanded = !isLogExpanded },
            onResizeHeight = { deltaDp ->
                logHeight = (logHeight - deltaDp).coerceIn(110.dp, maxPanelHeight)
            },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
        )
    }
}

@Composable
private fun CompilingStatusView(stage: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "CompilingPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "CompilingCardAlpha"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(24.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(BrandPurple.copy(alpha = 0.18f * pulseAlpha))
        ) {
            CircularProgressIndicator(
                color = BrandLavender,
                strokeWidth = 3.dp,
                modifier = Modifier.size(40.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Compiling LaTeX Source...",
            style = MaterialTheme.typography.titleMedium.copy(
                color = PdfCanvasTextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        )
        Spacer(modifier = Modifier.height(6.dp))
        AnimatedContent(
            targetState = stage,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            label = "CompileStageText"
        ) { currentStage ->
            Text(
                text = currentStage,
                style = MaterialTheme.typography.bodySmall.copy(color = PdfCanvasTextMuted),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ZoomablePdfPageList(
    session: PdfDocumentSession,
    pageCount: Int,
    listState: LazyListState
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current

    var zoomScale by remember(session) { mutableFloatStateOf(1f) }
    var panOffset by remember(session) { mutableStateOf(Offset.Zero) }
    var useHiResZoom by remember(session) { mutableStateOf(false) }

    LaunchedEffect(zoomScale) {
        if (zoomScale > 1.55f) {
            delay(180L)
            useHiResZoom = true
        } else if (zoomScale <= 1.1f) {
            useHiResZoom = false
        }
    }

    val animatedScale by animateFloatAsState(
        targetValue = zoomScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "PdfZoomScale"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val baseWidthPx = (viewportWidthPx * 1.35f).roundToInt().coerceIn(480, 1800)
        val renderWidthPx = if (useHiResZoom) {
            (baseWidthPx * 1.6f).roundToInt().coerceIn(960, 2200)
        } else {
            baseWidthPx
        }

        fun applyPanWithScroll(delta: Offset, scale: Float) {
            val maxX = ((viewportWidthPx * (scale - 1f)) / 2f).coerceAtLeast(0f)
            val maxY = ((viewportHeightPx * (scale - 1f)) / 2f).coerceAtLeast(0f)
            val targetX = (panOffset.x + delta.x).coerceIn(-maxX, maxX)
            val rawY = panOffset.y + delta.y
            val clampedY = rawY.coerceIn(-maxY, maxY)
            val overflowY = rawY - clampedY
            panOffset = Offset(targetX, clampedY)
            if (overflowY != 0f) {
                coroutineScope.launch {
                    listState.scrollBy(-overflowY / scale)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(session) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoomScale > 1.15f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            } else {
                                zoomScale = 2f
                            }
                        }
                    )
                }
                .pointerInput(session) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val newScale = (zoomScale * zoomChange).coerceIn(1f, 3.5f)
                                zoomScale = newScale
                                if (newScale <= 1.01f) {
                                    panOffset = Offset.Zero
                                } else {
                                    applyPanWithScroll(panChange, newScale)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressedCount == 1 && zoomScale > 1.02f) {
                                val panChange = event.calculatePan()
                                if (panChange != Offset.Zero) {
                                    applyPanWithScroll(panChange, zoomScale)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = zoomScale <= 1.02f,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = animatedScale
                        scaleY = animatedScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            ) {
                items(
                    count = pageCount,
                    key = { index -> "${session.key.path}_${session.key.lastModified}_${session.key.length}_$index" }
                ) { index ->
                    PdfPageItem(
                        session = session,
                        pageIndex = index,
                        pageCount = pageCount,
                        targetWidthPx = renderWidthPx,
                        modifier = Modifier.fillMaxWidth()
                    )

                    LaunchedEffect(session, index, renderWidthPx) {
                        if (index + 1 < pageCount) {
                            withContext(Dispatchers.IO) {
                                session.renderPage(index + 1, renderWidthPx)
                            }
                        }
                    }
                }
            }

            val firstVisibleIndex by remember(listState) {
                derivedStateOf { listState.firstVisibleItemIndex }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                AnimatedVisibility(
                    visible = zoomScale > 1.05f,
                    enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.85f),
                    exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.85f)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1E293B).copy(alpha = 0.92f))
                            .border(1.dp, BrandLavender.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .clickable {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "${"%.1f".format(zoomScale)}x",
                            style = TextStyle(
                                color = BrandLavender,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFFFEF7FF).copy(alpha = 0.94f))
                        .border(0.75.dp, Color(0xFFD0BCFF), RoundedCornerShape(20.dp))
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "PAGE ${firstVisibleIndex + 1}/$pageCount",
                        style = TextStyle(
                            color = Color(0xFF4F378B),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfPageItem(
    session: PdfDocumentSession,
    pageIndex: Int,
    pageCount: Int,
    targetWidthPx: Int,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(session, pageIndex) {
        mutableStateOf(session.getCachedBitmap(pageIndex, targetWidthPx))
    }
    var renderError by remember(session, pageIndex) { mutableStateOf(false) }

    LaunchedEffect(session, pageIndex, targetWidthPx) {
        renderError = false
        val cached = session.getCachedBitmap(pageIndex, targetWidthPx)
        if (cached != null) {
            bitmap = cached
        } else {
            val rendered = withContext(Dispatchers.IO) {
                session.renderPage(pageIndex, targetWidthPx)
            }
            if (rendered != null) {
                bitmap = rendered
            } else if (bitmap == null) {
                renderError = true
            }
        }
    }

    val imageAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "PdfPageFadeIn"
    )

    val aspectRatio = bitmap?.let {
        it.width.toFloat() / it.height.toFloat().coerceAtLeast(1f)
    } ?: session.getCachedAspectRatio(pageIndex) ?: 0.707f

    Surface(
        modifier = modifier.aspectRatio(aspectRatio),
        shape = RoundedCornerShape(4.dp),
        color = if (bitmap != null) Color.White else Color(0xFF161B22),
        shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, Color(0xFF30363D))
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1} of $pageCount",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(imageAlpha)
                )
            } else if (renderError) {
                Text(
                    text = "Error rendering page ${pageIndex + 1}",
                    color = ConsoleError,
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                CircularProgressIndicator(
                    color = BrandLavender,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
fun FloatingCompileLog(
    compileState: CompileState,
    compileLog: String,
    isExpanded: Boolean,
    logHeight: Dp,
    onToggleExpand: () -> Unit,
    onResizeHeight: (Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val logScrollState = rememberScrollState()

    LaunchedEffect(compileLog, isExpanded) {
        if (isExpanded && logScrollState.maxValue > 0) {
            logScrollState.animateScrollTo(logScrollState.maxValue)
        }
    }

    val targetIndicatorColor = when (compileState) {
        is CompileState.Idle -> Color(0xFF94A3B8)
        is CompileState.Compiling -> Color(0xFFFFB74D)
        is CompileState.Success -> ConsoleSuccess
        is CompileState.Error -> ConsoleError
    }
    val indicatorColor by animateColorAsState(
        targetValue = targetIndicatorColor,
        animationSpec = tween(220),
        label = "LogIndicatorColor"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "StatusDotPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "DotAlpha"
    )
    val activeDotAlpha = if (compileState is CompileState.Compiling) pulseAlpha else 1f

    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 0f else 180f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "ChevronRotation"
    )

    Surface(
        modifier = modifier
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
            .then(
                if (isExpanded) {
                    Modifier
                        .fillMaxWidth()
                        .height(logHeight)
                } else {
                    Modifier
                        .wrapContentWidth()
                        .height(42.dp)
                }
            ),
        shape = if (isExpanded) RoundedCornerShape(16.dp) else RoundedCornerShape(21.dp),
        color = ConsoleBackground.copy(alpha = 0.96f),
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        if (isExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .pointerInput(Unit) {
                            detectVerticalDragGestures { change, dragAmount ->
                                change.consume()
                                with(density) {
                                    onResizeHeight(dragAmount.toDp())
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.Gray.copy(alpha = 0.55f))
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleExpand)
                        .padding(vertical = 4.dp, horizontal = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .alpha(activeDotAlpha)
                            .clip(CircleShape)
                            .background(indicatorColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "COMPILE LOG",
                        style = TextStyle(
                            color = Color(0xFFE6E1E5),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy Compile Log",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                clipboard.setText(AnnotatedString(compileLog))
                                Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
                            }
                            .padding(4.dp)
                            .size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Collapse Log",
                        tint = Color(0xFFE6E1E5),
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(chevronRotation)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(logScrollState)
                ) {
                    SelectionContainer {
                        Text(
                            text = compileLog,
                            style = TextStyle(
                                color = when (compileState) {
                                    is CompileState.Error -> ConsoleError
                                    is CompileState.Success -> ConsoleSuccess
                                    else -> ConsoleText
                                },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp
                            )
                        )
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Code,
                    contentDescription = "Open Compile Log",
                    tint = Color(0xFFE6E1E5),
                    modifier = Modifier.size(20.dp)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-4).dp)
                        .size(8.dp)
                        .alpha(activeDotAlpha)
                        .clip(CircleShape)
                        .background(indicatorColor)
                        .border(1.dp, ConsoleBackground, CircleShape)
                )
            }
        }
    }
}
