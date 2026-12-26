package tools.vitruv.methodologist.vsum.controller;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.service.VsumScenarioService;

/** REST controller for the change scenarios of a VSUM. */
@RestController
@RequestMapping("/api/v1/vsums/{vsumId}/scenarios")
@Validated
public class VsumScenarioController {

  private final VsumScenarioService service;

  /**
   * Constructs a new {@code VsumScenarioController}.
   *
   * @param service the scenario service
   */
  public VsumScenarioController(VsumScenarioService service) {
    this.service = service;
  }

  /**
   * Returns all scenarios of the given VSUM, oldest first.
   *
   * @param authentication the current user's authentication
   * @param vsumId the VSUM ID
   * @return the scenarios with their steps
   */
  @GetMapping
  @PreAuthorize("isAuthenticated()")
  public ResponseEntity<List<ScenarioResponse>> getAll(
      KeycloakAuthentication authentication, @PathVariable Long vsumId) {
    Long callerId = authentication.getUserId();
    return ResponseEntity.ok(service.findAll(callerId, vsumId));
  }

  /**
   * Creates a scenario in the given VSUM.
   *
   * @param authentication the current user's authentication
   * @param vsumId the VSUM ID
   * @param request the scenario's name and steps
   * @return the created scenario with HTTP 201
   */
  @PostMapping
  @PreAuthorize("isAuthenticated()")
  public ResponseEntity<ScenarioResponse> create(
      KeycloakAuthentication authentication,
      @PathVariable Long vsumId,
      @Valid @RequestBody ScenarioPostRequest request) {
    Long callerId = authentication.getUserId();
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(service.create(callerId, vsumId, request));
  }

  /**
   * Replaces the name and all steps of a scenario; steps are reordered this way.
   *
   * @param authentication the current user's authentication
   * @param vsumId the VSUM ID
   * @param scenarioId the scenario ID
   * @param request the new name and steps
   * @return the updated scenario
   */
  @PutMapping("/{scenarioId}")
  @PreAuthorize("isAuthenticated()")
  public ResponseEntity<ScenarioResponse> update(
      KeycloakAuthentication authentication,
      @PathVariable Long vsumId,
      @PathVariable Long scenarioId,
      @Valid @RequestBody ScenarioPutRequest request) {
    Long callerId = authentication.getUserId();
    return ResponseEntity.ok(service.update(callerId, vsumId, scenarioId, request));
  }

  /**
   * Deletes a scenario.
   *
   * @param authentication the current user's authentication
   * @param vsumId the VSUM ID
   * @param scenarioId the scenario ID
   * @return HTTP 204
   */
  @DeleteMapping("/{scenarioId}")
  @PreAuthorize("isAuthenticated()")
  public ResponseEntity<Void> delete(
      KeycloakAuthentication authentication,
      @PathVariable Long vsumId,
      @PathVariable Long scenarioId) {
    Long callerId = authentication.getUserId();
    service.delete(callerId, vsumId, scenarioId);
    return ResponseEntity.noContent().build();
  }
}
