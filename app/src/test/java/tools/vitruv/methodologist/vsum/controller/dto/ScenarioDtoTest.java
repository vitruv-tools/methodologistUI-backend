package tools.vitruv.methodologist.vsum.controller.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;

/** Checks the form a scenario step must have and its JSON shape. */
class ScenarioDtoTest {

  private static final String PERSONS = "http://persons/1.0";
  private static final String PERSON = PERSONS + "#Person";
  private static final String PERSON_NAME = PERSON + ".name";

  private static ValidatorFactory factory;
  private static Validator validator;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeAll
  static void setUpValidator() {
    factory = Validation.buildDefaultValidatorFactory();
    validator = factory.getValidator();
  }

  @AfterAll
  static void closeValidator() {
    factory.close();
  }

  private static ScenarioPostRequest requestWith(ScenarioStep... steps) {
    return new ScenarioPostRequest("Register a family", Arrays.asList(steps));
  }

  private static Set<String> invalidPaths(Object request) {
    return validator.validate(request).stream()
        .map(ConstraintViolation::getPropertyPath)
        .map(Object::toString)
        .collect(Collectors.toSet());
  }

  @Test
  void acceptsElementAndFeatureSteps() {
    ScenarioPostRequest request =
        requestWith(
            new ScenarioStep(PERSONS, PERSON, null, ChangeKind.CREATED),
            new ScenarioStep(PERSONS, PERSON, PERSON_NAME, ChangeKind.ATTRIBUTE_REPLACED));

    assertThat(validator.validate(request)).isEmpty();
  }

  @Test
  void acceptsAClassOfASubpackageWithAnInheritedFeature() {
    ScenarioStep step =
        new ScenarioStep(
            PERSONS, "http://persons/1.0/people#Male", PERSON_NAME, ChangeKind.ATTRIBUTE_REPLACED);

    assertThat(validator.validate(requestWith(step))).isEmpty();
  }

  @Test
  void acceptsPlatformUrisAndNonAsciiNames() {
    String nsUri = "platform:/resource/families/model/families.ecore";
    ScenarioStep step =
        new ScenarioStep(
            nsUri, nsUri + "#Familie", nsUri + "#Familie.straße", ChangeKind.REPLACED_AT);

    assertThat(validator.validate(requestWith(step))).isEmpty();
  }

  @Test
  void acceptsAnEmptyStepList() {
    assertThat(validator.validate(new ScenarioPostRequest("Empty", List.of()))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "  "})
  void rejectsABlankName(String name) {
    assertThat(invalidPaths(new ScenarioPutRequest(name, List.of()))).containsExactly("name");
  }

  @Test
  void acceptsANameOf255Characters() {
    String name = "n".repeat(255);

    assertThat(validator.validate(new ScenarioPostRequest(name, List.of()))).isEmpty();
    assertThat(validator.validate(new ScenarioPutRequest(name, List.of()))).isEmpty();
  }

  @Test
  void rejectsANameLongerThan255Characters() {
    String name = "n".repeat(256);

    assertThat(invalidPaths(new ScenarioPostRequest(name, List.of()))).containsExactly("name");
    assertThat(invalidPaths(new ScenarioPutRequest(name, List.of()))).containsExactly("name");
  }

  @Test
  void rejectsMissingNameAndSteps() {
    assertThat(invalidPaths(new ScenarioPostRequest(null, null)))
        .containsExactlyInAnyOrder("name", "steps");
  }

  @Test
  void rejectsAMissingStep() {
    assertThat(invalidPaths(requestWith((ScenarioStep) null)))
        .containsExactly("steps[0].<list element>");
  }

  @Test
  void rejectsMissingRequiredFieldsOfAStep() {
    assertThat(invalidPaths(requestWith(new ScenarioStep(null, null, null, null))))
        .containsExactlyInAnyOrder("steps[0].metamodel", "steps[0].eClass", "steps[0].kind");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "Person", "#Person", "http://persons/1.0#", "http://a b#Person"})
  void rejectsAMalformedClassId(String eClass) {
    ScenarioStep step = new ScenarioStep(PERSONS, eClass, null, ChangeKind.CREATED);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].eClass");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://persons/1.0#Person.name",
        "http://persons/1.0#Person#Male",
        "http://persons/1.0#1Person"
      })
  void rejectsAClassIdThatIsNoClass(String eClass) {
    ScenarioStep step = new ScenarioStep(PERSONS, eClass, null, ChangeKind.CREATED);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].eClass");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "name", "Person.name", "http://persons/1.0#Person", "#Person.name"})
  void rejectsAMalformedFeatureId(String feature) {
    ScenarioStep step = new ScenarioStep(PERSONS, PERSON, feature, ChangeKind.ATTRIBUTE_REPLACED);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].feature");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "http://persons/1.0#Person", "http://a b"})
  void rejectsAMalformedMetamodel(String metamodel) {
    ScenarioStep step = new ScenarioStep(metamodel, PERSON, null, ChangeKind.CREATED);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].metamodel");
  }

  @ParameterizedTest
  @EnumSource(
      value = ChangeKind.class,
      names = {"CREATED", "DELETED", "INSERTED_AS_ROOT", "REMOVED_AS_ROOT"})
  void rejectsAFeatureForTheElementKinds(ChangeKind kind) {
    ScenarioStep step = new ScenarioStep(PERSONS, PERSON, PERSON_NAME, kind);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].featureFittingKind");
  }

  @ParameterizedTest
  @EnumSource(
      value = ChangeKind.class,
      names = {"CREATED", "DELETED", "INSERTED_AS_ROOT", "REMOVED_AS_ROOT"},
      mode = EnumSource.Mode.EXCLUDE)
  void requiresAFeatureForTheFeatureKinds(ChangeKind kind) {
    ScenarioStep step = new ScenarioStep(PERSONS, PERSON, null, kind);

    assertThat(invalidPaths(requestWith(step))).containsExactly("steps[0].featureFittingKind");
  }

  @Test
  void step_isWrittenAndReadAsItsFourFields() throws Exception {
    ScenarioStep step =
        new ScenarioStep(PERSONS, PERSON, PERSON_NAME, ChangeKind.ATTRIBUTE_REPLACED);

    JsonNode json = mapper.valueToTree(step);

    assertThat(json.properties()).hasSize(4);
    assertThat(json.get("metamodel").asText()).isEqualTo(PERSONS);
    assertThat(json.get("eClass").asText()).isEqualTo(PERSON);
    assertThat(json.get("feature").asText()).isEqualTo(PERSON_NAME);
    assertThat(json.get("kind").asText()).isEqualTo("ATTRIBUTE_REPLACED");
    assertThat(mapper.treeToValue(json, ScenarioStep.class)).isEqualTo(step);
  }
}
