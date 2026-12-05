package mtgbench.report;

import java.util.List;
import java.util.Locale;

import mtgbench.opt.Optimizer;
import mtgbench.stats.Comparison;

/** {@code optimize.md}: what the search tried, what it kept, and the confirmation of the final deck. */
public final class OptimizeReport {
    private OptimizeReport() {}

    /**
     * @param setup   one line describing the settings
     * @param outcome null while the search is still running
     * @param changes the final deck's changes from the start (null while running)
     * @param bestFile where the final deck was written (null while running)
     */
    public static String markdown(String startName, String objective, String setup, List<Optimizer.Iteration> iterations,
                                  Optimizer.Outcome outcome, List<String> changes, String bestFile) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Optimize: ").append(startName).append("\n\n")
          .append("Objective `").append(objective).append("` (higher is better). ").append(setup).append("\n\n");
        if (outcome == null) {
            sb.append("**Still running.**\n");
        } else {
            sb.append("Stopped: ").append(outcome.stopReason()).append(".\n\n## Result\n\n");
            if (outcome.accepted().isEmpty()) {
                sb.append("No swap was clearly better: the starting deck stays.\n");
            } else {
                sb.append("Accepted swaps, in order:\n\n");
                for (int i = 0; i < outcome.accepted().size(); i++) {
                    sb.append(i + 1).append(". ").append(outcome.accepted().get(i)).append("\n");
                }
                sb.append("\nFinal deck: `").append(bestFile).append("` (").append(outcome.finalDeck()).append(")\n\n")
                  .append("Changes from the start: ").append(changes.isEmpty() ? "none (swaps cancelled out)"
                          : String.join(", ", changes)).append("\n");
                Comparison.Result c = outcome.confirmation();
                if (c != null) {
                    sb.append("\n### Confirmation\n\nThe starting deck (A) and the final deck (B), on a fresh seed none ")
                      .append("of the search's decisions used, so this is an unbiased estimate of the whole change:\n\n")
                      .append("| | Start (A) | Final (B) | B − A |\n|---|---|---|---|\n| Objective | ")
                      .append(CompareReport.est(c.a(), false)).append(" | ").append(CompareReport.est(c.b(), false))
                      .append(" | ").append(CompareReport.est(c.difference(), true)).append(" |\n\n")
                      .append(CompareReport.verdictLine(c.verdict(), c.probabilityBBetter())).append("\n");
                    if (!"better".equals(c.verdict())) {
                        sb.append("\nThe search accepted swaps, but the confirmation doesn't show the final deck is ")
                          .append("better. The swaps may have been lucky; play more games before trusting them.\n");
                    }
                }
            }
        }

        sb.append("\n## Iterations\n\nEach iteration plays the incumbent on a fresh seed and races candidate swaps on ")
          .append("the same seed (B − A: candidate minus incumbent, with the iteration's corrected interval).\n");
        for (Optimizer.Iteration it : iterations) {
            sb.append("\n### Iteration ").append(it.iteration()).append("\n\nIncumbent ").append(it.incumbent())
              .append(it.incumbentValue() == null ? "" : String.format(Locale.ROOT, ", objective %.1f on this seed",
                      it.incumbentValue()))
              .append(".\n\n| Candidate | Swap | Outcome | Games | B − A | B ahead |\n|---|---|---|---|---|---|\n");
            for (Optimizer.Decision d : it.candidates()) {
                sb.append("| ").append(d.id()).append(" | ").append(d.move()).append(" | ")
                  .append("accepted".equals(d.outcome()) ? "**accepted**" : d.outcome()).append(" | ")
                  .append(d.gamesPerMatchup() == null ? "-" : d.gamesPerMatchup()).append(" | ")
                  .append(CompareReport.est(d.difference(), true)).append(" | ")
                  .append(d.probabilityBetter() == null ? "-"
                          : String.format(Locale.ROOT, "%.0f%%", 100 * d.probabilityBetter()))
                  .append(" |\n");
            }
        }
        sb.append("\nCandidates are ranked by the incumbent's card statistics (weakest card out, pool cards in), which ")
          .append("are correlations, so the search tests swaps rather than trusting them. All games were played by ")
          .append("Forge's AI: the search finds the list Forge's AI plays best, which can favour simple cards over ")
          .append("combo pieces. Lock cards it must keep with `--lock`.\n");
        return sb.toString();
    }
}
