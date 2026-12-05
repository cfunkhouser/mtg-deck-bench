package mtgbench.stats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One number to compare decks by, higher is better: a weighted sum of metrics computed from a run's game
 * records, such as {@code score}, {@code winrate - 0.5*rounds} or {@code worst}. Prefix a metric with
 * {@code -} to prefer lower values ({@code -rounds}: faster games).
 *
 * <p>Metrics are computed directly from {@link GameRecord}s, not through {@link Aggregator}, so that a
 * bootstrap can evaluate thousands of resamples cheaply. They agree with the summary's figures, which a
 * test checks. Pure: no Forge, no I/O.
 */
public final class Objective {

    /** What the metrics need to know about the run besides its games. */
    public record Context(boolean pod, int players, List<Double> weights) {
        public Context {
            weights = List.copyOf(weights);
        }

        public static Context gauntlet(List<Double> weights) {
            return new Context(false, 2, weights);
        }

        public static Context pod(int players) {
            return new Context(true, players, List.of(1.0));
        }
    }

    /** The metrics an objective can use. Win rates and shares are percentages (0–100). */
    public enum Metric {
        SCORE("score", "the run's score: weighted gauntlet win rate ×100, or the pod score"),
        WINRATE("winrate", "win rate over all decided games, %"),
        WORST("worst", "win rate in the worst matchup, % (pod: the win rate)"),
        MEAN("mean", "unweighted mean of the matchups' win rates, % (pod: the win rate)"),
        ONPLAY("onplay", "win rate on the play (pod: from the first seat), %"),
        ONDRAW("ondraw", "win rate on the draw (pod: from any other seat), %"),
        ROUNDS("rounds", "average round in which decided games ended"),
        WINROUND("winround", "average round of the target's wins"),
        MULLIGANS("mulligans", "share of decided games in which the target mulliganed, %"),
        TIMEOUTS("timeouts", "share of all games that hit a limit, %"),
        PLACEMENT("placement", "pod only: mean finishing place (1 = won)"),
        FIRSTCAST("firstcast", "Commander only: average round of the target's first commander cast");

        public final String key;
        public final String description;

        Metric(String key, String description) {
            this.key = key;
            this.description = description;
        }

        static Metric byKey(String key) {
            for (Metric m : values()) {
                if (m.key.equals(key)) {
                    return m;
                }
            }
            return null;
        }
    }

    public record Term(double coefficient, Metric metric) {}

    private static final Pattern TERM = Pattern.compile(
            "\\s*([+-])?\\s*(?:(\\d+(?:\\.\\d+)?|\\.\\d+)\\s*\\*?\\s*)?([a-z]+)\\s*");

    private final String text;
    private final List<Term> terms;

    private Objective(String text, List<Term> terms) {
        this.text = text;
        this.terms = List.copyOf(terms);
    }

    /**
     * Parses {@code [+|-][number[*]]metric} terms joined by {@code +} or {@code -}.
     *
     * @throws IllegalArgumentException with a message saying what is wrong
     */
    public static Objective parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("empty objective");
        }
        String s = text.trim().toLowerCase(Locale.ROOT);
        List<Term> terms = new ArrayList<>();
        Matcher m = TERM.matcher(s);
        int pos = 0;
        while (pos < s.length()) {
            if (!m.find(pos) || m.start() != pos || (!terms.isEmpty() && m.group(1) == null)) {
                throw new IllegalArgumentException("cannot read objective '" + text + "' at '" + s.substring(pos)
                        + "'; expected terms like score, -rounds or 0.5*worst joined by + or -");
            }
            Metric metric = Metric.byKey(m.group(3));
            if (metric == null) {
                throw new IllegalArgumentException("unknown metric '" + m.group(3) + "'; known: " + metricKeys());
            }
            double c = m.group(2) != null ? Double.parseDouble(m.group(2)) : 1.0;
            terms.add(new Term("-".equals(m.group(1)) ? -c : c, metric));
            pos = m.end();
        }
        return new Objective(text.trim(), terms);
    }

    public static String metricKeys() {
        List<String> keys = new ArrayList<>();
        for (Metric m : Metric.values()) {
            keys.add(m.key);
        }
        return String.join(", ", keys);
    }

    public String text() {
        return text;
    }

    public List<Term> terms() {
        return terms;
    }

    /** The objective's value for {@code games}, or null if a metric is undefined for them (no decided games, ...). */
    public Double evaluate(Context ctx, Collection<GameRecord> games) {
        double sum = 0;
        for (Term t : terms) {
            Double v = metric(t.metric(), ctx, games);
            if (v == null || v.isNaN()) {
                return null;
            }
            sum += t.coefficient() * v;
        }
        return sum;
    }

    /** One metric's value, or null if undefined for these games. */
    public static Double metric(Metric metric, Context ctx, Collection<GameRecord> games) {
        return switch (metric) {
            case SCORE -> ctx.pod() ? podScore(ctx, games) : weighted(ctx, games);
            case WINRATE -> pct(rate(games, g -> true));
            case WORST -> ctx.pod() ? pct(rate(games, g -> true)) : worst(ctx, games);
            case MEAN -> ctx.pod() ? pct(rate(games, g -> true)) : unweightedMean(ctx, games);
            case ONPLAY -> pct(rate(games, g -> g.targetPlayer().onPlay()));
            case ONDRAW -> pct(rate(games, g -> !g.targetPlayer().onPlay()));
            case ROUNDS -> average(games, Aggregator::decided, g -> (double) Aggregator.round(g));
            case WINROUND -> average(games, g -> g.outcome().equals(GameRecord.WIN), g -> (double) Aggregator.round(g));
            case MULLIGANS -> pct(share(games, Aggregator::decided, g -> g.targetPlayer().mulligans() > 0));
            case TIMEOUTS -> pct(share(games, g -> true, g -> g.outcome().equals(GameRecord.TIMEOUT)));
            case PLACEMENT -> !ctx.pod() ? null : average(games,
                    g -> Aggregator.decided(g) && g.targetPlayer().placement() != null,
                    g -> (double) g.targetPlayer().placement());
            case FIRSTCAST -> average(games,
                    g -> Aggregator.decided(g) && g.targetPlayer().firstCommanderCastRound() != null,
                    g -> (double) g.targetPlayer().firstCommanderCastRound());
        };
    }

    private static Double weighted(Context ctx, Collection<GameRecord> games) {
        int n = ctx.weights().size();
        double[] wins = new double[n];
        int[] decided = new int[n];
        tally(games, wins, decided);
        double weightSum = 0, score = 0;
        for (int m = 0; m < n; m++) {
            if (decided[m] > 0) {
                weightSum += ctx.weights().get(m);
            }
        }
        if (weightSum == 0) {
            return null;
        }
        for (int m = 0; m < n; m++) {
            if (decided[m] > 0) {
                score += ctx.weights().get(m) / weightSum * wins[m] / decided[m];
            }
        }
        return 100 * score;
    }

    private static Double worst(Context ctx, Collection<GameRecord> games) {
        int n = ctx.weights().size();
        double[] wins = new double[n];
        int[] decided = new int[n];
        tally(games, wins, decided);
        Double worst = null;
        for (int m = 0; m < n; m++) {
            if (decided[m] > 0) {
                double r = wins[m] / decided[m];
                worst = worst == null ? r : Math.min(worst, r);
            }
        }
        return worst == null ? null : 100 * worst;
    }

    private static Double unweightedMean(Context ctx, Collection<GameRecord> games) {
        int n = ctx.weights().size();
        double[] wins = new double[n];
        int[] decided = new int[n];
        tally(games, wins, decided);
        double sum = 0;
        int scored = 0;
        for (int m = 0; m < n; m++) {
            if (decided[m] > 0) {
                sum += wins[m] / decided[m];
                scored++;
            }
        }
        return scored == 0 ? null : 100 * sum / scored;
    }

    private static Double podScore(Context ctx, Collection<GameRecord> games) {
        Double share = rate(games, g -> true);
        return share == null ? null : Math.min(100.0, 100 * share * ctx.players() / 2.0);
    }

    /** Wins (draws count half) and decided games per matchup index. */
    private static void tally(Collection<GameRecord> games, double[] wins, int[] decided) {
        for (GameRecord g : games) {
            if (!Aggregator.decided(g) || g.matchup() < 0 || g.matchup() >= wins.length) {
                continue;
            }
            decided[g.matchup()]++;
            wins[g.matchup()] += winValue(g);
        }
    }

    /** 1 for a win, ½ for a draw, 0 for a loss. */
    static double winValue(GameRecord g) {
        return g.outcome().equals(GameRecord.WIN) ? 1 : g.outcome().equals(GameRecord.DRAW) ? 0.5 : 0;
    }

    private static Double rate(Collection<GameRecord> games, Predicate<GameRecord> filter) {
        int decided = 0;
        double wins = 0;
        for (GameRecord g : games) {
            if (Aggregator.decided(g) && filter.test(g)) {
                decided++;
                wins += winValue(g);
            }
        }
        return decided == 0 ? null : wins / decided;
    }

    private static Double share(Collection<GameRecord> games, Predicate<GameRecord> among,
                                Predicate<GameRecord> which) {
        int n = 0, k = 0;
        for (GameRecord g : games) {
            if (among.test(g)) {
                n++;
                if (which.test(g)) {
                    k++;
                }
            }
        }
        return n == 0 ? null : (double) k / n;
    }

    private static Double average(Collection<GameRecord> games, Predicate<GameRecord> among,
                                  java.util.function.ToDoubleFunction<GameRecord> value) {
        int n = 0;
        double sum = 0;
        for (GameRecord g : games) {
            if (among.test(g)) {
                n++;
                sum += value.applyAsDouble(g);
            }
        }
        return n == 0 ? null : sum / n;
    }

    private static Double pct(Double v) {
        return v == null ? null : 100 * v;
    }

    @Override
    public String toString() {
        return text;
    }
}
