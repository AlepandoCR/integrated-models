package pandastic.studio.models.api.model;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.model.component.ModelComponent;
import pandastic.studio.models.api.model.component.decoration.ModelDecorator;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.util.schedule.Ticker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link EntityModel}'s appearance surface, which was six no-ops out of sixteen until 2.1.0.
 *
 * <h2>What was wrong, and why nothing noticed</h2>
 * {@code EntityModel} implements {@link Model}'s flat setters by routing each one to the matching
 * {@link ModelDecorator} operation — and it routed eight of them. {@code clearTint},
 * {@code setVisible} and all four per-bone operations were left at {@link Model}'s empty default, on the
 * stated grounds that the decorator could not express them. It could not, and that was a reason to give
 * the decorator the operations rather than a reason to discard the call: a consumer asking a
 * component-API model to take the outline off one bone was answered with silence — no effect, no
 * refusal, and nothing in 2799 tests that could have contradicted a claim that it worked.
 *
 * <p>A no-op cannot fail a test that does not exist, which is why this suite is new rather than changed.
 *
 * <h2>What it drives, and what it deliberately does not</h2>
 * The routing and nothing else. The decorator below records what it was asked for; what each operation
 * <em>means</em> to a renderer is the backend's, and the guard that turns a call on an unbound model
 * into a no-op is {@code ModelDecoratorImpl}'s. Neither is reachable from the api module, and asserting
 * a second copy of either here would be pinning a policy this interface does not have.
 *
 * <p>Every assertion records the argument as well as the call. That is the whole lesson of the glow
 * report: a boolean is the one argument a chain of delegations can discard while leaving an identical
 * call behind, so {@code "setGlow was called"} is not a test of what it was called with.
 */
class EntityModelAppearanceTest {

    private final RecordingDecorator decorator = new RecordingDecorator();
    private final EntityModel<Entity> model = new RoutingModel(this.decorator);

    // ------------------------------------------------------------------ the six that were missing

    @Test
    void theFourPerBoneOperationsReachTheDecorator() {
        // The hole this suite exists for. All four were Model's empty default on this kind, so a
        // controller could express a control being used only by recolouring the whole model.
        this.model.setBoneVisible("lamp", false);
        this.model.setBoneTint("lamp", 0xFF0000);
        this.model.clearBoneTint("lamp");
        this.model.setBoneGlow("lamp", true);

        assertEquals(
                List.of("setBoneVisible(lamp,false)", "setBoneTint(lamp,ff0000)",
                        "clearBoneTint(lamp)", "setBoneGlowing(lamp,true)"),
                this.decorator.calls);
    }

    @Test
    void turningOneBonesGlowOffReachesTheDecoratorAsOff() {
        // The owner's report in one assertion, at the layer it would have been lost at. Both directions,
        // because a routing that hard-coded true would pass a test that only ever asked for true.
        this.model.setBoneGlow("lamp", true);
        this.model.setBoneGlow("lamp", false);

        assertEquals(
                List.of("setBoneGlowing(lamp,true)", "setBoneGlowing(lamp,false)"),
                this.decorator.calls);
    }

    @Test
    void clearingTheTintAndHidingTheWholeModelReachItToo() {
        this.model.clearTint();
        this.model.setVisible(false);
        this.model.setVisible(true);

        assertEquals(
                List.of("clearTint()", "setVisible(false)", "setVisible(true)"),
                this.decorator.calls);
    }

    // ------------------------------------------------------------------ the eight that were already routed

    @Test
    void theWholeModelSurfaceIsRoutedWithTheValuesItWasGiven() {
        // Including the two renames. setGlow reaches setGlowing and setGlint reaches
        // setEnchantmentGlint, both historical, and setBoneGlow follows its own namesake rather than
        // Model's — which is the one thing about this mapping somebody could get wrong silently.
        this.model.setScale(2.5F);
        this.model.setRotation(10F, 20F);
        this.model.setTint(0x112233);
        this.model.setGlow(false);
        this.model.setGlowColor(0x445566);
        this.model.setGlint(false);
        this.model.setBrightness(7, 9);
        this.model.setViewRange(3.5F);

        assertEquals(
                List.of("setScale(2.5)", "setRotation(10.0,20.0)", "setTint(112233)",
                        "setGlowing(false)", "setGlowColor(445566)", "setEnchantmentGlint(false)",
                        "setBrightness(7,9)", "setViewRange(3.5)"),
                this.decorator.calls);
    }

    @Test
    void nothingIsRoutedUntilItIsCalled() {
        // The property the recording list is kept for: "nobody asked for the glow to come off" and
        // "somebody asked and it was dropped" are different failures with the same symptom.
        assertAll(
                () -> assertEquals(List.of(), this.decorator.calls),
                () -> assertNull(this.decorator.lastBone));
    }

    /** A decorator that records what it was asked for, with its argument, instead of rendering it. */
    private static final class RecordingDecorator implements ModelDecorator<Entity> {

        private final @NotNull List<String> calls = new ArrayList<>();

        private @Nullable String lastBone;

        @Override
        public void setScale(float scale) {
            this.calls.add("setScale(" + scale + ")");
        }

        @Override
        public void setDamageTint(int rgb) {
            this.calls.add("setDamageTint(" + Integer.toHexString(rgb) + ")");
        }

        @Override
        public void setGlowColor(int rgb) {
            this.calls.add("setGlowColor(" + Integer.toHexString(rgb) + ")");
        }

        @Override
        public void setGlowing(boolean glowing) {
            this.calls.add("setGlowing(" + glowing + ")");
        }

        @Override
        public void setEnchantmentGlint(boolean enchanted) {
            this.calls.add("setEnchantmentGlint(" + enchanted + ")");
        }

        @Override
        public void setBillboard(@NotNull Display.Billboard billboard) {
            this.calls.add("setBillboard(" + billboard + ")");
        }

        @Override
        public void setBrightness(int blockLightLevel, int skyLightLevel) {
            this.calls.add("setBrightness(" + blockLightLevel + "," + skyLightLevel + ")");
        }

        @Override
        public void setViewRange(float viewRange) {
            this.calls.add("setViewRange(" + viewRange + ")");
        }

        @Override
        public void setTint(int rgb) {
            this.calls.add("setTint(" + Integer.toHexString(rgb) + ")");
        }

        @Override
        public void setRotation(float x, float y) {
            this.calls.add("setRotation(" + x + "," + y + ")");
        }

        @Override
        public void clearTint() {
            this.calls.add("clearTint()");
        }

        @Override
        public void setVisible(boolean visible) {
            this.calls.add("setVisible(" + visible + ")");
        }

        @Override
        public void setBoneVisible(@NotNull String boneName, boolean visible) {
            this.lastBone = boneName;
            this.calls.add("setBoneVisible(" + boneName + "," + visible + ")");
        }

        @Override
        public void setBoneTint(@NotNull String boneName, int rgb) {
            this.lastBone = boneName;
            this.calls.add("setBoneTint(" + boneName + "," + Integer.toHexString(rgb) + ")");
        }

        @Override
        public void clearBoneTint(@NotNull String boneName) {
            this.lastBone = boneName;
            this.calls.add("clearBoneTint(" + boneName + ")");
        }

        @Override
        public void setBoneGlowing(@NotNull String boneName, boolean glowing) {
            this.lastBone = boneName;
            this.calls.add("setBoneGlowing(" + boneName + "," + glowing + ")");
        }

        @Override
        public @NotNull EntityModel<Entity> getModel() {
            throw new UnsupportedOperationException(
                    "This decorator is a recorder: the routing is what is under test, and a component"
                            + " that answered with a model would invite a test to drive the cycle"
                            + " backwards.");
        }
    }

    /**
     * An {@link EntityModel} that is nothing but a decorator holder.
     *
     * <p>It implements only what {@code EntityModel} leaves abstract, so every appearance method it
     * answers is the interface's own default. If a future change moves one of them off the default, this
     * stops routing and the assertions above fail — which is the point.
     */
    private record RoutingModel(@NotNull ModelDecorator<Entity> decorator) implements EntityModel<Entity> {

        @Override
        public @NotNull UUID getUniqueIdentifier() {
            return new UUID(3L, 4L);
        }

        @Override
        public @NotNull Rig getRig() {
            return Rig.modelOnly("krampus");
        }

        @Override
        public boolean isSpawned() {
            return true;
        }

        @Override
        public void spawn(@NotNull Location location) {
        }

        @Override
        public void apply(@NotNull Entity entity) {
        }

        @Override
        public void despawn() {
        }

        @Override
        public @NotNull ModelDecorator<Entity> getDecorator() {
            return this.decorator;
        }

        @Override
        public @NotNull Optional<Entity> getBaseEntity() {
            return Optional.empty();
        }

        @Override
        public @NotNull Class<Entity> getBaseEntityType() {
            return Entity.class;
        }

        @Override
        public @NotNull Collection<ModelComponent<Entity>> getComponents() {
            return List.of();
        }

        @Override
        public <ComponentType extends ModelComponent<Entity>> @NotNull Collection<ComponentType>
                getComponentsByType(@NotNull Class<ComponentType> componentType) {
            return List.of();
        }

        @Override
        public void addComponent(@NotNull ModelComponent<Entity> component) {
        }

        // The ticker controller half, which this suite never drives: a model that is not scheduled is
        // exactly what a routing test wants, since an appearance call is not a tick.

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void startTicker(@NotNull Ticker<ScheduledTask> ticker) {
        }

        @Override
        public void stopTicker(@NotNull Ticker<ScheduledTask> ticker) {
        }

        @Override
        public @NotNull Collection<Ticker<ScheduledTask>> getTickers() {
            return List.of();
        }

        @Override
        public void addTicker(@NotNull Ticker<ScheduledTask> ticker) {
        }

        @Override
        public void removeTicker(@NotNull Ticker<ScheduledTask> ticker) {
        }

        @Override
        public @NotNull Collection<Ticker<ScheduledTask>> getRunningTickers() {
            return List.of();
        }

        @Override
        public @NotNull Optional<ScheduledTask> getTask() {
            return Optional.empty();
        }
    }
}
