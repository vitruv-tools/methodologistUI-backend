package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import tools.vitruv.methodologist.apihandler.SetupServiceApiHandler;
import tools.vitruv.methodologist.config.VsumBuildProperties;
import tools.vitruv.methodologist.exception.BuildProblem;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.SetupServiceException;
import tools.vitruv.methodologist.exception.StoredBuildFailureException;
import tools.vitruv.methodologist.exception.VsumBuildingException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.event.VsumPublishStatusChangedEvent;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumBuildResponse;
import tools.vitruv.methodologist.vsum.mapper.VsumBuildMapper;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumBuild;
import tools.vitruv.methodologist.vsum.model.VsumBuildStatus;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.VsumVersion;
import tools.vitruv.methodologist.vsum.model.repository.VsumBuildRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumVersionRepository;

/**
 * Drives {@link VsumBuildService} with a synchronous executor and an in-memory stand-in for the
 * build repository, so every state transition of a build can be observed deterministically.
 */
@ExtendWith(MockitoExtension.class)
class VsumBuildServiceTest {

  private static final String EMAIL = "x@y.com";
  private static final Long VSUM_ID = 7L;
  private static final byte[] JAR = "FAKEJAR".getBytes(StandardCharsets.UTF_8);
  private static final List<String> RULE_SETS = List.of("Prices", "Stock");
  private static final BuildProblem PROBLEM =
      new BuildProblem(
          "REACTIONS", "x.reactions", 3L, 51, 30, "unknown class", null, "Did you mean?", null);

  @Mock private VsumUserRepository vsumUserRepository;
  @Mock private VsumBuildRepository vsumBuildRepository;
  @Mock private VsumVersionRepository vsumVersionRepository;
  @Mock private FileStorageRepository fileStorageRepository;
  @Mock private VsumBuildInputCollector inputCollector;
  @Mock private SetupServiceApiHandler setupServiceApiHandler;
  @Mock private PlatformTransactionManager transactionManager;
  @Mock private ApplicationEventPublisher applicationEventPublisher;

  private final VsumBuildProperties properties = new VsumBuildProperties();
  private final Map<Long, VsumBuild> builds = new LinkedHashMap<>();
  private final AtomicLong ids = new AtomicLong();
  private final List<FileStorage> deletedArtifacts = new ArrayList<>();

  private Vsum vsum;
  private User user;
  private VsumBuildInputs inputs;
  private VsumBuildService service;

  @BeforeEach
  void setUp() {
    properties.setPollIntervalMillis(1);
    properties.setWaitTimeoutSeconds(5);
    properties.setRetentionKeep(5);

    user = new User();
    user.setEmail(EMAIL);
    vsum = new Vsum();
    vsum.setId(VSUM_ID);
    VsumUser member = new VsumUser();
    member.setVsum(vsum);
    member.setUser(user);
    member.setRole(VsumRole.MEMBER);
    lenient()
        .when(
            vsumUserRepository
                .findByVsum_IdAndUser_EmailAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
                    VSUM_ID, EMAIL))
        .thenReturn(Optional.of(member));

    inputs =
        new VsumBuildInputs(
            List.of(fs(1L, "a.ecore", new byte[] {1})),
            List.of(fs(3L, "x.reactions", new byte[] {3})),
            List.of(fs(4L, "rules.ocl", new byte[] {4})),
            List.of(fs(5L, "view.nj", new byte[] {5})));
    lenient().when(inputCollector.collect(vsum)).thenReturn(inputs);
    lenient()
        .when(
            setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenReturn(JAR);

    stubInMemoryRepositories();
    service = newService(Runnable::run);
  }

  @Test
  void requestBuild_throwsAccessDenied_whenCallerIsAViewer() {
    VsumUser viewer = new VsumUser();
    viewer.setVsum(vsum);
    viewer.setUser(user);
    viewer.setRole(VsumRole.VIEWER);
    when(vsumUserRepository
            .findByVsum_IdAndUser_EmailAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
                VSUM_ID, EMAIL))
        .thenReturn(Optional.of(viewer));

    assertThatThrownBy(() -> service.requestBuild(EMAIL, VSUM_ID, false))
        .isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOf(AccessDeniedException.class);

    assertThat(builds).isEmpty();
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void requestBuild_throwsAccessDenied_whenCallerIsNotAMember() {
    assertThatThrownBy(() -> service.requestBuild("other@y.com", VSUM_ID, false))
        .isInstanceOf(AccessDeniedException.class);

    assertThat(builds).isEmpty();
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void generateProject_sendsTheInputsWithoutQueueingABuild() {
    byte[] zip = "ZIP".getBytes(StandardCharsets.UTF_8);
    when(setupServiceApiHandler.generateVsumProjectOrThrow(
            inputs.ecores(), inputs.reactions(), inputs.constraints(), inputs.views()))
        .thenReturn(zip);

    assertThat(service.generateProject(EMAIL, VSUM_ID)).isEqualTo(zip);

    assertThat(builds).isEmpty();
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void generateProject_throwsAccessDenied_whenCallerIsNotAMember() {
    assertThatThrownBy(() -> service.generateProject("other@y.com", VSUM_ID))
        .isInstanceOf(AccessDeniedException.class);

    verify(setupServiceApiHandler, never())
        .generateVsumProjectOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void requestBuild_startsABuild_thatStoresTheJarAsArtifact() {
    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.started()).isTrue();
    assertThat(request.build().getStatus()).isEqualTo(VsumBuildStatus.QUEUED);
    assertThat(request.build().getFingerprint()).isEqualTo(inputs.fingerprint());
    assertThat(request.build().getRequestedBy()).isEqualTo(EMAIL);

    // the synchronous executor has run the build by now
    VsumBuild build = builds.get(request.build().getId());
    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(build.getStartedAt()).isNotNull();
    assertThat(build.getFinishedAt()).isNotNull();
    assertThat(build.getArtifact().getData()).isEqualTo(JAR);
    assertThat(build.getArtifact().getType()).isEqualTo(FileEnumType.VSUM_JAR);
    assertThat(build.getArtifact().getFilename()).isEqualTo(VsumBuildService.ARTIFACT_FILENAME);
    assertThat(build.getArtifact().getUser()).isSameAs(user);
    verify(setupServiceApiHandler)
        .buildVsumJarOrThrow(
            inputs.ecores(), inputs.reactions(), inputs.constraints(), inputs.views());

    VsumBuildResponse response = service.findBuild(EMAIL, VSUM_ID, build.getId());
    assertThat(response.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(response.isArtifactAvailable()).isTrue();
  }

  @Test
  void requestBuild_reusesTheLatestSuccessfulBuildOfTheSameInputs() {
    VsumBuild existing = succeeded(inputs.fingerprint(), Instant.now());

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.started()).isFalse();
    assertThat(request.build().getId()).isEqualTo(existing.getId());
    assertThat(builds).hasSize(1);
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void requestBuild_buildsAgain_whenForced() {
    VsumBuild existing = succeeded(inputs.fingerprint(), Instant.now());

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, true);

    assertThat(request.started()).isTrue();
    assertThat(request.build().getId()).isNotEqualTo(existing.getId());
    assertThat(request.build().isForced()).isTrue();
    assertThat(builds.get(request.build().getId()).getStatus())
        .isEqualTo(VsumBuildStatus.SUCCEEDED);
    verify(setupServiceApiHandler).buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void requestBuild_doesNotBuild_whenInputsChangedButAnOlderArtifactExists() {
    succeeded("0000000000000000000000000000000000000000000000000000000000000000", Instant.now());

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.started()).isTrue();
    assertThat(builds).hasSize(2);
  }

  @Test
  void requestBuild_returnsTheInFlightBuildOfTheSameInputs() {
    VsumBuild running = save(build(inputs.fingerprint(), VsumBuildStatus.RUNNING, false));

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.started()).isFalse();
    assertThat(request.build().getId()).isEqualTo(running.getId());
    assertThat(builds).hasSize(1);
  }

  @Test
  void requestBuild_marksTheBuildFailed_whenTheSetupServiceFails() {
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(new SetupServiceException("boom"));

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    VsumBuild build = builds.get(request.build().getId());
    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(build.getErrorMessage()).isEqualTo("boom");
    assertThat(build.getErrorCode()).isNull();
    assertThat(build.getProblems()).isNull();
    assertThat(build.getArtifact()).isNull();
    assertThat(build.getFinishedAt()).isNotNull();
  }

  @Test
  void requestBuild_storesTheErrorCodeAndProblems_whenTheSetupServiceRejectsTheInputs() {
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(
            new SetupServiceException(
                "rejected", HttpStatus.BAD_REQUEST, "VSUM_REACTIONS_ERROR", List.of(PROBLEM)));

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    VsumBuild build = builds.get(request.build().getId());
    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(build.getErrorMessage()).isEqualTo("rejected");
    assertThat(build.getErrorCode()).isEqualTo("VSUM_REACTIONS_ERROR");
    assertThat(build.getProblems()).containsExactly(PROBLEM);

    VsumBuildResponse response = service.findBuild(EMAIL, VSUM_ID, build.getId());
    assertThat(response.getErrorCode()).isEqualTo("VSUM_REACTIONS_ERROR");
    assertThat(response.getProblems()).containsExactly(PROBLEM);
  }

  @Test
  void buildAndWait_passesOnTheErrorCodeAndProblems_whenTheBuildFailed() {
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(
            new SetupServiceException(
                "rejected", HttpStatus.BAD_REQUEST, "VSUM_BUILD_FAILED", List.of(PROBLEM)));

    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOfSatisfying(
            SetupServiceException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo("VSUM_BUILD_FAILED");
              assertThat(e.getProblems()).containsExactly(PROBLEM);
            });
  }

  @Test
  void requestBuild_marksTheBuildFailed_whenTheQueueIsFull() {
    service =
        newService(
            task -> {
              throw new TaskRejectedException("full");
            });

    assertThatThrownBy(() -> service.requestBuild(EMAIL, VSUM_ID, false))
        .isInstanceOf(VsumBuildingException.class)
        .hasMessageContaining(VsumBuildService.QUEUE_FULL_ERROR);

    assertThat(builds).hasSize(1);
    VsumBuild build = builds.values().iterator().next();
    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(build.getErrorMessage()).isEqualTo(VsumBuildService.QUEUE_FULL_ERROR);
  }

  @Test
  void runBuild_adoptsTheArtifactOfATwin_thatSucceededMeanwhile() {
    VsumBuild twin = succeeded(inputs.fingerprint(), Instant.now());
    VsumBuild queued = save(build(inputs.fingerprint(), VsumBuildStatus.QUEUED, false));

    service.runBuild(queued.getId());

    assertThat(queued.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(queued.getArtifact()).isSameAs(twin.getArtifact());
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void requestBuild_recordsTheConstraintRuleSetsOfTheBuiltInputs() {
    when(inputCollector.collectConstraintRuleSetNames(vsum)).thenReturn(RULE_SETS);

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    VsumBuild build = builds.get(request.build().getId());
    assertThat(build.getConstraintRuleSets()).isEqualTo(RULE_SETS);
    assertThat(service.findBuild(EMAIL, VSUM_ID, build.getId()).getConstraintRuleSets())
        .isEqualTo(RULE_SETS);
  }

  @Test
  void requestBuild_recordsTheRuleSets_ofAReusedBuildThatHasNone() {
    VsumBuild existing = succeeded(inputs.fingerprint(), Instant.now());
    when(inputCollector.collectConstraintRuleSetNames(vsum)).thenReturn(RULE_SETS);

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.started()).isFalse();
    assertThat(request.build().getConstraintRuleSets()).isEqualTo(RULE_SETS);
    assertThat(existing.getConstraintRuleSets()).isEqualTo(RULE_SETS);
  }

  @Test
  void requestBuild_keepsTheRuleSets_ofAReusedBuild() {
    VsumBuild existing = succeeded(inputs.fingerprint(), Instant.now());
    existing.setConstraintRuleSets(List.of("Earlier"));

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(request.build().getConstraintRuleSets()).containsExactly("Earlier");
    verify(inputCollector, never()).collectConstraintRuleSetNames(any());
  }

  @Test
  void runBuild_recordsTheRuleSets_whenItAdoptsTheArtifactOfATwin() {
    succeeded(inputs.fingerprint(), Instant.now());
    VsumBuild queued = save(build(inputs.fingerprint(), VsumBuildStatus.QUEUED, false));
    when(inputCollector.collectConstraintRuleSetNames(vsum)).thenReturn(RULE_SETS);

    service.runBuild(queued.getId());

    assertThat(queued.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(queued.getConstraintRuleSets()).isEqualTo(RULE_SETS);
  }

  @Test
  void runBuild_ignoresBuildsThatAreNoLongerQueued() {
    VsumBuild failed = save(build(inputs.fingerprint(), VsumBuildStatus.FAILED, false));

    service.runBuild(failed.getId());
    service.runBuild(999L);

    assertThat(failed.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    verify(setupServiceApiHandler, never())
        .buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList());
  }

  @Test
  void succeed_keepsOnlyTheNewestArtifacts_perRetention() {
    properties.setRetentionKeep(1);
    VsumBuild old =
        succeeded(
            "1111111111111111111111111111111111111111111111111111111111111111",
            Instant.now().minusSeconds(60));
    FileStorage oldArtifact = old.getArtifact();

    VsumBuildService.BuildRequest request = service.requestBuild(EMAIL, VSUM_ID, false);

    VsumBuild fresh = builds.get(request.build().getId());
    assertThat(fresh.getArtifact()).isNotNull();
    assertThat(old.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(old.getArtifact()).isNull();
    assertThat(deletedArtifacts).containsExactly(oldArtifact);
    verify(fileStorageRepository).delete(oldArtifact);
    assertThat(service.findBuild(EMAIL, VSUM_ID, old.getId()).isArtifactAvailable()).isFalse();
  }

  @Test
  void succeed_doesNotDeleteAnArtifact_anotherBuildStillReferences() {
    properties.setRetentionKeep(1);
    VsumBuild old =
        succeeded(
            "1111111111111111111111111111111111111111111111111111111111111111",
            Instant.now().minusSeconds(60));
    VsumBuild adopter = save(build(old.getFingerprint(), VsumBuildStatus.SUCCEEDED, false));
    adopter.setArtifact(old.getArtifact());
    adopter.setFinishedAt(Instant.now().minusSeconds(30));

    service.requestBuild(EMAIL, VSUM_ID, false);

    // both older builds lose the reference (keep = 1), so the artifact is deleted exactly once
    assertThat(old.getArtifact()).isNull();
    assertThat(adopter.getArtifact()).isNull();
    assertThat(deletedArtifacts).hasSize(1);
  }

  @Test
  void buildAndWait_returnsTheArtifactOfTheFinishedBuild() {
    assertThat(service.buildAndWait(EMAIL, VSUM_ID)).isEqualTo(JAR);
  }

  @Test
  void buildAndWait_throwsSetupServiceException_whenTheBuildFailed() {
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(new SetupServiceException("boom"));

    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOf(SetupServiceException.class)
        .hasMessageContaining("boom");
  }

  @Test
  void buildAndWait_timesOut_whenTheBuildNeverFinishes() {
    properties.setWaitTimeoutSeconds(0);
    service = newService(task -> {});

    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOf(VsumBuildingException.class)
        .hasMessageContaining("did not finish");
  }

  @Test
  void buildAndWait_returnsTheArtifact_whenOnlyTheDatabaseKnowsTheBuildSucceeded() {
    // The worker runs in its own transaction. The build the request created stays QUEUED, like
    // the copy that open-in-view keeps in the request's persistence context.
    service = newService(task -> {});
    when(vsumBuildRepository.findStatusById(anyLong()))
        .thenReturn(Optional.of(VsumBuildStatus.RUNNING))
        .thenReturn(Optional.of(VsumBuildStatus.SUCCEEDED));
    when(vsumBuildRepository.findArtifactDataById(anyLong())).thenReturn(Optional.of(JAR));

    assertThat(service.buildAndWait(EMAIL, VSUM_ID)).isEqualTo(JAR);
  }

  @Test
  void buildAndWait_throwsTheErrorOfTheDatabase_whenOnlyTheDatabaseKnowsTheBuildFailed() {
    service = newService(task -> {});
    when(vsumBuildRepository.findStatusById(anyLong()))
        .thenReturn(Optional.of(VsumBuildStatus.FAILED));
    VsumBuild stored = new VsumBuild();
    stored.setErrorMessage("compilation failed");
    stored.setErrorCode("VSUM_BUILD_FAILED");
    stored.setProblems(List.of(PROBLEM));
    when(vsumBuildRepository.findFailureById(anyLong())).thenReturn(Optional.of(failure(stored)));

    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOfSatisfying(
            StoredBuildFailureException.class,
            e -> {
              assertThat(e).hasMessage("compilation failed");
              assertThat(e.getErrorCode()).isEqualTo("VSUM_BUILD_FAILED");
              assertThat(e.getProblems()).containsExactly(PROBLEM);
            });
  }

  @Test
  void buildAndWait_reportsAGenericError_whenTheFailedBuildHasNoMessage() {
    service = newService(task -> {});
    when(vsumBuildRepository.findStatusById(anyLong()))
        .thenReturn(Optional.of(VsumBuildStatus.FAILED));
    when(vsumBuildRepository.findFailureById(anyLong()))
        .thenReturn(Optional.of(failure(new VsumBuild())));

    assertThatThrownBy(() -> service.buildAndWait(EMAIL, VSUM_ID))
        .isInstanceOfSatisfying(
            StoredBuildFailureException.class,
            e -> {
              assertThat(e).hasMessage(VsumBuildService.BUILD_FAILED_ERROR);
              assertThat(e.getErrorCode()).isNull();
              assertThat(e.getProblems()).isNull();
            });
  }

  @Test
  void getArtifact_throwsNotFound_forBuildsOfOtherVsumsOrWithoutArtifact() {
    Vsum other = new Vsum();
    other.setId(8L);
    VsumBuild foreign = save(build(inputs.fingerprint(), VsumBuildStatus.SUCCEEDED, false));
    foreign.setVsum(other);
    VsumBuild withoutArtifact = save(build(inputs.fingerprint(), VsumBuildStatus.FAILED, false));

    Long foreignId = foreign.getId();
    Long withoutArtifactId = withoutArtifact.getId();

    assertThatThrownBy(() -> service.getArtifact(EMAIL, VSUM_ID, foreignId))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.getArtifact(EMAIL, VSUM_ID, withoutArtifactId))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void findAll_listsTheBuildsOfTheVsum() {
    save(build(inputs.fingerprint(), VsumBuildStatus.FAILED, false));
    save(build(inputs.fingerprint(), VsumBuildStatus.SUCCEEDED, false));

    List<VsumBuildResponse> all = service.findAll(EMAIL, VSUM_ID, PageRequest.of(0, 20));

    assertThat(all).hasSize(2).allSatisfy(b -> assertThat(b.getVsumId()).isEqualTo(VSUM_ID));
  }

  @Test
  void failBuildsInterruptedByRestart_failsEveryQueuedOrRunningBuild() {
    final VsumBuild queued = save(build(inputs.fingerprint(), VsumBuildStatus.QUEUED, false));
    final VsumBuild running = save(build(inputs.fingerprint(), VsumBuildStatus.RUNNING, false));
    final VsumBuild done = succeeded(inputs.fingerprint(), Instant.now());

    service.failBuildsInterruptedByRestart();

    assertThat(queued.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(queued.getErrorMessage()).isEqualTo(VsumBuildService.RESTART_ERROR);
    assertThat(running.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(done.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
  }

  @Test
  void deleteByVsum_removesBuildsAndArtifactsNothingElseReferences() {
    VsumBuild a = succeeded(inputs.fingerprint(), Instant.now());
    VsumBuild b = save(build(inputs.fingerprint(), VsumBuildStatus.SUCCEEDED, false));
    b.setArtifact(a.getArtifact());
    Vsum other = new Vsum();
    other.setId(8L);
    VsumBuild foreign = save(build(inputs.fingerprint(), VsumBuildStatus.FAILED, false));
    foreign.setVsum(other);

    service.deleteByVsum(vsum);

    assertThat(builds.values()).containsExactly(foreign);
    assertThat(deletedArtifacts).containsExactly(a.getArtifact());
  }

  // ---- versions ------------------------------------------------------------------------------

  @Test
  void runBuild_buildsTheVersionsCopies_andGivesTheVersionTheNextNumber() {
    VsumVersion version = pendingVersion();
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));
    when(vsumVersionRepository.findMaxNumberByVsum(vsum)).thenReturn(Optional.of(2));

    service.runBuild(build.getId());

    verify(inputCollector, never()).collect(any());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(build.getFingerprint()).isEqualTo(snapshotInputs(version).fingerprint());
    verify(setupServiceApiHandler)
        .buildVsumJarOrThrow(
            version.getEcores(),
            version.getReactions(),
            version.getConstraints(),
            version.getViews());
    assertThat(version.getNumber()).isEqualTo(3);
    verify(applicationEventPublisher).publishEvent(new VsumPublishStatusChangedEvent(VSUM_ID));
  }

  @Test
  void runBuild_announcesNothing_forABuildWithoutVersion() {
    VsumBuild build = service.queue(vsum, user, "working copy");

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void runBuild_announcesNothing_whenABuildWithoutVersionFails() {
    VsumBuild build = service.queue(vsum, user, "working copy");
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(new SetupServiceException("boom"));

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void runBuild_numbersTheVersion_whenItAdoptsTheArtifactOfATwin() {
    VsumVersion version = pendingVersion();
    VsumBuild twin = succeeded(snapshotInputs(version).fingerprint(), Instant.now());
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));

    service.runBuild(build.getId());

    assertThat(build.getArtifact()).isSameAs(twin.getArtifact());
    assertThat(version.getNumber()).isEqualTo(1);
    verify(applicationEventPublisher).publishEvent(new VsumPublishStatusChangedEvent(VSUM_ID));
  }

  @Test
  void runBuild_leavesTheRuleSetsOfAVersionsBuildUnknown() {
    VsumVersion version = pendingVersion();
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.SUCCEEDED);
    assertThat(build.getConstraintRuleSets()).isNull();
    verify(inputCollector, never()).collectConstraintRuleSetNames(any());
  }

  @Test
  void runBuild_takesTheRuleSetsOfTheTwin_whenAVersionsBuildAdoptsItsArtifact() {
    VsumVersion version = pendingVersion();
    VsumBuild twin = succeeded(snapshotInputs(version).fingerprint(), Instant.now());
    twin.setConstraintRuleSets(RULE_SETS);
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));

    service.runBuild(build.getId());

    assertThat(build.getConstraintRuleSets()).isEqualTo(RULE_SETS);
    verify(inputCollector, never()).collectConstraintRuleSetNames(any());
  }

  @Test
  void runBuild_deletesThePendingVersionAndItsCopies_whenTheBuildFails() {
    VsumVersion version = pendingVersion();
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenThrow(new SetupServiceException("boom"));

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(version.getNumber()).isNull();
    verify(vsumVersionRepository).delete(version);
    verify(fileStorageRepository).deleteAll(version.allFiles());
    verify(applicationEventPublisher).publishEvent(new VsumPublishStatusChangedEvent(VSUM_ID));
  }

  @Test
  void runBuild_dropsALateSuccess_whenTheBuildWasAbandonedWhileItRan() {
    VsumVersion version = pendingVersion();
    VsumBuild build = service.queue(vsum, user, "pending");
    version.setBuild(build);
    when(vsumVersionRepository.findByBuildId(build.getId())).thenReturn(Optional.of(version));
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenAnswer(
            inv -> {
              abandon(build);
              return JAR;
            });

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(build.getErrorMessage()).isEqualTo(VsumVersionService.STUCK_ERROR);
    assertThat(build.getArtifact()).isNull();
    assertThat(version.getNumber()).isNull();
    verify(fileStorageRepository, never()).save(any(FileStorage.class));
    // The abandonment announced the end; the late success announces nothing.
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void runBuild_keepsTheAbandonment_whenTheBuildFailsLater() {
    VsumBuild build = service.queue(vsum, user, "pending");
    when(setupServiceApiHandler.buildVsumJarOrThrow(anyList(), anyList(), anyList(), anyList()))
        .thenAnswer(
            inv -> {
              abandon(build);
              throw new SetupServiceException("timeout");
            });

    service.runBuild(build.getId());

    assertThat(build.getStatus()).isEqualTo(VsumBuildStatus.FAILED);
    assertThat(build.getErrorMessage()).isEqualTo(VsumVersionService.STUCK_ERROR);
  }

  @Test
  void fail_keepsTheOutcomeOfAFinishedBuild_butDeletesItsPendingVersion() {
    VsumBuild finished = save(build(inputs.fingerprint(), VsumBuildStatus.FAILED, false));
    finished.setErrorMessage("original problem");
    VsumVersion leftOver = pendingVersion();
    leftOver.setBuild(finished);
    when(vsumVersionRepository.findByBuildId(finished.getId())).thenReturn(Optional.of(leftOver));

    service.fail(finished.getId(), VsumVersionService.STUCK_ERROR);

    assertThat(finished.getErrorMessage()).isEqualTo("original problem");
    verify(vsumVersionRepository).delete(leftOver);
    verify(fileStorageRepository).deleteAll(leftOver.allFiles());
    verify(applicationEventPublisher).publishEvent(new VsumPublishStatusChangedEvent(VSUM_ID));
  }

  @Test
  void succeed_neverRemovesTheArtifactOfAVersion_perRetention() {
    properties.setRetentionKeep(1);
    VsumBuild versionBuild =
        succeeded(
            "1111111111111111111111111111111111111111111111111111111111111111",
            Instant.now().minusSeconds(60));
    when(vsumVersionRepository.findBuildIdsByVsum(vsum)).thenReturn(Set.of(versionBuild.getId()));

    service.requestBuild(EMAIL, VSUM_ID, false);

    assertThat(versionBuild.getArtifact()).isNotNull();
    assertThat(deletedArtifacts).isEmpty();
  }

  @Test
  void failBuildsInterruptedByRestart_deletesTheirPendingVersions() {
    VsumBuild queued = save(build(inputs.fingerprint(), VsumBuildStatus.QUEUED, false));
    VsumVersion version = pendingVersion();
    when(vsumVersionRepository.findAllByBuildInAndNumberIsNull(List.of(queued)))
        .thenReturn(List.of(version));

    service.failBuildsInterruptedByRestart();

    verify(vsumVersionRepository).delete(version);
    verify(fileStorageRepository).deleteAll(version.allFiles());
    verify(applicationEventPublisher).publishEvent(new VsumPublishStatusChangedEvent(VSUM_ID));
  }

  @Test
  void deleteByVsum_deletesTheVersionsAndTheirCopies() {
    VsumVersion version = pendingVersion();
    version.setNumber(1);
    when(vsumVersionRepository.findAllByVsum(vsum)).thenReturn(List.of(version));

    service.deleteByVsum(vsum);

    verify(vsumVersionRepository).delete(version);
    verify(fileStorageRepository).deleteAll(version.allFiles());
    verifyNoInteractions(applicationEventPublisher);
  }

  // ---- fixtures -------------------------------------------------------------------------------

  private VsumBuildService newService(Executor executor) {
    return new VsumBuildService(
        vsumUserRepository,
        vsumBuildRepository,
        vsumVersionRepository,
        fileStorageRepository,
        inputCollector,
        setupServiceApiHandler,
        Mappers.getMapper(VsumBuildMapper.class),
        properties,
        executor,
        transactionManager,
        applicationEventPublisher);
  }

  /** What abandoning a publish does to its build, see {@code VsumVersionService}. */
  private static void abandon(VsumBuild build) {
    build.setStatus(VsumBuildStatus.FAILED);
    build.setErrorMessage(VsumVersionService.STUCK_ERROR);
    build.setFinishedAt(Instant.now());
  }

  /** A pending version whose copies differ from the working copy's inputs. */
  private VsumVersion pendingVersion() {
    return VsumVersion.builder()
        .vsum(vsum)
        .createdBy(user)
        .ecores(List.of(fs(101L, "a.ecore", new byte[] {11})))
        .reactions(List.of(fs(103L, "x.reactions", new byte[] {13})))
        .constraints(List.of(fs(104L, "rules.ocl", new byte[] {14})))
        .views(List.of(fs(105L, "view.nj", new byte[] {15})))
        .build();
  }

  private static VsumBuildInputs snapshotInputs(VsumVersion version) {
    return new VsumBuildInputs(
        version.getEcores(), version.getReactions(), version.getConstraints(), version.getViews());
  }

  private VsumBuild build(String fingerprint, VsumBuildStatus status, boolean forced) {
    return VsumBuild.builder()
        .vsum(vsum)
        .requestedBy(user)
        .fingerprint(fingerprint)
        .status(status)
        .forced(forced)
        .build();
  }

  private VsumBuild succeeded(String fingerprint, Instant finishedAt) {
    VsumBuild build = build(fingerprint, VsumBuildStatus.SUCCEEDED, false);
    FileStorage artifact = fs(ids.incrementAndGet() + 1000, "vsum.jar", JAR);
    build.setArtifact(artifact);
    build.setStartedAt(finishedAt.minusSeconds(1));
    build.setFinishedAt(finishedAt);
    return save(build);
  }

  private VsumBuild save(VsumBuild build) {
    if (build.getId() == null) {
      build.setId(ids.incrementAndGet());
    }
    builds.put(build.getId(), build);
    return build;
  }

  private static FileStorage fs(Long id, String filename, byte[] data) {
    FileStorage f = new FileStorage();
    f.setId(id);
    f.setFilename(filename);
    f.setData(data);
    return f;
  }

  /** What {@link VsumBuildRepository#findFailureById} reads for the given build. */
  private static VsumBuildRepository.Failure failure(VsumBuild build) {
    return new VsumBuildRepository.Failure() {
      @Override
      public String getErrorMessage() {
        return build.getErrorMessage();
      }

      @Override
      public String getErrorCode() {
        return build.getErrorCode();
      }

      @Override
      public List<BuildProblem> getProblems() {
        return build.getProblems();
      }
    };
  }

  /** Makes the mocked repositories behave like a tiny in-memory database. */
  private void stubInMemoryRepositories() {
    lenient()
        .when(vsumBuildRepository.save(any(VsumBuild.class)))
        .thenAnswer(inv -> save(inv.getArgument(0)));
    lenient()
        .when(vsumBuildRepository.saveAll(any()))
        .thenAnswer(
            inv -> {
              Iterable<VsumBuild> all = inv.getArgument(0);
              all.forEach(this::save);
              return all;
            });
    lenient()
        .when(vsumBuildRepository.findById(anyLong()))
        .thenAnswer(inv -> Optional.ofNullable(builds.get(inv.<Long>getArgument(0))));
    lenient()
        .when(vsumBuildRepository.findStatusById(anyLong()))
        .thenAnswer(
            inv ->
                Optional.ofNullable(builds.get(inv.<Long>getArgument(0)))
                    .map(VsumBuild::getStatus));
    lenient()
        .when(vsumBuildRepository.findFailureById(anyLong()))
        .thenAnswer(
            inv ->
                Optional.ofNullable(builds.get(inv.<Long>getArgument(0)))
                    .map(VsumBuildServiceTest::failure));
    lenient()
        .when(vsumBuildRepository.findArtifactDataById(anyLong()))
        .thenAnswer(
            inv ->
                Optional.ofNullable(builds.get(inv.<Long>getArgument(0)))
                    .map(VsumBuild::getArtifact)
                    .map(FileStorage::getData));
    lenient()
        .when(vsumBuildRepository.findByIdAndVsum(anyLong(), any(Vsum.class)))
        .thenAnswer(
            inv ->
                Optional.ofNullable(builds.get(inv.<Long>getArgument(0)))
                    .filter(b -> b.getVsum() == inv.<Vsum>getArgument(1)));
    lenient()
        .when(vsumBuildRepository.findAllByVsum(any(Vsum.class)))
        .thenAnswer(inv -> ofVsum(inv.getArgument(0)));
    lenient()
        .when(vsumBuildRepository.findAllByVsumOrderByCreatedAtDesc(any(Vsum.class), any()))
        .thenAnswer(inv -> ofVsum(inv.getArgument(0)));
    lenient()
        .when(
            vsumBuildRepository.findFirstByVsumAndFingerprintAndStatusInOrderByCreatedAtDesc(
                any(Vsum.class), anyString(), any()))
        .thenAnswer(
            inv -> {
              Collection<VsumBuildStatus> statuses = inv.getArgument(2);
              return ofVsum(inv.getArgument(0)).stream()
                  .filter(b -> b.getFingerprint().equals(inv.getArgument(1)))
                  .filter(b -> statuses.contains(b.getStatus()))
                  .max(Comparator.comparing(VsumBuild::getId));
            });
    lenient()
        .when(
            vsumBuildRepository
                .findFirstByVsumAndFingerprintAndStatusAndArtifactIsNotNullOrderByFinishedAtDesc(
                    any(Vsum.class), anyString(), any(VsumBuildStatus.class)))
        .thenAnswer(
            inv ->
                ofVsum(inv.getArgument(0)).stream()
                    .filter(b -> b.getFingerprint().equals(inv.getArgument(1)))
                    .filter(b -> b.getStatus() == inv.getArgument(2))
                    .filter(b -> b.getArtifact() != null)
                    .max(Comparator.comparing(VsumBuild::getFinishedAt)));
    lenient()
        .when(
            vsumBuildRepository.findAllByVsumAndStatusAndArtifactIsNotNullOrderByFinishedAtDesc(
                any(Vsum.class), any(VsumBuildStatus.class)))
        .thenAnswer(
            inv ->
                ofVsum(inv.getArgument(0)).stream()
                    .filter(b -> b.getStatus() == inv.getArgument(1))
                    .filter(b -> b.getArtifact() != null)
                    .sorted(Comparator.comparing(VsumBuild::getFinishedAt).reversed())
                    .toList());
    lenient()
        .when(vsumBuildRepository.findAllByStatusIn(any()))
        .thenAnswer(
            inv -> {
              Collection<VsumBuildStatus> statuses = inv.getArgument(0);
              return builds.values().stream()
                  .filter(b -> statuses.contains(b.getStatus()))
                  .toList();
            });
    lenient()
        .when(vsumBuildRepository.countByArtifact(any(FileStorage.class)))
        .thenAnswer(
            inv ->
                builds.values().stream()
                    .filter(b -> b.getArtifact() == inv.getArgument(0))
                    .count());
    lenient()
        .doAnswer(
            inv -> {
              Iterable<VsumBuild> all = inv.getArgument(0);
              all.forEach(b -> builds.remove(b.getId()));
              return null;
            })
        .when(vsumBuildRepository)
        .deleteAll(any());

    lenient()
        .when(fileStorageRepository.save(any(FileStorage.class)))
        .thenAnswer(
            inv -> {
              FileStorage f = inv.getArgument(0);
              if (f.getId() == null) {
                f.setId(ids.incrementAndGet() + 2000);
              }
              return f;
            });
    lenient()
        .doAnswer(
            inv -> {
              deletedArtifacts.add(inv.getArgument(0));
              return null;
            })
        .when(fileStorageRepository)
        .delete(any(FileStorage.class));
  }

  private List<VsumBuild> ofVsum(Vsum ofVsum) {
    return builds.values().stream().filter(b -> b.getVsum() == ofVsum).toList();
  }
}
