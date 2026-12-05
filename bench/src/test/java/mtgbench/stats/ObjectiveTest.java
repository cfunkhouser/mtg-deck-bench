package mtgbench.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import mtgbench.stats.GameRecord.PlayerRecord;

class ObjectiveTest {
    private static int nextId;

    static GameRecord game(int matchup, String outcome, boolean onPlay, int turns, int mulligans) {
        List<PlayerRecord> players = List.of(
                new PlayerRecord(0, "T", true, onPlay, mulligans, 20, null),
                new PlayerRecord(1, "B" + matchup, false, !onPlay, 0, 20, null));
        return new GameRecord("r", nextId++, "gauntlet", "constructed", matchup, "T vs B", 0, players,
                null, outcome, null, turns, 100, "x", null);
    }

    private static List<GameRecord> gauntlet() {
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < 6; i++) g.add(game(0, GameRecord.WIN, i % 2 == 0, 8 + i, i % 3 == 0 ? 1 : 0));
        for (int i = 0; i < 4; i++) g.add(game(0, GameRecord.LOSS, i % 2 == 1, 12, 0));
        for (int i = 0; i < 2; i++) g.add(game(1, GameRecord.WIN, true, 10, 0));
        for (int i = 0; i < 5; i++) g.add(game(1, GameRecord.LOSS, false, 14, 1));
        g.add(game(1, GameRecord.DRAW, true, 20, 0));
        g.add(game(1, GameRecord.TIMEOUT, false, 40, 0));
        return g;
    }

    @Test
    void parsesSignedWeightedTerms() {
        Objective o = Objective.parse(" Score - 0.5*rounds + 2 worst -timeouts");
        assertEquals(List.of(new Objective.Term(1, Objective.Metric.SCORE), new Objective.Term(-0.5, Objective.Metric.ROUNDS),
                new Objective.Term(2, Objective.Metric.WORST), new Objective.Term(-1, Objective.Metric.TIMEOUTS)), o.terms());
        assertEquals(List.of(new Objective.Term(-1, Objective.Metric.ROUNDS)), Objective.parse("-rounds").terms());
    }

    @Test
    void rejectsWhatItCannotRead() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Objective.parse("score rounds")).getMessage()
                .contains("at 'rounds'"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Objective.parse("speed")).getMessage()
                .contains("unknown metric 'speed'"));
        assertThrows(IllegalArgumentException.class, () -> Objective.parse(""));
        assertThrows(IllegalArgumentException.class, () -> Objective.parse("score +"));
        assertThrows(IllegalArgumentException.class, () -> Objective.parse("2*"));
    }

    @Test
    void metricsAgreeWithTheSummary() {
        List<GameRecord> g = gauntlet();
        List<Double> weights = List.of(3.0, 1.0);
        Summary s = Aggregator.gauntlet("r", "T", List.of("B0", "B1"), weights, g);
        Objective.Context ctx = Objective.Context.gauntlet(weights);

        assertEquals(s.score(), Objective.parse("score").evaluate(ctx, g), 1e-9);
        assertEquals(100 * s.overall().rate(), Objective.parse("winrate").evaluate(ctx, g), 1e-9);
        assertEquals(s.unweightedMean(), Objective.parse("mean").evaluate(ctx, g), 1e-9);
        assertEquals(100 * s.matchups().get(1).all().rate(), Objective.parse("worst").evaluate(ctx, g), 1e-9);
        assertEquals(100 * s.timeoutRate(), Objective.parse("timeouts").evaluate(ctx, g), 1e-9);
        // Rounds over all decided games: the matchups' averages weighted by their decided games.
        double r0 = s.matchups().get(0).avgRounds(), r1 = s.matchups().get(1).avgRounds();
        assertEquals((10 * r0 + 8 * r1) / 18, Objective.parse("rounds").evaluate(ctx, g), 1e-9);
        // On the play: wins 3 + 2 and a draw; decided games 3 + 2 (losses) + 2 + 1 (the draw).
        assertEquals(100 * (5 + 0.5) / 8, Objective.parse("onplay").evaluate(ctx, g), 1e-9);
        assertEquals(100 * 7.0 / 18, Objective.parse("mulligans").evaluate(ctx, g), 1e-9);
        assertEquals(Objective.parse("score").evaluate(ctx, g) - 2 * Objective.parse("rounds").evaluate(ctx, g),
                Objective.parse("score - 2*rounds").evaluate(ctx, g), 1e-9);
    }

    @Test
    void undefinedMetricsMakeTheObjectiveUndefined() {
        List<GameRecord> g = gauntlet();
        Objective.Context ctx = Objective.Context.gauntlet(List.of(1.0, 1.0));
        assertNull(Objective.parse("placement").evaluate(ctx, g), "placement is for pods");
        assertNull(Objective.parse("score + firstcast").evaluate(ctx, g), "no commander casts recorded");
        assertNull(Objective.parse("winrate").evaluate(ctx, List.of(game(0, GameRecord.TIMEOUT, true, 40, 0))));
    }

    @Test
    void podScoreAndPlacementAgreeWithTheSummary() {
        List<GameRecord> g = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            boolean won = i % 3 == 0;
            g.add(new GameRecord("r", i, "pod", "constructed", 0, "pod", 0, List.of(
                    new PlayerRecord(i % 3, "T", true, i % 3 == 0, 0, 20, won ? null : "LifeReachedZero",
                            null, null, null, won ? 1 : 2 + i % 2, won ? null : 6, null),
                    new PlayerRecord((i + 1) % 3, "B", false, false, 0, 0, "LifeReachedZero",
                            null, null, null, won ? 2 : 1, 5, null),
                    new PlayerRecord((i + 2) % 3, "C", false, false, 0, 10, "Poisoned",
                            null, null, null, 3, null, null)),
                    won ? i % 3 : (i + 1) % 3, won ? GameRecord.WIN : GameRecord.LOSS, null, 18, 100, "x", null));
        }
        Summary s = Aggregator.pod("r", "T", List.of("B", "C"), g);
        Objective.Context ctx = Objective.Context.pod(3);
        assertEquals(s.score(), Objective.parse("score").evaluate(ctx, g), 1e-9);
        assertEquals(s.pod().meanPlacement(), Objective.parse("placement").evaluate(ctx, g), 1e-9);
        assertEquals(Objective.parse("winrate").evaluate(ctx, g), Objective.parse("worst").evaluate(ctx, g));
    }
}
