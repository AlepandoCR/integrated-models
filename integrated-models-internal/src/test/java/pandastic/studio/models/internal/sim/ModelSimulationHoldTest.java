package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.AxisLimits;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.Rig;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A consumer holding a bone, through the whole step: the emission gate, the suspension and the release.
 *
 * <h2>The rig is a sled, because the sled is what found the defect</h2>
 * {@code body} is the chassis, {@code gas} is the throttle pedal — <strong>structural</strong>, no
 * physics, no clip, nothing that would ever mark it dirty — and {@code yoke} is the steering column, a
 * spring, which is why its suspension and its release are real rather than hypothetical. A consumer could
 * tint all three and turn none of them, which is the gap this seam closes.
 */
class ModelSimulationHoldTest {

    private static final int SIMULATION_HZ = 60;
    private static final long PERIOD_NANOS = 1_000_000_000L / SIMULATION_HZ;

    /** 60 Hz against 20 Hz: one emission every third step, which is what the counts below assume. */
    private static final int STEPS_PER_EMISSION = 3;

    private static final int BODY = 0;
    private static final int GAS = 1;
    private static final int YOKE = 2;

    private static final float TWELVE_DEGREES = (float) Math.toRadians(12D);
    private static final float THIRTY_DEGREES = (float) Math.toRadians(30D);

    /**
     * How near the held angle a released bone has to resume.
     *
     * <p>A band rather than a tolerance: the fixture yoke's own decay is about a fifth of its angle per
     * emission interval, and the exact figure is the integrator's business. What is being pinned is that
     * a released bone is still near where the hand left it and heading for rest — a snap lands at zero
     * and a kick lands past it, on the far side.
     */
    private static final float RESUMED_AT_LEAST = TWELVE_DEGREES / 2F;

    private final FakeClock clock = new FakeClock();
    private final RecordingPoseSink sink = new RecordingPoseSink();
    private final BoneHoldHolder holds = new BoneHoldHolder();
    private final DriverHolder driver = new DriverHolder();

    private static Rig sled() {
        return SimFixtures.rig("sled", "sled")
                .root("body")
                .bone("gas", "body", null)
                .bone("yoke", "body", PhysicsProfile
                        .builder(PhysicsKind.SPRING, SimFixtures.PROFILE_BOUNDS, SimFixtures.PROFILE_DEFAULTS)
                        .stiffness(0.26F)
                        .damping(0.07F)
                        .gravity(0F)
                        .mass(1.4F)
                        .wind(0.5F)
                        .reach(0F, 1F, 0F)
                        .limits(AxisLimits.ofDegrees(-6F, 6F, -30F, 30F, -5F, 5F))
                        .build())
                .build();
    }

    private ModelSimulation simulation() {
        return simulation(SimulationSettingsSource.fixed(
                SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20)));
    }

    private ModelSimulation simulation(SimulationSettingsSource settings) {
        return new ModelSimulation(sled(), settings, this.sink, this.driver, null, this.holds);
    }

    private void tick(ModelSimulation simulation, int times) {
        for (int iteration = 0; iteration < times; iteration++) {
            this.clock.advanceNanos(PERIOD_NANOS);
            simulation.step(this.clock.nanoTime());
        }
    }

    /**
     * Ticks with an owner that keeps changing direction, so the spring never settles.
     *
     * <p>A constant driver is not enough: the wind term is constant too, so the yoke reaches its pitch
     * limit and stops — at rest, with a visibly deflected bone. Alternating the yaw rate keeps the
     * spring genuinely in motion, which is what the suspension has to be proven against.
     */
    private void tickDriven(ModelSimulation simulation, int times) {
        for (int iteration = 0; iteration < times; iteration++) {
            final float sign = (iteration & 2) == 0 ? 1F : -1F;
            this.driver.publish(new PhysicsDriver(0.6F * sign, 0.1F, 0F, 0.8F * sign));
            tick(simulation, 1);
        }
    }

    private Pose emitted() {
        return this.sink.last().pose();
    }

    // ------------------------------------------------------------------ the emission gate

    @Test
    void aHeldStructuralBoneIsEmittedAtAllAndThenGoesQuietAgain() {
        // THE defect. gas carries no physics and no clip, so both layers of the rest test are settled
        // from the first step: the simulation emits its settling pose once and then returns before the
        // sink is ever called again. A commanded angle on such a bone would be computed every step and
        // never put on the wire — "the throttle changes colour but never moves".
        final ModelSimulation simulation = simulation();
        tick(simulation, 12);
        final int settled = this.sink.count();
        assertAll(
                () -> assertEquals(1, settled, "a settled rig emits once and then nothing"),
                () -> assertTrue(simulation.isAtRest()));

        this.holds.hold(GAS, 12F, 0F, 0F);
        tick(simulation, STEPS_PER_EMISSION);

        assertAll(
                () -> assertEquals(settled + 1, this.sink.count(),
                        "the hold has to wake the emission gate, or it is computed and discarded"),
                () -> assertEquals(TWELVE_DEGREES, emitted().pitch(GAS), 1.0E-6F));

        // And then stops: one emission per change, not a stream.
        tick(simulation, 30);
        assertAll(
                () -> assertEquals(settled + 1, this.sink.count(),
                        "a hold that is not moving costs nothing after the update that applied it"),
                () -> assertTrue(simulation.isAtRest()));

        assertTrue(this.holds.release(GAS));
        tick(simulation, STEPS_PER_EMISSION);

        assertAll(
                () -> assertEquals(settled + 2, this.sink.count(), "the release has to be emitted too"),
                () -> assertEquals(0F, emitted().pitch(GAS),
                        "a structural bone has no spring to return it, so it returns to its rest pose"));

        tick(simulation, 30);
        assertEquals(settled + 2, this.sink.count(), "and then goes quiet again");
    }

    @Test
    void pushingTheSameCommandedAngleEveryStepEmitsOnce() {
        // The shape of every real controller: it integrates an angle and pushes its current value every
        // control tick rather than tracking whether it changed. If an unchanged hold republished, a
        // stationary sled would pay a full rig emission twenty times a second forever.
        final ModelSimulation simulation = simulation();
        tick(simulation, 3);
        final int settled = this.sink.count();

        for (int iteration = 0; iteration < 60; iteration++) {
            this.holds.hold(GAS, 12F, 0F, 0F);
            tick(simulation, 1);
        }

        assertEquals(settled + 1, this.sink.count());
    }

    @Test
    void aMovingCommandedAngleEmitsOnEveryCadenceStep() {
        // The other half of the same property: a controller turning the yoke is motion, and motion is
        // exactly what should be emitted.
        final ModelSimulation simulation = simulation();
        tick(simulation, 3);
        final int settled = this.sink.count();

        for (int step = 0; step < 30; step++) {
            this.holds.hold(YOKE, 0F, step * 0.25F, 0F);
            tick(simulation, 1);
        }

        assertEquals(settled + 10, this.sink.count(), "thirty steps at one emission in three");
    }

    @Test
    void holdingZeroIsNotTheSameAsNotHoldingAtAll() {
        // Zero is a legitimate commanded angle — "pin this control at its rest pose and stop it
        // wobbling" — so it has to suspend the physics exactly as any other angle does. A single setter
        // with zero as a sentinel for "released" could not express it.
        final ModelSimulation simulation = simulation();
        tickDriven(simulation, 20);
        assertNotEquals(0F, emitted().pitch(YOKE), "the spring is excited by the owner's movement");

        this.holds.hold(YOKE, 0F, 0F, 0F);
        tickDriven(simulation, 6);

        assertAll(
                () -> assertTrue(this.holds.isHeld(YOKE)),
                () -> assertEquals(0F, emitted().pitch(YOKE),
                        "held at zero means pinned at zero, not left to the spring"),
                () -> assertEquals(0F, emitted().yaw(YOKE)),
                () -> assertEquals(0F, emitted().roll(YOKE)));

        this.holds.release(YOKE);
        tickDriven(simulation, 20);
        assertNotEquals(0F, emitted().pitch(YOKE),
                "and releasing it hands it back to the spring, which the owner is still driving");
    }

    // ------------------------------------------------------------------ the suspension

    @Test
    void aHeldSpringBoneCarriesExactlyTheCommandedAngleAndNothingElse() {
        final ModelSimulation simulation = simulation();
        // Moving owner, so the spring has wind on it for the whole test: if the physics were still
        // running it would add its own offset on top of the command and this would not be exact.
        tickDriven(simulation, 20);

        this.holds.hold(YOKE, 0F, 12F, 0F);
        tickDriven(simulation, 30);

        assertAll(
                () -> assertEquals(TWELVE_DEGREES, emitted().yaw(YOKE), 1.0E-6F,
                        "a hand on the wheel beats the spring"),
                () -> assertEquals(0F, emitted().pitch(YOKE),
                        "the whole bone is suspended, not just the axis the command names"));
    }

    @Test
    void releasingResumesFromTheHeldAngleRatherThanSnapping() {
        final ModelSimulation simulation = simulation();
        this.holds.hold(YOKE, 0F, 12F, 0F);
        tick(simulation, 10);
        assertEquals(TWELVE_DEGREES, emitted().yaw(YOKE), 1.0E-6F);

        this.holds.release(YOKE);
        tick(simulation, 3);

        // Continuous: the angle the hold left the bone at becomes the spring's starting offset, so the
        // first step after the release is a substep's worth of decay rather than a jump to the rest
        // pose. Resuming from the zero the suspended state carried would read as the control snapping
        // back the instant a consumer let go.
        final float resumed = emitted().yaw(YOKE);
        assertAll(
                () -> assertTrue(resumed > RESUMED_AT_LEAST, "got " + resumed),
                () -> assertTrue(resumed < TWELVE_DEGREES,
                        "and it is relaxing toward rest rather than away from it, got " + resumed));

        // Then it settles, because it is an ordinary spring again.
        tick(simulation, 600);
        assertEquals(0F, emitted().yaw(YOKE), 1.0E-3F);
    }

    @Test
    void aReleaseAfterTheModelTurnedUnderTheHoldDoesNotKick() {
        // The one that pins the baseline sync. While a bone is suspended its inherited-rotation baseline
        // still has to advance: frozen, the first substep after the release would apply every degree its
        // ancestors turned during the hold at once. Here the chassis turns thirty degrees while the yoke
        // is held, which is a kick of half a radian if the baseline stood still.
        final ModelSimulation simulation = simulation();
        this.holds.hold(YOKE, 0F, 12F, 0F);
        tick(simulation, 6);

        this.holds.hold(BODY, 0F, 30F, 0F);
        tick(simulation, 30);
        assertEquals(THIRTY_DEGREES, emitted().yaw(BODY), 1.0E-6F, "the ancestor really did turn");

        this.holds.release(YOKE);
        tick(simulation, 3);

        final float resumed = emitted().yaw(YOKE);
        assertTrue(resumed > RESUMED_AT_LEAST,
                "the yoke must resume from where the hand left it, not from where it would have been"
                        + " had it been carried by the whole turn in one substep; got " + resumed);
    }

    @Test
    void aSuspendedBoneDoesNotKeepTheModelAwake() {
        final ModelSimulation simulation = simulation();
        tickDriven(simulation, 20);
        assertFalse(simulation.isAtRest(), "a spring under a changing wind is not at rest");

        this.holds.hold(YOKE, 0F, 12F, 0F);
        tickDriven(simulation, 60);

        assertAll(
                () -> assertTrue(simulation.isAtRest(),
                        "the one simulated bone is held, so nothing is moving however hard the owner is"),
                () -> assertFalse(simulation.hasPendingHold(),
                        "and the emission carrying the command has already gone out"),
                () -> assertEquals(TWELVE_DEGREES, emitted().yaw(YOKE), 1.0E-6F));
    }

    @Test
    void aSuspensionSurvivesTheRebuildAConfigurationReloadCauses() {
        // The reason the suspension is asserted every step rather than on the transition into a hold: a
        // reload replaces the solver, which rebuilds the state, which clears every suspension. A
        // transition-only call would quietly hand a held control back to its spring on the next
        // calibration change.
        final SimFixtures.MutableSource settings = new SimFixtures.MutableSource(
                SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20));
        final ModelSimulation simulation = simulation(settings);
        this.holds.hold(YOKE, 0F, 12F, 0F);
        tickDriven(simulation, 10);

        settings.publish(SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20));
        simulation.rebuild();
        tickDriven(simulation, 30);

        assertEquals(TWELVE_DEGREES, emitted().yaw(YOKE), 1.0E-6F,
                "the held angle and its suspension both have to survive a reload");
    }

    // ------------------------------------------------------------------ composition

    @Test
    void aHoldAddsToWhatAlreadyWroteTheBoneRatherThanReplacingIt() {
        // The head's sampled view is an absolute writer on the same bone, like a gait is. A hold layers
        // on top of it: a consumer tilting a head does not stop it looking where its owner is looking.
        final Rig rig = SimFixtures.rig("doll", "model").root("body").bone("head", "body", null).build();
        final ModelSimulation simulation = new ModelSimulation(
                rig, SimulationSettingsSource.fixed(
                        SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20)),
                this.sink, this.driver, null, this.holds);
        final int head = rig.indexOf("head").orElseThrow();

        this.driver.publishHeadOrientation(0.25F, 0.5F);
        this.holds.hold(head, 0F, 12F, 0F);
        tick(simulation, 3);

        assertEquals(0.25F + TWELVE_DEGREES, emitted().yaw(head), 1.0E-6F);
        assertEquals(0.5F, emitted().pitch(head), 1.0E-6F, "the axis nobody commanded is untouched");
    }

    @Test
    void aBoneNobodyHoldsIsPosedBitForBitAsItWouldBeWithNoHoldsAtAll() {
        // The guarantee the roll established and this has to keep: holding one bone must not perturb
        // another by a single float. Compared as raw bits rather than with a tolerance, because "nearly
        // the same" is a different and much weaker promise.
        final RecordingPoseSink held = new RecordingPoseSink();
        final RecordingPoseSink untouched = new RecordingPoseSink();
        final BoneHoldHolder holding = new BoneHoldHolder();
        final DriverHolder driverA = new DriverHolder();
        final DriverHolder driverB = new DriverHolder();
        final ModelSimulation withHold = new ModelSimulation(
                sled(), SimulationSettingsSource.fixed(
                        SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20)),
                held, driverA, null, holding);
        final ModelSimulation withNone = new ModelSimulation(
                sled(), SimulationSettingsSource.fixed(
                        SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20)),
                untouched, driverB, null, new BoneHoldHolder());

        holding.hold(GAS, 12F, 0F, 0F);
        final PhysicsDriver moving = new PhysicsDriver(0.6F, 0.1F, 0F, 0.4F);
        driverA.publish(moving);
        driverB.publish(moving);
        for (int iteration = 0; iteration < 60; iteration++) {
            this.clock.advanceNanos(PERIOD_NANOS);
            withHold.step(this.clock.nanoTime());
            withNone.step(this.clock.nanoTime());
        }

        final Pose a = held.last().pose();
        final Pose b = untouched.last().pose();
        assertAll(
                () -> assertEquals(held.count(), untouched.count(),
                        "the emission schedule of the unheld bones is unchanged too"),
                () -> assertNotEquals(0F, a.pitch(YOKE), "the comparison has to be over real motion"),
                () -> assertEquals(raw(b.pitch(YOKE)), raw(a.pitch(YOKE))),
                () -> assertEquals(raw(b.yaw(YOKE)), raw(a.yaw(YOKE))),
                () -> assertEquals(raw(b.roll(YOKE)), raw(a.roll(YOKE))),
                () -> assertEquals(raw(b.pitch(BODY)), raw(a.pitch(BODY))),
                () -> assertEquals(raw(b.yaw(BODY)), raw(a.yaw(BODY))),
                () -> assertEquals(raw(b.roll(BODY)), raw(a.roll(BODY))),
                () -> assertEquals(TWELVE_DEGREES, a.pitch(GAS), 1.0E-6F, "and the held bone did move"),
                () -> assertEquals(0F, b.pitch(GAS)));
    }

    private static int raw(float value) {
        return Float.floatToRawIntBits(value);
    }
}
