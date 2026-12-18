package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.vitruv.methodologist.general.model.FileStorage;

class VsumBuildInputsTest {

  private static final String SHA_256_OF_ABC =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

  @Test
  void sha256Hex_returnsLowercaseHexDigest() {
    assertThat(VsumBuildInputs.sha256Hex(bytes("abc"))).isEqualTo(SHA_256_OF_ABC);
  }

  @Test
  void fingerprint_matchesTheCanonicalFormOfVersion2() {
    // Pins the canonical form: changing it silently invalidates or, worse, aliases stored builds.
    // If the change is intended, bump FINGERPRINT_VERSION and update this value.
    VsumBuildInputs inputs =
        inputs(
            List.of(file("a.ecore", "abc")),
            List.of(file("b.reactions", "xyz")),
            List.of(),
            List.of());

    assertThat(VsumBuildInputs.FINGERPRINT_VERSION).isEqualTo(2);
    assertThat(inputs.fingerprint())
        .isEqualTo("03d1fa245d757de5633ad7f96b2ac72b3fd04de988f7633c373920706b4da396");
  }

  @Test
  void fingerprint_isStableAcrossCallsAndFormattedAs64LowercaseHexChars() {
    VsumBuildInputs inputs = sample();

    assertThat(inputs.fingerprint()).isEqualTo(inputs.fingerprint()).matches("[0-9a-f]{64}");
  }

  @Test
  void fingerprint_isEqual_forEqualContentInSeparateInstances() {
    assertThat(sample().fingerprint()).isEqualTo(sample().fingerprint());
  }

  @Test
  void fingerprint_ignoresTheOrderOfFilesWithinARole() {
    VsumBuildInputs forward =
        inputs(
            List.of(file("a.ecore", "1"), file("b.ecore", "2")),
            List.of(file("a.reactions", "3"), file("b.reactions", "4")),
            List.of(),
            List.of());
    VsumBuildInputs reversed =
        inputs(
            List.of(file("b.ecore", "2"), file("a.ecore", "1")),
            List.of(file("b.reactions", "4"), file("a.reactions", "3")),
            List.of(),
            List.of());

    assertThat(reversed.fingerprint()).isEqualTo(forward.fingerprint());
  }

  @Test
  void fingerprint_ignoresMetadataOtherThanNameAndContent() {
    FileStorage plain = file("a.ecore", "abc");
    FileStorage decorated = file("a.ecore", "abc");
    decorated.setId(99L);
    decorated.setSha256("stale-checksum");
    decorated.setContentType("application/xml");
    decorated.setSizeBytes(12345L);

    assertThat(ecoresOnly(decorated).fingerprint()).isEqualTo(ecoresOnly(plain).fingerprint());
  }

  @Test
  void fingerprint_changes_whenFileContentChanges() {
    assertThat(ecoresOnly(file("a.ecore", "abd")).fingerprint())
        .isNotEqualTo(ecoresOnly(file("a.ecore", "abc")).fingerprint());
  }

  @Test
  void fingerprint_changes_whenFileIsRenamed() {
    assertThat(ecoresOnly(file("b.ecore", "abc")).fingerprint())
        .isNotEqualTo(ecoresOnly(file("a.ecore", "abc")).fingerprint());
  }

  @Test
  void fingerprint_changes_whenAFileIsAddedOrRemoved() {
    String one = ecoresOnly(file("a.ecore", "1")).fingerprint();
    String two = ecoresOnly(file("a.ecore", "1"), file("b.ecore", "2")).fingerprint();
    String none = ecoresOnly().fingerprint();

    assertThat(List.of(one, two, none)).doesNotHaveDuplicates();
  }

  @Test
  void fingerprint_changes_whenTheSameFileMovesToAnotherRole() {
    FileStorage file = file("shared.txt", "abc");

    List<String> fingerprints =
        List.of(
            inputs(List.of(file), List.of(), List.of(), List.of()).fingerprint(),
            inputs(List.of(), List.of(file), List.of(), List.of()).fingerprint(),
            inputs(List.of(), List.of(), List.of(file), List.of()).fingerprint(),
            inputs(List.of(), List.of(), List.of(), List.of(file)).fingerprint());

    assertThat(fingerprints).doesNotHaveDuplicates();
  }

  @Test
  void fingerprint_treatsMissingDataAsEmptyContent() {
    FileStorage withoutData = file("a.ecore", "");
    withoutData.setData(null);

    assertThat(ecoresOnly(withoutData).fingerprint())
        .isEqualTo(ecoresOnly(file("a.ecore", "")).fingerprint());
  }

  @Test
  void fingerprint_treatsMissingFilenameAsEmptyName() {
    FileStorage withoutName = file("", "abc");
    withoutName.setFilename(null);

    assertThat(ecoresOnly(withoutName).fingerprint())
        .isEqualTo(ecoresOnly(file("", "abc")).fingerprint());
  }

  private static VsumBuildInputs sample() {
    return inputs(
        List.of(file("a.ecore", "ecore")),
        List.of(file("a.reactions", "reactions")),
        List.of(file("a.ocl", "constraint")),
        List.of(file("a.nj", "view")));
  }

  private static VsumBuildInputs ecoresOnly(FileStorage... ecores) {
    return inputs(List.of(ecores), List.of(), List.of(), List.of());
  }

  private static VsumBuildInputs inputs(
      List<FileStorage> ecores,
      List<FileStorage> reactions,
      List<FileStorage> constraints,
      List<FileStorage> views) {
    return new VsumBuildInputs(ecores, reactions, constraints, views);
  }

  private static FileStorage file(String name, String content) {
    return FileStorage.builder().filename(name).data(bytes(content)).build();
  }

  private static byte[] bytes(String content) {
    return content.getBytes(StandardCharsets.UTF_8);
  }
}
