package com.nexuspay.sourceips.endpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Parsing of {@code Prefer: wait=n} (RFC 7240), capped at 10 seconds. */
class PreferWaitTest {

    @Test
    void parsesAndCaps() {
        assertEquals(0, PspMessagesController.waitSeconds(null));
        assertEquals(0, PspMessagesController.waitSeconds("respond-async"));
        assertEquals(3, PspMessagesController.waitSeconds("respond-async, wait=3"));
        assertEquals(10, PspMessagesController.waitSeconds("wait=60"));
    }
}
