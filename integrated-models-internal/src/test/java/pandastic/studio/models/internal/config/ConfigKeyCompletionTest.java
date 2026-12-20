package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What happens to a key that was declared after the file it belongs to already existed.
 *
 * <h2>The bug these pin</h2>
 * A generated configuration's {@code loadOrCreate()} is {@code if (file.exists()) load(); else save();}
 * and its {@code load()} is a sequence of {@code if (yaml.contains(key))} — so an upgraded server runs
 * every newly declared key on its compiled default with no file mentioning it and nothing saying so. A
 * real server was found with {@code render.yml} missing {@code animationOwnedBonePolicy} and
 * {@code command.yml} holding only {@code menu:} and {@code reload:}: the whole {@code status:} section
 * that {@code /imhealth} and {@code /imstats} are built on was absent, so both commands were running on
 * compiled-in defaults and were unconfigurable short of deleting the file.
 *
 * <p>Given this project's rule that nothing tunable is a literal, a key that exists and cannot be
 * reached <em>is</em> the defect, which is what makes this a correctness test rather than a convenience
 * one.
 *
 * <h2>Why a file with one key is the fixture</h2>
 * It is the upgraded server, exactly: the operator's own value is there, everything declared since is
 * not. Every other test in this package writes partial files for a different reason — to name only the
 * key under test — which is why the behaviour had gone unnoticed for as long as it had; a partial
 * fixture is indistinguishable from an upgraded file, and nothing was asserting the difference.
 */
class ConfigKeyCompletionTest {

    @TempDir
    Path directory;

    private @NotNull ConfigService service() {
        return ConfigService.inDirectory(this.directory.toFile());
    }

    /** The notice about one file, or {@code null}. */
    private static @NotNull String noticeAbout(
            @NotNull ConfigReloadResult result,
            @NotNull ConfigFile file
    ) {
        final List<ConfigDiagnostic> matching = result.notices().stream()
                .filter(notice -> notice.file() == file)
                .toList();
        assertEquals(1, matching.size(),
                () -> "expected exactly one notice about " + file.fileName() + " in "
                        + result.notices());
        return matching.getFirst().format();
    }

    @Test
    void aFileThatExistedBeforeAKeyWasDeclaredIsReportedKeyByKey() {
        // One key out of render.yml's seven: the state of an operator who installed the plugin before
        // the rest were declared.
        ConfigFixture.write(this.directory, ConfigFile.RENDER, "emissionHz: 20");
        final ConfigReloadResult result = service().reloadNow();

        final String notice = noticeAbout(result, ConfigFile.RENDER);
        assertAll(
                () -> assertTrue(result.applied(), result::summary),
                // A missing key is not a reason to refuse: the value is the declared default, which is
                // the same value a complete file would most often have.
                () -> assertTrue(result.diagnostics().isEmpty(), () -> result.diagnostics().toString()),
                () -> assertTrue(notice.contains("render.yml"), notice),
                // Named individually. A count alone would tell an operator something is missing and not
                // which tunable they have lost reach over.
                () -> assertTrue(notice.contains("animationOwnedBonePolicy"), notice),
                () -> assertTrue(notice.contains("boneDirtyEpsilonRadians"), notice),
                // And the key that *was* in the file is not named.
                () -> assertFalse(notice.contains("emissionHz"), notice),
                // The one string both the start-up console and /imreload's reply already print.
                () -> assertTrue(result.summary().contains("render.yml"), result::summary));
    }

    @Test
    void everyFileMissingKeysIsNamedRatherThanJustTheFirst() {
        // An operator who broke two files would rather hear about two; the same applies here, and more
        // so, because an upgrade adds keys to several files at once.
        ConfigFixture.write(this.directory, ConfigFile.RENDER, "emissionHz: 20");
        // "reload.busyMessage", with its section, because that is the declared key. A bare
        // "busyMessage" is a different key that nothing reads — which is exactly what the
        // undeclared-key notice says, and is how this fixture's own mistake came to light.
        ConfigFixture.write(this.directory, ConfigFile.COMMAND, "reload:", "  busyMessage: '<red>busy'");

        final ConfigReloadResult result = service().reloadNow();

        assertAll(
                () -> assertTrue(result.applied(), result::summary),
                () -> assertEquals(2, result.notices().size(), () -> result.notices().toString()),
                () -> assertTrue(noticeAbout(result, ConfigFile.RENDER).contains("render.yml")),
                // The section the real server was missing whole.
                () -> assertTrue(noticeAbout(result, ConfigFile.COMMAND)
                        .contains("status.health.verdictHealthy")));
    }

    @Test
    void theMissingKeysAreWrittenBackSoTheOperatorCanReachThem() {
        ConfigFixture.write(this.directory, ConfigFile.COMMAND, "reload:", "  busyMessage: '<red>busy'");
        final ConfigService service = service();
        assertTrue(service.reloadNow().applied());

        final String written = ConfigFixture.read(this.directory, ConfigFile.COMMAND);
        assertAll(
                // The whole status section, which is what /imhealth and /imstats are built on.
                () -> assertTrue(written.contains("verdictHealthy"), written),
                () -> assertTrue(written.contains("showKnownGaps"), written),
                // With the declared comment beside it, which is the only documentation these keys have.
                () -> assertTrue(written.contains("MiniMessage"), written),
                // The operator's own value survives the rewrite. Overwriting it would be a far worse
                // bug than the one being fixed.
                () -> assertTrue(written.contains("<red>busy"), written));
    }

    @Test
    void aSecondReloadOfACompletedFileHasNothingLeftToSay() {
        // The write-back is what makes the notice a one-off rather than a line on every reload, and it
        // is also the proof that what was written back is what the inspector was looking for.
        ConfigFixture.write(this.directory, ConfigFile.RENDER, "emissionHz: 20");
        final ConfigService service = service();
        assertFalse(service.reloadNow().notices().isEmpty());

        final ConfigReloadResult second = service.reloadNow();
        assertAll(
                () -> assertTrue(second.applied(), second::summary),
                () -> assertTrue(second.notices().isEmpty(), () -> second.notices().toString()),
                // And the summary goes back to exactly the sentence it has always been.
                () -> assertEquals("Configuration reload applied at revision "
                        + second.snapshot().revision() + ".", second.summary()));
    }

    @Test
    void aFreshDirectoryIsWrittenCompleteAndNoticesNothing() {
        // The path that already worked: no file, so the generated save() writes every key. A notice here
        // would be this layer complaining about its own first run.
        final ConfigReloadResult result = service().reloadNow();

        assertAll(
                () -> assertTrue(result.applied(), result::summary),
                () -> assertTrue(result.notices().isEmpty(), () -> result.notices().toString()),
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.RENDER)
                        .contains("animationOwnedBonePolicy")));
    }

    @Test
    void aRefusedReloadNamesTheMissingKeysAndRewritesNothing() {
        // The order that matters. The values that failed validation are the operator's own characters,
        // and rewriting the file in the same pass that rejected it would overwrite the very text the
        // diagnostic is telling them to go and fix.
        ConfigFixture.write(this.directory, ConfigFile.RENDER, "emissionHz: 0");
        final ConfigReloadResult result = service().reloadNow();

        final String before = ConfigFixture.read(this.directory, ConfigFile.RENDER);
        assertAll(
                () -> assertFalse(result.applied(), result::summary),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(d -> "emissionHz".equals(d.key())),
                        () -> result.diagnostics().toString()),
                // Still reported: the operator has keys they cannot reach whatever else is wrong, and
                // the fix for the one is not the fix for the other.
                () -> assertTrue(noticeAbout(result, ConfigFile.RENDER)
                        .contains("animationOwnedBonePolicy")),
                // Untouched, to the character.
                () -> assertEquals("emissionHz: 0" + System.lineSeparator(), before),
                // Both halves reach the one line everything prints.
                () -> assertTrue(result.summary().contains("refused"), result::summary),
                () -> assertTrue(result.summary().contains("render.yml"), result::summary));
    }

    /**
     * The same defect with the sign reversed: a key the file has and this version does not declare.
     *
     * <p>{@code save()} preserves what it does not recognise — which is what keeps an operator's own
     * values and annotations — so a key an upgrade removed stays on disk for ever, under the comment the
     * old build generated for it, read by nothing. {@code input.yml}'s {@code staleAfterMillis} is the
     * real case: it went in 2.0.0 and is still in the deployed server's file, still describing a
     * staleness window the build no longer has.
     */
    @Test
    void aKeyThisVersionNoLongerDeclaresIsNamedRatherThanIgnored() {
        // A complete file, written by the service itself, plus the retired key. That is exactly an
        // upgraded server's input.yml and nothing else about it is unusual.
        final ConfigService service = service();
        assertTrue(service.reloadNow().applied());
        ConfigFixture.append(this.directory, ConfigFile.INPUT, "staleAfterMillis: 1500");

        final ConfigReloadResult result = service.reloadNow();

        final String notice = noticeAbout(result, ConfigFile.INPUT);
        assertAll(
                // Not a refusal: the key does nothing, so there is nothing wrong with the running server.
                () -> assertTrue(result.applied(), result::summary),
                () -> assertTrue(result.diagnostics().isEmpty(), () -> result.diagnostics().toString()),
                () -> assertTrue(notice.contains("staleAfterMillis"), notice),
                () -> assertTrue(notice.contains("read by nothing"), notice),
                // And it reaches the line the console and /imreload both print.
                () -> assertTrue(result.summary().contains("input.yml"), result::summary),
                // Left alone, not deleted: from here an operator's own key looks the same as a retired
                // one, and rewriting somebody's file to resolve that ambiguity is not this layer's call.
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.INPUT)
                        .contains("staleAfterMillis"),
                        "the key is reported, not removed"),
                // Every declared key still means what it did; the stray line changes no value.
                () -> assertEquals(ConfigSnapshot.defaults().input().tuning(),
                        result.snapshot().input().tuning()));
    }

    @Test
    void aFileCanBeMissingKeysAndHoldARetiredOneAtOnce() {
        // The two halves are independent reports about one file, so an upgraded server that is behind on
        // two releases at once hears about both rather than whichever was checked first.
        ConfigFixture.write(this.directory, ConfigFile.INPUT,
                "holdThresholdMillis: 500", "staleAfterMillis: 1500");

        final ConfigReloadResult result = service().reloadNow();

        final List<String> about = result.notices().stream()
                .filter(notice -> notice.file() == ConfigFile.INPUT)
                .map(ConfigDiagnostic::format)
                .toList();
        assertAll(
                () -> assertTrue(result.applied(), result::summary),
                () -> assertEquals(2, about.size(), about::toString),
                () -> assertTrue(about.stream().anyMatch(line -> line.contains("maxBindings")),
                        about::toString),
                () -> assertTrue(about.stream().anyMatch(line -> line.contains("staleAfterMillis")),
                        about::toString),
                // The write-back that adds the missing keys must not take the retired one with it.
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.INPUT)
                        .contains("staleAfterMillis"), "the operator's text survives the completion"));
    }

    @Test
    void aCompletedFileKeepsEveryValueTheOperatorHadSet() {
        // Not just the one key under test: the rewrite goes through the loaded instance, so every value
        // it read is written back. A rewrite that reverted a file to its defaults while adding the
        // missing keys would be the worst possible way to fix this.
        ConfigFixture.write(this.directory, ConfigFile.PHYSICS,
                "stiffnessToRate: 180.0", "windToRadians: 70.0", "substepRateHz: 120");
        final ConfigService service = service();
        assertTrue(service.reloadNow().applied());

        // Re-read from disk by a service that has never seen the fixture, so the assertion is about the
        // file rather than about anything held in memory.
        final ConfigSnapshot reread = service().snapshot();
        assertEquals(ConfigSnapshot.defaults().physics().stiffnessToRate(),
                reread.physics().stiffnessToRate(), "the fresh service starts on defaults");

        final ConfigService reader = service();
        assertTrue(reader.reloadNow().applied());
        assertAll(
                () -> assertEquals(180F, reader.snapshot().physics().stiffnessToRate()),
                () -> assertEquals(70F, reader.snapshot().physics().windToRadians()),
                () -> assertEquals(120, reader.snapshot().physics().substepRateHz()));
    }
}
