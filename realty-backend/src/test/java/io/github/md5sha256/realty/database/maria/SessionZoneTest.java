package io.github.md5sha256.realty.database.maria;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionZoneTest {
    @Test
    void localAndImplicitZonesUseNumericSessionOffsets() {
        String url = "mariadb://localhost/db";
        assertFalse(MariaDatabase.overridesSessionZone(url));
        assertFalse(MariaDatabase.overridesSessionZone(url + "?connectionTimeZone=LOCAL&sslMode=disable"));
        assertTrue(MariaDatabase.overridesSessionZone(url + "?connectionTimeZone=UTC"));
        assertTrue(MariaDatabase.overridesSessionZone(url + "?connectionTimeZone=LOCAL&forceConnectionTimeZoneToSession=false"));
    }
}
