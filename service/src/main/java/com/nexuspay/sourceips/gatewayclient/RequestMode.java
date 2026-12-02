package com.nexuspay.sourceips.gatewayclient;

/** Per-request downstream behavior selected by the inbound mode headers. */
public enum RequestMode {
    LIVE, DEMO, MOCK;

    public static final String TEST_MODE = "X-Test-Mode";

    public static RequestMode fromHeaders(String testMode, String demoMode) {
        boolean test = "true".equalsIgnoreCase(testMode);
        boolean demo = "true".equalsIgnoreCase(demoMode);
        if (test && demo) {
            throw new IllegalArgumentException("X-Test-Mode and X-Demo-Mode cannot both be true");
        }
        return test ? MOCK : demo ? DEMO : LIVE;
    }

    public boolean demoMode() {
        return this == DEMO;
    }

    public boolean mockMode() {
        return this == MOCK;
    }
}
