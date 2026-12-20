package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pure line assembler: the three parse categories, the bar, the bands, the trend, the boost cell and
 * the two ways a line goes silent.
 *
 * <p>Nothing here runs a server. The whole of what a rider sees is a function of a
 * {@link VehicleHudTexts} and a {@link VehicleHudContext}, which is what makes the one rule this layer
 * can get catastrophically wrong — "did a human type this into a YAML file" — assertable rather than a
 * matter of review.
 *
 * <p>Assertions are on the <em>rendered plain text</em> through {@link PlainTextComponentSerializer},
 * which is how both status reports already measure what a viewer sees. A tag that was substituted
 * unparsed when it should have been parsed shows up here as its own angle brackets in the output, which
 * is exactly the shipped bug this suite exists to prevent recurring.
 */
class VehicleHudLineTest {

    private static final @NotNull PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    /** The declared defaults, with no file and no pandastic-core. */
    private static @NotNull VehicleHudTexts defaults() {
        return new VehicleHudTexts() {
        };
    }

    private static @NotNull String rendered(
            @NotNull VehicleHudTexts texts,
            @NotNull VehicleRiderView view
    ) {
        final Optional<Component> line = VehicleHud.of(texts).render(new VehicleHudContext(view));
        assertTrue(line.isPresent(), "the line should have been rendered");
        return PLAIN.serialize(line.get());
    }

    private static @NotNull VehicleState hot(float heat, float ratePerTick) {
        return new VehicleState(0.485F, 0F, 0F, TurnSide.NONE, heat, ratePerTick, 0F);
    }

    // ------------------------------------------------------------------ the whole line

    @Test
    void theDriversDefaultLineIsTheOneTheSpecificationShows() {
        // Hot, flat out, boost ready, rising. The shipped defaults, end to end, so that a change to any
        // one of the thirty-two keys has to be deliberate.
        final String line = rendered(defaults(), VehicleFixtures.view(true, hot(0.78F, 0.004F), 0.485F));

        assertEquals("9.7 b/s │ ████████░░ 78%▲ │ ◆ BOOST", line);
    }

    @Test
    void thePassengersLineDropsTheBoostCellTheyCannotFire() {
        final String line = rendered(defaults(),
                VehicleFixtures.view(false, hot(0.78F, 0.004F), 0.485F));

        assertEquals("9.7 b/s │ ████████░░ 78%▲", line);
    }

    @Test
    void aColdBrakingVehicleWithItsBoostCoolingReadsTheOtherWayRound() {
        final VehicleState state = new VehicleState(0.18F, 0F, 0F, TurnSide.NONE, 0.22F, -0.012F, -64F);
        final String line = rendered(defaults(), VehicleFixtures.view(true, state, 0.18F));

        assertEquals("3.6 b/s │ ██░░░░░░░░ 22%▼ │ ◇ 3.2s", line);
    }

    @Test
    void aParkedColdVehicleReadsSteadyAtTheRail() {
        // The rail asymmetry the motor law publishes a rate for: nothing is cooling at zero, so the
        // commanded rate is exactly zero and the trend is the steady glyph rather than a falling one.
        final String line = rendered(defaults(), VehicleFixtures.view(true, VehicleState.STOPPED, 0F));

        assertEquals("0.0 b/s │ ░░░░░░░░░░ 0%· │ ◆ BOOST", line);
    }

    @Test
    void aRedlinedVehicleOnFullThrottleReadsRisingAtTheOtherRail() {
        // And the other half of it: heating is NOT skipped at one, so a driver sustaining the ceiling is
        // told the furnace is still working. A reader differencing the heat would read steady here.
        final String line = rendered(defaults(), VehicleFixtures.view(true, hot(1F, 0.004F), 0.485F));

        assertEquals("9.7 b/s │ ██████████ 100%▲ │ ◆ BOOST", line);
    }

    // ------------------------------------------------------------------ the astern sign

    @Test
    void aReversingVehicleReadsItsSpeedWithASignRatherThanClimbingBackwards() {
        // THE DEFECT: the measured ground speed is a MAGNITUDE — VehicleRiderView refuses a negative one
        // by name — so over-braking into a hairpin used to read 3.1, 0.1, then 1.8: a figure that falls to
        // nothing and then climbs while the vehicle goes backwards, at the one moment a driver has no
        // attention to spare. 0.1 is also what a vehicle pinned against a wall reads, so the two were
        // indistinguishable.
        //
        // The whole sequence is driven here rather than one sample of it, because the thing that was wrong
        // is the shape of the sequence and not any single reading.
        final float[] speeds = {0.455F, 0.305F, 0.155F, 0.005F, -0.090F, -0.145F};
        final StringBuilder reading = new StringBuilder();
        for (final float speed : speeds) {
            final VehicleState state =
                    new VehicleState(speed, 0F, 0F, TurnSide.NONE, 0.5F, -0.06F, 0F);
            reading.append(speedFigureOf(bareSpeedCell(defaults()),
                    VehicleFixtures.view(true, state, Math.abs(speed)))).append(' ');
        }

        assertEquals("9.1 6.1 3.1 0.1 -1.8 -2.9 ", reading.toString(),
                "the figure falls to nothing and then counts up again, signed");
    }

    @Test
    void aVehicleTravellingAheadIsUntouchedByTheSignAndSoIsOneAtADeadStop() {
        // The identity half, and the boundary is exact rather than epsilon-guarded: VehicleStepper's rest
        // snap is the only producer of an exactly zero speed and VehicleState folds negative zero, so the
        // same question VehicleSolver.isBrakingRequest asks with `speed != 0F` is asked here with `< 0F`.
        //
        // A vehicle pinned against a wall therefore reads an unsigned 0.1 while one genuinely reversing at
        // the same rate reads -0.1, which is the distinction the sign exists to make.
        final VehicleHudTexts bare = bareSpeedCell(defaults());

        assertAll(
                () -> assertEquals("9.1", speedFigureOf(bare, VehicleFixtures.view(true,
                        new VehicleState(0.455F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F), 0.455F))),
                () -> assertEquals("0.0", speedFigureOf(bare, VehicleFixtures.view(true,
                        VehicleState.STOPPED, 0F)), "a dead stop is not astern"),
                () -> assertEquals("0.0", speedFigureOf(bare, VehicleFixtures.view(true,
                        new VehicleState(-0.0F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F), 0F)),
                        "and negative zero is zero, which is why the state's fold matters"),
                () -> assertEquals("0.1", speedFigureOf(bare, VehicleFixtures.view(true,
                        new VehicleState(0.005F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F), 0.005F)),
                        "a vehicle pinned against a wall still reads unsigned"),
                // And the whole default line is bit-identical going forwards, which is the identity the
                // new key owes: not one wrapper is allocated when the sign does not apply.
                () -> assertEquals("9.7 b/s │ ████████░░ 78%▲ │ ◆ BOOST",
                        rendered(defaults(), VehicleFixtures.view(true, hot(0.78F, 0.004F), 0.485F)))
        );
    }

    @Test
    void aBlankAsternPrefixOptsOutAndTheSignCarriesItsOwnColourOnly() {
        // Blank opts out, which is this project's convention wherever a fragment is optional. And the
        // prefix is an OPERATOR fragment, so it is parsed — but as a sibling of the figure rather than as
        // its parent, because a parsed component with the figure appended to it would tint the figure too.
        final VehicleHudTexts optedOut = bareSpeedCell(new VehicleHudTexts() {

            @Override
            public String speedAsternPrefix() {
                return "";
            }
        });
        final VehicleState reversing =
                new VehicleState(-0.090F, 0F, 0F, TurnSide.NONE, 0.5F, -0.06F, 0F);
        final Component astern = VehicleHud.of(defaults())
                .render(new VehicleHudContext(VehicleFixtures.view(true, reversing, 0.090F)))
                .orElseThrow();
        final Component ahead = VehicleHud.of(defaults())
                .render(new VehicleHudContext(VehicleFixtures.view(true,
                        new VehicleState(0.090F, 0F, 0F, TurnSide.NONE, 0.5F, -0.06F, 0F), 0.090F)))
                .orElseThrow();

        assertAll(
                () -> assertEquals("1.8",
                        speedFigureOf(optedOut, VehicleFixtures.view(true, reversing, 0.090F)),
                        "blank restores the unsigned figure exactly"),
                () -> assertEquals(NamedTextColor.GOLD, colourOf(astern, "-"),
                        "the sign carries the colour its own fragment opened"),
                // And the figure's own styling is untouched by having a sign in front of it: whatever the
                // unparsed form gave it, the two-sibling form gives it too. A parsed component with the
                // figure appended TO it would have tinted the figure gold, which is the mistake this
                // asserts against.
                () -> assertEquals(colourOf(ahead, "1.8"), colourOf(astern, "1.8"),
                        "the figure keeps whatever speed_colour gave it, sign or no sign")
        );
    }

    /** {@code texts} with the driver's line reduced to the speed figure and nothing else. */
    private static @NotNull VehicleHudTexts bareSpeedCell(@NotNull VehicleHudTexts texts) {
        return new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>";
            }

            @Override
            public String speedGauge() {
                return "<speed>";
            }

            @Override
            public String speedAsternPrefix() {
                return texts.speedAsternPrefix();
            }
        };
    }

    /** The speed figure alone, rendered through a template that is only the figure. */
    private static @NotNull String speedFigureOf(
            @NotNull VehicleHudTexts texts,
            @NotNull VehicleRiderView view
    ) {
        return rendered(texts, view);
    }

    // ------------------------------------------------------------------ the parse rule, both ways

    @Test
    void anOperatorsOwnFragmentIsParsedRatherThanPrintedAtTheRider() {
        // The shipped <green>healthy bug, in this layer's shape: a gauge substituted unparsed prints the
        // operator's tags as text AND breaks any width measured from the rendered component.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatGauge() {
                return "<red>LIT";
            }
        };
        final Component line = VehicleHud.of(texts)
                .render(new VehicleHudContext(VehicleFixtures.view(true, hot(0.5F, 0F), 0F)))
                .orElseThrow();

        assertAll(
                () -> assertEquals("LIT", PLAIN.serialize(line)),
                () -> assertTrue(line.toString().contains("red"),
                        "the fragment's own colour should have survived the substitution")
        );
    }

    @Test
    void aFigureStaysLiteralHoweverItIsSpelled() {
        // The other direction. Nothing this plugin produced may decide what the rest of a line looks
        // like — and the only reason a speed could is if somebody substituted it parsed.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>";
            }

            @Override
            public String speedGauge() {
                return "<speed>";
            }

            @Override
            public String speedColour() {
                return "";
            }
        };
        // 0.65 b/t is 13 b/s, which with one decimal is 13.0 — four characters, not a tag.
        assertEquals("13.0", rendered(texts, VehicleFixtures.view(true, hot(0F, 0F), 0.65F)));
    }

    @Test
    void anElementsContributionContainingATagStaysLiteral() {
        // The case the worked example's javadoc warns about: a racer's own display name could contain
        // <red>. An element answers a COMPONENT, so the text it carries is never parsed — and the proof
        // is that the brackets survive into the rendered plain text.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "a<slot_extras>";
            }
        };
        final TagResolver slots = oneSlot("extras", Component.text("<red>P1"));
        final Component line = VehicleHud.of(texts)
                .render(new VehicleHudContext(VehicleFixtures.view(true, hot(0F, 0F), 0F), slots))
                .orElseThrow();

        assertEquals("a<red>P1", PLAIN.serialize(line));
    }

    @Test
    void theOpenStyleCategoryIsConfinedToItsOwnGauge() {
        // speed_colour is substituted through Placeholder.parsed, so it is an OPEN tag with no closing
        // form. That is exactly why the gauges are templates of their own: the colour has to stop at the
        // gauge's boundary, or the whole line would inherit it.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>|<boost>";
            }

            @Override
            public String speedGauge() {
                return "<speed_colour>S";
            }

            @Override
            public String speedColour() {
                return "<red>";
            }

            @Override
            public String boostReady() {
                return "B";
            }
        };
        final Component line = VehicleHud.of(texts)
                .render(new VehicleHudContext(VehicleFixtures.view(true, hot(0F, 0F), 0F)))
                .orElseThrow();

        assertAll(
                () -> assertEquals("S|B", PLAIN.serialize(line)),
                () -> assertEquals(NamedTextColor.RED, colourOf(line, "S"),
                        "the speed cell should carry the colour its own fragment opened"),
                // The boost cell is a separately parsed component, so the red cannot have reached it.
                () -> assertNull(colourOf(line, "B"), "the boost cell should not have inherited it")
        );
    }

    @Test
    void aGlyphCarryingAColourTagCannotOverrideTheBandColour() {
        // MenuText.swatch's paid-for lesson: the bar's glyphs are a component by construction because
        // they were never parsed. An operator who writes a tag into one sees the tag.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatGauge() {
                return "<heat_bar>";
            }

            @Override
            public String heatBarFilledGlyph() {
                return "<red>";
            }

            @Override
            public String heatBarEmptyGlyph() {
                return "";
            }

            @Override
            public int heatBarCells() {
                return 2;
            }
        };
        assertEquals("<red><red>", rendered(texts, VehicleFixtures.view(true, hot(1F, 0F), 0F)));
    }

    // ------------------------------------------------------------------ silence

    @Test
    void aBlankLineSilencesThatLineAndTheOtherStillRenders() {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "  ";
            }
        };
        final VehicleHud hud = VehicleHud.of(texts);

        assertAll(
                () -> assertTrue(hud.render(new VehicleHudContext(
                        VehicleFixtures.view(true, VehicleState.STOPPED, 0F))).isEmpty()),
                () -> assertTrue(hud.render(new VehicleHudContext(
                        VehicleFixtures.view(false, VehicleState.STOPPED, 0F))).isPresent())
        );
    }

    @Test
    void aPrefixCannotResurrectALineTheAuthorEmptied() {
        // Checked before the prefix, which is this project's convention wherever a line is optional.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "";
            }

            @Override
            public String prefix() {
                return "<gray>[sled] ";
            }
        };

        assertTrue(VehicleHud.of(texts).render(new VehicleHudContext(
                VehicleFixtures.view(true, VehicleState.STOPPED, 0F))).isEmpty());
    }

    @Test
    void aPrefixOnANonBlankLineIsPrepended() {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "X";
            }

            @Override
            public String prefix() {
                return "<gray>[sled] ";
            }
        };

        assertEquals("[sled] X", rendered(texts, VehicleFixtures.view(true, VehicleState.STOPPED, 0F)));
    }

    @Test
    void theSwitchSilencesBothLines() {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public boolean enabled() {
                return false;
            }
        };
        final VehicleHud hud = VehicleHud.of(texts);

        assertAll(
                () -> assertTrue(hud.render(new VehicleHudContext(
                        VehicleFixtures.view(true, VehicleState.STOPPED, 0F))).isEmpty()),
                () -> assertTrue(hud.render(new VehicleHudContext(
                        VehicleFixtures.view(false, VehicleState.STOPPED, 0F))).isEmpty())
        );
    }

    // ------------------------------------------------------------------ the bar

    @Test
    void theBarsCellCountRoundsRatherThanFloors() {
        // Ten cells is exactly ten percent a cell, so the bar and the figure beside it can never
        // disagree — which only holds if both round the same fraction the same way.
        assertAll(
                () -> assertEquals("░░░░░░░░░░ 0%·", bar(0F)),
                () -> assertEquals("█████░░░░░ 50%·", bar(0.5F)),
                () -> assertEquals("██████████ 100%·", bar(1F)),
                // Four hundredths is below half a cell, so the bar is empty while the figure is not: the
                // honest reading, because a cell is ten percent and four percent has not earned one.
                () -> assertEquals("░░░░░░░░░░ 4%·", bar(0.04F)),
                () -> assertEquals("█░░░░░░░░░ 6%·", bar(0.06F))
        );
    }

    private static @NotNull String bar(float heat) {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatIcon() {
                return "";
            }
        };
        return rendered(texts, VehicleFixtures.view(true, hot(heat, 0F), 0F));
    }

    @Test
    void aConfiguredIconIsPlacedAndABlankOneIsAbsent() {
        final VehicleHudTexts withIcon = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatGauge() {
                return "<heat_icon><heat_percent>";
            }

            @Override
            public String heatIcon() {
                return "♨";
            }
        };

        assertAll(
                () -> assertEquals("♨50",
                        rendered(withIcon, VehicleFixtures.view(true, hot(0.5F, 0F), 0F))),
                () -> assertEquals("█████░░░░░ 50%·", bar(0.5F))
        );
    }

    // ------------------------------------------------------------------ the bands

    @Test
    void theFourBandsAreSelectedAtAndEitherSideOfAllThreeThresholds() {
        // Strictly above, so a heat sitting exactly on a threshold stays in the lower band — which is
        // what makes the defaults read as "0.25 and below is cold".
        assertAll(
                () -> assertEquals(NamedTextColor.AQUA, band(0F)),
                () -> assertEquals(NamedTextColor.AQUA, band(0.25F)),
                () -> assertEquals(NamedTextColor.YELLOW, band(0.26F)),
                () -> assertEquals(NamedTextColor.YELLOW, band(0.60F)),
                () -> assertEquals(NamedTextColor.GOLD, band(0.61F)),
                () -> assertEquals(NamedTextColor.GOLD, band(0.85F)),
                () -> assertEquals(NamedTextColor.RED, band(0.86F)),
                () -> assertEquals(NamedTextColor.RED, band(1F))
        );
    }

    /**
     * The colour {@code heat_colour} opens for {@code heat}.
     *
     * <p>Probed through the figure rather than through the bar, because at zero heat the bar has no
     * filled run at all and the band colour is then only observable on the number beside it — which is
     * the whole reason the band is substituted into both.
     */
    private static TextColor band(float heat) {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatGauge() {
                return "<heat_colour>X";
            }
        };
        final Component line = VehicleHud.of(texts)
                .render(new VehicleHudContext(VehicleFixtures.view(true, hot(heat, 0F), 0F)))
                .orElseThrow();
        return colourOf(line, "X");
    }

    /**
     * The colour in force on the first text node whose content is exactly {@code content}.
     *
     * <p>A walk rather than an index path into {@code children()}, because the shape of the tree
     * MiniMessage builds is its business and a test that asserted on it would fail on an upgrade that
     * changed nothing a rider sees. The walk carries the inherited colour down, which is what the client
     * does when it draws the line.
     */
    private static TextColor colourOf(@NotNull Component root, @NotNull String content) {
        final TextColor[] found = {null};
        return find(root, content, null, found) ? found[0] : null;
    }

    private static boolean find(
            @NotNull Component node,
            @NotNull String content,
            TextColor inherited,
            TextColor @NotNull [] found
    ) {
        final TextColor own = node.color() != null ? node.color() : inherited;
        if (node instanceof TextComponent text && content.equals(text.content())) {
            found[0] = own;
            return true;
        }
        for (final Component child : node.children()) {
            if (find(child, content, own, found)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ the trend and the boost cell

    @Test
    void theTrendIsTheSignOfTheCommandedRateWithNoDeadband() {
        assertAll(
                () -> assertEquals("▲", trend(0.0000001F)),
                () -> assertEquals("·", trend(0F)),
                () -> assertEquals("·", trend(-0F)),
                () -> assertEquals("▼", trend(-0.0000001F))
        );
    }

    private static @NotNull String trend(float ratePerTick) {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<heat_gauge>";
            }

            @Override
            public String heatGauge() {
                return "<trend>";
            }
        };
        return rendered(texts, VehicleFixtures.view(true, hot(0.5F, ratePerTick), 0F));
    }

    @Test
    void theBoostCellNamesAllThreePhases() {
        assertAll(
                () -> assertEquals("◆ BOOST", boost(0F)),
                () -> assertEquals("◆ BOOST", boost(12F)),
                () -> assertEquals("◇ 2.5s", boost(-50F))
        );
    }

    private static @NotNull String boost(float timerTicks) {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<boost>";
            }
        };
        final VehicleState state =
                new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, timerTicks);
        final String line = rendered(texts, VehicleFixtures.view(true, state, 0F));
        return line;
    }

    @Test
    void anActiveBurstReadsAsActiveRatherThanAsReady() {
        // isBoostActive is asked before isBoostReady, so a burst in flight is never shown as available.
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<boost>";
            }

            @Override
            public String boostActive() {
                return "BURNING";
            }
        };
        final VehicleState bursting = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 12F);

        assertEquals("BURNING", rendered(texts, VehicleFixtures.view(true, bursting, 0F)));
    }

    // ------------------------------------------------------------------ formatting and width

    @Test
    void theFiguresAreFormattedInTheRootLocaleWhateverTheJvmDefaultIs() {
        // A European default prints 9,7 into a MiniMessage template. The server's locale is not something
        // an operator writing this file can see, so it must not decide what a rider reads.
        final Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertEquals("9.7 b/s │ ████████░░ 78%▲ │ ◆ BOOST",
                    rendered(defaults(), VehicleFixtures.view(true, hot(0.78F, 0.004F), 0.485F)));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void theDecimalCountIsAKeyAndZeroIsLegal() {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>";
            }

            @Override
            public String speedGauge() {
                return "<speed>";
            }

            @Override
            public int speedDecimals() {
                return 0;
            }
        };

        assertEquals("10", rendered(texts, VehicleFixtures.view(true, hot(0F, 0F), 0.5F)));
    }

    @Test
    void theShippedDefaultLineFitsInsideTheOperatorsOwnWidthCeiling() {
        // 120 is this server's hud.maxLineWidth default, and it bounds third-party contributions rather
        // than the operator's own template — but a shipped default that was already near it would leave
        // no room for one, so the figure is worth pinning.
        final String line = rendered(defaults(), VehicleFixtures.view(true, hot(0.78F, 0.004F), 0.485F));

        assertAll(
                () -> assertTrue(line.length() < 40, "was " + line.length() + " characters"),
                () -> assertFalse(line.contains("<"), "no tag should have survived into the output")
        );
    }

    @Test
    void sendsPerSecondAndTheElementSeparatorComeStraightFromTheFile() {
        final VehicleHudTexts texts = new VehicleHudTexts() {

            @Override
            public float sendsPerSecond() {
                return 2.5F;
            }

            @Override
            public String elementSeparator() {
                return "<gray> / ";
            }
        };
        final VehicleHud hud = VehicleHud.of(texts);

        assertAll(
                () -> assertEquals(2.5F, hud.sendsPerSecond()),
                () -> assertEquals(" / ", PLAIN.serialize(hud.elementSeparator())),
                () -> assertTrue(hud.isActive())
        );
    }

    /** A resolver answering one slot with one component, as the engine's own would. */
    private static @NotNull TagResolver oneSlot(
            @NotNull String slot,
            @NotNull Component contribution
    ) {
        final String name = VehicleHudContext.SLOT_PREFIX + slot;
        return new TagResolver() {

            @Override
            public Tag resolve(
                    @NotNull String resolving,
                    @NotNull ArgumentQueue arguments,
                    @NotNull net.kyori.adventure.text.minimessage.Context context
            ) {
                return Tag.selfClosingInserting(
                        resolving.equals(name) ? contribution : Component.empty());
            }

            @Override
            public boolean has(@NotNull String resolving) {
                return resolving.startsWith(VehicleHudContext.SLOT_PREFIX);
            }
        };
    }
}
