package dev.pinkerton.shmhub

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class CodeEditorTest {
    @Test fun syntaxNeverRewritesSource() {
        val code = "{{# Пример #}}\n{{ IF user.id == 123 }}\nПривет, {{ user.full_name }}!\n{{ END }}\n"
        val result = highlight(code, "Template Toolkit")
        assertEquals(code, result.text)
        assertTrue(result.spanStyles.size >= 8)
        assertTrue(highlight(code, "Текст").spanStyles.isEmpty())
        assertEquals(code, highlight(code, "JSON").text)
    }

    @Test fun selectionRemainsInsideInsertedDelimiters() {
        val value = TextFieldValue("Текст user.id", TextRange(6, 13))
        val next = insertSnippet(value, "{{ ", " }}")
        assertEquals("Текст {{ user.id }}", next.text)
        assertEquals(TextRange(9, 16), next.selection)
    }

    @Test fun emptyCursorRemainsInsidePair() {
        val code = insertSnippet(TextFieldValue("Привет ", TextRange(7)), "{{ ", " }}")
        assertEquals(TextRange(10), code.selection)
        assertEquals("Привет {{  }}", code.text)
    }
}
