package pandastic.studio.models.api.model;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.rig.Rig;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * What the held-bone vocabulary does on a kind of model that cannot express it.
 *
 * <h2>Why "ignores it" is the behaviour being pinned</h2>
 * {@link Model} states the rule for its whole appearance vocabulary: a kind that cannot express an
 * operation ignores it rather than throwing, because a consumer tinting — or here, turning — every model
 * it owns should not have to ask each one what it is. An {@link EntityModel} assembled out of components
 * has no rig pose pipeline behind it, so a hold has nowhere to go; the honest answer is {@code false},
 * and a thrown exception would make a loop over a mixed collection unwritable.
 *
 * <p>The model below implements only the four methods {@link Model} leaves abstract, so it is exactly
 * what a kind that has adopted none of the vocabulary looks like. If a future change makes any held-bone
 * method abstract, this stops compiling — which is the point.
 */
class HeldBoneRotationDefaultsTest {

    /** A model that is nothing but an identity: every defaulted operation is still a default. */
    private static final class BareModel implements Model {

        private final @NotNull Rig rig = Rig.modelOnly("krampus");

        @Override
        public @NotNull UUID getUniqueIdentifier() {
            return new UUID(1L, 2L);
        }

        @Override
        public @NotNull Rig getRig() {
            return this.rig;
        }

        @Override
        public boolean isSpawned() {
            return true;
        }

        @Override
        public void despawn() {
        }
    }

    private final Model model = new BareModel();

    @Test
    void aKindThatCannotTurnBonesSaysSoRatherThanThrowing() {
        assertAll(
                () -> assertFalse(this.model.holdBoneRotation("yoke", 12F, 0F, 0F),
                        "a hold nothing can honour has to answer false"),
                () -> assertFalse(this.model.releaseBoneRotation("yoke")),
                () -> assertEquals(0, this.model.releaseAllBoneRotations()),
                () -> assertFalse(this.model.isBoneRotationHeld("yoke")));
    }

    @Test
    void theWholePerViewerVocabularyIsIgnoredByAKindThatCannotExpressIt() {
        // The per-viewer four mirror the per-model four rather than inventing a vocabulary, so they
        // inherit the same rule: a kind with no pose pipeline behind it answers false and 0 instead of
        // throwing, because a consumer turning a bone for every model it owns must not have to ask each
        // one what it is. A backend with no sink of its own lands here too.
        final Player viewer = player(new UUID(7L, 7L));

        assertAll(
                () -> assertFalse(this.model.holdBoneRotation(viewer, "head", 0F, 30F, 0F),
                        "a per-viewer hold nothing can honour has to answer false"),
                () -> assertFalse(this.model.releaseBoneRotation(viewer, "head")),
                () -> assertEquals(0, this.model.releaseAllBoneRotations(viewer)),
                () -> assertFalse(this.model.isBoneRotationHeld(viewer, "head")));
    }

    @Test
    void thePerViewerAndPerModelLayersAreAskedAboutSeparately() {
        // Two layers, two questions. A default model holds nothing either way, but the point being
        // pinned is that the two predicates exist independently: an implementation answering the
        // per-model one from the per-viewer map, or vice versa, would make the layers inseparable for a
        // caller trying to tell them apart.
        final Player viewer = player(new UUID(8L, 8L));

        assertAll(
                () -> assertFalse(this.model.isBoneRotationHeld("head")),
                () -> assertFalse(this.model.isBoneRotationHeld(viewer, "head")));
    }

    /** A player that knows its own identity and nothing else; a hold reads nothing else from one. */
    private static @NotNull Player player(@NotNull UUID identity) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> identity;
                    case "getName" -> "test-player";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "test-player";
                    default -> throw new UnsupportedOperationException(
                            "A per-viewer hold must not call Player." + method.getName());
                });
    }

    @Test
    void holdingZeroIsStillJustIgnored() {
        // Zero is a legitimate held angle rather than a sentinel for "not held", so it travels the same
        // path as any other value — including the path of being declined.
        assertFalse(this.model.holdBoneRotation("yoke", 0F, 0F, 0F));
    }

    @Test
    void releasingWhatWasNeverHeldIsSafe() {
        assertDoesNotThrow(() -> this.model.releaseBoneRotation("nothing-is-holding-this"));
        // A block lambda rather than a method reference, which this was until the per-viewer overloads
        // arrived: `model::releaseAllBoneRotations` names two methods now, so the reference is inexact
        // and the compiler can no longer use its return type to pick between assertDoesNotThrow's
        // Executable and ThrowingSupplier forms. Spelling the statement out removes the question.
        assertDoesNotThrow(() -> {
            this.model.releaseAllBoneRotations();
        });
    }

    @Test
    void aNonFiniteAngleIsACallersBugAndIsRefusedEvenHere() {
        // Refused by the declaration's contract rather than by an implementation, so the one caller
        // mistake that reaches the client as a vanished bone cannot be swallowed by a kind that would
        // otherwise ignore the call. Asserted on the default so no implementation can be the only place
        // it is checked.
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Model.requireFiniteRotation("yoke", Float.NaN, 0F, 0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Model.requireFiniteRotation("yoke", 0F, Float.POSITIVE_INFINITY, 0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> Model.requireFiniteRotation("yoke", 0F, 0F, Float.NEGATIVE_INFINITY)),
                () -> assertDoesNotThrow(() -> Model.requireFiniteRotation("yoke", 0F, -12.5F, 180F)));
    }
}
