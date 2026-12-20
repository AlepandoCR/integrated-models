# A bossfight framework — design

**Status**: design only. No production Java exists for any of this. Every platform claim below is cited to
bytecode in **`E:\servers\26.3\navicraft\versions\26.3\paper-26.3.jar`** (`javap -p -c`) or to a file:line
in this repository or in `D:\Plugins\navicraft`, because this project has lost five consecutive diagnoses
to reasoning that was never checked.

### Which binary, and why that sentence is at the top

That folder holds **both** `paper-26.3.jar` and `folia-26.3.jar`, and **the running fork is Paper**,
confirmed three independent ways: the staging server's own console line
(`E:\servers\26.3\navicraft\logs\latest.log` — *"This server is running Paper version
26.3-175-main@bd9daa8"*), its launcher (`start.bat`, titled *"Paper Minecraft Server 26.3"*), and the
owner's live console, where every platform frame of a pasted stack trace is tagged
`~[paper-26.3.jar:26.3-273-f9a9898]`.

The first draft of this document cited the **Folia** jar throughout. That is the same mistake this session
has now made three times — twice by reading `io.papermc.paper.threadedregions.*` class names as proof of
Folia when plain Paper ships them too — and once it invalidated the premise of a whole fix. A document
whose authority *is* its citations cannot afford one to the wrong binary, so **every claim below has been
re-disassembled against `paper-26.3.jar`**. §0.6 says exactly what survived, what moved and what differs.

A note on build drift: this staging server runs Paper build **175** and the owner's runs **273**. Every
offset cited below is in code that is either vanilla-derived or Spigot/Paper-patched *identically in both
forks* (§0.6), which is the evidence for expecting it stable across builds as well — but it is evidence,
not a guarantee, and a claim that matters should be re-checked against the build in front of you.

**What the owner asked for**, in full, because every clause is a requirement:

> "crear bossfights, usando la AI que ya usamos, pero a la vez, necesitamos otros elementos como ataques,
> proyectiles u otras entidades que pueden summonear bosses, o animaciones que pueden hacer en ciertos
> ataques… con atributos que ademas no dependan de los de minecraft, por ejemplo, mc tiene cap de vida,
> pero no usaremos eso, usaremos nuestro sistema de vida pero si leeremos los ataques al boss, es decir si
> le pueden pegar pero la vida que baja es otra, porque ademas la vida total escalara con base a los
> jugadores que tiene presentes en la arena, o tambien que se pueda summonear sino con un nivel
> establecido… lo importante en este momento sera el framework"

and

> "asegurarte de que el jefe no le pegue ni se mueva ni haga nada (AI pausada basicamente) mientras estan
> en el dialog explicativo"

---

## 0. The five facts this design is built on

Each one was measured, each one changes the shape of the answer, and three of them contradict what a
reasonable person would assume.

1. **The vanilla health ceiling on the live server is 1024, it lives in `spigot.yml`, and exceeding it is
   silent.** `Attributes.MAX_HEALTH` is constructed as
   `new RangedAttribute("attribute.name.max_health", 20.0, 1.0, SpigotConfig.maxHealth)`
   (`Attributes.class`, offsets **620–647**); `SpigotConfig` reads `settings.attribute.maxHealth.max` into
   that `maxValue` field (`SpigotConfig.class`, offsets **29–55**, compiled default **1024.0** at offsets
   **47–50**), and the live `E:\servers\26.3\navicraft\spigot.yml` line 19 says `max: 1024.0`.
   `RangedAttribute.sanitizeValue` is `Mth.clamp(value, minValue, maxValue)` with no log and no exception
   (`RangedAttribute.class`, offsets **14–26**). So a 40 000-point boss written into the attribute **is**
   a 1024-point boss, nothing says so, and the key is in a file this plugin does not own and cannot reach
   through its own configuration system. That is the owner's *"mc tiene cap de vida"* measured, and it is
   the whole argument for a pool of our own.

2. **Zeroing a damage event keeps everything except the health; cancelling it keeps nothing.**
   In `LivingEntity.hurtServer(ServerLevel, DamageSource, float)` the `EntityDamageEvent` is created and
   fired by `handleEntityDamage` (offset **252**), the amount is recomputed (**260**), and
   `actuallyHurt(level, source, (float) event.getFinalDamage(), event)` is called at **275** with
   `278: ifne 283 / 282: ireturn` — a `false` answer returns from `hurtServer` immediately.
   `actuallyHurt` opens with `if (event.isCancelled()) return false;` (offsets **9–18**).
   Everything a player *sees* is downstream of that call: `lastHurt` (**311**),
   `damageCooldownTime = invulnerableDuration` (**316–319**), `hurtDuration = 10; hurtTime = hurtDuration`
   (**323–333**), `resolveMobResponsibleForDamage` / `resolvePlayerResponsibleForDamage` (**338/343**),
   `broadcastDamageEvent` (**388**), `markHurt` (**407**), `dealDefaultKnockback` (**448**) and finally the
   `isDeadOrDying` → `die` branch (**452–482**).
   With `event.setDamage(0)`, `actuallyHurt` reaches `455: f3 > 0.0F || blocked` → false → the branch at
   **554** → `return !GlobalConfiguration…skipVanillaDamageTickWhenShieldBlocked`, i.e. **`true`** by
   default (**678–695**), and `setHealth` at **527** is in the *other* branch and is never reached.
   The zero-damage early return at **284–308** is guarded by `instanceof ServerPlayer`, so it does not
   apply to a mob.
   **Therefore: a zeroed hit on a boss produces the hurt flash, the hurt sound, the knockback, the i-frames
   and the "who hurt me" bookkeeping, and moves the vanilla health by exactly nothing.** A cancelled hit
   produces a hit that silently did not happen, which reads as a miss.

3. **Vanilla invulnerability frames throw away most of a ten-player fight *before the event fires*.**
   `hurtServer` offsets **136–149** take the i-frame path when
   `damageCooldownTime > invulnerableDuration / 2` and the source is not `BYPASSES_COOLDOWN`; inside it,
   `162: if (amount <= lastHurt) return false;` (**162–172**) — **no event at all**. With the default
   `invulnerableDuration` of 20 that is one accepted hit per ten ticks for the *whole arena*, and nine of
   ten players' hits are invisible to any plugin. `LivingEntity#setMaximumNoDamageTicks(int)` writes
   `invulnerableDuration` directly (`CraftLivingEntity.class`, offsets **0–8** of that method) and
   `setNoDamageTicks` writes `damageCooldownTime`. At `invulnerableDuration == 0` the test at **141–148**
   is `0 > 0` → false, so **every** hit takes the normal path and fires an event. The i-frame policy then
   belongs to our configuration, which is where it should have been.

4. **`Mob#setAware(false)` makes the brain unreachable, and it is plain Bukkit.**
   `Mob.serverAiStep()` reads the `aware` field at offset **11** with `14: ifne 49`. With it false the
   method runs `FloatGoal.canUse/tick` (**28–38**) and `JumpControl.tick` (**45**) and **returns at offset
   48**. Everything past **49** is unreachable: `Sensing.tick` (**66**), both `GoalSelector` ticks
   (**113/136/161/183**), `PathNavigation.tick` (**205**), **`customServerAiStep(ServerLevel)` (231)**,
   `MoveControl.tick` (**262**), `LookControl.tick` (**278**).
   `customServerAiStep` is where the brain is ticked, on every species this project supports:
   `Villager.customServerAiStep(ServerLevel, boolean)` offset **22**, `Goat.customServerAiStep` offset
   **18**, `Warden.customServerAiStep` offset **19** — each a `Brain.tick(ServerLevel, LivingEntity)`.
   `Brain.tick` is the only caller of `startEachNonRunningBehavior` (**13**) and `tickEachRunningBehavior`
   (**19**). And `CraftMob.setAware(boolean)` is, verbatim, `getHandle().aware = value` — one plain field
   write, no packet, no side effect (`CraftMob.class`, offsets **0–8**).
   So the pause is **structural** rather than a flag every behaviour has to honour, and it works on a
   server with **no NMS adapter**, which matters because `CreatureAi` is an `Optional` and a bossfight
   must pause either way.

5. **`Entity#lookAt(...)` turns the entity immediately and `aware` does not stop it.**
   `CraftEntity.lookAt(double,double,double,LookAnchor)` calls `Entity.lookAt(Anchor, Vec3)`
   (`CraftEntity.class` offset **20**), whose body writes `setXRot` (**76**), `setYRot` (**103**),
   `setYHeadRot` (**111**), `xRotO` (**119**) and `yRotO` (**127**) — it never touches `LookControl`.
   The intent driver every consumer is currently told to write does exactly that: navicraft's
   `MammalEntity.startIntentDriver` reads `controller.intent()` on the mob's own scheduler and calls
   `mob.lookAt(look.x(), look.y(), look.z())`
   (`D:\Plugins\navicraft\src\main\java\tcc\gamers\navicraft\entity\mammal\MammalEntity.java:182-185`).
   **A paused boss driven that way keeps turning**, and the owner's requirement names turning explicitly.
   This is the finding that decides the engine/consumer line: the pause cannot be proved while the thing
   that moves the boss lives in another plugin, so **the engine has to own the intent driver for a boss**.

### 0.6 Paper versus Folia: what survived, what moved, what differs

The five facts were first measured against `folia-26.3.jar` and then re-measured, instruction by
instruction, against the `paper-26.3.jar` the server actually runs.

**All five facts survive verbatim — identical offsets, identical instructions, no line-number drift at
all.** That is not luck: every one of them lives in code that is vanilla-derived
(`Mob.serverAiStep`, `Brain.tick`, `Entity.lookAt`, `Entity.isInvulnerableToBase`), Spigot-patched
identically (`Attributes.MAX_HEALTH` ← `SpigotConfig.maxHealth`) or Paper-patched in the shared
`paper-server` sources both forks build from (`LivingEntity.hurtServer`'s whole `EntityDamageEvent`
pipeline, `LivingEntity.knockback`'s `EntityKnockbackEvent`). Folia's divergence is in *scheduling*, and
none of these five is a scheduling fact.

Re-verified on Paper, each at the offsets this document cites:

| Fact | Paper evidence |
| --- | --- |
| 1 | `Attributes.class` **620–647**; `SpigotConfig.class` **29–55** with the compiled 1024.0 at **47–50**; `RangedAttribute.sanitizeValue` **0–26** |
| 2 | `hurtServer` **252 / 260 / 275 / 278 / 282**, the `ServerPlayer` gate at **284–308**, then **311 / 319 / 323–333 / 338 / 343 / 388 / 407 / 448 / 452–482**; `actuallyHurt` cancel at **9–18**, the zero/blocked test at **455–463**, `setHealth` at **527** in the other branch, `552–553: return true`, and the zero branch's `678–695: return !skipVanillaDamageTickWhenShieldBlocked` |
| 3 | `hurtServer` **137–149** and `162–172`; `CraftLivingEntity.setMaximumNoDamageTicks` → `invulnerableDuration` **0–8**, `setNoDamageTicks` → `damageCooldownTime` **0–8** |
| 4 | `Mob.serverAiStep` **11 / 14 / 28 / 38 / 45 / 48 / 66 / 113 / 136 / 161 / 183 / 205 / 231 / 262 / 278 / 309**; `CraftMob.setAware` **0–8**; `Goat` **18**, `Villager` **22**, `Warden` **19**; `Brain.tick` **1 / 7 / 13 / 19** |
| 5 | `Entity.lookAt` **76 / 103 / 111 / 119 / 127 / 130**; `CraftEntity.lookAt` **20** |

Supporting claims also re-verified unchanged: `isInvulnerableToBase` **1–73**, `knockback`
**3 / 199 / 206 / 212**, `forgetOutdatedMemories` **0–19**, `tickEachRunningBehavior` **1 / 43**,
`LivingEntity.aiStep` **212 / 215 / 237 / 240 / 264**, `Mob.isEffectiveAi` **1 / 8**, `Mob.setNoAi`
**4 / 21 / 43**, `CraftLivingEntity.kill(DamageSource)` **37–58**, `setHealth(0)` **103–134**,
`ServerLevel.addEntity`'s `AsyncCatcher.catchOp` **3**, `EntityLookup.addEntity`'s `checkThread` **58**,
`ServerEntityLookup.checkThread` **0–10** and **0–5**.

**Two things genuinely differ, and neither touches facts 1–5. One of them changes a sentence in §4.4.**

- **`TickThread.isTickThreadFor(Level, int, int)` asks a different question on each fork, and on Paper it
  does not read the coordinates at all.**
  On **Paper** it is `return isTickThread();` (offsets **0–3**), and `isTickThread()` is
  `Thread.currentThread() instanceof TickThread` (**0–6**) — the chunk x and z are **ignored**.
  On **Folia** it compares `TickRegionScheduler.getCurrentRegion()` by identity against
  `ServerLevel.regioniser.getRegionAtUnsynchronised(x, z)` (**0–33**).
  Both throw `IllegalStateException` when the check fails (Paper's `ensureTickThread(Level,int,int,String)`
  logs at **36** and throws at **53–62**).
  **What it does to the design**: nothing to the conclusion — the engine must be written for Folia, because
  `plugin.yml` declares `folia-supported: true`
  (`integrated-models-internal/src/main/resources/plugin.yml:5`) and the project's region doctrine is
  absolute — but it
  deletes a *consolation* §4.4 was quietly leaning on. **A region violation in the projectile or summon
  spawn path will not be caught on the running server.** It passes silently on Paper and throws on Folia,
  which is the worst ordering available: the mistake ships, and the first person to meet it is an operator
  who moved to Folia. That makes `maxSummonSpreadBlocks` and the region-scheduler hop in §4.5 load-bearing
  rather than belt-and-braces, and §4.4 now says so instead of implying the platform has it covered.
- **`ServerLevel.getCurrentWorldData()` does not exist on Paper** (zero occurrences in the disassembly;
  `RegionizedWorldData` is Folia's per-region store). It appeared in the research chain behind §4.4 and
  was **not** cited in this document's text, which cites `AsyncCatcher.catchOp` and
  `EntityLookup.addEntity → checkThread` instead — both of which survive. Recorded here so nobody
  re-derives the spawn argument from a method the running server does not have.

| Module | What it gets |
| --- | --- |
| `integrated-models-api` | `pandastic.studio.models.api.boss.**` — the whole published vocabulary. No new platform dependency; everything it names (`Player`, `Mob`, `Location`, `EntityType`) the api module already names. |
| `integrated-models-internal` | `pandastic.studio.models.internal.boss.**` — `BossImpl`, `BossRuntime`, `BossStepper`, `BossDamageListener`, `DamageLedger`, `ArenaRoster`, `BossIntentDriver`, `ProjectileHost`, `SummonHost`, `BossSettings`; and `internal.config.BossSettings`, the declaration of `boss.yml`. |
| `integrated-models-nms` | **One method.** `BrainInstallation.stopRunningBehaviours()`, which is `Brain#stopAll(level, entity)` — a call `FoliaBrainInstallation.uninstall()` already makes. See §5.6. |
| `integrated-models-bettermodel` | **Nothing.** A boss is a `RiggedModel` on a creature and the backend already does that. |

`IntegratedModels` gains one door, `getBossBinder()` — the sixth, after the three binders, the HUD
registry and `getCreatureAi()`.

The package split holds: nothing in `api.boss` names an internal type, nothing names `kr.toxicity`, and
the one new nms method is declared on an existing internal seam.

---

## 2. The health system

### 2.1 The one sentence

**The pool is ours; the hit is the platform's.** The engine reads the platform's number out of an
`EntityDamageEvent`, decides whether it counts and who it belongs to, zeroes it so the entity's own health
never moves, and subtracts a converted amount from a pool that lives in this plugin.

### 2.2 What is done to the creature at bind

Three writes, all plain Bukkit, all on the creature's own region thread, all reversed by `despawn()`:

```java
mob.setMaximumNoDamageTicks(0);                                   // fact 3
mob.getAttribute(Attribute.KNOCKBACK_RESISTANCE)
   .setBaseValue(profile.knockbackResistance());                  // 1.0 = immovable, per-boss
mob.setPersistent(false);                                         // §4.4
```

`setMaximumNoDamageTicks(0)` is the one that is not optional, and it is a *correctness* write rather than
a tuning one: without it the engine cannot see nine of every ten hits in a ten-player fight, and the only
symptom is a boss that seems to have far more health than its pool says. The engine's own per-attacker
cooldown replaces it (§2.5) and ships at the value vanilla's half-window delivered, so a boss that
configures nothing feels like a vanilla mob.

`knockbackResistance` is on `BossProfile` and not in `boss.yml`, because whether a particular boss can be
knocked back is a design decision about that boss, not an operator's calibration — the `holdStill`
argument. Verified lever: `LivingEntity.knockback(...)` multiplies strength by
`1.0 - getAttributeValue(KNOCKBACK_RESISTANCE)` on its first four offsets (**0–11**), and fires a
cancellable `EntityKnockbackEvent` at **199** with `206/209/212: if (cancelled) return`. At 1.0 the vector
is zero; the event still fires, which is correct — a third plugin watching knockback still sees the event.

**What is deliberately NOT done, with the evidence:**

- **`Entity#setInvulnerable(true)`.** `isInvulnerableToBase` returns true for an invulnerable entity whose
  damage source is not `BYPASSES_INVULNERABILITY` and not a creative player (`Entity.class`, offsets
  **7–28**), and `hurtServer` returns at offsets **0–10** *before* `handleEntityDamage`. So **no
  `EntityDamageEvent` is ever fired** and the engine could not read the player's hit either. One lever
  cannot do both jobs, and this is the lever a future contributor will reach for first.
- **Writing `MAX_HEALTH`.** Fact 1. The attribute stays at whatever the species gives it; `getHealth()`
  stays at full for the boss's whole life, and `Boss.getState()` is documented as the only truth.
- **A `FALL_DAMAGE_IMMUNE` entity-type tag.** That is a data-pack edit per entity type, not per entity
  (`Entity.isInvulnerableToBase` offsets **48–65**), so it would make every goat on the server fall-immune.

### 2.3 The listener

```java
@EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
public void onDamage(@NotNull EntityDamageEvent event) { … }
```

`HIGHEST` and not `MONITOR`, and the reason is both halves of the priority system:

- It **must modify the event** (`setDamage(0)`), so `MONITOR` is forbidden by contract.
- It must run **after** every other plugin, because the number it reads has to be the number in force: a
  protection plugin's cancel, a resistance plugin's modifier and a "double damage weekend" plugin's
  multiplier are all honoured. Reading at `LOWEST` would read a figure nobody ended up using — the
  mistake `PlatformInputCaptureSource` deliberately *does* make for the opposite reason, and states.
- `ignoreCancelled = true` because a cancelled hit has to cost the boss nothing. A plugin at `MONITOR`
  then sees a zero, which is the truth.

The body, in order, and the ordering is load-bearing:

1. `final BossImpl boss = this.bosses.get(event.getEntity().getUniqueId());` — one
   `ConcurrentHashMap#get`, and `return` for the 99.99% of damage events that are not a boss. This is the
   whole cost on a server with no fight running.
2. `final double platformDamage = event.getFinalDamage();`
3. Attribute. `event.getDamageSource().getCausingEntity()` is the shooter; `getDirectEntity()` is the
   arrow (`org.bukkit.damage.DamageSource`, paper-api 26.3). `isIndirect()` distinguishes them without a
   cast. A hit whose causing entity is not a `Player` is **unattributed**.
4. Verdict (§2.4).
5. **`event.setDamage(0)` unconditionally — whatever the verdict was.** Including `IGNORED_*`. This is
   the line that makes "the entity's own health is never what kills a boss" true rather than mostly true:
   a boss standing in lava, falling off its arena or brushing a cactus loses exactly nothing, and the
   engine never had to enumerate which damage types those are.
6. If the verdict is `ACCEPTED`: convert, record in the ledger, subtract from the pool, and — if the pool
   is spent — schedule the defeat on the boss's own thread.

**The thread is free.** `hurtServer` runs on the region thread that owns the damaged entity, and a Bukkit
listener is called synchronously on whatever thread fires the event. So the pool's only writer is the
boss's own region thread, which is the single-writer guarantee the rest of this plugin pays for with
`AtomicReference`s and volatiles. The pool is still *published* as an immutable `BossState` through one
volatile field, because `getState()` is documented safe from anywhere — the `VehicleState` shape exactly.

### 2.4 What a hit is, and what stops a cactus

**A hit is one accepted `EntityDamageEvent`** — one call of `hurtServer` that reached
`handleEntityDamage`. It is deliberately *not* a swing: `PlayerArmSwingEvent` fires for a miss (which is
why `internal.binding.AttackTracker` counts swings for a different purpose entirely), and a boss that
loses health to a player swinging at the air is not a bossfight.

Six verdicts, and `DamageVerdict` is an enum so a diagnostic can name one:

| Verdict | When |
| --- | --- |
| `ACCEPTED` | A player caused it, the fight is engaged, the boss is not paused, that player's cooldown has elapsed, and that player is in the arena |
| `IGNORED_UNATTRIBUTED` | `getCausingEntity()` is not a `Player` |
| `IGNORED_PAUSED` | §5 |
| `IGNORED_NOT_ENGAGED` | Before `engage()`; a boss standing in its arena before the fight starts |
| `IGNORED_COOLDOWN` | That attacker hit within `hitCooldownTicks` |
| `IGNORED_OUTSIDE_ARENA` | The attacker is not in the arena — a sniper on a hill outside it |

**There is no damage-cause allow-list, and that is a proof rather than an omission.** `FALL`, `CONTACT`
(cactus), `DROWNING`, `LAVA`, `SUFFOCATION`, `VOID`, `FIRE_TICK`, `CRAMMING`, `FLY_INTO_WALL` and every
custom type a data pack can add all share one property: **no causing entity**. So the single question
"did a player cause this" excludes all of them, and excludes the ones that do not exist yet. A list of
causes is the `TerrainResponse.isInert()` trap in a new place — a term list assembled from a plausible
argument, which rots the moment a term is added, and which has already cost this project
`driftBankDegrees`, `launchEfficiency`, the `pushRotation` gate and the weightless-root substitution.

The consumer may narrow it further with an optional `BossDamageFilter` on the profile
(`DamageVerdict filter(HitAttribution, DamageVerdict engineVerdict)`), which may only turn `ACCEPTED`
into an `IGNORED_*` and never the other way — enforced, because the opposite would let a consumer
re-admit fall damage and the engine's whole claim would be false.

### 2.5 The per-attacker cooldown

The engine's replacement for i-frames, and the one place where this layer is *more* generous than vanilla
by design. `hitCooldownTicks` is **per attacker**, not per boss: ten players hitting a boss on the same
tick are ten accepted hits. That is the point — vanilla's shared window is what makes a group fight read
as a solo fight (fact 3), and no value of it could have fixed that, because the window is shared by
construction.

Measured in **game time** (`world.getFullTime()`), for `AiContext.gameTime()`'s own documented reason: a
creature in an unloaded chunk stops ticking, and a wall clock would expire a cooldown while the boss was
not there to notice.

The ledger holds, per player UUID: accumulated our-scale damage, the game time of their last accepted hit,
and the game time they were last seen in the arena. One `ConcurrentHashMap`; every read is a copy
(`ModelManagerImpl`'s rule).

### 2.6 Conversion, and why it is one multiplication

```java
ourDamage = platformDamage
          × profile.vanillaToBossDamage()
          × (inRecovery ? attack.cost().recoveryVulnerability() : 1F)
```

Two factors and no third. `vanillaToBossDamage` is how a 20-point netherite crit becomes a readable chunk
of a 40 000-point pool; `recoveryVulnerability` is what makes a telegraph worth dodging — the boss is
briefly softer after it commits to an attack. Both enter the one cross-file product in §7, and the
neutral value of each is exactly `1`, so a profile that configures neither is bit-identical to raw
platform damage — the `MotorResponse.NONE` identity argument.

**There is deliberately no armour model, no resistance band, no elemental table and no per-attack
multiplier on the boss's side.** Every one of those is a second multiplier that would have to be in the
cross-file product, and `VehicleSolver`'s own drift note already explains what a second unbounded
multiplier costs. A consumer wanting one writes it in the `BossDamageFilter`, where it is visible and
where it can only reduce.

### 2.7 How a boss dies

`Boss.defeat(@Nullable Player credit)`, on the boss's own thread, ending with:

```java
mob.kill(DamageSource.builder(DamageType.GENERIC_KILL).withCausingEntity(credit).build());
```

**Verified: this bypasses `hurtServer` entirely.** `CraftLivingEntity.kill(DamageSource)` is
`getHandle().setHealth(0f)` (offset **41**) followed by `getHandle().die(craftSource.getHandle())`
(offset **55**), returning at **58**; `CraftLivingEntity.setHealth(0)` has the same shape (offsets
**103–134**: `setHealth(0f)` at **108**, then `die(DamageSources.generic())` at **131**).
So **the kill fires no `EntityDamageEvent`** and the
engine's own listener is not re-entered. The alternative a contributor will reach for first —
`mob.damage(Double.MAX_VALUE)` — goes *through* `hurtServer`, so our own listener zeroes it: a boss that
can never die, with nothing in a log to point at. `BossDefeatTest.theKillIsNotAHit` is the assertion that
stops it being "fixed" back.

What that buys: the whole vanilla death pipeline — `EntityDeathEvent`, the loot table, the XP, the death
animation and sound, the advancement triggers. And the credit is already right, because
`resolvePlayerResponsibleForDamage` ran on **every zeroed hit** (offset **343**, reached because
`actuallyHurt` returned true for a zero amount). `credit` defaults to `topDamager()` when the caller
passes `null`.

A consumer that wants no drops cancels `EntityDeathEvent` or clears the loot table; a consumer that wants
drops cannot synthesise them. That asymmetry is why there is one answer here rather than a profile switch.

### 2.8 The published value

```java
public record BossState(
        double totalPool,            // 0 until sealed; see §3.3
        double damageTaken,          // monotonically non-decreasing, for the boss's whole life
        boolean poolSealed,
        int rosterAtSeal,
        int level,
        @NotNull String phaseId,
        @NotNull String activeAttackId,   // "" when idle
        long busyUntilGameTime,
        long engagedAtGameTime,
        boolean paused
) {
    public double remaining()          { return Math.max(0.0D, this.totalPool - this.damageTaken); }
    public double remainingFraction()  { return this.poolSealed ? remaining() / this.totalPool : 1.0D; }
    public boolean isSpent()           { return this.poolSealed && this.damageTaken >= this.totalPool; }
}
```

**`damageTaken` is stored and `remaining` is derived, and that one choice is what makes §3 provable.**
Store the remaining and every pool recompute has to decide what happens to it; store the damage and a
recompute cannot heal the boss, cannot undo what the players achieved, and cannot be gamed by a joiner.
Same decision as "heat is a fraction, not a temperature": pick the representation that makes the bad
state unrepresentable.

**There is no healing anywhere in this design**, and that is load-bearing twice: it is what makes
`damageTaken` monotonic, and monotonicity is what makes a phase boundary crossable at most once (§3.5).
A consumer that wants a healing boss gets a second boss.

---

## 3. Scaling

### 3.1 The law

```
total        = basePool × levelFactor(level) × rosterFactor(roster)
levelFactor  = 1 + levelHealthGrowth  × (level  − 1)
rosterFactor = 1 + playerHealthGrowth × (roster − 1) ^ playerHealthExponent
```

One method, `BossProfile.poolFor(int level, int roster)`, read by exactly the one site that computes the
pool — the `VehicleProfile.turnRateDegreesPerTick(speed, drifting)` precedent, where the method exists
precisely so two readers cannot disagree.

**Linear in level**, because a designer asked for *"un nivel establecido"* and expects "level 10 is ten
times the fight". A power law in level needs a table to reason about.

**A power law in the roster**, because party *damage* is linear in the roster: `n` players deal about `n`
times the damage, so a pool linear in `n` keeps the fight the same length at every party size, which is
what *"escalara con base a los jugadores"* means. The exponent is the dial for the question linearity
cannot express — below 1 a big party kills faster (a reward for organising), above 1 slower. Default
**1.0**, the neutral reading.

**`(roster − 1)` and not `roster`**, so a solo fight is exactly `basePool × levelFactor` — the designer's
own number, unmultiplied. A law that reads `roster` makes the single-player case depend on a coefficient,
which means a designer tuning a solo encounter is tuning two things at once.

### 3.2 The roster is already sampled, and the engine must not sample it again

The arena roster needs every player's position, and on Folia a player's `getLocation()` is only safe from
the thread that owns them — the hazard `AiHost` exists to concentrate. A boss's own step cannot read it.

**`internal.view.ViewerIndex` already holds exactly this.** `ViewerSampler` runs **one repeating task per
player on that player's own scheduler** at `view.yml`'s `sampleIntervalTicks`, publishing an immutable
`ViewerSnapshot(playerId, worldId, x, eyeY, z, lookX, lookY, lookZ, viewDistanceChunks, sampledAtNanos)`
into a `ConcurrentHashMap`; `ModelRuntime.start()` dispatches it **before** the view pass, and `view.yml`
has no off switch (11 keys, none of them an enable flag). The default period is **2 ticks**.

So the boss layer **reads the existing index** and builds no sampler. That is zero new tasks, a roster at
most 100 ms stale, and it deletes the `rosterSampleIntervalTicks` key this design would otherwise have
needed — a second period would be the same sentence twice.

`ViewerIndex.viewers()` is an **unmodifiable view of a `ConcurrentHashMap`, deliberately not a copy** —
its own javadoc says why, and the reason transfers: the culler walks it once per pass and a copy would be
an allocation proportional to the player count. Walking it from the boss's own step is therefore legal
from any thread and weakly consistent, which is exactly the right guarantee for a count: a player who
joined during the walk is in the next step's count, and nothing anywhere depends on the two agreeing.

Two consequences, stated rather than discovered:

- The position is the **eye**, 1.62 blocks above the feet, because that is what the index publishes.
  Re-deriving the feet would be a second definition of where a player is, and the arena test is a sphere
  or a box measured in tens of blocks. The arena shape's documentation says "measured from the eye".
- A player whose sampler has not yet published — the first two ticks after joining — is not in the
  roster. Inside `rosterGraceTicks` (100) that cannot matter; after the seal the roster only drives
  `IGNORED_OUTSIDE_ARENA`, where two ticks of lag is indistinguishable from network jitter.

### 3.3 Mid-fight: two writes, both inside the grace window, and then never again

The owner named the failure: *"un boss cuya vida sube cuando alguien entra es un boss que no se puede
matar por desgaste."* Three candidate laws:

1. *Recompute the total and keep the fraction.* A joiner raises the total and the boss's remaining rises
   with it. Attrition is impossible. **Refused.**
2. *Recompute the total and keep the absolute remaining.* Attrition survives, but the displayed fraction
   **falls** when somebody turns up — the boss looks closer to death because reinforcements arrived.
   Refused for being a lie on the bar.
3. *Seal the total.* Chosen.

**The sealed law:**

- `engage()` computes the pool from `(level, rosterNow)` and publishes it, so the bar is honest from the
  first tick.
- For `rosterGraceTicks` after that the boss is **engaging**: the step tracks the **high-water** roster
  count seen in the window. A player who entered and left still counts, because they were there while the
  pool was being decided.
- Exactly one step — the first with `gameTime >= engagedAt + rosterGraceTicks` — recomputes the pool from
  the high-water count, **raises `totalPool` only** (never lowers; a leaver cannot shrink it), and sets
  `poolSealed`.
- After the seal, `totalPool` is never written again by anything, for the life of the boss. Joining,
  leaving, dying, disconnecting, a configuration reload and a phase change all change nothing about it.

That is **two call sites**, both in `BossStepper`, the second gated on `!poolSealed`. The proof obligation
is one test: drive 10 000 steps with players joining and leaving at random and assert `totalPool` is
bit-identical to its value on the sealing step. And because `remaining` is *derived* from `damageTaken`
(§2.8), the grace-window raise cannot give the boss back a single point of damage the players already
dealt — it only moves the finish line, before the race has meaningfully started.

The cost, stated: a fight that starts solo and ends with ten players was scaled for one. The grace window
is the whole of the engine's answer, and five seconds is the shipped default because it is longer than a
party's spread entering a door and shorter than any phase.

### 3.4 Level

`BossBinder.bind(..., int level)`. The engine validates `1 <= level <= maxLevel` and does nothing else
with it: it is one factor in `poolFor` and one component of `BossState`. It is **not** a multiplier on
damage, speed, attack rate or anything else, and that is enforced by where the value is read — `level`
appears on exactly two lines of the engine, `poolFor`'s and `BossState`'s. A consumer wanting a level to
mean more than health builds two profiles, which is the `TerrainDefaults` argument: a server-wide reading
of what a level means would apply to every consumer's boss at once.

### 3.5 Phases

```java
public record BossPhase(
        @NotNull String id,
        float entersAtOrBelowFraction,   // the first phase is exactly 1.0F
        @NotNull List<BossAttack> attacks,
        @NotNull String idleAnimation
) {}
```

Ordered, strictly descending, the first exactly `1.0F`, all in `(0, 1]`. The active phase is the last one
whose threshold is at or above `remainingFraction()`.

**No hysteresis key, and that is a proof.** `damageTaken` only increases and `totalPool` is sealed, so
`remainingFraction()` only decreases, so each boundary is crossed at most once in a fight. An attack whose
`poolFraction` cost damages the boss also only increases `damageTaken`. A healing boss would break this,
which is the second reason there is no healing.

A phase change fires `BossListener.onPhase(old, new)` on the boss's thread and calls `stopAnimation` on
the outgoing idle clip and `playAnimation` on the incoming one. It does **not** interrupt a running
attack: the attack's own `recoveryTicks` finishes first, because a telegraph that was shown has to be
honoured or a player who dodged it is punished for reading it correctly.

---

## 4. Attacks, projectiles and summons

### 4.1 An attack is a value, not a subclass

```java
public record BossAttack(
        @NotNull String id,
        @NotNull AttackTrigger trigger,
        @NotNull Telegraph telegraph,
        @NotNull String animationName,       // "" for none; see §4.3
        @NotNull AttackEffect effect,
        long cooldownTicks,
        @NotNull AttackCost cost
) {}

public record Telegraph(long windUpTicks, boolean interruptible) {}

public record AttackCost(
        long recoveryTicks,
        float poolFraction,                  // what this move costs the boss, 0 = free
        float recoveryVulnerability          // 1 = no extra damage during recovery
) {}
```

The owner's six parts in one immutable, validated value, built against `BossBounds` and re-validated at
bind through `requireWithin(bounds)` — the `AiPlan` precedent, for the same reason: a profile is built
once and may be bound much later, after a reload that tightened something.

### 4.1b The rest of the vocabulary

```java
/** Whether an attack wants to start now. A pure test, called once per step per attack. */
@FunctionalInterface
public interface AttackTrigger {
    boolean armed(@NotNull AttackContext context);

    /** Identity: always armed. Compared by identity nowhere; a fresh `c -> true` means the same. */
    AttackTrigger ALWAYS = context -> true;

    static @NotNull AttackTrigger nearestWithin(double blocks);
    static @NotNull AttackTrigger nearestBeyond(double blocks);
    static @NotNull AttackTrigger combatantsAtLeast(int count);
    static @NotNull AttackTrigger belowFraction(float remainingFraction);
    static @NotNull AttackTrigger allOf(@NotNull AttackTrigger... triggers);
    static @NotNull AttackTrigger anyOf(@NotNull AttackTrigger... triggers);
}

/** What an attack does when its telegraph has elapsed. */
@FunctionalInterface
public interface AttackEffect {
    void apply(@NotNull AttackContext context);

    /** The identity. A reference comparison against it is how "this attack does nothing" is asked. */
    AttackEffect NONE = context -> { };

    /** The two the engine ships, because they are the two a consumer cannot write (§4.4, §4.5). */
    static @NotNull AttackEffect launch(@NotNull BossProjectile projectile);
    static @NotNull AttackEffect summon(@NotNull BossSummon summon);
}

/**
 * Everything a trigger or an effect body may touch, and the thread it may touch it from.
 *
 * <p>Handed to a body running on the thread that owns the creature, valid for that call only —
 * {@link AiContext}'s rule, restated because it is the same rule and getting it wrong looks the same.
 */
public interface AttackContext {
    @NotNull Boss boss();
    @NotNull BossState state();
    long gameTime();
    @NotNull AiPoint position();

    /** The combatants this step found, read ONCE per step. Reuses {@link AiScan} rather than
     *  inventing a second vocabulary for "and this is how far the look actually reached". */
    @NotNull AiScan<Player> combatants();
    @NotNull Optional<Player> nearestCombatant();

    /** Through the model's {@link AnimationCue}; a no-op for an unknown name. */
    boolean playAnimation(@NotNull String animationName);

    boolean launch(@NotNull BossProjectile projectile);
    int summon(@NotNull BossSummon summon);

    /** Outward damage. The engine applies it, so a consumer never calls {@code Player#damage}
     *  from a body and never has to decide which thread that is legal on. */
    boolean strike(@NotNull Player target, double amount);
}

/**
 * Where the fight is. Evaluated by the engine against the viewer index (§3.2).
 *
 * <p>The test takes loose coordinates rather than a {@link Location} on purpose: a location carries a
 * world reference, and the whole reason this reads the index is that a player's world and position are
 * only safe to read from the thread that owns them. What the index publishes is a world <em>id</em> and
 * three doubles, and the shape is handed exactly those — so a custom shape is structurally incapable of
 * reaching for a platform object, which is the one thing a {@code Predicate<Location>} could not promise.
 */
public interface ArenaShape {   // not sealed: the permitted implementations would have to be named
                                // here, and the custom form's cannot be. The factories' own
                                // implementations are package-private records in api.boss.

    /** Pure arithmetic over values already read out of the index. */
    @FunctionalInterface
    interface PointTest {
        boolean contains(@NotNull UUID worldId, double x, double eyeY, double z);
    }

    boolean contains(@NotNull UUID worldId, double x, double eyeY, double z);

    static @NotNull ArenaShape sphere(@NotNull Location centre, double radiusBlocks);
    static @NotNull ArenaShape box(@NotNull Location corner, @NotNull Location opposite);
    static @NotNull ArenaShape custom(@NotNull PointTest test);
}

/** What the consumer is told, all on the boss's own thread. Every method defaults to nothing. */
public interface BossListener {
    default void onEngage(@NotNull Boss boss) {}
    default void onPoolSealed(@NotNull Boss boss, double totalPool, int roster) {}
    default void onTelegraph(@NotNull Boss boss, @NotNull BossAttack attack) {}
    default void onAttack(@NotNull Boss boss, @NotNull BossAttack attack) {}
    default void onPhase(@NotNull Boss boss, @NotNull BossPhase from, @NotNull BossPhase to) {}
    default void onHit(@NotNull Boss boss, @NotNull HitAttribution hit, @NotNull DamageVerdict verdict) {}
    default void onPause(@NotNull Boss boss, @NotNull PauseReason reason, boolean paused) {}
    default void onDefeat(@NotNull Boss boss, @Nullable Player credit) {}
}

/** Who landed a hit and what it was worth, as one immutable value. */
public record HitAttribution(
        @Nullable Player causingPlayer,      // null when unattributed
        @Nullable Entity directEntity,       // the arrow, when indirect
        boolean indirect,
        @NotNull DamageType damageType,
        double platformDamage,
        double bossDamage                    // 0 for every IGNORED_* verdict
) {}
```

Two notes on that surface:

- **`strike` exists so no body ever calls `Player#damage`.** A consumer lambda that damaged a player
  directly would be writing to another region's entity whenever the scan had reached across a boundary —
  the exact defect navicraft's `MammalAttackBehaviour` was repaired for, and which its own javadoc now
  records ("Not `Bukkit.getPlayer(uuid)`, and this is the same bug twice"). Routing it through the
  context lets the engine do the one check that matters once.
- **`onHit` fires for every verdict, including the ignored ones.** A consumer debugging "why does hitting
  it do nothing" needs the `IGNORED_OUTSIDE_ARENA`, and a verdict that is only visible in a log is a
  verdict nobody sees.

### 4.2 The step, and the order inside it

One repeating task per boss, on the **boss's own entity scheduler**, at `boss.yml`'s `stepPeriodTicks`.
The entity scheduler and not the region scheduler, and not the global one: the project's hard invariant,
and here it also means the task dies with the creature and always runs on the thread that owns it.

```
1.  paused?                        → return.   (§5, and this is the first line)
2.  read the configuration snapshot ONCE
3.  read the roster ONCE from the viewer index  → one immutable AttackContext
4.  seal the pool, if the grace window just closed
5.  gameTime < busyUntil?          → return.   (one attack at a time, by construction)
6.  resolve the phase
7.  walk the phase's attacks in declaration order; for the first whose cooldown has
    elapsed and whose trigger is armed:
       publish activeAttackId, busyUntil = now + windUp + recovery
       fire BossListener.onTelegraph
       play the animation
8.  a telegraph that has elapsed this step: run the effect, fire onAttack
9.  publish the new BossState
```

Four of those are load-bearing and each fails silently if got wrong:

1. **The pause is the first line**, so the clock is not read, the roster is not read and no trigger is
   evaluated. A cooldown therefore does not advance while paused — by the absence of a term, not by a
   frozen clock, which is `holdStill`'s own discipline.
2. **The snapshot and the roster are each read once per step.** The reason is stated twice already in
   this repository: a step that reads configuration twice can straddle a reload and mix generations, and
   a step that reads the roster twice lets a player's sampler land between two stages so the trigger and
   the effect disagree about who is present.
3. **One attack at a time is an early return, not a check inside each attack.** So a second attack is
   *unreachable* rather than refused, which is what stops a future contributor adding a "channelled"
   attack that forgets to set `busyUntil`.
4. **`busyUntil` covers the wind-up *and* the recovery**, so an attack cannot be started while the
   previous one's recovery is the thing making the boss vulnerable. Covering only the wind-up would make
   `recoveryVulnerability` unreachable in practice.

### 4.3 The animation seam — the narrowest interface, and it is deliberately small

Another agent is designing the YAML animation framework in parallel; **nothing of theirs has landed in
this tree** (`git status` shows no new files, `docs/` holds only `guia/` and `plane-rig-draft.yml`). So
this design defines the narrowest interface it needs and names what it would ask of them.

```java
package pandastic.studio.models.api.boss;

/** What plays a named animation on a boss, so an attack need not know how. */
public interface AnimationCue {

    /** No answer. The platform cue returns this, because nothing today can answer it. */
    long UNKNOWN_LENGTH = -1L;

    /** @return whether anything was played; {@code false} means the model does not know the name */
    boolean play(@NotNull Model model, @NotNull String animationName);

    /** @return how many ticks the clip occupies, or {@link #UNKNOWN_LENGTH} */
    default long lengthTicks(@NotNull Model model, @NotNull String animationName) {
        return UNKNOWN_LENGTH;
    }

    /** {@link Model#playAnimationOnce(String)} and no length. The default. */
    AnimationCue PLATFORM = /* … */;
}
```

Two decisions:

- **An attack names an animation with a `String`.** Not an object from the animation framework: a type of
  theirs in `BossAttack`'s signature would couple the two releases, and a string is what
  `Model.getAnimationNames()` already speaks. If they publish a richer handle, a consumer resolves it to a
  name and nothing in `BossAttack` moves.
- **`lengthTicks` is a question, not a promise.** `Model` cannot answer it today — `getAnimationNames()`
  returns names and nothing returns a duration — so `PLATFORM` answers `UNKNOWN_LENGTH` and the engine
  times everything by `windUpTicks + recoveryTicks`. When the framework lands with a length, swapping the
  `AnimationCue` makes the timing follow the clip **with no change to `BossAttack`**, which is the entire
  reason this is a two-method interface instead of a direct `model.playAnimation(...)` call.
  The honest consequence until then: a clip longer than `windUp + recovery` is **cut off** by the next
  attack's own `playAnimation`, and the engine does not know it happened.

**What I would ask the animation agent for**, in order of value:

1. `long lengthTicks(String animationName)` on whatever handle they publish — one method, and it is the
   only thing standing between this and animation-driven timing.
2. A guaranteed **play-once** semantic distinct from looping (`Model.playAnimationOnce` already exists;
   the YAML format needs the same distinction, because an attack clip that loops is a boss stuck
   mid-swing).
3. A way to ask whether a named animation **exists** without playing it, so `BossProfile`'s builder can
   refuse a typo at bind rather than silently never animating — the `AnimationMetadataImpl` lesson, where
   a foreign implementation logs a red warning rather than failing quietly.

Nothing else. In particular the boss layer does **not** want the animation framework to own the attack
timing, the telegraph or the phase: those are the engine's clock and the animation is a presentation of
it.

### 4.4 Projectiles

Both kinds exist because they do not cost the same, and pretending they do is how a server ends up with
sixty-four scheduled tasks nobody chose.

```java
public sealed interface BossProjectile {

    /** A real platform projectile. Costs no task of ours. */
    record Vanilla(@NotNull EntityType type, double speedBlocksPerTick,
                   @NotNull AttackEffect onHit, long maxLifetimeTicks) implements BossProjectile {}

    /** A rigged model on a carrier. Costs one repeating task on the carrier's own scheduler. */
    record Modelled(@NotNull String rigName, @NotNull EntityType carrierType,
                    double speedBlocksPerTick, double hitRadiusBlocks,
                    @NotNull AttackEffect onHit, long maxLifetimeTicks) implements BossProjectile {}
}
```

- **`Vanilla`** is spawned, given a velocity, stamped in its `PersistentDataContainer` with the boss's
  identity (the `IntegratedModelsNamespacedKeys.MODEL_IDENTIFIER` pattern), and forgotten. The platform
  integrates the arc, the collision and the hit; one `ProjectileHitEvent` listener reads the stamp and
  runs `onHit`. The engine holds a count, not a task.
- **`Modelled`** is a `RiggedModel` bound to a carrier, moved by one repeating task on the **carrier's**
  entity scheduler, with its own hit test against the roster. This is the one the owner asked for, and it
  is also the one with a per-projectile bill, which is why §7 gives the two forms separate ceilings an
  order of magnitude apart.

**Spawning is legal inline in the step, and here is why.** `ServerLevel.addEntity` opens with
`AsyncCatcher.catchOp("entity add")` (offset **3**) and the add bottoms out in
`EntityLookup.addEntity` → `checkThread(chunkX, chunkZ, …)` (offset **58**) →
`ServerEntityLookup.checkThread` → `TickThread.ensureTickThread(Level, int, int, String)` (offsets
**0–10**). A projectile is spawned *at the boss*, so the boss's own thread owns that chunk by
construction. No hop, no `submit`, no latency.

**But do not read that check as a safety net, because on the running server it is not one.** Per §0.6,
`TickThread.isTickThreadFor(Level, int, int)` on **Paper** is `return isTickThread();` and **ignores the
coordinates**; only on **Folia** does it resolve region ownership. So a spawn from the wrong region throws
on Folia and passes silently on Paper — which is the worst ordering there is, since the server in front of
us is the permissive one. **The correctness of §4.5's region hop therefore rests entirely on this design
and on review, not on the platform complaining.** It is the same class of mistake the project has already
paid for four times (a predicate that looked like a guard and was not), and it is why
`maxSummonSpreadBlocks` exists at all.

### 4.5 Summons

```java
public record BossSummon(
        @NotNull String rigName,
        @NotNull EntityType type,
        @Nullable AiPlan plan,
        int count,
        double spreadBlocks,
        @NotNull SummonPolicy onBossEnd
) {}

public enum SummonPolicy { DESPAWN, KILL, KEEP }
```

**A summon is a creature with its own `AiPlan`**, and that is the whole point of building this on the AI
layer rather than beside it: the engine does not invent a second behaviour system, and a summoned adds
pack is an `AiPlan` a consumer already knows how to write.

Four decisions:

- **A summon cannot summon.** `BossSummon` carries no attack list and no phases; a summon that needs
  attacks *is* a second boss the consumer binds. So the recursion is unrepresentable rather than bounded,
  and `maxSummonDepth` is a key that **does not exist** — by proof, which is the only kind of absence this
  project accepts.
- **No adapter is a degraded summon, not a refused boss.** `CreatureAi` is an `Optional`
  (`IntegratedModels.getCreatureAi()`), so on a server with no NMS adapter a summon with a plan spawns
  **without** one and logs once through the throttled sink. That is `AiRuntime`'s own documented stance —
  "do not refuse to enable over a missing adapter" — applied one layer up.
- **Spawning away from the boss goes through the region scheduler, and that is not a violation.** The
  project forbids the global and region schedulers for *per-entity* work; a spawn is per-**location**
  work, which is exactly what `RegionScheduler` is for, and `ModelRuntime` already imports it. Inside the
  boss's own chunk the spawn is inline; outside it, `Bukkit.getRegionScheduler().execute(plugin, location,
  …)`, with `maxSummonSpreadBlocks` bounding how far a boss may reach at all.
- **Every engine-created summon and modelled carrier is spawned non-persistent.** `setPersistent(false)`
  means the entity is not written to disk, so a server that stops mid-fight does not come back with a
  herd of orphans — and navicraft already does exactly this for its own mammals
  (`MammalEntity.java:118`). This is the single flag that makes the restart case correct without any
  bookkeeping.

### 4.6 Cleanup — three triggers, and they are not one event

1. **Lifetime.** Every engine-owned projectile and summon carries `maxLifetimeTicks`, checked on its own
   step. Not optional, and the reason is sharper than it looks: **an entity scheduler task does not run
   while its entity is not ticking.** A projectile that leaves the arena and lands in an unloaded chunk
   stops being stepped, so its own lifetime check stops running too — which is why the lifetime has to be
   short enough that this is rare and why `setPersistent(false)` is the thing that actually catches it.
2. **The boss ending.** `Boss.despawn()` walks its own registry and, for each entity, submits the removal
   to **that entity's** scheduler — never the boss's. `EntityLookup` checks the thread on the removal path
   too (`checkThread(Entity, String)`, offsets **0–5** of `ServerEntityLookup`), and a summon that wandered
   two regions away is not the boss's to remove. `SummonPolicy` decides what happens: `DESPAWN` (default,
   the `ModelRuntime.shutdown()` argument — an entity this plugin created and holds a task on must not
   outlive the plugin's classloader), `KILL` (vanilla death, so adds drop loot) or `KEEP` (the consumer's
   problem, and it says so).
3. **The plugin disabling.** `BossRuntime.shutdown()` is reached from `ModelRuntime.shutdown()`, which is
   `onDisable`'s **first statement**. Order: stop every boss stepper → cancel every projectile and carrier
   task → remove the entities → clear the registry. Reverse construction order, the existing rule, and the
   registry is last for the existing reason.

---

## 5. Pausing the AI completely

### 5.1 How it is expressed

```java
/** A named reason a boss is held. Several may be held at once; the boss is paused while any is. */
public record PauseReason(@NotNull String key) {
    public static final PauseReason DIALOG     = new PauseReason("dialog");
    public static final PauseReason TRANSITION = new PauseReason("transition");
    public static final PauseReason ADMIN      = new PauseReason("admin");
}

boolean pause(@NotNull PauseReason reason);     // true if this call began the pause
boolean resume(@NotNull PauseReason reason);    // true if this call ended it
boolean isPaused();
@NotNull Set<PauseReason> pauseReasons();       // a copy
```

**A set of reasons and not a boolean**, because a boolean makes the second `resume` undo the first
`pause`, and the symptom is a boss that starts swinging in the middle of the explanation because a phase
transition happened to finish. The dialog is one reason; a cutscene, an admin freeze and a transition are
others, and the consumer who opened the dialog is not the one who knows about the transition.

A `record` over a `String` rather than an enum, so a consumer can name its own reason without the engine
shipping a constant for every game it will ever host — and counting is by key, so two `PauseReason`s with
one key are one hold.

Published through an `AtomicReference<Set<PauseReason>>` holding an immutable set, not a volatile boolean:
publishing one reason is a read-modify-write of a value about several, which is `BoneHoldHolder`'s own
stated argument for being an `AtomicReference`.

Safe from any thread. The work that must happen on the creature's thread (`setAware`, stopping the
running behaviours) is dispatched there; everything else is immediate — the `AiController.uninstall()`
shape, and for the same reason: the most likely caller is a dialog callback on some other thread.

### 5.2 What a pause does, in order

Four things, and **every one of them is necessary** — the proof in §5.4 fails if any is removed.

1. **`mob.setAware(false)`**, on the creature's own thread. The structural half; fact 4.
2. **The engine's own step returns on its first line.** The attack scheduler, the trigger evaluation and
   the telegraph countdown are *this layer's* task on the boss's entity scheduler, entirely outside
   `serverAiStep`, and `aware` does not touch them.
3. **The engine's intent driver returns on its first line.** Fact 5 — this is the half that stops the boss
   *turning*, and it is the half that cannot exist while the driver belongs to the consumer.
4. **The plan's sensors are paused.** A sensor is an `AiHost.repeat(...)` task on the creature's own
   scheduler, also outside `serverAiStep`, so a paused boss would otherwise keep running box queries and
   writing memories — not *acting*, so not a correctness failure on its own, but it leaves the boss
   resuming with a target it chose while frozen, and it is cost paid during a cutscene for nothing.
   This needs **one line** in an existing method: `AiControllerImpl.runSensor` already opens with
   `if (!this.installed) return;` — the task's own gate — and a second volatile read beside it is the same
   shape. The api addition is `AiController.setSensorsPaused(boolean)` / `areSensorsPaused()`.

### 5.3 What a paused boss still does

Stated here rather than discovered on a server:

- **It falls.** Gravity is `LivingEntity.aiStep`'s `travel`, not `serverAiStep`. A boss paused in mid-air
  comes down. Identical to `Vehicle.holdStill`'s documented decision — "gravity stays the server's".
- **It swims.** The `FloatGoal` is the one goal `serverAiStep` keeps while unaware (offsets **17–48**),
  and that is why the field is worth reading rather than bypassing: a paused boss in water would otherwise
  drown, and a fight that ended because somebody read a dialog is worse than any amount of purity.
- **Its `JumpControl` ticks** (offset **45**). It holds nothing while nothing commands it.
- **It takes damage and the engine ignores it** — `IGNORED_PAUSED`, with the damage still zeroed so the
  vanilla health does not move. The alternative — accepting damage while the players read an explanation —
  is a boss that loses a quarter of its pool to a dialog nobody closed.
- **Its memories do not expire.** `Brain.tick` is the only caller of `forgetOutdatedMemories` (offset
  **1**), which decrements each `ExpirableValue` once per *brain* tick. So a 100-tick memory survives a
  600-tick pause and is 100 ticks old on resume. For a boss that is **right**: the fight resumes where it
  was.
- **Its attack cooldowns do not advance**, because the step returned before reading the clock (§4.2).
  Consistent with the memories, and by the same mechanism — the absence of a term.

### 5.4 The one asymmetry, and the fourth thing a pause does

`AiBehaviourControl` measures a behaviour's run against **game time**, not against a counter:
`Brain.tickEachRunningBehavior` reads `ServerLevel.getGameTime()` (offset **1**) and passes it to
`BehaviorControl.tickOrStop(level, entity, gameTime)` (offset **43**), and the control computes
`running = max(0, gameTime - startedAt)`
(`integrated-models-nms/src/main/java/pandastic/studio/models/nms/AiBehaviourControl.java`, `tickOrStop`).
That was the right decision for its own reason — a creature in an unloaded chunk stops ticking and a
counter would make a five-second behaviour last five seconds of *ticking* — and it means a behaviour
running when the pause began **resumes believing it has been running for the whole pause** and is stopped
on the first tick back, whatever `shouldContinue` says.

So the pause **ends every running behaviour on the way in**, through the api's own `stop` path — which
`AiBehaviour.stop`'s javadoc already promises is "the only place a behaviour can rely on being told it is
finished", explicitly including an uninstall and an activity switch. One new method on an existing
internal seam:

```java
// pandastic.studio.models.internal.nms.BrainInstallation
/** Fires the stop callback of every running behaviour. Owning-thread only. */
void stopRunningBehaviours();
```

implemented in `FoliaBrainInstallation` as `installed.stopAll(level, this.entity)` — a call that method's
`uninstall()` already makes, two lines above `BrainReflection.setBrain`.

**The alternative, refused:** compensating `startedAt` by the pause length. It would have to reach the nms
module, be applied to every control, and would leave a behaviour that was mid-swing resuming mid-swing
against a player who walked away during the dialog — a boss that hits somebody for having read the
explanation.

### 5.5 The proof

Not an assertion. The chain, each link cited:

```
Boss.pause(reason)
  → mob.setAware(false)
      = CraftMob.setAware        → getHandle().aware = false          [CraftMob 0–8]
  → Mob.serverAiStep()           → reads `aware` at 11, ifne 49
                                 → false: FloatGoal + JumpControl, return at 48   [Mob 10–48]
  ⇒ customServerAiStep(ServerLevel) at offset 231 is UNREACHABLE      [Mob 218–235]
  ⇒ Brain.tick(ServerLevel, LivingEntity) is never called             [Goat 18, Villager 22, Warden 19]
  ⇒ startEachNonRunningBehavior and tickEachRunningBehavior are never called
                                                                      [Brain.tick 13, 19]
  ⇒ AiBehaviour.canStart / start / tick / shouldContinue are never reached
                                                                      [AiBehaviourControl.tryStart,
                                                                       .tickOrStop]
```

and, independently:

```
  ⇒ PathNavigation.tick (205), MoveControl.tick (262), LookControl.tick (278) are UNREACHABLE
  ⇒ a path already set is not followed, a move already commanded is not applied,
    a look already commanded is not applied
```

and, because `aware` does **not** cover them, the engine closes the remaining three doors itself:
the step (§5.2.2), the intent driver (§5.2.3, fact 5), the sensors (§5.2.4).

**The point of this shape**: the boss cannot act because the code that would act is **not reached**, not
because a flag was honoured. Nobody has to remember to check a predicate in a new behaviour, a new attack
or a new trigger — the same discipline as *"the hold is the absence of a term"* and *"enforced by where
the value is read"*, which this project has now paid for four times.

**The test plan**, since this document writes no Java:

| Test | Fails when |
| --- | --- |
| `BossPauseTest.aPausedBossIsNotAwake` | the reason set is replaced by a boolean, or the last `resume` does not re-arm |
| `BossPauseTest.aPausedStepReadsNothing` — a counting substitute sampler and clock, N paused steps, assert zero samples, zero clock reads, zero trigger evaluations | the pause check moves below the sample or the clock, which is what makes "cooldowns do not advance" structural |
| `BossPauseTest.aPausedBossDoesNotTurn` — a substitute host recording every rotation write | somebody reinstates a `lookAt` outside the gate |
| `BossPauseTest.aPausedBossHasNoRunningBehaviours` | `stopRunningBehaviours()` is dropped from the pause |
| `BossPauseTest.aPausedBossIgnoresDamageAndStillZeroesIt` | the verdict short-circuits before `setDamage(0)` |

**And one thing this repository cannot test**, which therefore belongs in `StatusSnapshot.KnownGap` **only
until it is seen on a server**: that `aware == false` really does stop `Brain.tick` on a live 26.3 Folia
server. It is pinned by the bytecode above and by nothing executable here, because `Brain` cannot be
constructed in a pure-JVM test. Per the project's own rule — *"a constant may only be added with the code
path that makes it true, and has to be deleted by whatever makes it false"* — the gap is deleted by the
first live confirmation and not by anybody's confidence.

### 5.6 What the engine does *not* do, and why

- **It does not touch `setNoAi` / `setAI(false)`.** `Mob.isNoAi()` gates `isEffectiveAi()` (`Mob` offsets
  **7–11**), which gates `serverAiStep()` from `LivingEntity.aiStep` (offsets **237–264**) — so it would
  work. But `setNoAi` writes a **synched entity data flag** (`DATA_MOB_FLAGS_ID` bit 0,
  `Mob.setNoAi` offsets **17–43**), which means a packet to every viewer on every pause and resume, and a
  flag a third plugin or a command may be reading for its own reasons. `aware` is a plain server-side
  field. Same choice, no wire traffic.
- **It does not uninstall the `AiPlan`.** An uninstall rebuilds the species' own brain
  (`FoliaBrainInstallation.uninstall`) and a resume would have to install again — a brain rebuild per
  dialog, and `AiController`'s own documentation says a controller installs once and uninstalls once.
- **It does not freeze the world clock, cancel the entity's tick or set `Entity#setFrozenTicks`.** Those
  are all either global or visible to the client.

---

## 6. The engine / consumer line

**In one sentence: the engine owns everything whose correctness depends on a thread, a tick or a packet;
the consumer owns everything whose correctness depends on a design decision.**

### 6.1 The engine publishes

| | |
| --- | --- |
| `api.boss` | `Boss`, `BossBinder`, `BossProfile`, `BossBounds`, `BossState`, `BossPhase`, `BossAttack`, `AttackTrigger`, `AttackContext`, `AttackEffect`, `Telegraph`, `AttackCost`, `BossProjectile`, `BossSummon`, `SummonPolicy`, `ArenaShape`, `PauseReason`, `DamageVerdict`, `HitAttribution`, `BossDamageFilter`, `BossListener`, `AnimationCue` |
| behaviour | the damage listener, the pool arithmetic, the ledger, the roster read, the step, the intent driver, the telegraph and recovery clock, projectile and summon ownership and cleanup, the pause, the kill |
| configuration | `boss.yml` and its cross-file checks |
| doors | `IntegratedModels.getBossBinder()` |

`Boss extends Model`, so a consumer holding a mixed collection can tint, scale, glow and animate a boss
without branching on what it is — the appearance vocabulary's standing exception, stated in `Model`'s own
javadoc. `getEntity()` returns the creature, which is honest: unlike a vehicle, a boss's visual **is**
bound to its root.

```java
public interface Boss extends Model {
    @NotNull BossProfile getProfile();
    @NotNull Optional<Mob> getCreature();
    @NotNull Optional<AiController> getAiController();   // empty on a server with no adapter
    @NotNull BossState getState();                       // one volatile read, any thread

    boolean engage();                                    // false if already engaged
    boolean isEngaged();

    @NotNull Set<UUID> getCombatants();                  // a copy
    double damageDealtBy(@NotNull UUID player);
    @NotNull Optional<UUID> topDamager();

    boolean pause(@NotNull PauseReason reason);
    boolean resume(@NotNull PauseReason reason);
    boolean isPaused();
    @NotNull Set<PauseReason> pauseReasons();

    boolean defeat(@Nullable Player credit);             // true if this call spent the boss
}
```

```java
public interface BossBinder {
    /** @throws IllegalArgumentException if the profile does not fit the live bounds, or level is out of range */
    @NotNull CompletableFuture<Boss> bind(
            @NotNull BossProfile profile,
            @NotNull Mob creature,
            int level,
            @NotNull AiPlan plan);

    @NotNull BossBounds getBounds();                     // the live boss.yml
    @NotNull Collection<Boss> live();                    // a copy
    @NotNull Optional<Boss> byCreature(@NotNull UUID creatureId);
}
```

A future and not a `Boss`, for `CreatureAi.install`'s exact reason, stated in that interface's own
javadoc: registering behaviour on a creature is legal only on its own thread, that operation has **no
thread checking at all**, and the layer will not trust a caller to have arranged it. Validation that needs
no creature throws on the calling thread; everything that touches the creature happens on its own.

### 6.2 The consumer owns

- **Summoning.** `/navicraft boss jefe 10` — the command, the permission, the argument parsing, the level,
  and where the boss is placed. The engine ships no command; `BossBinder` takes a creature the consumer
  spawned, exactly as `VehicleBinder` does ("the root's type, lifetime *and* gravity are the caller's").
- **The arena, in substance.** The engine takes an `ArenaShape` — `sphere(Location, radius)`,
  `box(Location, Location)` or `custom(Predicate<Location>)` — and evaluates it itself against the viewer
  index, because the scaling law and `IGNORED_OUTSIDE_ARENA` both need "is this player in the fight" and a
  consumer predicate called per hit would run on a thread it cannot reason about. The engine does **not**
  know what a region plugin is, does not read WorldGuard, and does not own the match.
- **The dialog.** The consumer opens it with `pandastic.studio.core.dialog.api`, calls
  `boss.pause(PauseReason.DIALOG)` before and `boss.resume(PauseReason.DIALOG)` in the dialog's own
  callback. The engine holds **no dialog dependency in api** — and must not: every api dependency is
  `compileOnly` precisely so the published POM carries no `<dependencies>` element at all, and a consumer
  inheriting a dialog coordinate from us would break that property.
- **The boss's `AiPlan`** — behaviours, memories, sensors, activities. Unchanged; that is the existing
  layer and this design adds one method to it.
- **The model**: the `.bbmodel`, the rig, the animation names.
- **The reward split, the loot, the bossbar, the scoreboard, the match state machine, the respawn and who
  may enter.** The combat UI is a parallel agent's; this design publishes the *value* it reads
  (`BossState`, `getCombatants()`, `damageDealtBy`) and performs no presentation beyond the animation it
  already owns the cost of — the `VehicleHud` argument inverted, and inverted deliberately: the engine
  pays for the HUD send, so it owns the HUD's rate key; it does not pay for a bossbar, so it ships none.
- **Every per-boss coefficient**: `basePool`, `levelHealthGrowth`, `playerHealthGrowth`,
  `playerHealthExponent`, `vanillaToBossDamage`, `hitCooldownTicks`, `knockbackResistance`, the phases and
  the attacks. Those live in the **consumer's** own `@Configurable` file — the `VehicleNotifications` /
  `VehicleHudTexts` precedent, which the api module already supports by carrying pandastic-core as
  `compileOnly` **and** `annotationProcessor` — and are bounded by `boss.yml`.

### 6.3 The one thing that moves across the line

**The intent driver.** `07-ia.md` §7 tells every consumer to write it ("otra cosa lo aplica"), and
navicraft did (`MammalEntity.startIntentDriver`). Fact 5 means a boss cannot be proved paused while that
code lives outside this plugin, so `internal.boss.BossIntentDriver` replaces it **for a boss**, and the
`Boss` javadoc says so in the imperative: *a consumer must not run its own intent driver against a boss's
creature.* The engine cannot detect that it does — two writers to one rotation with no rule for which
wins, which is the `VehicleSeats` roll defect in a new place — so it is documented at the one place a
consumer reads, exactly as `CreatureAi`'s own "driving a vehicle with a plan" warning is.

A named follow-up, outside this spec: publishing that driver for **plain** creatures too, so every
consumer stops writing the same forty lines slightly differently. It is a strictly larger change and it
touches a shipped behaviour, so it does not belong in the first boss release.

---

## 7. Configuration — `boss.yml`, the thirteenth file

`internal.config.BossSettings`, generated as `BossConfig`, enumerated by `ConfigFile` as
`BOSS("boss.yml")`. The consumer-side value record is `internal.boss.BossSettings` — the sixth deliberate
name shadow, with the same "not to be confused with its namesake" note the other five carry.

**29 keys**, as `grep -c '@ConfigValue' internal/config/BossSettings.java` counts them. Every one with its
derivation, because a key without one is a number somebody will change at random.

### Pool and scaling

| Key | Default | Derivation |
| --- | --- | --- |
| `maxBasePool` | `1.0E9` | An input-sanity ceiling (category 4), catching a misplaced decimal in a consumer's file. The pool is a `double`; at 1e9 a hit of 1e-6 still moves it, so nothing a player can land is lost to representation. **The base and not the total**: a boss's total is this times a level factor times a roster factor, and nothing bounds that product, because the roster it would have to be taken at cannot be derived. It was called `maxTotalPool` while bounding exactly this, which made every sentence reasoning from it a claim nothing made true. |
| `maxLevel` | `100` | The ceiling on the level a summon may ask for. Without it the cross-file product below is unbounded and no check can exist. |
| `maxLevelHealthGrowth` | `1.0` | At `g = 1, L = 100`, `levelFactor` is 100. Against a 10 000-point base that is 1e6, inside `maxBasePool` with three orders to spare — the shape every growth ceiling here takes, because the product itself is deliberately unbounded. |
| `maxPlayerHealthGrowth` | `2.0` | At 2.0 a ten-player party faces 19× a solo boss, beyond any party's damage scaling. A ceiling nobody can usefully reach is the right shape for a sanity ceiling. |
| `minPlayerHealthExponent` | `0.25` | **A floor, and the only one in the file.** At 0 the roster factor is constant (legal and meaningless); below 0 it *inverts* — a bigger party gets a smaller boss. The floor is where "a bigger party never gets an easier boss" is enforced rather than hoped for. |
| `maxPlayerHealthExponent` | `2.0` | Symmetric sanity ceiling; at 2.0 a ten-player party faces 82× a solo boss. |
| `maxArenaRadiusBlocks` | `128.0` | Eight chunks, the scale of the default simulation distance. Not a cost bound — the roster is read from an index that is maintained whatever this says — but a **correctness** bound: an arena wider than the view distance counts players who cannot see the fight. |
| `rosterGraceTicks` | `100` | Five seconds: longer than a party's spread entering a door, shorter than any meaningful phase, and the **only** window in which the pool can still be decided — which is what makes §3.3's "two writes and then never again" provable. |

### The hit

| Key | Default | Derivation |
| --- | --- | --- |
| `minHitCooldownTicks` | `1` | "Every hit counts", which is what a ten-player fight needs and what vanilla structurally cannot give (fact 3). |
| `maxHitCooldownTicks` | `100` | Five seconds is longer than any weapon's own attack cooldown, so above it a player is hitting a boss that ignores them with nothing to see. |
| `defaultHitCooldownTicks` | `10` | Exactly vanilla's `invulnerableDuration / 2` — the threshold `hurtServer` tests at offsets **137–149** with the default 20 — so a boss that configures nothing feels like a vanilla mob while no longer starving the second attacker. |
| `maxVanillaToBossDamage` | `1000.0` | Enters cross-file check **A**. A netherite axe with Sharpness V and a critical is about 20 platform points; 1000 × 20 = 20 000 against a 1e9 pool ceiling, so a single hit cannot kill any boss a file may describe. |
| `maxRecoveryVulnerability` | `4.0` | It multiplies the conversion, so it enters the same product. At 4× a punished attack costs the boss four times the usual rate; above it the telegraph stops being a window and becomes the whole fight. |

### Attacks

| Key | Default | Derivation |
| --- | --- | --- |
| `maxPhases` | `8` | Bounds the profile. Unlike `ai.yml`'s `maxActivities` this is **not** a cardinality — phases are ours and could be any number — so the ceiling is a judgement and says so. |
| `maxAttacksPerPhase` | `16` | `maxBehavioursPerActivity`'s argument exactly: every attack in the active phase is a trigger evaluation per boss per step. The direct multiplier on the per-step cost. |
| `minAttackCooldownTicks` | `5` | An attack that can start every tick starts again before its own telegraph has been seen; the symptom is a boss that appears to do nothing but flicker. |
| `maxAttackCooldownTicks` | `6000` | Five minutes. An attack rarer than that is one a player will never see, and the consumer meant "never" — which is expressed by leaving it out. |
| `maxTelegraphTicks` | `200` | Ten seconds. The boss is **busy** for the whole telegraph (one attack at a time, §4.2), so this is also the ceiling on how long a boss can be unable to act; longer and it reads as a pause nobody asked for. |
| `maxRecoveryTicks` | `200` | The same argument, the other side of the attack. |
| `maxAttackPoolFractionCost` | `0.25` | At 0.25 four uses of a desperation move kill the boss outright, so above it the attack *is* the fight's clock rather than a move in it. |
| `stepPeriodTicks` | `1` | The telegraph and the recovery are counted in ticks, so a period above one quantises them. The key exists so an operator running forty bosses can halve the bill and knows exactly what it costs: the telegraph's resolution. |

### Projectiles and summons

| Key | Default | Derivation |
| --- | --- | --- |
| `maxLiveModelledProjectilesPerBoss` | `8` | Each is one repeating task on a carrier's entity scheduler **plus** a rendered model. The task count is the bill, and `ai.yml`'s `maxSensors` already names that lever in the same words. |
| `maxLiveVanillaProjectilesPerBoss` | `64` | A vanilla projectile costs no task of ours (§4.4), so the ceiling is an order of magnitude higher. **The asymmetry is the whole reason there are two keys**, and collapsing them is how an operator ends up paying modelled prices for arrows. |
| `maxProjectileLifetimeTicks` | `600` | Thirty seconds. A projectile that has not hit anything by then is in an unloaded chunk or stuck in geometry, and an entity scheduler task **does not run while its entity is not ticking** — so the lifetime is the only thing that can end it and it has to be short enough that an orphan is noticed. |
| `maxLiveSummonsPerBoss` | `16` | Each is a creature, and one with a plan is also an `AiPlan` install with its own sensor tasks. The real bill is the product against `ai.yml`'s `maxSensors`, which no single key says — see the capability line below. |
| `maxSummonSpreadBlocks` | `16.0` | **A correctness key, and the only one in the file.** A summon outside the boss's own chunk is dispatched through the region scheduler for its location; the ceiling bounds how far a boss may reach at all, and 16 is one chunk — the unit a region owns, the granularity `AiHost.ownedRadius` already answers in. |
| `summonSpawnBudgetPerStep` | `4` | `view.yml`'s `spawnBudgetPerViewer` precedent. A wave of sixteen in one tick is sixteen entity adds plus sixteen model binds on one region thread. |

### Faults and the clock

| Key | Default | Derivation |
| --- | --- | --- |
| `faultLogIntervalSeconds` | `5.0` | A consumer-supplied `AttackTrigger`, `AttackEffect`, `BossDamageFilter` or `BossListener` body runs inside the boss's step on a region thread and has exactly the containment problem `AiBehaviour` has. A body that throws throws every step. |
| `faultsBeforeDisable` | `5` | The half that is about the boss rather than the log: a trigger that cannot run is still evaluated every step and nothing below it gets a turn. A success resets the count. |

**Why these two are not `ai.yml`'s.** `InputFaultSink`'s stated reason: the sink's count is *consecutive*,
so two questions sharing a key each reset the other's. A boss's attack effects and a creature's behaviours
are different questions.

### Cross-file checks

Performed by `ConfigMapper`, refusing the **whole** reload rather than letting something throw later —
the all-or-nothing rule, and every message names the file and the key.

- **A. `maxVanillaToBossDamage × maxRecoveryVulnerability × PLAUSIBLE_PLAYER_HIT ≤ maxBasePool`.**
  `PLAUSIBLE_PLAYER_HIT` is an input-sanity figure in `ConfigMapper` (category 4) with its derivation
  written in place — a netherite axe, Sharpness V, critical, about 20 platform points. Catches "one hit
  kills any boss". At the defaults: `1000 × 4 × 20 = 80 000` against `1e9`, which is 0.008% of headroom
  used. The comparison is against the ceiling on the **base**, which is the conservative side rather than a
  weaker check: both growth factors are at least one, so `poolFor(...) ≥ basePool` always, and a hit that
  cannot spend the largest base this file admits cannot spend any total either. While the key was called
  `maxTotalPool` this bullet read as a comparison against the largest pool rather than the smallest.
- **B. `maxTelegraphTicks + maxRecoveryTicks ≤ maxAttackCooldownTicks`.** If the wind-up plus the recovery
  exceed the cooldown, the cooldown is never the binding constraint and the configured number is not the
  number in force. At the defaults: `400 ≤ 6000`.
- **C. `minHitCooldownTicks ≤ defaultHitCooldownTicks ≤ maxHitCooldownTicks`.** The
  `minSensorPeriodTicks`/`maxSensorPeriodTicks` precedent, plus the default inside the range — which
  `ai.yml` has no equivalent of because it has no default.
- **D. `rosterGraceTicks ≥ view.yml`'s `sampleIntervalTicks`.** **The one whose absence would be silent.**
  The grace window has to contain at least one roster sample, or the pool is decided from the count at
  `engage()` and `rosterGraceTicks` is a key nothing reads — configured, documented, and inert. This is
  exactly the shape this project keeps finding (`staleAfterMillis`, `useDefaultActivity`,
  `driftAngleBlendPerTick`), and it is cheap to check once.
- **E. `minPlayerHealthExponent ≤ maxPlayerHealthExponent`** and the symmetric pair for the growths —
  `AiBounds`' own "a set of bounds that cannot admit any plan at all" check.

### The capability line

`BossRuntime.sayWhatABossMayField()`, the **fifth** capability line `start()` says, after the jump and the
flight. Because the figure that matters is a product across two files:
`maxLiveSummonsPerBoss × ai.yml maxSensors` is the worst-case retained-task count one boss can reach
(16 × 4 = **64** at the defaults), and no single key an operator opens says it. It reads
`ConfigMapper`'s own computation, so the line and any refusal cannot describe different servers — the
`sayWhatAVehicleMayJump` rule.

### What stays a literal

Nothing new. The four permitted categories cover everything here: `PauseReason`'s three constants are
**structure** (identity values), `AttackCost`'s neutral `1F` and `0F` are **identity values**,
`PLAUSIBLE_PLAYER_HIT` is **input sanity**, and the one platform fact this design leans on —
vanilla's `invulnerableDuration / 2` threshold — is *not* written down at all, because
`defaultHitCooldownTicks` is a configuration key whose **comment** carries the derivation.

---

## 8. What I would build first

Each step leaves something the owner can see, and each one closes a proof obligation before the next one
depends on it.

1. **`boss.yml`, `BossBounds`, `ConfigMapper` and its five checks.** Nothing moves and nothing renders,
   and every later step validates against it. The project's own order: bounds before behaviour, because a
   profile refused by name is better than one refused by a symptom.
2. **The health half, end to end, with no attacks at all.** `BossBinder.bind`, the damage listener, the
   ledger, the pool, `BossState`, `engage()`, the seal, `defeat()`. **A boss that stands still and can be
   killed by punching it** is the smallest thing that exercises all four platform claims at once: that a
   zeroed event keeps the flash and the knockback, that removing the i-frames makes every hit an event,
   that attribution excludes a cactus, and that `kill(DamageSource)` fires no event our own listener could
   eat. If any of those four is wrong, it is wrong here, with nothing else in the way.
3. **The pause** — immediately after, and **before any attack exists**. Because it is the requirement with
   a hard proof obligation and it is cheapest to prove on a boss that does one thing. Includes the two
   one-line additions to the AI layer (`AiController.setSensorsPaused`,
   `BrainInstallation.stopRunningBehaviours`) and the five tests in §5.5.
4. **`BossIntentDriver`.** Required by step 3's proof, and the thing that closes fact 5.
5. **Attacks**: trigger → telegraph → animation → effect → cooldown → recovery, with `AttackEffect` being
   only a consumer lambda at first. No projectiles and no summons, so the step's four orderings are
   established against the simplest possible effect.
6. **Phases**, which are a band over step 5 and nearly free once the pool is monotonic.
7. **Projectiles** — the vanilla form first (no task, no model, `ProjectileHitEvent`), the modelled form
   second.
8. **Summons** last, because they are the only part that depends on `CreatureAi` being present and
   therefore the only part with a degraded mode to get right.

**Why not scaling first:** the law is three lines of arithmetic. The hard part is *where the pool is
written*, which step 2 settles by shipping `damageTaken` as the stored quantity.

---

## 9. What this refuses, and what is unverified

### Refused outright, with the cost named where a reader meets it

No healing (§2.8, and it is what makes §3.5 free), no enrage timer, no damage-over-time, no shield or
armour layer, no elemental table, no aggro table (the `AiPlan`'s memories **are** the aggro table), no
multi-boss coordination, no arena geometry, no reward split, no bossbar, no loot, no respawn, no
commands.

**No coefficient anywhere is set to a neutral value standing in for any of them** — the `MotorResponse`
overheat lesson restated. A term nobody can find is worse than a term that is absent.

**No `isInert()` predicate anywhere.** Every gate in this design is either a reference comparison against
an identity constant (`AttackEffect.NONE`, `BossProjectile` absent, `PauseReason` set empty) or an early
return. A wholesale predicate computed from a term list has now cost this project four builds
(`driftBankDegrees`, `launchEfficiency`, the `pushRotation` gate, the weightless-root substitution) and
this design does not add a fifth.

### Unverified without a running server or a client

In the order that matters:

1. **That `aware == false` really stops `Brain.tick`.** Pinned by bytecode (§5.5) and by nothing
   executable here, because `Brain` cannot be constructed in a pure-JVM test. First on the list.
2. **That a zeroed `EntityDamageEvent` really produces the hurt flash, the sound and the knockback on a
   live client.** The bytecode says every one of them is downstream of `actuallyHurt` returning true and
   that it returns true for zero (fact 2), but the thing the owner will judge is whether a hit *feels*
   like a hit.
3. **Whether removing the i-frames reads as satisfying or as noise.** `hurtDuration = 10; hurtTime = 10`
   is written on every accepted hit (`hurtServer` offsets **323–333**), so at
   `defaultHitCooldownTicks: 10` the red flash is continuous for a party of ten. If it is noise, the
   remedy is a key the operator already has.
4. Whether the grace window's five seconds matches how a party actually enters an arena.
5. Whether `setPersistent(false)` on a modelled carrier interacts badly with BetterModel's own tracker
   lifetime.
6. Whether a boss paused in water with only the `FloatGoal` running stays afloat, or bobs.
7. The cost of one boss step plus sixteen summons plus eight modelled projectiles on one region thread at
   a realistic player count.
8. **Everything about regions, because the running server cannot test it.** §0.6: on Paper the entity-add
   thread check ignores the chunk coordinates, so the projectile and summon spawn paths will behave
   identically whether or not §4.5's region hop is correct. The only way to exercise it is a Folia server,
   and until somebody runs one, "this design is Folia-correct" is a claim about the code having been
   written against the stricter rule, not an observation. Worth stating in those words because the engine
   advertises `folia-supported: true` and because the project's existing Folia claims were all written
   when the staging server was assumed to be Folia too.

### One stale figure found on the way

`CLAUDE.md` states **353** configuration keys across twelve files. `grep -c '@ConfigValue'
integrated-models-internal/src/main/java/pandastic/studio/models/internal/config/*Settings.java` sums to
**357**:

| File | Declaration | Measured keys | `CLAUDE.md` says |
| --- | --- | --- | --- |
| `physics.yml` | `PhysicsSettings` | 30 | 30 |
| `gait.yml` | `GaitSettings` | 49 | 49 |
| `render.yml` | `RenderSettings` | 8 | 8 |
| `simulation.yml` | `SimulationSettings` | 16 | 16 |
| `diagnostics.yml` | `DiagnosticsSettings` | 3 | 3 |
| `view.yml` | `ViewSettings` | 11 | 11 |
| `binding.yml` | `BindingSettings` | 1 | 1 |
| `ai.yml` | `AiSettings` | 11 | 11 |
| `vehicle.yml` | `VehicleSettings` | **71** | 71 — but the same file's flight bullet says "seven of `vehicle.yml`'s **65**" |
| `menu.yml` | `MenuSettings` | 80 | 80 |
| `command.yml` | `CommandSettings` | 68 | 68 |
| `input.yml` | `InputSettings` | 9 | 9 |
| | | **357** | **353** |

So **every per-file figure in that table is already correct** and only the total is wrong — it was not
re-added when `vehicle.yml` grew, which is also why a second sentence in the same file still says 65.
Not this design's to fix, and deliberately not fixed here: the correction belongs in the commit that adds
`BOSS("boss.yml")` to `ConfigFile`, where the table has to be edited anyway, so the two numbers do not
disagree in the tree for one commit longer than necessary. At that point it reads **thirteen files and
387 keys** (357 + 30), the `vehicle.yml` "65" becomes 71, and the total is derived from the per-file
column rather than carried.
