package mtgbench.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import mtgbench.stats.GameRecord.PlayerRecord;

class ComparisonTest {
    private static final Objective WINRATE = Objective.parse("winrate");
    private static final Objective.Context CTX = Objective.Context.gauntlet(List.of(1.0, 1.0));
    private static final List<String> NAMES = List.of("B0", "B1");

    private static GameRecord game(int id, String outcome) {
        List<PlayerRecord> players = List.of(
                new PlayerRecord(0, "T", true, id % 2 == 0, 0, 20, null),
                new PlayerRecord(1, "B", false, id % 2 == 1, 0, 20, null));
        return new GameRecord("r", id, "gauntlet", "constructed", id % 2, "T vs B", id, players,
                null, outcome, null, 10, 100, "x", null);
    }

    /** Games 0..n-1; game i is won when {@code luck[i] < p}: two decks share luck when they share the array. */
    private static List<GameRecord> run(double[] luck, double p) {
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < luck.length; i++) {
            g.add(game(i, luck[i] < p ? GameRecord.WIN : GameRecord.LOSS));
        }
        return g;
    }

    private static double[] luck(int n, long seed) {
        Random r = new Random(seed);
        double[] l = new double[n];
        for (int i = 0; i < n; i++) {
            l[i] = r.nextDouble();
        }
        return l;
    }

    @Test
    void identicalRunsDifferByExactlyZero() {
        List<GameRecord> a = run(luck(200, 1), 0.5);
        Comparison.Result r = Comparison.compare(WINRATE, CTX, NAMES, a, a, true, 500, 3);
        assertEquals(0.0, r.difference().value());
        assertEquals(0.0, r.difference().ciLow());
        assertEquals(0.0, r.difference().ciHigh());
        assertEquals("unclear", r.verdict());
        assertEquals(0.5, r.probabilityBBetter(), "every resample ties");
        assertEquals(1.0, r.sameOutcomeShare());
        assertEquals(1.0, r.outcomeCorrelation(), 1e-9);
        assertEquals(200, r.gamesA());
        assertEquals(2, r.matchups().size());
    }

    @Test
    void aClearlyBetterDeckIsCalledBetter() {
        double[] l = luck(200, 2);
        Comparison.Result r = Comparison.compare(WINRATE, CTX, NAMES, run(l, 0.3), run(l, 0.7), true, 1000, 3);
        assertEquals("better", r.verdict());
        assertTrue(r.probabilityBBetter() > 0.99);
        assertTrue(r.difference().ciLow() > 0 && r.difference().ciLow() < r.difference().value());
        Comparison.Result reverse = Comparison.compare(WINRATE, CTX, NAMES, run(l, 0.7), run(l, 0.3), true, 1000, 3);
        assertEquals("worse", reverse.verdict());
    }

    @Test
    void pairingNarrowsTheIntervalWhenLuckIsShared() {
        double[] l = luck(400, 3);
        List<GameRecord> a = run(l, 0.50), b = run(l, 0.55);
        Comparison.Result paired = Comparison.compare(WINRATE, CTX, NAMES, a, b, true, 2000, 5);
        Comparison.Result unpaired = Comparison.compare(WINRATE, CTX, NAMES, a, b, false, 2000, 5);
        double pw = paired.difference().ciHigh() - paired.difference().ciLow();
        double uw = unpaired.difference().ciHigh() - unpaired.difference().ciLow();
        assertTrue(pw < uw / 2, "paired " + pw + " vs unpaired " + uw);
        assertEquals(paired.difference().value(), unpaired.difference().value(), 1e-9, "same point estimate");
        assertNull(unpaired.sameOutcomeShare());
        assertTrue(paired.outcomeCorrelation() > 0.8);
    }

    @Test
    void independentLuckGivesLowCorrelation() {
        Comparison.Result r = Comparison.compare(WINRATE, CTX, NAMES, run(luck(400, 4), 0.5), run(luck(400, 5), 0.5),
                true, 500, 5);
        assertTrue(Math.abs(r.outcomeCorrelation()) < 0.15, String.valueOf(r.outcomeCorrelation()));
    }

    @Test
    void pairsOnlyGamesBothRunsRecorded() {
        List<GameRecord> a = run(luck(100, 6), 0.5);
        List<GameRecord> b = new ArrayList<>(run(luck(100, 6), 0.5).subList(0, 80));
        Comparison.Result r = Comparison.compare(WINRATE, CTX, NAMES, a, b, true, 200, 1);
        assertEquals(80, r.gamesA());
        assertEquals(80, r.gamesB());
        assertEquals(20, r.unpairedGames());
    }

    @Test
    void sameSeedSameIntervals() {
        double[] l = luck(100, 7);
        Comparison.Result x = Comparison.compare(WINRATE, CTX, NAMES, run(l, 0.4), run(l, 0.6), true, 300, 9);
        Comparison.Result y = Comparison.compare(WINRATE, CTX, NAMES, run(l, 0.4), run(l, 0.6), true, 300, 9);
        assertEquals(x, y);
    }

    @Test
    void undefinedObjectiveHasNoVerdict() {
        List<GameRecord> a = run(luck(10, 8), 0.5);
        Comparison.Result r = Comparison.compare(Objective.parse("placement"), CTX, NAMES, a, a, true, 100, 1);
        assertNull(r.a().value());
        assertNull(r.verdict());
    }
}
