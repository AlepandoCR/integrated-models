# Pose animations — animating a rig from YAML

**Status: a specification. No production Java has been written.** What exists is this document, the
format, two example animations in `animations/`, and the visualiser in `tools/pose-animation/` that
reads them. Everything below that claims something about the engine was checked against the engine and
says where; everything that is a decision says what it was decided against.

> *"necesitamos un framework que permita animar el modelo mediante ymls, que tu puedas hacer y
> visualizar matemáticamente con algún programa sencillo… la diferencia de animar acá y animar en bb,
> sería que estas animaciones mantendrían la reacción física del rig al ambiente, y además pues que
> las puedes hacer tú con más facilidad, en estas animaciones permite por hueso, mover, rotar,
> escalar, tintar, poner y quitar glow, etc…"*
>
> *"las animaciones deben respetar su pivote."*

Those two sentences are the whole brief and they are in tension with each other in exactly one place,
which the second one settles: **there is no translation channel.** A pose in this engine is
rotation-only by a hard invariant whose entire reason is that a bone which leaves its pivot detaches
from its parent in the renderer and reads as a broken model. `mover` is therefore refused, by name,
and §4.2 says what replaces it.

---

## 1. Where the layer sits in the step

### 1.1 The order

`ModelSimulation.step(long)` is, today:

```
1. read ONE settings snapshot; rebuild if the solver's identity changed
2. measure elapsed ns → seconds
3. read ONE driver sample
4. read ONE BoneHolds; seed any release from the value being replaced
5. pose.reset()
6. LocomotionStage.advance    — writes ABSOLUTE
7. the sampled head view      — ADDS
8. BoneHolds.applyTo          — ADDS, and SUSPENDS that bone's physics
9. PhysicsSolver.solve        — ADDS
10. emit, if a cadence step and anything is owed
```

The animation stage goes in at **8, pushing the holds and the solver down one**:

```
   …
 7. the sampled head view      — ADDS
 8. AnimationStage.advance     — ADDS, or REPLACES, per track      ← new
 9. BoneHolds.applyTo          — ADDS, and SUSPENDS that bone's physics
10. PhysicsSolver.solve        — ADDS
   …
```

and one new read at the top, beside the driver sample and the holds:

```
 3b. drain the animation requests, ONCE                             ← new
```

### 1.2 Why there, defended against each of the four documented orderings

**(1) `pose.reset()` before anything.** Unchanged, and the animation stage needs it for the same
reason the physics does: an `add` track adds, so a pose fed back uncleared compounds. The stage is
below the reset and above everything that reads the finished pose, which is the whole of its
requirement in this respect. Nothing new.

**(2) Locomotion before physics.** This is the one the position is chosen by, and it is chosen twice
over.

*It must be after locomotion*, because locomotion writes **absolute** values. Put the animation
before it and every bone the gait drives has its authored angle erased, silently, and the only
symptom is "the attack does nothing on the limbs that matter". Being after locomotion is also what
makes `blend: replace` expressible at all: a `replace` track writes `pose.set(...)` and therefore
erases *the gait's write for that bone only*, which is precisely the instruction a boss attack needs
and which is unrepresentable from anywhere else in the step.

*It must be before physics*, because that is the feature's stated reason for existing. The solver
reads a bone's **ancestors' pose rotations** to decide how far that bone was carried — the driver term
accumulates them — so an animated shoulder swings the cloth hanging off it only if the shoulder's
angle is in the pose when `solve` runs. Put the animation after the solver and
*"mantendrían la reacción física del rig al ambiente"* is deleted: the authored motion would be a
layer the physics never sees, and a boss could swing its arm without its sleeve moving.

So the animation sits strictly inside the span that invariant describes, and the invariant itself is
untouched: locomotion still writes absolute and physics still adds. What changed is that there are now
**two** additive layers between them rather than one.

**(3) One driver sample per step, read once.** The animation stage reads **no driver sample at all**
— it is a function of the clock and of what a consumer asked for, and nothing else. That is a
strengthening of the invariant rather than a risk to it: an authored animation that consulted the
owner's speed would be a gait, and there is already a gait.

What it *does* need is the same discipline one level across: the requests a consumer has made are
drained **once** per step, by identity, for the reason the holds are. A set read twice could start an
animation after the pose was written and before the physics was suspended, so the pose and the
suspension would disagree about the same bone inside one step.

**(4) At rest means *both* layers settled.** It now means **three**. `ModelSimulation`'s conjunction
grows one term:

```java
final boolean atRest = this.state.isAtRest()
        && (this.locomotion == null || this.locomotion.isSettled())
        && (this.animation == null || this.animation.isSettled());
```

and `AnimationStage.isSettled()` is `false` for every step on which any animation is live. Get this
wrong in the obvious direction — leave the term out — and a playing animation is computed every step
and emitted on none of them, because a resting model returns from `step` before the sink is ever
called. That is the `holdsDirty` defect's exact shape, one layer over.

### 1.3 And the fifth thing, which is that this layer needs *no* pending-emission term

A changed bone hold, a whole-model roll and a newly-created per-viewer stage are each a pending
**packet** without motion, and each cost the engine a term on the rest gate. An animation costs none,
and the reason is worth stating because it looks like an omission:

**An animation's end is a pose change.** On the step the last track is retired, the stage writes
nothing where it was writing an angle, so the pose itself moves and the dirty tracker sees it. And the
emission is guaranteed by machinery that is already there: the animation made `atRest` false while it
played, which cleared `restEmitted`, so the step that discovers rest **is** the step that emits — the
existing "the first resting step still has to go out" rule, doing exactly the job it was written for.

A hold is different because a held bone is an angle *standing still*: nothing in the pose changes when
a controller pushes the same angle again, so without `holdsDirty` nothing would ever be sent. An
animation is motion by definition. The two are not the same shape and must not be given the same
mechanism.

One case needs checking and is fine: an animation whose keyframes are **flat** for a stretch. It is
live, so `isSettled()` is false, so `restEmitted` stays false and every emission step calls `accept` —
which walks the rig, finds nothing above the dirty epsilon, and stages nothing. The cost is one float
comparison per bone per emission, which is the cost a moving model already pays, and the alternative
(gating on whether the *animation* moved) would need a fourth epsilon in a fourth unit.

---

## 2. What an animated bone does to physics

**Physics stays live. An animation does not suspend it.** That is the answer the brief requires and it
is the opposite of what a bone hold does, so the difference has to be a stated rule rather than a
consequence of which file somebody edited.

### 2.1 The contrast, in the owner's own terms

A **hold** is a hand gripping a control, and the ruling on it was explicit:

> *"el yoke al ser usado, deja de tomar en cuenta la física independiente ya que algo la está
> agarrando."*

A gripped bone has no independent motion because something external is overpowering it. The engine
implements that literally: `BoneHolds.applyTo(Pose, PhysicsState)` calls `state.suspend(bone)`, whose
contract zeroes the bone's angular offset and velocity while keeping its inherited-rotation baseline
current, and `resumeReleased` seeds the spring from the angle the hand let go at.

An **animation** is the model moving *itself*. A creature swinging its arm has not stopped being a
physical object — the swing is exactly the thing the sleeve, the beard, the ears and the skirts should
react to. Suspending physics there does not merely reduce the feature; it deletes it, because
*"mantendrían la reacción física del rig al ambiente"* is the sentence the whole format exists to
satisfy.

### 2.2 Enforced by where the value is read

Not by a flag. `BoneHolds` already carries two apply methods for precisely this distinction, and the
argument is written on the second one:

- `applyTo(Pose, PhysicsState)` — the per-model hold. Suspends.
- `addTo(Pose)` — the per-viewer hold. Takes **no state**, *"so no per-viewer code path can reach
  `suspend` even by accident"*.

`AnimationStage` writes the pose through the second shape: its apply method takes a `Pose` and no
`PhysicsState`. A future contributor who decides an animated bone ought to stop wobbling cannot
express it without changing a signature, which is the same defence a drift costing no speed has.

### 2.3 Three consequences, each of which is a real case

**A bone that is both animated and held is suspended, and that is correct.** The hand is still on it.
The visible angle is `locomotion + animation + hold`, with no spring; on release the spring is seeded
from the *hold's* angle alone (`resumeReleased` reads the hold it is replacing), so the bone stays at
`animation + hold` and eases to `animation + 0` while the animation carries on. Continuous at the
instant of release, which is the one instant it is being watched.

**A `replace` track changes what its descendants' physics sees, and that is also correct.** The solver
accumulates ancestors' pose rotations, so a `replace` that erases a gait angle on an ancestor erases
it from the driver term of everything below as well. A boss whose arm stops walking has a sleeve that
stops swinging *with the walk* and starts swinging with the attack.

**A bone with physics and an `add` track gets both, and the amplitudes add.** There is deliberately no
arbitration: the rig's `AxisLimits` already bound the physics' own contribution, and the animation's
contribution is the author's. A rig whose limits are tight and whose animation is large reads as an
animation with a little wobble on it, which is what it is.

---

## 3. What was proved against the existing code

Everything in this section was read, not assumed. File paths are where the evidence is.

| Claim | Evidence |
| --- | --- |
| A pose carries no position and the type refuses to grow one | `api/pose/Pose.java` — `set`/`add`/`get` are rotation-only and the class note says *"There is deliberately no positional accessor on this type; adding one would silently make the invariant unenforceable."* |
| Physics reads ancestors' pose rotations, so animation-before-physics is what produces secondary motion | `internal/sim/BoneHolds.java` — *"the solver reads a bone's **ancestors'** pose rotations to decide how far that bone was carried"* |
| Suspension is opt-in per call site, so an animation can decline it without a flag | `api/physics/PhysicsState.java` `suspend`/`resumeFrom`/`isSuspended`, all `default`; `BoneHolds.addTo(Pose)` takes no state |
| A per-bone **scale** is already on the wire, per bone, absolutely, on every emission | `bettermodel/render/TrackerPoseSink.java` drain — `this.scaleOut.set(this.scales[v] * scale, …)` then `transformers[bone].transform(duration, positionOut, scaleOut, rotationOut, bundler)` |
| A scale is about the bone's own pivot and does **not** move its children | `internal/render/RigBindPose.java` — `position[i] = position[parent] + D[parent] ⊗ (restPosition[i] − restPosition[parent])`, where the segment is rest-derived and the scale is `restScale[i]`, read once at bind |
| `AnimationOwnership` already arbitrates "our pose writer" against "the renderer's clip", so a YAML animation needs no fourth policy | `api/rig/AnimationOwnership.java`; `TrackerPoseSink.accept` resolves `rig.animationOwnershipOr(settings.animationOwnership())` per pass |
| Glow-off reaches the wire on the rigged/vehicle path | §6 |
| A clear-tint is an **undo**, not a reset | `bettermodel/tracker/TrackerRenderBinding.java:245-270` — `clearBoneTint` is `TrackerUpdateAction.previousTint()`, documented there as *"an **undo** rather than a clear … two clears for one tint put the original colour back"* |
| Per-bone state calls already hop to the owner's thread by themselves | `internal/binding/RiggedModelImpl.java:453` — `control(Runnable)` is `anchor.isOwnedByCurrentThread() ? work.run() : anchor.submit(work)` |
| Six of the twelve shipped rigs would be **inert** under the default ownership policy | measured — see §5.3 |

The two `python3`-free tool facts: Node is `v22.16.0` on this machine; `python3` is absent.

---

## 4. The format

### 4.1 Where the files live

A new top-level directory, **`animations/`**, one file per animation, each naming the rig it is
written against. Not a section inside the rig file, for three reasons:

1. `rigs/avion.yml` is already 237 lines for an eleven-bone aeroplane. A boss with eight attacks would
   quadruple the one file that has to be read to understand a model.
2. An agent authoring an animation edits a file that cannot break the rig. The rig is the thing whose
   breakage costs the seats, the physics and the gait.
3. **An animation that fails to load is absent; the rig still binds.** That is only possible if they
   are separate documents, and it is the behaviour `RigLoadResult` already has for a rig among rigs.

The directory is called `animations/` and not `poses/` or `anim/` because that is where an operator
will look. The collision with "the renderer's own animations" (the `.bbmodel` clips) is real and is
resolved on the api surface instead — see §4.7 — because those clips are never files an operator
places.

### 4.2 Channels

| Channel | Value | Sampling | Reaches the client as |
| --- | --- | --- | --- |
| `rotate` | 3 floats, **degrees** | continuous | part of the bone's display transform |
| `scale` | 1 or 3 floats, a **multiplier** | continuous | part of the bone's display transform |
| `glow` | boolean | **stepped** | one renderer update per transition |
| `visible` | boolean | **stepped** | one renderer update per transition |
| `tint` | `#rrggbb` or `none` | **stepped** | one renderer update per transition |

**There is no `move`.** It is refused rather than approximated: a pose is rotation-only, and the
reason is not thrift. `RigBindPose` composes a bone's absolute position from the *rest* skeleton
(`position[i] = position[parent] + D[parent] ⊗ segment[i]`, with `segment` frozen at bind), so a
translation channel would have to either write the position directly — detaching the bone from its
parent, which reads as a broken model — or move the parent, which moves everything. What replaces it:
rotate the parent (a bone swings on its arm, which is what a hinge does), or re-pivot the bone in
Blockbench so the rotation produces the motion you wanted. `rigs/avion.yml` already carries that note
for its landing gear, in the rigger's own words.

**Scale is admissible and here is the evidence.** The drain already writes an absolute three-vector
per bone into `DisplayTransformer.transform(...)` on every emission, built from `scales[bone]` (the
bone's authored scale, frozen at bind) times a uniform multiplier. A per-bone animated multiplier is
one more factor on that line and no new renderer capability at all. It respects the pivot by
construction, because a display's scale is applied about the display's own origin and the geometry is
authored with the pivot *at* that origin — which is the same fact that makes `uniformScale` work.

Two honest limitations, both stated on the channel and both demonstrated in the boss example:

- **A bone's scale does not move its children.** `segment[i]` is rest-derived, so scaling a forearm
  grows the forearm's cubes and leaves the hand where it was. It is a punch, not a limb that
  lengthens.
- **It does not travel in the `Pose`.** The pose stays rotation-only, as a statement and not merely as
  a fact; the scale is published beside it. See §4.6.

### 4.3 Time

**Ticks, as integers.** Not seconds and not frames. Every duration in this project is already in
ticks — the interpolation window, the blend times, `boostDurationTicks`, `driftFlipTicks`,
`stepDurationTicks` — and the client's own quantum is a tick. Seconds would have an author write
`0.35` and get seven.

The keyframe *grid* is in whole ticks; the *evaluation* is continuous, because the stage runs at the
60 Hz simulation rate and therefore samples each segment at fractional tick positions. A keyframe at
`t: 10` is a point the curve passes through, not a frame that is displayed.

**`duration` is derived unless declared, and declaring it may only extend.** Absent, it is the largest
`t` across every channel of every track. Present, it must be **at or above** that, and the span past
the last keyframe **holds** the last value — which is the only reason to declare it, and a good one: a
90-tick idle whose motion ends at tick 26 stands still for the other 64 without a redundant keyframe
saying so. `krampus_ear_twitch.yml` is exactly that. A `duration` *below* the last keyframe is an
error naming both numbers, because the file then contains motion that can never play and clamping it
would make the author's own last pose unreachable with nothing to point at.

### 4.4 Interpolation

Five easings, read off the keyframe a segment **ends** at:

| Name | `u ↦` | For |
| --- | --- | --- |
| `linear` | `u` | the default |
| `step` | `0` | hold the start value for the whole segment; a deliberate snap |
| `ease-in` | `u²` | leaving a pose |
| `ease-out` | `1 − (1−u)²` | arriving at a pose |
| `ease-in-out` | `u²(3 − 2u)` | both |

The easing is on the *ending* keyframe because that is how an animator says "ease **into** this pose",
and because it makes the first keyframe's easing meaningless rather than ambiguous.

**An unknown easing is an error, not a fallback.** The `kind:` rule from `RigFileReader`: an easing
changes what the file means, so quietly substituting `linear` would leave the author believing a curve
is in force that is not.

**There is no spline, and that is a decision.** A Catmull-Rom segment overshoots, and an overshoot on
a bone angle can leave the per-axis `AxisLimits` the rig declared — which the solver then clamps,
producing a visible hitch the file does not describe. An author who wants overshoot writes the
overshoot as a keyframe, which is explicit and bounded. This is the same argument
`driftEntryOvershoot` is a key rather than a curve shape for: *"`blendToward` is first-order and
physically cannot overshoot — without an explicit transient an entry reads as 'the lean got bigger'
rather than as an event."*

Stepped channels ignore easing entirely and the loader warns if one is declared on them. A glow cannot
be 30% on.

### 4.5 Blend modes, and the one decision to get right

`blend` is declared **per track** and governs the `rotate` channel only.

| Mode | Does | Right for |
| --- | --- | --- |
| `add` *(default)* | `pose[bone] += w · value` | an overlay — a breath, a lean, a flinch, a twitch. Rides on top of the gait. |
| `replace` | `pose[bone] = lerp(pose[bone], value, w)` | a pose — an attack, a gesture. Takes the bone away from the gait while it plays. |

It does **not** apply to `scale`, which is a multiplier on the bind scale that nothing else writes, so
`add` and `replace` would be the same operation. The loader warns if `replace` is declared on a track
with no rotate channel, because it then reaches nothing.

**Why `add` is the default.** The failure of a wrong `add` is "the motion is offset from where I drew
it", which is visible on a model and diagnosable from a plot. The failure of a wrong `replace` is "the
gait silently stopped on this limb", which reads as a bug in the walk cycle rather than in the
animation. Default to the one whose mistake points at itself.

**And because the wrong choice is silent either way, the loader says which bones are at risk.** A rig
with a live gait names the bones the gait drives (`gait.roles` in the rig file), so a rotate track on
one of them gets a diagnostic naming the role and both modes. The tool fires it on the boss example's
`body` and `head` tracks, where `add` is correct and the author has acted on it; it fires in the other
direction, too, for a *looping* `replace` on a gait bone, which stops that limb walking for as long as
it plays.

### 4.6 Blending in and out — and the thing the visualiser falsified

A weight `w ∈ [0, 1]` ramps up over `blend-in-ticks` from the start and down over `blend-out-ticks`
to the instant the animation is retired. `add` scales its contribution by it; `replace` mixes toward
the base pose by it; the stepped channels ignore it, because a boolean has no fade and is therefore in
force for as long as the animation is live.

**The first version of this specification applied the blend-out only to an early stop**, on the
argument that an author's last keyframe *is* the ending and fading over the tail would compress the
motion they drew. The visualiser refused `animations/krampus_slam.yml` on that basis and the refusal
was right:

> a `replace` track writes the bone **absolutely**, so what it hands back to on retirement is the base
> pose — the gait — and the gait is not at zero. A `replace` track ending at exactly zero therefore
> does *not* hand back continuously; it hands back to whatever the stride is doing, in one step.

So the blend-out applies to a one-shot's own tail as well, and it costs an `add` track nothing: fading
a tail that is already at the channel's neutral value leaves it at the neutral value. The example file
carries the corrected value and a comment recording why. This is the single best evidence that the
visualiser earns its place: the claim was wrong, it was wrong in a way only a plot or a client could
show, and it was caught before a line of Java existed.

The loader therefore warns on a one-shot with `blend-out-ticks: 0` that either has a `replace` track
or whose `add` tail is not neutral, and on an animation whose two ramps are longer than its duration
(it never reaches full weight, so nothing in it ever plays at the amplitude it was authored at).

### 4.7 Layering

Several animations may be live on one model at once. The rule, stated rather than left to emerge:

- **Every `add` rotate contribution sums.** Commutative, order-free, no arbitration, so the ordinary
  case needs no priority at all.
- **At most one `replace` wins per bone**, the highest `priority`; a tie goes to the later start,
  which is the newer instruction. An `add` then sums on top of it.
- **Scale multipliers multiply**, for the same reason sums sum.
- **A stepped channel is won outright** by the highest-priority live animation that declares it, and
  that is the only sane rule for a boolean: there is no mix of "glowing" and "not glowing".

`priority` is an integer in the file, default `0`, overridable per play call. It is **not** a
configuration key: it is a consumer's instruction, not an operator's calibration — the bone hold's own
argument, and the grid hold's.

### 4.8 The whole format

```yaml
# ----- identity -------------------------------------------------------------------
name: slam                 # optional; defaults to the file's base name
rig: krampus               # REQUIRED — a bone name means nothing without a skeleton
model: krampus             # optional assertion; an error if it disagrees with the rig's

# ----- playback -------------------------------------------------------------------
duration: 44               # optional; defaults to the largest t, may only extend it
loop: false                # default false
priority: 20               # default 0
blend-in-ticks: 3          # default from animation.yml
blend-out-ticks: 4         # default from animation.yml

# ----- the motion -----------------------------------------------------------------
tracks:
  <boneName>:
    blend: add | replace   # default add; governs the rotate channel only

    rotate:                # degrees; unmentioned axes are ZERO
      - { t: 0,  pitch: 0 }
      - { t: 12, value: [-95, 0, 0], ease: ease-out }

    scale:                 # a multiplier on the bind scale; unmentioned components are ONE
      - { t: 0, value: 1 }
      - { t: 6, x: 1.2, y: 1.2, z: 1.2, ease: ease-out }

    glow:                  # stepped
      - { t: 12, value: true }
      - { t: 28, value: false }

    visible:               # stepped
      - { t: 0, value: false }

    tint:                  # stepped; '#rrggbb' or 'none'
      - { t: 25, value: "#ff5a2b" }
      - { t: 34, value: none }
```

Keys are canonicalised the way `RigFileReader` canonicalises them — lower-cased with `-` and `_`
stripped — so `blend-in-ticks`, `blend_in_ticks` and `blendInTicks` are one key.

**A keyframe is a pose of its channel, not a patch on the previous one.** Every axis a keyframe does
not name takes the channel's neutral value: zero for a rotation, one for a scale. "Hold the previous
value" would make a channel's meaning depend on keyframe order in a way nothing on screen could show,
which is exactly the class of mistake the visualiser exists to make visible. A channel that only ever
moves pitch therefore never mentions yaw or roll, and that is the terse form an agent writes.

### 4.9 The two examples

| File | What it is | Diagnostics |
| --- | --- | --- |
| `animations/krampus_ear_twitch.yml` | the minimum: one bone, one channel, three keyframes, looping, with a 64-tick tail of stillness | none |
| `animations/krampus_slam.yml` | a boss attack: seven tracks, both blend modes, all five channels, 44 ticks | two, both expected and both acted on |

Both are written against `rigs/krampus.yml`, which is the only rig in the repository that is a
sensible target for a hand-authored animation — the model ships **zero clips**, so no bone is
`animation-owned` and nothing competes for any of them. It also has a **live gait with all fourteen
roles declared**, which is what makes the `add`-versus-`replace` decision real rather than theoretical.

Their rendered sheets are `tools/pose-animation/out/krampus_ear_twitch.svg` and
`tools/pose-animation/out/krampus_slam.svg`.

---

## 5. Composition with `AnimationOwnership`

### 5.1 The rule

**A YAML pose animation is a pose writer, not a renderer writer. `AnimationOwnership` therefore
arbitrates it exactly as it already arbitrates the physics — no new policy, no new key, no new
mechanism.**

That is the whole answer and it falls out of where the animation lives. The fence `AnimationOwnership`
polices is between *the renderer's own writer* (`bind ∘ animation`, every renderer frame) and *ours*
(`bind ∘ pose`, every emission step). A YAML animation is in the `Pose`, so it is on our side of the
fence, beside the gait, the holds and the physics. The three existing policies cover it unchanged:

| Policy | A YAML track on an `animation-owned` bone |
| --- | --- |
| `RENDERER` *(default)* | **Computed and discarded.** The bone is admitted to the dirty tracker so its children still resolve, and then not staged. One writer per bone, no race, and the authored clip plays exactly as the rigger made it. |
| `COMPOSE` | `bind ∘ clipRotation ∘ pose`, and the pose now carries the YAML animation as well as the physics. The clip establishes where the bone is; both of our layers add on top. |
| `OVERRIDE` | The two packets race, which is what that policy means. |

### 5.2 What is new is a diagnostic, not a mechanism

`RigBone.animationOwned()`'s javadoc already says combining it with `physics` is *"legal but
suspicious, and a rig **file** that does gets a warning naming the bone"*. A YAML track on such a bone
is the same situation with the same resolution, so the loader warns the same way — naming the bone,
the policy in force, and both escapes (`animation-ownership: compose` in the rig, or clear the flag).

### 5.3 The measurement that makes this the headline rather than a footnote

Every shipped rig, read by `tools/pose-animation/lib/rig.js`:

| rig | bones | `animation-owned` | gait | declares `animation-ownership` |
| --- | ---: | ---: | --- | --- |
| avion | 11 | 0 | off | no |
| babydeer | 12 | **11** | off | no |
| deer | 12 | **11** | off | no |
| femaledeer | 12 | **11** | off | no |
| gift | 4 | 0 | off | no |
| hollandloppet | 6 | **6** | off | no |
| krampus | 31 | 0 | on, 14 roles | no |
| moose | 29 | 0 | on, 14 roles | no |
| penguin | 10 | 0 | on, 6 roles | no |
| sled | 23 | 0 | off | no |
| squirrel | 9 | **8** | off | no |
| whitewolf | 13 | **12** | off | no |

**Six of twelve rigs mark nearly every bone `animation-owned`, and not one rig declares a policy of its
own** — so all twelve follow `render.yml`, whose shipped default is `renderer` and whose value on the
deployed server is the *compiled* default, because that file predates the key (CLAUDE.md records it:
*"found on a real server with `render.yml` missing `animationOwnedBonePolicy`"*).

The consequence, stated plainly: **a pose animation written against the deer, babydeer, femaledeer,
hollandloppet, squirrel or whitewolf is today computed in full and discarded in full.** Not partly —
entirely, on every bone with geometry. That is the one thing a user of this feature will trip over,
and the visualiser says it by name:

```
warning  track 'head'
         names a bone the rig marks 'animation-owned', and the policy in force is 'renderer', so the
         bone is never written by this plugin: everything this track computes is discarded. Set
         'animation-ownership: compose' in the rig, or clear the flag on this bone.
```

and, with `--ownership compose`, says nothing at all.

### 5.4 The fourth writer, which is artistic rather than mechanical

`ClipStage` selects one of the model's own clips from the owner's **speed** (`idle` / `walk` / `run`),
so a deer has a renderer clip playing essentially always. A YAML animation and a speed-selected clip
on one model both want the same bones.

Mechanically they do not conflict — one is the renderer's writer, one is ours, and
`AnimationOwnership` is the fence. Artistically they do, and the resolution is the rig file's
`animation-owned` list, which is a statement about the *asset*. There is no code here and there should
not be: a bone a clip keyframes and an author also wants to animate is a question only the person who
opened the model can answer.

---

## 6. Glow, and the reported defect

> *"actualmente en TODO el framework el glow no se quita una vez se pone, por ejemplo el avión se
> queda en glow aunque ya no esté stalling"*

### 6.1 At the engine level this is none of the three things it could be

Not a latch, not a missing call, and not a value that fails to reach the wire. Every glow site in all
four modules was read — 136 occurrences, api 14, internal 103, bettermodel 19, nms 0 — and **no glow
field exists anywhere in main sources**. Every setter is stateless delegation, and `false` travels
verbatim:

```
Model.setGlow(boolean)                                              api, default no-op
  └─ VehicleImpl.setGlow            :1279  → appearance.setGlow(glow)
      └─ RiggedModelImpl.setGlow     :519  → control(() -> rendering.setGlow(glow))
          └─ TrackerRenderBinding.setGlow :198
                 this.tracker.update(TrackerUpdateAction.glow(glow));
```

and upstream, decompiled from `bettermodel-api-3.6.0-sources.jar`:

```java
static @NotNull Glow glow(boolean glow) { return glow ? Glow.TRUE : Glow.FALSE; }
// Glow.FALSE#test → bone.applyAtDisplay(predicate, display -> display.glow(false))
// Tracker#update  → if (tryUpdate(action, predicate)) forceUpdate(true);
```

`Glow.FALSE` is a first-class assignment, not an undo, and it arms `forceUpdate(true)` exactly as
`Glow.TRUE` does. The component-API path is symmetric
(`EntityModel.setGlow` → `ModelDecorator.setGlowing` → `ModelHandle.setGlowing` →
`TrackerModelHandle:102`, the same `TrackerUpdateAction.glow`).

**So the `glow` channel is free on the rigged, vehicle and component-API paths.** Nothing has to be
fixed for it.

### 6.2 Three places glow is accepted and discarded — all symmetric

These are real holes and none of them can produce a stuck glow, because glow never comes *on* through
them either:

1. `Model.setBoneGlow` is a `default {}` (`Model.java:284`) and **`EntityModel` never overrides it**.
   It overrides eight appearance setters (`EntityModel.java:127-165`) and leaves `setBoneGlow`,
   `setBoneVisible`, `setBoneTint`, `clearBoneTint`, `clearTint` and `setVisible` at the no-op.
2. **`DecorationImpl` implements none of the appearance vocabulary** — a grep over `internal/decoration`
   for the setters returns nothing — while the backend *is* fully wired
   (`TrackerDecorationRendering:131,176`). Those two methods are therefore dead code.
3. `RenderBinding` defaults the whole per-bone group to `{}` (`RenderBinding.java:101-110`) for a
   backend that has no sink.

**This is the feature's one prerequisite.** The stepped channels are per-bone calls, so until (1) and
(2) are closed a pose animation's `glow`, `visible` and `tint` reach nothing on a `Decoration` or on a
consumer's `EntityModel` subclass. That is a small, well-understood piece of production work and it is
named here rather than discovered later.

### 6.3 The test suite cannot see a glow regression, and that is worth fixing first

Every test double **drops the boolean**:

```java
// internal/vehicle/VehicleAppearanceTest.java:304
@Override public void setGlow(boolean glow) { this.calls.add("setGlow"); }
// its own sibling, twenty lines down, keeps the value:
@Override public void setVisible(boolean value) { this.calls.add("setVisible"); this.visible = value; }
```

`FakeRenderBinding:72,81` and `RecordingEntityAnchor:157,166` discard it entirely. The only glow test
asserts that the *string* `"setGlow"` was recorded. **A regression in which `setGlow` ignored its
argument outright would pass all 2799 tests green.** Mirroring `setVisible`'s value-recording stub is
a handful of lines and it closes that permanently.

### 6.4 Where the aeroplane's glow comes from, as a lead rather than a verdict

**Nothing in this repository couples stall to glow.** Every occurrence of `stall` is flight physics
(`FlightSolver`, `FlightBounds`, `FlightResponse`, `TerrainAttitude`, `VehicleSettings`) plus one
diagnostic string; there is no `setGlow`, `setBoneGlow` or `setTint` anywhere near a stall decision,
and there are **zero** production callers of `setGlow(true)` in the engine. The one glow-off the engine
performs is the wardrobe menu's reset (`MenuSettings.appearanceDefaultGlow() → false`), and it works.

The aeroplane's stall outline lives in the **consumer**:
`navicraft/src/main/java/tcc/gamers/navicraft/vehicle/PlaneController.java:659-671`, which pushes on a
transition against a `@Nullable Boolean pushedStallLamp` and calls
`vehicle.setBoneGlow(lamp, warn)` for each of four control surfaces. That is a correct transition
latch — its falling edge does call `setBoneGlow(lamp, false)` — but it only ever fires *inside*
`onStep`, so anything that stops the control step while `warn` is true leaves the lamp on with nobody
to turn it off. That is the shape of the report, and it is outside this repository. The cheapest
discriminator is §6.3: record the value in the stub and assert `false` arrives.

### 6.5 The tint channel is the one that is **not** free

`clearBoneTint` reaches `TrackerUpdateAction.previousTint()`, which the backend's own javadoc calls
*"an **undo** rather than a clear … two clears for one tint put the original colour back … which reads
as the tint never clearing at all, and sent the search in the wrong direction entirely."* The
consumer's own `PlaneController` says the same thing and declines to use it.

A `tint` channel toggles, so it cannot ride on an undo without accounting:

> **The animation stage keeps a per-bone tint depth and pops before every push.** `none → red` pushes.
> `red → blue` pops then pushes, so the depth stays one. `red → none` pops. That is correct *because
> the stage is the writer with the memory* — nothing else can be.

Which buys one honest consequence that has to be documented rather than checked, because no load-time
check can see it: **a consumer calling `setBoneTint` on a bone an animation's `tint` channel is driving
is a two-writer conflict with no arbitration.** The stage's depth and the consumer's pushes are two
counts of one stack.

If only one channel is to be cut from a first release, it is this one.

---

## 7. Emission

### 7.1 How it reaches the wire

**Through exactly the mechanism that already exists, and it adds nothing to the protocol.** A
`rotate` channel is in the `Pose`; the pose goes out on an emission step through `PoseSink.accept`, as
one `DisplayTransformer.transform(duration, position, scale, rotation, bundler)` per dirty bone,
bundled by the renderer's frame handler. The animation changes *what* is in the transform and nothing
about how it travels.

So the cadence argument applies verbatim and is not restated here: simulate at 60 Hz, emit at
`render.yml`'s `emissionHz` (**10** as shipped, 20 ceiling), and send an interpolation window at least
as long as the emission interval. The client re-evaluates interpolation progress on every rendered
frame using the partial tick, so one update spread over a window yields as many intermediate poses as
the viewer's monitor can draw. **An animation does not want a faster rate**; it wants a matched window,
which it already has.

The `scale` channel is published **beside** the pose, as an immutable per-bone multiplier array behind
a volatile, the way `bodyRoll` and `viewerHolds` already are. Three reasons: `PoseSink.accept` is
published api and a fourth parameter would break every consumer implementing it; the value's identity
gives the dedup for free, the way `BoneHolds`' does; and a published immutable needs no agreement
between the two threads about anything but a reference.

That costs **one** new term on `TrackerPoseSink.hasPendingEmission()` — the fourth thing of that shape,
after the roll, the changed per-viewer hold and the pending viewer stage — because the dirty tracker
judges a bone by its *angles* and a scale change moves none of them. It also needs its own epsilon,
and that is a derivation rather than a preference: `boneDirtyEpsilonRadians` is in **radians** and a
scale multiplier is dimensionless, so sharing one would be the category error CLAUDE.md already
records against citing `MIN_WALL_HEIGHT_BLOCKS` for a grade.

The stepped channels do **not** go through the pose at all. They are `setBoneGlow`/`setBoneVisible`/
`setBoneTint` calls, made on a transition and on no other step, and `RiggedModelImpl.control` already
hops them to the owner's thread by itself. One transition is one `submit` and one renderer update.

### 7.2 What it costs, in figures

Per model, while an animation plays, at `emissionHz = 10`:

```
bone transforms per second  =  10 × |subtree(the bones the animation moves)|
```

The subtree, not the track count — **dirty tracking propagates down the hierarchy**, because a parent
turning changes a child's absolute transform even though the child's own angles did not. That is the
number an author needs before animating a bone near the root, so the visualiser prints it:

| animation | tracks | bones moved | **bones dirtied** | transforms/s |
| --- | ---: | ---: | ---: | ---: |
| `krampus_ear_twitch` | 1 | 1 (`ears`) | **3** of 31 | 30 |
| `krampus_slam` | 7 | 6 | **31** of 31 | 310 |

The slam dirties the *entire* rig because one of its tracks is `body`, which is krampus's rig root.
That is not a defect in the animation — a boss leaning into a swing moves everything — but it is a
10× cost difference from the twitch and no author would have guessed it from the file.

Stepped channels cost one update **per transition**, not per second. The slam's `glow` channel is two
updates for the whole 44-tick attack; its `tint` channel is four (two pushes, two pops). An author who
wrote a `glow` keyframe every other tick would get a file-level refusal rather than a runtime throttle
— see §8.

### 7.3 Two bounds an author has to respect, both derived and both checked

**A segment shorter than the emission interval is a snap.** The interval is `20 / emissionHz` client
ticks — **2 ticks** at the shipped 10 Hz, 5 at 4 Hz — and a segment shorter than that is sampled at
most once, so it reaches the client as a step whatever its easing says. The loader warns, naming the
keyframes, the length and the rate:

```
warning  track 'right_arm', channel 'rotate'
         the segment from t=14 to t=18 is 4 tick(s) long, shorter than the 5-tick emission interval
         at 4 Hz, so it is sampled at most once and reaches the client as a snap. Either lengthen it
         or write 'ease: step', which says so.
```

**A rotation of 180° or more per emission turns the other way.** A bone transform interpolates as a
**quaternion** on the client, along the shortest path. `rigs/avion.yml` already carries this bound for
its propeller, in the rigger's own words, derived against the emission rate rather than the control
rate.

The check is on the **sum of the three per-axis deltas** and that is sufficient rather than merely
indicative: the angular metric on SO(3) is bi-invariant, so the geodesic distance between two composed
rotations is at most the sum of the per-axis distances, and each per-axis distance is that axis's own
delta. A file that passes the sum check cannot violate the real bound.

Both checks depend on the operator's rate, so both are re-evaluated on every reload rather than frozen
at load — the same reason `TrackerPoseSink.accept` resolves the ownership pair per pass.

### 7.4 What the visualiser shows that nothing else can

Each panel carries two lines: the **authored** curve, sampled far finer than it is ever sent, and the
**client's** reconstruction — the emission samples joined by straight segments, because that is what a
display entity renders between two packets. The caption gives the worst gap between them.

On `krampus_slam` at 10 Hz, over seven channels: **3.82°, 2.65°, 0.92° (rotations), 0.02× (the scale),
0.35°, 0.26°, 0.35°**. The largest is the arm's strike — 138° in six ticks — and 3.8° of it is lost to
the emission rate. That figure is the entire answer to "should this emit faster": doubling to 20 Hz
would halve a 3.8° error on the one segment that has it, and double the bill on all seven channels for
every model on the server.

---

## 8. Configuration

The fourteenth file, `animation.yml`, declared by `internal.config.AnimationSettings` and enumerated by
`ConfigFile.ANIMATION` — after `boss.yml`, which is the thirteenth. **Six keys**, each with its derivation. Nothing tunable is a literal; nothing
here is a value a consumer should be setting.

| Key | Default | Derivation |
| --- | ---: | --- |
| `blendInTicks` | 3 | The default an animation inherits when it declares none. Two ticks is the emission interval at the shipped 10 Hz, so a two-tick ramp is sampled once and *is* a snap; three gives one interior sample. |
| `blendOutTicks` | 4 | The same, one longer, because the hand-off is the visible half: a `replace` track fades to the gait's own live angle and the gait is moving while it does. |
| `maxTracksPerAnimation` | 64 | An **input-sanity ceiling** — the fourth legitimate-literal category, in `ConfigMapper`'s own sense. Nothing reads it to decide how a bone moves; it bounds what a file may say and catches a generated file. |
| `maxKeyframesPerChannel` | 128 | The same. At 128 keyframes over a 44-tick attack a keyframe is sub-tick, which is below anything the emission rate can express. |
| `maxConcurrentAnimations` | 8 | Per model, and the one key that bounds **per-step work**: the stage walks every live animation's every track every step, so this times `maxTracksPerAnimation` is the step's worst case. An operator with a boss arena pays it. |
| `maxBoneStateTransitionsPerSecond` | 8 | Per model, checked **at load** against the file's own transition count divided by its duration, and **refused by name** rather than throttled at runtime. A stepped transition is one `submit` onto the owner's region thread plus one renderer metadata update; eight a second sits under the per-model pose emission rate of ten, so a file cannot make its metadata chatter louder than its own transform stream. Refused rather than throttled because a throttle silently drops an author's glow, and because a transition rate is a static property of the file — the `maxDriftTurnMultiplier` shape, *"a profile asking for more is refused by name"*. |

**No logging key.** `diagnostics.yml` already covers what the plugin may say about its own files; the
loader reports through that channel.

**And no `scaleDirtyEpsilon` — withdrawn, not deferred.** It was declared, mapped, validated and
round-tripped alongside the six above, and read by nothing: the stage computes no scale and no layer
publishes a per-bone multiplier, so there was nothing for an epsilon to compare, and *"a key that exists
and cannot be reached **is** the defect"*. The reason given for declaring it ahead of its reader — that a
file which already exists never grows a key — is pandastic-core's behaviour and **not this plugin's**:
`ConfigService` asks `ConfigInspector` which declared keys a file lacks, reports them on
`ConfigReloadResult.notices()` and writes them back with their comments inside an applied reload. So
declaring it beside its reader costs nothing, and `animation.yml` is not on any server yet, so nothing is
being retired from an operator's file either. The derivation is kept in `AnimationSettings`' own javadoc for
whoever ships the scale channel: `boneDirtyEpsilonRadians` is in radians and a multiplier is dimensionless,
so sharing one would be a category error; 1e-3 on a bone a block across displaces its surface by 1e-3
blocks, two orders below anything a client draws.

**Nothing in this layer compares a settings value by identity**, so it owes no `assertSame` test — the
stage holds no state derived from a step size, unlike `PhysicsState`. That is a property to preserve:
the moment anything here memoises per-animation data against a snapshot, the identity hazard arrives
and the obligation with it.

One note on the arrival: `animation.yml` does not exist on any server yet, so it is written complete
on first start with every comment. *"A file that already exists never grows a key"* bites a new file
only on its **next** key, and `ConfigInspector` reports that when it happens.

---

## 9. The api surface

Value types in the **api** module (`pandastic.studio.models.api.animation`), mirroring `api.rig`:
`PoseAnimation`, `PoseTrack`, `PoseChannel`, `Keyframe`, `Easing`, `BlendMode`, `PoseAnimationBounds`.
Immutable, validated in the constructor, **zero platform imports** — which is what keeps the layer
legal to run off the tick and cheap to re-check with a grep, exactly as `rig`, `pose`, `physics`,
`math`, `render` and `locomotion` already are. A consumer can therefore build one programmatically for
a procedural boss, as it can build a `Rig`.

The loader, the diagnostics and the stage in **internal**: `internal.animation.PoseAnimationLoader` /
`PoseAnimationDiagnostic` / `PoseAnimationLoadResult` (mirroring `internal.rig`), and
`internal.sim.AnimationStage` / `AnimationRequests` / `AnimationHolder` (mirroring
`BoneHolds` / `BoneHoldHolder`).

On `Model`, joining the appearance **and animation** vocabulary that is already flat there:

```java
default boolean playPoseAnimation(@NotNull String name)                 { return false; }
default boolean playPoseAnimation(@NotNull String name, int priority)    { return false; }
default boolean stopPoseAnimation(@NotNull String name)                  { return false; }
default int     stopAllPoseAnimations()                                  { return 0; }
default boolean isPoseAnimationPlaying(@NotNull String name)             { return false; }
default @NotNull Set<String> playingPoseAnimations()                     { return Set.of(); }
```

Three decisions:

- **A separate vocabulary from `playAnimation`, not an extension of it.** `Model.playAnimation(String)`
  is the *renderer's* clip, resolved inside the `.bbmodel`. Collapsing the two would make one method
  decide whether `"slam"` names a clip or a file, on a model that may have both — which is the
  `AnimationOwnership` two-writer defect reinvented one layer up. The names say which writer.
- **`default` returning `false`, which is the `Vehicle.setRotation` shape and not the
  `Vehicle.relocate` shape.** The discriminator CLAUDE.md states is whether the operation *can be
  expressed*: `relocate` is not a `default` because `VehicleImpl` can express it and a silent `false`
  would hide a missing override. A component-API `EntityModel` has no rig, no `Pose` and no
  simulation, so it genuinely **cannot** play a pose animation; `false` is the honest answer and the
  javadoc names the kinds that implement it (`RiggedModel`, `Decoration`, and `Vehicle` by routing to
  its visual, as it already routes thirteen setters and five animation methods).
- **`playingPoseAnimations()` exists and a progress reader does not.** The set is a fact about what a
  consumer asked for and is cheap (one volatile read of an immutable set the stage republishes after
  each step, identity-stable when unchanged). An elapsed-ticks reader would answer about a transient
  the next step is about to advance — `Vehicle.addHeat`'s argument for having no reader for the pending
  amount — and a consumer wanting to fire a sound at tick 18 already has `VehicleController.onStep`
  and its own counter. **There are no animation events**, deliberately, and §11 keeps it on the list.

### 9.1 Answering the bossfight design's three asks

`docs/bossfight-framework.md` was written in parallel and §4.3 of it defines an `AnimationCue` seam
plus *"what I would ask the animation agent for, in order of value"*. It was written while this file
did not exist yet (it says so); it does now, and all three asks are satisfied — two of them by one
method.

| Their ask | Answer |
| --- | --- |
| **1.** `long lengthTicks(String)` — *"the only thing standing between this and animation-driven timing"* | `Model.poseAnimationLengthTicks(String)`. A `PoseAnimation` carries a `duration` validated to be at least one tick, so the answer is always real for an animation that exists. |
| **3.** a way to ask whether a named animation **exists** without playing it | **The same method.** It answers `-1` for a name nothing loaded, and a duration is guaranteed `≥ 1`, so the two questions have one answer and cannot disagree. `BossProfile`'s builder refuses a typo at bind with one call. |
| **2.** a guaranteed **play-once** semantic distinct from looping | `Model.isPoseAnimationLooping(String)`. `loop` is a property of the **file**, not of the play call — an animation's loop-ness is an authoring decision, the same reason there is no weight parameter — so the right shape is a *question* the boss builder asks rather than an override it passes. That also makes their stated failure (*"an attack clip that loops is a boss stuck mid-swing"*) refusable by name at bind instead of discovered in an arena. |

```java
/** Ticks, or -1 for a name no pose animation is loaded under. Always >= 1 when it exists. */
default int poseAnimationLengthTicks(@NotNull String name) { return -1; }

/** Whether the file declares `loop: true`. False for a name nothing is loaded under. */
default boolean isPoseAnimationLooping(@NotNull String name) { return false; }
```

Two readers rather than one descriptor, deliberately: they declined a type of this framework's in
`BossAttack`'s signature — *"a type of theirs in `BossAttack`'s signature would couple the two
releases"* — and that is the right call, so the seam stays primitives and strings.

Their fourth statement needs no answer and is agreed: *"the boss layer does **not** want the animation
framework to own the attack timing, the telegraph or the phase."* Nothing here does. There are no
animation events (§10), the stage holds no clock a consumer can read, and `playingPoseAnimations()`
reports what was asked for rather than where it is.

One thing their design will have to decide and this one cannot: an `AnimationCue` that routes to
`playPoseAnimation` is a **different cue** from `AnimationCue.PLATFORM`, which routes to
`Model.playAnimationOnce` and therefore to the renderer's own clips. A boss may legitimately want
both — a `.bbmodel` clip for an idle and a YAML animation for an attack — and the cue is per boss.
That is exactly the extension point their two-method interface was built for, so nothing moves on
either side.

### 9.2 How a request crosses the thread boundary

`play`/`stop` may be called from anywhere. The seam is an `AtomicReference` to an immutable,
append-only `AnimationRequests`, drained by the stage with `getAndSet(NONE)` once per step — the
`Vehicle.addHeat` shape, for `addHeat`'s stated reason: two plugins starting two animations in the same
step is ordinary, and last-write-wins would drop one of them silently. The stage then owns the live
list and retires from it.

**The request carries no timestamp; the stage stamps it from its own clock on the first step it sees
it.** A consumer's `System.nanoTime()` and the loop's `SimulationClock` are the same clock in
production and deliberately are not in tests, and an animation whose phase was measured against the
wrong one would drift invisibly. The cost is up to one simulation step of latency — 16 ms at the 60 Hz
loop rate, below one client tick — and it removes the clock-agreement question entirely.

---

## 10. What this refuses, each costed where a reader meets it

No coefficient anywhere is set to a neutral value standing in for any of these. That is the
`MotorResponse` overheat lesson: *"a term nobody can find is the failure the javadoc warns about."*

| Refused | Why, and what to do instead |
| --- | --- |
| **translation (`move`)** | The owner's ruling and a hard invariant. Rotate the parent, or re-pivot the bone in Blockbench. |
| **splines** | Overshoot can leave a rig's `AxisLimits` and be clamped into a hitch the file does not describe. Write the overshoot as a keyframe. |
| **a per-animation emission rate** | The protocol ceiling is the client's, not the animation's. `render.yml` owns it, server-wide, and an animation that wants to look smoother wants a longer *window*, which it already has. |
| **animation events** | A sound or a damage tick at t=18 is the consumer's. `VehicleController.onStep` already runs on the root's thread with the measured ticks, so a published event seam would be an interface whose one implementation the consumer writes — and has written twice. The engine owns a cost only where the engine performs the send, which is why the HUD has a rate key and sound has none. |
| **a weight parameter on `play`** | A weight between 0 and 1 puts the model in a pose neither the author nor the solver wrote, which is `AnimationOwnership`'s own argument for having no "blend" policy. The blend ramps exist because a *transition* needs one; a steady-state partial amplitude does not. |
| **physics suspension on an animated bone** | §2. It is the feature's reason for existing. |
| **a runtime throttle on the stepped channels** | §8. A throttle silently drops an author's glow; a load-time refusal names the file. |
| **re-using `boneDirtyEpsilonRadians` for scale** | §7.1. Radians against a dimensionless multiplier is a category error this project has already paid for once. |
| **inferring the gait-bone set from the limb-name convention** | The tool and the loader read `gait.roles` only. Reproducing the convention here would mean a second copy that can drift from the engine's silently; a rig with a gait and no role table gets the honest "unknown" rather than a guess. |

---

## 11. Unresolved, and what is unverified without a client

**Unresolved — decisions deliberately left open:**

1. **Does an animation survive a rebind?** A hold does (`ModelSimulation`'s holder is owned by the
   *model*, so a hold set before a deferred spawn is in force on the first step and survives the
   rebuild a calibration reload causes). The same argument probably applies and the consequence is the
   opposite: a boss re-bound mid-attack would resume the attack from its original phase, which on a
   model that has just been re-created may read as a glitch. Needs the owner.
2. **Does `stopAllPoseAnimations()` blend out or snap?** `releaseAllBoneRotations()` snaps, because a
   hold's release is a hand letting go. An animation's stop has a declared ramp, so "stop everything"
   has two defensible readings.
3. **The tint channel's two-writer conflict** (§6.5) has no arbitration and no check that can see it.
4. **Per-viewer pose animations.** Mechanically possible — the per-viewer hold path already composes a
   second pose per viewer — and deliberately not specified: it would multiply the one cost that scales
   with the audience, and nobody has asked.
5. **Whether `animations/` should be per-model subdirectories** once a server has forty of them.

**Unverified without a running server or a client** — in the order that matters:

1. **Whether a `replace` track's hand-off back to a live gait reads as a hand-off.** §4.6's arithmetic
   is sound and the shape is visible in the plot, but a limb rejoining a stride mid-cycle is the one
   thing only a client shows.
2. **Whether the scale channel renders at all.** The drain's scale write is read from the backend
   source and the pivot argument follows from how BetterModel builds a bone display, but CLAUDE.md
   already lists *"whether `DisplayTransformer.transform` copies its vectors"* and the reconstructed
   bind pose among the unvalidated, and this sits on the same evidence.
3. **How a bone that is both renderer-animated and pose-animated interleaves under `COMPOSE`** —
   already on that list, and this feature makes it reachable from a file rather than only from physics.
4. **Whether 10 Hz is enough for a 138°-in-six-ticks strike.** The measured error is 3.82° (§7.4) and
   that is an argument, not an observation.
5. **The stepped channels' `submit` cost at a realistic boss count**, and whether a transition landing
   between two pose emissions reads as synchronised with the motion that caused it.

---

## 12. What I would build first

Six phases, each of which leaves the tree compiling and testable, and the first two of which are worth
doing even if the rest is deferred.

**Phase 0 — close the glow test gap (hours).** Mirror `setVisible`'s value-recording stub in
`VehicleAppearanceTest.RecordingModel`, `FakeRenderBinding` and `RecordingEntityAnchor`, and assert
`setGlow(false)` and `setBoneGlow(…, false)` arrive. This is independent of everything below, it makes
§6.1's verdict a test rather than an audit, and it tells the owner in one run whether the aeroplane's
glow is the engine's or navicraft's. Nothing else in this document has a better cost-to-answer ratio.

**Phase 1 — close the per-bone holes (a day).** `EntityModel` overrides `setBoneGlow`,
`setBoneVisible`, `setBoneTint`, `clearBoneTint`, `clearTint` and `setVisible`; `DecorationImpl`
implements the appearance vocabulary so `TrackerDecorationRendering`'s two glow methods stop being
dead code. Prerequisite for the stepped channels and a standalone bug fix either way.

**Phase 2 — the api value types and the loader, with no stage (a few days).**
`api.animation.*` plus `internal.animation.PoseAnimationLoader` and its diagnostics, `animation.yml`,
and a `ShippedAnimationsTest` that scans `animations/` the way `ShippedRigsTest` scans `rigs/`. All
pure JVM, no server. **`poseAnimationLengthTicks` and `isPoseAnimationLooping` land here too**, not in
Phase 3: they are facts about a loaded *file* rather than about a playing animation, so the bossfight
design's three asks (§9.1) are answered before anything can play — which is what lets its
`BossProfile` builder refuse a typo and a looping attack clip at bind, independently of whether the
stage ships. The exit criterion is that the Java loader and
`tools/pose-animation/lib/animation.js` agree, keyframe for keyframe, on both example files — which is
a real test, because the tool is the specification's executable half and a disagreement means one of
the two is wrong.

**Phase 3 — `AnimationStage`, rotate only (a few days).** The stage, `AnimationRequests`/
`AnimationHolder`, the ordering at step 8, the third term on `ModelSimulation`'s rest conjunction, the
layering rule, and the blend weights. Rotate and nothing else: it is the channel that needs no new
plumbing anywhere, so the whole ordering story can be pinned by tests before a single new seam exists.
This is the phase that proves or disproves §1 and §2.

**Phase 4 — the stepped channels (a few days).** `glow` and `visible` through the existing
`setBoneGlow`/`setBoneVisible` with `control`'s thread hop, the transition-rate refusal, and the
load-time count. **`tint` last and separately**, with the depth counter from §6.5, because it is the
only channel that is not free.

**Phase 5 — the scale channel (a few days).** The published multiplier array, its own epsilon, the
fourth `hasPendingEmission` term, and the one line in the drain. Last because it is the only part that
touches the backend, and because it is the only part a client is needed to believe.

And the one thing to do **before** Phase 3 rather than after: run the visualiser against an animation
written for each of the six `animation-owned` rigs in §5.3 and put the result in front of the owner.
If the answer is "set `animation-ownership: compose` on those six rigs", that is a rig-file edit and it
can happen now; if it is "clear the flags", that is a question for whoever authored the clips. Either
way it is the difference between the feature working on half the shipped models and on all of them,
and it costs nothing to ask.
