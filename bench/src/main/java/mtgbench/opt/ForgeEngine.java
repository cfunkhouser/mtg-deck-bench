package mtgbench.opt;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import forge.StaticData;
import forge.item.PaperCard;
import mtgbench.config.BenchConfig;
import mtgbench.deck.DeckException;
import mtgbench.deck.DeckList;
import mtgbench.deck.DeckLoader;
import mtgbench.deck.LoadedDeck;
import mtgbench.engine.BuildProps;
import mtgbench.engine.ForgeBootstrap;
import mtgbench.report.Reports;
import mtgbench.run.BenchRun;
import mtgbench.run.RunManifest;
import mtgbench.run.RunSupport;
import mtgbench.stats.GameRecord;

/**
 * Plays an optimization's games with Forge. Every evaluation is a normal run directory under the optimization's
 * directory ({@code i01/incumbent}, {@code i01/c2}, ...), so {@code report}, {@code top} and {@code replay} work on
 * it. Candidate decks are written to {@code decks/} as text lists and loaded back with {@link DeckLoader}, so they
 * get the same checks as any deck. Forge must already be initialized.
 */
public final class ForgeEngine implements Optimizer.Engine {
    private final Path root;
    private final String optimizationId;
    private final BenchConfig base;
    private final LoadedDeck start;
    private final List<LoadedDeck> opponents;
    private final DeckLoader loader;
    private final Map<String, LoadedDeck> decks = new HashMap<>();
    private final PrintStream quiet = new PrintStream(PrintStream.nullOutputStream());

    /** @param decks the start deck, then the opponents, as {@link RunSupport#loadDecks} loaded them */
    public ForgeEngine(Path root, String optimizationId, BenchConfig base, List<LoadedDeck> decks) {
        this.root = root;
        this.optimizationId = optimizationId;
        this.base = base;
        this.start = decks.get(0);
        this.opponents = List.copyOf(decks.subList(1, decks.size()));
        this.loader = new DeckLoader(base.format(), base.checkLegality());
    }

    /** The file a candidate deck is written to. */
    public Path deckFile(String id) {
        return root.resolve("decks").resolve(baseName() + "-" + id + ".txt");
    }

    private String baseName() {
        return start.name().replaceAll("[^A-Za-z0-9._-]+", "-");
    }

    @Override
    public String prepare(String id, DeckList deck, List<String> comments) throws IOException {
        Path file = deckFile(id);
        Files.createDirectories(file.getParent());
        Files.writeString(file, deck.toText(comments));
        try {
            decks.put(id, loader.load(file));
            return null;
        } catch (DeckException e) {
            String msg = e.getMessage();
            int nl = msg.indexOf('\n');
            return (nl >= 0 ? msg.substring(nl + 1) : msg).strip().replaceAll("\\s+", " ");
        }
    }

    @Override
    public List<GameRecord> play(String run, String deckId, long seed, int games) throws IOException, InterruptedException {
        LoadedDeck target = deckId.equals("start") ? start : decks.get(deckId);
        if (target == null) {
            throw new IllegalStateException("deck " + deckId + " was not prepared");
        }
        Path runDir = Files.createDirectories(root.resolve(run));
        BenchConfig config = base.withTarget(target.source().toAbsolutePath()).withSeedAndGames(seed, games);
        List<LoadedDeck> all = new ArrayList<>();
        all.add(target);
        all.addAll(opponents);

        List<GameRecord> recorded = RunSupport.readRecorded(runDir, quiet);
        if (Files.exists(runDir.resolve(RunManifest.FILE))) {
            RunManifest old = RunManifest.read(runDir);
            if (old.config().seed() != seed || !old.decks().get(0).sha256().equals(target.sha256())) {
                throw new IOException(runDir + " holds games of another deck or seed: the optimization's settings "
                        + "or deck files changed since it started. Start a new optimization.");
            }
            Reports.rewriteGames(runDir.resolve("games.jsonl"), recorded);
        }
        RunManifest manifest = RunManifest.of(optimizationId + "/" + run, BuildProps.get("mtgbench.version"),
                ForgeBootstrap.forgeVersion(), config, all);
        manifest.write(runDir);
        new BenchRun(manifest, config, runDir, all, quiet).execute(recorded);
        return RunSupport.readRecorded(runDir, quiet);
    }

    /** How many copies of {@code card} the format allows (basic lands and the like: no limit). */
    public static int maxCopies(BenchConfig config, String card) {
        PaperCard pc = StaticData.instance().getCommonCards().getCard(card);
        return pc == null ? config.format().deckFormat().getMaxCardCopies()
                : config.format().deckFormat().getMaxCardCopies(pc);
    }
}
