package io.github.md5sha256.realty.neoforge;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RealtyMenuTest {
    @Test
    void defaultsMatchPaperForEachPermissionTier() {
        assertEquals(0, RealtyInputs.initialRenewals(new ExtensionCap.AtMost(0)));
        assertEquals(2, RealtyInputs.initialRenewals(new ExtensionCap.AtMost(2)));
        assertEquals(3, RealtyInputs.initialRenewals(new ExtensionCap.AtMost(8)));
        assertEquals(-1, RealtyInputs.initialRenewals(new ExtensionCap.Unlimited()));
    }

    @Test
    void acceptsZeroSearchFloorAndRejectsInvalidPrices() {
        assertEquals(0.0, RealtyInputs.price("0"));
        assertEquals(25.5, RealtyInputs.price("25.50"));
        for (String input : new String[]{"NaN", "-1", "1e999", "Infinity", "bad"})
            assertThrows(IllegalArgumentException.class, () -> RealtyInputs.price(input));
    }

    @Test
    void parsesCombinedTermsWithoutOverflow() {
        assertEquals(1209600, RealtyInputs.parseDurationSeconds("1w7d"));
        assertThrows(IllegalArgumentException.class, () -> RealtyInputs.parseDurationSeconds("0d"));
        assertThrows(IllegalArgumentException.class,
                () -> RealtyInputs.parseDurationSeconds("9223372036854775807w"));
    }
}
