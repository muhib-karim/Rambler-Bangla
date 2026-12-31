package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.*;

import android.content.Context;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaLexicon;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Tests candidate ranking, learned pick priority, NFC deduplication, English chip, and toggles. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
public final class RamblerAvroSuggesterTest {
    private Context ctx;

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        RamblerRidmikSettings.resetForTesting();
        RamblerRidmikSettings.clearLearnedPicks(ctx);
        GboardRamblerBanglaLexicon.loadBlockingForTesting();
    }

    @After
    public void tearDown() {
        RamblerRidmikSettings.resetForTesting();
    }

    @Test
    public void toNfcNormalizesPrecomposedBengaliNuktaLetters() {
        assertEquals("ব\u09A1\u09BC", RamblerAvroSuggester.toNfc("ব\u09DC"));
        assertEquals("\u09A2\u09BC", RamblerAvroSuggester.toNfc("\u09DD"));
        assertEquals("মে\u09AF\u09BCে", RamblerAvroSuggester.toNfc("মে\u09DFে"));
        assertSame("আমি", RamblerAvroSuggester.toNfc("আমি"));
    }

    @Test
    public void exactAvroAndNoNfcDuplicatesAppearInSuggestions() {
        List<RamblerAvroSuggester.SuggestionItem> boRo =
                RamblerAvroSuggester.suggest(ctx, "boRo", null, RamblerRidmikSettings.Config.defaults());
        assertFalse(boRo.isEmpty());
        Set<String> seen = new HashSet<>();
        for (RamblerAvroSuggester.SuggestionItem item : boRo) {
            assertTrue("Duplicate candidate after NFC: " + item.text, seen.add(RamblerAvroSuggester.toNfc(item.text)));
        }
        assertTrue(boRo.stream().anyMatch(it -> it.isExactAvro && "ব\u09A1\u09BC".equals(it.text)));
    }

    @Test
    public void learnedPickPromotesToTopAndSmartSuggestionsToggleWorks() {
        RamblerRidmikSettings.recordLearnedPick(ctx, "ami", "আমিই");
        List<RamblerAvroSuggester.SuggestionItem> withSmart =
                RamblerAvroSuggester.suggest(ctx, "ami", null, RamblerRidmikSettings.Config.defaults());
        assertEquals("আমিই", withSmart.get(0).text);
        assertTrue(withSmart.stream().anyMatch(it -> it.isRawEnglish && "ami".equals(it.text)));

        RamblerRidmikSettings.Config rawOnly = new RamblerRidmikSettings.Config(
                true, false, false, true, true, true, false, true, true, false);
        List<RamblerAvroSuggester.SuggestionItem> disabled = RamblerAvroSuggester.suggest(ctx, "ami", null, rawOnly);
        assertEquals(1, disabled.size());
        assertEquals("আমি", disabled.get(0).text);
        assertTrue(disabled.get(0).isExactAvro);
    }

    @Test
    public void englishChipAppearsWhenEnabledAndOmittedWhenDisabled() {
        RamblerRidmikSettings.Config noEn = new RamblerRidmikSettings.Config(
                true, true, false, true, true, true, false, true, true, false);
        List<RamblerAvroSuggester.SuggestionItem> list = RamblerAvroSuggester.suggest(ctx, "update", null, noEn);
        assertTrue(list.stream().noneMatch(it -> it.isRawEnglish));

        List<RamblerAvroSuggester.SuggestionItem> withEn =
                RamblerAvroSuggester.suggest(ctx, "update", null, RamblerRidmikSettings.Config.defaults());
        assertTrue(withEn.stream().anyMatch(it -> it.isRawEnglish && "update".equals(it.text)));
    }

    @Test
    public void suggestFixedKeepsComposingTextFirst() {
        List<RamblerAvroSuggester.SuggestionItem> items = RamblerAvroSuggester.suggestFixed("বা\u09DF", null, 5);
        assertFalse(items.isEmpty());
        assertEquals("বা\u09AF\u09BC", items.get(0).text);
        assertTrue(items.get(0).isExactAvro);
    }
}
