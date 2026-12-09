package com.example

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.CodeEditorView
import com.example.ui.PDFPreviewView
import com.example.ui.theme.BrandBackground
import com.example.ui.theme.BrandGroupedSurface
import com.example.ui.theme.BrandHairline
import com.example.ui.theme.BrandLavender
import com.example.ui.theme.BrandMutedText
import com.example.ui.theme.BrandPurple
import com.example.ui.theme.BrandSurfaceCard
import com.example.ui.theme.BrandText
import com.example.ui.theme.ConsoleSuccess
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import java.io.File

class MainActivity : ComponentActivity() {

    private val latexViewModel: LatexViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MyApplicationTheme(darkTheme = false) {
                val context = LocalContext.current

                LaunchedEffect(Unit) {
                    latexViewModel.initializeOnce(context, intent?.data)
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    LatexAppScreen(viewModel = latexViewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { uri ->
            latexViewModel.loadFromUri(this, uri)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LatexAppScreen(viewModel: LatexViewModel) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val currentUri by viewModel.currentUri.collectAsState()
    val fileName by viewModel.fileName.collectAsState()
    val isDirty by viewModel.isDirty.collectAsState()
    val isEditing by viewModel.isEditing.collectAsState()
    val compileState by viewModel.compileState.collectAsState()
    val compileMode by viewModel.compileMode.collectAsState()
    val compileStage by viewModel.compileStage.collectAsState()
    val pdfFile by viewModel.pdfFile.collectAsState()

    val editorScrollState = rememberScrollState()
    val previewListState = rememberLazyListState()

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.loadFromUri(context, it) }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/x-tex")
    ) { uri ->
        uri?.let {
            viewModel.saveAsUri(
                context = context,
                destinationUri = it,
                onSuccess = { Toast.makeText(context, "Saved successfully!", Toast.LENGTH_SHORT).show() },
                onFailure = { err -> Toast.makeText(context, err, Toast.LENGTH_LONG).show() }
            )
        }
    }

    val exportPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        uri?.let {
            viewModel.exportPdfToUri(
                context = context,
                destinationUri = it,
                onSuccess = { Toast.makeText(context, "PDF saved successfully!", Toast.LENGTH_SHORT).show() },
                onFailure = { err -> Toast.makeText(context, err, Toast.LENGTH_LONG).show() }
            )
        }
    }

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showTemplatesSheet by remember { mutableStateOf(false) }
    var isMenuExpanded by remember { mutableStateOf(false) }
    var pendingDiscardAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun confirmIfClean(action: () -> Unit) {
        if (isDirty) {
            pendingDiscardAction = action
        } else {
            action()
        }
    }

    pendingDiscardAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingDiscardAction = null },
            title = {
                Text(
                    "Unsaved Changes",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = BrandText
                    )
                )
            },
            text = {
                Text(
                    "You have unsaved edits in $fileName. Discard them and continue?",
                    style = MaterialTheme.typography.bodyMedium.copy(color = BrandMutedText)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDiscardAction = null
                        action()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandPurple)
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDiscardAction = null }) {
                    Text("Keep Editing", color = BrandPurple)
                }
            },
            containerColor = BrandSurfaceCard
        )
    }

    if (showSettingsSheet) {
        CompileModeSheet(
            currentMode = compileMode,
            onSelectMode = { mode ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.setCompileMode(mode)
            },
            onDismiss = { showSettingsSheet = false }
        )
    }

    if (showTemplatesSheet) {
        TemplatePickerSheet(
            templates = LatexViewModel.BUILT_IN_TEMPLATES,
            onSelectTemplate = { template ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                showTemplatesSheet = false
                viewModel.applyTemplate(context, template, autoCompile = true)
            },
            onDismiss = { showTemplatesSheet = false }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isSplitPane = maxWidth >= 840.dp

        LaunchedEffect(isSplitPane) {
            if (isSplitPane) {
                viewModel.latexContent
                    .drop(1)
                    .collectLatest {
                        delay(900L)
                        viewModel.compileLatex(context)
                    }
            }
        }

        Scaffold(
            containerColor = BrandBackground,
            topBar = {
                Column(modifier = Modifier.background(BrandBackground)) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = BrandBackground,
                            titleContentColor = BrandText
                        ),
                        title = {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                LatexLogo()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = fileName,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = BrandMutedText,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isDirty) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFF59E0B))
                                        )
                                    }
                                }
                            }
                        },
                        actions = {
                            // Apple-style compact engine pill
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = BrandGroupedSurface,
                                border = BorderStroke(0.75.dp, BrandHairline),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showSettingsSheet = true
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when (compileState) {
                                                    is CompileState.Success -> ConsoleSuccess
                                                    is CompileState.Compiling -> Color(0xFFF59E0B)
                                                    is CompileState.Error -> Color(0xFFEF4444)
                                                    is CompileState.Idle -> BrandMutedText
                                                }
                                            )
                                    )
                                    Text(
                                        text = compileMode.name,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = BrandText,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 10.sp
                                        )
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Tactile M3 Run Pill
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = BrandPurple,
                                shadowElevation = 1.dp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        keyboardController?.hide()
                                        viewModel.compileLatex(context, force = true)
                                        if (!isSplitPane) {
                                            viewModel.setEditing(false)
                                        }
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                ) {
                                    if (compileState is CompileState.Compiling) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Compile LaTeX",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = "Run",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = Color.White,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    )
                                }
                            }

                            Box {
                                IconButton(onClick = { isMenuExpanded = true }) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "More Options",
                                        tint = BrandMutedText
                                    )
                                }
                                DropdownMenu(
                                    expanded = isMenuExpanded,
                                    onDismissRequest = { isMenuExpanded = false },
                                    shape = RoundedCornerShape(16.dp),
                                    containerColor = BrandSurfaceCard
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("New Document") },
                                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            confirmIfClean { viewModel.createNewDocument() }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Templates") },
                                        leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            confirmIfClean { showTemplatesSheet = true }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Open File") },
                                        leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            confirmIfClean {
                                                openDocumentLauncher.launch(arrayOf("text/*", "application/octet-stream"))
                                            }
                                        }
                                    )
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = BrandHairline,
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Save") },
                                        leadingIcon = { Icon(Icons.Default.Save, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            if (currentUri != null) {
                                                viewModel.saveEdits(
                                                    context = context,
                                                    onSuccess = { Toast.makeText(context, "Changes saved!", Toast.LENGTH_SHORT).show() },
                                                    onFailure = { err -> Toast.makeText(context, err, Toast.LENGTH_LONG).show() }
                                                )
                                            } else {
                                                createDocumentLauncher.launch(fileName)
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Save As...") },
                                        leadingIcon = {
                                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, tint = BrandPurple)
                                        },
                                        onClick = {
                                            isMenuExpanded = false
                                            createDocumentLauncher.launch(fileName)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export PDF...") },
                                        leadingIcon = { Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            val pdfFileVal = viewModel.pdfFile.value
                                            if (pdfFileVal != null && pdfFileVal.exists()) {
                                                val initialName = if (fileName.contains(".")) {
                                                    fileName.substringBeforeLast(".") + ".pdf"
                                                } else {
                                                    "$fileName.pdf"
                                                }
                                                exportPdfLauncher.launch(initialName)
                                            } else {
                                                Toast.makeText(
                                                    context,
                                                    "Please compile the document first to generate a PDF.",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    )
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = BrandHairline,
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Compiler Settings") },
                                        leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null, tint = BrandPurple) },
                                        onClick = {
                                            isMenuExpanded = false
                                            showSettingsSheet = true
                                        }
                                    )
                                }
                            }
                        }
                    )

                    // Apple-style Segmented Mode Bar (Code | Preview) on compact screens
                    if (!isSplitPane) {
                        SegmentedModeBar(
                            isEditing = isEditing,
                            onSelectEditing = { targetEditing ->
                                if (targetEditing != isEditing) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (!targetEditing) {
                                        keyboardController?.hide()
                                        viewModel.compileLatex(context, force = false)
                                    }
                                    viewModel.setEditing(targetEditing)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 10.dp)
                        )
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = BrandHairline)

                    AnimatedVisibility(
                        visible = compileState is CompileState.Compiling,
                        enter = fadeIn(tween(150)) + expandVertically(),
                        exit = fadeOut(tween(150)) + shrinkVertically()
                    ) {
                        LinearProgressIndicator(
                            color = BrandPurple,
                            trackColor = BrandLavender,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp)
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .background(BrandBackground)
            ) {
                if (isSplitPane) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            EditorPane(viewModel = viewModel, editorScrollState = editorScrollState)
                        }
                        VerticalDivider(
                            thickness = 1.dp,
                            color = Color(0xFF1E293B),
                            modifier = Modifier.fillMaxHeight()
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            PreviewPane(
                                viewModel = viewModel,
                                compileState = compileState,
                                compileStage = compileStage,
                                pdfFile = pdfFile,
                                previewListState = previewListState,
                                onRetryCompile = { viewModel.compileLatex(context, force = true) },
                                onSwitchToEdit = { }
                            )
                        }
                    }
                } else {
                    CompactEditorPreviewContainer(
                        isEditing = isEditing,
                        editorContent = {
                            EditorPane(viewModel = viewModel, editorScrollState = editorScrollState)
                        },
                        previewContent = {
                            PreviewPane(
                                viewModel = viewModel,
                                compileState = compileState,
                                compileStage = compileStage,
                                pdfFile = pdfFile,
                                previewListState = previewListState,
                                onRetryCompile = { viewModel.compileLatex(context, force = true) },
                                onSwitchToEdit = { viewModel.setEditing(true) }
                            )
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactEditorPreviewContainer(
    isEditing: Boolean,
    editorContent: @Composable () -> Unit,
    previewContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val slideDistancePx = with(density) { 24.dp.toPx() }

    LaunchedEffect(isEditing) {
        if (!isEditing) {
            focusManager.clearFocus()
        }
    }

    val editorProgress by animateFloatAsState(
        targetValue = if (isEditing) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "EditorPreviewProgress"
    )

    Box(modifier = modifier.clipToBounds()) {
        PaneLayer(
            isActive = !isEditing,
            alphaProvider = { 1f - editorProgress },
            translationXProvider = { editorProgress * slideDistancePx },
            zIndex = if (!isEditing) 1f else 0f,
            content = previewContent
        )
        PaneLayer(
            isActive = isEditing,
            alphaProvider = { editorProgress },
            translationXProvider = { -(1f - editorProgress) * slideDistancePx },
            zIndex = if (isEditing) 1f else 0f,
            content = editorContent
        )
    }
}

@Composable
private fun PaneLayer(
    isActive: Boolean,
    alphaProvider: () -> Float,
    translationXProvider: () -> Float,
    zIndex: Float,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(zIndex)
            .graphicsLayer {
                alpha = alphaProvider()
                translationX = translationXProvider()
            }
            .focusProperties { canFocus = isActive }
            .then(
                if (!isActive) {
                    Modifier
                        .clearAndSetSemantics {}
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                } else {
                    Modifier
                }
            )
    ) {
        content()
    }
}

@Composable
private fun SegmentedModeBar(
    isEditing: Boolean,
    onSelectEditing: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(BrandGroupedSurface)
            .padding(3.dp)
    ) {
        val segmentWidth = maxWidth / 2
        val segmentWidthPx = with(LocalDensity.current) { segmentWidth.toPx() }
        val thumbFraction by animateFloatAsState(
            targetValue = if (isEditing) 0f else 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium
            ),
            label = "SegmentedThumbFraction"
        )

        Surface(
            shape = RoundedCornerShape(9.dp),
            color = BrandSurfaceCard,
            shadowElevation = 2.dp,
            modifier = Modifier
                .graphicsLayer { translationX = thumbFraction * segmentWidthPx }
                .width(segmentWidth)
                .fillMaxHeight()
        ) {}

        Row(modifier = Modifier.fillMaxSize()) {
            SegmentedTab(
                label = "Code",
                icon = Icons.Default.Code,
                selected = isEditing,
                onClick = { onSelectEditing(true) },
                modifier = Modifier.weight(1f)
            )
            SegmentedTab(
                label = "Preview",
                icon = Icons.Default.Visibility,
                selected = !isEditing,
                onClick = { onSelectEditing(false) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SegmentedTab(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentColor by animateColorAsState(
        targetValue = if (selected) BrandPurple else BrandMutedText,
        animationSpec = tween(160),
        label = "SegmentedTabColor"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                color = contentColor,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 13.sp
            )
        )
    }
}

@Composable
private fun EditorPane(
    viewModel: LatexViewModel,
    editorScrollState: ScrollState
) {
    val editorValue by viewModel.editorTextFieldValue.collectAsState()
    val canUndo by viewModel.canUndo.collectAsState()
    val canRedo by viewModel.canRedo.collectAsState()
    val onValueChange = remember(viewModel) { { value: androidx.compose.ui.text.input.TextFieldValue -> viewModel.onEditorValueChange(value) } }
    val onUndo = remember(viewModel) { { viewModel.performUndo() } }
    val onRedo = remember(viewModel) { { viewModel.performRedo() } }
    CodeEditorView(
        textFieldValue = editorValue,
        canUndo = canUndo,
        canRedo = canRedo,
        editorScrollState = editorScrollState,
        onValueChange = onValueChange,
        onUndo = onUndo,
        onRedo = onRedo
    )
}

@Composable
private fun PreviewPane(
    viewModel: LatexViewModel,
    compileState: CompileState,
    compileStage: String,
    pdfFile: File?,
    previewListState: LazyListState,
    onRetryCompile: () -> Unit,
    onSwitchToEdit: () -> Unit
) {
    val compileLog by viewModel.compileLog.collectAsState()
    PDFPreviewView(
        compileState = compileState,
        compileStage = compileStage,
        pdfFile = pdfFile,
        compileLog = compileLog,
        listState = previewListState,
        onRetryCompile = onRetryCompile,
        onSwitchToEdit = onSwitchToEdit
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompileModeSheet(
    currentMode: CompileMode,
    onSelectMode: (CompileMode) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BrandBackground,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            Text(
                text = "Compiler Engine",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = BrandText
                )
            )
            Text(
                text = "Choose how LaTeX documents are compiled to PDF.",
                style = MaterialTheme.typography.bodyMedium.copy(color = BrandMutedText)
            )
            Spacer(modifier = Modifier.height(4.dp))

            listOf(
                Triple(CompileMode.AUTO, "Auto (Hybrid)", "Races fast cloud compilers first and falls back to local Tectonic offline."),
                Triple(CompileMode.ONLINE, "Online", "Always compile via remote TeX Live / latexonline servers."),
                Triple(CompileMode.OFFLINE, "Offline", "Compile locally on-device using Tectonic with cached packages.")
            ).forEach { (mode, name, desc) ->
                val selected = currentMode == mode
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = BrandSurfaceCard,
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 0.75.dp,
                        color = if (selected) BrandPurple else BrandHairline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            onSelectMode(mode)
                            onDismiss()
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = BrandText
                                )
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.bodySmall.copy(color = BrandMutedText)
                            )
                        }
                        if (selected) {
                            Spacer(modifier = Modifier.width(10.dp))
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Selected",
                                tint = BrandPurple,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplatePickerSheet(
    templates: List<LatexTemplate>,
    onSelectTemplate: (LatexTemplate) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BrandBackground,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            Text(
                text = "Starter Templates",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = BrandText
                )
            )
            Text(
                text = "Start with a clean, ready-to-compile LaTeX layout.",
                style = MaterialTheme.typography.bodyMedium.copy(color = BrandMutedText)
            )
            Spacer(modifier = Modifier.height(4.dp))

            templates.forEach { template ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = BrandSurfaceCard,
                    border = BorderStroke(0.75.dp, BrandHairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSelectTemplate(template) }
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = template.title,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = BrandText
                            )
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = template.subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(color = BrandMutedText)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LatexLogo(modifier: Modifier = Modifier, color: Color = BrandPurple) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "L",
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                fontSize = 20.sp
            )
        )
        Text(
            text = "A",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                fontSize = 13.sp
            ),
            modifier = Modifier.offset(x = (-1.5).dp, y = (-4).dp)
        )
        Text(
            text = "T",
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                fontSize = 20.sp
            ),
            modifier = Modifier.offset(x = (-3).dp)
        )
        Text(
            text = "E",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                fontSize = 13.sp
            ),
            modifier = Modifier.offset(x = (-4.5).dp, y = 3.dp)
        )
        Text(
            text = "X",
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.ExtraBold,
                color = color,
                fontSize = 20.sp
            ),
            modifier = Modifier.offset(x = (-5.5).dp)
        )
    }
}
