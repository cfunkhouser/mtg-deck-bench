package mtgbench.cli;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

import mtgbench.report.Reports;
import mtgbench.run.BenchRun;
import mtgbench.run.RunManifest;
import mtgbench.run.RunSupport;
import mtgbench.stats.GameRecord;
import mtgbench.stats.Summary;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "report", mixinStandardHelpOptions = true,
        description = {"Rebuild summary.json, summary.md and summary.html of runs from their games.jsonl (no games "
                + "are played). Works on runs made by any earlier version, e.g. 'mtgbench report results/*'.",
                "Directories that aren't runs, or have no games recorded, are skipped with a note."})
public final class ReportCommand implements Callable<Integer> {
    @Parameters(paramLabel = "RUN_DIR", arity = "1..*",
            description = "Run directories (each contains config.resolved.yaml and games.jsonl).")
    List<Path> runDirs;

    @Override
    public Integer call() throws Exception {
        PrintStream console = System.out;
        if (runDirs.size() == 1) {
            report(runDirs.get(0), console, true);
            return 0;
        }
        int written = 0, skipped = 0, failed = 0;
        for (Path runDir : runDirs) {
            console.println("== " + runDir);
            if (!Files.isRegularFile(runDir.resolve(RunManifest.FILE))) {
                console.println("Skipped: not a run directory (no " + RunManifest.FILE + ")");
                skipped++;
            } else if (!Files.isRegularFile(runDir.resolve("games.jsonl"))) {
                console.println("Skipped: no games recorded (no games.jsonl)");
                skipped++;
            } else {
                try {
                    report(runDir, console, false);
                    written++;
                } catch (Exception e) {
                    console.println("Failed: " + e.getMessage());
                    failed++;
                }
            }
        }
        console.printf("Reported %d of %d directories (%d skipped, %d failed).%n", written, runDirs.size(), skipped,
                failed);
        return failed > 0 ? 1 : 0;
    }

    private static void report(Path runDir, PrintStream console, boolean printTable) throws Exception {
        RunManifest manifest = RunManifest.read(runDir);
        List<GameRecord> games = RunSupport.readRecorded(runDir, console);
        if (!BenchRun.remaining(manifest.config(), games).isEmpty()) {
            console.printf("Note: the run isn't finished (%d games recorded); 'mtgbench resume %s' plays the rest.%n",
                    games.size(), runDir);
        }
        Summary summary = BenchRun.writeSummary(manifest, runDir, games);
        if (printTable) {
            console.print(Reports.table(summary, false));
        }
        console.println("Wrote " + runDir.resolve("summary.html") + ", summary.md and summary.json");
    }
}
