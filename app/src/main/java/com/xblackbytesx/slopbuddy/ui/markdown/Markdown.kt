// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.markdown

import android.content.ClipData
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.ui.theme.CodeStyle
import com.xblackbytesx.slopbuddy.ui.theme.Palette
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MdText
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

/**
 * Markdown from agents and models, drawn natively (decision 18). Parsed
 * with commonmark off the main thread into a small block tree; never
 * rendered as HTML, never in a WebView. Remote images are never loaded
 * (an image URL is how a prompt-injected reply leaks data): they show as
 * a link instead. Every link goes through [LocalLinkHandler], which shows
 * the real host before anything opens.
 */
@Immutable
sealed interface MdBlock {
    data class Para(val inlines: List<Inline>) : MdBlock
    data class Head(val level: Int, val inlines: List<Inline>) : MdBlock
    data class CodeBlock(val language: String?, val code: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<List<MdBlock>>) : MdBlock
    data class Table(val rows: List<List<List<Inline>>>) : MdBlock
    data object Rule : MdBlock
}

@Immutable
sealed interface Inline {
    data class Text(val text: String) : Inline
    data class Styled(val style: Style, val children: List<Inline>) : Inline
    data class Code(val text: String) : Inline
    data class Link(val url: String, val children: List<Inline>) : Inline
    data class Image(val url: String, val alt: String) : Inline
    data object Break : Inline

    enum class Style { EMPHASIS, STRONG, STRIKE }
}

object MarkdownParser {
    private val parser: Parser = Parser.builder()
        .extensions(listOf(StrikethroughExtension.create(), TablesExtension.create()))
        // Deeper nesting is only ever an accident or an attack, and each level costs stack; the rest reads as text.
        .maxOpenBlockParsers(MAX_NESTING)
        .maxInlineNesting(MAX_NESTING)
        .build()

    private const val MAX_NESTING = 32

    fun parse(text: String): List<MdBlock> = blocks(parser.parse(text))

    private fun blocks(parent: Node): List<MdBlock> = children(parent).mapNotNull(::block)

    private fun block(n: Node): MdBlock? = when (n) {
        is Paragraph -> MdBlock.Para(inlines(n))
        is Heading -> MdBlock.Head(n.level, inlines(n))
        is FencedCodeBlock -> MdBlock.CodeBlock(n.info?.substringBefore(' ')?.ifBlank { null }, n.literal.trimEnd('\n'))
        is IndentedCodeBlock -> MdBlock.CodeBlock(null, n.literal.trimEnd('\n'))
        is BlockQuote -> MdBlock.Quote(blocks(n))
        is BulletList -> MdBlock.ListBlock(false, 1, children(n).filterIsInstance<ListItem>().map(::blocks))
        is OrderedList -> MdBlock.ListBlock(true, n.markerStartNumber ?: 1, children(n).filterIsInstance<ListItem>().map(::blocks))
        is ThematicBreak -> MdBlock.Rule
        // Raw HTML is shown as the text it is, never interpreted.
        is HtmlBlock -> MdBlock.CodeBlock("html", n.literal.trimEnd('\n'))
        is TableBlock -> MdBlock.Table(
            children(n).flatMap { section -> children(section) }.filterIsInstance<TableRow>()
                .map { row -> children(row).filterIsInstance<TableCell>().map(::inlines) },
        )
        else -> null
    }

    private fun inlines(parent: Node): List<Inline> = children(parent).mapNotNull(::inline)

    private fun inline(n: Node): Inline? = when (n) {
        is MdText -> Inline.Text(n.literal)
        is Code -> Inline.Code(n.literal)
        is Emphasis -> Inline.Styled(Inline.Style.EMPHASIS, inlines(n))
        is StrongEmphasis -> Inline.Styled(Inline.Style.STRONG, inlines(n))
        is Strikethrough -> Inline.Styled(Inline.Style.STRIKE, inlines(n))
        is Link -> Inline.Link(n.destination, inlines(n))
        is Image -> Inline.Image(n.destination, plain(n))
        is SoftLineBreak -> Inline.Text(" ")
        is HardLineBreak -> Inline.Break
        is HtmlInline -> Inline.Text(n.literal)
        else -> null
    }

    private fun plain(n: Node): String = buildString {
        children(n).forEach { c -> if (c is MdText) append(c.literal) else append(plain(c)) }
    }

    private fun children(n: Node): List<Node> {
        val out = ArrayList<Node>()
        var c = n.firstChild
        while (c != null) {
            out += c
            c = c.next
        }
        return out
    }
}

/** Opens links after the person has seen where they go. Provided by screens that show replies. */
fun interface LinkHandler {
    fun open(url: String)
}

val LocalLinkHandler = staticCompositionLocalOf { LinkHandler { } }

/** Recent results by their text, so a message scrolled back into view is there in its first frame. */
private object RecentMarkdown : LruCache<String, List<MdBlock>>(400_000) {
    override fun sizeOf(key: String, value: List<MdBlock>) = key.length + 1
}

/**
 * Draws [text] as Markdown. While a reply streams in, the previous blocks
 * stay on screen until the new parse is ready, so nothing flickers. Each
 * parse finishes before the next starts, always with the newest text: a
 * long reply that grows faster than it parses still keeps moving.
 */
@Composable
fun Markdown(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    val latest by rememberUpdatedState(text)
    val blocks by produceState(initialValue = RecentMarkdown.get(text).orEmpty()) {
        var before: String? = null
        snapshotFlow { latest }.conflate().collect { now ->
            value = RecentMarkdown.get(now) ?: withContext(Dispatchers.Default) { MarkdownParser.parse(now) }.also { RecentMarkdown.put(now, it) }
            // A reply still being written leaves only its newest text behind.
            before?.let { if (it != now && now.startsWith(it)) RecentMarkdown.remove(it) }
            before = now
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { Block(it, style) }
    }
}

@Composable
private fun Block(block: MdBlock, style: TextStyle) {
    val p = Slop.palette
    val links = LocalLinkHandler.current
    when (block) {
        is MdBlock.Para -> Text(annotate(block.inlines, p, links), style = style, color = p.ink)
        is MdBlock.Head -> Text(
            annotate(block.inlines, p, links),
            style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                else -> MaterialTheme.typography.titleMedium
            },
            color = p.ink,
            modifier = Modifier.padding(top = 6.dp),
        )
        is MdBlock.CodeBlock -> CodeBox(block.code, block.language)
        is MdBlock.Quote -> {
            val bar = Slop.space.accentSoft
            Column(
                Modifier
                    .drawBehind {
                        val width = 3.dp.toPx()
                        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                        drawRoundRect(bar, Offset(x, 0f), Size(width, size.height), CornerRadius(width / 2))
                    }
                    .padding(start = 15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                block.blocks.forEach { Block(it, style.copy(color = p.inkMuted)) }
            }
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { i, item ->
                Row {
                    Text(
                        if (block.ordered) "${block.start + i}." else "•",
                        style = style,
                        color = if (block.ordered) p.inkMuted else Slop.space.accent,
                        modifier = Modifier.widthIn(min = 22.dp),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item.forEach { Block(it, style) }
                    }
                }
            }
        }
        is MdBlock.Table -> Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Column(Modifier.clip(SlopShapes.code).background(p.sunken).padding(4.dp)) {
                block.rows.forEachIndexed { r, row ->
                    Row {
                        row.forEach { cell ->
                            Text(
                                annotate(cell, p, links),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal),
                                color = p.ink,
                                modifier = Modifier.widthIn(min = 72.dp, max = 240.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
        MdBlock.Rule -> HorizontalDivider(color = p.outline, modifier = Modifier.padding(vertical = 4.dp))
    }
}

/** [wrap]: long lines break instead of scrolling sideways, where every character has to be seen (an approval). */
@Composable
fun CodeBox(code: String, language: String?, modifier: Modifier = Modifier, wrap: Boolean = false) {
    val p = Slop.palette
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxWidth().clip(SlopShapes.code).background(p.sunken)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(language.orEmpty(), style = MaterialTheme.typography.labelSmall, color = p.inkFaint, modifier = Modifier.weight(1f))
            IconButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("code", code))) }
            }) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy code", tint = p.inkFaint, modifier = Modifier.width(18.dp))
            }
        }
        Text(
            code,
            style = CodeStyle,
            color = p.ink,
            softWrap = wrap,
            modifier = (if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())).padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
        )
    }
}

private fun annotate(inlines: List<Inline>, p: Palette, links: LinkHandler): AnnotatedString = buildAnnotatedString {
    fun add(list: List<Inline>) {
        list.forEach { i ->
            when (i) {
                is Inline.Text -> append(i.text)
                is Inline.Break -> append('\n')
                is Inline.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = p.sunken)) { append(" ${i.text} ") }
                is Inline.Styled -> withStyle(
                    when (i.style) {
                        Inline.Style.EMPHASIS -> SpanStyle(fontStyle = FontStyle.Italic)
                        Inline.Style.STRONG -> SpanStyle(fontWeight = FontWeight.SemiBold)
                        Inline.Style.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    },
                ) { add(i.children) }
                is Inline.Link -> withLink(
                    LinkAnnotation.Clickable(
                        tag = i.url,
                        styles = TextLinkStyles(SpanStyle(color = p.ink, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = { links.open(i.url) },
                    ),
                ) { add(i.children) }
                is Inline.Image -> withLink(
                    LinkAnnotation.Clickable(
                        tag = i.url,
                        styles = TextLinkStyles(SpanStyle(color = p.inkMuted, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = { links.open(i.url) },
                    ),
                ) { append("[image: ${i.alt.ifBlank { "untitled" }}]") }
            }
        }
    }
    add(inlines)
}

