package mtgbench.report;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mtgbench.run.RunManifest;

/**
 * Where a deck's list can be read online, taken from the comment header of its deck file. Fetched
 * decks name their origin: {@code # From https://archidekt.com/decks/…} (Archidekt), or
 * {@code # From https://mtgjson.com/…json} plus {@code # Source: https://magic.wizards.com/…} (precons).
 * A hand-written deck file can add a {@code # Source: <url>} line of its own.
 */
public final class DeckLinks {
    private static final Pattern URL = Pattern.compile("https?://\\S+");

    private DeckLinks() {}

    /**
     * Deck name → link, for every deck of the run that has one (first deck of a name wins). The link
     * recorded in the manifest is used when there is one; runs from before links were recorded fall
     * back to the deck file's current header, see {@link #locate}.
     */
    public static Map<String, String> forManifest(RunManifest manifest, Path runDir) {
        Map<String, String> links = new LinkedHashMap<>();
        for (RunManifest.DeckInfo d : manifest.decks()) {
            if (links.containsKey(d.name())) {
                continue;
            }
            if (d.url() != null) {
                links.put(d.name(), d.url());
            } else if (d.path() != null) {
                locate(d.path(), runDir).flatMap(DeckLinks::fromFile).ifPresent(url -> links.put(d.name(), url));
            }
        }
        return links;
    }

    /**
     * The deck file a manifest names, or where it is now: a run recorded on another machine, in a
     * container or in a checkout that has since moved names paths that no longer exist, so the
     * longest tail of the path ({@code precons/commander/x.txt}, then {@code commander/x.txt}, ...) is
     * looked up against the working directory and the run directory's parents.
     */
    static Optional<Path> locate(Path recorded, Path runDir) {
        if (Files.isRegularFile(recorded)) {
            return Optional.of(recorded);
        }
        List<Path> bases = new java.util.ArrayList<>();
        bases.add(Path.of("").toAbsolutePath());
        if (runDir != null) {
            for (Path p = runDir.toAbsolutePath().getParent(); p != null; p = p.getParent()) {
                bases.add(p);
            }
        }
        int n = recorded.getNameCount();
        for (int i = 0; i < n; i++) {
            Path tail = recorded.subpath(i, n);
            for (Path base : bases) {
                Path candidate = base.resolve(tail);
                if (Files.isRegularFile(candidate)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    /** The link in a deck file's header, or empty if it names none or can't be read. */
    public static Optional<String> fromFile(Path file) {
        try {
            return fromHeader(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Picks from the comment lines before the first card: a page people read beats a raw data file,
     * so a {@code .json} link (MTGJSON's API) is used only when nothing else is given, and a
     * {@code Source:} line beats a {@code From} line.
     */
    static Optional<String> fromHeader(List<String> lines) {
        String source = null, from = null, other = null, data = null;
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith("#")) {
                break;
            }
            Matcher m = URL.matcher(line);
            if (!m.find()) {
                continue;
            }
            String url = m.group();
            String text = line.substring(1).strip().toLowerCase(java.util.Locale.ROOT);
            if (url.toLowerCase(java.util.Locale.ROOT).endsWith(".json")) {
                data = data == null ? url : data;
            } else if (text.startsWith("source")) {
                source = source == null ? url : source;
            } else if (text.startsWith("from")) {
                from = from == null ? url : from;
            } else {
                other = other == null ? url : other;
            }
        }
        for (String url : new String[] {source, from, other, data}) {
            if (url != null) {
                return Optional.of(url);
            }
        }
        return Optional.empty();
    }
}
