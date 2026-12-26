package dev.jason.gboardpatches.extension.accesspointvisibility;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public final class GboardAccessPointVisibilityRuntimeTest {
    private SharedPreferences preferences;

    @Before public void setUp() {
        preferences = RuntimeEnvironment.getApplication().getSharedPreferences("access-point-visibility-test", Context.MODE_PRIVATE);
        preferences.edit().clear().commit();
    }

    @Test public void visibleListIsReturnedUntouchedWhenNothingIsHidden() {
        List<Object> points = Arrays.asList(new Point("web_search"), new Point("sticker"));
        assertEquals(points, GboardAccessPointVisibilityRuntime.filterAccessPoints(points, preferences));
    }

    @Test public void hiddenTokenIsRemovedAndOthersKeepTheirOrder() {
        assertTrue(GboardAccessPointVisibilityRuntime.setHidden(preferences, "sticker", true));
        List<Object> filtered = GboardAccessPointVisibilityRuntime.filterAccessPoints(
                Arrays.asList(new Point("web_search"), new Point("sticker"), new Point("translate")), preferences);
        assertEquals(2, filtered.size());
        assertEquals("web_search", ((Point) filtered.get(0)).b);
        assertEquals("translate", ((Point) filtered.get(1)).b);
    }

    @Test public void hidingEveryItemFallsBackToTheFullListSoTheToolbarNeverEmpties() {
        GboardAccessPointVisibilityRuntime.setHidden(preferences, "sticker", true);
        GboardAccessPointVisibilityRuntime.setHidden(preferences, "translate", true);
        List<Object> points = Arrays.asList(new Point("sticker"), new Point("translate"));
        assertEquals(points, GboardAccessPointVisibilityRuntime.filterAccessPoints(points, preferences));
    }

    @Test public void unknownItemsAndNullListsStaySafe() {
        GboardAccessPointVisibilityRuntime.setHidden(preferences, "sticker", true);
        List<Object> points = new ArrayList<>();
        points.add("not-a-descriptor");
        points.add(null);
        points.add(new Point("sticker"));
        assertEquals(2, GboardAccessPointVisibilityRuntime.filterAccessPoints(points, preferences).size());
        assertSame(null, GboardAccessPointVisibilityRuntime.filterAccessPoints((List<Object>) null, preferences));
        assertFalse(GboardAccessPointVisibilityRuntime.isHidden(preferences, null));
    }

    @Test public void resetAndUnhideRestoreTheToken() {
        GboardAccessPointVisibilityRuntime.setHidden(preferences, "ocr", true);
        assertTrue(GboardAccessPointVisibilityRuntime.isHidden(preferences, "ocr"));
        assertTrue(GboardAccessPointVisibilityRuntime.setHidden(preferences, "ocr", false));
        assertFalse(GboardAccessPointVisibilityRuntime.isHidden(preferences, "ocr"));
        GboardAccessPointVisibilityRuntime.setHidden(preferences, "ocr", true);
        assertTrue(GboardAccessPointVisibilityRuntime.reset(preferences));
        assertFalse(GboardAccessPointVisibilityRuntime.isHidden(preferences, "ocr"));
    }

    @Test public void fallbackCatalogAlwaysContainsCustomToolbarItems() {
        List<GboardAccessPointVisibilitySettingsFeature.Item> items = GboardAccessPointVisibilitySettingsFeature.loadItems(null);
        List<String> tokens = new ArrayList<>();
        for (GboardAccessPointVisibilitySettingsFeature.Item item : items) tokens.add(item.token);
        for (String token : new String[] {"web_search", "rambler_enhancements", "custom_top_row_panel", "rambler_bangla_ai",
                "rambler_voice_orb", "rambler_voice_translate", "second_toolbar_toggle"}) assertTrue(token + " missing", tokens.contains(token));
    }

    private static final class Point {
        final String b;
        Point(String token) { this.b = token; }
    }
}
