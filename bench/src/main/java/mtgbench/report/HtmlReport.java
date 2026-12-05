package mtgbench.report;

import static mtgbench.report.Reports.fmt1;
import static mtgbench.report.Reports.fmt2;
import static mtgbench.report.Reports.ordinal;
import static mtgbench.report.Reports.pctOf;
import static mtgbench.report.Reports.rateWithCi;
import static mtgbench.report.Reports.rateWithN;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import mtgbench.config.BenchConfig;
import mtgbench.run.RunManifest;
import mtgbench.stats.Summary;
import mtgbench.stats.Summary.MatchupSummary;
import mtgbench.stats.Summary.Rate;

/**
 * The summary as one self-contained HTML page (summary.html): the same sections as summary.md, with
 * tables that sort and filter in the browser, deck names linking to their lists online, and an
 * appendix explaining every term the page uses.
 */
public final class HtmlReport {
    private HtmlReport() {}

    /**
     * @param manifest the run (for run details and deck names); may be null
     * @param links    deck name → URL of its list (see {@link DeckLinks})
     */
    public static String render(Summary s, RunManifest manifest, Map<String, String> links) {
        return new Page(s, manifest, links).render();
    }

    private record Col(String label, String term, boolean numeric) {
        static Col text(String label, String term) {
            return new Col(label, term, false);
        }

        static Col num(String label, String term) {
            return new Col(label, term, true);
        }
    }

    /** A cell's HTML and the value it sorts and filters by (null: none, sorts last). */
    private record Cell(String html, Double value) {
        static Cell text(String html) {
            return new Cell(html, null);
        }
    }

    private static final class Page {
        private final Summary s;
        private final RunManifest manifest;
        private final Map<String, String> links;
        private final Set<String> deckNames = new HashSet<>();
        private final Set<String> reasons = new LinkedHashSet<>();
        private final StringBuilder sb = new StringBuilder();
        private int tables;

        Page(Summary s, RunManifest manifest, Map<String, String> links) {
            this.s = s;
            this.manifest = manifest;
            this.links = links;
            deckNames.add(s.target());
            if (manifest != null) {
                manifest.decks().forEach(d -> deckNames.add(d.name()));
            }
            if (s.pod() == null) {
                s.matchups().forEach(m -> deckNames.add(m.opponent()));
            } else {
                deckNames.addAll(s.pod().deckWins().keySet());
            }
        }

        String render() {
            sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
              .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
              .append("<title>Benchmark: ").append(esc(s.target())).append("</title>\n<style>").append(CSS)
              .append("</style>\n</head>\n<body>\n<main>\n");
            sb.append("<h1>Benchmark: ").append(deck(s.target())).append("</h1>\n");
            sb.append("<p class=\"run\">Run <code>").append(esc(s.runId())).append("</code>")
              .append(term("run", "?")).append(runLine()).append("</p>\n");
            if (s.pod() != null) {
                podTables();
            } else {
                gauntletTable();
            }
            commanderTable();
            adaptiveLine();
            sb.append("<p>").append(term("overall", "Overall")).append(": ").append(s.gamesPlayed())
              .append(" games, ").append(term("winrate", "win rate")).append(" ").append(esc(rateWithCi(s.overall())))
              .append(", ").append(term("timeout", "timeouts")).append(" ").append(pctOf(s.timeoutRate()))
              .append(", ").append(term("error", "errors")).append(" ").append(pctOf(s.errorRate())).append("</p>\n");
            if (anyFlagged()) {
                sb.append("<p class=\"note\"><span class=\"flag\">⚠</span> = more than 5% of that matchup's games hit a ")
                  .append("limit or failed; treat its numbers with care. ").append(term("flag", "More")).append("</p>\n");
            }
            details();
            sb.append("<p class=\"note\">All games were played by ").append(term("forge", "Forge's AI"))
              .append(" on both sides. Results show how well Forge's AI pilots each deck, which can differ from ")
              .append("human play, especially for combo and control decks.</p>\n");
            runDetails();
            glossary();
            sb.append("</main>\n<script>").append(JS).append("</script>\n</body>\n</html>\n");
            return sb.toString();
        }

        private String runLine() {
            if (manifest == null) {
                return "";
            }
            BenchConfig c = manifest.config();
            List<String> parts = new ArrayList<>();
            parts.add(c.format().name().charAt(0) + c.format().name().substring(1).toLowerCase(Locale.ROOT));
            parts.add(c.mode() == BenchConfig.Mode.POD ? term("pod", "pod") : term("gauntlet", "gauntlet"));
            int opponents = c.opponents().size();
            parts.add(opponents + (opponents == 1 ? " opponent" : " opponents"));
            parts.add("Forge " + esc(manifest.forgeVersion()));
            return " · " + String.join(" · ", parts) + " · <a href=\"#run-details\">run details</a>";
        }

        // ---- Gauntlet -------------------------------------------------------------------------

        private void gauntletTable() {
            if (s.score() != null) {
                sb.append("<p class=\"score\"><strong>").append(term("score", "Score")).append(": ")
                  .append(fmt1(s.score())).append(" ± ").append(fmt1(s.scoreCiHalfWidth())).append("</strong> (")
                  .append(term("weight", "weighted")).append(" ").append(term("winrate", "win rate")).append(" ×100, ")
                  .append(term("ci", "95% CI")).append("; ").append(term("unweighted", "unweighted mean")).append(" ")
                  .append(fmt1(s.unweightedMean())).append(", ").append(term("worst", "worst matchup")).append(": ")
                  .append(deck(s.worstMatchup())).append(")</p>\n");
            }
            List<Col> cols = List.of(Col.text("Opponent", "opponent"), Col.num("Weight", "weight"),
                    Col.num("Games", "games"), Col.num("W-L-D", "wld"), Col.num("Timeout/Err", "timeout"),
                    Col.num("Win rate [95% CI]", "ci"), Col.num("On play", "play"), Col.num("On draw", "play"),
                    Col.num("Avg rounds", "rounds"));
            List<List<Cell>> rows = new ArrayList<>();
            for (MatchupSummary m : s.matchups()) {
                rows.add(List.of(
                        new Cell(deck(m.opponent()) + flag(m), null),
                        new Cell(fmt2(m.weight()), m.weight()),
                        new Cell(String.valueOf(m.games()), (double) m.games()),
                        new Cell(m.wins() + "-" + m.losses() + "-" + m.draws(), (double) m.wins()),
                        new Cell(m.timeouts() + "/" + m.errors(), (double) (m.timeouts() + m.errors())),
                        rateCell(m.all()),
                        pctCell(m.onPlay()),
                        pctCell(m.onDraw()),
                        new Cell(m.avgRounds() == null ? "-" : fmt1(m.avgRounds()), m.avgRounds())));
            }
            table("Matchups", cols, rows,
                    "W-L-D sorts and filters by wins, Timeout/Err by their sum, rates by percent.");
        }

        // ---- Pod ------------------------------------------------------------------------------

        private void podTables() {
            Summary.PodSummary p = s.pod();
            MatchupSummary t = s.matchups().get(0);
            if (s.score() != null) {
                sb.append("<p class=\"score\"><strong>").append(term("podscore", "Pod score")).append(": ")
                  .append(fmt1(s.score())).append(" ± ").append(fmt1(s.scoreCiHalfWidth())).append("</strong> (50 = the ")
                  .append(term("fair", "fair share")).append(" of a ").append(p.players()).append("-player table, ")
                  .append(term("ci", "95% CI")).append(")</p>\n");
            }
            sb.append("<p>").append(term("target", "Target")).append(" won ").append(esc(rateWithCi(p.winShare())))
              .append(" of ").append(term("decided", "decided games")).append(" (").append(term("fair", "fair share"))
              .append(" ").append(pctOf(p.fairShare())).append("); ").append(t.wins()).append("-").append(t.losses())
              .append("-").append(t.draws()).append(" ").append(term("wld", "W-L-D")).append(", ").append(t.timeouts())
              .append(" ").append(term("timeout", "timeouts")).append(", ").append(t.errors()).append(" ")
              .append(term("error", "errors"))
              .append(t.avgRounds() == null ? "" : ", " + term("rounds", "average round") + " " + fmt1(t.avgRounds()))
              .append(flag(t)).append("</p>\n");
            if (p.meanPlacement() != null) {
                List<String> places = new ArrayList<>();
                p.placements().forEach((place, n) -> places.add(ordinal(place) + " " + n));
                sb.append("<p>").append(term("placement", "Mean placement")).append(" ").append(fmt2(p.meanPlacement()))
                  .append(" (").append(String.join(", ", places)).append(")</p>\n");
            }

            List<List<Cell>> seats = new ArrayList<>();
            for (int seat = 0; seat < p.bySeat().size(); seat++) {
                Rate r = p.bySeat().get(seat);
                seats.add(List.of(new Cell(String.valueOf(seat + 1), (double) seat + 1),
                        new Cell(esc(rateWithN(r)), r.rate() == null ? null : 100 * r.rate())));
            }
            table("Win rate by seat", List.of(Col.num("Target's seat (turn order)", "seat"),
                    Col.num("Win rate", "n")), seats, null);

            List<List<Cell>> wins = new ArrayList<>();
            p.deckWins().forEach((d, n) -> wins.add(List.of(Cell.text(deck(d)), new Cell(String.valueOf(n), (double) n))));
            table("Wins by deck", List.of(Col.text("Deck", "deckwins"), Col.num("Wins", "deckwins")), wins, null);

            if (!p.winnerWhenTargetLost().isEmpty() || !p.targetEliminatedBy().isEmpty()) {
                sb.append("<p>When the target lost, the winner was: ").append(deckList(p.winnerWhenTargetLost()))
                  .append("</p>\n<p>").append(term("lastdamage", "Last damage")).append(" to the target came from: ")
                  .append(deckList(p.targetEliminatedBy())).append("</p>\n");
            }
        }

        // ---- Commander ------------------------------------------------------------------------

        private void commanderTable() {
            if (s.matchups().stream().noneMatch(m -> m.commander() != null)) {
                return;
            }
            sb.append("<h3>Commander</h3>\n");
            List<Col> cols = List.of(Col.text("Opponent", "opponent"), Col.num("Wins by cmdr dmg", "cmddmg"),
                    Col.num("Losses to cmdr dmg", "cmddmg"), Col.num("Cast commander", "cast"),
                    Col.num("Casts/game", "casts"), Col.num("First cast (round)", "firstcast"));
            List<List<Cell>> rows = new ArrayList<>();
            for (MatchupSummary m : s.matchups()) {
                Summary.CommanderStats c = m.commander();
                if (c == null) {
                    continue;
                }
                rows.add(List.of(Cell.text(opponent(m)),
                        new Cell(String.valueOf(c.winsByCommanderDamage()), (double) c.winsByCommanderDamage()),
                        new Cell(String.valueOf(c.lossesByCommanderDamage()), (double) c.lossesByCommanderDamage()),
                        new Cell(pctOf(c.castRate()), 100 * c.castRate()),
                        new Cell(fmt1(c.avgCasts()), c.avgCasts()),
                        new Cell(c.avgFirstCastRound() == null ? "-" : fmt1(c.avgFirstCastRound()),
                                c.avgFirstCastRound())));
            }
            table("Commander", cols, rows, null);
        }

        private void adaptiveLine() {
            Summary.AdaptiveSummary a = s.adaptive();
            if (a == null) {
                return;
            }
            String target = "±" + pctOf(a.targetCi());
            sb.append("<p>").append(term("adaptive", "Adaptive game count")).append(": ");
            if (!a.finished()) {
                sb.append("unfinished, still playing toward a ").append(term("ci", "95% CI")).append(" of ").append(target);
            } else if (a.capped().isEmpty()) {
                sb.append("stopped when every ").append(term("ci", "95% CI")).append(" was within ").append(target);
            } else {
                List<String> capped = a.capped().stream().map(this::deckOrText).toList();
                sb.append("stopped at ").append(target).append(", except ").append(String.join(", ", capped))
                  .append(", which reached the cap of ").append(a.maxGames()).append(" games first");
            }
            sb.append("</p>\n");
        }

        // ---- Detail sections ------------------------------------------------------------------

        private void details() {
            sb.append("<h2 id=\"mulligans\">Mulligans</h2>\n");
            List<Col> cols = List.of(Col.text("Opponent", "opponent"), Col.num("Target mulligans", "mulligan"),
                    Col.num("Opponent mulligans", "mulligan"), Col.num("Win rate after mulligan", "mullwr"),
                    Col.num("Win rate keeping 7", "mullwr"));
            List<List<Cell>> rows = new ArrayList<>();
            for (MatchupSummary m : s.matchups()) {
                Summary.MulliganStats ms = m.mulligans();
                rows.add(List.of(Cell.text(opponent(m)), share(ms.targetRate()), share(ms.opponentRate()),
                        rateNCell(ms.afterMulligan()), rateNCell(ms.withoutMulligan())));
            }
            table("Mulligans", cols, rows, null);

            sb.append("<h2 id=\"endings\">How games ended</h2>\n");
            rows = new ArrayList<>();
            for (MatchupSummary m : s.matchups()) {
                rows.add(List.of(Cell.text(opponent(m)), reasonCell(m.targetWinReasons()),
                        reasonCell(m.targetLossReasons())));
            }
            table("How games ended", List.of(Col.text("Opponent", "opponent"), Col.text("Target won by", "reasons"),
                    Col.text("Target lost to", "reasons")), rows, "Filter by reason, e.g. Milled.");

            sb.append("<h2 id=\"length\">Game length</h2>\n<p>The ").append(term("round", "round"))
              .append(" the game ended; a round is one turn for each player. Bars are scaled per matchup.</p>\n");
            sb.append("<div class=\"controls\"><input type=\"search\" class=\"hist-filter\" placeholder=\"Filter by opponent…\" ")
              .append("aria-label=\"Filter game length by opponent\"> <button type=\"button\" class=\"hist-open\">Expand all</button> ")
              .append("<button type=\"button\" class=\"hist-close\">Collapse all</button> <span class=\"hist-count\"></span></div>\n");
            sb.append("<div class=\"hists\">\n");
            boolean open = s.matchups().size() <= 4;
            for (MatchupSummary m : s.matchups()) {
                histogram(m, open);
            }
            sb.append("</div>\n");
            cards();
        }

        private void cards() {
            if (s.cards() == null || s.cards().isEmpty()) {
                return;
            }
            sb.append("<h2 id=\"cards\">Cards</h2>\n<p>The ").append(term("target", "target")).append("'s ")
              .append(term("winrate", "win rate")).append(" in ").append(term("decided", "decided games"))
              .append(" depending on whether a card was ").append(term("inhand", "in its hand")).append(", over all ")
              .append(s.pod() == null ? "matchups" : "games").append(" pooled. These are correlations, not causes: ")
              .append("long games draw more cards. Use them to choose which changes to test. Sorted by ")
              .append(term("effect", "in-hand effect")).append(", lowest first.</p>\n");
            List<Col> cols = List.of(Col.text("Card", "inhand"), Col.num("In hand", "inhand"),
                    Col.num("Win rate in hand [95% CI]", "inhand"), Col.num("Not in hand", "inhand"),
                    Col.num("In-hand effect (pp)", "effect"), Col.num("Opening hand", "opening"),
                    Col.num("Played when in hand", "played"), Col.num("Plays/game", "plays"));
            List<List<Cell>> rows = new ArrayList<>();
            for (Summary.CardSummary c : Reports.cardsByEffect(s.cards())) {
                rows.add(List.of(Cell.text(esc(c.name())),
                        new Cell(c.gamesInHand() + " (" + pctOf(c.inHandShare()) + ")", (double) c.gamesInHand()),
                        rateCell(c.inHand()),
                        rateNCell(c.notInHand()),
                        new Cell(esc(Reports.effect(c)), c.inHandEffect() == null ? null : 100 * c.inHandEffect()),
                        rateNCell(c.openingHand()),
                        share(c.playedShare()),
                        new Cell(fmt2(c.playsPerGame()), c.playsPerGame())));
            }
            table("Cards", cols, rows, "In hand sorts by games; effects by percentage points.");
        }

        private void histogram(MatchupSummary m, boolean open) {
            SortedSet<Integer> rounds = new TreeSet<>(m.winRounds().keySet());
            rounds.addAll(m.lossRounds().keySet());
            int max = 1;
            for (int r : rounds) {
                max = Math.max(max, Math.max(m.winRounds().getOrDefault(r, 0), m.lossRounds().getOrDefault(r, 0)));
            }
            sb.append("<details class=\"hist\" data-name=\"").append(esc(m.opponent().toLowerCase(Locale.ROOT))).append("\"")
              .append(open ? " open" : "").append("><summary>vs ").append(opponent(m))
              .append(m.avgRounds() == null ? "" : " <span class=\"muted\">(average round " + fmt1(m.avgRounds()) + ")</span>")
              .append("</summary>\n");
            if (rounds.isEmpty()) {
                sb.append("<p class=\"muted\">No decided games.</p>\n</details>\n");
                return;
            }
            sb.append("<table class=\"histogram\"><thead><tr><th>Round</th><th>Target wins</th><th>Target losses</th>")
              .append("</tr></thead><tbody>\n");
            for (int r : rounds) {
                int w = m.winRounds().getOrDefault(r, 0), l = m.lossRounds().getOrDefault(r, 0);
                sb.append("<tr><td>").append(r).append("</td><td>").append(bar(w, max, "win")).append("</td><td>")
                  .append(bar(l, max, "loss")).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n</details>\n");
        }

        private static String bar(int n, int max, String kind) {
            if (n == 0) {
                return "";
            }
            String width = String.format(Locale.ROOT, "%.1f", Math.max(1.0, 100.0 * n / max));
            return "<span class=\"bar " + kind + "\" style=\"width:" + width + "%\"></span><span class=\"n\">" + n + "</span>";
        }

        // ---- Appendices -----------------------------------------------------------------------

        private void runDetails() {
            if (manifest == null) {
                return;
            }
            BenchConfig c = manifest.config();
            sb.append("<h2 id=\"run-details\">Appendix A: Run details</h2>\n<dl class=\"facts\">\n");
            fact(term("run", "Run ID"), "<code>" + esc(manifest.runId()) + "</code>");
            fact("Format", esc(c.format().name().toLowerCase(Locale.ROOT)));
            fact("Mode", c.mode() == BenchConfig.Mode.POD ? term("pod", "pod") : term("gauntlet", "gauntlet"));
            fact(c.mode() == BenchConfig.Mode.POD ? "Games (table)" : "Games per matchup",
                    c.adaptive() == null ? String.valueOf(c.games())
                            : c.games() + " first, up to " + c.adaptive().maxGames() + " (" + term("adaptive", "adaptive")
                                    + ", target " + term("ci", "CI") + " ±" + pctOf(c.adaptive().targetCi()) + ")");
            fact(term("timeout", "Round limit"), c.maxRounds() + " rounds");
            fact(term("timeout", "Time limit"), c.gameTimeoutSec() + " s per game");
            fact(term("forge", "AI profile"), c.aiProfile() == null ? "Forge default" : esc(c.aiProfile()));
            fact(term("seed", "Seed"), String.valueOf(c.seed()));
            fact("Versions", "mtgbench " + esc(manifest.mtgbenchVersion()) + ", " + term("forge", "Forge") + " "
                    + esc(manifest.forgeVersion()));
            sb.append("</dl>\n");

            List<List<Cell>> rows = new ArrayList<>();
            for (RunManifest.DeckInfo d : manifest.decks()) {
                String url = links.get(d.name());
                rows.add(List.of(Cell.text(esc(d.role())), Cell.text(deck(d.name())),
                        Cell.text(url == null ? "<span class=\"muted\">none</span>" : "<a href=\"" + esc(url)
                                + "\" rel=\"noopener noreferrer\">" + esc(host(url)) + "</a>"),
                        Cell.text("<code>" + esc(d.path() == null ? "" : d.path().getFileName().toString()) + "</code>"),
                        Cell.text("<code title=\"" + esc(d.sha256()) + "\">" + esc(abbrev(d.sha256())) + "</code>"),
                        Cell.text(esc(String.join("; ", d.warnings() == null ? List.of() : d.warnings())))));
            }
            table("Decks", List.of(Col.text("Role", "target"), Col.text("Deck", "decklink"),
                    Col.text("List online", "decklink"), Col.text("File", "decklink"), Col.text("SHA-256", "sha"),
                    Col.text("Warnings", null)), rows, null);
        }

        private void fact(String name, String value) {
            sb.append("<dt>").append(name).append("</dt><dd>").append(value).append("</dd>\n");
        }

        private void glossary() {
            boolean pod = s.pod() != null;
            boolean commander = s.matchups().stream().anyMatch(m -> m.commander() != null);
            int maxRounds = manifest == null ? -1 : manifest.config().maxRounds();
            int timeoutSec = manifest == null ? -1 : manifest.config().gameTimeoutSec();
            sb.append("<h2 id=\"glossary\">Appendix ").append(manifest == null ? "" : "B")
              .append(manifest == null ? "" : ": ").append("Terms used in this report</h2>\n<dl class=\"glossary\">\n");

            def("target", "Target deck", "The deck being benchmarked. Every number in this report is from its point of "
                    + "view: a win is a game the target won, a loss one it lost.");
            if (pod) {
                def("pod", "Pod", "All decks sit at one multiplayer table and play free-for-all; the last player standing "
                        + "wins. The report then has a single “matchup”: the table.");
                def("opponent", "Opponent", "In this pod run, the rows of the detail tables are the whole table, not "
                        + "a single opposing deck.");
            } else {
                def("gauntlet", "Gauntlet", "The target plays a series of two-player games against each opponent in "
                        + "turn. Each opponent is one matchup, with its own row in the tables.");
                def("opponent", "Opponent", "The deck the target played in that matchup. A deck name links to its list "
                        + "online, when the deck file names one.");
            }
            def("decklink", "Deck links", "Deck names link to where their list was taken from: the Archidekt page for "
                    + "decks fetched with <code>mtgbench fetch</code>, Wizards of the Coast's decklist article for "
                    + "precons, or any <code># Source: &lt;url&gt;</code> line in the deck file's header. A name with a "
                    + "dotted underline has no link because its deck file names no source.");
            def("matchup", "Matchup", pod ? "The table as a whole." : "All games between the target and one opponent.");
            def("games", "Games", "Every game played in the matchup, including timeouts and errors.");
            def("decided", "Decided game", "A game that ended in a win, loss or draw. Timeouts and errors are not "
                    + "decided: they are left out of every rate and average in this report and counted separately.");
            def("wld", "W-L-D", "The target's wins, losses and draws (decided games only). A draw is a game that "
                    + "ended with no winner, e.g. every remaining player lost at the same time.");
            def("timeout", "Timeout", "A game the harness stopped before it had a result: it reached the round limit"
                    + (maxRounds > 0 ? " (" + maxRounds + " rounds in this run)" : "")
                    + " or ran past the time limit" + (timeoutSec > 0 ? " (" + timeoutSec + " seconds)" : "")
                    + ". It counts as neither a win nor a loss. In “Timeout/Err” the first number is timeouts.");
            def("error", "Error", "A game Forge failed to finish because of a crash or internal error. Like a timeout "
                    + "it is not decided. The second number of “Timeout/Err”.");
            def("winrate", "Win rate", "(wins + ½ × draws) ÷ decided games: the share of decided games the target won, "
                    + "with a draw counted as half a win.");
            def("ci", "95% CI (confidence interval)", "The range the target's true win rate (what it would converge to "
                    + "over endlessly many games with the same decks and AI) lies in, with 95% confidence, given the "
                    + "games played. “67.7% [57.8%–76.2%]” means 67.7% was observed and the true rate is very likely "
                    + "between 57.8% and 76.2%. It narrows as games are added: about ±10 percentage points at 100 decided "
                    + "games, ±3 at 1,000. It is a Wilson score interval, which stays accurate near 0% and 100% and with "
                    + "few games. When two matchups' intervals overlap heavily, the games played don't show that one is "
                    + "really better than the other. The bar under each rate draws the interval on a 0–100% scale, with "
                    + "a tick at 50% and a dot at the observed rate. “±” values (score, adaptive target) are half the "
                    + "interval's width.");
            def("pp", "Percentage points", "Differences between percentages are in percentage points: ±5% around a "
                    + "60% win rate means 55%–65%.");
            if (!pod) {
                def("score", "Score", "The weighted average of the matchups' win rates, ×100. 50 means the target wins "
                        + "half its games against the field as weighted; 64.4 means 64.4%. The ± is its 95% CI half-width, "
                        + "combined from each matchup's uncertainty (normal approximation). Matchups without a decided "
                        + "game are left out.");
                def("weight", "Weight", "How much a matchup counts toward the score: the opponent's share of the "
                        + "expected metagame, set per opponent in the run's configuration (1.00 by default). Weights "
                        + "are normalized to sum to 1 over the matchups in the score, so equal weights mean a plain "
                        + "average.");
                def("unweighted", "Unweighted mean", "The plain average of the matchups' win rates ×100, ignoring "
                        + "weights. It equals the score when all weights are equal.");
                def("worst", "Worst matchup", "The opponent the target has the lowest win rate against.");
                def("play", "On play / On draw", "The target's win rate in games where it took the first turn (on "
                        + "the play) or where its opponent did (on the draw). The player who goes first in a two-player "
                        + "game skips their first draw. Games are split about evenly between the two.");
            } else {
                def("podscore", "Pod score", "100 × win share × players ÷ 2, capped at 100. Winning exactly the fair "
                        + "share scores 50, like a 50% win rate in a gauntlet. The ± is its 95% CI half-width.");
                def("fair", "Fair share", "1 ÷ number of players: what an average deck would win at this table.");
                def("placement", "Placement", "The target's finishing place in a game with a winner: 1st is the winner, "
                        + "2nd the last player eliminated, and so on. The mean is over games that had a winner.");
                def("seat", "Seat", "Turn order at the table. Seat 1 takes the first turn. Seats rotate between games so "
                        + "each deck plays from each seat.");
                def("deckwins", "Wins by deck", "How many decided games each deck at the table won, the target included.");
                def("lastdamage", "Last damage", "In games the target lost to life loss or commander damage, the deck "
                        + "that dealt it the final damage.");
            }
            def("n", "n", "“(n=42)” after a rate is the number of decided games it is based on. Rates over a small n "
                    + "are unreliable.");
            def("round", "Round", "One turn for every player at the table: round 5 is each player's fifth turn. "
                    + "Forge itself counts every player's turn, so a two-player game in round 5 is on Forge's turn 9 "
                    + "or 10.");
            def("rounds", "Avg rounds / average round", "The average round in which the matchup's decided games ended.");
            if (anyFlagged()) {
                def("flag", "⚠ (flagged matchup)", "More than 5% of the matchup's games were timeouts or errors. Its "
                        + "rates leave those games out, which can bias them: if the target's slowest games are the ones "
                        + "that time out, its real win rate may be higher or lower than shown.");
            }
            def("mulligan", "Mulligan / Target mulligans / Opponent mulligans", "A mulligan is shuffling away an "
                    + "opening hand to draw a new one with fewer cards to keep. “Target mulligans” is the share of decided "
                    + "games in which the target took at least one; “Opponent mulligans” the same for "
                    + (pod ? "any other player at the table." : "the opponent."));
            def("mullwr", "Win rate after mulligan / keeping 7", "The target's win rate in decided games where it "
                    + "mulliganed at least once, and in games where it kept its first seven cards.");
            def("reasons", "Target won by / Target lost to", "How decided games ended, with counts: for wins, how the "
                    + (pod ? "last remaining opponent" : "opponent") + " lost; for losses, how the target lost. The names "
                    + "are Forge's game-loss reasons, explained below.");
            for (String r : reasons) {
                String text = REASONS.get(r);
                def("reason-" + slug(r), r, text != null ? text : "A game-loss reason reported by Forge.");
            }
            if (commander) {
                def("cmddmg", "Wins by / Losses to cmdr dmg", "Decided games the target won because "
                        + (pod ? "an" : "the") + " opponent took 21 or more combat damage from a single commander (a "
                        + "Commander rule that ends the game for that player regardless of life), and games the target "
                        + "lost that way.");
                def("cast", "Cast commander", "Share of decided games in which the target cast its commander at least "
                        + "once.");
                def("casts", "Casts/game", "Average number of times per decided game the target cast its commander. "
                        + "Recasting a commander after it died or was exiled costs {2} more each time.");
                def("firstcast", "First cast (round)", "Average round of the target's first commander cast, over the "
                        + "games where it cast it at all.");
            }
            if (s.cards() != null && !s.cards().isEmpty()) {
                def("inhand", "In hand", "A card was in hand in a game if a copy was in the opening hand the target "
                        + "kept, or was put into its hand from its library later (drawn, or found by a tutor). “In hand” "
                        + "counts those decided games, with their share of all decided games; the next two columns are "
                        + "the target's win rate in those games and in the rest. Cards that never left the library in "
                        + "any game are not listed" + (commander ? ", and neither are commanders" : "") + ".");
                def("effect", "In-hand effect", "Win rate with the card in hand minus win rate without it, in "
                        + "percentage points, with its 95% CI half-width (normal approximation). It shows how the card "
                        + "goes with winning, not how much it causes it: cards drawn in long games, lands, and cards "
                        + "that are drawn when already ahead are all skewed by the kind of game they appear in. A low "
                        + "effect makes a card a candidate to test cutting; an effect whose CI includes 0 shows no "
                        + "difference at all. Cards in hand in every game, or in none, have no effect.");
                def("opening", "Opening hand", "The target's win rate in games where a copy of the card was in the "
                        + "opening hand it kept (after any mulligans).");
                def("played", "Played when in hand", "Share of the games with the card in hand in which the target "
                        + "cast a copy or played it as a land. A card often held but rarely played is one the AI can't "
                        + "use well, or that waits for conditions that rarely come up.");
                def("plays", "Plays/game", "Casts and land plays of the card per decided game, over all decided games, "
                        + "from any zone (flashback and the like included).");
            }
            if (s.adaptive() != null) {
                def("adaptive", "Adaptive game count", "Instead of a fixed number of games, the run played in stages, "
                        + "adding games to each matchup until its 95% CI was narrower than the target (±"
                        + pctOf(s.adaptive().targetCi()) + ") or it reached the cap of " + s.adaptive().maxGames()
                        + " games. Matchups near 50% need the most games; lopsided ones stop early.");
            }
            def("overall", "Overall", "All games of the run pooled together. Its win rate counts every decided game "
                    + "equally, so" + (pod ? " it is the target's win share." : " matchups with more games weigh more; "
                    + "unlike the score, it ignores weights.") + " Timeouts and errors are shares of all games played.");
            def("forge", "Forge / Forge AI", "Forge is the open-source Magic: The Gathering rules engine that played "
                    + "these games. Every player, the target included, was controlled by Forge's built-in AI (with the "
                    + "run's AI profile), so results measure how well that AI plays each deck.");
            def("run", "Run ID", "The name of this run's results directory: the time it started plus a random "
                    + "suffix.");
            def("seed", "Seed", "The random seed that fixes the run's schedule and each game's shuffles; replaying a "
                    + "game with the same seed (<code>mtgbench replay</code>) starts it the same way.");
            if (manifest != null) {
                def("sha", "SHA-256", "A fingerprint of the deck file as it was when the run started, so results can "
                        + "be traced to the exact list. Hover to see it in full.");
            }
            sb.append("</dl>\n");
        }

        private void def(String id, String name, String html) {
            sb.append("<dt id=\"g-").append(id).append("\">").append(esc(name)).append("</dt><dd>").append(html)
              .append("</dd>\n");
        }

        // ---- Tables ---------------------------------------------------------------------------

        private void table(String caption, List<Col> cols, List<List<Cell>> rows, String hint) {
            int id = ++tables;
            sb.append("<div class=\"tbl\">\n<div class=\"controls\"><input type=\"search\" class=\"search\" placeholder=\"Filter rows…\" ")
              .append("aria-label=\"Filter ").append(esc(caption)).append(" rows\"> <span class=\"count\"></span>")
              .append(" <span class=\"hint\">Click a column to sort. Number columns take <code>&gt;60</code>, ")
              .append("<code>&lt;=5</code> or <code>40..60</code>.").append(hint == null ? "" : " " + esc(hint))
              .append("</span></div>\n<div class=\"scroll\"><table class=\"data\" id=\"t").append(id).append("\">")
              .append("<caption>").append(esc(caption)).append("</caption>\n<thead><tr class=\"names\">");
            for (Col c : cols) {
                sb.append("<th scope=\"col\" tabindex=\"0\"").append(c.numeric() ? " data-type=\"num\"" : "").append(">")
                  .append(esc(c.label()));
                if (c.term() != null) {
                    sb.append(" ").append(term(c.term(), "?"));
                }
                sb.append("</th>");
            }
            sb.append("</tr>\n<tr class=\"filters\">");
            for (Col c : cols) {
                sb.append("<th><input type=\"text\" aria-label=\"Filter ").append(esc(c.label())).append("\" placeholder=\"")
                  .append(c.numeric() ? "&gt;, &lt;, a..b" : "contains").append("\"></th>");
            }
            sb.append("</tr></thead>\n<tbody>\n");
            for (List<Cell> row : rows) {
                sb.append("<tr>");
                for (int i = 0; i < row.size(); i++) {
                    Cell cell = row.get(i);
                    sb.append("<td");
                    if (cols.get(i).numeric()) {
                        sb.append(" data-v=\"").append(cell.value() == null ? "" : String.format(Locale.ROOT, "%.6f",
                                cell.value())).append("\"");
                    }
                    sb.append(">").append(cell.html()).append("</td>");
                }
                sb.append("</tr>\n");
            }
            sb.append("</tbody></table></div>\n</div>\n");
        }

        private Cell rateCell(Rate r) {
            if (r.rate() == null) {
                return new Cell("-", null);
            }
            return new Cell("<span class=\"rate\">" + esc(rateWithCi(r)) + "</span>" + ciBar(r), 100 * r.rate());
        }

        private static String ciBar(Rate r) {
            double lo = 100 * r.ciLow(), hi = 100 * r.ciHigh(), p = 100 * r.rate();
            return String.format(Locale.ROOT, "<span class=\"ci\" aria-hidden=\"true\"><span class=\"ci-range\" "
                    + "style=\"left:%.1f%%;width:%.1f%%\"></span><span class=\"ci-pt\" style=\"left:%.1f%%\"></span></span>",
                    lo, Math.max(0.5, hi - lo), p);
        }

        private static Cell pctCell(Rate r) {
            return r.rate() == null ? new Cell("-", null) : new Cell(pctOf(r.rate()), 100 * r.rate());
        }

        private static Cell rateNCell(Rate r) {
            return new Cell(esc(rateWithN(r)), r.rate() == null ? null : 100 * r.rate());
        }

        private static Cell share(Double v) {
            return v == null ? new Cell("-", null) : new Cell(pctOf(v), 100 * v);
        }

        private Cell reasonCell(Map<String, Integer> counts) {
            if (counts.isEmpty()) {
                return Cell.text("-");
            }
            List<String> parts = new ArrayList<>();
            counts.forEach((reason, n) -> {
                reasons.add(reason);
                parts.add("<a class=\"term\" href=\"#g-reason-" + slug(reason) + "\">" + esc(reason) + "</a> " + n);
            });
            return Cell.text(String.join(", ", parts));
        }

        // ---- Bits -----------------------------------------------------------------------------

        private boolean anyFlagged() {
            return s.matchups().stream().anyMatch(MatchupSummary::flagged);
        }

        private String flag(MatchupSummary m) {
            return m.flagged() ? " <a class=\"flag\" href=\"#g-flag\" title=\"More than 5% of these games were "
                    + "timeouts or errors\">⚠</a>" : "";
        }

        private String opponent(MatchupSummary m) {
            return s.pod() != null ? esc(m.opponent()) : deck(m.opponent());
        }

        private String deckOrText(String name) {
            return deckNames.contains(name) ? deck(name) : esc(name);
        }

        private String deckList(Map<String, Integer> counts) {
            if (counts.isEmpty()) {
                return "-";
            }
            List<String> parts = new ArrayList<>();
            counts.forEach((d, n) -> parts.add(deckOrText(d) + " " + n));
            return String.join(", ", parts);
        }

        /** A deck name, linked to its list when one is known. */
        private String deck(String name) {
            if (name == null) {
                return "-";
            }
            String url = links.get(name);
            if (url == null) {
                return "<span class=\"deck nolink\" title=\"The deck file names no source online\">" + esc(name) + "</span>";
            }
            return "<a class=\"deck\" href=\"" + esc(url) + "\" target=\"_blank\" rel=\"noopener noreferrer\">"
                    + esc(name) + "</a>";
        }

        /** A link to the glossary entry {@code id}. */
        private static String term(String id, String label) {
            if ("?".equals(label)) {
                return "<a class=\"q\" href=\"#g-" + id + "\" title=\"What does this mean?\" aria-label=\"Explain\">?</a>";
            }
            return "<a class=\"term\" href=\"#g-" + id + "\">" + esc(label) + "</a>";
        }
    }

    /** Forge's GameLossReason values, as they read in this report. */
    private static final Map<String, String> REASONS = Map.of(
            "LifeReachedZero", "The player's life total dropped to 0 or less.",
            "Milled", "The player had to draw a card from an empty library.",
            "Poisoned", "The player got 10 or more poison counters (e.g. from infect or toxic).",
            "CommanderDamage", "The player took 21 or more combat damage from a single commander.",
            "SpellEffect", "A card's effect said the player loses the game.",
            "OpponentWon", "Another player won through a card that says “you win the game” (an alternate win "
                    + "condition), so this player lost without being reduced to 0 life.",
            "Conceded", "The player (Forge's AI) conceded.",
            "IntentionalDraw", "The players agreed to a draw.",
            "Unknown", "Forge recorded no reason for the loss.");

    private static String slug(String s) {
        return s.replaceAll("[^A-Za-z0-9]+", "-").toLowerCase(Locale.ROOT);
    }

    private static String host(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? url : h.replaceFirst("^www\\.", "");
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    private static String abbrev(String sha) {
        return sha == null ? "" : sha.length() > 12 ? sha.substring(0, 12) + "…" : sha;
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    private static final String CSS = """
            :root{color-scheme:light dark;--bg:#fbfbfa;--fg:#1d1d1b;--muted:#6b6b66;--line:#deded8;--row:#f2f2ee;\
            --head:#ecece6;--accent:#2f5fb3;--win:#3b8a4f;--loss:#c0533a;--warn:#b7791f;--ci:#9db7e6}
            @media (prefers-color-scheme:dark){:root{--bg:#18181a;--fg:#e6e6e1;--muted:#9a9a94;--line:#38383b;\
            --row:#202023;--head:#26262a;--accent:#8fb0ee;--win:#6cbf7f;--loss:#e7866f;--warn:#e0b14f;--ci:#3e5a8c}}
            *{box-sizing:border-box}
            body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
            main{max-width:1280px;margin:0 auto;padding:24px 20px 64px}
            h1{font-size:1.7rem;margin:0 0 4px}h2{font-size:1.3rem;margin:40px 0 8px;padding-top:8px;border-top:1px solid var(--line)}
            h3{font-size:1.1rem;margin:28px 0 8px}
            a{color:var(--accent)}a.deck{text-decoration:none;border-bottom:1px solid currentColor}
            .deck.nolink{border-bottom:1px dotted var(--muted);cursor:help}
            a.term{color:inherit;text-decoration:underline dotted var(--muted);text-underline-offset:3px}
            a.q{display:inline-block;font-size:.7rem;line-height:1.1rem;width:1.1rem;text-align:center;border-radius:50%;\
            border:1px solid var(--line);color:var(--muted);text-decoration:none;vertical-align:1px;font-weight:600}
            a.q:hover{color:var(--accent);border-color:var(--accent)}
            .run{color:var(--muted);margin-top:0}.muted{color:var(--muted)}.note{color:var(--muted);font-size:.93rem}
            .score{font-size:1.05rem}.score strong{font-size:1.25rem}
            .flag{color:var(--warn);text-decoration:none}
            code{font:.88em ui-monospace,SFMono-Regular,Menlo,monospace}
            .controls{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin:10px 0 6px}
            .controls .hint,.controls .count,.hist-count{color:var(--muted);font-size:.85rem}
            input,button{font:inherit;font-size:.9rem;color:var(--fg);background:var(--bg);border:1px solid var(--line);\
            border-radius:5px;padding:4px 8px}
            input.search,input.hist-filter{min-width:240px}button{cursor:pointer}
            .scroll{overflow-x:auto;border:1px solid var(--line);border-radius:6px;max-height:80vh}
            table{border-collapse:collapse;width:100%;font-variant-numeric:tabular-nums}
            caption{text-align:left;font-weight:600;padding:6px 10px;color:var(--muted);font-size:.85rem}
            th,td{padding:5px 10px;text-align:left;border-bottom:1px solid var(--line);vertical-align:top}
            table.data td[data-v]{white-space:nowrap}
            thead th{background:var(--head);position:sticky;z-index:1;white-space:nowrap}
            thead tr.names th{top:0;cursor:pointer;user-select:none}
            thead tr.filters th{top:2.1rem;padding-top:2px;padding-bottom:6px}
            thead tr.filters input{width:100%;min-width:70px;padding:2px 6px;font-size:.82rem}
            thead tr.names th::after{content:"";display:inline-block;width:1em;color:var(--muted)}
            th[aria-sort=ascending]::after{content:" ▲"}th[aria-sort=descending]::after{content:" ▼"}
            tbody tr:nth-child(even){background:var(--row)}
            .ci{display:block;position:relative;height:5px;margin-top:3px;min-width:120px;background:var(--line);\
            border-radius:3px;background-image:linear-gradient(to right,transparent calc(50% - 1px),var(--muted) \
            calc(50% - 1px),var(--muted) calc(50% + 1px),transparent calc(50% + 1px))}
            .ci-range{position:absolute;top:0;bottom:0;background:var(--ci);border-radius:3px}
            .ci-pt{position:absolute;top:-2px;width:9px;height:9px;margin-left:-4.5px;border-radius:50%;background:var(--accent)}
            .hists{display:grid;grid-template-columns:repeat(auto-fill,minmax(380px,1fr));gap:8px;align-items:start}
            details.hist{border:1px solid var(--line);border-radius:6px;padding:4px 10px}
            details.hist summary{cursor:pointer;padding:2px 0}
            table.histogram td,table.histogram th{padding:1px 6px;border:0;font-size:.85rem}
            table.histogram td:first-child{text-align:right;color:var(--muted);width:3em}
            table.histogram td{width:45%}
            .bar{display:inline-block;height:.8em;vertical-align:-1px;border-radius:2px;max-width:calc(100% - 3em)}
            .bar.win{background:var(--win)}.bar.loss{background:var(--loss)}.n{margin-left:4px;font-size:.8rem}
            dl.glossary dt{font-weight:600;margin-top:14px}dl.glossary dd{margin:2px 0 0 0;max-width:80ch}
            dl.glossary dt:target,dl.glossary dt:target+dd{background:var(--row)}
            dl.facts{display:grid;grid-template-columns:max-content 1fr;gap:2px 18px}dl.facts dt{color:var(--muted)}\
            dl.facts dd{margin:0}
            """;

    private static final String JS = """
            (function(){
              function num(td){var v=td.getAttribute('data-v');return v===null||v===''?null:parseFloat(v);}
              var OP=/^(<=|>=|<|>|=)\\s*(-?\\d+(?:\\.\\d+)?)%?$/, RANGE=/^(-?\\d+(?:\\.\\d+)?)\\s*\\.\\.\\s*(-?\\d+(?:\\.\\d+)?)$/;
              function match(expr,td,numeric){
                expr=expr.trim();if(!expr)return true;
                if(numeric){
                  var m=OP.exec(expr),r=RANGE.exec(expr);
                  if(m||r){
                    var x=num(td);if(x===null)return false;
                    if(r)return x>=parseFloat(r[1])&&x<=parseFloat(r[2]);
                    var y=parseFloat(m[2]);
                    switch(m[1]){case'<':return x<y;case'<=':return x<=y;case'>':return x>y;case'>=':return x>=y;default:return Math.abs(x-y)<1e-9;}
                  }
                }
                return td.textContent.toLowerCase().indexOf(expr.toLowerCase())>=0;
              }
              document.querySelectorAll('table.data').forEach(function(table){
                var wrap=table.closest('.tbl'),tbody=table.tBodies[0];
                var rows=Array.prototype.slice.call(tbody.rows);
                rows.forEach(function(tr,i){tr._i=i;});
                var heads=Array.prototype.slice.call(table.querySelectorAll('thead tr.names th'));
                var inputs=Array.prototype.slice.call(table.querySelectorAll('thead tr.filters input'));
                var search=wrap.querySelector('input.search'),count=wrap.querySelector('.count');
                function apply(){
                  var q=search.value.trim().toLowerCase(),shown=0;
                  rows.forEach(function(tr){
                    var ok=!q||tr.textContent.toLowerCase().indexOf(q)>=0;
                    for(var i=0;ok&&i<inputs.length;i++)ok=match(inputs[i].value,tr.cells[i],heads[i].getAttribute('data-type')==='num');
                    tr.hidden=!ok;if(ok)shown++;
                  });
                  count.textContent=shown===rows.length?rows.length+(rows.length===1?' row':' rows'):shown+' of '+rows.length+' rows';
                }
                function sortBy(i){
                  var th=heads[i],dir=th.getAttribute('aria-sort')==='ascending'?'descending':'ascending';
                  heads.forEach(function(h){h.removeAttribute('aria-sort');});th.setAttribute('aria-sort',dir);
                  var numeric=th.getAttribute('data-type')==='num',sign=dir==='ascending'?1:-1;
                  rows.sort(function(a,b){
                    var c=0;
                    if(numeric){
                      var x=num(a.cells[i]),y=num(b.cells[i]);
                      if(x===null||y===null)c=x===null?(y===null?0:1):-1;
                      else c=sign*(x-y);
                    }else{
                      c=sign*a.cells[i].textContent.trim().localeCompare(b.cells[i].textContent.trim(),undefined,{numeric:true,sensitivity:'base'});
                    }
                    return c||a._i-b._i;
                  });
                  rows.forEach(function(tr){tbody.appendChild(tr);});
                }
                heads.forEach(function(th,i){
                  th.addEventListener('click',function(e){if(!e.target.closest('a'))sortBy(i);});
                  th.addEventListener('keydown',function(e){if(e.key==='Enter'||e.key===' '){e.preventDefault();sortBy(i);}});
                });
                search.addEventListener('input',apply);
                inputs.forEach(function(inp){inp.addEventListener('input',apply);});
                apply();
              });
              var hf=document.querySelector('input.hist-filter');
              if(hf){
                var hs=Array.prototype.slice.call(document.querySelectorAll('details.hist')),hc=document.querySelector('.hist-count');
                function happly(){
                  var q=hf.value.trim().toLowerCase(),shown=0;
                  hs.forEach(function(d){var ok=!q||d.getAttribute('data-name').indexOf(q)>=0;d.hidden=!ok;if(ok)shown++;});
                  hc.textContent=shown===hs.length?hs.length+' matchups':shown+' of '+hs.length+' matchups';
                }
                hf.addEventListener('input',happly);
                document.querySelector('.hist-open').addEventListener('click',function(){hs.forEach(function(d){if(!d.hidden)d.open=true;});});
                document.querySelector('.hist-close').addEventListener('click',function(){hs.forEach(function(d){d.open=false;});});
                happly();
              }
            })();
            """;
}
