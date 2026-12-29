package io.reticulum;

import io.reticulum.config.ConfigObj;
import io.reticulum.constant.TransportConstant;
import io.reticulum.stamp.StampConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code stamps:} block must take effect whether it sits at the top level
 * of the config (the config object's primary field) or nested under
 * {@code reticulum:} (the placement the documented sample configs and the
 * livetest step 17 configs use). Regression test for the step-17 enforcement
 * silently dropping out.
 */
class StampConfigPlacementTest {

    private final List<Path> tempYamls = new ArrayList<>();

    @AfterEach
    void restoreStampDefaults() {
        // The resolve() calls above mutate process-wide StampConfig / TransportConstant
        // state (armed once). Re-arm this release's defaults so other test classes
        // (ConstantParityTest, StampParityTest) see the stock policy.
        StampConfig.resetForTest();
        TransportConstant.applyStampConfig();
        tempYamls.forEach(p -> {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // temp file cleanup best-effort
            }
        });
        tempYamls.clear();
    }

    private Path writeYaml(String content) throws IOException {
        Path p = Files.createTempFile("reticulum-stamps-", ".yml");
        Files.writeString(p, content);
        tempYamls.add(p);
        return p;
    }

    @Test
    void topLevelStampsBlockIsHonoured() throws IOException {
        Path yaml = writeYaml("stamps:\n  enable_stamps: true\n  enforce_stamps: true\n"
                + "  lr_enforce_stamps: true\n  stamp_destinations: true\n  stamp_path_requests: true\n  stamp_link_requests: true\n");
        ConfigObj config = ConfigObj.initConfig(yaml);

        assertNotNull(config.getStamps(), "top-level stamps block must populate ConfigObj.stamps");
        assertNull(config.getReticulum(), "no reticulum: block in this file");

        StampConfig.resetForTest();
        StampConfig.resolve(Reticulum.stampMapFrom(config));
        TransportConstant.applyStampConfig();

        assertTrue(StampConfig.isStampsEnabled());
        assertTrue(StampConfig.isStampsEnforced());
        assertTrue(StampConfig.isStampPrs(), "stamp_path_requests from the top-level block must apply");
    }

    @Test
    void nestedReticulumStampsBlockIsHonoured() throws IOException {
        Path yaml = writeYaml("reticulum:\n  stamps:\n    enable_stamps: true\n    enforce_stamps: true\n"
                + "    lr_enforce_stamps: true\n    stamp_destinations: true\n    stamp_path_requests: true\n    stamp_link_requests: true\n");
        ConfigObj config = ConfigObj.initConfig(yaml);

        // The primary field stays null when the block is nested — that is the
        // documented bug: the nested block was silently dropped there.
        assertNull(config.getStamps(), "nested stamps block must not populate top-level ConfigObj.stamps");
        assertNotNull(config.getReticulum(), "reticulum: block must be parsed");
        assertNotNull(config.getReticulum().getStamps(), "nested stamps block must populate ReticulumConf.stamps");

        StampConfig.resetForTest();
        // The fallback that retrieves the nested block.
        assertNotNull(Reticulum.stampMapFrom(config), "stampMapFrom must fall back to the nested reticulum.stamps");
        StampConfig.resolve(Reticulum.stampMapFrom(config));
        TransportConstant.applyStampConfig();

        assertTrue(StampConfig.isStampsEnabled());
        assertTrue(StampConfig.isStampsEnforced(), "enforce_stamps from the nested block must take effect");
        assertTrue(StampConfig.isStampPrs(), "stamp_path_requests from the nested block must apply");
    }

    @Test
    void absenceOfStampsBlockFallsBackToReleaseDefaults() throws IOException {
        Path yaml = writeYaml("reticulum:\n  enable_transport: false\n");
        ConfigObj config = ConfigObj.initConfig(yaml);

        assertNull(Reticulum.stampMapFrom(config));

        StampConfig.resetForTest();
        StampConfig.resolve(Reticulum.stampMapFrom(config));
        TransportConstant.applyStampConfig();

        // This release's default: generate stamps, do not enforce.
        assertTrue(StampConfig.isStampsEnabled());
        assertFalse(StampConfig.isStampsEnforced());
    }
}