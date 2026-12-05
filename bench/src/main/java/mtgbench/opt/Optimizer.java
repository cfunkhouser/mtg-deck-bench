package mtgbench.opt;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import mtgbench.deck.DeckList;
import mtgbench.schedule.Scheduler;
import mtgbench.stats.Aggregator;
import mtgbench.stats.Comparison;
import mtgbench.stats.GameRecord;
import mtgbench.stats.Objective;
import mtgbench.stats.Summary.CardSummary;

/**
 * Improves a deck by greedy local search over card swaps, deciding with paired comparisons.
 *
 * <p>Each iteration:
 * <ol>
 *   <li>plays the incumbent (the best deck so far) at full size on a <b>fresh seed</b>, so no accepted change
 *       is judged on the same games as an earlier one;
 *   <li>takes up to {@code candidates} swaps from {@link Proposer}, ranked by the incumbent's card statistics,
 *       skipping swaps that make an illegal deck;
 *   <li><b>races</b> them on the same seed, so their games pair up with the incumbent's: each stage plays more
 *       games (a quarter, a half, then all of the incumbent's). After each early stage a candidate whose interval
 *       of B − A is below 0 is dropped, and of the rest the better half by estimate goes on;
 *   <li>after the last stage, accepts the best candidate whose interval of B − A is above 0, if any. Its
 *       reverse swap is never tried again.
 * </ol>
 * Only the last stage can accept, and its intervals are Bonferroni-corrected for the number of candidates, so the
 * chance of accepting a swap that doesn't help stays near {@code 1 − confidence} per iteration. Early stages only
 * drop candidates, which can't make a false acceptance more likely. (The finalist's games include the ones that
 * picked it, which flatters it a little; the confirmation corrects for that.)
 * Search stops after {@code iterations}, after {@code patience} iterations in a row without an accepted swap,
 * or when no untried swap is left. If anything was accepted, a <b>confirmation</b> plays the final deck
 * against the starting deck on another fresh seed and reports that comparison at plain 95%: it is the
 * unbiased measure of the whole change, since the search picked swaps that happened to look good.
 *
 * <p>Deterministic given the games recorded so far: rerunning with the same settings over the same
 * directory replays the same decisions and plays only missing games, which is how {@code --resume} works.
 */
public final class Optimizer {

    /** Plays games and checks decks: Forge in production, a simulation in tests. */
    public interface Engine {
        /**
         * Writes deck {@code id} and checks it can be played (cards known, legal if checked).
         *
         * @return null if it can, else the problem
         */
        String prepare(String id, DeckList deck, List<String> comments) throws IOException;

        /**
         * Plays deck {@code deckId} ("start" or a prepared id) against the opponents with {@code seed}, {@code games}
         * per matchup (pod: in total), in run directory {@code run}, keeping games already recorded there.
         *
         * @return every game recorded in that run
         */
        List<GameRecord> play(String run, String deckId, long seed, int games) throws IOException, InterruptedException;
    }

    /**
     * @param games       full size: games per matchup (pod: in total) for the incumbent and the last stage
     * @param step        game counts are multiples of this: 2 (gauntlet, for play/draw balance) or the table size
     * @param candidates  swaps raced per iteration
     * @param copies      copies moved by one swap
     * @param confidence  wanted overall confidence per iteration, e.g. 0.95
     * @param maxCopies   copies a deck may have of a card
     */
    public record Settings(Objective objective, Objective.Context context, int games, int step, int candidates,
                           int copies, int iterations, int patience, double confidence, int resamples, long seed,
                           List<String> pool, Set<String> locked, ToIntFunction<String> maxCopies) {
        public Settings {
            pool = List.copyOf(pool);
            locked = Set.copyOf(locked);
        }

        /** A quarter, a half and all of {@code games}, rounded up to whole steps, without repeats. */
        public List<Integer> stages() {
            LinkedHashSet<Integer> s = new LinkedHashSet<>();
            for (int div : new int[] {4, 2, 1}) {
                int n = Math.max(step, (games / div + step - 1) / step * step);
                s.add(Math.min(n, games));
            }
            return new ArrayList<>(s);
        }

        public long iterationSeed(int iteration) {
            return Scheduler.gameSeed(seed, 1_000_000 + iteration);
        }

        public long confirmationSeed() {
            return Scheduler.gameSeed(seed, 2_000_000);
        }
    }

    /** What happened to one candidate. */
    public record Decision(int iteration, String id, String move, String outcome, Integer gamesPerMatchup,
                           Comparison.Estimate difference, Double probabilityBetter) {}

    /** One iteration: the incumbent's objective on this iteration's seed and every candidate's fate. */
    public record Iteration(int iteration, long seed, String incumbent, Double incumbentValue,
                            List<Decision> candidates, String accepted) {}

    /**
     * @param finalDeck    the best deck found ("start" if nothing was accepted)
     * @param accepted     swaps accepted, in order
     * @param confirmation the final deck against the start on a fresh seed, or null if nothing was accepted
     * @param stopReason   why the search ended
     */
    public record Outcome(List<Iteration> iterations, String finalDeck, DeckList finalList, List<String> accepted,
                          Comparison.Result confirmation, String stopReason) {}

    private final Engine engine;
    private final Settings s;
    private final Consumer<String> log;

    public Optimizer(Engine engine, Settings settings, Consumer<String> log) {
        this.engine = engine;
        this.s = settings;
        this.log = log;
    }

    /**
     * @param onIteration called after each iteration with everything so far (to write progress files)
     */
    public Outcome run(DeckList start, Consumer<List<Iteration>> onIteration) throws IOException, InterruptedException {
        List<Integer> stages = s.stages();
        DeckList incumbent = start;
        String incumbentId = "start";
        Set<Proposer.Move> neverAgain = new HashSet<>();
        Set<Proposer.Move> tried = new HashSet<>();
        List<Iteration> iterations = new ArrayList<>();
        List<String> accepted = new ArrayList<>();
        int sinceAccept = 0;
        String stop = "reached " + s.iterations() + " iterations";

        for (int it = 1; it <= s.iterations(); it++) {
            long seed = s.iterationSeed(it);
            String dir = String.format(Locale.ROOT, "i%02d", it);
            log.accept(String.format(Locale.ROOT, "Iteration %d: playing the incumbent (%s), %d games%s", it,
                    incumbentId, s.games(), s.context().pod() ? "" : " per matchup"));
            List<GameRecord> base = engine.play(dir + "/incumbent", incumbentId, seed, s.games());
            Double baseValue = s.objective().evaluate(s.context(), base);
            List<CardSummary> cards = Aggregator.cards(base);

            Set<Proposer.Move> tabu = new HashSet<>(tried);
            tabu.addAll(neverAgain);
            List<Candidate> pending = new ArrayList<>();
            List<Decision> decisions = new ArrayList<>();
            int n = 0;
            while (pending.size() < s.candidates()) {
                List<Proposer.Move> moves = Proposer.propose(incumbent, cards, s.pool(), s.locked(), s.maxCopies(),
                        s.copies(), tabu, 1);
                if (moves.isEmpty()) {
                    break;
                }
                Proposer.Move m = moves.get(0);
                tabu.add(m);
                tried.add(m);
                String id = String.format(Locale.ROOT, "%s-c%d", dir, ++n);
                DeckList list = incumbent.swap(m.out(), m.in(), m.copies());
                String problem = engine.prepare(id, list, List.of("Candidate " + id + ": " + m,
                        "Made by mtgbench optimize from " + incumbentId));
                if (problem != null) {
                    decisions.add(new Decision(it, id, m.toString(), "invalid: " + problem, null, null, null));
                    continue;
                }
                pending.add(new Candidate(id, m, list));
            }
            if (pending.isEmpty()) {
                iterations.add(new Iteration(it, seed, incumbentId, baseValue, decisions, null));
                onIteration.accept(iterations);
                stop = "no untried swap was left";
                break;
            }

            double conf = 1 - (1 - s.confidence()) / pending.size();
            List<Candidate> alive = new ArrayList<>(pending);
            Candidate winner = null;
            for (int st = 0; st < stages.size() && !alive.isEmpty(); st++) {
                boolean last = st == stages.size() - 1;
                int games = stages.get(st);
                for (Candidate c : alive) {
                    log.accept(String.format(Locale.ROOT, "  %s (%s): %d games%s", c.id, c.move, games,
                            s.context().pod() ? "" : " per matchup"));
                    List<GameRecord> rec = engine.play(dir + "/" + c.id.substring(dir.length() + 1), c.id, seed, games);
                    c.games = games;
                    c.result = Comparison.compare(s.objective(), s.context(), List.of(), base, rec, true,
                            s.resamples(), seed, conf);
                    log.accept("    B − A " + estimate(c.result.difference()) + ", " + verdictText(c.result.verdict()));
                }
                if (last) {
                    winner = alive.stream().filter(c -> "better".equals(c.result.verdict()))
                            .max(Comparator.comparingDouble(Optimizer::diff)).orElse(null);
                    break;
                }
                List<Candidate> next = new ArrayList<>();
                for (Candidate c : alive) {
                    if ("worse".equals(c.result.verdict()) || c.result.verdict() == null) {
                        c.outcome = c.result.verdict() == null ? "undefined objective" : "worse";
                    } else {
                        next.add(c);
                    }
                }
                if (next.size() > 1) {
                    next.sort(Comparator.comparingDouble(Optimizer::diff).reversed());
                    int keep = (next.size() + 1) / 2;
                    for (Candidate c : next.subList(keep, next.size())) {
                        c.outcome = "dropped: weaker half after " + games + " games";
                    }
                    next = new ArrayList<>(next.subList(0, keep));
                }
                alive = next;
            }
            for (Candidate c : pending) {
                String outcome = c == winner ? "accepted"
                        : c.outcome != null ? c.outcome
                        : winner != null ? "not needed: another swap was accepted" : "no clear difference";
                decisions.add(new Decision(it, c.id, c.move.toString(), outcome, c.games,
                        c.result == null ? null : c.result.difference(),
                        c.result == null ? null : c.result.probabilityBBetter()));
            }
            iterations.add(new Iteration(it, seed, incumbentId, baseValue, decisions,
                    winner == null ? null : winner.id));
            onIteration.accept(iterations);

            if (winner != null) {
                log.accept("  Accepted " + winner.id + ": " + winner.move);
                accepted.add(winner.move.toString());
                neverAgain.add(winner.move.reverse());
                tried.clear();
                incumbent = winner.list;
                incumbentId = winner.id;
                sinceAccept = 0;
            } else {
                log.accept("  No swap was clearly better.");
                if (++sinceAccept >= s.patience()) {
                    stop = s.patience() + (s.patience() == 1 ? " iteration" : " iterations")
                            + " in a row without an accepted swap";
                    break;
                }
            }
        }

        Comparison.Result confirmation = null;
        if (!accepted.isEmpty()) {
            long seed = s.confirmationSeed();
            log.accept("Confirming: the start against " + incumbentId + " on a fresh seed");
            List<GameRecord> a = engine.play("confirm/a", "start", seed, s.games());
            List<GameRecord> b = engine.play("confirm/b", incumbentId, seed, s.games());
            confirmation = Comparison.compare(s.objective(), s.context(), List.of(), a, b, true, s.resamples(), seed);
        }
        return new Outcome(iterations, incumbentId, incumbent, accepted, confirmation, stop);
    }

    private static double diff(Candidate c) {
        Double d = c.result.difference().value();
        return d == null ? Double.NEGATIVE_INFINITY : d;
    }

    static String estimate(Comparison.Estimate e) {
        if (e == null || e.value() == null) {
            return "-";
        }
        return e.ciLow() == null ? String.format(Locale.ROOT, "%+.1f", e.value())
                : String.format(Locale.ROOT, "%+.1f [%+.1f, %+.1f]", e.value(), e.ciLow(), e.ciHigh());
    }

    private static String verdictText(String verdict) {
        return verdict == null ? "undefined" : switch (verdict) {
            case "better" -> "better";
            case "worse" -> "worse";
            default -> "unclear";
        };
    }

    private static final class Candidate {
        final String id;
        final Proposer.Move move;
        final DeckList list;
        Integer games;
        Comparison.Result result;
        String outcome;

        Candidate(String id, Proposer.Move move, DeckList list) {
            this.id = id;
            this.move = move;
            this.list = list;
        }
    }
}
