package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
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
