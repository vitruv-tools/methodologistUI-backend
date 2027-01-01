package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumScenarioRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;

/**
 * Service for the change scenarios of a VSUM. Access is the same as for constraint rule sets: every
 * member reads them, and owners and members change them.
 */
@Service
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class VsumScenarioService {

  VsumScenarioRepository scenarioRepository;
  VsumRepository vsumRepository;
  UserRepository userRepository;
  VsumUserRepository vsumUserRepository;

  /**
   * Returns all scenarios of the given VSUM, oldest first.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @return the scenarios with their steps
   * @throws UnauthorizedException if the caller does not exist or was removed
   * @throws NotFoundException if the VSUM does not exist or is in the trash
   * @throws AccessDeniedException if the caller is not a member of the VSUM
   */
  @Transactional(readOnly = true)
  public List<ScenarioResponse> findAll(Long callerId, Long vsumId) {
    findMembership(callerId, vsumId);
    return scenarioRepository.findByVsumIdOrderByIdAsc(vsumId).stream()
        .map(VsumScenarioService::toResponse)
        .toList();
  }

  /**
   * Creates a scenario in the given VSUM.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param request the scenario's name and steps
   * @return the created scenario
   * @throws UnauthorizedException if the caller does not exist or was removed
   * @throws NotFoundException if the VSUM does not exist or is in the trash
   * @throws AccessDeniedException if the caller is not a member of the VSUM or only a viewer
   */
  @Transactional
  public ScenarioResponse create(Long callerId, Long vsumId, ScenarioPostRequest request) {
    Vsum vsum = findEditableVsum(callerId, vsumId);
    VsumScenario scenario =
        VsumScenario.builder()
            .vsum(vsum)
            .name(request.name())
            .steps(new ArrayList<>(request.steps()))
            .build();
    return toResponse(scenarioRepository.save(scenario));
  }

  /**
   * Replaces the name and all steps of a scenario of the given VSUM.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param scenarioId the scenario ID
   * @param request the new name and steps
   * @return the updated scenario
   * @throws UnauthorizedException if the caller does not exist or was removed
   * @throws NotFoundException if the VSUM or the scenario does not exist, or the scenario belongs
   *     to another VSUM
   * @throws AccessDeniedException if the caller is not a member of the VSUM or only a viewer
   */
  @Transactional
  public ScenarioResponse update(
      Long callerId, Long vsumId, Long scenarioId, ScenarioPutRequest request) {
    findEditableVsum(callerId, vsumId);
    VsumScenario scenario = findScenario(scenarioId, vsumId);
    scenario.setName(request.name());
    scenario.setSteps(new ArrayList<>(request.steps()));
    // Flushed so that the response shows the new update time, which is set when the row is written.
    return toResponse(scenarioRepository.saveAndFlush(scenario));
  }

  /**
   * Deletes a scenario of the given VSUM.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param scenarioId the scenario ID
   * @throws UnauthorizedException if the caller does not exist or was removed
   * @throws NotFoundException if the VSUM or the scenario does not exist, or the scenario belongs
   *     to another VSUM
   * @throws AccessDeniedException if the caller is not a member of the VSUM or only a viewer
   */
  @Transactional
  public void delete(Long callerId, Long vsumId, Long scenarioId) {
    findEditableVsum(callerId, vsumId);
    scenarioRepository.delete(findScenario(scenarioId, vsumId));
  }

  /**
   * Makes the scenarios of the given VSUM equal to those of a history snapshot. Scenarios that
   * still exist are updated by ID, the others are created again with a new ID, and scenarios that
   * are not in the snapshot are deleted. Names and step order are kept; each scenario gets its own
   * copy of the steps. Only scenarios of the given VSUM are read or changed.
   *
   * @param vsum the VSUM being reverted
   * @param snapshot the scenarios of the snapshot; {@code null} if the snapshot was taken before
   *     scenarios were stored, in which case the current scenarios are kept
   */
  @Transactional
  public void restore(Vsum vsum, List<VsumRepresentation.Scenario> snapshot) {
    if (snapshot == null) {
      return;
    }
    Map<Long, VsumScenario> current =
        scenarioRepository.findByVsumIdOrderByIdAsc(vsum.getId()).stream()
            .collect(Collectors.toMap(VsumScenario::getId, Function.identity()));
    List<VsumScenario> restored = new ArrayList<>();
    for (VsumRepresentation.Scenario scenario : snapshot) {
      if (scenario != null) {
        restored.add(restoreOne(vsum, current, scenario));
      }
    }
    scenarioRepository.deleteAll(current.values());
    scenarioRepository.saveAll(restored);
  }

  /**
   * Returns the scenario with the snapshot's ID, removed from {@code current}, or a new one, with
   * the snapshot's name and steps.
   */
  private static VsumScenario restoreOne(
      Vsum vsum, Map<Long, VsumScenario> current, VsumRepresentation.Scenario snapshot) {
    VsumScenario scenario = snapshot.getId() == null ? null : current.remove(snapshot.getId());
    if (scenario == null) {
      scenario = VsumScenario.builder().vsum(vsum).build();
    }
    scenario.setName(snapshot.getName());
    scenario.setSteps(new ArrayList<>(Objects.requireNonNullElse(snapshot.getSteps(), List.of())));
    return scenario;
  }

  private static ScenarioResponse toResponse(VsumScenario scenario) {
    return new ScenarioResponse(
        scenario.getId(),
        scenario.getVsum().getId(),
        scenario.getName(),
        List.copyOf(scenario.getSteps()),
        scenario.getCreatedAt(),
        scenario.getUpdatedAt());
  }

  private VsumScenario findScenario(Long scenarioId, Long vsumId) {
    return scenarioRepository
        .findByIdAndVsumId(scenarioId, vsumId)
        .orElseThrow(() -> new NotFoundException("Scenario"));
  }

  /** Like {@link #findMembership}, but also rejects viewers. */
  private Vsum findEditableVsum(Long callerId, Long vsumId) {
    VsumUser member = findMembership(callerId, vsumId);
    if (!member.getRole().canWrite()) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return member.getVsum();
  }

  private VsumUser findMembership(Long callerId, Long vsumId) {
    userRepository.findByIdAndRemovedAtIsNull(callerId).orElseThrow(UnauthorizedException::new);
    Vsum vsum =
        vsumRepository
            .findByIdAndRemovedAtIsNull(vsumId)
            .orElseThrow(() -> new NotFoundException("VSUM"));
    return vsumUserRepository
        .findByVsumAndUser_IdAndUser_RemovedAtIsNull(vsum, callerId)
        .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));
  }
}
