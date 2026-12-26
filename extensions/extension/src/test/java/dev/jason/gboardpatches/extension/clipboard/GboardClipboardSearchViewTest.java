package dev.jason.gboardpatches.extension.clipboard;

import android.view.KeyEvent;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class GboardClipboardSearchViewTest {
    @Test public void softKeyTextUsesPayloadAndFallsBackToKeyCodes() {
        assertEquals("\u09ac", GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_UNKNOWN, "\u09ac"));
        assertEquals("A", GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_A, "A"));
        assertEquals("a", GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_A, null));
        assertEquals("5", GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_5, null));
        assertEquals(" ", GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_SPACE, null));
        assertNull(GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_SHIFT_LEFT, null));
        assertNull(GboardClipboardInlineSearch.typedText(KeyEvent.KEYCODE_DEL, null));
    }

    @Test public void filterIsCaseInsensitiveAndHonoursLimit() {
        assertEquals(Arrays.asList("Hello World", "hello again"), GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "HELLO", 10));
        assertEquals(Arrays.asList("Hello World"), GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "", 1));
        assertTrue(GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "zzz", 10).isEmpty());
        assertTrue(GboardClipboardInlineSearch.filterEntries(null, "x", 10).isEmpty());
    }
}
