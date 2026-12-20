package pandastic.studio.models.internal.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the two reports actually print.
 *
 * <h2>Why the assertions are on plain text</h2>
 * Because what an operator reads is the rendered line, and the templates are MiniMessage: asserting on
 * the source would pass for a template that never reached the output and would fail for a colour change
 * that nobody can see. Flattening to plain text asserts the one thing that matters — the figure is in the
 * line — and is also how the column alignment is measurable at all, since the padding is computed from
 * exactly this width.
 */
class StatusReportTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void theShortFormOfAHealthyServerIsATitleAndASummary() {
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.healthy(), StatusFixtures.withoutGaps()));

        assertAll(
                // No rows at all, and that is the report reading correctly rather than a hole in it:
                // with the verbosity off only the parts that are not fine are listed.
                () -> assertEquals(2, lines.size(), lines.toString()),
                () -> assertTrue(lines.get(0).contains("healthy"), lines.get(0)),
                () -> assertTrue(lines.get(1).contains("healthy"), lines.get(1)),
                // Nothing is hidden without being counted.
                () -> assertTrue(lines.get(1).contains("7 ok"), lines.get(1)));
    }

    @Test
    void theLongFormListsEverySevenPartsEvenWhenNoneHasAnythingToReport() {
        final StatusSettings verbose = StatusFixtures.verbose();
        final List<String> lines = plain(StatusReport.health(StatusFixtures.healthy(), verbose));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertTrue(joined.contains(verbose.health().partRenderer()), joined),
                () -> assertTrue(joined.contains(verbose.health().partConfiguration()), joined),
                () -> assertTrue(joined.contains(verbose.health().partRigs()), joined),
                () -> assertTrue(joined.contains(verbose.health().partSimulation()), joined),
                () -> assertTrue(joined.contains(verbose.health().partDrivers()), joined),
                () -> assertTrue(joined.contains(verbose.health().partAi()), joined),
                () -> assertTrue(joined.contains(verbose.health().partInput()), joined));
    }

    @Test
    void theShortFormListsOnlyThePartThatIsWrong() {
        final StatusSettings settings = StatusFixtures.withoutGaps();
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.withSimulation(StatusFixtures.stoppedLoop(60)), settings));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertEquals(3, lines.size(), joined),
                () -> assertTrue(joined.contains(settings.health().partSimulation()), joined),
                // The parts that are fine are not named, which is the whole point of the short form.
                () -> assertFalse(joined.contains(settings.health().partAi()), joined),
                () -> assertTrue(joined.contains("faulted"), joined));
    }

    @Test
    void aStaleLoopNamesBothRatesSoTheOperatorKnowsWhichOneIsWrong() {
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.withSimulation(StatusFixtures.staleLoop(60, 20)),
                StatusFixtures.withoutGaps()));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertTrue(joined.contains("20"), joined),
                () -> assertTrue(joined.contains("60"), joined),
                () -> assertTrue(joined.contains("degraded"), joined));
    }

    @Test
    void aMissingAdaptersWholeSentenceReachesTheOperator() {
        final String reason = "no adapter shipped for 1.99, and the module was left out";
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.withAi(new StatusSnapshot.Ai(false, reason, 0)),
                StatusFixtures.withoutGaps()));

        // Truncating it would leave the one line that says which of the three reasons it was saying
        // none of them.
        assertTrue(String.join("\n", lines).contains(reason), lines.toString());
    }

    @Test
    void theRefusedReloadRowCarriesTheRevisionThatStayedLive() {
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.withConfiguration(
                        new StatusSnapshot.Configuration(12L, ReloadOutcome.REFUSED, 4)),
                StatusFixtures.withoutGaps()));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertTrue(joined.contains("12"), joined),
                () -> assertTrue(joined.contains("4"), joined));
    }

    @Test
    void theKnownGapsAreNamedWhenAskedForAndOmittedWhenNot() {
        final StatusSettings settings = StatusFixtures.settings();
        final String withGaps = String.join("\n",
                plain(StatusReport.health(StatusFixtures.healthy(), settings)));
        final String withoutGaps = String.join("\n",
                plain(StatusReport.health(StatusFixtures.healthy(), StatusFixtures.withoutGaps())));

        assertAll(
                // On by default: both gaps are about a figure that reads like a measurement unless the
                // report says it is not one.
                () -> assertTrue(settings.showKnownGaps()),
                () -> assertTrue(withGaps.contains("Emitted transforms"), withGaps),
                () -> assertTrue(withGaps.contains("Rig diagnostics"), withGaps),
                () -> assertFalse(withoutGaps.contains("Emitted transforms"), withoutGaps),
                () -> assertFalse(withoutGaps.contains("Rig diagnostics"), withoutGaps));
    }

    /**
     * The gap list against the build it is a claim about.
     *
     * <p>This is the assertion a stale gap gets past, so it is written as a count rather than as "the
     * ones we expect": {@code StatusSnapshot.KnownGap} used to carry a third constant saying per-viewer
     * culling had no loop and no viewer sampler, which stayed in the enum after {@code ModelRuntime}
     * grew both and {@code start()} started both. The health report therefore told an operator that
     * {@code view.yml} was inert in exactly the state where it was not — under a heading promising the
     * figures the plugin cannot measure, and contradicting the enable line two lines above it in the
     * same console.
     *
     * <p>A count cannot prove a surviving gap is still true — only reading the code can, and
     * {@code KnownGap}'s own documentation now says that is the price of admission for a constant. What
     * it does do is make <em>adding</em> one a deliberate edit to a test whose comment explains what is
     * owed, instead of a one-line enum append nothing notices.
     */
    @Test
    void thereAreExactlyTwoKnownGapsAndNeitherIsAboutPerViewerCulling() {
        final String sentences = String.join("\n",
                plain(StatusReport.health(StatusFixtures.healthy(), StatusFixtures.settings())));

        assertAll(
                () -> assertEquals(2, StatusSnapshot.KnownGap.values().length),
                // The retired one. ViewLoop and ViewerSampler are built in ModelRuntime's constructor
                // and dispatched by start(), so neither word may come back without the loop going away.
                () -> assertFalse(sentences.contains("culling"), sentences),
                () -> assertFalse(sentences.contains("view.yml"), sentences));
    }

    /**
     * The verdict word is the operator's MiniMessage and has to be rendered as such.
     *
     * <p>It reaches both of the two lines a healthy server's short report consists of, which is what
     * made this the most-read bug in the command: the default of {@code status.health.verdictHealthy} is
     * {@code <green>healthy}, it was substituted through an <em>unparsed</em> placeholder, and the
     * report printed the nine literal characters of the tag along with the word.
     *
     * <p>Asserting the absence of {@code <green>} in the plain text is the whole test. A rendered tag
     * leaves no trace in plain text by construction, so "the tag is not in the flattened line" is
     * exactly "the tag was parsed" — and it is a claim the old code could not have satisfied.
     */
    @Test
    void theVerdictIsRenderedRatherThanPrintedAsItsOwnMiniMessageSource() {
        final StatusSettings settings = StatusFixtures.withoutGaps();
        final List<Component> lines = StatusReport.health(StatusFixtures.healthy(), settings);
        final List<String> rendered = plain(lines);

        assertAll(
                () -> assertEquals(2, rendered.size(), rendered.toString()),
                // The word survives.
                () -> assertTrue(rendered.get(0).contains("healthy"), rendered.get(0)),
                () -> assertTrue(rendered.get(1).contains("healthy"), rendered.get(1)),
                // Its tag does not.
                () -> assertFalse(rendered.get(0).contains("<green>"), rendered.get(0)),
                () -> assertFalse(rendered.get(1).contains("<green>"), rendered.get(1)),
                // And it is the tag's colour that carries it instead, which is what the operator asked
                // for by writing the tag at all.
                () -> assertTrue(carries(lines.get(0), NamedTextColor.GREEN), lines.get(0).toString()),
                () -> assertTrue(carries(lines.get(1), NamedTextColor.GREEN), lines.get(1).toString()));
    }

    /**
     * Every other configured fragment substituted into a template, held to the same rule.
     *
     * <p>The verdict was the one observed, and it was never the only one: a part label, a metric label
     * and a gap sentence are all {@code command.yml} keys documented as MiniMessage and all of them are
     * substituted. The shipped defaults for the labels happen to carry no tags, so an operator styling
     * one is the only person who would ever have seen it — which is precisely the failure that reaches
     * nobody's bug report. This re-colours one of each and asserts the tag is gone from the output.
     */
    @Test
    void aStyledPartMetricOrGapLabelIsRenderedRatherThanPrinted() {
        final StatusSettings defaults = StatusFixtures.verbose();
        final StatusSettings styled = new StatusSettings(
                defaults.verbose(), true, defaults.box(),
                withPartRigs(defaults.health(), "<red><bold>rigs"),
                withMetricModels(defaults.statistics(), "<aqua>models bound"));

        final String health = String.join("\n",
                plain(StatusReport.health(StatusFixtures.healthy(), styled)));
        final String statistics = String.join("\n",
                plain(StatusReport.statistics(StatusFixtures.healthy(), styled)));

        assertAll(
                () -> assertTrue(health.contains("rigs"), health),
                () -> assertFalse(health.contains("<red>"), health),
                () -> assertFalse(health.contains("<bold>"), health),
                () -> assertTrue(statistics.contains("models bound"), statistics),
                () -> assertFalse(statistics.contains("<aqua>"), statistics),
                // The gap sentences are substituted the same way and already were; this pins it.
                () -> assertFalse(health.contains("<gray>"), health));
    }

    /**
     * Column alignment is measured on the rendered width, so a styled label must not widen its column.
     *
     * <p>The alignment half of the same bug. An unparsed {@code <red><bold>rigs} is eighteen plain
     * characters where the viewer sees four, so every other row in the report was padded out to a width
     * nobody could see — a column straight in the file and crooked in the terminal, which is the exact
     * failure the "measure what a viewer sees" rule exists to prevent.
     */
    @Test
    void aStyledLabelDoesNotWidenItsColumn() {
        final StatusSettings defaults = StatusFixtures.verbose();
        final StatusSettings styled = new StatusSettings(
                defaults.verbose(), defaults.showKnownGaps(), defaults.box(),
                withPartRigs(defaults.health(), "<red><bold>rigs"), defaults.statistics());

        final int plainWidth = widestRow(StatusReport.health(StatusFixtures.healthy(), defaults));
        final int styledWidth = widestRow(StatusReport.health(StatusFixtures.healthy(), styled));

        assertEquals(plainWidth, styledWidth);
    }

    private static int widestRow(@NotNull List<Component> lines) {
        return plain(lines).stream()
                .filter(line -> line.startsWith("│"))
                .mapToInt(String::length)
                .max()
                .orElseThrow();
    }

    /** Whether {@code line} or any of its children is coloured {@code colour}. */
    private static boolean carries(@NotNull Component line, @NotNull NamedTextColor colour) {
        if (colour.equals(line.color())) {
            return true;
        }
        return line.children().stream().anyMatch(child -> carries(child, colour));
    }

    /** The health labels with the rig part renamed, which is the only field these tests vary. */
    private static @NotNull StatusSettings.Health withPartRigs(
            @NotNull StatusSettings.Health labels,
            @NotNull String partRigs
    ) {
        return new StatusSettings.Health(labels.title(), labels.partCell(), labels.stateOk(),
                labels.stateDegraded(), labels.stateDown(), labels.verdictHealthy(),
                labels.verdictDegraded(), labels.verdictFaulted(), labels.partRenderer(),
                labels.partConfiguration(), partRigs, labels.partSimulation(), labels.partDrivers(),
                labels.partAi(), labels.partInput(), labels.rendererActive(), labels.rendererMissing(),
                labels.configurationLive(), labels.configurationTrouble(), labels.rigsLoaded(),
                labels.loopRunning(), labels.loopStopped(), labels.loopRedispatch(), labels.aiActive(),
                labels.aiUnavailable(), labels.inputActive(), labels.inputDegraded(), labels.summary(),
                labels.gapLine(), labels.gapEmissionMetrics(), labels.gapRigDiagnostics());
    }

    /** The statistics labels with the model metric renamed. */
    private static @NotNull StatusSettings.Statistics withMetricModels(
            @NotNull StatusSettings.Statistics labels,
            @NotNull String metricModels
    ) {
        return new StatusSettings.Statistics(labels.title(), labels.metricCell(), labels.valueCell(),
                labels.noteCell(), metricModels, labels.metricDecorations(), labels.metricVehicles(),
                labels.metricRegistered(), labels.metricSimulations(), labels.metricDrivers(),
                labels.metricRigs(), labels.metricRigBones(), labels.metricPosedBones(),
                labels.metricSimulationRate(), labels.metricEmissionRate(),
                labels.metricTransformRate(), labels.metricInputBindings(), labels.metricInputIssues(),
                labels.noteVehicleEntries(), labels.noteEmissionWindow(), labels.noteTransformRate(),
                labels.noteRedispatchPending(), labels.summary());
    }

    @Test
    void everyFigureTheStatisticsReportCollectedIsPrinted() {
        final StatusSnapshot status = StatusFixtures.withWorld(
                new StatusSnapshot.World(4, 2, 1, 7, 48));
        final List<String> lines = plain(StatusReport.statistics(status, StatusFixtures.verbose()));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertTrue(joined.contains("models bound"), joined),
                () -> assertTrue(joined.contains("decorations"), joined),
                () -> assertTrue(joined.contains("vehicles"), joined),
                () -> assertTrue(joined.contains("registry entries"), joined),
                () -> assertTrue(joined.contains("bones posed"), joined),
                () -> assertTrue(joined.contains("48"), joined),
                // The nominal ceiling, 20 Hz across 48 bones.
                () -> assertTrue(joined.contains("960"), joined));
    }

    @Test
    void theTransformRowAdmitsItIsNominalWhateverTheVerbosity() {
        final String terse = String.join("\n",
                plain(StatusReport.statistics(StatusFixtures.healthy(), StatusFixtures.settings())));
        final String verbose = String.join("\n",
                plain(StatusReport.statistics(StatusFixtures.healthy(), StatusFixtures.verbose())));

        assertAll(
                // The only line in either report that says a figure is derived rather than measured.
                // Hiding it at low verbosity would leave a number that reads like a measurement.
                () -> assertTrue(terse.contains("nominal"), terse),
                () -> assertTrue(verbose.contains("nominal"), verbose));
    }

    @Test
    void theRegistryRowExplainsWhyItDoesNotAddUpOnlyInTheLongForm() {
        final StatusSnapshot status = StatusFixtures.withWorld(
                new StatusSnapshot.World(4, 2, 1, 7, 48));
        final String verbose = String.join("\n",
                plain(StatusReport.statistics(status, StatusFixtures.verbose())));
        final String terse = String.join("\n",
                plain(StatusReport.statistics(status, StatusFixtures.settings())));

        assertAll(
                // A vehicle contributes itself and its visual, so the registry is larger than the three
                // kinds added up. An operator who found that and no explanation would reasonably
                // conclude the registry leaks.
                () -> assertTrue(verbose.contains("vehicle visual"), verbose),
                () -> assertFalse(terse.contains("vehicle visual"), terse));
    }

    @Test
    void aPendingRedispatchIsNotedOnTheRateRowWhateverTheVerbosity() {
        final StatusSnapshot stale = StatusFixtures.withSimulation(StatusFixtures.staleLoop(60, 20));
        final String terse = String.join("\n",
                plain(StatusReport.statistics(stale, StatusFixtures.settings())));

        // It is what makes the figure beside it untrue, so it is not a detail the short form may drop.
        assertTrue(terse.contains("re-dispatch"), terse);
    }

    @Test
    void theColumnsAreAlignedOnRenderedWidthRatherThanOnTemplateLength() {
        final List<String> rows = plain(StatusReport.health(
                StatusFixtures.healthy(), StatusFixtures.verbose()));

        // Drop the title and the summary and the gap lines: the padded rows are the ones carrying the
        // row prefix, and every one of them has to put its state cell at the same column.
        final List<String> padded = rows.stream()
                .filter(line -> line.startsWith("│"))
                .toList();
        final int first = padded.get(0).indexOf("ok");

        assertAll(
                () -> assertEquals(7, padded.size(), rows.toString()),
                () -> assertTrue(first > 0, padded.get(0)),
                () -> assertTrue(padded.stream().allMatch(line -> line.indexOf("ok") == first),
                        padded.toString()));
    }

    @Test
    void emptyingAMetricLabelRemovesItsWholeRow() {
        final StatusSettings defaults = StatusFixtures.verbose();
        final StatusSettings.Statistics labels = defaults.statistics();
        final StatusSettings withoutVehicles = new StatusSettings(
                defaults.verbose(), defaults.showKnownGaps(), defaults.box(), defaults.health(),
                new StatusSettings.Statistics(labels.title(), labels.metricCell(), labels.valueCell(),
                        labels.noteCell(), labels.metricModels(), labels.metricDecorations(),
                        "", labels.metricRegistered(), labels.metricSimulations(),
                        labels.metricDrivers(), labels.metricRigs(), labels.metricRigBones(),
                        labels.metricPosedBones(), labels.metricSimulationRate(),
                        labels.metricEmissionRate(), labels.metricTransformRate(),
                        labels.metricInputBindings(), labels.metricInputIssues(),
                        labels.noteVehicleEntries(), labels.noteEmissionWindow(),
                        labels.noteTransformRate(), labels.noteRedispatchPending(), labels.summary()));

        final int withRow = StatusReport.statistics(StatusFixtures.healthy(), defaults).size();
        final int withoutRow =
                StatusReport.statistics(StatusFixtures.healthy(), withoutVehicles).size();

        // A value with no question beside it is worse than no row, so an emptied label takes the row.
        assertEquals(withRow - 1, withoutRow);
    }

    @Test
    void aFullySilencedReportPrintsNothing() {
        final StatusSettings silent = StatusSettings.SILENT;

        assertAll(
                () -> assertTrue(StatusReport.health(StatusFixtures.healthy(), silent).isEmpty()),
                () -> assertTrue(StatusReport.statistics(StatusFixtures.healthy(), silent).isEmpty()));
    }

    @Test
    void anInputLayerWithNoCapabilitiesStillReportsItsBindingCount() {
        final List<String> lines = plain(StatusReport.health(
                StatusFixtures.withInput(new StatusSnapshot.Input(Set.of(), "packets off", 9, 1)),
                StatusFixtures.withoutGaps()));
        final String joined = String.join("\n", lines);

        assertAll(
                () -> assertTrue(joined.contains("9"), joined),
                () -> assertTrue(joined.contains("packets off"), joined));
    }

    private static @NotNull List<String> plain(@NotNull List<Component> lines) {
        return lines.stream().map(PLAIN::serialize).toList();
    }
}
