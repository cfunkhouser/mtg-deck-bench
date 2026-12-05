package mtgbench.report;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import mtgbench.stats.Comparison;
import mtgbench.stats.Comparison.Estimate;

/** The result of {@code mtgbench compare} as Markdown (compare.md, and the console). */
public final class CompareReport {
    private CompareReport() {}

    /**
     * @param changes the deck list changes from A to B ("-2 Searing Blaze"), or null if unknown
     */
    public static String markdown(Comparison.Result r, String nameA, String nameB, List<String> changes) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Compare: ").append(nameA).append(" (A) vs ").append(nameB).append(" (B)\n\n");
        if (changes != null) {
            sb.append("Changes from A to B: ").append(changes.isEmpty() ? "none (the same list)" : String.join(", ", changes))
              .append("\n\n");
        }
        sb.append("Objective `").append(r.objective()).append("` (higher is better), 95% bootstrap CIs:\n\n")
          .append("| | A: ").append(nameA).append(" | B: ").append(nameB).append(" | B − A |\n|---|---|---|---|\n")
          .append("| Objective | ").append(est(r.a(), false)).append(" | ").append(est(r.b(), false)).append(" | ")
          .append(est(r.difference(), true)).append(" |\n\n");
        sb.append(verdictLine(r.verdict(), r.probabilityBBetter())).append("\n\n");

        if (r.paired()) {
            sb.append("Paired: both runs used the same seed, so game ids match (").append(r.gamesA())
              .append(" pairs");
            if (r.unpairedGames() > 0) {
                sb.append("; ").append(r.unpairedGames()).append(" games recorded by only one run left out");
            }
            sb.append(").");
            if (r.sameOutcomeShare() != null) {
                sb.append(" Same result in ").append(pct(r.sameOutcomeShare())).append(" of pairs");
                if (r.outcomeCorrelation() != null) {
                    sb.append(String.format(Locale.ROOT, ", correlation %.2f", r.outcomeCorrelation()))
                      .append(r.outcomeCorrelation() < 0.1
                              ? " (little shared luck: pairing barely narrows the interval)" : "");
                }
                sb.append(".");
            }
            sb.append("\n");
        } else {
            sb.append("Unpaired: each run was resampled on its own (").append(r.gamesA()).append(" and ")
              .append(r.gamesB()).append(" games). Runs with the same seed (`--seed`) are paired game by game, ")
              .append("which usually narrows the interval.\n");
        }
        if (r.undefinedResamples() > 0) {
            sb.append(r.undefinedResamples()).append(" of ").append(r.resamples())
              .append(" resamples were left out because the objective was undefined for them.\n");
        }

        if (!r.matchups().isEmpty()) {
            sb.append("\n## Win rate by matchup\n\n| Opponent | A | B | B − A (pp) | |\n|---|---|---|---|---|\n");
            for (Comparison.MatchupDiff m : r.matchups()) {
                sb.append("| ").append(m.opponent()).append(" | ").append(est(m.a(), false)).append(" | ")
                  .append(est(m.b(), false)).append(" | ").append(est(m.difference(), true)).append(" | ")
                  .append(m.verdict() == null ? "-" : m.verdict().equals("unclear") ? "" : "B " + m.verdict())
                  .append(" |\n");
            }
            if (r.matchups().size() > 3) {
                sb.append("\nEach row's interval is 95% on its own: with many matchups, expect about 1 in 20 to exclude 0 ")
                  .append("by chance.\n");
            }
        }
        sb.append("\nAll games were played by Forge's AI: this compares how well it pilots each list.\n");
        return sb.toString();
    }

    static String verdictLine(String verdict, Double probability) {
        if (verdict == null) {
            return "The objective is undefined for at least one of the runs.";
        }
        String p = probability == null ? "" : " B came out ahead in " + pct(probability) + " of resamples.";
        return switch (verdict) {
            case "better" -> "**B is better**: the interval of B − A is above 0." + p;
            case "worse" -> "**B is worse**: the interval of B − A is below 0." + p;
            default -> "**No clear difference**: the interval of B − A includes 0. More games would narrow it." + p;
        };
    }

    /** "54.2 [50.1–58.3]", signed for differences. */
    public static String est(Estimate e, boolean signed) {
        if (e == null || e.value() == null) {
            return "-";
        }
        String f = signed ? "%+.1f" : "%.1f";
        String v = String.format(Locale.ROOT, f, e.value());
        if (e.ciLow() == null) {
            return v;
        }
        return v + " [" + String.format(Locale.ROOT, f, e.ciLow()) + ", " + String.format(Locale.ROOT, f, e.ciHigh()) + "]";
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.0f%%", 100 * v);
    }

    /** Card count changes from A to B, removals first, e.g. ["-2 Searing Blaze", "+2 Lightning Helix"]. */
    public static List<String> changes(Map<String, Integer> a, Map<String, Integer> b) {
        TreeSet<String> names = new TreeSet<>(a.keySet());
        names.addAll(b.keySet());
        Map<String, Integer> delta = new TreeMap<>();
        for (String n : names) {
            int d = b.getOrDefault(n, 0) - a.getOrDefault(n, 0);
            if (d != 0) {
                delta.put(n, d);
            }
        }
        List<String> out = new ArrayList<>();
        delta.forEach((n, d) -> {
            if (d < 0) {
                out.add(d + " " + n);
            }
        });
        delta.forEach((n, d) -> {
            if (d > 0) {
                out.add("+" + d + " " + n);
            }
        });
        return out;
    }
}
