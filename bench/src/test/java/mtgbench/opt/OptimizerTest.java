package mtgbench.opt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;

import org.junit.jupiter.api.Test;

import mtgbench.deck.DeckList;
import mtgbench.schedule.GameSpec;
import mtgbench.schedule.Scheduler;
import mtgbench.stats.GameRecord;
import mtgbench.stats.GameRecord.PlayerRecord;
import mtgbench.stats.Objective;

/** The search loop against a simulated engine: decks win with a chance set by their cards, and luck by seed. */
class OptimizerTest {
    private static final DeckList START = new DeckList(new TreeMap<>(),
            new TreeMap<>(Map.of("Bad", 4, "Filler", 52, "Okay", 4)));

    /** Simulated games: game {@code id} with seed {@code s} is won when its luck is under the deck's win chance. */
    static final class SimEngine implements Optimizer.Engine {
        final Map<String, DeckList> decks = new HashMap<>();
        final Map<String, List<GameRecord>> runs = new HashMap<>();
        final ToDoubleFunction<DeckList> winChance;
        final Set<String> illegal;
        int gamesPlayed;

        SimEngine(ToDoubleFunction<DeckList> winChance, Set<String> illegal) {
            this.winChance = winChance;
            this.illegal = illegal;
            decks.put("start", START);
        }

        @Override
        public String prepare(String id, DeckList deck, List<String> comments) {
            for (String c : illegal) {
                if (deck.count(c) > 0) {
                    return c + " is not allowed";
                }
            }
            decks.put(id, deck);
            return null;
        }

        @Override
        public List<GameRecord> play(String run, String deckId, long seed, int games) {
            DeckList deck = decks.get(deckId);
            List<GameRecord> recorded = runs.computeIfAbsent(run, k -> new ArrayList<>());
            Set<Integer> done = new java.util.HashSet<>();
            recorded.forEach(g -> done.add(g.gameId()));
            double p = winChance.applyAsDouble(deck);
            for (GameSpec spec : Scheduler.gauntlet(2, games, seed)) {
                if (done.contains(spec.gameId())) {
                    continue;
                }
                double luck = (Scheduler.gameSeed(spec.seed(), 7) >>> 11) / (double) (1L << 53);
                boolean win = luck < p;
                TreeMap<String, GameRecord.CardUse> cards = new TreeMap<>();
                deck.main().keySet().forEach(c -> cards.put(c, new GameRecord.CardUse(1, 0, 1)));
                recorded.add(new GameRecord("sim", spec.gameId(), "gauntlet", "constructed", spec.matchup(), "m",
                        spec.seed(), List.of(
                        new PlayerRecord(0, deckId, true, spec.targetOnPlay(), 0, 20, null, null, null, null, null,
                                null, null, cards),
                        new PlayerRecord(1, "O", false, !spec.targetOnPlay(), 0, 20, null)),
                        win ? 0 : 1, win ? GameRecord.WIN : GameRecord.LOSS, null, 10, 1, "x", null));
                gamesPlayed++;
            }
            return List.copyOf(recorded);
        }
    }

    private static Optimizer.Settings settings(int games, List<String> pool, Set<String> locked) {
        return new Optimizer.Settings(Objective.parse("score"), Objective.Context.gauntlet(List.of(1.0, 1.0)), games, 2,
                3, 2, 5, 2, 0.95, 500, 42, pool, locked, card -> card.equals("Filler") ? Integer.MAX_VALUE : 4);
    }

    private static double cardValue(DeckList d) {
        return 0.45 + 0.06 * d.count("Good") - 0.03 * d.count("Bad");
    }

    @Test
    void stagesAreAQuarterAHalfAndAllInWholeSteps() {
        assertEquals(List.of(26, 50, 100), settings(100, List.of(), Set.of()).stages());
        assertEquals(List.of(2, 4), settings(4, List.of(), Set.of()).stages());
        assertEquals(List.of(2), settings(2, List.of(), Set.of()).stages());
    }

    @Test
    void findsTheGoodSwapAndConfirmsIt() throws Exception {
        SimEngine engine = new SimEngine(OptimizerTest::cardValue, Set.of());
        List<String> log = new ArrayList<>();
        Optimizer.Outcome o = new Optimizer(engine, settings(200, List.of("Good"), Set.of()), log::add)
                .run(START, its -> {});
        assertTrue(o.accepted().contains("-2 Bad, +2 Good"), o.accepted() + "\n" + String.join("\n", log));
        assertEquals(0, o.finalList().count("Bad"), "both swaps of Bad for Good: " + o.accepted());
        assertEquals(4, o.finalList().count("Good"));
        assertNotNull(o.confirmation());
        assertEquals("better", o.confirmation().verdict());
        assertEquals(60, o.finalList().main().values().stream().mapToInt(Integer::intValue).sum(), "60 cards kept");
    }

    @Test
    void acceptsNothingWhenNoSwapMatters() throws Exception {
        SimEngine engine = new SimEngine(d -> 0.5, Set.of());
        Optimizer.Outcome o = new Optimizer(engine, settings(100, List.of("Good"), Set.of()), s -> {})
                .run(START, its -> {});
        assertEquals(List.of(), o.accepted());
        assertNull(o.confirmation());
        assertEquals("start", o.finalDeck());
        assertTrue(o.stopReason().contains("2 iterations in a row"), o.stopReason());
        assertEquals(2, o.iterations().size());
        // The second iteration tries different swaps from the first.
        Set<String> first = new java.util.HashSet<>(), second = new java.util.HashSet<>();
        o.iterations().get(0).candidates().forEach(d -> first.add(d.move()));
        o.iterations().get(1).candidates().forEach(d -> second.add(d.move()));
        first.retainAll(second);
        assertTrue(first.isEmpty(), "no swap is raced twice against the same incumbent: " + first);
    }

    @Test
    void illegalCandidatesAreSkippedAndLockedCardsStay() throws Exception {
        SimEngine engine = new SimEngine(OptimizerTest::cardValue, Set.of("Good"));
        Optimizer.Outcome o = new Optimizer(engine, settings(100, List.of("Good"), Set.of("Bad")), s -> {})
                .run(START, its -> {});
        Optimizer.Iteration it = o.iterations().get(0);
        assertTrue(it.candidates().stream().anyMatch(d -> d.outcome().startsWith("invalid: Good is not allowed")),
                it.toString());
        assertTrue(it.candidates().stream().noneMatch(d -> d.move().startsWith("-2 Bad")), "Bad is locked: " + it);
        assertEquals(4, o.finalList().count("Bad"));
    }

    @Test
    void rerunningOverTheSameGamesMakesTheSameDecisionsWithoutNewGames() throws Exception {
        SimEngine engine = new SimEngine(OptimizerTest::cardValue, Set.of());
        Optimizer.Outcome first = new Optimizer(engine, settings(100, List.of("Good"), Set.of()), s -> {})
                .run(START, its -> {});
        int played = engine.gamesPlayed;
        Optimizer.Outcome again = new Optimizer(engine, settings(100, List.of("Good"), Set.of()), s -> {})
                .run(START, its -> {});
        assertEquals(played, engine.gamesPlayed, "everything was already recorded");
        assertEquals(first, again);
    }
}
