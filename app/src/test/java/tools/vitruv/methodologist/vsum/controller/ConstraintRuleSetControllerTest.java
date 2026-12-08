package tools.vitruv.methodologist.vsum.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.vsum.controller.dto.request.RuleSetPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.RuleSetPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.RuleSetResponse;
import tools.vitruv.methodologist.vsum.service.ConstraintRuleSetService;

@ExtendWith(MockitoExtension.class)
class ConstraintRuleSetControllerTest {

  private static final Long CALLER_ID = 1L;

  @InjectMocks ConstraintRuleSetController controller;
  @Mock ConstraintRuleSetService service;
  @Mock KeycloakAuthentication authentication;

  private RuleSetResponse sampleResponse;

  @BeforeEach
  void setUp() {
    sampleResponse =
        new RuleSetResponse(
            100L,
            10L,
            "My Rules",
            "#3b82f6",
            "desc",
            "context X inv: true",
            Instant.now(),
            Instant.now());
  }

  private void stubCallerId() {
    when(authentication.getUserId()).thenReturn(CALLER_ID);
  }

  // ── GET /vsums/{vsumId}/rule-sets ─────────────────────────────────────

  @Test
  void getAll_returnsOkWithList() {
    stubCallerId();
    when(service.findAll(CALLER_ID, 10L)).thenReturn(List.of(sampleResponse));

    ResponseEntity<List<RuleSetResponse>> response = controller.getAll(authentication, 10L);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).hasSize(1);
    assertThat(response.getBody().get(0).id()).isEqualTo(100L);
  }

  @Test
  void getAll_returnsEmptyList() {
    stubCallerId();
    when(service.findAll(CALLER_ID, 10L)).thenReturn(List.of());

    ResponseEntity<List<RuleSetResponse>> response = controller.getAll(authentication, 10L);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEmpty();
  }

  @Test
  void getAll_passesCallerIdFromAuthentication() {
    stubCallerId();
    when(service.findAll(CALLER_ID, 10L)).thenReturn(List.of(sampleResponse));

    controller.getAll(authentication, 10L);

    verify(service).findAll(CALLER_ID, 10L);
  }

  // ── POST /vsums/{vsumId}/rule-sets ────────────────────────────────────

  @Test
  void create_returnsCreatedWithBody() {
    stubCallerId();
    RuleSetPostRequest request =
        new RuleSetPostRequest("My Rules", "#3b82f6", "desc", "context X inv: true");
    when(service.create(CALLER_ID, 10L, request)).thenReturn(sampleResponse);

    ResponseEntity<RuleSetResponse> response = controller.create(authentication, 10L, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().id()).isEqualTo(100L);
    assertThat(response.getBody().name()).isEqualTo("My Rules");
  }

  @Test
  void create_passesCallerIdFromAuthentication() {
    stubCallerId();
    RuleSetPostRequest request = new RuleSetPostRequest("X", null, null, null);
    when(service.create(eq(CALLER_ID), eq(10L), any())).thenReturn(sampleResponse);

    controller.create(authentication, 10L, request);

    verify(service).create(CALLER_ID, 10L, request);
  }

  // ── PUT /vsums/{vsumId}/rule-sets/{ruleSetId} ─────────────────────────

  @Test
  void update_returnsOkWithUpdatedBody() {
    stubCallerId();
    RuleSetPutRequest request =
        new RuleSetPutRequest("Updated", "#ff0000", "new desc", "context Y inv: 1=1");
    RuleSetResponse updated =
        new RuleSetResponse(
            100L,
            10L,
            "Updated",
            "#ff0000",
            "new desc",
            "context Y inv: 1=1",
            Instant.now(),
            Instant.now());
    when(service.update(CALLER_ID, 10L, 100L, request)).thenReturn(updated);

    ResponseEntity<RuleSetResponse> response =
        controller.update(authentication, 10L, 100L, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody().name()).isEqualTo("Updated");
    assertThat(response.getBody().color()).isEqualTo("#ff0000");
  }

  @Test
  void update_passesCallerIdFromAuthentication() {
    stubCallerId();
    RuleSetPutRequest request = new RuleSetPutRequest("X", null, null, null);
    when(service.update(eq(CALLER_ID), eq(10L), eq(100L), any())).thenReturn(sampleResponse);

    controller.update(authentication, 10L, 100L, request);

    verify(service).update(CALLER_ID, 10L, 100L, request);
  }

  @Test
  void update_propagatesNotFoundException() {
    stubCallerId();
    RuleSetPutRequest request = new RuleSetPutRequest("X", null, null, null);
    when(service.update(any(), eq(10L), eq(999L), any()))
        .thenThrow(new NotFoundException("RuleSet"));

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> controller.update(authentication, 10L, 999L, request))
        .isInstanceOf(NotFoundException.class);
  }

  // ── DELETE /vsums/{vsumId}/rule-sets/{ruleSetId} ──────────────────────

  @Test
  void delete_returnsNoContent() {
    stubCallerId();

    ResponseEntity<Void> response = controller.delete(authentication, 10L, 100L);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(response.getBody()).isNull();
  }

  @Test
  void delete_callsServiceWithCorrectIds() {
    stubCallerId();

    controller.delete(authentication, 10L, 100L);

    verify(service).delete(CALLER_ID, 10L, 100L);
  }

  @Test
  void delete_propagatesNotFoundException() {
    stubCallerId();
    doThrow(new NotFoundException("RuleSet")).when(service).delete(CALLER_ID, 10L, 999L);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> controller.delete(authentication, 10L, 999L))
        .isInstanceOf(NotFoundException.class);
  }
}
