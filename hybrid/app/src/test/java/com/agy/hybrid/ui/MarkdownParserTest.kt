package com.agy.hybrid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun parsesHeadingsListsParagraphsAndCodeBlocks() {
        val sample = """
            ## Summary
            Intro paragraph with **bold** and `code`.
            - First item
            - Second item
            1. Step one
            ```kotlin
            fun greet() = "hi"
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertEquals(6, blocks.size)
        assertEquals(MarkdownBlock.Heading(2, "Summary"), blocks[0])
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
        assertEquals(MarkdownBlock.Bullet("First item", "•"), blocks[2])
        assertEquals(MarkdownBlock.Bullet("Second item", "•"), blocks[3])
        assertEquals(MarkdownBlock.Bullet("Step one", "1."), blocks[4])
        val code = blocks[5] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("fun greet() = \"hi\"", code.code)
    }

    @Test
    fun handlesUnclosedStreamingCodeFence() {
        val partial = "```bash\necho hello"
        val blocks = parseMarkdownBlocks(partial)
        assertEquals(1, blocks.size)
        assertEquals(MarkdownBlock.CodeBlock("bash", "echo hello"), blocks[0])
    }
}
