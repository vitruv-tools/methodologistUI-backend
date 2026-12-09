package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.VSUM_BUILD_ARTIFACT_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.VSUM_BUILD_ID_NOT_FOUND_ERROR;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.vitruv.methodologist.apihandler.SetupServiceApiHandler;
import tools.vitruv.methodologist.config.VsumBuildConfig;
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
 * Builds VSUMs through the setup-service as background jobs and keeps the results.
 *
 * <p>A build request first fingerprints the VSUM's current input files. If a successful build of
 * exactly these inputs still has its artifact, that build is returned and nothing is rebuilt; if
 * the same inputs are already queued or running, that build is returned as well. Otherwise a new
 * {@link VsumBuild} is stored as {@link VsumBuildStatus#QUEUED} and handed to the build executor.
 * Builds of one VSUM never run in parallel.
 *
 * <p>A build may also belong to a {@link VsumVersion}. It then builds the version's copied input
 * files instead of the VSUM's current ones. If it succeeds, the version gets the VSUM's next number
 * and its artifact is never removed by retention; if it fails, the pending version is deleted.
 * Either way the publish has ended, which is announced with a {@link
 * VsumPublishStatusChangedEvent}.
 *
 * <p>All database work goes through a {@link TransactionTemplate} rather than
 * {@code @Transactional}: the worker runs on the executor thread where no request-scoped session
 * exists, and the long setup-service call must not hold a transaction open.
 */
@Service
@Slf4j
public class VsumBuildService {

  static final String ARTIFACT_FILENAME = "vsum.jar";
  static final String ARTIFACT_CONTENT_TYPE = "application/java-archive";
  static final String QUEUE_FULL_ERROR = "Too many builds are waiting, please try again later.";
  static final String RESTART_ERROR = "The build was interrupted by a restart of the backend.";
  static final String TIMEOUT_ERROR = "The build did not finish within %d seconds.";
  static final String BUILD_FAILED_ERROR = "The build failed.";

  private static final Set<VsumBuildStatus> IN_FLIGHT =
      EnumSet.of(VsumBuildStatus.QUEUED, VsumBuildStatus.RUNNING);

  private final VsumUserRepository vsumUserRepository;
  private final VsumBuildRepository vsumBuildRepository;
  private final VsumVersionRepository vsumVersionRepository;
  private final FileStorageRepository fileStorageRepository;
  private final VsumBuildInputCollector inputCollector;
  private final SetupServiceApiHandler setupServiceApiHandler;
  private final VsumBuildMapper vsumBuildMapper;
  private final VsumBuildProperties properties;
  private final Executor executor;
  private final TransactionTemplate transactionTemplate;
  private final ApplicationEventPublisher applicationEventPublisher;

  /** One lock per VSUM so that two builds of the same VSUM never run at the same time. */
  private final ConcurrentMap<Long, ReentrantLock> vsumLocks = new ConcurrentHashMap<>();

  /**
   * Creates the build service.
   *
   * @param vsumUserRepository resolves the caller's VSUM membership
   * @param vsumBuildRepository stores the builds
   * @param vsumVersionRepository stores the stable versions whose snapshots are built
   * @param fileStorageRepository stores the built JARs
   * @param inputCollector collects and fingerprints the files a VSUM is built from
   * @param setupServiceApiHandler runs the actual build
   * @param vsumBuildMapper converts builds into responses
   * @param properties pool, queue, retention and wait settings
   * @param executor runs builds in the background
   * @param transactionManager used for the explicit transactions around each build step
   * @param applicationEventPublisher announces the end of a publish
   */
  public VsumBuildService(
      VsumUserRepository vsumUserRepository,
      VsumBuildRepository vsumBuildRepository,
      VsumVersionRepository vsumVersionRepository,
      FileStorageRepository fileStorageRepository,
      VsumBuildInputCollector inputCollector,
      SetupServiceApiHandler setupServiceApiHandler,
      VsumBuildMapper vsumBuildMapper,
      VsumBuildProperties properties,
      @Qualifier(VsumBuildConfig.VSUM_BUILD_EXECUTOR) Executor executor,
      PlatformTransactionManager transactionManager,
      ApplicationEventPublisher applicationEventPublisher) {
    this.vsumUserRepository = vsumUserRepository;
    this.vsumBuildRepository = vsumBuildRepository;
    this.vsumVersionRepository = vsumVersionRepository;
    this.fileStorageRepository = fileStorageRepository;
    this.inputCollector = inputCollector;
    this.setupServiceApiHandler = setupServiceApiHandler;
    this.vsumBuildMapper = vsumBuildMapper;
    this.properties = properties;
    this.executor = executor;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.applicationEventPublisher = applicationEventPublisher;
  }

  /**
   * Outcome of a build request.
   *
   * @param build the build to follow, new or reused
   * @param started {@code true} if this request created the build, {@code false} if an existing
   *     build of the same inputs was returned
   */
  public record BuildRequest(VsumBuildResponse build, boolean started) {}

  /**
   * Requests a build of the VSUM's current inputs.
   *
   * @param callerEmail the requesting user, who must be a member of the VSUM
   * @param vsumId the VSUM to build
   * @param force build even if an up-to-date artifact exists
   * @return the build to follow and whether it was newly started
   * @throws AccessDeniedException if the caller is not a member of the VSUM or is a viewer
   * @throws NotFoundException if the VSUM lacks the files needed for a build
   * @throws VsumBuildingException if the build queue is full
   */
  public BuildRequest requestBuild(String callerEmail, Long vsumId, boolean force) {
    BuildRequest request =
        transactionTemplate.execute(
            status -> {
              VsumUser member = findEditor(callerEmail, vsumId);
              Vsum vsum = member.getVsum();
              String fingerprint = inputCollector.collect(vsum).fingerprint();

              if (!force) {
                Optional<VsumBuild> reusable = findReusable(vsum, fingerprint);
                if (reusable.isPresent()) {
                  VsumBuild build = reusable.get();
                  if (build.getConstraintRuleSets() == null) {
                    // Same fingerprint as the current inputs, so their rule sets are the built
                    // ones.
                    build.setConstraintRuleSets(inputCollector.collectConstraintRuleSetNames(vsum));
                    vsumBuildRepository.save(build);
                  }
                  return new BuildRequest(vsumBuildMapper.toResponse(build), false);
                }
              }
              Optional<VsumBuild> inFlight =
                  vsumBuildRepository.findFirstByVsumAndFingerprintAndStatusInOrderByCreatedAtDesc(
                      vsum, fingerprint, IN_FLIGHT);
              if (inFlight.isPresent()) {
                return new BuildRequest(vsumBuildMapper.toResponse(inFlight.get()), false);
              }

              VsumBuild build =
                  vsumBuildRepository.save(
                      VsumBuild.builder()
                          .vsum(vsum)
                          .requestedBy(member.getUser())
                          .fingerprint(fingerprint)
                          .status(VsumBuildStatus.QUEUED)
                          .forced(force)
                          .build());
              return new BuildRequest(vsumBuildMapper.toResponse(build), true);
            });

    Objects.requireNonNull(request, "transaction returned no result");
    if (request.started()) {
      submit(request.build().getId());
    }
    return request;
  }

  /**
   * Requests a build (reusing an up-to-date one if possible), waits for it to finish and returns
   * the built JAR. This is what the synchronous download endpoints use.
   *
   * @throws SetupServiceException if the build failed, with the error code and problems the
   *     setup-service reported for it
   * @throws VsumBuildingException if the build did not finish within the configured wait timeout
   */
  public byte[] buildAndWait(String callerEmail, Long vsumId) {
    return artifactBytes(buildAndAwaitSuccess(callerEmail, vsumId));
  }

  /**
   * Builds the VSUM like {@link #buildAndWait} and reports the constraint rule sets it was built
   * with. The rule sets are only known if the VSUM's inputs did not change since the build: the
   * fingerprint of the current inputs, which covers name and content of every rule set, must equal
   * the fingerprint of the build.
   *
   * @return the names of the rule sets built into the VSUM, or empty if the inputs changed
   * @throws SetupServiceException if the build failed
   */
  public Optional<List<String>> buildAndFindConstraintRuleSets(String callerEmail, Long vsumId) {
    Long buildId = buildAndAwaitSuccess(callerEmail, vsumId);
    return transactionTemplate.execute(
        status -> {
          Vsum vsum = findMember(callerEmail, vsumId).getVsum();
          String builtFingerprint =
              vsumBuildRepository.findById(buildId).map(VsumBuild::getFingerprint).orElse(null);
          try {
            if (!inputCollector.collect(vsum).fingerprint().equals(builtFingerprint)) {
              return Optional.empty();
            }
          } catch (NotFoundException inputsRemoved) {
            return Optional.empty();
          }
          return Optional.of(inputCollector.collectConstraintRuleSetNames(vsum));
        });
  }

  /** Requests a build of the VSUM, waits for it and returns its id if it succeeded. */
  private Long buildAndAwaitSuccess(String callerEmail, Long vsumId) {
    Long buildId = requestBuild(callerEmail, vsumId, false).build().getId();
    if (awaitCompletion(buildId) != VsumBuildStatus.SUCCEEDED) {
      throw buildFailure(buildId);
    }
    return buildId;
  }

  /**
   * Generates the VSUM's project, laid out like the Methodologist Template, for the user to build
   * with Maven. Nothing is built, queued, or stored, so this returns within seconds.
   *
   * @param callerEmail the requesting user, who must be a member of the VSUM
   * @param vsumId the VSUM
   * @return the project as a ZIP archive
   * @throws AccessDeniedException if the caller is not a member of the VSUM
   * @throws NotFoundException if the VSUM lacks the files needed for a project
   * @throws SetupServiceException if the setup-service rejects the inputs or fails
   */
  public byte[] generateProject(String callerEmail, Long vsumId) {
    VsumBuildInputs inputs =
        transactionTemplate.execute(
            status -> {
              VsumBuildInputs collected =
                  inputCollector.collect(findMember(callerEmail, vsumId).getVsum());
              loadData(collected);
              return collected;
            });
    Objects.requireNonNull(inputs, "transaction returned no result");
    return setupServiceApiHandler.generateVsumProjectOrThrow(
        inputs.ecores(), inputs.reactions(), inputs.constraints(), inputs.views());
  }

  /** Returns one build of the VSUM. */
  public VsumBuildResponse findBuild(String callerEmail, Long vsumId, Long buildId) {
    return transactionTemplate.execute(
        status -> vsumBuildMapper.toResponse(findBuildEntity(callerEmail, vsumId, buildId)));
  }

  /** Returns the builds of the VSUM, newest first. */
  public List<VsumBuildResponse> findAll(String callerEmail, Long vsumId, Pageable pageable) {
    return transactionTemplate.execute(
        status -> {
          Vsum vsum = findMember(callerEmail, vsumId).getVsum();
          return vsumBuildRepository.findAllByVsumOrderByCreatedAtDesc(vsum, pageable).stream()
              .map(vsumBuildMapper::toResponse)
              .toList();
        });
  }

  /**
   * Returns the JAR of a finished build.
   *
   * @throws NotFoundException if the build does not exist for this VSUM or its artifact is gone
   */
  public byte[] getArtifact(String callerEmail, Long vsumId, Long buildId) {
    return transactionTemplate.execute(
        status -> {
          VsumBuild build = findBuildEntity(callerEmail, vsumId, buildId);
          if (build.getArtifact() == null) {
            throw new NotFoundException(VSUM_BUILD_ARTIFACT_NOT_FOUND_ERROR);
          }
          return build.getArtifact().getData();
        });
  }

  /**
   * Deletes every version and build of the VSUM together with the version's file copies and the
   * artifacts nothing else references. Versions go first because they reference their builds.
   */
  public void deleteByVsum(Vsum vsum) {
    transactionTemplate.executeWithoutResult(
        status -> {
          vsumVersionRepository.findAllByVsum(vsum).forEach(this::deleteVersion);
          List<VsumBuild> builds = vsumBuildRepository.findAllByVsum(vsum);
          Set<FileStorage> artifacts = new LinkedHashSet<>();
          for (VsumBuild build : builds) {
            if (build.getArtifact() != null) {
              artifacts.add(build.getArtifact());
            }
          }
          vsumBuildRepository.deleteAll(builds);
          deleteUnreferenced(artifacts);
        });
  }

  /**
   * Builds that were queued or running when the backend last stopped can never finish; mark them
   * failed so that they neither block deduplication nor look alive forever.
   */
  @EventListener(ApplicationReadyEvent.class)
  public void failBuildsInterruptedByRestart() {
    transactionTemplate.executeWithoutResult(
        status -> {
          List<VsumBuild> stale = vsumBuildRepository.findAllByStatusIn(IN_FLIGHT);
          Instant now = Instant.now();
          for (VsumBuild build : stale) {
            build.setStatus(VsumBuildStatus.FAILED);
            build.setErrorMessage(RESTART_ERROR);
            build.setFinishedAt(now);
          }
          vsumBuildRepository.saveAll(stale);
          if (!stale.isEmpty()) {
            vsumVersionRepository
                .findAllByBuildInAndNumberIsNull(stale)
                .forEach(this::deletePendingVersion);
            log.warn(
                "Marked {} VSUM build(s) interrupted by the last shutdown as failed", stale.size());
          }
        });
  }

  /**
   * Runs one queued build. Executed on the build executor; package-private so tests can drive it
   * synchronously.
   */
  void runBuild(Long buildId) {
    Long vsumId =
        transactionTemplate.execute(
            status ->
                vsumBuildRepository
                    .findById(buildId)
                    .filter(build -> build.getStatus() == VsumBuildStatus.QUEUED)
                    .map(build -> build.getVsum().getId())
                    .orElse(null));
    if (vsumId == null) {
      return;
    }

    ReentrantLock lock = vsumLocks.computeIfAbsent(vsumId, id -> new ReentrantLock());
    lock.lock();
    try {
      VsumBuildInputs inputs = start(buildId);
      if (inputs == null) {
        return;
      }
      byte[] jar =
          setupServiceApiHandler.buildVsumJarOrThrow(
              inputs.ecores(), inputs.reactions(), inputs.constraints(), inputs.views());
      succeed(buildId, jar);
    } catch (RuntimeException e) {
      logBuildFailure(buildId, e);
      String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      if (e instanceof SetupServiceException setupServiceError) {
        fail(buildId, message, setupServiceError.getErrorCode(), setupServiceError.getProblems());
      } else {
        fail(buildId, message);
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * Logs a failed build: at WARN without stack trace if the inputs of the VSUM are at fault, at
   * ERROR with the stack trace otherwise. The message of a setup-service error may repeat its
   * response, so it is not logged.
   */
  private static void logBuildFailure(Long buildId, RuntimeException e) {
    boolean inputsAtFault =
        e instanceof VsumBuildingException
            || e instanceof NotFoundException
            || (e instanceof SetupServiceException setupServiceError
                && setupServiceError.isRejectedBySetupService());
    if (inputsAtFault) {
      log.warn("VSUM build {} failed because of its inputs ({})", buildId, describe(e));
    } else {
      log.error("VSUM build {} failed", buildId, e);
    }
  }

  private static String describe(RuntimeException e) {
    if (e instanceof SetupServiceException setupServiceError
        && setupServiceError.getErrorCode() != null) {
      return setupServiceError.getErrorCode();
    }
    return e.getClass().getSimpleName();
  }

  /**
   * Stores a queued build of the given inputs within the caller's transaction. The caller submits
   * it with {@link #submit} once that transaction has committed.
   *
   * @param vsum the VSUM the build belongs to
   * @param requestedBy the user who asked for it
   * @param fingerprint the fingerprint of the inputs to build
   * @return the stored build
   */
  VsumBuild queue(Vsum vsum, User requestedBy, String fingerprint) {
    return vsumBuildRepository.save(
        VsumBuild.builder()
            .vsum(vsum)
            .requestedBy(requestedBy)
            .fingerprint(fingerprint)
            .status(VsumBuildStatus.QUEUED)
            .build());
  }

  /**
   * Hands a queued build to the build executor.
   *
   * @param buildId the queued build
   * @throws VsumBuildingException if the build queue is full; the build is marked failed then
   */
  void submit(Long buildId) {
    try {
      executor.execute(() -> runBuild(buildId));
    } catch (TaskRejectedException e) {
      fail(buildId, QUEUE_FULL_ERROR);
      throw new VsumBuildingException(QUEUE_FULL_ERROR);
    }
  }

  /**
   * Marks the build running and collects its inputs. Returns {@code null} if there is nothing to
   * do: the build is no longer queued, or a twin with the same inputs succeeded in the meantime, in
   * which case this build simply adopts that artifact.
   */
  private VsumBuildInputs start(Long buildId) {
    return transactionTemplate.execute(
        status -> {
          VsumBuild build = vsumBuildRepository.findById(buildId).orElse(null);
          if (build == null || build.getStatus() != VsumBuildStatus.QUEUED) {
            return null;
          }
          Instant now = Instant.now();
          Optional<VsumVersion> version = vsumVersionRepository.findByBuildId(buildId);
          VsumBuildInputs inputs =
              version
                  .map(VsumBuildService::snapshotInputs)
                  .orElseGet(() -> inputCollector.collect(build.getVsum()));
          String fingerprint = inputs.fingerprint();

          if (!build.isForced()) {
            Optional<VsumBuild> twin = findReusable(build.getVsum(), fingerprint);
            if (twin.isPresent()) {
              build.setArtifact(twin.get().getArtifact());
              build.setFingerprint(fingerprint);
              build.setConstraintRuleSets(
                  version.isPresent()
                      ? twin.get().getConstraintRuleSets()
                      : inputCollector.collectConstraintRuleSetNames(build.getVsum()));
              build.setStatus(VsumBuildStatus.SUCCEEDED);
              build.setStartedAt(now);
              build.setFinishedAt(now);
              vsumBuildRepository.save(build);
              version.ifPresent(this::assignNextNumber);
              return null;
            }
          }

          // The inputs may have changed since the request; record what is actually built.
          build.setFingerprint(fingerprint);
          if (version.isEmpty()) {
            // A version's copies do not carry rule set names; its build leaves them unknown.
            build.setConstraintRuleSets(
                inputCollector.collectConstraintRuleSetNames(build.getVsum()));
          }
          build.setStatus(VsumBuildStatus.RUNNING);
          build.setStartedAt(now);
          vsumBuildRepository.save(build);
          // Read the file contents while the transaction is open; the setup-service call runs
          // outside of it.
          loadData(inputs);
          return inputs;
        });
  }

  private void succeed(Long buildId, byte[] jar) {
    transactionTemplate.executeWithoutResult(
        status -> {
          VsumBuild build = vsumBuildRepository.findById(buildId).orElseThrow();
          if (build.getStatus().isTerminal()) {
            // Abandoned while it ran (see VsumVersionService); the late result is dropped.
            log.warn("VSUM build {} finished after it had been abandoned; result dropped", buildId);
            return;
          }
          FileStorage artifact = fileStorageRepository.save(artifact(build.getRequestedBy(), jar));
          build.setArtifact(artifact);
          build.setStatus(VsumBuildStatus.SUCCEEDED);
          build.setFinishedAt(Instant.now());
          vsumBuildRepository.save(build);
          vsumVersionRepository.findByBuildId(buildId).ifPresent(this::assignNextNumber);
          applyRetention(build.getVsum());
        });
  }

  /**
   * Marks the build failed unless it has already finished; a pending version built by it is deleted
   * either way.
   *
   * @param buildId the build
   * @param message why it failed
   */
  void fail(Long buildId, String message) {
    fail(buildId, message, null, null);
  }

  /** Marks the build failed, keeping the error code and problems the setup-service reported. */
  private void fail(Long buildId, String message, String errorCode, List<BuildProblem> problems) {
    transactionTemplate.executeWithoutResult(
        status ->
            vsumBuildRepository
                .findById(buildId)
                .ifPresent(
                    build -> {
                      // A finished build keeps its outcome, e.g. one abandoned while it ran.
                      if (!build.getStatus().isTerminal()) {
                        build.setStatus(VsumBuildStatus.FAILED);
                        build.setErrorMessage(message);
                        build.setErrorCode(errorCode);
                        build.setProblems(problems);
                        build.setFinishedAt(Instant.now());
                        vsumBuildRepository.save(build);
                      }
                      vsumVersionRepository
                          .findByBuildId(buildId)
                          .filter(version -> version.getNumber() == null)
                          .ifPresent(this::deletePendingVersion);
                    }));
  }

  /** Makes the version stable by giving it the next number of its VSUM, which ends its publish. */
  private void assignNextNumber(VsumVersion version) {
    if (version.getNumber() != null) {
      return;
    }
    int latest = vsumVersionRepository.findMaxNumberByVsum(version.getVsum()).orElse(0);
    version.setNumber(latest + 1);
    vsumVersionRepository.save(version);
    publishStatusChanged(version);
  }

  /** Deletes a pending version whose build failed or was abandoned, which ends its publish. */
  private void deletePendingVersion(VsumVersion version) {
    deleteVersion(version);
    publishStatusChanged(version);
  }

  /** Announces that the publish of the version's VSUM ended, once the transaction commits. */
  private void publishStatusChanged(VsumVersion version) {
    applicationEventPublisher.publishEvent(
        new VsumPublishStatusChangedEvent(version.getVsum().getId()));
  }

  /** Deletes a version and its file copies; the version's join rows go with it. */
  private void deleteVersion(VsumVersion version) {
    List<FileStorage> copies = version.allFiles();
    vsumVersionRepository.delete(version);
    fileStorageRepository.deleteAll(copies);
  }

  /** The inputs a version's build is made from: the version's copies, never the working copy. */
  private static VsumBuildInputs snapshotInputs(VsumVersion version) {
    return new VsumBuildInputs(
        List.copyOf(version.getEcores()),
        List.copyOf(version.getReactions()),
        List.copyOf(version.getConstraints()),
        List.copyOf(version.getViews()));
  }

  /**
   * Keeps the artifacts of the newest successful builds only ({@code vsum.build.retention-keep}).
   * The builds of versions are not counted and always keep their artifact.
   */
  private void applyRetention(Vsum vsum) {
    Set<Long> versionBuildIds = vsumVersionRepository.findBuildIdsByVsum(vsum);
    List<VsumBuild> withArtifact =
        vsumBuildRepository
            .findAllByVsumAndStatusAndArtifactIsNotNullOrderByFinishedAtDesc(
                vsum, VsumBuildStatus.SUCCEEDED)
            .stream()
            .filter(build -> !versionBuildIds.contains(build.getId()))
            .toList();
    int keep = properties.getRetentionKeep();
    if (withArtifact.size() <= keep) {
      return;
    }
    Set<FileStorage> released = new LinkedHashSet<>();
    for (VsumBuild old : withArtifact.subList(keep, withArtifact.size())) {
      released.add(old.getArtifact());
      old.setArtifact(null);
    }
    vsumBuildRepository.saveAll(withArtifact);
    deleteUnreferenced(released);
  }

  /**
   * Deletes the given artifacts unless another build still points at them (a build that adopted a
   * twin's artifact shares the row).
   */
  private void deleteUnreferenced(Set<FileStorage> artifacts) {
    for (FileStorage artifact : artifacts) {
      if (vsumBuildRepository.countByArtifact(artifact) == 0) {
        fileStorageRepository.delete(artifact);
      }
    }
  }

  /**
   * Waits until the build has finished and returns its final status.
   *
   * <p>The status is read with {@link VsumBuildRepository#findStatusById} rather than {@code
   * findById}: the request still holds the build in its persistence context and would otherwise
   * never see the status the build worker writes.
   */
  private VsumBuildStatus awaitCompletion(Long buildId) {
    long timeoutSeconds = properties.getWaitTimeoutSeconds();
    Instant deadline = Instant.now().plus(Duration.ofSeconds(timeoutSeconds));
    while (true) {
      VsumBuildStatus status =
          vsumBuildRepository
              .findStatusById(buildId)
              .orElseThrow(() -> new NotFoundException(VSUM_BUILD_ID_NOT_FOUND_ERROR));
      if (status.isTerminal()) {
        return status;
      }
      if (!Instant.now().isBefore(deadline)) {
        throw new VsumBuildingException(String.format(TIMEOUT_ERROR, timeoutSeconds));
      }
      sleep(properties.getPollIntervalMillis());
    }
  }

  /**
   * Creates the exception reporting a failed build, with the error code and problems stored for it,
   * read with {@link VsumBuildRepository#findFailureById} for the reason given at {@link
   * #awaitCompletion}.
   */
  private SetupServiceException buildFailure(Long buildId) {
    return vsumBuildRepository
        .findFailureById(buildId)
        .map(
            failure ->
                new StoredBuildFailureException(
                    Objects.requireNonNullElse(failure.getErrorMessage(), BUILD_FAILED_ERROR),
                    failure.getErrorCode(),
                    failure.getProblems()))
        .orElseGet(() -> new StoredBuildFailureException(BUILD_FAILED_ERROR, null, null));
  }

  private byte[] artifactBytes(Long buildId) {
    return transactionTemplate.execute(
        status ->
            vsumBuildRepository
                .findArtifactDataById(buildId)
                .orElseThrow(() -> new NotFoundException(VSUM_BUILD_ARTIFACT_NOT_FOUND_ERROR)));
  }

  private VsumBuild findBuildEntity(String callerEmail, Long vsumId, Long buildId) {
    Vsum vsum = findMember(callerEmail, vsumId).getVsum();
    return vsumBuildRepository
        .findByIdAndVsum(buildId, vsum)
        .orElseThrow(() -> new NotFoundException(VSUM_BUILD_ID_NOT_FOUND_ERROR));
  }

  private VsumUser findEditor(String callerEmail, Long vsumId) {
    VsumUser member = findMember(callerEmail, vsumId);
    if (!member.getRole().canWrite()) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return member;
  }

  private VsumUser findMember(String callerEmail, Long vsumId) {
    return vsumUserRepository
        .findByVsum_IdAndUser_EmailAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            vsumId, callerEmail)
        .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));
  }

  private Optional<VsumBuild> findReusable(Vsum vsum, String fingerprint) {
    return vsumBuildRepository
        .findFirstByVsumAndFingerprintAndStatusAndArtifactIsNotNullOrderByFinishedAtDesc(
            vsum, fingerprint, VsumBuildStatus.SUCCEEDED);
  }

  private static FileStorage artifact(User owner, byte[] jar) {
    FileStorage artifact = new FileStorage();
    artifact.setFilename(ARTIFACT_FILENAME);
    artifact.setType(FileEnumType.VSUM_JAR);
    artifact.setContentType(ARTIFACT_CONTENT_TYPE);
    artifact.setSizeBytes(jar.length);
    artifact.setSha256(VsumBuildInputs.sha256Hex(jar));
    artifact.setData(jar);
    artifact.setUser(owner);
    return artifact;
  }

  /** Loads the file contents so the inputs can be sent after the transaction has ended. */
  private static void loadData(VsumBuildInputs inputs) {
    for (List<FileStorage> files :
        List.of(inputs.ecores(), inputs.reactions(), inputs.constraints(), inputs.views())) {
      for (FileStorage file : files) {
        file.getData();
      }
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new VsumBuildingException("Interrupted while waiting for the build.");
    }
  }
}
