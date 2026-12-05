package mtgbench.cli;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import forge.deck.CardPool;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import mtgbench.config.BenchConfig;
import mtgbench.deck.LoadedDeck;
import mtgbench.engine.BuildProps;
import mtgbench.engine.ForgeBootstrap;
import mtgbench.report.CompareReport;
import mtgbench.report.Reports;
import mtgbench.run.BenchRun;
import mtgbench.run.ForgeOutput;
import mtgbench.run.RunManifest;
import mtgbench.run.RunSupport;
import mtgbench.stats.Comparison;
import mtgbench.stats.GameRecord;
import mtgbench.stats.Objective;
import mtgbench.stats.Summary;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Parameters;

/**
 * Compares two decks against the same opponents. Either plays both (A with {@code -T}, B with {@code -B}, plus
 * every {@code run} option; both runs get the same seed, so their games pair up), or analyses two finished runs.
 */
@Command(name = "compare", mixinStandardHelpOptions = true,
        description = {"Compare two decks against the same opponents: an objective for each and B − A with a 95% "
                + "bootstrap CI.",
                "Play both: mtgbench compare -T A.txt -B B.txt -O OPP... [run options]. Both runs use the same seed, "
                        + "so games pair up and the difference is measured more precisely.",
                "Or analyse two finished runs: mtgbench compare RUN_A RUN_B.",
                "Objective metrics: " + "score, winrate, worst, mean, onplay, ondraw, rounds, winround, mulligans, "
                        + "timeouts, placement, firstcast. Combine with + and -, e.g. 'score - 2*rounds'; "
                        + "higher is better."})
public final class CompareCommand extends RunCommand {
    @Parameters(paramLabel = "RUN_DIR", arity = "0..2",
            description = "Two finished runs to compare (A first). Leave out to play both decks instead.")
    List<Path> runDirs = new ArrayList<>();

    @Option(names = {"-B", "--candidate"}, paramLabel = "DECK",
            description = "Deck B, compared with A (the --target deck).")
    Path candidate;

    @Option(names = "--objective", paramLabel = "EXPR", defaultValue = "score",
            description = "What to compare, higher is better (default: ${DEFAULT-VALUE}).")
    String objectiveText;

    @Option(names = "--resamples", defaultValue = "" + Comparison.DEFAULT_RESAMPLES,
            description = "Bootstrap resamples (default: ${DEFAULT-VALUE}).")
    int resamples;

    @Option(names = "--unpaired", description = "Don't pair games by id even when the runs share a seed.")
    boolean unpaired;

    @Override
    public Integer call() throws Exception {
        Objective objective;
        try {
            objective = Objective.parse(objectiveText);
        } catch (IllegalArgumentException e) {
            throw new ParameterException(spec.commandLine(), "--objective: " + e.getMessage());
        }
        if (resamples < 100) {
            throw new ParameterException(spec.commandLine(), "--resamples must be at least 100");
        }
        if (!runDirs.isEmpty()) {
            if (runDirs.size() != 2) {
                throw new ParameterException(spec.commandLine(), "give two run directories, A then B");
            }
            if (candidate != null || target != null || !opponents.isEmpty()) {
                throw new ParameterException(spec.commandLine(),
                        "give either two run directories or decks to play (-T, -B, -O), not both");
            }
            return analyse(objective);
        }
        if (candidate == null) {
            throw new ParameterException(spec.commandLine(),
                    "no deck B: use -B DECK to play it against A's opponents, or give two run directories");
        }
        return play(objective);
    }

    /** Compares two finished runs and prints the result. */
    private int analyse(Objective objective) throws Exception {
        PrintStream console = System.out;
        RunManifest a = RunManifest.read(runDirs.get(0)), b = RunManifest.read(runDirs.get(1));
        String why = incompatibility(a, b);
        if (why != null) {
            console.println("Cannot compare " + runDirs.get(0) + " with " + runDirs.get(1) + ": " + why);
            return BenchCli.EXIT_USAGE;
        }
        List<GameRecord> ga = RunSupport.readRecorded(runDirs.get(0), console);
        List<GameRecord> gb = RunSupport.readRecorded(runDirs.get(1), console);
        Comparison.Result r = compare(objective, a, b, ga, gb);
        if (r == null) {
            return BenchCli.EXIT_USAGE;
        }
        console.print(CompareReport.markdown(r, a.targetName(), b.targetName(), null));
        return 0;
    }

    /** Plays A's and B's runs with the same config and seed, then compares them. */
    private int play(Objective objective) throws Exception {
        if (shard != null) {
            throw new ParameterException(spec.commandLine(), "compare plays every game; --shard doesn't apply");
        }
        BenchConfig configA = resolveConfig();
        BenchConfig configB = configA.withTarget(candidate.toAbsolutePath());
        Path res = forge.resolveRes();
        Path home = forge.resolveHome();
        String id = RunSupport.newRunId("compare-");
        Path dir = Files.createDirectories(configA.output().resolve(id));

        PrintStream console = ForgeOutput.redirectTo(dir.resolve("logs").resolve("forge.log"));
        console.println("Compare " + id + " → " + dir);
        console.println("Seed " + configA.seed() + " for both decks" + RunSupport.reproducibilityNote(configA));
        if (!RunSupport.startForge(res, home, configA.aiProfile(), console)) {
            return BenchCli.EXIT_USAGE;
        }
        List<LoadedDeck> decksA = RunSupport.loadDecks(configA, console);
        List<LoadedDeck> decksB = RunSupport.loadDecks(configB, console);
        if (decksA == null || decksB == null) {
            return BenchCli.EXIT_DECK;
        }
        for (int i = 1; i < decksA.size(); i++) {
            String sha = decksA.get(i).sha256();
            if (sha.equals(decksA.get(0).sha256()) || sha.equals(decksB.get(0).sha256())) {
                console.println("Opponent " + decksA.get(i).source() + " is one of the decks being compared, so A and "
                        + "B would face different opponents. Leave it out, or play a copy of it under another name.");
                return BenchCli.EXIT_USAGE;
            }
        }

        int code = 0;
        List<List<GameRecord>> records = new ArrayList<>();
        List<RunManifest> manifests = new ArrayList<>();
        String[] labels = {"a", "b"};
        List<List<LoadedDeck>> decks = List.of(decksA, decksB);
        List<BenchConfig> configs = List.of(configA, configB);
        for (int i = 0; i < 2; i++) {
            Path runDir = Files.createDirectories(dir.resolve(labels[i]));
            RunManifest manifest = RunManifest.of(id + "-" + labels[i], BuildProps.get("mtgbench.version"),
                    ForgeBootstrap.forgeVersion(), configs.get(i), decks.get(i));
            manifest.write(runDir);
            console.println();
            console.println("Deck " + labels[i].toUpperCase() + ": " + decks.get(i).get(0).name() + " → " + runDir);
            Summary summary = new BenchRun(manifest, configs.get(i), runDir, decks.get(i), console).execute(List.of());
            code = Math.max(code, RunSupport.finish(summary, configs.get(i), runDir, console));
            records.add(RunSupport.readRecorded(runDir, console));
            manifests.add(manifest);
        }

        Comparison.Result r = compare(objective, manifests.get(0), manifests.get(1), records.get(0), records.get(1));
        if (r == null) {
            return BenchCli.EXIT_USAGE;
        }
        List<String> changes = CompareReport.changes(cardCounts(decksA.get(0)), cardCounts(decksB.get(0)));
        String md = CompareReport.markdown(r, decksA.get(0).name(), decksB.get(0).name(), changes);
        Files.writeString(dir.resolve("compare.md"), md);
        Reports.writeJson(dir.resolve("compare.json"), Map.of("result", r, "changes", changes,
                "a", dir.resolve("a").toString(), "b", dir.resolve("b").toString()));
        console.println();
        console.print(md);
        console.println();
        console.println("Results: " + dir.resolve("compare.md"));
        return code;
    }

    private Comparison.Result compare(Objective objective, RunManifest a, RunManifest b, List<GameRecord> ga,
                                      List<GameRecord> gb) {
        BenchConfig c = a.config();
        Objective.Context ctx = c.mode() == BenchConfig.Mode.POD
                ? Objective.Context.pod(c.opponents().size() + 1)
                : Objective.Context.gauntlet(a.opponentWeights());
        boolean paired = !unpaired && a.config().seed() == b.config().seed();
        Comparison.Result r = Comparison.compare(objective, ctx, a.opponentNames(), ga, gb, paired, resamples,
                a.config().seed());
        if (r.a().value() == null || r.b().value() == null) {
            System.out.println("The objective '" + objective + "' is undefined for "
                    + (r.a().value() == null ? "A" : "B") + "'s games (no decided games, or a metric that doesn't "
                    + "apply, such as placement outside pod mode or firstcast outside Commander).");
            return null;
        }
        return r;
    }

    /** Two runs can be compared when everything but the target deck and the seed is the same. */
    static String incompatibility(RunManifest a, RunManifest b) {
        BenchConfig x = a.config(), y = b.config();
        if (!Objects.equals(a.forgeVersion(), b.forgeVersion())) return "different Forge versions";
        if (x.mode() != y.mode() || x.format() != y.format()) return "different mode or format";
        if (x.maxRounds() != y.maxRounds() || x.gameTimeoutSec() != y.gameTimeoutSec()) return "different limits";
        if (!Objects.equals(x.aiProfile(), y.aiProfile())) return "different AI profiles";
        if (!a.opponentWeights().equals(b.opponentWeights())) return "different opponent weights";
        List<String> oa = a.decks().subList(1, a.decks().size()).stream().map(RunManifest.DeckInfo::sha256).toList();
        List<String> ob = b.decks().subList(1, b.decks().size()).stream().map(RunManifest.DeckInfo::sha256).toList();
        if (!oa.equals(ob)) return "different opponent decks (or a different order)";
        String ta = a.decks().get(0).sha256(), tb = b.decks().get(0).sha256();
        if (oa.contains(ta) || ob.contains(tb)) {
            return "a target plays its own mirror, so the two targets face different opponents";
        }
        return null;
    }

    /** Copies of each card in the main deck and command zone. */
    static Map<String, Integer> cardCounts(LoadedDeck d) {
        Map<String, Integer> counts = new TreeMap<>();
        for (DeckSection section : List.of(DeckSection.Commander, DeckSection.Main)) {
            CardPool pool = d.deck().get(section);
            if (pool == null) {
                continue;
            }
            for (Map.Entry<PaperCard, Integer> e : pool) {
                counts.merge(e.getKey().getName(), e.getValue(), Integer::sum);
            }
        }
        return counts;
    }
}
