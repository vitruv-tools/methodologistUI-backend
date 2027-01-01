package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.PUBLISH_IN_PROGRESS_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.VSUM_ID_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.VSUM_VERSION_NOT_FOUND_ERROR;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.vitruv.methodologist.apihandler.CollaborationServiceApiHandler;
import tools.vitruv.methodologist.apihandler.SetupServiceApiHandler;
import tools.vitruv.methodologist.exception.LatestChangesNotSavedException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.PublishInProgressException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.event.VsumPublishStatusChangedEvent;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.response.FineGranularMetaModelRelationResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelRelationResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.RuleSetResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ViewsResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumBuildResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumMetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumPublishStatusResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumVersionContentResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumVersionResponse;
import tools.vitruv.methodologist.vsum.mapper.VsumBuildMapper;
import tools.vitruv.methodologist.vsum.mapper.VsumHistoryMapper;
import tools.vitruv.methodologist.vsum.mapper.VsumVersionMapper;
import tools.vitruv.methodologist.vsum.model.ConstraintRuleSet;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumBuild;
import tools.vitruv.methodologist.vsum.model.VsumBuildStatus;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.VsumVersion;
import tools.vitruv.methodologist.vsum.model.VsumVersionContent;
import tools.vitruv.methodologist.vsum.model.repository.ConstraintRuleSetRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumScenarioRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumVersionRepository;

/**
 * Publishes stable versions of VSUMs.
 *
 * <p>Publishing copies the working copy's build inputs into a pending {@link VsumVersion} and
 * builds that snapshot with the asynchronous build of {@link VsumBuildService}, which also decides
 * the outcome: a successful build gives the version its number, a failed one deletes it again.
 * Along with the build inputs, publishing stores what the canvas shows ({@link
 * VsumVersionContent}), pointing at copies as well; a file used by both is copied once. The content
 * also holds the change scenarios, which are not build inputs.
 *
 * <p>The snapshot is read in a {@code REPEATABLE READ} transaction so that all of its parts come
 * from the same state, even if another member saves in the meantime. Only one publish per VSUM may
 * run at a time; the database enforces this with a unique index over the pending versions.
 *
 * <p>A pending publish only gives way to a new one if its build can no longer produce a version:
 * the build has finished, or it has been running longer than the setup-service response timeout
 * plus {@link #ABANDON_MARGIN}. A queued build always gets its turn; builds lost in a restart are
 * failed on startup. The decision, the abandonment and the new snapshot share one transaction, so a
 * new publish that fails leaves the earlier one untouched.
 *
 * <p>The start of a publish is announced with a {@link VsumPublishStatusChangedEvent}, its end by
 * {@link VsumBuildService}. The collaboration server then fetches {@link
 * #findPublishStatusForService(Long)} and shows it to everyone who has the project open.
 */
@Service
public class VsumVersionService {

  static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
  static final String STUCK_ERROR =
      "The build ran longer than the setup-service timeout and was abandoned for a new publish.";

  /**
   * Added to the setup-service response timeout before a running build is abandoned. A worker can
   * only report success before that timeout expires, so it never races with the abandonment.
   */
  static final Duration ABANDON_MARGIN = Duration.ofMinutes(1);

  private final VsumRepository vsumRepository;
  private final VsumUserRepository vsumUserRepository;
  private final VsumVersionRepository vsumVersionRepository;
  private final FileStorageRepository fileStorageRepository;
  private final VsumBuildInputCollector inputCollector;
  private final VsumBuildService vsumBuildService;
  private final VsumHistoryMapper vsumHistoryMapper;
  private final VsumBuildMapper vsumBuildMapper;
  private final VsumVersionMapper vsumVersionMapper;
  private final VsumService vsumService;
  private final ConstraintRuleSetRepository constraintRuleSetRepository;
  private final VsumScenarioRepository vsumScenarioRepository;
  private final ObjectMapper objectMapper;
  private final Duration abandonRunningAfter;
  private final TransactionTemplate snapshotTransaction;
  private final TransactionTemplate accessCheckTransaction;
  private final CollaborationServiceApiHandler collaborationServiceApiHandler;
  private final ApplicationEventPublisher applicationEventPublisher;

  /**
   * Creates the version service.
   *
   * @param vsumRepository checks that a VSUM exists
   * @param vsumUserRepository resolves the caller's VSUM membership
   * @param vsumVersionRepository stores the versions
   * @param fileStorageRepository stores the copied input files
   * @param inputCollector collects the working copy's build inputs
   * @param vsumBuildService queues and runs the build of a snapshot
   * @param vsumHistoryMapper describes the working copy for the version's manifest
   * @param vsumBuildMapper converts the snapshot's build into a response
   * @param vsumVersionMapper converts versions into responses
   * @param vsumService describes the working copy as the canvas shows it
   * @param constraintRuleSetRepository reads the working copy's rule sets
   * @param vsumScenarioRepository reads the working copy's change scenarios
   * @param objectMapper converts a version's content to and from its stored JSON
   * @param setupServiceTimeoutSeconds the setup-service response timeout; a build running longer
   *     than that plus {@link #ABANDON_MARGIN} can no longer succeed
   * @param transactionManager used for the explicit transactions of a publish
   * @param collaborationServiceApiHandler saves the latest changes of the shared document before a
   *     publish takes its snapshot
   * @param applicationEventPublisher announces the start of a publish
   */
  public VsumVersionService(
      VsumRepository vsumRepository,
      VsumUserRepository vsumUserRepository,
      VsumVersionRepository vsumVersionRepository,
      FileStorageRepository fileStorageRepository,
      VsumBuildInputCollector inputCollector,
      VsumBuildService vsumBuildService,
      VsumHistoryMapper vsumHistoryMapper,
      VsumBuildMapper vsumBuildMapper,
      VsumVersionMapper vsumVersionMapper,
      VsumService vsumService,
      ConstraintRuleSetRepository constraintRuleSetRepository,
      VsumScenarioRepository vsumScenarioRepository,
      ObjectMapper objectMapper,
      @Value(
              "${third_api.setup_service.timeout-seconds:"
                  + SetupServiceApiHandler.DEFAULT_RESPONSE_TIMEOUT_IN_SECONDS
                  + "}")
          long setupServiceTimeoutSeconds,
      PlatformTransactionManager transactionManager,
      CollaborationServiceApiHandler collaborationServiceApiHandler,
      ApplicationEventPublisher applicationEventPublisher) {
    this.vsumRepository = vsumRepository;
    this.vsumUserRepository = vsumUserRepository;
    this.vsumVersionRepository = vsumVersionRepository;
    this.fileStorageRepository = fileStorageRepository;
    this.inputCollector = inputCollector;
    this.vsumBuildService = vsumBuildService;
    this.vsumHistoryMapper = vsumHistoryMapper;
    this.vsumBuildMapper = vsumBuildMapper;
    this.vsumVersionMapper = vsumVersionMapper;
    this.vsumService = vsumService;
    this.constraintRuleSetRepository = constraintRuleSetRepository;
    this.vsumScenarioRepository = vsumScenarioRepository;
    this.objectMapper = objectMapper;
    this.abandonRunningAfter = Duration.ofSeconds(setupServiceTimeoutSeconds).plus(ABANDON_MARGIN);
    this.snapshotTransaction = new TransactionTemplate(transactionManager);
    this.snapshotTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    this.accessCheckTransaction = new TransactionTemplate(transactionManager);
    this.accessCheckTransaction.setReadOnly(true);
    this.collaborationServiceApiHandler = collaborationServiceApiHandler;
    this.applicationEventPublisher = applicationEventPublisher;
  }

  /**
   * Publishes the VSUM's working copy: takes a snapshot of its build inputs and starts building it.
   * The snapshot becomes the next stable version once the build succeeds.
   *
   * @param callerId the requesting user, who must be an owner or member of the VSUM
   * @param vsumId the VSUM to publish
   * @return the build of the snapshot, to be followed through the build endpoints
   * @throws AccessDeniedException if the caller is a viewer or not part of the VSUM
   * @throws PublishInProgressException if an earlier publish of the VSUM is still building
   * @throws NotFoundException if the VSUM lacks the files needed for a build
   * @throws LatestChangesNotSavedException if the collaboration server could not save the latest
   *     changes; nothing is published then
   */
  public VsumBuildResponse publish(Long callerId, Long vsumId) {
    // Checked first, so that only users who may publish make the collaboration server save. In a
    // transaction of its own: a query outside one would leave the request's connection in an open
    // transaction (auto-commit is off), in which the snapshot can no longer set its isolation
    // level.
    accessCheckTransaction.executeWithoutResult(status -> findPublisher(callerId, vsumId));
    // Edits on the canvas reach the database only seconds later; the snapshot must include them.
    collaborationServiceApiHandler.requestFlush(vsumId);
    VsumBuildResponse build;
    try {
      build =
          snapshotTransaction.execute(
              status -> {
                VsumUser publisher = findPublisher(callerId, vsumId);
                // Collected first: a publish that fails here must not cancel a running one.
                VsumBuildInputs inputs = inputCollector.collect(publisher.getVsum());
                releasePendingPublish(publisher.getVsum());
                VsumBuildResponse snapshot = snapshot(publisher, inputs);
                applicationEventPublisher.publishEvent(new VsumPublishStatusChangedEvent(vsumId));
                return snapshot;
              });
    } catch (DataIntegrityViolationException e) {
      // The unique index over pending versions rejected the insert: a concurrent publish won.
      throw new PublishInProgressException(PUBLISH_IN_PROGRESS_ERROR);
    }
    Objects.requireNonNull(build, "transaction returned no result");
    vsumBuildService.submit(build.getId());
    return build;
  }

  /**
   * Returns the newest stable version of the VSUM.
   *
   * @param callerId the requesting user, who must be part of the VSUM
   * @param vsumId the VSUM
   * @return the version with the highest number
   * @throws AccessDeniedException if the caller is not part of the VSUM
   * @throws NotFoundException if nothing has been published yet
   */
  @Transactional(readOnly = true)
  public VsumVersionResponse findLatest(Long callerId, Long vsumId) {
    Vsum vsum = findMember(callerId, vsumId).getVsum();
    return vsumVersionRepository
        .findFirstByVsumAndNumberIsNotNullOrderByNumberDesc(vsum)
        .map(vsumVersionMapper::toResponse)
        .orElseThrow(() -> new NotFoundException(VSUM_VERSION_NOT_FOUND_ERROR));
  }

  /**
   * Tells the collaboration server's service account whether a publish of any VSUM is running and
   * which version is the newest. A publish runs from its snapshot until its build has finished.
   *
   * @param vsumId the VSUM
   * @return the publish status; {@code startedBy} is the first and last name of the user who
   *     started the running publish
   * @throws NotFoundException if the VSUM is missing or in the trash
   */
  @Transactional(readOnly = true)
  public VsumPublishStatusResponse findPublishStatusForService(Long vsumId) {
    // Checked without loading the VSUM, whose collections are fetched eagerly.
    if (!vsumRepository.existsByIdAndRemovedAtIsNull(vsumId)) {
      throw new NotFoundException(VSUM_ID_NOT_FOUND_ERROR);
    }
    Optional<VsumVersion> running =
        vsumVersionRepository
            .findPendingByVsumId(vsumId)
            .filter(pending -> !pending.getBuild().getStatus().isTerminal());
    return VsumPublishStatusResponse.builder()
        .running(running.isPresent())
        .startedBy(running.map(pending -> fullName(pending.getCreatedBy())).orElse(null))
        .latestVersion(vsumVersionRepository.findMaxNumberByVsumId(vsumId).orElse(null))
        .build();
  }

  private static String fullName(User user) {
    return (user.getFirstName() + " " + user.getLastName()).trim();
  }

  /**
   * Returns what the newest stable version of the VSUM looks like on the canvas.
   *
   * @param callerId the requesting user, who must be part of the VSUM; viewers are allowed
   * @param vsumId the VSUM
   * @return the version's number, publisher, creation time, project, rule sets and scenarios; the
   *     project carries the caller's role; versions published before scenarios were stored have
   *     none
   * @throws AccessDeniedException if the caller is not part of the VSUM
   * @throws NotFoundException if nothing has been published yet, or the newest version was
   *     published before its content was stored
   */
  @Transactional(readOnly = true)
  public VsumVersionContentResponse findLatestContent(Long callerId, Long vsumId) {
    VsumUser caller = findMember(callerId, vsumId);
    VsumVersion version =
        vsumVersionRepository
            .findFirstByVsumAndNumberIsNotNullOrderByNumberDesc(caller.getVsum())
            .filter(latest -> latest.getContent() != null)
            .orElseThrow(() -> new NotFoundException(VSUM_VERSION_NOT_FOUND_ERROR));
    VsumVersionContent content = VsumVersionContent.fromJson(objectMapper, version.getContent());
    VsumMetaModelResponse project = content.project();
    project.setRole(caller.getRole());
    List<RuleSetResponse> ruleSets =
        nullToEmpty(content.ruleSets()).stream()
            .map(ruleSet -> toResponse(ruleSet, vsumId, version))
            .toList();
    List<ScenarioResponse> scenarios =
        nullToEmpty(content.scenarios()).stream()
            .map(scenario -> toResponse(scenario, vsumId))
            .toList();
    return VsumVersionContentResponse.builder()
        .number(version.getNumber())
        .createdBy(version.getCreatedBy().getEmail())
        .createdAt(version.getCreatedAt())
        .project(project)
        .ruleSets(ruleSets)
        .scenarios(scenarios)
        .build();
  }

  private static ScenarioResponse toResponse(VsumVersionContent.Scenario scenario, Long vsumId) {
    return new ScenarioResponse(
        scenario.id(),
        vsumId,
        scenario.name(),
        List.copyOf(nullToEmpty(scenario.steps())),
        scenario.createdAt(),
        scenario.updatedAt());
  }

  private static RuleSetResponse toResponse(
      VsumVersionContent.RuleSet ruleSet, Long vsumId, VsumVersion version) {
    return new RuleSetResponse(
        ruleSet.id(),
        vsumId,
        ruleSet.name(),
        ruleSet.color(),
        ruleSet.description(),
        oclContent(ruleSet.oclFileId(), version),
        ruleSet.createdAt(),
        ruleSet.updatedAt());
  }

  /** The text of the version's copy with the given id; empty if there is none. */
  private static String oclContent(Long copyId, VsumVersion version) {
    if (copyId == null) {
      return "";
    }
    return version.getContentFiles().stream()
        .filter(copy -> copyId.equals(copy.getId()) && copy.getData() != null)
        .map(copy -> new String(copy.getData(), StandardCharsets.UTF_8))
        .findFirst()
        .orElse("");
  }

  /**
   * Rejects the publish while another one of the VSUM can still produce a version. Otherwise the
   * pending version is abandoned: its build is marked failed and the version with its copies is
   * deleted.
   */
  private void releasePendingPublish(Vsum vsum) {
    vsumVersionRepository
        .findFirstByVsumAndNumberIsNull(vsum)
        .ifPresent(
            pending -> {
              if (!canBeAbandoned(pending.getBuild())) {
                throw new PublishInProgressException(PUBLISH_IN_PROGRESS_ERROR);
              }
              vsumBuildService.fail(pending.getBuild().getId(), STUCK_ERROR);
              // Delete the old pending version now: Hibernate inserts before it deletes, and the
              // unique index admits only one pending version per VSUM.
              vsumVersionRepository.flush();
            });
  }

  /** {@code true} if the build has finished or has been running too long to still succeed. */
  private boolean canBeAbandoned(VsumBuild build) {
    if (build.getStatus().isTerminal()) {
      return true;
    }
    Instant deadline = Instant.now().minus(abandonRunningAfter);
    return build.getStatus() == VsumBuildStatus.RUNNING
        && build.getStartedAt() != null
        && build.getStartedAt().isBefore(deadline);
  }

  /**
   * Copies the working copy's build inputs and what its canvas shows into a pending version and
   * queues its build.
   */
  private VsumBuildResponse snapshot(VsumUser publisher, VsumBuildInputs inputs) {
    Vsum vsum = publisher.getVsum();
    User user = publisher.getUser();

    VsumBuild build = vsumBuildService.queue(vsum, user, inputs.fingerprint());
    VersionFileCopies copies = new VersionFileCopies(fileStorageRepository, user);
    List<FileStorage> ecores = copies.copyAll(inputs.ecores());
    List<FileStorage> reactions = copies.copyAll(inputs.reactions());
    List<FileStorage> constraints = copies.copyAll(inputs.constraints());
    List<FileStorage> views = copies.copyAll(inputs.views());
    VsumVersionContent content = content(vsum, copies);
    vsumVersionRepository.save(
        VsumVersion.builder()
            .vsum(vsum)
            .createdBy(user)
            .build(build)
            .manifest(vsumHistoryMapper.toVsumRepresentation(vsum))
            .ecores(ecores)
            .reactions(reactions)
            .constraints(constraints)
            .views(views)
            .content(content.toJson(objectMapper))
            .contentFiles(copies.contentCopies())
            .build());
    return vsumBuildMapper.toResponse(build);
  }

  /**
   * Describes the working copy as the canvas shows it, with every file id replaced by the id of its
   * copy. Genmodels are left out; the canvas does not show them.
   */
  private VsumVersionContent content(Vsum vsum, VersionFileCopies copies) {
    VsumMetaModelResponse project = vsumService.toDetailsResponse(vsum);
    for (MetaModelResponse metaModel : nullToEmpty(project.getMetaModels())) {
      pointAtCopies(metaModel, copies);
    }
    for (MetaModelRelationResponse relation : nullToEmpty(project.getMetaModelsRelation())) {
      relation.setReactionFileStorageId(copies.contentCopyId(relation.getReactionFileStorageId()));
      if (relation.getFineGranularMetaModelRelationSet() != null) {
        for (FineGranularMetaModelRelationResponse fineGrained :
            relation.getFineGranularMetaModelRelationSet()) {
          fineGrained.setReactionFileStorageId(
              copies.contentCopyId(fineGrained.getReactionFileStorageId()));
        }
      }
    }
    for (ViewsResponse view : nullToEmpty(project.getViews())) {
      view.setFileStorageId(copies.contentCopyId(view.getFileStorageId()));
      for (MetaModelResponse assigned : nullToEmpty(view.getAssignedModels())) {
        pointAtCopies(assigned, copies);
      }
    }
    List<VsumVersionContent.RuleSet> ruleSets =
        constraintRuleSetRepository.findByVsumId(vsum.getId()).stream()
            .map(ruleSet -> ruleSetOf(ruleSet, copies))
            .toList();
    List<VsumVersionContent.Scenario> scenarios =
        vsumScenarioRepository.findByVsumIdOrderByIdAsc(vsum.getId()).stream()
            .map(VsumVersionService::scenarioOf)
            .toList();
    return new VsumVersionContent(project, ruleSets, scenarios);
  }

  private static VsumVersionContent.Scenario scenarioOf(VsumScenario scenario) {
    return new VsumVersionContent.Scenario(
        scenario.getId(),
        scenario.getName(),
        List.copyOf(scenario.getSteps()),
        scenario.getCreatedAt(),
        scenario.getUpdatedAt());
  }

  private static void pointAtCopies(MetaModelResponse metaModel, VersionFileCopies copies) {
    metaModel.setEcoreFileId(copies.contentCopyId(metaModel.getEcoreFileId()));
    metaModel.setGenModelFileId(null);
    metaModel.setVsums(null);
  }

  private static VsumVersionContent.RuleSet ruleSetOf(
      ConstraintRuleSet ruleSet, VersionFileCopies copies) {
    FileStorage oclFile = ruleSet.getOclFile();
    return new VsumVersionContent.RuleSet(
        ruleSet.getId(),
        ruleSet.getName(),
        ruleSet.getColor(),
        ruleSet.getDescription(),
        copies.contentCopyId(oclFile == null ? null : oclFile.getId()),
        ruleSet.getCreatedAt(),
        ruleSet.getUpdatedAt());
  }

  private static <T> List<T> nullToEmpty(List<T> list) {
    return list == null ? List.of() : list;
  }

  /**
   * Copies a build input into a new file of the version. Name and content stay the same, so the
   * snapshot has the same fingerprint as the working copy it was taken from. Generated inputs, such
   * as composite reactions, have no owner, hash or size yet; the copy gets them.
   */
  static FileStorage copyOf(FileStorage file, User owner) {
    byte[] data = file.getData() == null ? new byte[0] : file.getData().clone();
    return FileStorage.builder()
        .filename(file.getFilename())
        .type(FileEnumType.VSUM_VERSION_FILE)
        .contentType(Objects.requireNonNullElse(file.getContentType(), DEFAULT_CONTENT_TYPE))
        .sizeBytes(data.length)
        .sha256(VsumBuildInputs.sha256Hex(data))
        .data(data)
        .user(owner)
        .build();
  }

  private VsumUser findPublisher(Long callerId, Long vsumId) {
    VsumUser member = findMember(callerId, vsumId);
    if (member.getRole() == VsumRole.VIEWER) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return member;
  }

  private VsumUser findMember(Long callerId, Long vsumId) {
    return vsumUserRepository
        .findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(vsumId, callerId)
        .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));
  }
}
