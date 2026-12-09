package com.example.ui

import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.BrandLavender
import kotlin.math.max

private val EditorBackground = Color(0xFF0F172A)
private val EditorGutterBackground = Color(0xFF020617)
private val EditorDivider = Color(0xFF1E293B)
private val EditorActiveLine = Color(0xFF1E293B).copy(alpha = 0.55f)
private val EditorLineNumber = Color(0xFF64748B)
private val EditorActiveLineNumber = Color(0xFFC4B5FD)
private val EditorTextColor = Color(0xFFF8FAFC)
private val EditorAccessoryBackground = Color(0xFF0B1120)
private val EditorChipBackground = Color(0xFF1E293B)

internal data class LatexSnippet(
    val label: String,
    val insertText: String,
    val cursorOffsetFromEnd: Int = 0
)

private val QuickLatexSnippets = listOf(
    LatexSnippet("\\", "\\"),
    LatexSnippet("{ }", "{}", cursorOffsetFromEnd = 1),
    LatexSnippet("$ $", "$$", cursorOffsetFromEnd = 1),
    LatexSnippet("[ ]", "[]", cursorOffsetFromEnd = 1),
    LatexSnippet("_", "_"),
    LatexSnippet("^", "^"),
    LatexSnippet("&", "& "),
    LatexSnippet("%", "% "),
    LatexSnippet("\\frac", "\\frac{}{}", cursorOffsetFromEnd = 3),
    LatexSnippet("\\sqrt", "\\sqrt{}", cursorOffsetFromEnd = 1),
    LatexSnippet("\\sum", "\\sum_{i=1}^{n} "),
    LatexSnippet("\\int", "\\int_{a}^{b} "),
    LatexSnippet("\\begin", "\\begin{equation}\n    \n\\end{equation}", cursorOffsetFromEnd = 15),
    LatexSnippet("\\section", "\\section{}", cursorOffsetFromEnd = 1),
    LatexSnippet("\\textbf", "\\textbf{}", cursorOffsetFromEnd = 1),
    LatexSnippet("\\newpage", "\\newpage\n"),
    LatexSnippet("\\alpha", "\\alpha"),
    LatexSnippet("\\beta", "\\beta"),
    LatexSnippet("\\theta", "\\theta")
)

internal fun applySnippetToValue(current: TextFieldValue, insertText: String, cursorOffsetFromEnd: Int): TextFieldValue {
    val currentText = current.text
    val start = current.selection.min.coerceIn(0, currentText.length)
    val end = current.selection.max.coerceIn(0, currentText.length)
    val updatedText = buildString(currentText.length + insertText.length) {
        append(currentText, 0, start)
        append(insertText)
        append(currentText, end, currentText.length)
    }
    val newCursor = (start + insertText.length - cursorOffsetFromEnd).coerceIn(0, updatedText.length)
    return TextFieldValue(text = updatedText, selection = TextRange(newCursor))
}

@Composable
fun CodeEditorView(
    textFieldValue: TextFieldValue,
    canUndo: Boolean,
    canRedo: Boolean,
    editorScrollState: ScrollState = rememberScrollState(),
    onValueChange: (TextFieldValue) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit
) {
    val logicalLineStarts = remember(textFieldValue.text) {
        computeLogicalLineStarts(textFieldValue.text)
    }

    val syntaxTransformation = remember {
        LatexSyntaxTransformation(
            commandColor = Color(0xFF818CF8),
            bracketColor = Color(0xFFF59E0B),
            commentColor = Color(0xFF64748B),
            mathColor = Color(0xFF34D399)
        )
    }

    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val textMeasurer = rememberTextMeasurer()
    val lineNumberCache = remember { LruCache<Int, TextLayoutResult>(256) }

    val gutterWidth = remember(logicalLineStarts.size) {
        val digits = logicalLineStarts.size.toString().length.coerceAtLeast(2)
        (16 + digits * 9).dp.coerceAtLeast(42.dp)
    }

    val topPaddingDp = 12.dp
    val topPaddingPx = with(density) { topPaddingDp.toPx() }
    val editorFocusRequester = remember { FocusRequester() }
    val editorInteractionSource = remember { MutableInteractionSource() }

    val baseNumberStyle = remember {
        TextStyle(
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
    }

    val editorTextStyle = remember {
        TextStyle(
            color = EditorTextColor,
            fontSize = 13.5.sp,
            fontFamily = FontFamily.Monospace,
            lineHeight = 20.sp
        )
    }
    val editorCursorBrush = remember { SolidColor(BrandLavender) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EditorBackground)
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(gutterWidth)
                    .background(EditorGutterBackground)
                    .clipToBounds()
            ) {
                val layout = textLayoutResult ?: return@Canvas
                val scrollY = editorScrollState.value.toFloat()
                val textLen = layout.layoutInput.text.length
                val cursorOffset = textFieldValue.selection.start.coerceIn(0, textLen)
                val activeLogicalLine = findLogicalLineIndex(logicalLineStarts, cursorOffset)

                val visibleTopContent = (scrollY - topPaddingPx).coerceAtLeast(0f)
                val visibleBottomContent = (scrollY + size.height - topPaddingPx).coerceAtLeast(0f)
                val firstVisualLine = layout.getLineForVerticalPosition(visibleTopContent)
                val lastVisualLine = layout.getLineForVerticalPosition(visibleBottomContent)

                val minCharOffset = layout.getLineStart(firstVisualLine)
                val maxCharOffset = layout.getLineEnd(lastVisualLine)

                val firstLogicalLine =
                    (findLogicalLineIndex(logicalLineStarts, minCharOffset) - 1).coerceAtLeast(0)
                val lastLogicalLine = findLogicalLineIndex(logicalLineStarts, maxCharOffset)

                for (lineIdx in firstLogicalLine..lastLogicalLine) {
                    val lineStartChar = logicalLineStarts[lineIdx].coerceIn(0, textLen)
                    val visualLine = layout.getLineForOffset(lineStartChar)
                    val maxVisualLine = (layout.lineCount - 1).coerceAtLeast(visualLine)
                    val endVisualLine = if (lineIdx + 1 < logicalLineStarts.size) {
                        val nextStartChar = logicalLineStarts[lineIdx + 1].coerceIn(0, textLen)
                        (layout.getLineForOffset(nextStartChar) - 1).coerceIn(visualLine, maxVisualLine)
                    } else {
                        maxVisualLine
                    }
                    val lineTop = layout.getLineTop(visualLine) + topPaddingPx - scrollY
                    val lineBottom = layout.getLineBottom(visualLine) + topPaddingPx - scrollY
                    val wrappedBottom = layout.getLineBottom(endVisualLine) + topPaddingPx - scrollY
                    val isActive = lineIdx == activeLogicalLine

                    if (isActive) {
                        drawRect(
                            color = EditorActiveLine,
                            topLeft = Offset(0f, lineTop),
                            size = Size(size.width, wrappedBottom - lineTop)
                        )
                    }

                    val cacheKey = (lineIdx shl 1) or (if (isActive) 1 else 0)
                    val measured = lineNumberCache.get(cacheKey) ?: textMeasurer.measure(
                        text = (lineIdx + 1).toString(),
                        style = baseNumberStyle.copy(
                            color = if (isActive) EditorActiveLineNumber else EditorLineNumber,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal
                        )
                    ).also { lineNumberCache.put(cacheKey, it) }

                    val textX = (size.width - measured.size.width - 8.dp.toPx()).coerceAtLeast(2f)
                    val textY = lineTop + ((lineBottom - lineTop - measured.size.height) / 2f)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(textX, textY)
                    )
                }
            }

            VerticalDivider(
                thickness = 1.dp,
                color = EditorDivider,
                modifier = Modifier.fillMaxHeight()
            )

            Box(
                contentAlignment = Alignment.TopStart,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(editorScrollState)
                    .clickable(
                        interactionSource = editorInteractionSource,
                        indication = null
                    ) {
                        editorFocusRequester.requestFocus()
                        keyboardController?.show()
                        val end = textFieldValue.text.length
                        if (textFieldValue.selection.start != end || !textFieldValue.selection.collapsed) {
                            onValueChange(textFieldValue.copy(selection = TextRange(end)))
                        }
                    }
                    .padding(vertical = topPaddingDp, horizontal = 10.dp)
            ) {
                BasicTextField(
                    value = textFieldValue,
                    onValueChange = onValueChange,
                    textStyle = editorTextStyle,
                    cursorBrush = editorCursorBrush,
                    visualTransformation = syntaxTransformation,
                    onTextLayout = { textLayoutResult = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(editorFocusRequester)
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = EditorDivider)

        Surface(
            color = EditorAccessoryBackground,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize()
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUndo()
                    },
                    enabled = canUndo,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Undo",
                        tint = if (canUndo) BrandLavender else Color(0xFF475569),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onRedo()
                    },
                    enabled = canRedo,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "Redo",
                        tint = if (canRedo) BrandLavender else Color(0xFF475569),
                        modifier = Modifier.size(18.dp)
                    )
                }

                VerticalDivider(
                    thickness = 1.dp,
                    color = EditorDivider,
                    modifier = Modifier
                        .height(24.dp)
                        .padding(horizontal = 2.dp)
                )

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    items(QuickLatexSnippets, key = { it.label }) { snippet ->
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(EditorChipBackground)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onValueChange(
                                        applySnippetToValue(
                                            current = textFieldValue,
                                            insertText = snippet.insertText,
                                            cursorOffsetFromEnd = snippet.cursorOffsetFromEnd
                                        )
                                    )
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = snippet.label,
                                style = TextStyle(
                                    color = EditorTextColor,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                }

                VerticalDivider(
                    thickness = 1.dp,
                    color = EditorDivider,
                    modifier = Modifier
                        .height(24.dp)
                        .padding(horizontal = 2.dp)
                )

                IconButton(
                    onClick = {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardHide,
                        contentDescription = "Hide Keyboard",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

internal fun computeLogicalLineStarts(text: String): IntArray {
    val list = ArrayList<Int>(max(16, text.length / 32))
    list.add(0)
    var i = 0
    while (i < text.length) {
        if (text[i] == '\n') {
            list.add(i + 1)
        }
        i++
    }
    return list.toIntArray()
}

internal fun findLogicalLineIndex(starts: IntArray, charOffset: Int): Int {
    var low = 0
    var high = starts.lastIndex
    while (low <= high) {
        val mid = (low + high) ushr 1
        val midVal = starts[mid]
        if (midVal <= charOffset) {
            if (mid == starts.lastIndex || starts[mid + 1] > charOffset) {
                return mid
            }
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return 0
}

class LatexSyntaxTransformation(
    private val commandColor: Color,
    private val bracketColor: Color,
    private val commentColor: Color,
    private val mathColor: Color
) : VisualTransformation {

    private var lastRawText: String? = null
    private var lastAnnotated: AnnotatedString? = null

    private val commandStyle = SpanStyle(color = commandColor)
    private val bracketStyle = SpanStyle(color = bracketColor, fontWeight = FontWeight.Bold)
    private val commentStyle = SpanStyle(color = commentColor)
    private val mathStyle = SpanStyle(color = mathColor)

    override fun filter(text: AnnotatedString): TransformedText {
        val rawText = text.text
        val cachedAnnotated = if (rawText == lastRawText) lastAnnotated else null
        if (cachedAnnotated != null) {
            return TransformedText(cachedAnnotated, OffsetMapping.Identity)
        }

        if (rawText.length > 150_000) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val builder = AnnotatedString.Builder(text)
        var i = 0
        while (i < rawText.length) {
            val ch = rawText[i]
            when {
                ch == '%' -> {
                    val lineEnd = rawText.indexOf('\n', i)
                    val end = if (lineEnd != -1) lineEnd else rawText.length
                    builder.addStyle(commentStyle, i, end)
                    i = end
                }
                ch == '\\' -> {
                    val start = i
                    i++
                    if (i < rawText.length && !rawText[i].isLetter()) {
                        i++
                    } else {
                        while (i < rawText.length && rawText[i].isLetter()) {
                            i++
                        }
                    }
                    builder.addStyle(commandStyle, start, i)
                }
                ch == '{' || ch == '}' || ch == '[' || ch == ']' -> {
                    builder.addStyle(bracketStyle, i, i + 1)
                    i++
                }
                ch == '$' -> {
                    val end = if (i + 1 < rawText.length && rawText[i + 1] == '$') i + 2 else i + 1
                    builder.addStyle(mathStyle, i, end)
                    i = end
                }
                else -> i++
            }
        }

        val highlighted = builder.toAnnotatedString()
        lastRawText = rawText
        lastAnnotated = highlighted
        return TransformedText(highlighted, OffsetMapping.Identity)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LatexSyntaxTransformation) return false
        return commandColor == other.commandColor &&
            bracketColor == other.bracketColor &&
            commentColor == other.commentColor &&
            mathColor == other.mathColor
    }

    override fun hashCode(): Int {
        var result = commandColor.hashCode()
        result = 31 * result + bracketColor.hashCode()
        result = 31 * result + commentColor.hashCode()
        result = 31 * result + mathColor.hashCode()
        return result
    }
}
