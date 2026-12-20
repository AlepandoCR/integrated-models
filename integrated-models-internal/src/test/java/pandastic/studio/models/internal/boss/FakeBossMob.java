package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Mob;

import java.lang.reflect.Proxy;
import java.util.UUID;

/**
 * A {@code Mob} reference that exists without a server and refuses to behave like one.
 *
 * <h2>Why a proxy whose handler throws, rather than a stub</h2>
 * Because the point is that nothing in the boss layer calls anything on it. A creature is reached through
 * {@link BossHost}; the api takes a {@code Mob} because that is what a consumer has, and
 * {@link pandastic.studio.models.api.boss.Boss#getCreature()} hands it straight back. So what a test needs
 * is a reference that is non-null and nothing else.
 *
 * <p>A proxy whose handler throws gives exactly that, and gives it as an assertion: if some future change
 * starts reading the creature above the seam, the test that exercises it fails with a message naming the
 * method rather than quietly passing against a stub that answered zero. Which matters more here than
 * anywhere else in this plugin, because reading a creature from the wrong region fails <em>silently</em> on
 * the server this was measured against and throws on the one an operator migrates to.
 *
 * <p>The {@code FakeMob} in the AI test package makes the same point for the same reason; it is
 * package-private there, and a second copy is cheaper than making a test type public across packages.
 */
final class FakeBossMob {

    private FakeBossMob() {
    }

    /**
     * A {@code Mob} that throws on every call except identity and printing.
     *
     * @return the proxy
     */
    static Mob create() {
        final UUID identity = UUID.randomUUID();
        return (Mob) Proxy.newProxyInstance(
                FakeBossMob.class.getClassLoader(),
                new Class<?>[]{Mob.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> identity.hashCode();
                    case "toString" -> "FakeBossMob " + identity;
                    default -> throw new AssertionError("Nothing above the platform seam may call "
                            + method.getName() + " on a boss's creature: the boss layer reaches one"
                            + " through BossHost, which is the seam a test substitutes. If this call is"
                            + " legitimate, it belongs on BossHost so the thread rule around it is"
                            + " expressible.");
                });
    }
}
