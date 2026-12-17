package tools.vitruv.methodologist.vsum.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VsumBuildStatusTest {

  @ParameterizedTest
  @EnumSource(
      value = VsumBuildStatus.class,
      names = {"SUCCEEDED", "FAILED"})
  void isTerminal_isTrue_forFinishedBuilds(VsumBuildStatus status) {
    assertThat(status.isTerminal()).isTrue();
  }

  @ParameterizedTest
  @EnumSource(
      value = VsumBuildStatus.class,
      names = {"QUEUED", "RUNNING"})
  void isTerminal_isFalse_forBuildsThatAreNotFinished(VsumBuildStatus status) {
    assertThat(status.isTerminal()).isFalse();
  }
}
