package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.VSUM_HISTORY_ID_NOT_FOUND_ERROR;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.general.event.VsumChangedByUserEvent;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumSyncChangesPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumHistoryResponse;
import tools.vitruv.methodologist.vsum.mapper.LowCodeReactionRequestMapper;
import tools.vitruv.methodologist.vsum.mapper.VsumHistoryMapper;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumHistory;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.VsumHistoryRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumScenarioRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;

@ExtendWith(MockitoExtension.class)
class VsumHistoryServiceTest {

  /** Not the default of 5 minutes, so that a hard-coded interval fails the tests. */
  private static final Duration COLLABORATION_INTERVAL = Duration.ofSeconds(90);

  private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

  @Mock VsumHistoryRepository vsumHistoryRepository;
  @Mock VsumHistoryMapper vsumHistoryMapper;
  @Mock UserRepository userRepository;
  @Mock VsumUserRepository vsumUserRepository;
  @Mock VsumSyncService vsumSyncService;
  @Mock LowCodeReactionRequestMapper lowCodeReactionRequestMapper;
  @Mock ApplicationEventPublisher applicationEventPublisher;
  @Mock VsumScenarioRepository vsumScenarioRepository;
  @Mock VsumScenarioService vsumScenarioService;

  private VsumHistoryService service;

  @BeforeEach
  void setUp() {
    service =
        new VsumHistoryService(
            vsumHistoryRepository,
            vsumHistoryMapper,
            5L,
            COLLABORATION_INTERVAL,
            userRepository,
            vsumUserRepository,
            vsumSyncService,
            lowCodeReactionRequestMapper,
            applicationEventPublisher,
            vsumScenarioRepository,
            vsumScenarioService,
            Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @Test
  void create_savesSnapshot_withMappedRepresentation_andNoDeletion_whenCountEqualsLimit() {
    Vsum vsum = new Vsum();
    vsum.setId(1L);
    User creator = new User();
    creator.setEmail("u@ex.com");
    VsumRepresentation vsumRepresentation = new VsumRepresentation();

    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(5L);
    when(vsumHistoryMapper.toVsumRepresentation(vsum, List.of())).thenReturn(vsumRepresentation);
    when(vsumHistoryRepository.save(any(VsumHistory.class))).thenAnswer(inv -> inv.getArgument(0));

    VsumHistory saved = service.create(vsum, creator);

    verify(vsumHistoryRepository, never()).findTopByVsumOrderByCreatedAtAscIdAsc(any());
    verify(vsumHistoryRepository, never()).delete(any(VsumHistory.class));

    ArgumentCaptor<VsumHistory> cap = ArgumentCaptor.forClass(VsumHistory.class);
    verify(vsumHistoryRepository).save(cap.capture());
    VsumHistory toSave = cap.getValue();

    assertThat(toSave.getVsum()).isSameAs(vsum);
    assertThat(toSave.getCreator()).isSameAs(creator);
    assertThat(toSave.getRepresentation()).isEqualTo(vsumRepresentation);
    assertThat(toSave.isCollaborationWriteback()).isFalse();
    assertThat(toSave.getCreatedAt()).isEqualTo(NOW);

    assertThat(saved).isSameAs(toSave);
  }

  @Test
  void create_deletesOldest_whenCountExceedsLimit_andThenSaves() {
    Vsum vsum = new Vsum();
    vsum.setId(2L);
    User creator = new User();
    creator.setEmail("u@ex.com");
    VsumRepresentation vsumRepresentation = new VsumRepresentation();

    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(6L);
    VsumHistory oldest = VsumHistory.builder().id(99L).vsum(vsum).build();
    when(vsumHistoryRepository.findTopByVsumOrderByCreatedAtAscIdAsc(vsum))
        .thenReturn(Optional.of(oldest));

    when(vsumHistoryMapper.toVsumRepresentation(vsum, List.of())).thenReturn(vsumRepresentation);
    when(vsumHistoryRepository.save(any(VsumHistory.class))).thenAnswer(inv -> inv.getArgument(0));

    VsumHistory saved = service.create(vsum, creator);

    verify(vsumHistoryRepository).findTopByVsumOrderByCreatedAtAscIdAsc(vsum);
    verify(vsumHistoryRepository).delete(oldest);

    ArgumentCaptor<VsumHistory> cap = ArgumentCaptor.forClass(VsumHistory.class);
    verify(vsumHistoryRepository).save(cap.capture());
    assertThat(cap.getValue().getRepresentation()).isEqualTo(vsumRepresentation);
    assertThat(saved).isSameAs(cap.getValue());
  }

  @Test
  void create_overLimit_butNoTopFound_skipsDeletion_andStillSaves() {
    Vsum vsum = new Vsum();
    vsum.setId(3L);
    User creator = new User();
    creator.setEmail("u@ex.com");
    VsumRepresentation vsumRepresentation = new VsumRepresentation();

    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(10L);
    when(vsumHistoryRepository.findTopByVsumOrderByCreatedAtAscIdAsc(vsum))
        .thenReturn(Optional.empty());
    when(vsumHistoryMapper.toVsumRepresentation(vsum, List.of())).thenReturn(vsumRepresentation);
    when(vsumHistoryRepository.save(any(VsumHistory.class))).thenAnswer(inv -> inv.getArgument(0));

    VsumHistory saved = service.create(vsum, creator);

    verify(vsumHistoryRepository).findTopByVsumOrderByCreatedAtAscIdAsc(vsum);
    verify(vsumHistoryRepository, never()).delete(any());

    verify(vsumHistoryRepository).save(any(VsumHistory.class));
    assertThat(saved.getRepresentation()).isEqualTo(vsumRepresentation);
    assertThat(saved.getVsum()).isSameAs(vsum);
    assertThat(saved.getCreator()).isSameAs(creator);
  }

  @Test
  void create_withZeroLimit_deletesOldestWhenAnyExists_thenSaves() {
    service =
        new VsumHistoryService(
            vsumHistoryRepository,
            vsumHistoryMapper,
            0L,
            COLLABORATION_INTERVAL,
            null,
            null,
            null,
            null,
            null,
            vsumScenarioRepository,
            null,
            Clock.fixed(NOW, ZoneOffset.UTC));

    Vsum vsum = new Vsum();
    vsum.setId(4L);
    User creator = new User();
    creator.setEmail("u@ex.com");
    VsumRepresentation vsumRepresentation = new VsumRepresentation();

    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(1L);
    VsumHistory oldest = VsumHistory.builder().id(7L).vsum(vsum).build();
    when(vsumHistoryRepository.findTopByVsumOrderByCreatedAtAscIdAsc(vsum))
        .thenReturn(Optional.of(oldest));
    when(vsumHistoryMapper.toVsumRepresentation(vsum, List.of())).thenReturn(vsumRepresentation);
    when(vsumHistoryRepository.save(any(VsumHistory.class))).thenAnswer(inv -> inv.getArgument(0));

    VsumHistory saved = service.create(vsum, creator);

    verify(vsumHistoryRepository).delete(oldest);
    verify(vsumHistoryRepository).save(any(VsumHistory.class));
    assertThat(saved.getRepresentation()).isEqualTo(vsumRepresentation);
  }

  @Test
  void createBeforeCollaborationWriteback_savesAMarkedSnapshotOfTheOwner_whenTheVsumHasNone() {
    User owner = new User();
    Vsum vsum = new Vsum();
    vsum.setUser(owner);
    VsumRepresentation vsumRepresentation = new VsumRepresentation();
    when(vsumHistoryRepository.findTopByVsumAndCreatedAtNotNullOrderByCreatedAtDescIdDesc(vsum))
        .thenReturn(Optional.empty());
    when(vsumHistoryMapper.toVsumRepresentation(vsum, List.of())).thenReturn(vsumRepresentation);

    service.createBeforeCollaborationWriteback(vsum);

    ArgumentCaptor<VsumHistory> saved = ArgumentCaptor.forClass(VsumHistory.class);
    verify(vsumHistoryRepository).save(saved.capture());
    assertThat(saved.getValue().getVsum()).isSameAs(vsum);
    assertThat(saved.getValue().getCreator()).isSameAs(owner);
    assertThat(saved.getValue().getRepresentation()).isSameAs(vsumRepresentation);
    assertThat(saved.getValue().isCollaborationWriteback()).isTrue();
    assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW);
  }

  @Test
  void createBeforeCollaborationWriteback_savesNothing_whenTheLatestWritebackSnapshotIsRecent() {
    Vsum vsum = new Vsum();
    when(vsumHistoryRepository.findTopByVsumAndCreatedAtNotNullOrderByCreatedAtDescIdDesc(vsum))
        .thenReturn(Optional.of(latest(NOW.minus(COLLABORATION_INTERVAL).plusMillis(1), true)));

    service.createBeforeCollaborationWriteback(vsum);

    verifyNoMoreInteractions(vsumHistoryRepository);
    verifyNoInteractions(vsumHistoryMapper);
  }

  @Test
  void createBeforeCollaborationWriteback_saves_whenTheLatestWritebackSnapshotIsAnIntervalOld() {
    Vsum vsum = new Vsum();
    vsum.setUser(new User());
    when(vsumHistoryRepository.findTopByVsumAndCreatedAtNotNullOrderByCreatedAtDescIdDesc(vsum))
        .thenReturn(Optional.of(latest(NOW.minus(COLLABORATION_INTERVAL), true)));

    service.createBeforeCollaborationWriteback(vsum);

    verify(vsumHistoryRepository).save(any(VsumHistory.class));
  }

  @Test
  void createBeforeCollaborationWriteback_saves_whenTheLatestSnapshotIsFromAUserChange() {
    Vsum vsum = new Vsum();
    vsum.setUser(new User());
    when(vsumHistoryRepository.findTopByVsumAndCreatedAtNotNullOrderByCreatedAtDescIdDesc(vsum))
        .thenReturn(Optional.of(latest(NOW.minusSeconds(1), false)));

    service.createBeforeCollaborationWriteback(vsum);

    verify(vsumHistoryRepository).save(any(VsumHistory.class));
  }

  @Test
  void createBeforeCollaborationWriteback_deletesTheOldest_whenCountExceedsLimit() {
    Vsum vsum = new Vsum();
    vsum.setUser(new User());
    when(vsumHistoryRepository.findTopByVsumAndCreatedAtNotNullOrderByCreatedAtDescIdDesc(vsum))
        .thenReturn(Optional.empty());
    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(6L);
    VsumHistory oldest = VsumHistory.builder().id(1L).vsum(vsum).build();
    when(vsumHistoryRepository.findTopByVsumOrderByCreatedAtAscIdAsc(vsum))
        .thenReturn(Optional.of(oldest));

    service.createBeforeCollaborationWriteback(vsum);

    verify(vsumHistoryRepository).delete(oldest);
    verify(vsumHistoryRepository).save(any(VsumHistory.class));
  }

  private static VsumHistoryRepository.LatestSnapshot latest(
      Instant createdAt, boolean collaborationWriteback) {
    return new VsumHistoryRepository.LatestSnapshot() {
      @Override
      public Instant getCreatedAt() {
        return createdAt;
      }

      @Override
      public boolean isCollaborationWriteback() {
        return collaborationWriteback;
      }
    };
  }

  @Test
  void collaborationInterval_isReadFromItsProperty() {
    new ApplicationContextRunner()
        .withInitializer(
            context ->
                context
                    .getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
        .withPropertyValues("vsum.history.limit=5", "vsum.history.collaboration-interval=90s")
        .withBean(VsumHistoryRepository.class, () -> vsumHistoryRepository)
        .withBean(VsumHistoryMapper.class, () -> vsumHistoryMapper)
        .withBean(UserRepository.class, () -> userRepository)
        .withBean(VsumUserRepository.class, () -> vsumUserRepository)
        .withBean(VsumSyncService.class, () -> vsumSyncService)
        .withBean(LowCodeReactionRequestMapper.class, () -> lowCodeReactionRequestMapper)
        .withBean(ApplicationEventPublisher.class, () -> applicationEventPublisher)
        .withBean(VsumScenarioRepository.class, () -> vsumScenarioRepository)
        .withBean(VsumScenarioService.class, () -> vsumScenarioService)
        .withBean(VsumHistoryService.class)
        .run(
            context ->
                assertThat(context.getBean(VsumHistoryService.class))
                    .extracting("collaborationInterval")
                    .isEqualTo(Duration.ofSeconds(90)));
  }

  @Test
  void findAllByVsumId_returnsMappedList_whenHistoriesExist() {
    Long callerId = 1L;
    Long vsumId = 42L;
    VsumHistory h1 = VsumHistory.builder().id(1L).build();
    VsumHistory h2 = VsumHistory.builder().id(2L).build();

    when(vsumHistoryRepository.getVsumHistories(vsumId, callerId)).thenReturn(List.of(h1, h2));

    VsumHistoryResponse r1 = VsumHistoryResponse.builder().id(1L).build();
    VsumHistoryResponse r2 = VsumHistoryResponse.builder().id(2L).build();

    when(vsumHistoryMapper.toVsumHistoryResponse(h1)).thenReturn(r1);
    when(vsumHistoryMapper.toVsumHistoryResponse(h2)).thenReturn(r2);

    List<VsumHistoryResponse> result = service.findAllByVsumId(callerId, vsumId);

    assertThat(result).containsExactly(r1, r2);
    verify(vsumHistoryRepository).getVsumHistories(vsumId, callerId);
    verify(vsumHistoryMapper).toVsumHistoryResponse(h1);
    verify(vsumHistoryMapper).toVsumHistoryResponse(h2);
  }

  @Test
  void findAllByVsumId_returnsEmptyList_whenNoHistoriesExist() {
    Long vsumId = 777L;
    Long callerId = 1L;

    when(vsumHistoryRepository.getVsumHistories(vsumId, callerId)).thenReturn(List.of());

    List<VsumHistoryResponse> result = service.findAllByVsumId(callerId, vsumId);

    assertThat(result).isEmpty();
    verify(vsumHistoryRepository).getVsumHistories(vsumId, callerId);
    verify(vsumHistoryMapper, never()).toVsumHistoryResponse(any(VsumHistory.class));
  }

  @Test
  void revert_throwsAccessDenied_whenCallerNotFoundOrInactive() {
    Long callerId = 99L;
    Long historyId = 10L;

    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.revert(callerId, historyId))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(USER_DOES_NOT_HAVE_ACCESS);

    verify(vsumHistoryRepository, never()).findById(any());
    verify(vsumUserRepository, never())
        .findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(any(), any());
    verify(vsumSyncService, never()).applySyncChanges(any(), any(), any(), anyBoolean());
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void revert_throwsNotFound_whenHistoryEntryDoesNotExist() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Long historyId = 11L;
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.revert(callerId, historyId))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_HISTORY_ID_NOT_FOUND_ERROR);

    verify(vsumUserRepository, never())
        .findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(any(), any());
    verify(vsumSyncService, never()).applySyncChanges(any(), any(), any(), anyBoolean());
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void revert_throwsAccessDenied_whenCallerHasNoAccessToVsumOfHistory() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(100L);

    Long historyId = 12L;
    VsumHistory history = VsumHistory.builder().id(historyId).vsum(vsum).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.revert(callerId, historyId))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(USER_DOES_NOT_HAVE_ACCESS);

    verify(vsumSyncService, never()).applySyncChanges(any(), any(), any(), anyBoolean());
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void revert_throwsAccessDenied_whenCallerIsAViewer() {
    Long callerId = 1L;
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(new User()));
    Vsum vsum = new Vsum();
    vsum.setId(100L);
    Long historyId = 12L;
    when(vsumHistoryRepository.findById(historyId))
        .thenReturn(Optional.of(VsumHistory.builder().id(historyId).vsum(vsum).build()));
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.VIEWER).build()));

    assertThatThrownBy(() -> service.revert(callerId, historyId))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(USER_DOES_NOT_HAVE_ACCESS);

    verify(vsumSyncService, never()).applySyncChanges(any(), any(), any(), anyBoolean());
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void revert_createsAuditSnapshot_thenAppliesRecordedChanges_withoutCreatingHistoryAgain() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(101L);

    VsumRepresentation.MetaModelRelation rel =
        VsumRepresentation.MetaModelRelation.builder()
            .sourceId(1L)
            .targetId(2L)
            .relationFileStorage(9L)
            .build();

    VsumRepresentation rep =
        VsumRepresentation.builder()
            .metaModels(Set.of(1L, 2L, 3L))
            .metaModelsRealation(Set.of(rel))
            .build();

    Long historyId = 13L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    VsumSyncChangesPutRequest applied = reqCap.getValue();
    assertThat(applied.getMetaModelIds()).containsExactlyInAnyOrder(1L, 2L, 3L);
    assertThat(applied.getMetaModelRelationRequests())
        .hasSize(1)
        .first()
        .satisfies(
            r -> {
              assertThat(r.getSourceId()).isEqualTo(1L);
              assertThat(r.getTargetId()).isEqualTo(2L);
              assertThat(r.getReactionFileId()).isEqualTo(9L);
            });
    verify(applicationEventPublisher).publishEvent(new VsumChangedByUserEvent(101L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  @Test
  void create_snapshotsTheScenariosOfTheVsum() {
    Vsum vsum = new Vsum();
    vsum.setId(5L);
    List<VsumScenario> scenarios = List.of(VsumScenario.builder().id(50L).build());
    VsumRepresentation vsumRepresentation = new VsumRepresentation();
    when(vsumScenarioRepository.findByVsumIdOrderByIdAsc(5L)).thenReturn(scenarios);
    when(vsumHistoryMapper.toVsumRepresentation(vsum, scenarios)).thenReturn(vsumRepresentation);

    VsumHistory saved = service.create(vsum, new User());

    assertThat(saved.getRepresentation()).isSameAs(vsumRepresentation);
  }

  @Test
  void revert_takesTheAuditSnapshot_thenAppliesTheChanges_thenRestoresTheScenarios() {
    Long callerId = 1L;
    User user = new User();
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    Vsum vsum = new Vsum();
    vsum.setId(103L);
    List<VsumRepresentation.Scenario> scenarios =
        List.of(VsumRepresentation.Scenario.builder().id(7L).name("s").steps(List.of()).build());
    Long historyId = 16L;
    when(vsumHistoryRepository.findById(historyId))
        .thenReturn(
            Optional.of(
                VsumHistory.builder()
                    .id(historyId)
                    .vsum(vsum)
                    .representation(VsumRepresentation.builder().scenarios(scenarios).build())
                    .build()));
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    InOrder order = inOrder(vsumHistoryRepository, vsumSyncService, vsumScenarioService);
    order.verify(vsumHistoryRepository).save(any(VsumHistory.class));
    order
        .verify(vsumSyncService)
        .applySyncChanges(eq(vsum), eq(user), any(VsumSyncChangesPutRequest.class), eq(false));
    order.verify(vsumScenarioService).restore(vsum, scenarios);
  }

  @Test
  void revert_keepsTheEntryRevertedTo_whenTheAuditSnapshotExceedsTheLimit() {
    Long callerId = 1L;
    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    Vsum vsum = new Vsum();
    vsum.setId(102L);
    Long historyId = 14L;
    VsumHistory history =
        VsumHistory.builder()
            .id(historyId)
            .vsum(vsum)
            .representation(new VsumRepresentation())
            .build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.OWNER).build()));
    when(vsumHistoryRepository.countByVsum(vsum)).thenReturn(6L);
    VsumHistory oldestOther = VsumHistory.builder().id(15L).vsum(vsum).build();
    when(vsumHistoryRepository.findTopByVsumAndIdNotOrderByCreatedAtAscIdAsc(vsum, historyId))
        .thenReturn(Optional.of(oldestOther));

    service.revert(callerId, historyId);

    verify(vsumHistoryRepository).delete(oldestOther);
    verify(vsumHistoryRepository, never()).findTopByVsumOrderByCreatedAtAscIdAsc(any());
    ArgumentCaptor<VsumHistory> saved = ArgumentCaptor.forClass(VsumHistory.class);
    verify(vsumHistoryRepository).save(saved.capture());
    assertThat(saved.getValue().getCreator()).isSameAs(user);
    assertThat(saved.getValue().isCollaborationWriteback()).isFalse();
  }

  @Test
  void revert_publishesNoChangeEvent_whenApplyingTheRecordedChangesFails() {
    Long callerId = 1L;
    User user = new User();
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    Vsum vsum = new Vsum();
    vsum.setId(102L);
    Long historyId = 14L;
    when(vsumHistoryRepository.findById(historyId))
        .thenReturn(
            Optional.of(
                VsumHistory.builder()
                    .id(historyId)
                    .vsum(vsum)
                    .representation(new VsumRepresentation())
                    .build()));
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));
    doThrow(new NotFoundException("meta model gone"))
        .when(vsumSyncService)
        .applySyncChanges(eq(vsum), eq(user), any(VsumSyncChangesPutRequest.class), eq(false));

    assertThatThrownBy(() -> service.revert(callerId, historyId))
        .isInstanceOf(NotFoundException.class);

    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void revert_mapsNullCollectionsToEmptyLists() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(102L);

    VsumRepresentation rep =
        VsumRepresentation.builder().metaModels(null).metaModelsRealation(null).build();

    Long historyId = 14L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    VsumSyncChangesPutRequest applied = reqCap.getValue();
    assertThat(applied.getMetaModelIds()).isNotNull().isEmpty();
    assertThat(applied.getMetaModelRelationRequests()).isNotNull().isEmpty();
  }

  @Test
  void revert_filtersNullRelationsWhileMapping() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(103L);

    VsumRepresentation.MetaModelRelation r1 =
        VsumRepresentation.MetaModelRelation.builder()
            .sourceId(10L)
            .targetId(20L)
            .relationFileStorage(30L)
            .build();

    VsumRepresentation rep =
        VsumRepresentation.builder()
            .metaModels(Set.of(10L, 20L))
            .metaModelsRealation(new HashSet<>(java.util.Arrays.asList(null, r1)))
            .build();

    Long historyId = 15L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    assertThat(reqCap.getValue().getMetaModelRelationRequests()).hasSize(1);
  }

  @Test
  void revert_mapsViewsToViewRequests_whenRepresentationContainsViews() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(104L);

    VsumRepresentation.View view1 =
        VsumRepresentation.View.builder()
            .id(7L)
            .name("Brake")
            .description("brake components")
            .fileStorageId(10L)
            .metaModelIds(List.of(1L, 2L))
            .build();
    // a view of a snapshot taken before views had names
    VsumRepresentation.View view2 =
        VsumRepresentation.View.builder().fileStorageId(20L).metaModelIds(List.of(3L)).build();
    VsumRepresentation.View view3 =
        VsumRepresentation.View.builder()
            .id(8L)
            .name("Doors")
            .fileStorageId(30L)
            .metaModelIds(List.of(4L))
            .build();

    VsumRepresentation rep =
        VsumRepresentation.builder()
            .metaModels(Set.of())
            .metaModelsRealation(Set.of())
            .views(new HashSet<>(Set.of(view1, view2, view3)))
            .build();

    Long historyId = 16L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    VsumSyncChangesPutRequest applied = reqCap.getValue();
    assertThat(applied.getViewRequests()).hasSize(3);
    assertThat(applied.getViewRequests())
        .anySatisfy(
            v -> {
              assertThat(v.getId()).isEqualTo(7L);
              assertThat(v.getName()).isEqualTo("Brake");
              assertThat(v.getDescription()).isEqualTo("brake components");
              assertThat(v.getFileStorageId()).isEqualTo(10L);
              assertThat(v.getMetaModelIds()).containsExactlyInAnyOrder(1L, 2L);
            });
    assertThat(applied.getViewRequests())
        .anySatisfy(
            v -> {
              assertThat(v.getId()).isNull();
              assertThat(v.getName()).isNull();
              // keeps the current description, as the snapshot predates descriptions
              assertThat(v.getDescription()).isNull();
              assertThat(v.getFileStorageId()).isEqualTo(20L);
              assertThat(v.getMetaModelIds()).containsExactly(3L);
            });
    assertThat(applied.getViewRequests())
        .anySatisfy(
            v -> {
              assertThat(v.getId()).isEqualTo(8L);
              assertThat(v.getName()).isEqualTo("Doors");
              // removes a description added after the snapshot
              assertThat(v.getDescription()).isEmpty();
              assertThat(v.getFileStorageId()).isEqualTo(30L);
            });
  }

  @Test
  void revert_mapsNullViewsToEmptyViewRequests() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(105L);

    VsumRepresentation rep =
        VsumRepresentation.builder().metaModels(null).metaModelsRealation(null).views(null).build();

    Long historyId = 17L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    assertThat(reqCap.getValue().getViewRequests()).isNotNull().isEmpty();
  }

  @Test
  void revert_mapsFineGranularRelations_andAllowsNullCoarseReactionFile() {
    Long callerId = 1L;

    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    Vsum vsum = new Vsum();
    vsum.setId(106L);

    VsumRepresentation.FineGranularMetaModelRelation fg =
        VsumRepresentation.FineGranularMetaModelRelation.builder()
            .sourceId("Component")
            .targetId("Class")
            .reactionFileStorageId(44L)
            .lowCodeReactionTemplate("create_corresponding_root_on_insert_root")
            .lowCodeReactionTemplateParams(java.util.Map.of("model1Alias", "pcm"))
            .build();
    VsumRepresentation.MetaModelRelation rel =
        VsumRepresentation.MetaModelRelation.builder()
            .sourceId(19L)
            .targetId(20L)
            .relationFileStorage(null)
            .fineGranularMetaModelRelationSet(Set.of(fg))
            .build();
    VsumRepresentation rep =
        VsumRepresentation.builder()
            .metaModels(Set.of(19L, 20L))
            .metaModelsRealation(Set.of(rel))
            .build();

    when(lowCodeReactionRequestMapper.map(eq("create_corresponding_root_on_insert_root"), any()))
        .thenReturn(null);

    Long historyId = 18L;
    VsumHistory history =
        VsumHistory.builder().id(historyId).vsum(vsum).representation(rep).build();
    when(vsumHistoryRepository.findById(historyId)).thenReturn(Optional.of(history));
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsum.getId(), callerId))
        .thenReturn(Optional.of(VsumUser.builder().role(VsumRole.MEMBER).build()));

    service.revert(callerId, historyId);

    ArgumentCaptor<VsumSyncChangesPutRequest> reqCap =
        ArgumentCaptor.forClass(VsumSyncChangesPutRequest.class);
    verify(vsumSyncService).applySyncChanges(eq(vsum), eq(user), reqCap.capture(), eq(false));

    VsumSyncChangesPutRequest applied = reqCap.getValue();
    assertThat(applied.getMetaModelRelationRequests())
        .hasSize(1)
        .first()
        .satisfies(
            r -> {
              assertThat(r.getSourceId()).isEqualTo(19L);
              assertThat(r.getTargetId()).isEqualTo(20L);
              assertThat(r.getReactionFileId()).isNull();
              assertThat(r.getFineGranularMetaModelRelationSet()).hasSize(1);
              assertThat(r.getFineGranularMetaModelRelationSet().iterator().next().getSourceId())
                  .isEqualTo("Component");
            });
  }
}
