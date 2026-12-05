package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public final class RamblerPersonalizedStripTest {

    @Test
    public void typingSingleDigitImmediatelySuggestsLearnedFullEmailAndDigitId() {
        List<RamblerAtMentionStore.Entry> learned = Arrays.asList(
                new RamblerAtMentionStore.Entry("11alex@example.com", 4, 2000L),
                new RamblerAtMentionStore.Entry("11alex", 2, 1500L),
                new RamblerAtMentionStore.Entry("@username", 5, 3000L),
                new RamblerAtMentionStore.Entry("@example.com", 5, 3000L));

        RamblerAtMentionStore.ActivePrefix p1 = RamblerAtMentionStore.extractActivePrefix("1");
        assertNotNull(p1);
        assertEquals(RamblerAtMentionStore.PrefixKind.DIGIT_PREFIX, p1.kind);
        assertEquals(1, p1.deleteCount);
        List<String> s1 = RamblerAtMentionStore.suggest(learned, p1, 5);
        assertEquals(Arrays.asList("11alex@example.com", "11alex"), s1);

        RamblerAtMentionStore.ActivePrefix p11a =
                RamblerAtMentionStore.extractActivePrefix("email: 11a");
        assertNotNull(p11a);
        assertEquals(3, p11a.deleteCount);
        assertEquals(
                Arrays.asList("11alex@example.com", "11alex"),
                RamblerAtMentionStore.suggest(learned, p11a, 5));

        // Unmatched digit must yield empty so Gboard's native strip stays untouched.
        RamblerAtMentionStore.ActivePrefix p9 = RamblerAtMentionStore.extractActivePrefix("9");
        assertNotNull(p9);
        assertTrue(RamblerAtMentionStore.suggest(learned, p9, 5).isEmpty());
    }

    @Test
    public void completedTokensLearnFullEmailDomainAndDigitIdWhileBlockingBareNumbersAndUnits() {
        List<String> learned = RamblerAtMentionStore.extractCompletedTokens(
                "Contact 11alex@example.com or @username id 24x7support at 5pm 10mb 2nd 2026 482910 ");
        assertTrue(learned.contains("11alex@example.com"));
        assertTrue(learned.contains("@example.com"));
        assertTrue(learned.contains("@username"));
        assertTrue(learned.contains("24x7support"));
        assertFalse(learned.contains("5pm"));
        assertFalse(learned.contains("10mb"));
        assertFalse(learned.contains("2nd"));
        assertFalse(learned.contains("2026"));
        assertFalse(learned.contains("482910"));
    }

    @Test
    public void letterEmailLocalPrefixTriggersOnlyWithDotOrUnderscorePreservingNormalProse() {
        List<RamblerAtMentionStore.Entry> learned = Arrays.asList(
                new RamblerAtMentionStore.Entry("user.name@example.com", 3, 2000L));
        // Normal word "username" must NOT hijack Gboard's native word suggestions.
        assertNull(RamblerAtMentionStore.extractActivePrefix("hello username"));
        // Dotted email local prefix triggers full email suggestion cleanly.
        RamblerAtMentionStore.ActivePrefix dotted =
                RamblerAtMentionStore.extractActivePrefix("send to user.n");
        assertNotNull(dotted);
        assertEquals(RamblerAtMentionStore.PrefixKind.EMAIL_LOCAL_PREFIX, dotted.kind);
        assertEquals(
                Arrays.asList("user.name@example.com"),
                RamblerAtMentionStore.suggest(learned, dotted, 5));
    }

    @Test
    public void swiftKeyShortcutsMatchExactAndPrefixAndRoundTripSerialization() {
        List<RamblerSwiftKeyShortcutsStore.Shortcut> shortcuts = Arrays.asList(
                new RamblerSwiftKeyShortcutsStore.Shortcut("!email", "11alex@example.com"),
                new RamblerSwiftKeyShortcutsStore.Shortcut("@@", "user@example.com"),
                new RamblerSwiftKeyShortcutsStore.Shortcut("addr", "Dhaka, Bangladesh"));

        RamblerSwiftKeyShortcutsStore.ActiveMatch exact =
                RamblerSwiftKeyShortcutsStore.matchBeforeCursor(shortcuts, "my !email", 5);
        assertNotNull(exact);
        assertEquals(6, exact.deleteCount);
        assertEquals("11alex@example.com", exact.matches.get(0).expansion);

        RamblerSwiftKeyShortcutsStore.ActiveMatch prefix =
                RamblerSwiftKeyShortcutsStore.matchBeforeCursor(shortcuts, "send !em", 5);
        assertNotNull(prefix);
        assertEquals(3, prefix.deleteCount);
        assertEquals("11alex@example.com", prefix.matches.get(0).expansion);

        String serialized = RamblerSwiftKeyShortcutsStore.serialize(shortcuts);
        List<RamblerSwiftKeyShortcutsStore.Shortcut> restored =
                RamblerSwiftKeyShortcutsStore.deserialize(serialized);
        assertEquals(3, restored.size());
        assertEquals("11alex@example.com", restored.get(0).expansion);
    }

    @Test
    public void pendingTokenExtractionAndCommitLearnFullEmailsWithoutTrailingPunctuation() {
        assertEquals("alice@example.com",
                RamblerAtMentionStore.extractPendingToken("alice@example.com"));
        assertEquals("alice@example.com",
                RamblerAtMentionStore.extractPendingToken("alice@example.com."));
        assertEquals("alice@company.org",
                RamblerAtMentionStore.extractPendingToken("my email alice@company.org"));
        assertEquals("@alice", RamblerAtMentionStore.extractPendingToken("@alice"));
        assertEquals("@alice", RamblerAtMentionStore.extractPendingToken("@alice."));
        assertNull(RamblerAtMentionStore.extractPendingToken("alice@g"));
        assertNull(RamblerAtMentionStore.extractPendingToken("@a"));
        assertEquals("42alex", RamblerAtMentionStore.extractPendingToken("id 42alex"));
        assertNull(RamblerAtMentionStore.extractPendingToken("hello world."));

        RamblerAtMentionStore.resetCacheForTesting();
        try {
            assertEquals(2, RamblerAtMentionStore.recordPendingToken(null, "alice@company.org."));
            assertEquals(1, RamblerAtMentionStore.recordPendingToken(null, "@alice."));
            List<RamblerAtMentionStore.Entry> entries = RamblerAtMentionStore.readEntries(null);
            assertEquals(3, entries.size());
            boolean hasEmail = false;
            boolean hasDomain = false;
            boolean hasHandle = false;
            for (RamblerAtMentionStore.Entry e : entries) {
                if ("alice@company.org".equals(e.token)) hasEmail = true;
                if ("@company.org".equals(e.token)) hasDomain = true;
                if ("@alice".equals(e.token)) hasHandle = true;
            }
            assertTrue(hasEmail);
            assertTrue(hasDomain);
            assertTrue(hasHandle);
        } finally {
            RamblerAtMentionStore.resetCacheForTesting();
        }
    }

    @Test
    public void emailFieldsAlphanumericPrefixesDomainPriorityRecentSortAndBoundariesWork() {
        List<RamblerAtMentionStore.Entry> learned = Arrays.asList(
                new RamblerAtMentionStore.Entry("alex@work.org", 1, 2000L),
                new RamblerAtMentionStore.Entry("@work.org", 1, 2000L),
                new RamblerAtMentionStore.Entry("@gmail.com", 5, 1000L),
                new RamblerAtMentionStore.Entry("alex42@example.com", 2, 1500L));

        // 1. Plain letter-only prefix triggers inside email fields, stays silent in normal prose
        assertNull(RamblerAtMentionStore.extractActivePrefix("hello username", false));
        RamblerAtMentionStore.ActivePrefix emailFieldPrefix =
                RamblerAtMentionStore.extractActivePrefix("al", true);
        assertNotNull(emailFieldPrefix);
        assertEquals(RamblerAtMentionStore.PrefixKind.EMAIL_LOCAL_PREFIX, emailFieldPrefix.kind);
        assertEquals(
                Arrays.asList("alex42@example.com", "alex@work.org"),
                RamblerAtMentionStore.suggest(learned, emailFieldPrefix, 5));

        // 2. Letter-starting local part containing digit works in non-email fields too
        RamblerAtMentionStore.ActivePrefix alphaNumPrefix =
                RamblerAtMentionStore.extractActivePrefix("email alex42", false);
        assertNotNull(alphaNumPrefix);
        assertEquals(RamblerAtMentionStore.PrefixKind.EMAIL_LOCAL_PREFIX, alphaNumPrefix.kind);
        assertEquals(
                Arrays.asList("alex42@example.com"),
                RamblerAtMentionStore.suggest(learned, alphaNumPrefix, 5));

        // 3. EMAIL_DOMAIN prioritizes the domain of a matching learned full email over higher-count fallback
        RamblerAtMentionStore.ActivePrefix domainPrefix =
                RamblerAtMentionStore.extractActivePrefix("alex@", false);
        assertNotNull(domainPrefix);
        assertEquals(RamblerAtMentionStore.PrefixKind.EMAIL_DOMAIN, domainPrefix.kind);
        assertEquals("alex", domainPrefix.emailLocalPart);
        List<String> domainSuggestions = RamblerAtMentionStore.suggest(learned, domainPrefix, 5);
        assertTrue(!domainSuggestions.isEmpty());
        assertEquals("@work.org", domainSuggestions.get(0));
        assertTrue(domainSuggestions.contains("@gmail.com"));

        // 4. Bengali dari boundary is respected
        assertEquals(
                Arrays.asList("@user"),
                RamblerAtMentionStore.extractCompletedTokens("আমার নাম।@user "));

        // 5. readEntries returns most-recently-used entries first & manual numeric add works
        RamblerAtMentionStore.resetCacheForTesting();
        try {
            for (int i = 1; i <= 7; i++) {
                RamblerAtMentionStore.recordToken(null, "@old" + i, i * 100L);
            }
            RamblerAtMentionStore.recordToken(null, "@newest", 9999L);
            List<RamblerAtMentionStore.Entry> ordered = RamblerAtMentionStore.readEntries(null);
            assertEquals("@newest", ordered.get(0).token);

            assertEquals(0, RamblerAtMentionStore.recordTokensFromText(null, "01711223344"));
            assertEquals(1, RamblerAtMentionStore.recordManualTokensFromText(null, "01711223344"));
        } finally {
            RamblerAtMentionStore.resetCacheForTesting();
        }
    }

    @Test
    public void slidingWindowDedupKeyStaysStablePast256Chars() {
        // Token "@alice" sits at document offset 200. Before cursor passes 256, relative == abs.
        String initialKey = RamblerAtMentionStripRuntime.computeLearnedDedupKey(
                "@alice", 200, 206, 206);
        assertEquals("@alice#200", initialKey);

        // Once cursor passes 256 chars, the 256-char lookback window slides left each keystroke,
        // but the absolute offset dedupe key must stay identical so SharedPreferences isn't spammed.
        assertEquals(initialKey,
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 196, 256, 260));
        assertEquals(initialKey,
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 195, 256, 261));
        assertEquals(initialKey,
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 56, 256, 400));

        // When cursor offset is unavailable/unreliable on a full window, fall back to session-wide
        // token dedupe rather than shifting relative positions.
        assertEquals("@alice#window",
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 100, 256, -1));
        assertEquals("@alice#window",
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 99, 256, 0));

        // Short fields (< 256 chars) with unknown cursor offset still dedupe by relative position.
        assertEquals("@alice#4",
                RamblerAtMentionStripRuntime.computeLearnedDedupKey("@alice", 4, 20, -1));
    }

    @Test
    public void plusPrefixedInternationalPhoneNumbersExtractAndSuggestCleanly() {
        RamblerAtMentionStore.Entry bdPhone =
                new RamblerAtMentionStore.Entry("+8801712345678", 2, 3000L);
        RamblerAtMentionStore.Entry localPhone =
                new RamblerAtMentionStore.Entry("8801712345678", 5, 4000L);
        assertTrue(bdPhone.startsWithDigit());
        assertFalse(new RamblerAtMentionStore.Entry("+abc", 1, 1000L).startsWithDigit());
        assertFalse(new RamblerAtMentionStore.Entry("+", 1, 1000L).startsWithDigit());

        // Manual token extraction accepts +880... international numbers while passive auto-learn ignores them.
        assertTrue(RamblerAtMentionStore.extractAllTokens("+8801712345678")
                .contains("+8801712345678"));
        assertTrue(RamblerAtMentionStore.extractAutoLearnableTokens("call +8801712345678 ")
                .isEmpty());

        // Active prefix extraction matches +88 at start, after space, and after opening paren,
        // without falsely triggering on bare "+" or "+abc".
        RamblerAtMentionStore.ActivePrefix p1 = RamblerAtMentionStore.extractActivePrefix("+88");
        assertNotNull(p1);
        assertEquals(RamblerAtMentionStore.PrefixKind.DIGIT_PREFIX, p1.kind);
        assertEquals("+88", p1.prefix);
        assertEquals(3, p1.deleteCount);

        RamblerAtMentionStore.ActivePrefix p2 =
                RamblerAtMentionStore.extractActivePrefix("call +88017");
        assertNotNull(p2);
        assertEquals(RamblerAtMentionStore.PrefixKind.DIGIT_PREFIX, p2.kind);
        assertEquals("+88017", p2.prefix);
        assertEquals(6, p2.deleteCount);

        RamblerAtMentionStore.ActivePrefix p3 = RamblerAtMentionStore.extractActivePrefix("(+88");
        assertNotNull(p3);
        assertEquals("+88", p3.prefix);

        assertNull(RamblerAtMentionStore.extractActivePrefix("2 +"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("+abc"));

        List<String> suggestions = RamblerAtMentionStore.suggest(
                Arrays.asList(bdPhone, localPhone), p2, 5);
        assertEquals(Arrays.asList("+8801712345678"), suggestions);
    }

    @Test
    public void swiftKeyShortcutsDefaultDisabledMatchesSettings() {
        assertFalse(RamblerSwiftKeyShortcutsStore.DEFAULT_SWIFTKEY_ENABLED);
        assertFalse(RamblerSwiftKeyShortcutsStore.DEFAULT_SHORTCUTS_ENABLED);
    }

    @Test
    public void slashCommandsAutoLearnRejectUrlsPathsDatesAndSuggestCleanly() {
        // 1. Standalone /commands at start or after whitespace auto-learn; URLs, mid-word slashes,
        //    dates, filesystem paths, double-slashes, and punctuation-prefixed tokens are rejected.
        List<String> learned = RamblerAtMentionStore.extractCompletedTokens(
                "/swarm run /compact /plan /help /clear /review /test /status /grill-me /v37.1 /2fa "
                        + "https://a.b/c http://example.com/help foo/bar a/b 2026/12/05 "
                        + "/home/ubuntu //comment /.env /-flag ");
        assertTrue(learned.contains("/swarm"));
        assertTrue(learned.contains("/compact"));
        assertTrue(learned.contains("/plan"));
        assertTrue(learned.contains("/help"));
        assertTrue(learned.contains("/clear"));
        assertTrue(learned.contains("/review"));
        assertTrue(learned.contains("/test"));
        assertTrue(learned.contains("/status"));
        assertTrue(learned.contains("/grill-me"));
        assertTrue(learned.contains("/v37.1"));
        assertTrue(learned.contains("/2fa"));

        assertFalse(learned.contains("/c"));
        assertFalse(learned.contains("/bar"));
        assertFalse(learned.contains("/b"));
        assertFalse(learned.contains("/12"));
        assertFalse(learned.contains("/05"));
        assertFalse(learned.contains("/home"));
        assertFalse(learned.contains("/ubuntu"));
        assertFalse(learned.contains("/comment"));
        assertFalse(learned.contains("/.env"));
        assertFalse(learned.contains("/-flag"));

        // Short 2-char commands like /q work in auto-learnable extraction too.
        assertEquals(Arrays.asList("/q"), RamblerAtMentionStore.extractAutoLearnableTokens("/q"));
        assertTrue(RamblerAtMentionStore.extractAutoLearnableTokens("https://a.b/c").isEmpty());
        assertTrue(RamblerAtMentionStore.extractAutoLearnableTokens("foo/bar").isEmpty());
        assertTrue(RamblerAtMentionStore.extractAutoLearnableTokens("2026/12/05").isEmpty());

        // 2. Active prefix extraction: triggers on standalone "/" and "/sw", never on URLs/paths.
        RamblerAtMentionStore.ActivePrefix bare = RamblerAtMentionStore.extractActivePrefix("/");
        assertNotNull(bare);
        assertEquals(RamblerAtMentionStore.PrefixKind.SLASH_COMMAND, bare.kind);
        assertEquals("/", bare.prefix);
        assertEquals(1, bare.deleteCount);

        RamblerAtMentionStore.ActivePrefix afterSpace =
                RamblerAtMentionStore.extractActivePrefix("please /");
        assertNotNull(afterSpace);
        assertEquals(RamblerAtMentionStore.PrefixKind.SLASH_COMMAND, afterSpace.kind);
        assertEquals("/", afterSpace.prefix);
        assertEquals(1, afterSpace.deleteCount);

        RamblerAtMentionStore.ActivePrefix filtered =
                RamblerAtMentionStore.extractActivePrefix("run /sw");
        assertNotNull(filtered);
        assertEquals(RamblerAtMentionStore.PrefixKind.SLASH_COMMAND, filtered.kind);
        assertEquals("/sw", filtered.prefix);
        assertEquals(3, filtered.deleteCount);

        RamblerAtMentionStore.ActivePrefix afterNewline =
                RamblerAtMentionStore.extractActivePrefix("hello\n/pl");
        assertNotNull(afterNewline);
        assertEquals(RamblerAtMentionStore.PrefixKind.SLASH_COMMAND, afterNewline.kind);
        assertEquals("/pl", afterNewline.prefix);

        // Reject URLs, mid-word slashes, dates, multi-segment paths, and double slashes
        // (including numeric/dotted/plus segments that must NEVER fall through to DIGIT/EMAIL prefix).
        assertNull(RamblerAtMentionStore.extractActivePrefix("https://"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("http:/"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("https://a.b/c"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("https://a.b/42"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("https://example.com/foo.bar"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("https://example.com/foo+bar"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("foo/bar"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("a/b"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("2026/12/"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("2026/12"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("/home/u"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("/home/user.name"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("//co"));
        assertNull(RamblerAtMentionStore.extractActivePrefix("/.env"));

        // 3. Suggestions: bare "/" ranks top frequent/recent /commands without mixing @ or phone;
        //    "/sw" filters case-insensitively without mixing @ or phone entries.
        List<RamblerAtMentionStore.Entry> entries = Arrays.asList(
                new RamblerAtMentionStore.Entry("/swarm", 6, 5000L),
                new RamblerAtMentionStore.Entry("/swift", 2, 6000L),
                new RamblerAtMentionStore.Entry("/compact", 9, 4000L),
                new RamblerAtMentionStore.Entry("/plan", 4, 7000L),
                new RamblerAtMentionStore.Entry("@swarm", 10, 9000L),
                new RamblerAtMentionStore.Entry("+8801712345678", 10, 9000L));

        assertEquals(
                Arrays.asList("/compact", "/swarm", "/plan", "/swift"),
                RamblerAtMentionStore.suggest(entries, bare, 5));

        RamblerAtMentionStore.ActivePrefix upperSw =
                RamblerAtMentionStore.extractActivePrefix("/SW");
        assertNotNull(upperSw);
        assertEquals(
                Arrays.asList("/swarm", "/swift"),
                RamblerAtMentionStore.suggest(entries, upperSw, 5));

        // 4. Pending token extraction/commit (e.g. typing "/compact" and hitting Enter).
        assertEquals("/compact", RamblerAtMentionStore.extractPendingToken("/compact"));
        assertEquals("/plan", RamblerAtMentionStore.extractPendingToken("run /plan."));
        assertNull(RamblerAtMentionStore.extractPendingToken("/"));
        assertNull(RamblerAtMentionStore.extractPendingToken("https://a.b/c"));
        assertNull(RamblerAtMentionStore.extractPendingToken("foo/bar"));
        assertNull(RamblerAtMentionStore.extractPendingToken("/home/ubuntu"));

        // 5. Prefix replacement replaces active "/..." prefix cleanly (just like @mention).
        assertEquals("run /swarm ",
                RamblerAtMentionStripRuntime.applyPrefixReplacement("run /sw", "/swarm", false, false));
        assertEquals("/plan ",
                RamblerAtMentionStripRuntime.applyPrefixReplacement("/", "/plan", false, false));
        assertEquals("foo/bar",
                RamblerAtMentionStripRuntime.applyPrefixReplacement("foo/bar", "/bar", false, false));

        // 6. Sensitive-field fail-closed gating returns null for slash commands.
        assertNull(RamblerAtMentionStripRuntime.resolveCandidatesForInput(
                null, "/sw", "", 5, false, true));

        // 7. Store persistence serialization round-trips /commands alongside @mentions and phones.
        String serialized = RamblerAtMentionStore.serializeEntries(entries);
        List<RamblerAtMentionStore.Entry> deserialized =
                RamblerAtMentionStore.deserializeEntries(serialized);
        assertEquals(entries.size(), deserialized.size());
        assertTrue(deserialized.get(0).isSlashCommand());
        assertEquals("/swarm", deserialized.get(0).token);
    }
}
