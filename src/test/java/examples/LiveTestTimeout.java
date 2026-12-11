package examples;

import io.reticulum.constant.TransportConstant;

/**
 * Path timeouts shared by the manual livetest clients.
 * <p>
 * The clients wait for a path before doing anything else, and a path only
 * exists once the peer has emitted an announce. Python RNS mines announce
 * stamps on a single core at roughly 0.5 Mhash/s, so at the stock 1.6.2
 * difficulty (target value 25.0) the first announce is not even emitted for
 * one to three minutes. A 30-second wait therefore fails against an unmodified
 * reference even though nothing is wrong with the protocol.
 * <p>
 * The livetest runner lowers the difficulty via {@code RNS_STAMP_LEVEL} on
 * both peers; in that mode the short timeout is kept so that regressions still
 * fail fast. {@code RNS_PATH_TIMEOUT_MS} (or
 * {@code -Dreticulum.livetest.pathTimeoutMs}) overrides either default.
 */
final class LiveTestTimeout {

    private static final long SHORT_PATH_TIMEOUT_MS = 30_000;
    private static final long STOCK_DIFFICULTY_PATH_TIMEOUT_MS = 600_000;

    private LiveTestTimeout() {
    }

    static long pathTimeoutMs() {
        String override = System.getProperty("reticulum.livetest.pathTimeoutMs");
        if (override == null || override.isBlank()) {
            override = System.getenv("RNS_PATH_TIMEOUT_MS");
        }
        if (override != null && !override.isBlank()) {
            try {
                long parsed = Long.parseLong(override.trim());
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall through to the difficulty-based default.
            }
        }

        return TransportConstant.STAMPS_ENABLED && TransportConstant.DESTINATION_VALUE >= 20.0
                ? STOCK_DIFFICULTY_PATH_TIMEOUT_MS
                : SHORT_PATH_TIMEOUT_MS;
    }
}
