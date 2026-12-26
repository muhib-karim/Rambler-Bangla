package dev.jason.gboardpatches.extension.clipboard;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class GboardClipboardSearchViewTest {
    @Test public void filterIsCaseInsensitiveAndHonoursLimit() {
        assertEquals(Arrays.asList("Hello World", "hello again"), GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "HELLO", 10));
        assertEquals(Arrays.asList("Hello World"), GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "", 1));
        assertTrue(GboardClipboardInlineSearch.filterEntries(Arrays.asList("Hello World", "hello again"), "zzz", 10).isEmpty());
        assertTrue(GboardClipboardInlineSearch.filterEntries(null, "x", 10).isEmpty());
    }
}
