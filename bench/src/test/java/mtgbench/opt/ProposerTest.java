package mtgbench.opt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import mtgbench.deck.DeckList;
import mtgbench.stats.Summary.CardSummary;
import mtgbench.stats.Summary.Rate;

class ProposerTest {
    private static final DeckList DECK = new DeckList(new TreeMap<>(Map.of("Cmdr", 1)),
            new TreeMap<>(Map.of("Bolt", 4, "Blaze", 4, "Guide", 3, "Mountain", 20)));
    private static final Rate R = new Rate(10, 5, 0.5, 0.2, 0.8);

    private static CardSummary card(String name, Double effect, Double played) {
        return new CardSummary(name, 10, 0.5, R, R, effect, effect == null ? null : 0.1, R, played, 1.0);
    }

    private static final List<CardSummary> STATS = List.of(card("Bolt", 0.2, 1.0), card("Blaze", -0.1, 0.1),
            card("Guide", -0.1, 0.9), card("Mountain", null, 1.0));

    private static int max(String c) {
        return c.equals("Mountain") ? Integer.MAX_VALUE : 4;
    }

    @Test
    void weakestCardMeetsTheFirstPoolCardFirst() {
        List<Proposer.Move> moves = Proposer.propose(DECK, STATS, List.of("Helix", "Strike"), Set.of(),
                ProposerTest::max, 2, Set.of(), 6);
        // Blaze and Guide tie on effect; Blaze is played less often. Guide has 3 copies, so it can lose 2.
        assertEquals(new Proposer.Move("Blaze", "Helix", 2), moves.get(0));
        assertEquals(List.of(new Proposer.Move("Blaze", "Strike", 2), new Proposer.Move("Guide", "Helix", 2)),
                moves.subList(1, 3));
        assertTrue(moves.stream().noneMatch(m -> m.out().equals("Cmdr") || m.in().equals("Cmdr")),
                "commanders are never moved");
        assertTrue(moves.stream().noneMatch(m -> m.in().equals("Bolt")), "Bolt is at 4 copies");
    }

    @Test
    void respectsLocksTabuAndCopyCounts() {
        Set<Proposer.Move> tabu = Set.of(new Proposer.Move("Guide", "Helix", 2));
        List<Proposer.Move> moves = Proposer.propose(DECK, STATS, List.of("Helix"), Set.of("Blaze"),
                ProposerTest::max, 2, tabu, 20);
        assertTrue(moves.stream().noneMatch(m -> m.out().equals("Blaze")), "locked");
        assertTrue(moves.stream().noneMatch(tabu::contains), "tabu");
        assertTrue(moves.stream().noneMatch(m -> m.out().equals(m.in())));
        assertTrue(moves.contains(new Proposer.Move("Guide", "Mountain", 2)), "basic lands have no copy limit");
        List<Proposer.Move> fours = Proposer.propose(DECK, STATS, List.of("Helix"), Set.of(), ProposerTest::max, 4,
                Set.of(), 20);
        assertTrue(fours.stream().noneMatch(m -> m.out().equals("Guide")), "only 3 Guides to take out");
    }

    @Test
    void movesReverseAndPrint() {
        Proposer.Move m = new Proposer.Move("Blaze", "Helix", 2);
        assertEquals(new Proposer.Move("Helix", "Blaze", 2), m.reverse());
        assertEquals("-2 Blaze, +2 Helix", m.toString());
    }

    @Test
    void deckListSwapsAndWritesALoadableList() {
        DeckList d = DECK.swap("Blaze", "Helix", 2);
        assertEquals(2, d.count("Blaze"));
        assertEquals(2, d.count("Helix"));
        assertEquals(0, d.swap("Blaze", "Helix", 2).count("Blaze"));
        assertTrue(d.swap("Blaze", "Helix", 2).main().get("Helix") == 4);
        assertEquals("# a\n\nCommander\n1 Cmdr\n\nDeck\n2 Blaze\n4 Bolt\n3 Guide\n2 Helix\n20 Mountain\n",
                d.toText(List.of("a")));
    }
}
