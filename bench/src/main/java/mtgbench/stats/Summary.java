package mtgbench.stats;

import java.util.List;
import java.util.Map;
import java.util.SortedMap;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Aggregated results of a gauntlet run (written as {@code summary.json}).
 *
 * <p>Win rates count a draw as half a win: {@code w = (wins + 0.5·draws) / decided}, where decided
 * games are wins, losses and draws. Timeouts and errors are excluded and reported separately.
 *
 * <p>A round is one turn for every player; round 5 is each player's fifth turn. Forge's turn counter
 * counts every player's turn, so {@code avgTurns} is roughly players × {@code avgRounds}.
 *
 * <p>Win and loss reasons are Forge's loss reason of the losing player (LifeReachedZero, Milled,
 * Poisoned, CommanderDamage, SpellEffect, Conceded, ...).
 */
public record Summary(
        String runId,
        String target,
        int gamesPlayed,
        Rate overall,
        Double score,
        Double scoreCiHalfWidth,
        Double unweightedMean,
        String worstMatchup,
        double timeoutRate,
        double errorRate,
        List<MatchupSummary> matchups,
        @JsonInclude(JsonInclude.Include.NON_NULL) PodSummary pod,
        @JsonInclude(JsonInclude.Include.NON_NULL) AdaptiveSummary adaptive,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<CardSummary> cards) {

    public Summary(String runId, String target, int gamesPlayed, Rate overall, Double score, Double scoreCiHalfWidth,
                   Double unweightedMean, String worstMatchup, double timeoutRate, double errorRate,
                   List<MatchupSummary> matchups, PodSummary pod, AdaptiveSummary adaptive) {
        this(runId, target, gamesPlayed, overall, score, scoreCiHalfWidth, unweightedMean, worstMatchup, timeoutRate,
                errorRate, matchups, pod, adaptive, null);
    }

    public Summary(String runId, String target, int gamesPlayed, Rate overall, Double score, Double scoreCiHalfWidth,
                   Double unweightedMean, String worstMatchup, double timeoutRate, double errorRate,
                   List<MatchupSummary> matchups, PodSummary pod) {
        this(runId, target, gamesPlayed, overall, score, scoreCiHalfWidth, unweightedMean, worstMatchup, timeoutRate,
                errorRate, matchups, pod, null);
    }

    /** Gauntlet summary (no pod section). */
    public Summary(String runId, String target, int gamesPlayed, Rate overall, Double score, Double scoreCiHalfWidth,
                   Double unweightedMean, String worstMatchup, double timeoutRate, double errorRate,
                   List<MatchupSummary> matchups) {
        this(runId, target, gamesPlayed, overall, score, scoreCiHalfWidth, unweightedMean, worstMatchup, timeoutRate,
                errorRate, matchups, null, null);
    }

    /** The same summary with an adaptive-run section. */
    public Summary withAdaptive(AdaptiveSummary a) {
        return new Summary(runId, target, gamesPlayed, overall, score, scoreCiHalfWidth, unweightedMean, worstMatchup,
                timeoutRate, errorRate, matchups, pod, a, cards);
    }

    /** The same summary with a per-card section. */
    public Summary withCards(List<CardSummary> c) {
        return new Summary(runId, target, gamesPlayed, overall, score, scoreCiHalfWidth, unweightedMean, worstMatchup,
                timeoutRate, errorRate, matchups, pod, adaptive, c);
    }

    /**
     * How the target did in decided games depending on whether one card of its deck was in hand, over all games
     * of the run pooled (every matchup, or the whole table). Like 17lands' "games in hand" statistics.
     *
     * <p>These are correlations, not causes: long games draw more cards, so cards look better or worse in hand
     * partly because of the kind of game they show up in. Use them to choose which changes to test, not as
     * the test.
     *
     * @param name          the card
     * @param gamesInHand   decided games where a copy was in the opening hand or drawn
     * @param inHandShare   gamesInHand over decided games
     * @param inHand        target win rate in those games
     * @param notInHand     target win rate in the other decided games
     * @param inHandEffect  inHand − notInHand, as a fraction (0.05 = 5 percentage points); null unless both exist
     * @param inHandEffectCi half-width of the 95% CI of inHandEffect (normal approximation)
     * @param openingHand   target win rate in games where a copy was in the kept opening hand
     * @param playedShare   share of gamesInHand where a copy was cast or played as a land
     * @param playsPerGame  casts and land plays per decided game, over all decided games
     */
    public record CardSummary(String name, int gamesInHand, double inHandShare, Rate inHand, Rate notInHand,
                              Double inHandEffect, Double inHandEffectCi, Rate openingHand, Double playedShare,
                              double playsPerGame) {}

    /**
     * How an adaptive run ({@code --target-ci}) stopped.
     *
     * @param targetCi wanted 95% CI half-width (0.05 = ±5 pp)
     * @param maxGames cap per matchup (pod: in total)
     * @param finished no matchup needs more games
     * @param capped   matchups that hit the cap with a wider CI than the target (pod: the table)
     */
    public record AdaptiveSummary(double targetCi, int maxGames, boolean finished, List<String> capped) {}

    /**
     * Pod mode: the target and all opponents at one table. {@code matchups} then holds one entry for
     * the whole table (mulligans, how games ended, game length, Commander figures).
     *
     * @param players         table size
     * @param winShare        target wins over decided games (draws count half)
     * @param fairShare       1 / players: what an average deck would win
     * @param meanPlacement   target's average finishing place over games with a winner (1 = won)
     * @param placements      how often the target finished 1st, 2nd, ...
     * @param bySeat          target win rate by seat; seat 0 takes the first turn
     * @param deckWins        wins per deck (target included), over decided games
     * @param targetEliminatedBy who dealt the last damage when the target lost to life or commander damage
     * @param winnerWhenTargetLost which deck won the games the target lost
     */
    public record PodSummary(int players, Rate winShare, double fairShare, Double meanPlacement,
                             SortedMap<Integer, Integer> placements, List<Rate> bySeat, Map<String, Integer> deckWins,
                             Map<String, Integer> targetEliminatedBy, Map<String, Integer> winnerWhenTargetLost) {}

    /** A win rate over some set of decided games, with a 95% Wilson interval. Null rate when n = 0. */
    public record Rate(int decided, double wins, Double rate, Double ciLow, Double ciHigh) {}

    public record MatchupSummary(
            int matchup,
            String opponent,
            double weight,
            int games,
            int wins,
            int losses,
            int draws,
            int timeouts,
            int errors,
            Rate all,
            Rate onPlay,
            Rate onDraw,
            Double avgTurns,
            boolean flagged,
            @JsonInclude(JsonInclude.Include.NON_NULL) CommanderStats commander,
            Double avgRounds,
            MulliganStats mulligans,
            Map<String, Integer> targetWinReasons,
            Map<String, Integer> targetLossReasons,
            SortedMap<Integer, Integer> winRounds,
            SortedMap<Integer, Integer> lossRounds) {}

    /**
     * Over decided games.
     *
     * @param targetRate      share of games where the target deck mulliganed at least once
     * @param opponentRate    same for the opponent
     * @param afterMulligan   target win rate in games where it mulliganed
     * @param withoutMulligan target win rate in games where it kept seven
     */
    public record MulliganStats(Double targetRate, Double opponentRate, Rate afterMulligan, Rate withoutMulligan) {}

    /**
     * Commander games only, over decided games, from the target deck's side.
     *
     * @param winsByCommanderDamage   target wins where the opponent lost to 21 commander damage
     * @param lossesByCommanderDamage target losses to commander damage
     * @param castRate                share of games where the target cast its commander at least once
     * @param avgCasts                average commander casts per game by the target
     * @param avgFirstCastRound       average round of the target's first commander cast (games where it was cast)
     */
    public record CommanderStats(int winsByCommanderDamage, int lossesByCommanderDamage, Double castRate,
                                 Double avgCasts, Double avgFirstCastRound) {}
}
