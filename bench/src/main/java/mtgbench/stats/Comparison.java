package mtgbench.stats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * Compares two decks, A (the baseline) and B (the candidate), that played the same opponents with the same
 * settings: the objective for each, and B − A with a 95% bootstrap confidence interval.
 *
 * <p><b>Paired</b> when both runs used the same seed: then game {@code i} of A and game {@code i} of B have the
 * same seed, seat and play/draw, and the bootstrap resamples game ids, taking both decks' games for each id.
 * Whatever the two games have in common (the opponent's shuffle, for one) then cancels out of the difference.
 * How much that helps depends on how alike the decks are; {@link Result#outcomeCorrelation()} measures it.
 * Only ids recorded in both runs are used. <b>Unpaired</b> otherwise: each run is resampled on its own.
 *
 * <p>Either way games are resampled within each matchup (pod: the table), so each resample keeps every
 * matchup's game count, as the schedule does. Intervals are bootstrap percentiles. Pure: no Forge, no I/O.
 */
public final class Comparison {
    public static final int DEFAULT_RESAMPLES = 2000;

    private Comparison() {}

    /** A value with its 95% bootstrap interval; all null when undefined. */
    public record Estimate(Double value, Double ciLow, Double ciHigh) {
        static final Estimate NONE = new Estimate(null, null, null);
    }

    /**
     * @param objective          the objective's text
     * @param a                  A's objective
     * @param b                  B's objective
     * @param difference         B − A
     * @param probabilityBBetter share of resamples in which B came out ahead (ties count half)
     * @param verdict            "better" or "worse" (B against A) when the difference's interval excludes 0,
     *                           else "unclear"; null if the objective is undefined
     * @param paired             whether games were paired by id
     * @param gamesA             A's games used
     * @param gamesB             B's games used
     * @param unpairedGames      games left out because only one run recorded them (paired only)
     * @param sameOutcomeShare   paired only: share of id pairs, both decided, where A and B had the same result
     * @param outcomeCorrelation paired only: correlation of A's and B's results over those pairs (win 1, draw ½,
     *                           loss 0); near 0 means pairing removes little noise
     * @param resamples          bootstrap resamples drawn
     * @param undefinedResamples resamples in which the objective was undefined for A or B (left out)
     * @param matchups           gauntlet only: each matchup's win rates and difference
     */
    public record Result(String objective, Estimate a, Estimate b, Estimate difference, Double probabilityBBetter,
                         String verdict, boolean paired, int gamesA, int gamesB, int unpairedGames,
                         Double sameOutcomeShare, Double outcomeCorrelation, int resamples, int undefinedResamples,
                         List<MatchupDiff> matchups) {}

    /** Win rates (%) of A and B against one opponent and their difference, B − A. */
    public record MatchupDiff(int matchup, String opponent, Estimate a, Estimate b, Estimate difference,
                              String verdict) {}

    /**
     * @param opponentNames gauntlet: the name of each matchup index, for the per-matchup table; ignored in pods
     */
    public static Result compare(Objective objective, Objective.Context ctx, List<String> opponentNames,
                                 Collection<GameRecord> a, Collection<GameRecord> b, boolean paired, int resamples,
                                 long seed) {
        return compare(objective, ctx, opponentNames, a, b, paired, resamples, seed, 0.95);
    }

    /**
     * @param confidence the intervals' coverage, e.g. 0.95; the verdict uses the same intervals, so a stricter
     *                   level (for many comparisons at once) makes "better" and "worse" harder to reach
     */
    public static Result compare(Objective objective, Objective.Context ctx, List<String> opponentNames,
                                 Collection<GameRecord> a, Collection<GameRecord> b, boolean paired, int resamples,
                                 long seed, double confidence) {
        if (!(confidence > 0 && confidence < 1)) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
        double tail = (1 - confidence) / 2;
        Strata strata = paired ? Strata.paired(ctx, a, b) : Strata.unpaired(ctx, a, b);
        Boot all = bootstrap(objective, ctx, strata, resamples, new SplittableRandom(seed), tail);

        List<MatchupDiff> matchups = new ArrayList<>();
        if (!ctx.pod()) {
            Objective winrate = Objective.parse("winrate");
            for (int m = 0; m < opponentNames.size(); m++) {
                Strata one = strata.only(m);
                Boot r = bootstrap(winrate, ctx, one, resamples, new SplittableRandom(seed + 1 + m), tail);
                matchups.add(new MatchupDiff(m, opponentNames.get(m), r.a, r.b, r.diff, r.verdict()));
            }
        }

        Double same = null, corr = null;
        if (paired) {
            List<double[]> pairs = new ArrayList<>();
            for (int s = 0; s < strata.a.size(); s++) {
                for (int i = 0; i < strata.a.get(s).size(); i++) {
                    GameRecord x = strata.a.get(s).get(i), y = strata.b.get(s).get(i);
                    if (Aggregator.decided(x) && Aggregator.decided(y)) {
                        pairs.add(new double[] {Objective.winValue(x), Objective.winValue(y)});
                    }
                }
            }
            if (!pairs.isEmpty()) {
                same = (double) pairs.stream().filter(p -> p[0] == p[1]).count() / pairs.size();
                corr = correlation(pairs);
            }
        }
        return new Result(objective.text(), all.a, all.b, all.diff, all.probBBetter, all.verdict(), paired,
                strata.size(strata.a), strata.size(strata.b), strata.unpaired, same, corr, resamples, all.undefined,
                matchups);
    }

    private record Boot(Estimate a, Estimate b, Estimate diff, Double probBBetter, int undefined) {
        String verdict() {
            if (diff.ciLow() == null) {
                return null;
            }
            return diff.ciLow() > 0 ? "better" : diff.ciHigh() < 0 ? "worse" : "unclear";
        }
    }

    private static Boot bootstrap(Objective objective, Objective.Context ctx, Strata strata, int resamples,
                                  SplittableRandom rnd, double tail) {
        Double va = objective.evaluate(ctx, flatten(strata.a)), vb = objective.evaluate(ctx, flatten(strata.b));
        if (va == null || vb == null) {
            return new Boot(va == null ? Estimate.NONE : new Estimate(va, null, null),
                    vb == null ? Estimate.NONE : new Estimate(vb, null, null), Estimate.NONE, null, 0);
        }
        double[] as = new double[resamples], bs = new double[resamples], ds = new double[resamples];
        int n = 0, undefined = 0;
        double ahead = 0;
        List<GameRecord> ra = new ArrayList<>(), rb = new ArrayList<>();
        for (int r = 0; r < resamples; r++) {
            ra.clear();
            rb.clear();
            for (int s = 0; s < strata.a.size(); s++) {
                List<GameRecord> sa = strata.a.get(s), sb = strata.b.get(s);
                if (strata.paired) {
                    for (int i = 0; i < sa.size(); i++) {
                        int k = rnd.nextInt(sa.size());
                        ra.add(sa.get(k));
                        rb.add(sb.get(k));
                    }
                } else {
                    for (int i = 0; i < sa.size(); i++) {
                        ra.add(sa.get(rnd.nextInt(sa.size())));
                    }
                    for (int i = 0; i < sb.size(); i++) {
                        rb.add(sb.get(rnd.nextInt(sb.size())));
                    }
                }
            }
            Double vx = objective.evaluate(ctx, ra), vy = objective.evaluate(ctx, rb);
            if (vx == null || vy == null) {
                undefined++;
                continue;
            }
            double x = vx, y = vy;
            as[n] = x;
            bs[n] = y;
            ds[n] = y - x;
            ahead += y > x ? 1 : y == x ? 0.5 : 0;
            n++;
        }
        if (n == 0) {
            return new Boot(new Estimate(va, null, null), new Estimate(vb, null, null),
                    new Estimate(vb - va, null, null), null, undefined);
        }
        return new Boot(interval(va, as, n, tail), interval(vb, bs, n, tail), interval(vb - va, ds, n, tail),
                ahead / n, undefined);
    }

    private static Estimate interval(double value, double[] samples, int n, double tail) {
        double[] s = Arrays.copyOf(samples, n);
        Arrays.sort(s);
        return new Estimate(value, percentile(s, tail), percentile(s, 1 - tail));
    }

    /** Linear interpolation between order statistics. */
    static double percentile(double[] sorted, double q) {
        double pos = q * (sorted.length - 1);
        int lo = (int) Math.floor(pos), hi = (int) Math.ceil(pos);
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo);
    }

    private static Double correlation(List<double[]> pairs) {
        double mx = 0, my = 0;
        for (double[] p : pairs) {
            mx += p[0];
            my += p[1];
        }
        mx /= pairs.size();
        my /= pairs.size();
        double sxy = 0, sxx = 0, syy = 0;
        for (double[] p : pairs) {
            sxy += (p[0] - mx) * (p[1] - my);
            sxx += (p[0] - mx) * (p[0] - mx);
            syy += (p[1] - my) * (p[1] - my);
        }
        return sxx == 0 || syy == 0 ? null : sxy / Math.sqrt(sxx * syy);
    }

    private static List<GameRecord> flatten(List<List<GameRecord>> strata) {
        List<GameRecord> all = new ArrayList<>();
        strata.forEach(all::addAll);
        return all;
    }

    /**
     * Games grouped by matchup (pod: one group). Paired: {@code a.get(s).get(i)} and {@code b.get(s).get(i)} are
     * the same game id.
     */
    private record Strata(boolean paired, List<Integer> keys, List<List<GameRecord>> a, List<List<GameRecord>> b,
                          int unpaired) {

        static Strata unpaired(Objective.Context ctx, Collection<GameRecord> a, Collection<GameRecord> b) {
            Map<Integer, List<GameRecord>> ga = group(ctx, a), gb = group(ctx, b);
            TreeMap<Integer, Boolean> keys = new TreeMap<>();
            ga.keySet().forEach(k -> keys.put(k, true));
            gb.keySet().forEach(k -> keys.put(k, true));
            List<Integer> ks = new ArrayList<>();
            List<List<GameRecord>> la = new ArrayList<>(), lb = new ArrayList<>();
            for (int k : keys.keySet()) {
                ks.add(k);
                la.add(ga.getOrDefault(k, List.of()));
                lb.add(gb.getOrDefault(k, List.of()));
            }
            return new Strata(false, ks, la, lb, 0);
        }

        static Strata paired(Objective.Context ctx, Collection<GameRecord> a, Collection<GameRecord> b) {
            Map<Integer, GameRecord> byIdB = new HashMap<>();
            b.forEach(g -> byIdB.put(g.gameId(), g));
            TreeMap<Integer, List<GameRecord>> pa = new TreeMap<>(), pb = new TreeMap<>();
            int matched = 0;
            List<GameRecord> sortedA = new ArrayList<>(a);
            sortedA.sort(java.util.Comparator.comparingInt(GameRecord::gameId));
            for (GameRecord x : sortedA) {
                GameRecord y = byIdB.get(x.gameId());
                if (y == null) {
                    continue;
                }
                int key = ctx.pod() ? 0 : x.matchup();
                pa.computeIfAbsent(key, k -> new ArrayList<>()).add(x);
                pb.computeIfAbsent(key, k -> new ArrayList<>()).add(y);
                matched++;
            }
            int unpaired = a.size() + b.size() - 2 * matched;
            return new Strata(true, new ArrayList<>(pa.keySet()), new ArrayList<>(pa.values()),
                    new ArrayList<>(pb.values()), unpaired);
        }

        /** Only matchup {@code m}. */
        Strata only(int m) {
            int i = keys.indexOf(m);
            if (i < 0) {
                return new Strata(paired, List.of(), List.of(), List.of(), 0);
            }
            return new Strata(paired, List.of(m), List.of(a.get(i)), List.of(b.get(i)), 0);
        }

        int size(List<List<GameRecord>> groups) {
            return groups.stream().mapToInt(List::size).sum();
        }

        private static Map<Integer, List<GameRecord>> group(Objective.Context ctx, Collection<GameRecord> games) {
            Map<Integer, List<GameRecord>> g = new TreeMap<>();
            for (GameRecord r : games) {
                g.computeIfAbsent(ctx.pod() ? 0 : r.matchup(), k -> new ArrayList<>()).add(r);
            }
            return g;
        }
    }
}
