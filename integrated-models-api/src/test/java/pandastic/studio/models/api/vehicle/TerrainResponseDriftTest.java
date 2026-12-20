package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four drift terms of a {@link TerrainResponse}: the compatibility shape, the two bounds, and the one
 * line whose omission would have been invisible.
 *
 * <p>That line is {@link TerrainResponse#isInert()}. It is computed once, when a vehicle is built, and
 * the vehicle layer uses the answer to decide whether to push a rotation <em>at all</em> for the rest of
 * that vehicle's life. A profile that leans only while drifting would have been judged inert and would
 * have pushed not one float, with nothing to point at — so it is pinned here as well as on the internal
 * side, because this is where the predicate lives.
 */
class TerrainResponseDriftTest {

    /** The bounds the internal fixtures use, so a refusal here is a refusal there. */
    private static final TerrainBounds BOUNDS =
            new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

    @Test
    void theSixArgumentFormIsAPassThroughIdentity() {
        // Deliberately stronger than "drifting is off": the drift blend equals the ordinary one, so a
        // response built this way behaves identically even if something downstream decides it IS
        // drifting. No caller written against the six-argument form has an untested combination.
        final TerrainResponse ported = new TerrainResponse(14F, 10F, 0F, 0.6F, 4, 0.18F);

        assertAll(
                () -> assertEquals(0F, ported.driftBankDegrees()),
                () -> assertEquals(0.18F, ported.driftAngleBlendPerTick()),
                () -> assertEquals(0F, ported.driftEntryOvershoot()),
                () -> assertEquals(0, ported.driftFlipTicks()),
                () -> assertEquals(14F, ported.bankCeilingDegrees(true),
                        "a zero drift lean means 'lean as it normally would'"),
                () -> assertEquals(14F, ported.bankCeilingDegrees(false))
        );
    }

    @Test
    void theInertAnswerAccountsForADriftOnlyLean() {
        final TerrainResponse driftOnly =
                new TerrainResponse(0F, 0F, 0F, 0F, 1, 0.18F, 28F, 0.38F, 0.22F, 3);

        assertAll(
                () -> assertTrue(TerrainResponse.NONE.isInert()),
                () -> assertFalse(driftOnly.isInert(),
                        "a vehicle that leans only while drifting is not inert"),
                () -> assertEquals(28F, driftOnly.bankCeilingDegrees(true)),
                () -> assertEquals(0F, driftOnly.bankCeilingDegrees(false)),
                // The other three drift terms are shapes of a lean and cannot produce one, so they are
                // deliberately not part of the answer.
                () -> assertTrue(new TerrainResponse(0F, 0F, 0F, 0F, 1, 0.18F, 0F, 0.38F, 0.5F, 9)
                        .isInert())
        );
    }

    @Test
    void aMalformedDriftTermIsRefusedByName() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> response(-1F, 0.38F, 0.22F, 3)).getMessage()
                        .contains("driftBankDegrees")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> response(28F, 0F, 0.22F, 3)).getMessage()
                        .contains("driftAngleBlendPerTick"),
                        "zero would mean a lean that is asked for and never arrives"),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> response(28F, 1.5F, 0.22F, 3)).getMessage()
                        .contains("driftAngleBlendPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> response(28F, 0.38F, -0.1F, 3)).getMessage()
                        .contains("driftEntryOvershoot")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> response(28F, 0.38F, 0.22F, -1)).getMessage()
                        .contains("driftFlipTicks")),
                // Zero flip ticks is the legal "no waypoint" value, and zero overshoot the legal
                // "pure first-order entry" one.
                () -> assertDoesNotThrow(() -> response(28F, 0.38F, 0F, 0))
        );
    }

    @Test
    void theDriftLeanIsBoundedByTheSameCeilingAsTheOrdinaryOne() {
        // TerrainBounds gains no key: every drift term that can RAISE AN ANGLE is bounded by the ceiling
        // its non-drift twin already uses, because they are the same quantity in the same units — the
        // lean against maxBankDegrees, the entry aim against it too, the blend against the blend floor.
        // driftFlipTicks is the one with no twin and it needs no bound: it can only aim the roll at
        // level, which is where a vehicle that is not drifting sits, so no value of it can break a bank
        // ceiling. See its own documentation; the claim used to be "every drift term", which was wrong
        // about that one.
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> response(40F, 0.38F, 0F, 3).requireWithin(BOUNDS))
                .getMessage().contains("driftBankDegrees"));
    }

    @Test
    void theEntryAimIsBoundedAndNotJustTheCeiling() {
        // The overshoot aims the roll above the stated lean for the first few ticks of every entry, which
        // is precisely when anybody is looking at it, so the figure an operator's bank ceiling has to be
        // about is the product. Twenty-eight is comfortably inside thirty; twenty-eight times 1.22 is
        // 34.2 and is not.
        final String message = assertThrows(IllegalArgumentException.class,
                () -> response(28F, 0.38F, 0.22F, 3).requireWithin(BOUNDS)).getMessage();

        assertAll(
                () -> assertTrue(message.contains("driftBankDegrees")),
                () -> assertTrue(message.contains("driftEntryOvershoot"),
                        () -> "both terms have to be named, because either is the fix: " + message),
                // And the same lean with no overshoot is permitted, so the check is about the product.
                () -> assertDoesNotThrow(() -> response(28F, 0.38F, 0F, 3).requireWithin(BOUNDS))
        );
    }

    @Test
    void theEntryAimIsCheckedAgainstTheCeilingInForceAndNotAlwaysTheDriftOne() {
        // The hole this closes. driftBankDegrees of zero means "lean as it normally would", so
        // bankCeilingDegrees falls back to bankDegrees — while the solver still multiplies by the
        // overshoot. Checking the product of the ZERO therefore validated nothing: a response at the
        // operator's ceiling on its ordinary lean, with no drift lean and an overshoot set, passed a
        // check of 0 x 1.22 and then aimed 22% past that ceiling on every drift entry.
        //
        // Thirty is exactly the fixture's ceiling, so the ordinary lean alone is legal and only the
        // entry aim is not. The profile is reachable: a vehicle drifts on its turn multiplier alone.
        final String message = assertThrows(IllegalArgumentException.class,
                () -> new TerrainResponse(30F, 10F, 0F, 0.6F, 4, 0.18F, 0F, 0.38F, 0.22F, 3)
                        .requireWithin(BOUNDS)).getMessage();

        assertAll(
                () -> assertTrue(message.contains("driftEntryOvershoot"), message),
                // The same response with no overshoot has nothing to refuse: its drift is the ordinary
                // lean, which is already inside the ceiling.
                () -> assertDoesNotThrow(() -> new TerrainResponse(
                        30F, 10F, 0F, 0.6F, 4, 0.18F, 0F, 0.38F, 0F, 3).requireWithin(BOUNDS)),
                // And the accessor the check now asks is the one the solver asks.
                () -> assertEquals(30F,
                        new TerrainResponse(30F, 10F, 0F, 0.6F, 4, 0.18F, 0F, 0.38F, 0.22F, 3)
                                .bankCeilingDegrees(true))
        );
    }

    @Test
    void theDriftBlendHasTheSameFloorAsItsTwin() {
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> response(20F, 0.01F, 0F, 3).requireWithin(BOUNDS))
                .getMessage().contains("driftAngleBlendPerTick"));
    }

    @Test
    void theBankingFactoryStillProducesANonDriftingResponse() {
        final TerrainResponse flyer = TerrainResponse.banking(20F, 0.25F);

        assertAll(
                () -> assertEquals(0F, flyer.driftBankDegrees()),
                () -> assertEquals(0.25F, flyer.driftAngleBlendPerTick()),
                () -> assertFalse(flyer.isInert())
        );
    }

    private static TerrainResponse response(
            float driftBank,
            float driftBlend,
            float overshoot,
            int flipTicks
    ) {
        return new TerrainResponse(14F, 10F, 0F, 0.6F, 4, 0.18F,
                driftBank, driftBlend, overshoot, flipTicks);
    }
}
