package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.internal.sim.SimulationLogger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A vehicle's appearance surface, which used to be fourteen inherited no-ops.
 *
 * <h2>What was wrong, and why nothing noticed</h2>
 * {@link Vehicle} extends {@link pandastic.studio.models.api.model.Model} and inherited every one of its
 * setters as an empty default, while the model those setters are about sat behind
 * {@link VehicleImpl#visual()} — which is internal and is deliberately not on the published interface. So
 * {@code vehicle.setScale(2F)} did nothing, said nothing, and had no workaround at all. A no-op cannot
 * fail a test that does not exist, which is why this suite is new rather than changed.
 *
 * <p>Everything here drives the routing rather than a renderer: the model behind the visual records what
 * it was asked for. That is the whole of what this layer owes — the model's own thread discipline and
 * its own liveness gate are {@code RiggedModelImpl}'s, asserted where they live, and duplicating them
 * here would be asserting a second policy that this class deliberately does not have.
 */
class VehicleAppearanceTest {

    private static final float EPSILON = 1.0E-5F;

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final RecordingModel model = new RecordingModel();
    private final RiggedVehicleVisual visual =
            new RiggedVehicleVisual(this.model, SeatLocatorSource.NONE);
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();

    private VehicleImpl vehicle() {
        return vehicle(this.visual);
    }

    private VehicleImpl vehicle(@NotNull VehicleVisual carried) {
        return new VehicleImpl(VehicleFixtures.rig(), VehicleFixtures.profile(), this.host, carried,
                VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                SimulationLogger.DISCARDING, SeatChartSink.NONE, stopped -> {
        });
    }

    // ------------------------------------------------------------------ the routed surface

    @Test
    void setScaleReachesTheModelTheVehicleCarries() {
        // The case the owner named: it did nothing, with no way round it.
        vehicle().setScale(2F);

        assertAll(
                () -> assertEquals(2F, this.model.scale, EPSILON),
                () -> assertEquals(List.of("setScale"), this.model.calls));
    }

    @Test
    void everyOtherRoutedSetterReachesItToo() {
        final Vehicle vehicle = vehicle();

        vehicle.setTint(0x112233);
        vehicle.clearTint();
        vehicle.setGlow(true);
        vehicle.setGlowColor(0x445566);
        vehicle.setGlint(true);
        vehicle.setBrightness(7, 9);
        vehicle.setViewRange(3.5F);
        vehicle.setVisible(false);
        vehicle.setBoneVisible("wheel", false);
        vehicle.setBoneTint("wheel", 0x778899);
        vehicle.clearBoneTint("wheel");
        vehicle.setBoneGlow("wheel", true);

        assertAll(
                () -> assertEquals(List.of("setTint", "clearTint", "setGlow", "setGlowColor",
                                "setGlint", "setBrightness", "setViewRange", "setVisible",
                                "setBoneVisible", "setBoneTint", "clearBoneTint", "setBoneGlow"),
                        this.model.calls),
                () -> assertEquals(0x112233, this.model.tint),
                () -> assertEquals(0x445566, this.model.glowColor),
                () -> assertEquals(7, this.model.blockLight),
                () -> assertEquals(9, this.model.skyLight),
                () -> assertEquals(3.5F, this.model.viewRange, EPSILON),
                () -> assertFalse(this.model.visible),
                () -> assertEquals("wheel", this.model.bone));
    }

    @Test
    void everyRoutedBooleanArrivesWithTheValueTheCallerGave() {
        // The report was "the glow never comes off". On this layer that can only mean one of two things
        // — the call is not routed, or it is routed with the wrong value — and until this test the suite
        // could rule out neither: every double recorded the call name and threw the boolean away, so a
        // setGlow that always sent true passed all 2799 tests green.
        //
        // Asserted in both directions, and the false half is the one that matters. A chain that hard-
        // coded true would pass the true half of a single-direction test, which is how an argument gets
        // dropped without anything noticing.
        final Vehicle vehicle = vehicle();

        vehicle.setGlow(true);
        vehicle.setGlint(true);
        vehicle.setBoneGlow("lamp", true);
        vehicle.setBoneVisible("lamp", true);

        assertAll(
                () -> assertEquals(Boolean.TRUE, this.model.glow),
                () -> assertEquals(Boolean.TRUE, this.model.glint),
                () -> assertEquals(Boolean.TRUE, this.model.boneGlow),
                () -> assertEquals(Boolean.TRUE, this.model.boneVisible));

        vehicle.setGlow(false);
        vehicle.setGlint(false);
        vehicle.setBoneGlow("lamp", false);
        vehicle.setBoneVisible("lamp", false);

        assertAll(
                () -> assertEquals(Boolean.FALSE, this.model.glow,
                        "turning the outline off has to reach the model as off"),
                () -> assertEquals(Boolean.FALSE, this.model.glint),
                () -> assertEquals(Boolean.FALSE, this.model.boneGlow,
                        "and so does turning one control surface's lamp off"),
                () -> assertEquals(Boolean.FALSE, this.model.boneVisible),
                () -> assertEquals("lamp", this.model.bone));
    }

    @Test
    void aBooleanNeverSentIsDistinguishableFromOneSentAsFalse() {
        // The property the three-valued field exists for, and the reason this suite can now answer the
        // owner's question at all: "nobody asked for the glow to come off" and "somebody asked and it
        // was dropped" are different failures with the same symptom, and a primitive boolean defaulting
        // to false cannot tell them apart.
        final Vehicle vehicle = vehicle();

        assertNull(this.model.glow, "no call means no value, not false");

        vehicle.setGlow(false);

        assertEquals(Boolean.FALSE, this.model.glow);
    }

    @Test
    void theAnimationVocabularyIsRoutedAndTheModelsAnswerIsCarriedBack() {
        // A boolean that is always false is indistinguishable from a no-op, so the answer matters as
        // much as the call: the model below says yes to one clip and no to every other name.
        final Vehicle vehicle = vehicle();

        assertAll(
                () -> assertEquals(Set.of("horn"), vehicle.getAnimationNames()),
                () -> assertTrue(vehicle.playAnimation("horn")),
                () -> assertFalse(vehicle.playAnimation("nothing-like-it")),
                () -> assertTrue(vehicle.playAnimationOnce("horn")),
                () -> assertTrue(vehicle.stopAnimation("horn")),
                () -> assertTrue(vehicle.replaceAnimation("horn", "horn")),
                () -> assertFalse(vehicle.replaceAnimation("horn", "nothing-like-it")));
    }

    @Test
    void aRunningVehicleIsStillRecoloured() {
        // Nothing about the routing is gated on the control loop: the liveness decision belongs to the
        // model, which declines on a released one. A started vehicle is asserted anyway because it is
        // the state a consumer will actually be in when it calls this.
        final VehicleImpl vehicle = vehicle();
        assertTrue(vehicle.start(), "the fixture host should allow a start");

        vehicle.setTint(0xABCDEF);

        assertEquals(0xABCDEF, this.model.tint);
    }

    @Test
    void theHeldBoneVocabularyIsRoutedBecauseAVehiclesControlsAreItsBones() {
        // The case the owner reported: the yoke, the throttle and the brake of a sled changed tint and
        // never moved. They are bones of the model this vehicle carries, so the whole vocabulary has to
        // reach it — and unlike setRotation it has no competing writer here, because a hold suspends the
        // bone's own physics and the control step never touches an individual bone.
        final Vehicle vehicle = vehicle();

        assertAll(
                () -> assertTrue(vehicle.holdBoneRotation("yoke", 0F, 12F, 0F)),
                () -> assertEquals("yoke", this.model.bone),
                () -> assertEquals(12F, this.model.heldYaw, EPSILON),
                () -> assertEquals(0F, this.model.heldPitch, EPSILON),
                () -> assertEquals(0F, this.model.heldRoll, EPSILON),
                () -> assertTrue(vehicle.isBoneRotationHeld("yoke")),
                () -> assertTrue(vehicle.releaseBoneRotation("yoke")),
                () -> assertEquals(
                        List.of("holdBoneRotation", "isBoneRotationHeld", "releaseBoneRotation"),
                        this.model.calls));
    }

    @Test
    void releasingEveryHeldBoneIsRoutedAndItsCountCarriedBack() {
        final Vehicle vehicle = vehicle();
        vehicle.holdBoneRotation("gas", 20F, 0F, 0F);

        assertAll(
                () -> assertEquals(1, vehicle.releaseAllBoneRotations()),
                () -> assertEquals(0, vehicle.releaseAllBoneRotations(),
                        "and it is safe on a vehicle holding nothing"));
    }

    @Test
    void aVehicleCarryingNoModelHoldsNothingRatherThanThrowing() {
        final Vehicle vehicle = vehicle(VehicleVisual.NONE);

        assertAll(
                () -> assertFalse(vehicle.holdBoneRotation("yoke", 0F, 12F, 0F)),
                () -> assertFalse(vehicle.releaseBoneRotation("yoke")),
                () -> assertEquals(0, vehicle.releaseAllBoneRotations()),
                () -> assertFalse(vehicle.isBoneRotationHeld("yoke")),
                () -> assertTrue(this.model.calls.isEmpty()));
    }

    // ------------------------------------------------------------------ the ones left inert

    @Test
    void setRotationIsIgnoredBecauseTheControlStepOwnsTheWholeModelRotation() {
        // Routing this one would give the whole-model rotation a second writer: the control step pushes
        // the pitch, heading and bank its terrain response decided, every step it has something new to
        // say, so a consumer's value would last until the next step at most.
        vehicle().setRotation(10F, 20F);

        assertTrue(this.model.calls.isEmpty(),
                "a vehicle must not hand the whole-model rotation to anything but its control step");
    }

    @Test
    void showAndHideStayTheRootEntitysOwnTracking() {
        // Model's own documented default for a kind that does not decide who sees it: a vehicle is seen
        // by whoever can see the entity it is built on.
        final Player viewer = StubPlayer.named("rider");
        final Vehicle vehicle = vehicle();

        assertAll(
                () -> assertFalse(vehicle.show(viewer)),
                () -> assertFalse(vehicle.hide(viewer)),
                () -> assertTrue(this.model.calls.isEmpty()));
    }

    @Test
    void aVehicleCarryingNoModelIgnoresTheWholeSurface() {
        // A cart whose root entity is itself the thing players see is a legitimate shape. It gets the
        // inherited "ignores it rather than throwing" behaviour, which is Model's rule for a kind that
        // cannot express an operation rather than a special case invented here.
        final Vehicle vehicle = vehicle(VehicleVisual.NONE);

        assertAll(
                () -> vehicle.setScale(2F),
                () -> vehicle.setTint(0x112233),
                () -> vehicle.setBoneGlow("wheel", true),
                () -> assertTrue(vehicle.getAnimationNames().isEmpty()),
                () -> assertFalse(vehicle.playAnimation("horn")),
                () -> assertFalse(vehicle.stopAnimation("horn")),
                () -> assertTrue(this.model.calls.isEmpty(),
                        "the model this test did not give it must not be reached"));
    }

    /**
     * A rigged model that records what it was asked for instead of rendering it.
     *
     * <p>Deliberately without a liveness gate of its own: this suite's subject is whether the call
     * arrives, and a fake that declined while not spawned would make every assertion here depend on a
     * policy belonging to another class.
     */
    private static final class RecordingModel implements RiggedModel {

        private final @NotNull Rig rig = VehicleFixtures.rig();
        private final @NotNull UUID id = UUID.randomUUID();
        private final @NotNull List<String> calls = new ArrayList<>();

        /** The one clip this model declares, so a routed answer can be something other than false. */
        private final @NotNull Set<String> clips = new LinkedHashSet<>(List.of("horn"));

        private boolean alive;

        private float scale;
        private int tint;
        private int glowColor;
        private int blockLight;
        private int skyLight;
        private float viewRange;
        private boolean visible = true;

        /**
         * The booleans, three-valued so that <em>never called</em> and <em>called with false</em> are
         * different answers.
         *
         * <p>They were dropped on the floor until 2.1.0 — {@code setGlow} recorded the string
         * {@code "setGlow"} and nothing else — while {@code setVisible} twenty lines down kept its value.
         * A regression in which any of these ignored its argument outright and always sent {@code true}
         * passed the whole suite, which is why a report of an outline that never comes off had no test
         * anywhere in the tree to contradict it.
         */
        private @Nullable Boolean glow;
        private @Nullable Boolean glint;
        private @Nullable Boolean boneGlow;
        private @Nullable Boolean boneVisible;

        private @NotNull String bone = "";
        private boolean held;
        private float heldPitch;
        private float heldYaw;
        private float heldRoll;

        @Override
        public @NotNull Rig getRig() {
            return this.rig;
        }

        @Override
        public @NotNull UUID getUniqueIdentifier() {
            return this.id;
        }

        @Override
        public @NotNull Optional<Entity> getEntity() {
            return Optional.empty();
        }

        @Override
        public boolean spawn() {
            this.alive = true;
            return true;
        }

        @Override
        public void despawn() {
            this.alive = false;
        }

        @Override
        public boolean isSpawned() {
            return this.alive;
        }

        @Override
        public void setScale(float value) {
            this.calls.add("setScale");
            this.scale = value;
        }

        @Override
        public void setRotation(float pitchDegrees, float yawDegrees) {
            this.calls.add("setRotation");
        }

        @Override
        public void setTint(int rgb) {
            this.calls.add("setTint");
            this.tint = rgb;
        }

        @Override
        public void clearTint() {
            this.calls.add("clearTint");
        }

        @Override
        public void setGlow(boolean glow) {
            this.calls.add("setGlow");
            this.glow = glow;
        }

        @Override
        public void setGlowColor(int rgb) {
            this.calls.add("setGlowColor");
            this.glowColor = rgb;
        }

        @Override
        public void setGlint(boolean glint) {
            this.calls.add("setGlint");
            this.glint = glint;
        }

        @Override
        public void setBrightness(int block, int sky) {
            this.calls.add("setBrightness");
            this.blockLight = block;
            this.skyLight = sky;
        }

        @Override
        public void setViewRange(float blocks) {
            this.calls.add("setViewRange");
            this.viewRange = blocks;
        }

        @Override
        public void setVisible(boolean value) {
            this.calls.add("setVisible");
            this.visible = value;
        }

        @Override
        public void setBoneVisible(@NotNull String boneName, boolean value) {
            this.calls.add("setBoneVisible");
            this.bone = boneName;
            this.boneVisible = value;
        }

        @Override
        public void setBoneTint(@NotNull String boneName, int rgb) {
            this.calls.add("setBoneTint");
            this.bone = boneName;
        }

        @Override
        public void clearBoneTint(@NotNull String boneName) {
            this.calls.add("clearBoneTint");
            this.bone = boneName;
        }

        @Override
        public void setBoneGlow(@NotNull String boneName, boolean glow) {
            this.calls.add("setBoneGlow");
            this.bone = boneName;
            this.boneGlow = glow;
        }

        @Override
        public boolean holdBoneRotation(
                @NotNull String boneName,
                float pitchDegrees,
                float yawDegrees,
                float rollDegrees
        ) {
            this.calls.add("holdBoneRotation");
            this.bone = boneName;
            this.heldPitch = pitchDegrees;
            this.heldYaw = yawDegrees;
            this.heldRoll = rollDegrees;
            this.held = true;
            return true;
        }

        @Override
        public boolean releaseBoneRotation(@NotNull String boneName) {
            this.calls.add("releaseBoneRotation");
            this.bone = boneName;
            final boolean was = this.held;
            this.held = false;
            return was;
        }

        @Override
        public int releaseAllBoneRotations() {
            this.calls.add("releaseAllBoneRotations");
            final int released = this.held ? 1 : 0;
            this.held = false;
            return released;
        }

        @Override
        public boolean isBoneRotationHeld(@NotNull String boneName) {
            this.calls.add("isBoneRotationHeld");
            return this.held;
        }

        @Override
        public @NotNull Set<String> getAnimationNames() {
            return Set.copyOf(this.clips);
        }

        @Override
        public boolean playAnimation(@NotNull String animationName) {
            return this.clips.contains(animationName);
        }

        @Override
        public boolean playAnimationOnce(@NotNull String animationName) {
            return this.clips.contains(animationName);
        }

        @Override
        public boolean stopAnimation(@NotNull String animationName) {
            return this.clips.contains(animationName);
        }

        @Override
        public boolean replaceAnimation(
                @NotNull String targetAnimation,
                @NotNull String newAnimation
        ) {
            return this.clips.contains(targetAnimation) && this.clips.contains(newAnimation);
        }

        @Override
        public boolean show(@NotNull Player player) {
            this.calls.add("show");
            return true;
        }

        @Override
        public boolean hide(@NotNull Player player) {
            this.calls.add("hide");
            return true;
        }
    }
}
