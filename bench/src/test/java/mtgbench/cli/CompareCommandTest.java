package mtgbench.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import picocli.CommandLine;

/** compare plays two decks with the same seed, or compares two finished runs. */
class CompareCommandTest {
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

    @Test
    void sameDeckTwiceWithOneSeedPlaysTheSameGames() throws Exception {
        Path copy = Files.copy(BURN, dir.resolve("burn-copy.txt"));
        Path results = dir.resolve("results");
        int code = mtgbench("compare", "-T", BURN.toString(), "-B", copy.toString(), "-O", STOMPY.toString(),
                "-n", "4", "--deterministic", "--seed", "3", "--out", results.toString(), "--resamples", "200");
        assertEquals(0, code, output());
        Path cmp;
        try (Stream<Path> s = Files.list(results)) {
            cmp = s.findFirst().orElseThrow();
        }
        String md = Files.readString(cmp.resolve("compare.md"));
        assertTrue(md.contains("Changes from A to B: none"), md);
        assertTrue(md.contains("| +0.0 [+0.0, +0.0] |"), "identical games, so no difference at all: " + md);
        assertTrue(md.contains("Same result in 100% of pairs"), md);
        assertTrue(Files.exists(cmp.resolve("a").resolve("summary.md")), "A is a normal run");
        assertTrue(Files.exists(cmp.resolve("b").resolve("games.jsonl")), "B is a normal run");
        JsonNode json = new ObjectMapper().readTree(cmp.resolve("compare.json").toFile());
        assertEquals("unclear", json.path("result").path("verdict").asText(), json.toPrettyString());

        out.reset();
        code = mtgbench("compare", cmp.resolve("a").toString(), cmp.resolve("b").toString(), "--objective", "-rounds",
                "--resamples", "200");
        assertEquals(0, code, output());
        assertTrue(output().contains("Objective `-rounds`"), output());
        assertTrue(output().contains("Paired"), output());

        out.reset();
        code = mtgbench("compare", cmp.resolve("a").toString(), cmp.resolve("a").toString(), "--unpaired",
                "--resamples", "200");
        assertEquals(0, code, output());
        assertTrue(output().contains("Unpaired"), output());
    }

    @Test
    void refusesWhatItCannotCompare() throws Exception {
        assertEquals(BenchCli.EXIT_USAGE, mtgbench("compare", "-T", BURN.toString(), "-O", STOMPY.toString()));
        assertTrue(output().contains("no deck B"), output());
        assertEquals(BenchCli.EXIT_USAGE, mtgbench("compare", "-T", BURN.toString(), "-B", BURN.toString(),
                "-O", STOMPY.toString(), "--objective", "speed"));
        assertTrue(output().contains("unknown metric 'speed'"), output());
        assertEquals(BenchCli.EXIT_USAGE, mtgbench("compare", "-T", BURN.toString(), "-B", STOMPY.toString(),
                "-O", STOMPY.toString(), "-n", "2", "--out", dir.resolve("r").toString()));
        assertTrue(output().contains("is one of the decks being compared"), output());
    }
}
