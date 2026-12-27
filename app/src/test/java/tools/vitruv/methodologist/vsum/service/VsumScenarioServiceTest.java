package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumScenarioRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;

@ExtendWith(MockitoExtension.class)
class VsumScenarioServiceTest {

  private static final Long CALLER_ID = 1L;
  private static final Long VSUM_ID = 10L;
  private static final Long SCENARIO_ID = 100L;

  private static final ScenarioStep CREATE_REGISTER =
      new ScenarioStep(
          "http://persons/1.0", "http://persons/1.0#PersonRegister", null, ChangeKind.CREATED);
  private static final ScenarioStep RENAME_MALE =
      new ScenarioStep(
          "http://persons/1.0",
          "http://persons/1.0/people#Male",
          "http://persons/1.0#Person.name",
          ChangeKind.ATTRIBUTE_REPLACED);
  private static final ScenarioStep DELETE_PERSON =
      new ScenarioStep("http://persons/1.0", "http://persons/1.0#Person", null, ChangeKind.DELETED);

  @InjectMocks VsumScenarioService service;
  @Mock VsumScenarioRepository scenarioRepository;
  @Mock VsumRepository vsumRepository;
  @Mock UserRepository userRepository;
  @Mock VsumUserRepository vsumUserRepository;
  @Captor ArgumentCaptor<Iterable<VsumScenario>> savedScenarios;

  private User user;
  private Vsum vsum;
  private VsumScenario scenario;

  @BeforeEach
  void setUp() {
    user = User.builder().id(CALLER_ID).email("test@example.com").build();
    vsum = Vsum.builder().id(VSUM_ID).name("Persons").build();
    scenario =
        VsumScenario.builder()
            .id(SCENARIO_ID)
            .vsum(vsum)
            .name("Register a family")
            .steps(List.of(CREATE_REGISTER, RENAME_MALE))
            .build();
  }

  // ── findAll ──────────────────────────────────────────────────────────────

  @Test
  void findAll_returnsScenariosWithTheirStepsInOrder() {
    stubMember(VsumRole.MEMBER);
    when(scenarioRepository.findByVsumIdOrderByIdAsc(VSUM_ID)).thenReturn(List.of(scenario));

    List<ScenarioResponse> result = service.findAll(CALLER_ID, VSUM_ID);

    assertThat(result).hasSize(1);
    ScenarioResponse response = result.get(0);
    assertThat(response.id()).isEqualTo(SCENARIO_ID);
    assertThat(response.vsumId()).isEqualTo(VSUM_ID);
    assertThat(response.name()).isEqualTo("Register a family");
    assertThat(response.steps()).containsExactly(CREATE_REGISTER, RENAME_MALE);
  }

  @Test
  void findAll_returnsScenarios_whenCallerIsAViewer() {
    stubMember(VsumRole.VIEWER);
    when(scenarioRepository.findByVsumIdOrderByIdAsc(VSUM_ID)).thenReturn(List.of(scenario));

    assertThat(service.findAll(CALLER_ID, VSUM_ID)).hasSize(1);
  }

  @Test
  void findAll_throwsAccessDenied_whenCallerIsNotAMember() {
    stubUserAndVsum();
    when(vsumUserRepository.findByVsumAndUser_IdAndUser_RemovedAtIsNull(vsum, CALLER_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findAll(CALLER_ID, VSUM_ID))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessage(USER_DOES_NOT_HAVE_ACCESS);
    verify(scenarioRepository, never()).findByVsumIdOrderByIdAsc(any());
  }

  @Test
  void findAll_throwsUnauthorized_whenCallerIsUnknownOrRemoved() {
    when(userRepository.findByIdAndRemovedAtIsNull(CALLER_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findAll(CALLER_ID, VSUM_ID))
        .isInstanceOf(UnauthorizedException.class);
  }

  @Test
  void findAll_throwsNotFound_whenVsumIsMissingOrInTheTrash() {
    when(userRepository.findByIdAndRemovedAtIsNull(CALLER_ID)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(VSUM_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findAll(CALLER_ID, VSUM_ID))
        .isInstanceOf(NotFoundException.class);
  }

  // ── create ───────────────────────────────────────────────────────────────

  @Test
  void create_savesTheScenarioWithItsStepsInOrder() {
    stubMember(VsumRole.MEMBER);
    stubSaveReturnsArgument();

    ScenarioResponse response =
        service.create(
            CALLER_ID,
            VSUM_ID,
            new ScenarioPostRequest("Rename", List.of(RENAME_MALE, CREATE_REGISTER)));

    ArgumentCaptor<VsumScenario> saved = ArgumentCaptor.forClass(VsumScenario.class);
    verify(scenarioRepository).save(saved.capture());
    assertThat(saved.getValue().getVsum()).isSameAs(vsum);
    assertThat(saved.getValue().getName()).isEqualTo("Rename");
    assertThat(saved.getValue().getSteps()).containsExactly(RENAME_MALE, CREATE_REGISTER);
    assertThat(response.vsumId()).isEqualTo(VSUM_ID);
    assertThat(response.steps()).containsExactly(RENAME_MALE, CREATE_REGISTER);
  }

  @Test
  void create_acceptsAScenarioWithoutSteps() {
    stubMember(VsumRole.OWNER);
    stubSaveReturnsArgument();

    ScenarioResponse response =
        service.create(CALLER_ID, VSUM_ID, new ScenarioPostRequest("Empty", List.of()));

    assertThat(response.steps()).isEmpty();
  }

  @Test
  void create_throwsAccessDenied_whenCallerIsAViewer() {
    stubMember(VsumRole.VIEWER);
    ScenarioPostRequest request = new ScenarioPostRequest("Rename", List.of(RENAME_MALE));

    assertThatThrownBy(() -> service.create(CALLER_ID, VSUM_ID, request))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessage(USER_DOES_NOT_HAVE_ACCESS);
    verify(scenarioRepository, never()).save(any());
  }

  // ── update ───────────────────────────────────────────────────────────────

  @Test
  void update_replacesNameAndSteps_keepingTheNewOrder() {
    stubMember(VsumRole.MEMBER);
    when(scenarioRepository.findByIdAndVsumId(SCENARIO_ID, VSUM_ID))
        .thenReturn(Optional.of(scenario));
    when(scenarioRepository.saveAndFlush(scenario)).thenReturn(scenario);

    ScenarioResponse response =
        service.update(
            CALLER_ID,
            VSUM_ID,
            SCENARIO_ID,
            new ScenarioPutRequest(
                "Reordered", List.of(DELETE_PERSON, RENAME_MALE, CREATE_REGISTER)));

    assertThat(scenario.getName()).isEqualTo("Reordered");
    assertThat(scenario.getSteps()).containsExactly(DELETE_PERSON, RENAME_MALE, CREATE_REGISTER);
    assertThat(response.steps()).containsExactly(DELETE_PERSON, RENAME_MALE, CREATE_REGISTER);
  }

  @Test
  void update_throwsNotFound_whenScenarioBelongsToAnotherVsum() {
    stubMember(VsumRole.MEMBER);
    when(scenarioRepository.findByIdAndVsumId(SCENARIO_ID, VSUM_ID)).thenReturn(Optional.empty());
    ScenarioPutRequest request = new ScenarioPutRequest("Other", List.of());

    assertThatThrownBy(() -> service.update(CALLER_ID, VSUM_ID, SCENARIO_ID, request))
        .isInstanceOf(NotFoundException.class);
    verify(scenarioRepository, never()).saveAndFlush(any());
  }

  @Test
  void update_throwsAccessDenied_whenCallerIsAViewer() {
    stubMember(VsumRole.VIEWER);
    ScenarioPutRequest request = new ScenarioPutRequest("Other", List.of());

    assertThatThrownBy(() -> service.update(CALLER_ID, VSUM_ID, SCENARIO_ID, request))
        .isInstanceOf(AccessDeniedException.class);
    verify(scenarioRepository, never()).findByIdAndVsumId(any(), any());
    verify(scenarioRepository, never()).saveAndFlush(any());
  }

  // ── delete ───────────────────────────────────────────────────────────────

  @Test
  void delete_removesTheScenario() {
    stubMember(VsumRole.OWNER);
    when(scenarioRepository.findByIdAndVsumId(SCENARIO_ID, VSUM_ID))
        .thenReturn(Optional.of(scenario));

    service.delete(CALLER_ID, VSUM_ID, SCENARIO_ID);

    verify(scenarioRepository).delete(scenario);
  }

  @Test
  void delete_throwsNotFound_whenScenarioBelongsToAnotherVsum() {
    stubMember(VsumRole.OWNER);
    when(scenarioRepository.findByIdAndVsumId(SCENARIO_ID, VSUM_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.delete(CALLER_ID, VSUM_ID, SCENARIO_ID))
        .isInstanceOf(NotFoundException.class);
    verify(scenarioRepository, never()).delete(any());
  }

  @Test
  void delete_throwsAccessDenied_whenCallerIsAViewer() {
    stubMember(VsumRole.VIEWER);

    assertThatThrownBy(() -> service.delete(CALLER_ID, VSUM_ID, SCENARIO_ID))
        .isInstanceOf(AccessDeniedException.class);
    verify(scenarioRepository, never()).delete(any());
  }

  // ── helpers ──────────────────────────────────────────────────────────────

  private void stubUserAndVsum() {
    when(userRepository.findByIdAndRemovedAtIsNull(CALLER_ID)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(VSUM_ID)).thenReturn(Optional.of(vsum));
  }

  private void stubMember(VsumRole role) {
    stubUserAndVsum();
    VsumUser member = VsumUser.builder().vsum(vsum).user(user).role(role).build();
    when(vsumUserRepository.findByVsumAndUser_IdAndUser_RemovedAtIsNull(vsum, CALLER_ID))
        .thenReturn(Optional.of(member));
  }

  // ── restore ──────────────────────────────────────────────────────────────

  @Test
  void restore_keepsTheCurrentScenarios_whenTheSnapshotHasNoScenarioData() {
    service.restore(vsum, null);

    verifyNoInteractions(scenarioRepository);
  }

  @Test
  void restore_givesEveryScenarioItsOwnCopyOfTheSteps() {
    List<ScenarioStep> snapshotSteps = new ArrayList<>(List.of(DELETE_PERSON, CREATE_REGISTER));
    VsumRepresentation.Scenario snapshot =
        VsumRepresentation.Scenario.builder()
            .id(SCENARIO_ID)
            .name("Restored")
            .steps(snapshotSteps)
            .build();
    when(scenarioRepository.findByVsumIdOrderByIdAsc(VSUM_ID)).thenReturn(List.of(scenario));

    service.restore(vsum, List.of(snapshot));

    verify(scenarioRepository).saveAll(savedScenarios.capture());
    assertThat(savedScenarios.getValue()).containsExactly(scenario);
    assertThat(scenario.getName()).isEqualTo("Restored");
    assertThat(scenario.getSteps())
        .containsExactly(DELETE_PERSON, CREATE_REGISTER)
        .isNotSameAs(snapshotSteps);
    snapshotSteps.clear();
    assertThat(scenario.getSteps()).containsExactly(DELETE_PERSON, CREATE_REGISTER);
  }

  @Test
  void restore_createsAScenarioOfTheVsumAgain_whenItsIdIsNotAmongTheVsumsScenarios() {
    VsumRepresentation.Scenario snapshot =
        VsumRepresentation.Scenario.builder().id(999L).name("Gone").steps(null).build();
    when(scenarioRepository.findByVsumIdOrderByIdAsc(VSUM_ID)).thenReturn(List.of());

    service.restore(vsum, List.of(snapshot));

    verify(scenarioRepository).saveAll(savedScenarios.capture());
    assertThat(savedScenarios.getValue())
        .singleElement()
        .satisfies(
            created -> {
              assertThat(created.getId()).isNull();
              assertThat(created.getVsum()).isSameAs(vsum);
              assertThat(created.getName()).isEqualTo("Gone");
              assertThat(created.getSteps()).isEmpty();
            });
    verify(scenarioRepository, never()).findById(any());
  }

  private void stubSaveReturnsArgument() {
    when(scenarioRepository.save(any(VsumScenario.class)))
        .thenAnswer(invocation -> invocation.getArgument(0));
  }
}
