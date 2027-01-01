package tools.vitruv.methodologist.vsum.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;
import tools.vitruv.methodologist.vsum.service.VsumScenarioService;

@ExtendWith(MockitoExtension.class)
class VsumScenarioControllerTest {

  private static final Long CALLER_ID = 1L;
  private static final Long VSUM_ID = 10L;
  private static final Long SCENARIO_ID = 100L;
  private static final Instant CREATED = Instant.parse("2026-12-26T10:00:00Z");

  private static final ScenarioStep STEP =
      new ScenarioStep("http://persons/1.0", "http://persons/1.0#Person", null, ChangeKind.CREATED);

  @InjectMocks VsumScenarioController controller;
  @Mock VsumScenarioService service;
  @Mock KeycloakAuthentication authentication;

  private ScenarioResponse sampleResponse;

  @BeforeEach
  void setUp() {
    sampleResponse =
        new ScenarioResponse(
            SCENARIO_ID, VSUM_ID, "Register a family", List.of(STEP), CREATED, CREATED);
    when(authentication.getUserId()).thenReturn(CALLER_ID);
  }

  @Test
  void getAll_returnsOkWithTheScenarios() {
    when(service.findAll(CALLER_ID, VSUM_ID)).thenReturn(List.of(sampleResponse));

    ResponseEntity<List<ScenarioResponse>> response = controller.getAll(authentication, VSUM_ID);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).containsExactly(sampleResponse);
  }

  @Test
  void create_returnsCreatedWithTheScenario() {
    ScenarioPostRequest request = new ScenarioPostRequest("Register a family", List.of(STEP));
    when(service.create(CALLER_ID, VSUM_ID, request)).thenReturn(sampleResponse);

    ResponseEntity<ScenarioResponse> response = controller.create(authentication, VSUM_ID, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getBody()).isEqualTo(sampleResponse);
  }

  @Test
  void create_propagatesAccessDenied_forAViewer() {
    ScenarioPostRequest request = new ScenarioPostRequest("Register a family", List.of(STEP));
    when(service.create(CALLER_ID, VSUM_ID, request))
        .thenThrow(new AccessDeniedException("denied"));

    assertThatThrownBy(() -> controller.create(authentication, VSUM_ID, request))
        .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  void update_returnsOkWithTheScenario() {
    ScenarioPutRequest request = new ScenarioPutRequest("Register a family", List.of(STEP));
    when(service.update(CALLER_ID, VSUM_ID, SCENARIO_ID, request)).thenReturn(sampleResponse);

    ResponseEntity<ScenarioResponse> response =
        controller.update(authentication, VSUM_ID, SCENARIO_ID, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(sampleResponse);
  }

  @Test
  void update_propagatesNotFound_forAScenarioOfAnotherVsum() {
    ScenarioPutRequest request = new ScenarioPutRequest("Register a family", List.of(STEP));
    when(service.update(CALLER_ID, VSUM_ID, SCENARIO_ID, request))
        .thenThrow(new NotFoundException("Scenario"));

    assertThatThrownBy(() -> controller.update(authentication, VSUM_ID, SCENARIO_ID, request))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void delete_returnsNoContent() {
    ResponseEntity<Void> response = controller.delete(authentication, VSUM_ID, SCENARIO_ID);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    verify(service).delete(CALLER_ID, VSUM_ID, SCENARIO_ID);
  }

  @Test
  void delete_propagatesNotFound_forAScenarioOfAnotherVsum() {
    doThrow(new NotFoundException("Scenario"))
        .when(service)
        .delete(CALLER_ID, VSUM_ID, SCENARIO_ID);

    assertThatThrownBy(() -> controller.delete(authentication, VSUM_ID, SCENARIO_ID))
        .isInstanceOf(NotFoundException.class);
  }
}
