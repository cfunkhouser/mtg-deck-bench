package mtgbench.cli;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import forge.deck.DeckSection;
import mtgbench.config.BenchConfig;
import mtgbench.config.Format;
import mtgbench.deck.DeckException;
import mtgbench.deck.DeckList;
import mtgbench.deck.DeckLoader;
import mtgbench.deck.LoadedDeck;
import mtgbench.opt.ForgeEngine;
import mtgbench.opt.Optimizer;
import mtgbench.report.CompareReport;
import mtgbench.report.OptimizeReport;
import mtgbench.report.Reports;
import mtgbench.run.ForgeOutput;
import mtgbench.run.RunSupport;
import mtgbench.stats.Comparison;
import mtgbench.stats.Objective;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;

/** Improves a deck by racing card swaps against it (see {@link Optimizer}). */
@Command(name = "optimize", mixinStandardHelpOptions = true,
        description = {"Improve a deck by swapping cards: each iteration plays the best deck so far on a fresh seed, "
                + "races a few candidate swaps against it on the same seed, and keeps a swap only when its 95% interval "
                + "(corrected for the number of candidates) shows it is better. Ends with a confirmation of the final "
                + "deck against the start on another fresh seed.",
                "mtgbench optimize -T DECK -O OPP... [--pool CARDS.txt] [--objective EXPR] [run options]",
                "mtgbench optimize --resume results/optimize-<id>   continues an interrupted optimization.",
                "-n is the games per matchup (pod: in total) of each full evaluation; candidates race in stages of "
                        + "a quarter, a half and all of it."})
public final class OptimizeCommand extends RunCommand {
    /** Everything needed to resume, written to optimize.yaml. */
    public record State(String id, BenchConfig config, String objective, int candidates, int copies, int iterations,
                        int patience, double confidence, int resamples, List<String> pool, List<String> locked) {}

    static final String STATE_FILE = "optimize.yaml";

    @Option(names = "--pool", paramLabel = "FILE",
            description = "Cards that may be added, as a deck list (counts are ignored; order is preference). "
                    + "Default: the deck's sideboard.")
    Path poolFile;

    @Option(names = "--lock", paramLabel = "CARD", description = "A card never to take out (repeat for several).")
    List<String> lock = new ArrayList<>();

    @Option(names = "--objective", paramLabel = "EXPR", defaultValue = "score",
            description = "What to improve, higher is better (default: ${DEFAULT-VALUE}). Metrics as in 'compare'.")
    String objectiveText;

    @Option(names = "--candidates", defaultValue = "4", description = "Swaps raced per iteration (default: ${DEFAULT-VALUE}).")
    int candidates;

    @Option(names = "--copies", description = "Copies moved by one swap (default: 2 in constructed, 1 in Commander).")
    Integer copies;

    @Option(names = "--iterations", defaultValue = "10", description = "At most this many iterations (default: ${DEFAULT-VALUE}).")
    int iterations;

    @Option(names = "--patience", defaultValue = "2",
            description = "Stop after this many iterations in a row without an accepted swap (default: ${DEFAULT-VALUE}).")
    int patience;

    @Option(names = "--confidence", defaultValue = "0.95",
            description = "Confidence that an accepted swap really helps, per iteration (default: ${DEFAULT-VALUE}).")
    double confidence;

    @Option(names = "--resamples", defaultValue = "2000", description = "Bootstrap resamples (default: ${DEFAULT-VALUE}).")
    int resamples;

    @Option(names = "--resume", paramLabel = "DIR", description = "Continue the optimization in DIR.")
    Path resume;

    @Override
    public Integer call() throws Exception {
        State state;
        Path dir;
        if (resume != null) {
            if (target != null || !opponents.isEmpty()) {
                throw new ParameterException(spec.commandLine(), "--resume takes its decks from the optimization; drop -T and -O");
            }
            state = Reports.readYaml(resume.resolve(STATE_FILE), State.class);
            if (threads != null) {
                state = new State(state.id(), state.config().withThreads(threads), state.objective(), state.candidates(),
                        state.copies(), state.iterations(), state.patience(), state.confidence(), state.resamples(),
                        state.pool(), state.locked());
            }
            dir = resume;
        } else {
            state = null;
            dir = null;
        }

        BenchConfig config = state != null ? state.config() : resolveConfig();
        if (config.shard() != null || config.adaptive() != null) {
            throw new ParameterException(spec.commandLine(), "optimize chooses its own game counts and seeds: drop "
                    + "--shard, --target-ci and --max-games");
        }
        String objectiveSpec = state != null ? state.objective() : objectiveText;
        Objective objective;
        try {
            objective = Objective.parse(objectiveSpec);
        } catch (IllegalArgumentException e) {
            throw new ParameterException(spec.commandLine(), "--objective: " + e.getMessage());
        }
        if (state == null) {
            if (candidates < 1 || iterations < 1 || patience < 1 || resamples < 100
                    || !(confidence > 0.5 && confidence < 1) || (copies != null && copies < 1)) {
                throw new ParameterException(spec.commandLine(), "--candidates, --iterations and --patience must be at "
                        + "least 1, --copies at least 1, --resamples at least 100, --confidence between 0.5 and 1");
            }
        }

        Path res = forge.resolveRes();
        Path home = forge.resolveHome();
        String id = state != null ? state.id() : RunSupport.newRunId("optimize-");
        if (dir == null) {
            dir = Files.createDirectories(config.output().resolve(id));
        }
        PrintStream console = ForgeOutput.redirectTo(dir.resolve("logs").resolve("forge.log"));
        console.println((state != null ? "Resuming optimization " : "Optimization ") + id + " → " + dir);
        if (!RunSupport.startForge(res, home, config.aiProfile(), console)) {
            return BenchCli.EXIT_USAGE;
        }
        List<LoadedDeck> decks = RunSupport.loadDecks(config, console);
        if (decks == null) {
            return BenchCli.EXIT_DECK;
        }
        LoadedDeck start = decks.get(0);
        for (LoadedDeck o : decks.subList(1, decks.size())) {
            if (o.sha256().equals(start.sha256())) {
                console.println("An opponent is the deck being optimized: its copy would change with every swap. Leave "
                        + "it out, or play a copy of it under another name.");
                return BenchCli.EXIT_USAGE;
            }
        }

        if (state == null) {
            List<String> pool;
            if (poolFile != null) {
                try {
                    LoadedDeck p = new DeckLoader(Format.CONSTRUCTED, false).load(poolFile);
                    LinkedHashSet<String> names = new LinkedHashSet<>();
                    for (DeckSection sec : List.of(DeckSection.Commander, DeckSection.Main, DeckSection.Sideboard)) {
                        names.addAll(DeckList.counts(p.deck(), sec).keySet());
                    }
                    pool = inFileOrder(names, Files.readAllLines(poolFile));
                } catch (DeckException e) {
                    console.println("Pool problem in " + e.getMessage());
                    return BenchCli.EXIT_DECK;
                }
            } else {
                pool = List.copyOf(DeckList.counts(start.deck(), DeckSection.Sideboard).keySet());
            }
            if (pool.isEmpty() && config.format() == Format.COMMANDER) {
                console.println("Nothing to add: the deck has no sideboard. Give the cards that may go in with --pool.");
                return BenchCli.EXIT_USAGE;
            }
            DeckList startList = DeckList.of(start);
            List<String> unknownLocks = lock.stream().filter(c -> !startList.all().containsKey(c)).toList();
            if (!unknownLocks.isEmpty()) {
                console.println("--lock names cards not in the deck: " + String.join(", ", unknownLocks));
                return BenchCli.EXIT_USAGE;
            }
            int c = copies != null ? copies : config.format() == Format.COMMANDER ? 1 : 2;
            state = new State(id, config, objectiveSpec, candidates, c, iterations, patience, confidence, resamples,
                    pool, List.copyOf(lock));
            Reports.writeYaml(dir.resolve(STATE_FILE), state);
        }

        BenchConfig cfg = config;
        boolean pod = cfg.mode() == BenchConfig.Mode.POD;
        Objective.Context ctx = pod ? Objective.Context.pod(cfg.opponents().size() + 1)
                : Objective.Context.gauntlet(cfg.opponents().stream().map(BenchConfig.DeckRef::weight).toList());
        Optimizer.Settings settings = new Optimizer.Settings(objective, ctx, cfg.games(),
                pod ? cfg.opponents().size() + 1 : 2, state.candidates(), state.copies(), state.iterations(),
                state.patience(), state.confidence(), state.resamples(), cfg.seed(), state.pool(),
                Set.copyOf(state.locked()), card -> ForgeEngine.maxCopies(cfg, card));
        String setup = String.format(Locale.ROOT, "%d opponents, %d games%s per full evaluation (stages %s), up to %d "
                        + "candidates per iteration, %d %s per swap, %.0f%% confidence per iteration. Pool: %s.%s",
                cfg.opponents().size(), cfg.games(), pod ? "" : " per matchup",
                settings.stages().stream().map(String::valueOf).collect(Collectors.joining("/")), state.candidates(),
                state.copies(), state.copies() == 1 ? "copy" : "copies", 100 * state.confidence(),
                state.pool().isEmpty() ? "none (more copies of the deck's own cards)" : String.join(", ", state.pool()),
                state.locked().isEmpty() ? "" : " Locked: " + String.join(", ", state.locked()) + ".");
        console.println(setup);
        console.println("Seed " + cfg.seed() + RunSupport.reproducibilityNote(cfg));

        ForgeEngine engine = new ForgeEngine(dir, id, cfg, decks);
        Path out = dir;
        String startName = start.name();
        Optimizer optimizer = new Optimizer(engine, settings, console::println);
        Optimizer.Outcome outcome = optimizer.run(DeckList.of(start), its -> {
            try {
                writeProgress(out, its);
                Files.writeString(out.resolve("optimize.md"),
                        OptimizeReport.markdown(startName, objectiveSpec, setup, its, null, null, null));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });

        DeckList startList = DeckList.of(start);
        List<String> changes = CompareReport.changes(startList.all(), outcome.finalList().all());
        Path best = dir.resolve("best.txt");
        List<String> comments = new ArrayList<>();
        comments.add("Best deck found by mtgbench optimize " + id + " from " + startName);
        comments.add("Objective: " + objectiveSpec);
        outcome.accepted().forEach(a -> comments.add("Swap: " + a));
        Files.writeString(best, outcome.finalList().toText(comments));
        String md = OptimizeReport.markdown(startName, objectiveSpec, setup, outcome.iterations(), outcome, changes,
                dir.relativize(best).toString());
        Files.writeString(dir.resolve("optimize.md"), md);
        writeProgress(dir, outcome.iterations());
        Reports.writeJson(dir.resolve("optimize.json"), outcome.confirmation() == null
                ? java.util.Map.of("accepted", outcome.accepted(), "changes", changes, "stopReason", outcome.stopReason())
                : java.util.Map.of("accepted", outcome.accepted(), "changes", changes, "stopReason", outcome.stopReason(),
                        "confirmation", outcome.confirmation()));

        console.println();
        console.println("Stopped: " + outcome.stopReason() + ".");
        if (outcome.accepted().isEmpty()) {
            console.println("No swap was clearly better: the starting deck stays.");
        } else {
            console.println("Changes from the start: " + String.join(", ", changes));
            Comparison.Result c = outcome.confirmation();
            console.println("Confirmation on a fresh seed, final − start: " + CompareReport.est(c.difference(), true)
                    + " (" + (c.verdict() == null ? "undefined" : c.verdict()) + ")");
            console.println("Final deck: " + best);
        }
        console.println("Report: " + dir.resolve("optimize.md"));
        return 0;
    }

    /**
     * The pool's cards in the order the file lists them (its order is the preference order; Forge's card pools
     * don't keep it). Names are matched against the lines case-insensitively; any not found go last.
     */
    static List<String> inFileOrder(java.util.Collection<String> names, List<String> lines) {
        List<String> lower = lines.stream().map(l -> l.toLowerCase(Locale.ROOT)).toList();
        java.util.Map<String, Integer> first = new java.util.HashMap<>();
        for (String n : names) {
            String ln = n.toLowerCase(Locale.ROOT);
            String front = ln.contains(" // ") ? ln.substring(0, ln.indexOf(" // ")) : ln;
            int at = Integer.MAX_VALUE;
            for (int i = 0; i < lower.size(); i++) {
                if (!lower.get(i).strip().startsWith("#") && (lower.get(i).contains(ln) || lower.get(i).contains(front))) {
                    at = i;
                    break;
                }
            }
            first.put(n, at);
        }
        List<String> ordered = new ArrayList<>(names);
        ordered.sort(java.util.Comparator.comparing((String n) -> first.get(n))
                .thenComparing(java.util.Comparator.naturalOrder()));
        return List.copyOf(ordered);
    }

    private static void writeProgress(Path dir, List<Optimizer.Iteration> iterations) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        for (Optimizer.Iteration it : iterations) {
            sb.append(Reports.JSON.writeValueAsString(it)).append("\n");
        }
        Files.writeString(dir.resolve("optimize.jsonl"), sb.toString());
    }
}
