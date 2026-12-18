package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * An enabled handoff with otherwise complete, valid paths must be refused on a host whose file
 * permissions cannot be verified (PR 256 review). Runs on Windows only; on POSIX hosts the
 * permission checks run instead and are covered by the POSIX-gated integration tests.
 */
@EnabledOnOs(OS.WINDOWS)
class OmegaHandoffNonPosixRefusalTest {

  @TempDir Path root;

  @Test
  void enabledHandoffWithValidPathsIsRefusedWhenPermissionsCannotBeVerified() throws Exception {
    Path inbox = Files.createDirectories(root.resolve("inbox"));
    Path outbox = Files.createDirectories(root.resolve("outbox"));
    Path keys = Files.createDirectories(root.resolve("keys"));
    Path privateKey = Files.writeString(keys.resolve("omega-sign.key"), "placeholder");
    Path releasePublic = Files.writeString(keys.resolve("omega-release.pub"), "placeholder");

    var properties =
        new OmegaHandoffProperties(
            true, inbox, outbox, privateKey, releasePublic, "omega-test-1", null, null, null, null);

    assertThat(properties.configurationProblem())
        .isEqualTo(
            "file permissions cannot be verified on this OS; run the handoff on a POSIX host");
    assertThat(properties.configured()).isFalse();
  }
}
