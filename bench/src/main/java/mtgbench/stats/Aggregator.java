package mtgbench.stats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import mtgbench.stats.Summary.CommanderStats;
import mtgbench.stats.Summary.MatchupSummary;
import mtgbench.stats.Summary.MulliganStats;
import mtgbench.stats.Summary.PodSummary;
import mtgbench.stats.Summary.Rate;

/** Turns game records into a {@link Summary}. Pure functions: no Forge, no I/O. */
public final class Aggregator {
    /** A matchup is flagged when more than this share of its games ended in timeout or error. */
    public static final double FLAG_THRESHOLD = 0.05;
    public static final double Z95 = 1.959963984540054;

    private Aggregator() {}

    /**
     * @param opponentNames display name per matchup index
     * @param weights       metagame weight per matchup index (any positive scale)
     */
    public static Summary gauntlet(String runId, String target, List<String> opponentNames, List<Double> weights,
                                   Collection<GameRecord> games) {
        List<MatchupSummary> matchups = new ArrayList<>();
        for (int m = 0; m < opponentNames.size(); m++) {
            final int matchup = m;
            List<GameRecord> mg = games.stream().filter(g -> g.matchup() == matchup).toList();
            matchups.add(matchup(m, opponentNames.get(m), weights.get(m), mg));
        }

        // Weighted score over matchups that have at least one decided game.
        double weightSum = 0, score = 0, variance = 0, unweighted = 0;
        int scored = 0;
        String worst = null;
        double worstRate = Double.MAX_VALUE;
        for (MatchupSummary ms : matchups) {
            if (ms.all().rate() == null) {
                continue;
            }
            weightSum += ms.weight();
        }
        for (MatchupSummary ms : matchups) {
            Double w = ms.all().rate();
            if (w == null) {
                continue;
            }
            double omega = ms.weight() / weightSum;
            score += omega * w;
            variance += omega * omega * w * (1 - w) / ms.all().decided();
            unweighted += w;
            scored++;
            if (w < worstRate) {
                worstRate = w;
                worst = ms.opponent();
            }
        }

        int n = games.size();
        return new Summary(runId, target, n, rate(games, g -> true),
                scored > 0 ? 100 * score : null,
                scored > 0 ? 100 * Z95 * Math.sqrt(variance) : null,
                scored > 0 ? 100 * unweighted / scored : null,
                worst,
                n == 0 ? 0 : (double) count(games, GameRecord.TIMEOUT) / n,
                n == 0 ? 0 : (double) count(games, GameRecord.ERROR) / n,
                matchups).withCards(cards(games));
    }

    /**
     * Pod: one table of {@code players} decks. Score = 100 × winShare × players / 2, capped at 100, so
     * the fair share (1 / players) scores 50, like a 50% gauntlet win rate.
     */
    public static Summary pod(String runId, String target, List<String> opponentNames, Collection<GameRecord> games) {
        int players = opponentNames.size() + 1;
        List<GameRecord> all = List.copyOf(games);
        MatchupSummary table = matchup(0, "the table (" + players + " players)", 1.0, all);

        Rate share = rate(all, g -> true);
        List<Rate> bySeat = new ArrayList<>();
        for (int seat = 0; seat < players; seat++) {
            final int s = seat;
            bySeat.add(rate(all, g -> g.targetPlayer().seat() == s));
        }
        SortedMap<Integer, Integer> placements = new TreeMap<>();
        int placed = 0, placeSum = 0;
        Map<String, Integer> deckWins = new LinkedHashMap<>();
        deckWins.put(target, 0);
        opponentNames.forEach(n -> deckWins.put(n, 0));
        Map<String, Integer> eliminatedBy = new HashMap<>();
        Map<String, Integer> winnerWhenLost = new HashMap<>();
        for (GameRecord g : all) {
            if (!decided(g)) {
                continue;
            }
            Integer place = g.targetPlayer().placement();
            if (place != null) {
                placements.merge(place, 1, Integer::sum);
                placed++;
                placeSum += place;
            }
            if (g.winnerSeat() != null) {
                String winner = g.players().get(g.winnerSeat()).deck();
                deckWins.merge(winner, 1, Integer::sum);
                if (g.outcome().equals(GameRecord.LOSS)) {
                    winnerWhenLost.merge(winner, 1, Integer::sum);
                }
            }
            Integer by = g.targetPlayer().eliminatedBySeat();
            if (by != null) {
                eliminatedBy.merge(g.players().get(by).deck(), 1, Integer::sum);
            }
        }

        Double score = null, half = null;
        if (share.rate() != null) {
            score = Math.min(100.0, 100 * share.rate() * players / 2.0);
            half = 100 * (share.ciHigh() - share.ciLow()) / 2 * players / 2.0;
        }
        int n = all.size();
        PodSummary pod = new PodSummary(players, share, 1.0 / players,
                placed > 0 ? (double) placeSum / placed : null, placements, bySeat, deckWins,
                sortedByCount(eliminatedBy), sortedByCount(winnerWhenLost));
        return new Summary(runId, target, n, share, score, half, null, null,
                n == 0 ? 0 : (double) count(all, GameRecord.TIMEOUT) / n,
                n == 0 ? 0 : (double) count(all, GameRecord.ERROR) / n,
                List.of(table), pod).withCards(cards(all));
    }

    /**
     * Per-card statistics over the decided games whose target record has card tracking. Null when none has it
     * (runs recorded before card tracking existed). Sorted by card name.
     */
    public static List<Summary.CardSummary> cards(Collection<GameRecord> games) {
        List<GameRecord> tracked = games.stream().filter(Aggregator::decided)
                .filter(g -> g.targetPlayer().cards() != null).toList();
        if (tracked.isEmpty()) {
            return null;
        }
        TreeSet<String> names = new TreeSet<>();
        tracked.forEach(g -> names.addAll(g.targetPlayer().cards().keySet()));
        List<Summary.CardSummary> out = new ArrayList<>();
        for (String name : names) {
            Rate inHand = rate(tracked, g -> use(g, name) != null && use(g, name).inHand());
            Rate notInHand = rate(tracked, g -> use(g, name) == null || !use(g, name).inHand());
            Rate opening = rate(tracked, g -> use(g, name) != null && use(g, name).opening() > 0);
            int playedInHand = 0, plays = 0;
            for (GameRecord g : tracked) {
                GameRecord.CardUse u = use(g, name);
                if (u == null) {
                    continue;
                }
                plays += u.played();
                if (u.inHand() && u.played() > 0) {
                    playedInHand++;
                }
            }
            Double effect = null, effectCi = null;
            if (inHand.rate() != null && notInHand.rate() != null) {
                double p1 = inHand.rate(), p2 = notInHand.rate();
                effect = p1 - p2;
                effectCi = Z95 * Math.sqrt(p1 * (1 - p1) / inHand.decided() + p2 * (1 - p2) / notInHand.decided());
            }
            out.add(new Summary.CardSummary(name, inHand.decided(), (double) inHand.decided() / tracked.size(),
                    inHand, notInHand, effect, effectCi, opening,
                    inHand.decided() > 0 ? (double) playedInHand / inHand.decided() : null,
                    (double) plays / tracked.size()));
        }
        return out;
    }

    private static GameRecord.CardUse use(GameRecord g, String card) {
        return g.targetPlayer().cards().get(card);
    }

    /** Round in which a game ended: Forge turns spread over the players at the table. */
    public static int round(GameRecord g) {
        int players = Math.max(1, g.players().size());
        return Math.max(1, (g.turns() + players - 1) / players);
    }

    static Double avgRounds(List<GameRecord> games) {
        return games.stream().filter(Aggregator::decided).mapToInt(Aggregator::round).average().stream()
                .boxed().findFirst().orElse(null);
    }

    static MulliganStats mulliganStats(List<GameRecord> games) {
        List<GameRecord> decided = games.stream().filter(Aggregator::decided).toList();
        if (decided.isEmpty()) {
            return new MulliganStats(null, null, rate(decided, g -> true), rate(decided, g -> true));
        }
        long target = decided.stream().filter(g -> g.targetPlayer().mulligans() > 0).count();
        long opponent = decided.stream()
                .filter(g -> g.players().stream().anyMatch(p -> !p.target() && p.mulligans() > 0)).count();
        return new MulliganStats((double) target / decided.size(), (double) opponent / decided.size(),
                rate(decided, g -> g.targetPlayer().mulligans() > 0),
                rate(decided, g -> g.targetPlayer().mulligans() == 0));
    }

    /**
     * Wins: how the opponent lost. Losses: how the target lost. Most frequent first; "Unknown" when
     * Forge recorded no reason.
     */
    static Map<String, Integer> reasons(List<GameRecord> games, String outcome) {
        Map<String, Integer> counts = new HashMap<>();
        for (GameRecord g : games) {
            if (!g.outcome().equals(outcome)) {
                continue;
            }
            String reason;
            if (outcome.equals(GameRecord.LOSS)) {
                reason = g.targetPlayer().lossReason();
            } else {
                // Multiplayer: how the last opponent standing went out (placement 2).
                reason = g.players().stream().filter(p -> !p.target() && p.lossReason() != null)
                        .filter(p -> p.placement() == null || p.placement() == 2)
                        .map(GameRecord.PlayerRecord::lossReason).findFirst().orElse(null);
            }
            counts.merge(reason != null ? reason : "Unknown", 1, Integer::sum);
        }
        Map<String, Integer> sorted = new LinkedHashMap<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    static SortedMap<Integer, Integer> roundHistogram(List<GameRecord> games, String outcome) {
        SortedMap<Integer, Integer> h = new TreeMap<>();
        for (GameRecord g : games) {
            if (g.outcome().equals(outcome)) {
                h.merge(round(g), 1, Integer::sum);
            }
        }
        return h;
    }

    /** Null unless these are Commander games. */
    static CommanderStats commanderStats(List<GameRecord> games) {
        List<GameRecord> decided = games.stream().filter(Aggregator::decided)
                .filter(g -> "commander".equals(g.format())).toList();
        if (decided.isEmpty()) {
            return null;
        }
        int winsByCd = 0, lossesByCd = 0, castGames = 0, casts = 0, firstSum = 0;
        for (GameRecord g : decided) {
            GameRecord.PlayerRecord t = g.targetPlayer();
            boolean opponentDiedToCd = g.players().stream()
                    .anyMatch(p -> !p.target() && "CommanderDamage".equals(p.lossReason()));
            if (g.outcome().equals(GameRecord.WIN) && opponentDiedToCd) {
                winsByCd++;
            }
            if (g.outcome().equals(GameRecord.LOSS) && "CommanderDamage".equals(t.lossReason())) {
                lossesByCd++;
            }
            int c = t.commanderCasts() != null ? t.commanderCasts() : 0;
            casts += c;
            if (c > 0) {
                castGames++;
                if (t.firstCommanderCastRound() != null) {
                    firstSum += t.firstCommanderCastRound();
                }
            }
        }
        int n = decided.size();
        return new CommanderStats(winsByCd, lossesByCd, (double) castGames / n, (double) casts / n,
                castGames > 0 ? (double) firstSum / castGames : null);
    }

    static MatchupSummary matchup(int m, String opponent, double weight, List<GameRecord> mg) {
        int wins = count(mg, GameRecord.WIN), losses = count(mg, GameRecord.LOSS), draws = count(mg, GameRecord.DRAW);
        int timeouts = count(mg, GameRecord.TIMEOUT), errors = count(mg, GameRecord.ERROR);
        Double avgTurns = mg.stream().filter(Aggregator::decided).mapToInt(GameRecord::turns).average().stream()
                .boxed().findFirst().orElse(null);
        boolean flagged = !mg.isEmpty() && (timeouts + errors) > FLAG_THRESHOLD * mg.size();
        return new MatchupSummary(m, opponent, weight, mg.size(), wins, losses, draws,
                timeouts, errors, rate(mg, g -> true),
                rate(mg, g -> g.targetPlayer().onPlay()), rate(mg, g -> !g.targetPlayer().onPlay()),
                avgTurns, flagged, commanderStats(mg), avgRounds(mg), mulliganStats(mg),
                reasons(mg, GameRecord.WIN), reasons(mg, GameRecord.LOSS),
                roundHistogram(mg, GameRecord.WIN), roundHistogram(mg, GameRecord.LOSS));
    }

    private static Map<String, Integer> sortedByCount(Map<String, Integer> counts) {
        Map<String, Integer> sorted = new LinkedHashMap<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    static boolean decided(GameRecord g) {
        return g.outcome().equals(GameRecord.WIN) || g.outcome().equals(GameRecord.LOSS)
                || g.outcome().equals(GameRecord.DRAW);
    }

    private static int count(Collection<GameRecord> games, String outcome) {
        return (int) games.stream().filter(g -> g.outcome().equals(outcome)).count();
    }

    private static Rate rate(Collection<GameRecord> games, Predicate<GameRecord> filter) {
        int decided = 0;
        double wins = 0;
        for (GameRecord g : games) {
            if (!filter.test(g) || !decided(g)) {
                continue;
            }
            decided++;
            if (g.outcome().equals(GameRecord.WIN)) {
                wins += 1;
            } else if (g.outcome().equals(GameRecord.DRAW)) {
                wins += 0.5;
            }
        }
        if (decided == 0) {
            return new Rate(0, 0, null, null, null);
        }
        double[] ci = wilson(wins, decided);
        return new Rate(decided, wins, wins / decided, ci[0], ci[1]);
    }

    /**
     * Half-width of the 95% Wilson interval at observed rate {@code p} over {@code n} games (the
     * interval itself is clipped to [0, 1]; this is the unclipped half-width, which never exceeds it).
     */
    public static double wilsonHalfWidth(double p, int n) {
        double z2 = Z95 * Z95;
        return Z95 * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / (1 + z2 / n);
    }

    /** 95% Wilson score interval for {@code successes} out of {@code n}. */
    public static double[] wilson(double successes, int n) {
        double p = successes / n;
        double z2 = Z95 * Z95;
        double denom = 1 + z2 / n;
        double centre = (p + z2 / (2 * n)) / denom;
        double half = wilsonHalfWidth(p, n);
        return new double[] {Math.max(0, centre - half), Math.min(1, centre + half)};
    }
}
