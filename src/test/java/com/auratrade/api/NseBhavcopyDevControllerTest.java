package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.auratrade.api.NseBhavcopyDevController.FileEntry;
import com.auratrade.api.NseBhavcopyDevController.ImportRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.Profile;

class NseBhavcopyDevControllerTest {

  private static final String SHA = "a".repeat(64);

  @TempDir Path dir;

  private NseBhavcopyDevController controller(String root) {
    return new NseBhavcopyDevController(null, root);
  }

  private static ImportRequest request(String root, FileEntry... files) {
    return new ImportRequest(Set.of("INE000T00011"), List.of(files), null);
  }

  @Test
  void controllerIsOnlyAvailableInTheDevProfile() {
    Profile profile = NseBhavcopyDevController.class.getAnnotation(Profile.class);
    assertThat(profile).isNotNull();
    assertThat(profile.value()).containsExactly("dev");
  }

  @Test
  void refusesEveryRequestWhenNoImportRootIsConfigured() {
    FileEntry f = new FileEntry("x.zip", LocalDate.of(2014, 3, 22), SHA);
    assertThat(controller("").validate(request("", f))).contains("not configured");
  }

  @Test
  void acceptsFileUnderRootAndResolvesIt() throws IOException {
    Path root = Files.createDirectory(dir.resolve("root"));
    Path file = Files.writeString(root.resolve("day.zip"), "x");
    Path resolved = NseBhavcopyDevController.confine(root, "day.zip");
    assertThat(resolved).isEqualTo(file.toRealPath());
  }

  @Test
  void refusesParentTraversalOutsideRoot() throws IOException {
    Path root = Files.createDirectory(dir.resolve("root"));
    Files.writeString(dir.resolve("secret.zip"), "x");
    assertThatThrownBy(() -> NseBhavcopyDevController.confine(root, "../secret.zip"))
        .isInstanceOf(NseBhavcopyDevController.PathRefusedException.class)
        .hasMessageContaining("outside the import root");
  }

  @Test
  void refusesAbsolutePathOutsideRoot() throws IOException {
    Path root = Files.createDirectory(dir.resolve("root"));
    Path outside = Files.writeString(dir.resolve("other.zip"), "x");
    assertThatThrownBy(() -> NseBhavcopyDevController.confine(root, outside.toString()))
        .isInstanceOf(NseBhavcopyDevController.PathRefusedException.class);
  }

  @Test
  void refusesDirectories() throws IOException {
    Path root = Files.createDirectory(dir.resolve("root"));
    Files.createDirectory(root.resolve("sub"));
    assertThatThrownBy(() -> NseBhavcopyDevController.confine(root, "sub"))
        .isInstanceOf(NseBhavcopyDevController.PathRefusedException.class)
        .hasMessageContaining("not found");
  }

  @Test
  void refusesSymbolicLinkEvenWhenItPointsInsideRoot() throws IOException {
    Path root = Files.createDirectory(dir.resolve("root"));
    Path target = Files.writeString(root.resolve("real.zip"), "x");
    Path link = root.resolve("link.zip");
    try {
      Files.createSymbolicLink(link, target);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "symbolic links not available on this machine");
    }
    assertThatThrownBy(() -> NseBhavcopyDevController.confine(root, "link.zip"))
        .isInstanceOf(NseBhavcopyDevController.PathRefusedException.class)
        .hasMessageContaining("symbolic links");
  }

  @Test
  void refusesTooManyFilesAndIsins() {
    FileEntry f = new FileEntry("x.zip", LocalDate.of(2014, 3, 22), SHA);
    FileEntry[] many = new FileEntry[NseBhavcopyDevController.MAX_FILES + 1];
    java.util.Arrays.fill(many, f);
    assertThat(controller(dir.toString()).validate(request("r", many))).contains("at most");

    ImportRequest tooManyIsins =
        new ImportRequest(
            java.util.stream.IntStream.range(0, NseBhavcopyDevController.MAX_ISINS + 1)
                .mapToObj(i -> "INE" + i)
                .collect(java.util.stream.Collectors.toSet()),
            List.of(f),
            null);
    assertThat(controller(dir.toString()).validate(tooManyIsins)).contains("ISINs");
  }

  @Test
  void refusesMalformedEntries() {
    NseBhavcopyDevController c = controller(dir.toString());
    assertThat(c.validate(request("r", new FileEntry(" ", LocalDate.of(2014, 3, 22), SHA))))
        .contains("path");
    assertThat(c.validate(request("r", new FileEntry("x.zip", null, SHA))))
        .contains("trading date");
    assertThat(
            c.validate(request("r", new FileEntry("x.zip", LocalDate.of(2014, 3, 22), "nothex"))))
        .contains("SHA256");
  }
}
