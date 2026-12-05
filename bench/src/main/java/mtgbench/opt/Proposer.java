package mtgbench.opt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

import mtgbench.deck.DeckList;
import mtgbench.stats.Summary.CardSummary;

/**
 * Proposes card swaps to try next. Pure: no Forge, no I/O, and deterministic, so that a resumed optimization
 * makes the same proposals.
 *
 * <p>Cards to take out are ranked weakest first by the incumbent's card statistics: lowest in-hand effect,
 * then least often played when in hand. Cards in hand in every game or in none (most basic lands) have no
 * effect and come last. Cards to put in are the pool's, in the pool's order, then (where more copies are
 * allowed) more copies of the deck's own cards, strongest first. Pairs are tried in order of their combined
 * rank, so the weakest card meets the first pool card first.
 */
public final class Proposer {
    /** Take {@code copies} of {@code out} out of the main deck and put as many of {@code in} in. */
    public record Move(String out, String in, int copies) {
        @Override
        public String toString() {
            return "-" + copies + " " + out + ", +" + copies + " " + in;
        }

        /** The move that undoes this one. */
        public Move reverse() {
            return new Move(in, out, copies);
        }
    }

    private Proposer() {}

    /**
     * @param deck      the incumbent
     * @param cards     the incumbent's card statistics (null: none, e.g. no decided games yet)
     * @param pool      cards that may be added, in order of preference
     * @param locked    cards never taken out
     * @param maxCopies how many copies of a card a deck may have (basic lands: no limit)
     * @param tabu      moves not to propose (already tried against this incumbent, or undoing an accepted one)
     * @param limit     how many moves to return at most
     */
    public static List<Move> propose(DeckList deck, List<CardSummary> cards, List<String> pool, Set<String> locked,
                                     ToIntFunction<String> maxCopies, int copies, Set<Move> tabu, int limit) {
        Map<String, CardSummary> stats = new HashMap<>();
        if (cards != null) {
            cards.forEach(c -> stats.put(c.name(), c));
        }

        List<String> outs = new ArrayList<>();
        for (Map.Entry<String, Integer> e : deck.main().entrySet()) {
            if (e.getValue() >= copies && !locked.contains(e.getKey())) {
                outs.add(e.getKey());
            }
        }
        outs.sort(Comparator.comparing((String c) -> effect(stats.get(c)), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(c -> played(stats.get(c)), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Comparator.naturalOrder()));

        LinkedHashSet<String> ins = new LinkedHashSet<>(pool);
        List<String> own = new ArrayList<>(deck.main().keySet());
        own.sort(Comparator.comparing((String c) -> effect(stats.get(c)), Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Comparator.naturalOrder()));
        ins.addAll(own);
        List<String> addable = new ArrayList<>();
        for (String c : ins) {
            if (deck.count(c) + copies <= maxCopies.applyAsInt(c)) {
                addable.add(c);
            }
        }

        List<Move> moves = new ArrayList<>();
        int maxRank = outs.size() + addable.size();
        for (int d = 0; d <= maxRank && moves.size() < limit; d++) {
            for (int i = 0; i <= d && moves.size() < limit; i++) {
                int j = d - i;
                if (i >= outs.size() || j >= addable.size()) {
                    continue;
                }
                String out = outs.get(i), in = addable.get(j);
                Move m = new Move(out, in, copies);
                if (!out.equals(in) && !tabu.contains(m)) {
                    moves.add(m);
                }
            }
        }
        return moves;
    }

    private static Double effect(CardSummary c) {
        return c == null ? null : c.inHandEffect();
    }

    private static Double played(CardSummary c) {
        return c == null ? null : c.playedShare();
    }
}
