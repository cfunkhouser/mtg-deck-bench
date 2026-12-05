package mtgbench.deck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;

/**
 * The cards of a deck that games use, by name: its commanders and its main deck. Immutable; edits return a
 * new list. Written as a plain-text list that {@link DeckLoader} reads back, so an edited deck goes through the
 * same checks as any other deck file.
 */
public record DeckList(SortedMap<String, Integer> commander, SortedMap<String, Integer> main) {
    public DeckList {
        commander = Collections.unmodifiableSortedMap(new TreeMap<>(commander));
        main = Collections.unmodifiableSortedMap(new TreeMap<>(main));
    }

    public static DeckList of(LoadedDeck d) {
        return of(d.deck());
    }

    public static DeckList of(Deck deck) {
        return new DeckList(counts(deck, DeckSection.Commander), counts(deck, DeckSection.Main));
    }

    /** Card names in a section, by copies; empty if the deck has no such section. */
    public static SortedMap<String, Integer> counts(Deck deck, DeckSection section) {
        SortedMap<String, Integer> counts = new TreeMap<>();
        CardPool pool = deck.get(section);
        if (pool != null) {
            for (Map.Entry<PaperCard, Integer> e : pool) {
                counts.merge(e.getKey().getName(), e.getValue(), Integer::sum);
            }
        }
        return counts;
    }

    public int count(String card) {
        return main.getOrDefault(card, 0);
    }

    /** Commanders and main deck together, as {@code compare} lists changes. */
    public SortedMap<String, Integer> all() {
        SortedMap<String, Integer> all = new TreeMap<>(main);
        commander.forEach((k, v) -> all.merge(k, v, Integer::sum));
        return all;
    }

    /**
     * {@code copies} fewer of {@code out} and as many more of {@code in}, in the main deck.
     *
     * @throws IllegalArgumentException if the deck has fewer than {@code copies} of {@code out}
     */
    public DeckList swap(String out, String in, int copies) {
        if (count(out) < copies) {
            throw new IllegalArgumentException("the deck has " + count(out) + " " + out + ", not " + copies);
        }
        SortedMap<String, Integer> m = new TreeMap<>(main);
        m.merge(out, -copies, Integer::sum);
        if (m.get(out) == 0) {
            m.remove(out);
        }
        m.merge(in, copies, Integer::sum);
        return new DeckList(commander, m);
    }

    /** A text list with {@code Commander} and {@code Deck} sections, after {@code comments} as # lines. */
    public String toText(List<String> comments) {
        List<String> lines = new ArrayList<>();
        comments.forEach(c -> lines.add("# " + c));
        if (!comments.isEmpty()) {
            lines.add("");
        }
        if (!commander.isEmpty()) {
            lines.add("Commander");
            commander.forEach((name, n) -> lines.add(n + " " + name));
            lines.add("");
        }
        lines.add("Deck");
        main.forEach((name, n) -> lines.add(n + " " + name));
        return String.join("\n", lines) + "\n";
    }
}
