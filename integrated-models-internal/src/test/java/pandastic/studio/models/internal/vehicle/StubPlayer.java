package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import net.kyori.adventure.text.Component;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * A {@link Player} reference that exists and does nothing.
 *
 * <h2>Why a proxy rather than a server</h2>
 * Because the vehicle layer never asks a player anything. It mounts a reference, compares it against the
 * one in the seat on the next step, hands it to the input seam, and puts the name in a failure message.
 * All four of those need a value with an identity; none of them needs a world, a connection or a tick.
 * Standing a server up to supply one would make the thing under test depend on the thing the whole
 * {@link VehicleHost} seam exists to keep out.
 *
 * <p>The three methods implemented are the three the layer actually calls. Everything else returns the
 * zero value for its type, which is the right behaviour for a stub: a test that reaches a fourth method
 * is a test whose subject has grown a dependency somebody should notice.
 */
final class StubPlayer {

    private StubPlayer() {
    }

    /**
     * The uuid a stub called {@code name} answers.
     *
     * <p>A function of the name so it is stable across two stubs standing for one player, which is what
     * a consumer keying its own state by uuid needs in order to be testable at all.
     */
    static @NotNull UUID uuidOf(@NotNull String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A player called {@code name}, distinct from every other stub.
     *
     * <p>Identity is reference identity, as it is for a real player: the layer compares the rider it
     * mounted against the one the host reports, and a value-equal substitute would make that comparison
     * pass for two different people.
     */
    static @NotNull Player named(@NotNull String name) {
        return (Player) Proxy.newProxyInstance(
                StubPlayer.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    // The seat layer asks before it reads a rider's input: a client that dropped
                    // mid-key never sends the release, so "is anybody still there" is answered by the
                    // connection rather than by the age of the last packet. A stub is a player who is
                    // here; offline() is the one who is not.
                    case "isOnline" -> true;
                    // Derived from the name rather than random, so two stubs standing for the same
                    // player — a test that holds one reference and a layer that holds another — agree
                    // about who they are. Reference identity is still distinct, which is what the
                    // seating comparisons need; see below.
                    case "getUniqueId" -> uuidOf(name);
                    // Proxy routes these to the handler, so reference semantics have to be restated.
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer[" + name + "]";
                    default -> null;
                });
    }

    /**
     * A player who records every action bar sent to them.
     *
     * <p>{@code sendActionBar(Component)} is a default method on Adventure's {@code Audience}, and a
     * dynamic proxy intercepts those, so this records the exact component the vehicle layer handed to the
     * platform — which is the only observable the HUD's one platform call has.
     *
     * @param name  the name a diagnostic would print
     * @param bars  where each sent line is appended, in order
     * @return the player
     */
    static @NotNull Player recording(@NotNull String name, @NotNull List<Component> bars) {
        return (Player) Proxy.newProxyInstance(
                StubPlayer.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getUniqueId" -> uuidOf(name);
                    case "sendActionBar" -> {
                        bars.add((Component) arguments[0]);
                        yield null;
                    }
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer[" + name + ", recording]";
                    default -> null;
                });
    }

    /**
     * A player whose action bar send throws, as a rider caught mid-disconnect does.
     *
     * <p>Verified rather than invented: {@code CraftPlayer.sendActionBar} dereferences
     * {@code getHandle().connection} with no null check, where the sound path on the same class does
     * check it. So this is the real failure mode the per-rider containment exists for, and without that
     * containment one such rider costs the <em>other</em> rider their line.
     *
     * @param name the name a diagnostic would print
     * @return the player
     */
    static @NotNull Player refusingActionBars(@NotNull String name) {
        return (Player) Proxy.newProxyInstance(
                StubPlayer.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getUniqueId" -> uuidOf(name);
                    case "sendActionBar" -> throw new NullPointerException(
                            "Cannot invoke \"ServerGamePacketListenerImpl.send(Packet)\" because"
                                    + " \"connection\" is null");
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer[" + name + ", disconnecting]";
                    default -> null;
                });
    }

    /**
     * A player who was here and is not any more.
     *
     * <p>The disconnect the removed staleness window existed for, expressed as what it actually is:
     * a reference the vehicle still holds to somebody the server no longer has. Everything else about
     * them still answers, which is the point — a departed player's keys are still readable, and the
     * only thing that says not to read them is this.
     *
     * @param name the name a diagnostic would print
     * @return the player
     */
    static @NotNull Player offline(@NotNull String name) {
        return (Player) Proxy.newProxyInstance(
                StubPlayer.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isOnline" -> false;
                    case "getUniqueId" -> uuidOf(name);
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer[" + name + ", offline]";
                    default -> null;
                });
    }
}
