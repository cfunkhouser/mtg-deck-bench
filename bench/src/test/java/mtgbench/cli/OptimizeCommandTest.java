package mtgbench.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import picocli.CommandLine;

class OptimizeCommandTest {
    private static final Path BURN = Path.of("..", "examples", "decks", "mono-red-burn.txt");
    private static final Path STOMPY = Path.of("..", "examples", "decks", "mono-green-stompy.txt");

    @TempDir
    Path dir;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final StringWriter err = new StringWriter();

    private int mtgbench(String... args) {
        CommandLine cli = BenchCli.commandLine();
        cli.setErr(new PrintWriter(err, true));
        List<String> all = new ArrayList<>(List.of(args));
        all.addAll(List.of("--forge-res", System.getProperty("mtgbench.test.forgeRes"),
                "--forge-home", System.getProperty("mtgbench.test.forgeHome")));
        PrintStream stdout = System.out;
        PrintStream stderr = System.err;
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        try {
            return cli.execute(all.toArray(String[]::new));
        } finally {
            System.setOut(stdout);
            System.setErr(stderr);
        }
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8) + err;
    }

    private static long gamesRecorded(Path root) throws IOException {
        long n = 0;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(p -> p.getFileName().toString().equals("games.jsonl")).toList()) {
                n += Files.readAllLines(p).size();
            }
        }
        return n;
    }

    @Test
    void optimizesWritesEveryEvaluationAsARunAndResumesWithoutReplaying() throws Exception {
        Path pool = Files.writeString(dir.resolve("pool.txt"), "# preference order\n1 Play with Fire\n1 Lightning Strike\n");
        Path results = dir.resolve("results");
        int code = mtgbench("optimize", "-T", BURN.toString(), "-O", STOMPY.toString(), "--pool", pool.toString(),
                "-n", "4", "--iterations", "1", "--candidates", "2", "--deterministic", "--seed", "9",
                "--resamples", "200", "--out", results.toString());
        assertEquals(0, code, output());
        Path opt;
        try (Stream<Path> s = Files.list(results)) {
            opt = s.findFirst().orElseThrow();
        }
        String md = Files.readString(opt.resolve("optimize.md"));
        assertTrue(md.contains("Pool: Play with Fire, Lightning Strike."), "pool in file order: " + md);
        assertTrue(md.contains("### Iteration 1"), md);
        assertTrue(md.contains("i01-c1 | -2 "), md);
        assertTrue(md.contains("+2 Play with Fire"), "the first pool card is tried first: " + md);
        assertTrue(Files.exists(opt.resolve("i01").resolve("incumbent").resolve("summary.md")));
        assertTrue(Files.exists(opt.resolve("i01").resolve("c1").resolve("games.jsonl")));
        assertTrue(Files.exists(opt.resolve("decks").resolve("mono-red-burn-i01-c1.txt")));
        assertTrue(Files.readString(opt.resolve("best.txt")).contains("Deck\n"));
        assertEquals(1, Files.readAllLines(opt.resolve("optimize.jsonl")).size());

        // The best deck is a normal deck file.
        out.reset();
        assertEquals(0, mtgbench("validate", opt.resolve("best.txt").toString()), output());

        long games = gamesRecorded(opt);
        String jsonl = Files.readString(opt.resolve("optimize.jsonl"));
        out.reset();
        code = mtgbench("optimize", "--resume", opt.toString());
        assertEquals(0, code, output());
        assertEquals(games, gamesRecorded(opt), "a finished optimization plays nothing more");
        assertEquals(jsonl, Files.readString(opt.resolve("optimize.jsonl")), "the same decisions");
    }

    @Test
    void refusesToOptimizeAgainstItself() {
        int code = mtgbench("optimize", "-T", BURN.toString(), "-O", BURN.toString(), "-n", "2",
                "--out", dir.resolve("r").toString());
        assertEquals(BenchCli.EXIT_USAGE, code, output());
        assertTrue(output().contains("An opponent is the deck being optimized"), output());
    }

    @Test
    void poolOrderComesFromTheFile() {
        assertEquals(List.of("Zap", "Fire // Ice", "Bolt", "Unlisted"), OptimizeCommand.inFileOrder(
                List.of("Bolt", "Fire // Ice", "Unlisted", "Zap"),
                List.of("# Bolt is mentioned in a comment", "Deck", "2 Zap", "1 Fire // Ice (MH2) 290", "1 bolt")));
    }
}
