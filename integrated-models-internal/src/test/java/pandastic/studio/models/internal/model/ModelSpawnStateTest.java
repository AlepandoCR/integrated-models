package pandastic.studio.models.internal.model;

import org.bukkit.entity.Entity;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.internal.spi.ModelHandle;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What "spawned" means for a component-API model, which until now it did not mean.
 *
 * <h2>Why this suite could not exist before</h2>
 * {@code ModelImpl.isSpawned()} was inverted: it answered "not spawned" for a live handle and "spawned"
 * for a closed one. Every assertion below would have had to be written back to front to pass, which is
 * the same as saying the behaviour was wrong by design — and because {@code isAlive()} is declared as an
 * alias of it, the published api inherited the same answer under a second name. The three methods that
 * read it were corrected in the same change: {@code hide}, {@code show} and {@code start}.
 *
 * <h2>Why it tests the predicate rather than a model</h2>
 * Because a {@code ModelImpl} cannot be constructed in a pure JVM suite — it needs a resolved renderer
 * backend, a loaded {@code JavaPlugin} and an entity from a world — and the predicate is the entire
 * thing that was wrong. {@code isSpawned()} is one call to it over this object's two fields, and
 * {@code hide}, {@code show} and {@code start} each read those two fields into locals and ask it about
 * exactly the values they are about to use. So pinning it pins all four, and the one thing it does not
 * cover is which side of the branch each caller takes, which is a single {@code !} in each of them.
 */
class ModelSpawnStateTest {

    @Test
    void aLiveHandleOnALiveEntityIsSpawned() {
        // The inversion, stated the right way round. This is the case that used to answer false, which
        // is what made hide() and show() run their bodies on an unbound model and made start() refuse to
        // schedule for a model that was actually in the world.
        assertTrue(ModelImpl.isSpawned(handle(false), entity(false, true)));
    }

    @Test
    void aClosedHandleIsNotSpawned() {
        // The other half of the same inversion: a released model used to report itself spawned, so
        // isAlive() answered true for something the renderer had already let go of.
        assertFalse(ModelImpl.isSpawned(handle(true), entity(false, true)));
    }

    @Test
    void nothingBoundIsNotSpawned() {
        // The state a model is in between construction and spawn(), and again after despawn().
        assertAll(
                () -> assertFalse(ModelImpl.isSpawned(null, null)),
                () -> assertFalse(ModelImpl.isSpawned(handle(false), null)),
                () -> assertFalse(ModelImpl.isSpawned(null, entity(false, true))));
    }

    @Test
    void anEntityThatDiedOrLeftTheWorldIsNotSpawned() {
        // Both were already right and both stay asserted: they are the two conditions the corrected
        // third one sits between, and a fix that reordered them would be caught here.
        assertAll(
                () -> assertFalse(ModelImpl.isSpawned(handle(false), entity(true, true)),
                        "a dead entity carries no model"),
                () -> assertFalse(ModelImpl.isSpawned(handle(false), entity(false, false)),
                        "an entity the server no longer considers valid carries no model"));
    }

    /**
     * A renderer handle whose only interesting property is whether it has been closed.
     *
     * <p>A proxy rather than an implementation of all sixteen methods, and a test that reaches a
     * seventeenth gets a {@code null} it will notice: the predicate asks one question, and anything else
     * being asked is a change somebody should see.
     */
    private static @NotNull ModelHandle handle(boolean closed) {
        return (ModelHandle) Proxy.newProxyInstance(
                ModelSpawnStateTest.class.getClassLoader(),
                new Class<?>[]{ModelHandle.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isClosed" -> closed;
                    // Proxy routes these to the handler, so reference semantics have to be restated.
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ModelHandle[closed=" + closed + "]";
                    default -> null;
                });
    }

    /** An entity with the two states the predicate reads and nothing else. */
    private static @NotNull Entity entity(boolean dead, boolean valid) {
        return (Entity) Proxy.newProxyInstance(
                ModelSpawnStateTest.class.getClassLoader(),
                new Class<?>[]{Entity.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isDead" -> dead;
                    case "isValid" -> valid;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Entity[dead=" + dead + ",valid=" + valid + "]";
                    default -> null;
                });
    }
}
