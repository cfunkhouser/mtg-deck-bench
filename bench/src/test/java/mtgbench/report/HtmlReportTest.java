package mtgbench.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mtgbench.config.BenchConfig;
import mtgbench.config.BenchConfig.DeckRef;
import mtgbench.config.Format;
import mtgbench.run.RunManifest;
import mtgbench.stats.Aggregator;
import mtgbench.stats.GameRecord;
import mtgbench.stats.GameRecord.PlayerRecord;
import mtgbench.stats.Summary;

class HtmlReportTest {
    @TempDir
    Path dir;

    private static int nextId;

    private static GameRecord game(int matchup, String opponent, String outcome, String lossReason) {
        boolean win = outcome.equals(GameRecord.WIN);
        List<PlayerRecord> players = List.of(
                new PlayerRecord(0, "T", true, nextId % 2 == 0, 0, 20, win ? null : lossReason, 1, 3, 0),
                new PlayerRecord(1, opponent, false, nextId % 2 == 1, 1, 0, win ? lossReason : null, 1, 4, 0));
        return new GameRecord("r", nextId++, "gauntlet", "commander", matchup, "T vs " + opponent, 0, players,
                null, outcome, null, 18, 100, "x", null);
    }

    private static List<GameRecord> games() {
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < 7; i++) g.add(game(0, "A <b>", GameRecord.WIN, "LifeReachedZero"));
        for (int i = 0; i < 3; i++) g.add(game(0, "A <b>", GameRecord.LOSS, "Milled"));
        g.add(game(0, "A <b>", GameRecord.TIMEOUT, null));
        for (int i = 0; i < 4; i++) g.add(game(1, "Brew", GameRecord.WIN, "CommanderDamage"));
        for (int i = 0; i < 4; i++) g.add(game(1, "Brew", GameRecord.LOSS, "LifeReachedZero"));
        return g;
    }

    private RunManifest manifest() {
        BenchConfig c = new BenchConfig(BenchConfig.Mode.GAUNTLET, Format.COMMANDER, 10,
                new DeckRef(dir.resolve("t.txt"), 1.0),
                List.of(new DeckRef(dir.resolve("a.txt"), 1.0), new DeckRef(dir.resolve("b.txt"), 1.0)),
                null, 20, 600, 7, 2, dir, true, 0.05, false, null, null);
        return new RunManifest("run-1", "0.1", "2.0.16", c, List.of(
                new RunManifest.DeckInfo("target", "T", dir.resolve("t.txt"), "abc", List.of()),
                new RunManifest.DeckInfo("opponent", "A <b>", dir.resolve("a.txt"), "def", List.of()),
                new RunManifest.DeckInfo("opponent", "Brew", dir.resolve("b.txt"), "ghi", List.of())));
    }

    @Test
    void linksPreferAPageOverRawData() {
        assertEquals(Optional.of("https://magic.wizards.com/en/news/decklists"), DeckLinks.fromHeader(List.of(
                "# Necron Dynasties", "# 40K, released 2022-10-07",
                "# From https://mtgjson.com/api/v5/decks/NecronDynasties_40K.json",
                "# Source: https://magic.wizards.com/en/news/decklists", "", "Commander", "1 Szarekh")));
        assertEquals(Optional.of("https://archidekt.com/decks/27883780"), DeckLinks.fromHeader(List.of(
                "# Klingon Fury", "# From https://archidekt.com/decks/27883780", "", "1 Worf")));
        assertEquals(Optional.of("https://mtgjson.com/x.json"), DeckLinks.fromHeader(List.of(
                "# From https://mtgjson.com/x.json", "1 Card")));
        assertEquals(Optional.empty(), DeckLinks.fromHeader(List.of("4 Lightning Bolt", "# https://late.example")));
    }

    @Test
    void linksComeFromTheDeckFiles() throws IOException {
        Files.writeString(dir.resolve("t.txt"), "# Target\n# Source: https://example.com/t?a=1&b=2\n\n1 Card\n");
        Files.writeString(dir.resolve("a.txt"), "# From https://archidekt.com/decks/1\n1 Card\n");
        Files.writeString(dir.resolve("b.txt"), "1 Card\n");
        Map<String, String> links = DeckLinks.forManifest(manifest(), dir.resolve("results/run-1"));
        assertEquals(Map.of("T", "https://example.com/t?a=1&b=2", "A <b>", "https://archidekt.com/decks/1"), links);
    }

    @Test
    void recordedLinksWinAndMovedDeckFilesAreFound() throws IOException {
        // A run recorded in a container: its deck paths don't exist here, but the decks sit in this
        // checkout under the same relative path.
        Path checkout = dir.resolve("checkout");
        Files.createDirectories(checkout.resolve("precons/commander"));
        Files.writeString(checkout.resolve("precons/commander/x.txt"), "# Source: https://example.com/x\n1 Card\n");
        RunManifest m = new RunManifest("old", "0.1", "2.0.16", manifest().config(), List.of(
                new RunManifest.DeckInfo("target", "X", Path.of("/work/precons/commander/x.txt"), "h", List.of()),
                new RunManifest.DeckInfo("opponent", "Y", Path.of("/work/y.txt"), "h", List.of(),
                        "https://archidekt.com/decks/9"),
                new RunManifest.DeckInfo("opponent", "Z", Path.of("/work/gone.txt"), "h", List.of())));
        Map<String, String> links = DeckLinks.forManifest(m, checkout.resolve("results/old"));
        assertEquals(Map.of("X", "https://example.com/x", "Y", "https://archidekt.com/decks/9"), links);
    }

    @Test
    void oldManifestsWithoutLinksStillRead() throws IOException {
        RunManifest m = manifest();
        m.write(dir);
        String yaml = Files.readString(dir.resolve(RunManifest.FILE));
        assertFalse(yaml.contains("url:"), "no url key when the deck file names none");
        assertEquals(m, RunManifest.read(dir));

        RunManifest linked = new RunManifest("run-1", "0.1", "2.0.16", m.config(), List.of(
                new RunManifest.DeckInfo("target", "T", dir.resolve("t.txt"), "abc", List.of(), "https://e.com/t")));
        linked.write(dir);
        assertEquals(linked, RunManifest.read(dir));
    }

    @Test
    void gauntletPageLinksDecksEscapesAndExplainsEveryTerm() {
        RunManifest m = manifest();
        Summary s = Aggregator.gauntlet("run-1", "T", m.opponentNames(), m.opponentWeights(), games());
        String html = HtmlReport.render(s, m, Map.of("T", "https://example.com/t?a=1&b=2",
                "A <b>", "https://archidekt.com/decks/1"));

        assertTrue(html.contains("<a class=\"deck\" href=\"https://example.com/t?a=1&amp;b=2\""), "target is linked");
        assertTrue(html.contains("href=\"https://archidekt.com/decks/1\" target=\"_blank\" rel=\"noopener noreferrer\">"
                + "A &lt;b&gt;</a>"), "opponent is linked and escaped");
        assertFalse(html.contains("A <b>"), "names are escaped everywhere");
        assertTrue(html.contains("<span class=\"deck nolink\""), "a deck without a source says so");

        // Same sections as summary.md.
        for (String section : List.of("Score", "Commander", "Mulligans", "How games ended", "Game length",
                "Overall", "Forge's AI")) {
            assertTrue(html.contains(section), section);
        }
        assertTrue(html.contains("70.0% ["), "win rate with CI, formatted as in the Markdown");
        assertTrue(html.contains("class=\"data\""), "sortable tables");
        assertTrue(html.contains("<tr class=\"filters\">"), "per-column filters");
        assertTrue(html.contains("<script>"), "client-side sorting and filtering");

        assertEveryTermExplained(html);
        assertTrue(html.contains("id=\"g-reason-milled\""), "loss reasons that appear are explained");
        assertTrue(html.contains("id=\"g-flag\""), "the A matchup is flagged (1 timeout of 11)");
        assertFalse(html.contains("id=\"g-podscore\""), "pod-only terms are left out of a gauntlet report");
        assertFalse(html.contains("id=\"cards\""), "no card section without card tracking");
    }

    @Test
    void cardSectionIsEscapedAndExplained() {
        RunManifest m = manifest();
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            boolean win = i % 2 == 0;
            java.util.SortedMap<String, GameRecord.CardUse> cards = new java.util.TreeMap<>();
            cards.put("Forest", new GameRecord.CardUse(3, 1, 2));
            if (win || i == 1) {
                cards.put("Fire <i>", new GameRecord.CardUse(0, 1, 1));
            }
            g.add(new GameRecord("r", i, "gauntlet", "commander", 0, "T vs A", 0, List.of(
                    new PlayerRecord(0, "T", true, i % 2 == 0, 0, 20, win ? null : "LifeReachedZero", 1, 3, 0,
                            null, null, null, cards),
                    new PlayerRecord(1, "A <b>", false, i % 2 == 1, 0, 0, win ? "LifeReachedZero" : null, 1, 3, 0)),
                    win ? 0 : 1, win ? GameRecord.WIN : GameRecord.LOSS, null, 18, 100, "x", null));
        }
        Summary s = Aggregator.gauntlet("run-1", "T", m.opponentNames(), m.opponentWeights(), g);
        String html = HtmlReport.render(s, m, Map.of());
        assertTrue(html.contains("<h2 id=\"cards\">Cards</h2>"), "card section");
        assertTrue(html.contains("Fire &lt;i&gt;"), "card names are escaped");
        assertFalse(html.contains("Fire <i>"));
        assertTrue(html.contains("+75.0 ± "), "in-hand effect: won 3 of 4 with it in hand, 0 of 2 without");
        assertTrue(html.contains("id=\"g-effect\""));
        assertEveryTermExplained(html);
    }

    @Test
    void podPageExplainsPodTerms() {
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            boolean won = i % 3 == 0;
            g.add(new GameRecord("r", i, "pod", "constructed", 0, "pod", 0, List.of(
                    new PlayerRecord(i % 3, "T", true, i % 3 == 0, 0, 20, won ? null : "LifeReachedZero",
                            null, null, null, won ? 1 : 2, won ? null : 6, won ? null : (i % 3 + 1) % 3),
                    new PlayerRecord((i + 1) % 3, "B", false, false, 0, 0, "LifeReachedZero",
                            null, null, null, won ? 2 : 3, 5, null),
                    new PlayerRecord((i + 2) % 3, "C", false, false, 0, 10, won ? "Poisoned" : null,
                            null, null, null, won ? 3 : 1, null, null)),
                    won ? i % 3 : (i + 2) % 3, won ? GameRecord.WIN : GameRecord.LOSS, null, 18, 100, "x", null));
        }
        Summary s = Aggregator.pod("r", "T", List.of("B", "C"), g);
        String html = HtmlReport.render(s, null, Map.of("C", "https://example.com/c"));
        assertTrue(html.contains("Pod score"));
        assertTrue(html.contains("Wins by deck"));
        assertTrue(html.contains("href=\"https://example.com/c\""), "pod deck names are linked too");
        assertTrue(html.contains("id=\"g-fair\""));
        assertFalse(html.contains("id=\"g-weight\""));
        assertEveryTermExplained(html);
    }

    private static void assertEveryTermExplained(String html) {
        Set<String> ids = new HashSet<>();
        Matcher id = Pattern.compile("id=\"([^\"]+)\"").matcher(html);
        while (id.find()) {
            ids.add(id.group(1));
        }
        Matcher ref = Pattern.compile("href=\"#([^\"]+)\"").matcher(html);
        while (ref.find()) {
            assertTrue(ids.contains(ref.group(1)), "link to #" + ref.group(1) + " has no target");
        }
    }
}
