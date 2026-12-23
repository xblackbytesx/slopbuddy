// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui

import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Step
import com.xblackbytesx.slopbuddy.agents.TranscriptItem
import com.xblackbytesx.slopbuddy.ui.agents.humanTool
import com.xblackbytesx.slopbuddy.ui.agents.summary
import com.xblackbytesx.slopbuddy.ui.agents.visibleSaved
import com.xblackbytesx.slopbuddy.ui.markdown.Inline
import com.xblackbytesx.slopbuddy.ui.markdown.MarkdownParser
import com.xblackbytesx.slopbuddy.ui.markdown.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordsAndMarkdownTest {

    private fun step(tool: String) = Step(tool, tool, null, null, Step.State.DONE)

    @Test fun `steps read like a sentence`() {
        assertEquals("Ran a command", summary(listOf(step("terminal"))))
        assertEquals("Ran 2 commands and searched the web", summary(listOf(step("terminal"), step("web_search"), step("terminal"))))
        assertEquals(
            "Read a file, changed 2 files and used home assistant",
            summary(listOf(step("read_file"), step("write_file"), step("patch"), step("home_assistant"))),
        )
        assertEquals("Used vision analyze", humanTool("vision_analyze"))
    }

    @Test fun `markdown becomes blocks, html stays text, images stay links`() {
        val blocks = MarkdownParser.parse(
            """
            # Plan

            Do **this** and `that`, see [docs](https://example.org/a).

            - one
            - two

            ```kotlin
            val x = 1
            ```

            <script>alert(1)</script>

            ![tracker](https://evil.example/p.png?d=secret)
            """.trimIndent(),
        )
        assertEquals(MdBlock.Head::class, blocks[0]::class)
        val para = blocks[1] as MdBlock.Para
        assertTrue(para.inlines.any { it is Inline.Link && it.url == "https://example.org/a" })
        assertTrue(para.inlines.any { it is Inline.Code && it.text == "that" })
        assertEquals(2, (blocks[2] as MdBlock.ListBlock).items.size)
        assertEquals(MdBlock.CodeBlock("kotlin", "val x = 1"), blocks[3])
        assertEquals(MdBlock.CodeBlock("html", "<script>alert(1)</script>"), blocks[4])
        val image = (blocks[5] as MdBlock.Para).inlines.single() as Inline.Image
        assertEquals("tracker", image.alt)
    }

    /** A reply can nest as deep as it likes; drawing it must not run out of stack. */
    @Test fun `absurd nesting stays shallow`() {
        fun depth(b: List<MdBlock>): Int = b.maxOfOrNull {
            1 + when (it) {
                is MdBlock.Quote -> depth(it.blocks)
                is MdBlock.ListBlock -> it.items.maxOfOrNull(::depth) ?: 0
                else -> 0
            }
        } ?: 0
        fun inlineDepth(i: List<Inline>): Int = i.maxOfOrNull { 1 + if (it is Inline.Styled) inlineDepth(it.children) else 0 } ?: 0
        for (mark in listOf("> ", "- ", "1. ")) assertTrue(mark, depth(MarkdownParser.parse(mark.repeat(5_000) + "end")) in 2..40)
        val emphasis = MarkdownParser.parse("*a **b ".repeat(3_000) + "end" + "** *".repeat(3_000))
        assertTrue(inlineDepth((emphasis.first() as MdBlock.Para).inlines) <= 40)
    }

    @Test fun `tables parse into rows of cells`() {
        val table = MarkdownParser.parse("| a | b |\n|---|---|\n| 1 | 2 |").single() as MdBlock.Table
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[1].size)
    }

    @Test fun `a live turn hides its own saved start`() {
        val saved = listOf(
            TranscriptItem.You("u1", "Hello"),
            TranscriptItem.Agent("a1", emptyList()),
            TranscriptItem.You("u2", "Clean up"),
            TranscriptItem.Agent("a2", emptyList()),
        )
        val live = LiveTurn("run", "s", "Clean up")
        assertEquals(saved.take(2), visibleSaved(saved, live))
        assertEquals(saved, visibleSaved(saved, null))
        assertEquals(saved, visibleSaved(saved, LiveTurn("run", "s", "Something else")))
    }

    @Test fun `a live photo with no words hides its saved copy, which Hermes gave words`() {
        val saved = listOf(
            TranscriptItem.You("u1", "Hello"),
            TranscriptItem.Agent("a1", emptyList()),
            TranscriptItem.You("u2", "What do you see in this image?", photos = 1),
        )
        val live = LiveTurn("run", "s", "", yourPhotos = listOf("/cache/p.jpg"))
        assertEquals(saved.take(2), visibleSaved(saved, live))
    }
}
