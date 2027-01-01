package tools.vitruv.methodologist.vsum;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;

/**
 * Reads history snapshots the way their JSON column does, with a plain Jackson {@link
 * ObjectMapper}.
 */
class VsumRepresentationTest {

  private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

  @Test
  void readsViewsOfSnapshotsTakenBeforeViewsHadNames() throws JsonProcessingException {
    String snapshot = "{\"views\":[{\"metaModelIds\":[1,2],\"fileStorageId\":10}]}";

    VsumRepresentation representation = objectMapper.readValue(snapshot, VsumRepresentation.class);

    assertThat(representation.getViews())
        .singleElement()
        .satisfies(
            view -> {
              assertThat(view.getId()).isNull();
              assertThat(view.getName()).isNull();
              assertThat(view.getDescription()).isNull();
              assertThat(view.getFileStorageId()).isEqualTo(10L);
              assertThat(view.getMetaModelIds()).containsExactly(1L, 2L);
            });
  }

  @Test
  void keepsTheIdNameAndDescriptionOfViews() throws JsonProcessingException {
    VsumRepresentation representation =
        VsumRepresentation.builder()
            .views(
                Set.of(
                    VsumRepresentation.View.builder()
                        .id(7L)
                        .name("Brake")
                        .description("brake components")
                        .fileStorageId(10L)
                        .metaModelIds(List.of(1L))
                        .build()))
            .build();

    VsumRepresentation read =
        objectMapper.readValue(
            objectMapper.writeValueAsString(representation), VsumRepresentation.class);

    assertThat(read.getViews())
        .singleElement()
        .satisfies(
            view -> {
              assertThat(view.getId()).isEqualTo(7L);
              assertThat(view.getName()).isEqualTo("Brake");
              assertThat(view.getDescription()).isEqualTo("brake components");
            });
  }

  @Test
  void readsSnapshotsTakenBeforeScenariosWereStoredAsNoScenarioData()
      throws JsonProcessingException {
    String snapshot = "{\"metaModels\":[1],\"views\":[]}";

    VsumRepresentation representation = objectMapper.readValue(snapshot, VsumRepresentation.class);

    assertThat(representation.getScenarios()).isNull();
  }

  @Test
  void keepsAnEmptyScenarioListApartFromNoScenarioData() throws JsonProcessingException {
    VsumRepresentation empty = VsumRepresentation.builder().scenarios(List.of()).build();
    VsumRepresentation none = VsumRepresentation.builder().build();

    assertThat(roundTrip(empty).getScenarios()).isNotNull().isEmpty();
    assertThat(roundTrip(none).getScenarios()).isNull();
  }

  @Test
  void keepsTheIdNameAndStepOrderOfScenarios() throws JsonProcessingException {
    VsumRepresentation representation =
        VsumRepresentation.builder().scenarios(List.of(scenario())).build();

    assertThat(roundTrip(representation).getScenarios())
        .singleElement()
        .satisfies(
            scenario -> {
              assertThat(scenario.getId()).isEqualTo(5L);
              assertThat(scenario.getName()).isEqualTo("Register");
              assertThat(scenario.getSteps()).isEqualTo(scenario().getSteps());
            });
  }

  @Test
  void isJavaSerializable_withScenarios() throws IOException, ClassNotFoundException {
    VsumRepresentation representation =
        VsumRepresentation.builder().scenarios(List.of(scenario())).build();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
      out.writeObject(representation);
    }

    VsumRepresentation read;
    try (ObjectInputStream in =
        new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
      read = (VsumRepresentation) in.readObject();
    }

    assertThat(read.getScenarios())
        .singleElement()
        .satisfies(scenario -> assertThat(scenario.getSteps()).isEqualTo(scenario().getSteps()));
  }

  private VsumRepresentation roundTrip(VsumRepresentation representation)
      throws JsonProcessingException {
    return objectMapper.readValue(
        objectMapper.writeValueAsString(representation), VsumRepresentation.class);
  }

  private static VsumRepresentation.Scenario scenario() {
    return VsumRepresentation.Scenario.builder()
        .id(5L)
        .name("Register")
        .steps(
            List.of(
                new ScenarioStep("http://a/1.0", "http://a/1.0#B", null, ChangeKind.DELETED),
                new ScenarioStep(
                    "http://a/1.0",
                    "http://a/1.0#A",
                    "http://a/1.0#A.name",
                    ChangeKind.ATTRIBUTE_REPLACED)))
        .build();
  }
}
