package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The drift's animation: the lean, the two blends, the entry kick and the flip waypoint.
 *
 * <p>Separate from {@link TerrainSolverTest} rather than appended to it, because it is a different
 * subject with a different shape of assertion. That suite is about <em>targets</em> and uses a snapping
 * blend so an angle equals the ceiling it was scaled from; this one is about <em>time</em> — the whole
 * of a drift's animation is which blend is in force and what two carried floats do over several steps —
 * so every fixture here blends slowly on purpose.
 *
 * <p>The one that cost real understanding is {@link #aDriftScalesTheFractionByTheDriftRate()}. Raising
 * the turn rate alone produces no extra lean at all: the fraction is the yaw rate achieved over the rate
 * a full-input turn would achieve, so a 2x rate hands the solver a fraction of 2, which the clamp eats.
 * The model would corner harder and lean exactly as far as before, which is the failure this whole file
 * exists to pin.
 */
class TerrainDriftTest {

    private static final float EPSILON = 1.0E-5F;

    private static final double GROUND_Y = 64.0D;

    /** Fourteen degrees of ordinary lean, twenty-eight of drift, and two very different blends. */
    private static final TerrainResponse DRIFTING =
            new TerrainResponse(14F, 0F, 0F, 0F, 1, 0.25F, 28F, 0.5F, 0F, 0);

    /** The same, with the entry kick armed: a quarter of the drift lean. */
    private static final TerrainResponse WITH_KICK =
            new TerrainResponse(14F, 0F, 0F, 0F, 1, 0.25F, 20F, 0.5F, 0.25F, 0);

    /**
     * The same again, with a three-tick level waypoint on a flip.
     *
     * <p>Twenty degrees of drift lean rather than the twenty-eight above, because the fixture ceiling is
     * thirty and the api bounds the entry <em>aim</em> — the lean times one plus the overshoot. That is
     * the check, not an inconvenience. Note it is the aim and not the achieved angle: twenty-five is what
     * the solver points at, and running the entry forward on this fixture reaches about 21.4, because a
     * first-order blend cannot catch a target that is already coming back.
     */
    private static final TerrainResponse WITH_FLIP =
            new TerrainResponse(14F, 0F, 0F, 0F, 1, 0.25F, 20F, 0.5F, 0.25F, 3);

    /** A drifting response that also follows a slope, for the one assertion about the pitch. */
    private static final TerrainResponse DRIFTING_ON_A_HILL =
            new TerrainResponse(14F, 24F, 0F, 0F, 1, 0.25F, 28F, 0.5F, 0F, 0);

    /** Snapping, so an assertion is about the target rather than about the blend. */
    private static final TerrainResponse SNAPPING =
            new TerrainResponse(14F, 24F, 0F, 0F, 1, 1F, 28F, 1F, 0F, 0);

    private final TerrainSample sample = new TerrainSample();

    // ------------------------------------------------------------------ the ceiling and the rate

    @Test
    void aDriftScalesTheFractionByTheDriftRate() {
        // A full-input drift turns at twenty degrees a tick — ten times the fixture's multiplier of two —
        // and that has to read as a fraction of ONE against the drift ceiling, not as a fraction of two
        // clamped back down. Dividing by the ordinary rate would give the same 28 here by accident, so
        // the half-rate case below is the one that distinguishes them.
        final VehicleProfile profile = drifter(SNAPPING);
        flat();

        assertAll(
                () -> assertEquals(28F, drifting(profile, 20F, TurnSide.RIGHT).bankDegrees(), EPSILON,
                        "a full-rate drift reaches the whole drift ceiling"),
                () -> assertEquals(14F, drifting(profile, 10F, TurnSide.RIGHT).bankDegrees(), EPSILON,
                        "half the DRIFT rate is half the drift ceiling, not the whole of it"),
                // And the ordinary turn is unchanged, which is what makes the drift a different state
                // rather than a rescaling of the same one.
                () -> assertEquals(14F, turning(profile, 10F).bankDegrees(), EPSILON)
        );
    }

    @Test
    void theDriftLeanGoesIntoTheTurnTheSameWayTheOrdinaryOneDoes() {
        // Convincing over principled: a real sliding kart loads its outside edge, and the requirement
        // asks for the sled leaning "even more". Swinging the model the opposite way from the lean it
        // was already in reads as a crash.
        final VehicleProfile profile = drifter(SNAPPING);
        flat();

        assertAll(
                () -> assertTrue(drifting(profile, 20F, TurnSide.RIGHT).bankDegrees() > 0F),
                () -> assertTrue(drifting(profile, -20F, TurnSide.LEFT).bankDegrees() < 0F),
                () -> assertTrue(drifting(profile, 20F, TurnSide.RIGHT).bankDegrees()
                        > turning(profile, 10F).bankDegrees(),
                        "and further than the ordinary lean, which is the whole requirement")
        );
    }

    @Test
    void aZeroDriftLeanFallsBackToTheOrdinaryCeiling() {
        // The sentence driftBankDegrees's zero means: "lean as it normally would", which leaves a
        // profile with the tighter line and no animation on it. Legal, and the reason isInert has to
        // know about this key.
        final VehicleProfile profile = drifter(
                new TerrainResponse(14F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0));
        flat();

        // A full-rate DRIFT is twenty degrees a tick against a drift rate of twenty, so the fraction is
        // one and the ceiling in force is the ordinary fourteen.
        assertEquals(14F, drifting(profile, 20F, TurnSide.RIGHT).bankDegrees(), EPSILON);
    }

    // ----------------------------------------------------------------------- the two blends

    @Test
    void theBankTakesTheDriftBlendAndThePitchNeverDoes() {
        // A hillside does not get steeper because somebody pressed a key. The two blends are 0.5 and
        // 0.25 here precisely so the pitch would be visibly wrong if it took the drift one.
        final VehicleProfile profile = drifter(DRIFTING_ON_A_HILL);
        // A one-block rise over the probe's own one-block run, which is a grade of exactly one.
        surface(GROUND_Y + 1.0D);

        final TerrainSolver.Motion motion = TerrainSolver.respond(
                TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false);

        assertAll(
                // The drift target is 28; half of it in one step at the drift blend of a half.
                () -> assertEquals(14F, motion.bankDegrees(), EPSILON),
                () -> assertTrue(motion.pitchDegrees() < 0F, "nose up on a grade"),
                // The slope target is -24 at a grade of one, and a QUARTER of it is closed — the
                // ordinary blend. Half of it, which is -12, would be the drift blend leaking across.
                () -> assertEquals(-6F, motion.pitchDegrees(), EPSILON)
        );
    }

    @Test
    void theReleaseStepStillTakesTheDriftBlend() {
        // The || rather than a condition on the current state alone. The step a drift ENDS on is still
        // part of the transition, and taking the ordinary blend for it would make the lean fall away at
        // a rate nothing in the file describes.
        final VehicleProfile profile = drifter(DRIFTING);
        flat();

        // Previously drifting at 28, now not drifting and going straight, so the target is zero.
        final TerrainSolver.Motion released = TerrainSolver.respond(
                new TerrainAttitude(28F, 0F, 0F, 0F), this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE), 1F, false);

        // Half of 28 at the drift blend of 0.5; the ordinary blend of 0.25 would leave 21.
        assertEquals(14F, released.bankDegrees(), EPSILON);
    }

    @Test
    void theSettleOutIsSlowerThanTheSnapInOnceTheDriftIsForgotten() {
        // The asymmetry that sells a drift, and it costs no key: the step that ends a drift takes the
        // drift blend, and every step after it takes the ordinary one.
        final VehicleProfile profile = drifter(DRIFTING);
        flat();

        final TerrainSolver.Motion second = TerrainSolver.respond(
                new TerrainAttitude(14F, 0F, 0F, 0F), this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE),
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE), 1F, false);

        // A quarter of 14 closed, so 10.5 left — against the 7 the drift blend would have left.
        assertEquals(10.5F, second.bankDegrees(), EPSILON);
    }

    // -------------------------------------------------------------------- the entry overshoot

    @Test
    void theEntryKickIsArmedOnTheStepTheDriftStartsOn() {
        // Why an explicit transient exists at all: blendToward is first-order and physically cannot
        // overshoot, so without this an entry reads as "the lean got bigger" rather than as an event.
        final VehicleProfile profile = drifter(WITH_KICK);
        flat();

        final TerrainSolver.Motion engaged = engaging(profile);

        assertAll(
                () -> assertEquals(0.25F, engaged.next().driftOvershoot(), EPSILON),
                // The target is 20 * 1.25 = 25, half of which is closed at the drift blend.
                () -> assertEquals(12.5F, engaged.bankDegrees(), EPSILON)
        );
    }

    @Test
    void theKickDecaysGeometricallyAtTheOrdinaryBlendAndNotTheDriftOne() {
        // The rate is the whole of whether this feature works; see the next test for the measurement.
        // Decaying at the DRIFT blend makes the aim retreat at exactly the speed the roll closes on it,
        // so the two cancel and the kick never arrives.
        final VehicleProfile profile = drifter(WITH_KICK);
        flat();

        TerrainAttitude attitude = engaging(profile).next();
        final float armed = attitude.driftOvershoot();

        attitude = held(profile, attitude).next();
        final float afterOne = attitude.driftOvershoot();
        attitude = held(profile, attitude).next();
        final float afterTwo = attitude.driftOvershoot();

        assertAll(
                () -> assertEquals(0.25F, armed, EPSILON),
                () -> assertEquals(0.1875F, afterOne, EPSILON,
                        "three quarters retained at the ordinary blend of a quarter;"
                                + " half would be the drift blend leaking in"),
                () -> assertEquals(0.140625F, afterTwo, EPSILON)
        );
    }

    @Test
    void theEntryKickCarriesTheRollPastTheDriftCeilingRatherThanJustUpToIt() {
        // The test this file was missing, and the reason the kick was a sixth of a degree in the shipped
        // build: every other assertion here is about one step or about the transient on its own, and the
        // overshoot's whole purpose is a PEAK several ticks in. Entering a drift and running it forward
        // is the only shape of assertion that can see it.
        //
        // Closed form for this fixture — ceiling 20, kick 0.25, drift blend 0.5, ordinary blend 0.25,
        // entered from level: 20 + 10*(0.75^n - 0.5^n) - 20*0.5^n, which peaks at about 21.44 on the
        // fifth tick. With the decay on the drift blend the same fixture peaks at 20.16, i.e. the lean
        // simply arrives and the key does nothing anybody can see.
        final VehicleProfile profile = drifter(WITH_KICK);
        flat();

        TerrainSolver.Motion motion = engaging(profile);
        float peak = motion.bankDegrees();
        for (int step = 0; step < 8; step++) {
            motion = held(profile, motion.next());
            peak = Math.max(peak, motion.bankDegrees());
        }

        final float reached = peak;
        final float settling = motion.bankDegrees();
        assertAll(
                () -> assertTrue(reached > 21F,
                        "the entry must visibly pass the drift ceiling; reached " + reached),
                // And stays inside the product the api validates against the operator's bank ceiling: a
                // first-order blend cannot pass a target that is already decaying.
                () -> assertTrue(reached < 25F,
                        "the aim is the bound, not the achieved angle; reached " + reached),
                // Then settles back onto the ceiling, which is what makes it a kick and not a new lean.
                () -> assertTrue(settling < reached, "it comes back down")
        );
    }

    @Test
    void theKickDecayIsStepSizeIndependent() {
        // The property every rate in this layer has, asserted for the one that is new: a loop that
        // missed a tick produces a vehicle that reacted late, not one at a different angle.
        final VehicleProfile profile = drifter(WITH_KICK);
        flat();

        TerrainAttitude stepped = engaging(profile).next();
        stepped = held(profile, stepped, 1F).next();
        stepped = held(profile, stepped, 1F).next();
        final TerrainAttitude jumped = held(profile, engaging(profile).next(), 2F).next();

        final float twoSteps = stepped.driftOvershoot();
        assertEquals(twoSteps, jumped.driftOvershoot(), EPSILON);
    }

    @Test
    void theKickIsGoneOnTheReleaseStep() {
        final VehicleProfile profile = drifter(WITH_KICK);
        flat();

        final TerrainAttitude drifting = engaging(profile).next();
        final TerrainSolver.Motion released = TerrainSolver.respond(
                drifting, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE), 1F, false);

        assertEquals(0F, released.next().driftOvershoot());
    }

    // ------------------------------------------------------------------------ the flip waypoint

    @Test
    void aFlipArmsTheWaypointAndAimsTheRollAtLevelWhileItRuns() {
        // The animation the requirement asks for separately, and the one a plain blend genuinely cannot
        // produce: 56 degrees of travel sweeps smoothly through level and reads as mush. A flip is
        // re-entering the drift on the other side THROUGH a level waypoint.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude leaned = new TerrainAttitude(20F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F);
        final TerrainSolver.Motion flipped = TerrainSolver.respond(
                leaned, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, -20F, TurnSide.LEFT), 1F, false);

        assertAll(
                () -> assertEquals(3F, flipped.next().driftFlipTicksRemaining(), EPSILON),
                // Blended toward exactly zero, so the model unloads rather than swinging across.
                () -> assertEquals(10F, flipped.bankDegrees(), EPSILON),
                () -> assertEquals(0.25F, flipped.next().driftOvershoot(), EPSILON,
                        "the kick is armed for the new side, not spent on the crossing")
        );
    }

    @Test
    void theWaypointCountsDownByTheMeasuredTicksAndTheKickIsHeldAcrossIt() {
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        TerrainAttitude attitude = new TerrainAttitude(20F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                3F, 0.25F);
        attitude = heldOn(profile, attitude, TurnSide.LEFT, 1F).next();
        final float afterOne = attitude.driftFlipTicksRemaining();
        final float kickAfterOne = attitude.driftOvershoot();

        // A measured step of 1.5 ticks, which is what a loaded server hands this layer.
        attitude = heldOn(profile, attitude, TurnSide.LEFT, 1.5F).next();
        final float afterTwo = attitude.driftFlipTicksRemaining();

        assertAll(
                () -> assertEquals(2F, afterOne, EPSILON),
                () -> assertEquals(0.25F, kickAfterOne, EPSILON, "held, not decayed"),
                () -> assertEquals(0.5F, afterTwo, EPSILON, "1.5 ticks, not one step")
        );
    }

    @Test
    void whenTheWaypointExpiresTheNewSidesLeanArrivesWithTheKickBehindIt() {
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        // The last fraction of a tick of the waypoint, spent.
        final TerrainAttitude expiring = new TerrainAttitude(5F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 0.5F, 0.25F);
        final TerrainSolver.Motion after =
                heldOn(profile, expiring, TurnSide.LEFT, 1F);

        assertAll(
                () -> assertEquals(0F, after.next().driftFlipTicksRemaining()),
                // Target -20 * 1.25 = -25, blended from +5 at a half: (5 + -25) / 2 = -10.
                () -> assertEquals(-10F, after.bankDegrees(), EPSILON),
                () -> assertTrue(after.bankDegrees() < 0F, "committed to the new side")
        );
    }

    @Test
    void aReversalThroughAStepWithNoSideStillArmsTheWaypoint() {
        // What a human reversal actually looks like, and what made this key near-unreachable. Releasing
        // one steering key and pressing the other leaves a step in which neither is down or both are,
        // and either cancels to no side — so the two sides are never adjacent publications and a test on
        // "the published side changed" sees nothing. The model, meanwhile, is still leaning twelve
        // degrees the old way and has exactly the level crossing to do that the waypoint is for.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude unloading = new TerrainAttitude(-12F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 0F, 0F);
        final TerrainSolver.Motion resumed = TerrainSolver.respond(
                unloading, this.sample, profile,
                // The gap step: nobody was drifting last step.
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false);

        assertAll(
                () -> assertEquals(3F, resumed.next().driftFlipTicksRemaining(), EPSILON),
                () -> assertEquals(0.25F, resumed.next().driftOvershoot(), EPSILON),
                // Aimed at level, so it unloads the old side first instead of sweeping across.
                () -> assertEquals(-6F, resumed.bankDegrees(), EPSILON)
        );
    }

    @Test
    void aDriftEnteredFromLevelDoesNotWasteTheWaypoint() {
        // The other half of the geometric test: there is nothing to cross, so the lean commits straight
        // away. A waypoint here would cost three ticks of level at the exact moment the requirement asks
        // for a change of state.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainSolver.Motion engaged = engaging(profile);

        assertAll(
                () -> assertEquals(0F, engaged.next().driftFlipTicksRemaining()),
                () -> assertTrue(engaged.bankDegrees() > 0F, "committed on the first step")
        );
    }

    @Test
    void aDriftEnteredWhileAlreadyLeaningTheSameWayDoesNotArmTheWaypoint() {
        // A vehicle that was turning right and now drifts right has no level to cross, so the waypoint
        // stays out of the way. This is the case the geometric test has to get right in order not to
        // interrupt an ordinary turn tightening into a drift.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude leaning = new TerrainAttitude(10F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 0F, 0F);
        final TerrainSolver.Motion engaged = TerrainSolver.respond(
                leaning, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false);

        assertAll(
                () -> assertEquals(0F, engaged.next().driftFlipTicksRemaining()),
                () -> assertTrue(engaged.bankDegrees() > 10F, "it keeps leaning further in")
        );
    }

    @Test
    void theWaypointArmedGeometricallyCannotReArmItself() {
        // The trap a geometric test invites: the roll is still on the old side for the whole waypoint, so
        // a condition that asked the question again every step would hold the model at level until it
        // got there and the configured duration would mean nothing. The engaging branch is reached only
        // on the step the drift starts, and a step later the previous state carries the new side.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude unloading = new TerrainAttitude(-12F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 0F, 0F);
        final TerrainAttitude armed = TerrainSolver.respond(
                unloading, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false).next();

        final TerrainAttitude second = heldOn(profile, armed, TurnSide.RIGHT, 1F).next();

        assertAll(
                () -> assertEquals(3F, armed.driftFlipTicksRemaining(), EPSILON),
                () -> assertEquals(2F, second.driftFlipTicksRemaining(), EPSILON,
                        "counting down, not re-arming")
        );
    }

    @Test
    void aFlipBackMidWaypointReArmsRatherThanAccumulating() {
        // The model is being asked to cross level again, and the time that takes does not depend on how
        // recently it last did.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude midFlip = new TerrainAttitude(5F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 1F, 0.25F);
        final TerrainSolver.Motion back = TerrainSolver.respond(
                midFlip, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.LEFT),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false);

        assertEquals(3F, back.next().driftFlipTicksRemaining(), EPSILON);
    }

    @Test
    void zeroFlipTicksSweepsStraightAcross() {
        // Which is exactly what an unaided blend does, and exactly what the requirement asks not to
        // have. The key is the animation, so zero is the opt-out and the default is not zero.
        final VehicleProfile profile = drifter(DRIFTING);
        flat();

        final TerrainAttitude leaned = new TerrainAttitude(28F, 0F, 0F, 0F);
        final TerrainSolver.Motion flipped = TerrainSolver.respond(
                leaned, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, -20F, TurnSide.LEFT), 1F, false);

        assertAll(
                () -> assertEquals(0F, flipped.next().driftFlipTicksRemaining()),
                // Straight from +28 toward -28 at a half: zero on the first step and negative after.
                () -> assertEquals(0F, flipped.bankDegrees(), EPSILON)
        );
    }

    @Test
    void aWaypointIsNotLeftArmedOnAReleasedDrift() {
        // A released drift is aiming at level anyway, so a waypoint surviving the release would be a
        // few ticks of a target that is already where it is going — and would then fire on whichever
        // later step the vehicle next drifted.
        final VehicleProfile profile = drifter(WITH_FLIP);
        flat();

        final TerrainAttitude midFlip = new TerrainAttitude(5F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 2F, 0.25F);
        final TerrainSolver.Motion released = TerrainSolver.respond(
                midFlip, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.LEFT),
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE), 1F, false);

        assertAll(
                () -> assertEquals(0F, released.next().driftFlipTicksRemaining()),
                () -> assertEquals(0F, released.next().driftOvershoot())
        );
    }

    // -------------------------------------------------------------------------- the edges

    @Test
    void noElapsedTimePreservesBothTransients() {
        final TerrainAttitude carried = new TerrainAttitude(12F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 2F, 0.25F);
        flat();

        final TerrainSolver.Motion motion = TerrainSolver.respond(
                carried, this.sample, drifter(WITH_FLIP),
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT),
                new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT), 0F, false);

        assertAll(
                () -> assertSame(carried, motion.next()),
                () -> assertEquals(2F, motion.next().driftFlipTicksRemaining()),
                () -> assertEquals(0.25F, motion.next().driftOvershoot())
        );
    }

    @Test
    void aStrafingVehiclesDriftChangesTheCeilingAndNotTheDenominator() {
        // Documented rather than refused: there is no drift strafe speed and a strafing vehicle does not
        // yaw, so such a profile's drift is lean-only.
        final VehicleProfile profile = VehicleProfile.builder(VehicleFixtures.VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .strafeSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .controls(ControlScheme.STRAFING)
                .kind(VehicleKind.GROUND)
                .terrain(SNAPPING)
                .build();
        flat();

        // Full side speed to its right, which is a negative strafe, so it leans right.
        final TerrainSolver.Motion motion = TerrainSolver.respond(
                TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(0F, -0.5F, 0F, TurnSide.RIGHT),
                new VehicleState(0F, -0.5F, 0F, TurnSide.RIGHT), 1F, false);

        assertAll(
                () -> assertEquals(28F, motion.bankDegrees(), EPSILON, "the drift ceiling"),
                () -> assertEquals(10F, profile.turnRateDegreesPerTick(), EPSILON)
        );
    }

    @Test
    void anOrdinaryTurnIsUnchangedByTheWholeFeature() {
        // The regression guard: with no drift anywhere in the inputs, every figure is what it was before
        // this existed. The response below is built through the six-argument form, whose drift half is
        // the pass-through identity.
        final VehicleProfile plain = VehicleFixtures.terrainProfile(
                VehicleKind.GROUND, new TerrainResponse(20F, 24F, 0F, 0F, 1, 0.25F));
        flat();

        final TerrainSolver.Motion motion = TerrainSolver.respond(
                new TerrainAttitude(4F, 0F, 0F, 0F), this.sample, plain,
                new VehicleState(0F, 0F, 0F), new VehicleState(0F, 0F, 5F), 1F, false);

        // Target 10 (half the rate, half the ceiling), blended a quarter of the way from 4: 5.5.
        assertAll(
                () -> assertEquals(5.5F, motion.bankDegrees(), EPSILON),
                () -> assertEquals(0F, motion.next().driftFlipTicksRemaining()),
                () -> assertEquals(0F, motion.next().driftOvershoot())
        );
    }

    // -------------------------------------------------------------------------- helpers

    /** The fixture profile with a drift multiplier of two, so the drift rate is twenty a tick. */
    private static VehicleProfile drifter(TerrainResponse terrain) {
        return VehicleProfile.builder(VehicleFixtures.VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .kind(VehicleKind.GROUND)
                .terrain(terrain)
                .build();
    }

    private void flat() {
        surface(GROUND_Y);
    }

    private void surface(double aheadY) {
        this.sample.set(GROUND_Y, GROUND_Y, true, aheadY);
    }

    /** One step turning at {@code yawRate} and not drifting. */
    private TerrainSolver.Motion turning(VehicleProfile profile, float yawRate) {
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F), new VehicleState(0.5F, 0F, yawRate), 1F, false);
    }

    /** One step turning at {@code yawRate} with the drift already established on {@code side}. */
    private TerrainSolver.Motion drifting(VehicleProfile profile, float yawRate, TurnSide side) {
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, side),
                new VehicleState(0.5F, 0F, yawRate, side), 1F, false);
    }

    /** The step a drift starts on: not drifting before, drifting right now, from level. */
    private TerrainSolver.Motion engaging(VehicleProfile profile) {
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE),
                new VehicleState(0.5F, 0F, 20F, TurnSide.RIGHT), 1F, false);
    }

    /** A step of a drift already under way, continuing from {@code attitude}. */
    private TerrainSolver.Motion held(VehicleProfile profile, TerrainAttitude attitude) {
        return held(profile, attitude, 1F);
    }

    private TerrainSolver.Motion held(VehicleProfile profile, TerrainAttitude attitude, float ticks) {
        return heldOn(profile, attitude, TurnSide.RIGHT, ticks);
    }

    private TerrainSolver.Motion heldOn(
            VehicleProfile profile,
            TerrainAttitude attitude,
            TurnSide side,
            float ticks
    ) {
        final float yaw = side.sign() * 20F * ticks;
        return TerrainSolver.respond(attitude, this.sample, profile,
                new VehicleState(0.5F, 0F, 0F, side),
                new VehicleState(0.5F, 0F, yaw, side), ticks, false);
    }

}
