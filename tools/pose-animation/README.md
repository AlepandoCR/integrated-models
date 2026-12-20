# Pose-animation visualiser

A tool, not product code. It reads a pose-animation YAML from `animations/`, refuses it or reports
what is wrong with it, writes an SVG of every channel against time, and prints the resolved pose at a
handful of sampled instants.

It exists because **the format cannot be reviewed without it.** An animation authored from a terse
description is a few dozen numbers, and until a client renders them the only honest way to know what
they mean is to plot them and read the pose out. The alternative — write the engine, deploy, look at
a boss on a live server — makes every authoring mistake cost a round trip through a server restart.

Zero dependencies. Node only: `python3` does not exist on the machine this was written on.

## Running it

```bash
node tools/pose-animation/visualise.js animations/krampus_slam.yml
node tools/pose-animation/visualise.js animations/krampus_ear_twitch.yml --samples 7
```

Writes `tools/pose-animation/out/<name>.svg` and prints the report. Exit code is `1` when the file
has an error, `0` otherwise, so it works as a check in a loop.

| Option | Does |
| --- | --- |
| `--rig <path>` | the rig to check against. Defaults to `rigs/<the file's rig key>.yml` |
| `--out <dir>` | where the SVG goes. Default `tools/pose-animation/out` |
| `--samples <n>` | rows in the pose table. Default 9 |
| `--emission-hz <n>` | the rate the client line and the cadence checks are computed at. Default 10, which is `render.yml`'s shipped `emissionHz` |
| `--stop-at <ticks>` | render a stop at this tick, so the blend-out is visible |
| `--ownership <name>` | the animation-ownership policy in force: `renderer`, `compose`, `override` |
| `--check` | diagnostics only — no SVG, no table |
| `--no-svg` | diagnostics and the table, no SVG |
| `--dump` | the canonical keyframe dump on stdout and nothing else — see "The agreement" below |

## The agreement with the Java loader

`docs/pose-animations.md` § 12 makes it the exit criterion of the loader's phase that **it and this tool
agree, keyframe for keyframe, on both example files**. An agreement nobody can run is a claim, so
`--dump` prints a canonical, line-oriented rendering of what was read — identity, playback, every track,
every channel in canonical order, every keyframe to six decimals — and the committed output of that is
the fixture `PoseAnimationToolAgreementTest` asserts the Java loader against. Regenerate it, from the
repository root, when and only when the format changes:

```bash
node tools/pose-animation/visualise.js animations/krampus_ear_twitch.yml --dump \
  > integrated-models-internal/src/test/resources/animation-agreement/krampus_ear_twitch.dump
node tools/pose-animation/visualise.js animations/krampus_slam.yml --dump \
  > integrated-models-internal/src/test/resources/animation-agreement/krampus_slam.dump
```

The dump deliberately carries no evaluated sample, no blend weight and no diagnostic prose: those are
where two implementations may differ in wording, and a sample would have to survive two arithmetics to
compare equal. The diagnostics are checked too, by severity and locus rather than by text.

**Writing the loader found three disagreements, and in all three this tool was the half that was wrong.**
They are recorded in place, each where it was fixed:

- `blendOutTicks` fell back to **3** where § 8 declares **4** — the ramp down is one tick longer than the
  ramp up on purpose, because the hand-off is the visible half (`lib/animation.js`).
- the scalar reader took only `true`/`false` as booleans, but the server's parser is SnakeYAML through
  Bukkit, which resolves YAML 1.1's `yes`/`no`/`on`/`off` as well — so `glow: yes` **is** true in the file
  an operator deploys, and refusing it would have sent an author to fix something that works
  (`lib/yaml.js`).
- bone names were keyed with `canonical`, which strips `_`, where the engine's `Rig.normalise` keeps
  separators and strips renderer **tag prefixes** instead. Latent today — no shipped rig carries a tag —
  and it would have made this tool resolve `cloth_left` against a rig bone called `clothleft` and report a
  match the engine would not make (`lib/animation.js`, `lib/rig.js`).

## Reading the sheet

One panel per (bone, channel), all against the same tick axis at the bottom.

- **The solid line is what the file says** — the curve the simulation computes, sampled far finer
  than it is ever sent.
- **The dashed line is what the client draws** — the emission samples joined by straight segments,
  because a display entity consumes its pending-update flags once per client tick and interpolates
  linearly between two of them. The vertical hairlines are the emission instants, so a dashed segment
  is literally one packet.
- Each panel's caption says the **worst gap between the two** in the channel's own unit. That figure
  is what the emission rate buys and costs, and it is the thing nobody can see on a server.
- Blue is X (pitch), orange is Y (yaw), aqua is Z (roll), **in every panel on the sheet**. An axis
  that does not move is drawn as a muted dotted rule with its constant value labelled, rather than as
  a third flat line on top of two others.
- A boolean channel (`glow`, `visible`) is a **state**, not an identity, so it carries no hue: it is
  a step line in ink over a band. A `tint` channel is painted in the colour it is carrying, with the
  hex beside it, because there the colour is the datum.
- Keyframe markers carry a `<title>`, so hovering one in a browser gives the tick, the value and the
  easing.

A looping animation is drawn over **two cycles**, because the only way to see that a loop joins up is
to see the join.

## Layout

| File | Role |
| --- | --- |
| `lib/yaml.js` | a closed YAML subset — block maps, block sequences, flow maps, flow sequences, comments. Not a general parser and must not become one: the grammar is ours, and a closed grammar is what lets it refuse anything outside it by name |
| `lib/animation.js` | the format: reading it, the diagnostics, and the evaluation. This is the executable half of `docs/pose-animations.md` — where the two disagree, one is a defect |
| `lib/rig.js` | just enough of `rigs/*.yml` to answer "does this bone exist", "is it animation-owned", "does the gait drive it", and "how many bones does moving it dirty" |
| `lib/dump.js` | the canonical keyframe dump `--dump` prints, which is the half of this tool the Java loader is tested against |
| `lib/svg.js` | the sheet |
| `visualise.js` | the CLI |
| `out/` | generated; safe to delete |

`lib/rig.js` is deliberately **not** a validator for rig files. `RigLoader` is, and it says far more.

## What it checks

Errors (the file means nothing until they are fixed):

- no `rig`, no `tracks`, a track with no channel, a channel with no keyframes
- a keyframe with no `t`, a fractional or negative `t`, two keyframes at one `t`, keyframes out of
  ascending order
- an unknown easing name — an error rather than a fallback, because an easing changes what the file
  *means* and substituting linear would leave the author believing a curve is in force that is not
- a `duration` below the last keyframe — motion that can never play
- a scale component at or below zero
- a `tint` that is neither `none` nor `#rrggbb`; a `glow`/`visible` that is not a boolean

Warnings (the file loads; something in it will surprise you):

- a segment shorter than the emission interval, which reaches the client as a snap whatever its
  easing says
- a rotation of 180° or more per emission, which interpolates the other way round the quaternion
- a one-shot with no blend-out whose tail is not the channel's neutral value, or any of whose tracks
  is `blend: replace` — both snap on retirement
- blend-in plus blend-out longer than the duration, so the animation never reaches full weight
- a track naming a bone the rig does not declare — the track is dropped
- a track on an `animation-owned` bone while the policy in force is `renderer` — everything the track
  computes is discarded
- a rotation on a bone the gait drives, naming which mode is right for which intent
