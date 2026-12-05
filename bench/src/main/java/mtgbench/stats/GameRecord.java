package mtgbench.stats;

import java.util.List;
import java.util.SortedMap;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One line of {@code games.jsonl}: everything recorded about a finished (or failed) game.
 *
 * @param outcome    from the target deck's point of view: win, loss, draw, timeout or error
 * @param stopReason why the harness stopped the game early: "turnCap", "timeout", or null
 * @param winnerSeat seat that won; null for draws, timeouts and errors
 * @param turns      Forge's turn counter (counts every player's turn)
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record GameRecord(
        String runId,
        int gameId,
        String mode,
        String format,
        int matchup,
        String matchupName,
        long seed,
        List<PlayerRecord> players,
        Integer winnerSeat,
        String outcome,
        String stopReason,
        int turns,
        long durationMs,
        String forgeVersion,
        String error) {

    public static final String WIN = "win";
    public static final String LOSS = "loss";
    public static final String DRAW = "draw";
    public static final String TIMEOUT = "timeout";
    public static final String ERROR = "error";

    /**
     * @param lossReason              Forge's GameLossReason (e.g. LifeReachedZero, Milled, Poisoned,
     *                                CommanderDamage), or null if the player didn't lose
     * @param commanderCasts          Commander only: times this player cast a commander
     * @param firstCommanderCastRound Commander only: round of the first cast (1 = everyone's first turn), or null
     * @param commanderDamageTaken    Commander only: most combat damage taken from any single commander
     * @param placement               3+ players: finishing place (1 = winner); null for draws and timeouts
     * @param eliminatedRound         3+ players: round in which this player lost
     * @param eliminatedBySeat        3+ players: seat that dealt this player the last damage, when they
     *                                lost to life or commander damage
     * @param cards                   target deck only: how each card of the deck was used, by card name; cards
     *                                that never left the library are absent, and so are commanders. Null in
     *                                records written before card tracking existed
     */
    public record PlayerRecord(int seat, String deck, boolean target, boolean onPlay, int mulligans,
                               Integer finalLife, String lossReason,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer commanderCasts,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer firstCommanderCastRound,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer commanderDamageTaken,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer placement,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer eliminatedRound,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer eliminatedBySeat,
                               @JsonInclude(JsonInclude.Include.NON_NULL) SortedMap<String, CardUse> cards) {

        /** Without card tracking (opponents, and records from before it existed). */
        public PlayerRecord(int seat, String deck, boolean target, boolean onPlay, int mulligans,
                            Integer finalLife, String lossReason, Integer commanderCasts,
                            Integer firstCommanderCastRound, Integer commanderDamageTaken, Integer placement,
                            Integer eliminatedRound, Integer eliminatedBySeat) {
            this(seat, deck, target, onPlay, mulligans, finalLife, lossReason, commanderCasts, firstCommanderCastRound,
                    commanderDamageTaken, placement, eliminatedRound, eliminatedBySeat, null);
        }

        /** Constructed games: no commander fields. */
        public PlayerRecord(int seat, String deck, boolean target, boolean onPlay, int mulligans,
                            Integer finalLife, String lossReason) {
            this(seat, deck, target, onPlay, mulligans, finalLife, lossReason, null, null, null, null, null, null);
        }

        /** Two-player games: no multiplayer fields. */
        public PlayerRecord(int seat, String deck, boolean target, boolean onPlay, int mulligans,
                            Integer finalLife, String lossReason,
                            Integer commanderCasts, Integer firstCommanderCastRound, Integer commanderDamageTaken) {
            this(seat, deck, target, onPlay, mulligans, finalLife, lossReason, commanderCasts, firstCommanderCastRound,
                    commanderDamageTaken, null, null, null);
        }
    }

    /**
     * How one card of the target deck was used in a game, counting copies.
     *
     * @param opening copies in the opening hand that was kept (after mulligans)
     * @param drawn   copies put into hand from the library after the game began: draws, and also tutors that
     *                put a card into hand
     * @param played  times a copy was cast as a spell or played as a land, from any zone
     */
    public record CardUse(int opening, int drawn, int played) {
        /** Whether a copy was in hand at some point: in the opening hand or drawn later. */
        public boolean inHand() {
            return opening + drawn > 0;
        }
    }

    public PlayerRecord targetPlayer() {
        return players.stream().filter(PlayerRecord::target).findFirst().orElseThrow();
    }
}
