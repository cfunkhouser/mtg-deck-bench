# mtg-deck-bench

Benchmark a Magic: The Gathering deck by having [Forge](https://github.com/Card-Forge/forge)'s rules
engine and AI play it against a set of opponent decks, many times, with play/draw balanced exactly.

Design: [docs/DESIGN.md](docs/DESIGN.md). Phase 0 findings about embedding Forge:
[docs/phase0-findings.md](docs/phase0-findings.md).

## Quick start

Tools are pinned with [mise](https://mise.en.dev/) in `mise.toml`: Temurin 17, Maven and actionlint, with exact
versions and checksums in `mise.lock`. Install mise, then from the repo root:

```bash
mise trust                 # once per checkout: allow this repo's mise.toml
mise run setup             # install the pinned tools, then patch and install Forge (a few minutes, once)
mise run validate          # check the example decks
mise run mtgbench -- run -T examples/decks/mono-red-burn.txt -O examples/decks/mono-green-stompy.txt -n 100
```

`mise run mtgbench -- ARGS` runs the CLI with the pinned JDK, building it first when the sources changed.
Everything after `--` goes to mtgbench. mise runs tasks from the repo root, so relative paths start there.
`mise run mtgbench -- run --help` lists every option.

Development tasks (`mise tasks` lists them all):

```bash
mise run test              # unit and Forge-backed tests (about 2 minutes)
mise run lint              # lint the GitHub Actions workflows
mise run ci                # everything the CI test job runs
mise run smoke             # build the container image and smoke-test it
```

`--mode pod` puts the target and all opponents at one free-for-all table instead (at least two
opponents; `-n` is then the total number of games). The target sits in every seat equally often, and
the report shows the win share against the fair share, mean placement and win rate by seat.

Commander works the same way with `-f commander`:

```bash
mise run mtgbench -- run -f commander -T examples/decks/commander/krenko-goblins.txt \
  -O examples/decks/commander/ezuri-elves.txt -n 40
```

Commander lists name the commander under a `Commander` header (as in Arena exports), with a `*CMDR*`
marker, with an Archidekt-style `[Commander]` tag, or in the `[Commander]` section of a `.dck` file.
Legality covers 100 cards, singleton, colour identity and the banned list. Commander games take
seconds each, so plan for longer runs than with 60-card decks.

Decks can be plain text lists (`4 Lightning Bolt`, Arena and MTGO exports) or Forge `.dck` files.
To get a deck from [Archidekt](https://archidekt.com/), give `fetch` its URL and a file to write:

```bash
mise run mtgbench -- fetch https://archidekt.com/decks/123456/my-deck examples/decks/my-deck.txt
```

`fetch` writes the commander, main deck and sideboard as a text list, then checks it like `validate` does.
Cards in Archidekt categories not counted in the deck, such as Maybeboard, go in the sideboard, except in
Commander decks, where they are left out: Commander legality allows at most 10 sideboard cards and counts
them for singleton. `--maybeboard` and `--no-maybeboard` choose either way. The deck must be public.

`fetch` also takes decks Wizards of the Coast sells, from [MTGJSON](https://mtgjson.com/):
`mise run mtgbench -- fetch mtgjson:ForcesOfTheImperium_40K out.txt`, with a `fileName` from
[DeckList.json](https://mtgjson.com/api/v5/DeckList.json).

Every Commander precon, from the 2011 Commander decks onward, is checked in under
[`precons/commander/`](precons/commander/INDEX.md), one text list per deck, with an index of commanders,
sets and validation results. To benchmark against one:

```bash
mise run mtgbench -- run -f commander -T examples/decks/commander/krenko-goblins.txt \
  -O precons/commander/40k-forces-of-the-imperium.txt -n 40
```

To play every precon against one of them, including its mirror match:

```bash
mise run mtgbench -- run -f commander --no-legality-check -T precons/commander/cmm-planeswalker-party.txt \
  $(printf -- '-O %s ' precons/commander/*.txt) --target-ci 0.1
```

When the target is also listed as an opponent, that matchup is reported as `NAME (mirror)`.
`--no-legality-check` is there because three precons fail today's legality rules (see the index).

`mise run precons` regenerates the directory from MTGJSON (a few minutes), for example after new precons
come out. Collector's Editions and reprints with exactly the same cards are listed once.

Every card is checked against Forge's card database, and decks are checked for format legality
(`--no-legality-check` skips that). Options can also come from a YAML file (`--config`, see DESIGN.md §3.2).

Results go to `results/<runId>/`: `summary.md`, `summary.html` (the same report with sortable,
filterable tables, deck links and a glossary), `summary.json`, one JSON line per game in
`games.jsonl`, and the resolved config with deck hashes.

The summaries end with a **Cards** table for the target deck: for each card, how often it was in hand (opening hand
or drawn), the win rate with and without it in hand and the difference (the in-hand effect, with a 95% CI), the win
rate with it in the opening hand, and how often the AI played it when it had it. A card the AI rarely plays, or one
with a clearly negative effect, is a candidate to swap out and re-test. These numbers are correlations, not proof:
long games draw more cards.

To find out whether a change to a deck helps, play both versions against the same opponents with `compare`:

```bash
mise run mtgbench -- compare -T examples/decks/mono-red-burn.txt -B my-burn-variant.txt \
  -O examples/decks/mono-green-stompy.txt -O examples/decks/mono-white-humans.txt -n 100
```

Both decks play with the same seed, so their games pair up and much of the luck cancels out of the difference.
The report (`compare.md`) gives the deck changes, the objective for A and B, and B − A with a 95% CI, then says
whether B is better, worse or not clearly different. It also gives each matchup's win rates. `--objective` picks what to
compare, higher is better: `score` (the default), `winrate`, `worst`, `mean`, `onplay`, `ondraw`, `rounds`, `winround`,
`mulligans`, `timeouts`, `placement` (pod), `firstcast` (Commander), or a combination such as `'score - 2*rounds'`.
`compare RUN_A RUN_B` compares two finished runs instead.

To let mtgbench search for a better list, give it the cards it may add (a deck list; its order is your
preference) and let `optimize` swap them in:

```bash
mise run mtgbench -- optimize -T examples/decks/mono-red-burn.txt --pool my-pool.txt \
  -O examples/decks/mono-green-stompy.txt -O examples/decks/mono-white-humans.txt -n 200
```

Each iteration plays the best deck so far on a fresh seed, then races a few swaps against it on the same seed. The
card statistics pick which cards to try taking out (`--copies` at a time: 2 in constructed, 1 in Commander). A swap is
kept only when its interval shows it is better, corrected for the number of swaps raced. If anything was kept, a
final confirmation plays the result against the starting deck on another fresh seed. `optimize.md` tells the whole
story, and `best.txt` is the final deck. `--lock CARD` keeps a card in, `--objective` works as in `compare`, and
`--resume results/optimize-<id>` continues an interrupted search. Small swaps change win rates by a few points, so
use at least `-n 200`. The search finds the list Forge's AI plays best, which may not be the best list for you.

Working with runs:

```bash
mise run mtgbench -- resume results/<runId>            # finish an interrupted run
mise run mtgbench -- report results/<runId>            # rebuild summary.md / .html / .json
mise run mtgbench -- report results/*                  # the same for every run, older ones included
mise run mtgbench -- replay results/<runId> --game 17  # replay one game and print Forge's game log
```

To watch a long run, open another terminal and run `mise run mtgbench -- top` (or
`mise run mtgbench -- top results/<runId>`). Like `top`, it shows progress, the rate, an ETA and the overall
win rate, then one row per matchup with games, W-L-D, win rate and 95% CI, timeouts and average rounds,
updated every 2 seconds. Sort with `g` (games), `w` (win rate) or `r` (average rounds), plus `n` (name)
and `o` (run order); press the key again to reverse. Scroll with `j`/`k`, the arrow keys or PgUp/PgDn, and
quit with `q`. Without a terminal, or with `-b`, it prints plain-text snapshots instead.

To spread a run over several machines, give each the same command plus `--shard i/k`, then combine:

```bash
mise run mtgbench -- merge results/<shard run 1> results/<shard run 2> ... --out results/merged
```

Not sure how many games you need? `--target-ci 0.05` keeps adding games until every matchup's 95% CI is
within ±5 percentage points. `-n` is then the first batch, and `--max-games` caps each matchup. Lopsided matchups
stop early, and close ones keep going. The summary says which matchups, if any, hit the cap first.

Add `--deterministic` (one game at a time) when you need every game to be reproducible, for example
for `replay`. Without it, runs use all CPUs: the totals are valid, but single games can't be replayed
exactly.

**Caveat:** both sides are played by Forge's AI. The numbers show how well Forge's AI pilots each deck,
which can differ a lot from human play.

## Container

The image needs no network access when it runs. Build it with `mise run image:build` (tag `mtgbench`). The
build uses Docker when its daemon is reachable and podman otherwise; set `CONTAINER_ENGINE=docker` or
`CONTAINER_ENGINE=podman` to choose. `mise run smoke` builds the image and checks it in about a minute with
`scripts/smoke-test.sh`, the same script CI runs with Docker.

With Docker:

```bash
docker run --rm -v "$PWD/examples/decks:/decks:ro" -v "$PWD/results:/data/results" mtgbench \
  run -T /decks/mono-red-burn.txt -O /decks/mono-green-stompy.txt -O /decks/mono-white-humans.txt -n 100
```

With rootless podman, which needs no daemon and no `docker` group, add `--userns=keep-id:uid=10001,gid=10001`.
That maps the image's user to you, so it can write to `results/` and the files it writes are owned by you:

```bash
mkdir -p results
podman run --rm --userns=keep-id:uid=10001,gid=10001 \
  -v "$PWD/examples/decks:/decks:ro" -v "$PWD/results:/data/results" mtgbench \
  run -T /decks/mono-red-burn.txt -O /decks/mono-green-stompy.txt -O /decks/mono-white-humans.txt -n 100
```

## Without mise

The mise tasks wrap the scripts in `scripts/`, which also work on their own. They need JDK 17+, Maven 3.8.1+
and git on the PATH:

```bash
scripts/build-forge.sh                  # same as mise run forge:build
scripts/mtgbench validate examples/decks/*.txt
scripts/mtgbench run -T examples/decks/mono-red-burn.txt -O examples/decks/mono-green-stompy.txt -n 100
```

## License

mtg-deck-bench is free software, licensed under the GNU General Public License, version 3 only
(`GPL-3.0-only`); see [LICENSE](LICENSE). It links [Forge](https://github.com/Card-Forge/forge), which is
also GPL-3.0. Anyone who distributes mtg-deck-bench, including as a container image, must do so under the
same terms, which means offering the corresponding source of both mtg-deck-bench and the patched Forge it
includes.
