package com.agy.hybrid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agy.hybrid.ui.theme.AgyColors

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Bullet(val text: String, val marker: String = "•") : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
}

/** Pure, dependency-free block parser suitable for streaming agent output. */
fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    if (raw.isBlank()) return emptyList()
    val lines = raw.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    val paraBuf = mutableListOf<String>()
    val codeBuf = mutableListOf<String>()
    var inCode = false
    var codeLang = ""

    fun flushParagraph() {
        if (paraBuf.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paraBuf.joinToString("\n")))
            paraBuf.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            if (inCode) {
                blocks.add(MarkdownBlock.CodeBlock(codeLang, codeBuf.joinToString("\n")))
                codeBuf.clear()
                codeLang = ""
                inCode = false
            } else {
                flushParagraph()
                codeLang = trimmed.removePrefix("```").trim()
                inCode = true
            }
            continue
        }
        if (inCode) {
            codeBuf.add(line)
            continue
        }
        if (trimmed.isBlank()) {
            flushParagraph()
            continue
        }
        val headingHashes = trimmed.takeWhile { it == '#' }.length
        if (headingHashes in 1..6 && trimmed.length > headingHashes && trimmed[headingHashes] == ' ') {
            flushParagraph()
            blocks.add(MarkdownBlock.Heading(headingHashes, trimmed.substring(headingHashes + 1).trim()))
            continue
        }
        if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
            flushParagraph()
            blocks.add(MarkdownBlock.Bullet(trimmed.substring(2).trim()))
            continue
        }
        val numMatch = NUMBERED_LIST_REGEX.find(trimmed)
        if (numMatch != null) {
            flushParagraph()
            blocks.add(MarkdownBlock.Bullet(numMatch.groupValues[2].trim(), "${numMatch.groupValues[1]}."))
            continue
        }
        paraBuf.add(line)
    }

    if (inCode && codeBuf.isNotEmpty()) {
        // Still streaming an unclosed fence: show code card immediately.
        blocks.add(MarkdownBlock.CodeBlock(codeLang, codeBuf.joinToString("\n")))
    }
    flushParagraph()
    return blocks
}

private val NUMBERED_LIST_REGEX = Regex("""^(\d+)\.\s+(.+)$""")
private val INLINE_TOKEN_REGEX = Regex("""`([^`]+)`|\*\*([^*]+)\*\*|\[([^\]]+)]\((https?://[^)\s]+)\)""")

internal fun buildInlineAnnotatedString(
    text: String,
    codeBg: Color,
    linkColor: Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (match in INLINE_TOKEN_REGEX.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val code = match.groups[1]?.value
        val bold = match.groups[2]?.value
        val linkLabel = match.groups[3]?.value
        val linkUrl = match.groups[4]?.value
        when {
            code != null -> {
                val start = length
                append(code)
                addStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        background = codeBg,
                    ),
                    start,
                    length,
                )
            }
            bold != null -> {
                val start = length
                append(bold)
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
            }
            linkLabel != null && linkUrl != null -> {
                val start = length
                append(linkLabel)
                addStyle(
                    SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                    start,
                    length,
                )
                addStringAnnotation(tag = "URL", annotation = linkUrl, start = start, end = length)
            }
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}

@Suppress("DEPRECATION")
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val codeBg = MaterialTheme.colorScheme.secondary
    val textColor = MaterialTheme.colorScheme.onBackground
    val linkColor = AgyColors.Info

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        text = block.text,
                        style = style,
                        fontWeight = FontWeight.SemiBold,
                        color = textColor,
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    val annotated = remember(block.text, codeBg, linkColor) {
                        buildInlineAnnotatedString(block.text, codeBg, linkColor)
                    }
                    ClickableText(
                        text = annotated,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = textColor,
                            lineHeight = 21.sp,
                        ),
                        onClick = { offset ->
                            annotated.getStringAnnotations("URL", offset, offset)
                                .firstOrNull()
                                ?.let { runCatching { uriHandler.openUri(it.item) } }
                        },
                    )
                }

                is MarkdownBlock.Bullet -> {
                    val annotated = remember(block.text, codeBg, linkColor) {
                        buildInlineAnnotatedString(block.text, codeBg, linkColor)
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = block.marker,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(18.dp),
                        )
                        ClickableText(
                            text = annotated,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = textColor,
                                lineHeight = 20.sp,
                            ),
                            onClick = { offset ->
                                annotated.getStringAnnotations("URL", offset, offset)
                                    .firstOrNull()
                                    ?.let { runCatching { uriHandler.openUri(it.item) } }
                            },
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable {
                                        clipboard.setText(AnnotatedString(block.code))
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy code",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "Copy",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}
