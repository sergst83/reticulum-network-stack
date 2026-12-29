package io.reticulum.stamp;

import java.util.Map;

/**
 * Mutable stamp policy, resolved once at node start and copied into the
 * {@code io.reticulum.constant.TransportConstant} flag facade
 * ({@code STAMPS_ENABLED}, {@code STAMPS_ENFORCED}, {@code LR_STAMPS_ENFORCED},
 * {@code STAMP_DESTINATIONS}, {@code STAMP_PRS}, {@code STAMP_LRS}) so every
 * existing call site keeps compiling unchanged.
 *
 * <p>Precedence for the six booleans (a disabled generation is also an
 * enforcement exemption, exactly like the reference's compat shim):
 *
 * <ol>
 *   <li>{@code RNS_STAMP_COMPAT} / {@code reticulum.stamp.compat} non-zero
 *       &rarr; all six off (livetest bisect hook, unchanged semantics);
 *   <li>per-key: system property {@code reticulum.stamps.&lt;key&gt;}, then the
 *       {@code stamps:} map of the YAML config file ({@code enable_stamps},
 *       {@code enforce_stamps}, {@code stamp_destinations},
 *       {@code stamp_path_requests}, {@code lr_enforce_stamps}), then default;
 *   <li>defaults for this release: <b>generate stamps, do not enforce</b>
 *       (mixed 1.7.x &harr; 1.6.x / Python-1.5.5 deployments keep talking while
 *       they upgrade; stock Python 1.6.2 behaviour is a one-line config away:
 *       {@code enforce_stamps: true}).
 * </ol>
 *
 * <p>{@code RNS_STAMP_LEVEL} / {@code reticulum.stamp.level} keeps lowering
 * every stamp difficulty uniformly and never touches the booleans.
 */
public final class StampConfig {

    private StampConfig() {
    }

    private static boolean resolved = false;

    private static boolean stampsEnabled = true;
    private static boolean stampsEnforced = false;
    private static boolean lrStampsEnforced = false;
    private static boolean stampDestinations = true;
    private static boolean stampPrs = true;
    private static boolean stampLrs = true;

    private static final boolean DEFAULT_STAMPS_ENABLED = true;
    private static final boolean DEFAULT_STAMPS_ENFORCED = false;
    private static final boolean DEFAULT_LR_STAMPS_ENFORCED = false;
    private static final boolean DEFAULT_STAMP_DESTINATIONS = true;
    private static final boolean DEFAULT_STAMP_PRS = true;
    private static final boolean DEFAULT_STAMP_LRS = true;

    public static boolean isStampsEnabled() {
        return stampsEnabled;
    }

    public static void setStampsEnabled(boolean stampsEnabled) {
        StampConfig.stampsEnabled = stampsEnabled;
    }

    public static boolean isStampsEnforced() {
        return stampsEnforced;
    }

    public static void setStampsEnforced(boolean stampsEnforced) {
        StampConfig.stampsEnforced = stampsEnforced;
    }

    public static boolean isLrStampsEnforced() {
        return lrStampsEnforced;
    }

    public static void setLrStampsEnforced(boolean lrStampsEnforced) {
        StampConfig.lrStampsEnforced = lrStampsEnforced;
    }

    public static boolean isStampDestinations() {
        return stampDestinations;
    }

    public static void setStampDestinations(boolean stampDestinations) {
        StampConfig.stampDestinations = stampDestinations;
    }

    public static boolean isStampPrs() {
        return stampPrs;
    }

    public static void setStampPrs(boolean stampPrs) {
        StampConfig.stampPrs = stampPrs;
    }

    public static boolean isStampLrs() {
        return stampLrs;
    }

    public static void setStampLrs(boolean stampLrs) {
        StampConfig.stampLrs = stampLrs;
    }

    /**
     * Resolve once from env/system properties/yaml map (see class javadoc) and
     * return {@code true} when a resolution happened this call (the first
     * call wins; later calls are no-ops).
     */
    public static boolean resolve(Map<String, Object> yamlStamps) {
        if (resolved) {
            return false;
        }
        resolved = true;

        // 1. compat escape hatch: everything off together.
        if (isCompatRequested()) {
            stampsEnabled = false;
            stampsEnforced = false;
            lrStampsEnforced = false;
            stampDestinations = false;
            stampPrs = false;
            stampLrs = false;
            return true;
        }

        // 2. per-key: property, then yaml map, then this release's defaults.
        stampsEnabled = resolveBoolean(yamlStamps, "enable_stamps", "reticulum.stamps.enable-stamps", DEFAULT_STAMPS_ENABLED);
        stampsEnforced = resolveBoolean(yamlStamps, "enforce_stamps", "reticulum.stamps.enforce-stamps", DEFAULT_STAMPS_ENFORCED);
        lrStampsEnforced = resolveBoolean(yamlStamps, "lr_enforce_stamps", "reticulum.stamps.lr-enforce-stamps", DEFAULT_LR_STAMPS_ENFORCED);
        stampDestinations = resolveBoolean(yamlStamps, "stamp_destinations", "reticulum.stamps.stamp-destinations", DEFAULT_STAMP_DESTINATIONS);
        stampPrs = resolveBoolean(yamlStamps, "stamp_path_requests", "reticulum.stamps.stamp-path-requests", DEFAULT_STAMP_PRS);
        stampLrs = resolveBoolean(yamlStamps, "stamp_link_requests", "reticulum.stamps.stamp-link-requests", DEFAULT_STAMP_LRS);
        return true;
    }

    /** API-level reset for tests that need to re-arm resolution. */
    public static void resetForTest() {
        resolved = false;
        stampsEnabled = DEFAULT_STAMPS_ENABLED;
        stampsEnforced = DEFAULT_STAMPS_ENFORCED;
        lrStampsEnforced = DEFAULT_LR_STAMPS_ENFORCED;
        stampDestinations = DEFAULT_STAMP_DESTINATIONS;
        stampPrs = DEFAULT_STAMP_PRS;
        stampLrs = DEFAULT_STAMP_LRS;
    }

    private static boolean isCompatRequested() {
        String compat = System.getProperty("reticulum.stamp.compat");
        if (compat == null || compat.isBlank()) {
            compat = System.getenv("RNS_STAMP_COMPAT");
        }
        return compat != null && !compat.isBlank() && !"0".equals(compat.trim());
    }

    private static boolean resolveBoolean(Map<String, Object> yamlStamps, String yamlKey, String property, boolean defaultValue) {
        String value = System.getProperty(property);
        if (value != null && !value.isBlank()) {
            return Boolean.parseBoolean(value.trim());
        }
        if (yamlStamps != null && yamlStamps.containsKey(yamlKey)) {
            Object configured = yamlStamps.get(yamlKey);
            if (configured instanceof Boolean) {
                return (Boolean) configured;
            }
            if (configured instanceof String) {
                return Boolean.parseBoolean(((String) configured).trim());
            }
        }
        return defaultValue;
    }
}