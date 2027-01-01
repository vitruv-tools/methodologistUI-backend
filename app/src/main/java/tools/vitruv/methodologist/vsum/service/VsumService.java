package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.METAMODEL_IDS_NOT_FOUND_IN_THIS_VSUM_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.VSUM_ID_NOT_FOUND_ERROR;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.general.event.VsumChangedByUserEvent;
import tools.vitruv.methodologist.general.event.VsumRemovedEvent;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.log.AuditLog;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelGroupsPutRequest.MetaModelGroup;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumSyncChangesPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelRelationResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ViewsResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumMemberAccessResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumMetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumResponse;
import tools.vitruv.methodologist.vsum.mapper.LowCodeReactionRequestMapper;
import tools.vitruv.methodologist.vsum.mapper.MetaModelMapper;
import tools.vitruv.methodologist.vsum.mapper.MetaModelRelationMapper;
import tools.vitruv.methodologist.vsum.mapper.VsumMapper;
import tools.vitruv.methodologist.vsum.mapper.VsumViewMapper;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRelationRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumViewRepository;
import tools.vitruv.methodologist.vsum.utilitymethod.EcoreWellFormedness;

/**
 * Service class for managing VSUM (Virtual Single Underlying Model) operations. Handles the
 * business logic for VSUM creation, updates, retrieval, and removal while ensuring proper
 * validation and persistence.
 *
 * <p>Synchronizing the contents of a VSUM, packaging deployment bundles and permanently deleting
 * VSUMs are handled by {@link VsumSyncService}, {@link VsumDeploymentBundleService} and {@link
 * VsumCleanupService}.
 *
 * @see tools.vitruv.methodologist.vsum.model.Vsum
 * @see tools.vitruv.methodologist.vsum.model.repository.VsumRepository
 * @see tools.vitruv.methodologist.vsum.mapper.VsumMapper
 */
@Service
@Slf4j
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class VsumService {
  /** Key of the VSUM layout under which the canvas keeps its meta-model groups. */
  public static final String LAYOUT_META_MODEL_GROUPS = "metaModelGroups";

  /**
   * Orders roles from the most to the least privileged: owner, member, viewer. The database does
   * not prevent a user from having several memberships in one VSUM, so {@link
   * #findVsumWithDetails(Long, Long)} and {@link #findMembersForService(Long)} both resolve such a
   * user to the first of their roles in this order. The collaboration server compares the two
   * answers, so they must agree. The order is spelled out in {@link #privilegeRank(VsumRole)}
   * instead of being taken from the declaration order of {@link VsumRole}.
   */
  private static final Comparator<VsumRole> MOST_PRIVILEGED_FIRST =
      Comparator.comparingInt(VsumService::privilegeRank);

  VsumMapper vsumMapper;
  VsumRepository vsumRepository;
  MetaModelMapper metaModelMapper;
  UserRepository userRepository;
  VsumUserRepository vsumUserRepository;
  VsumUserService vsumUserService;
  MetaModelRelationMapper metaModelRelationMapper;
  VsumMetaModelRepository vsumMetaModelRepository;
  MetaModelRelationRepository metaModelRelationRepository;
  VsumHistoryService vsumHistoryService;
  private final VsumViewRepository vsumViewRepository;
  private final VsumViewMapper vsumViewMapper;
  LowCodeReactionRequestMapper lowCodeReactionRequestMapper;
  MetaModelService metaModelService;
  VsumSyncService vsumSyncService;
  VsumCleanupService vsumCleanupService;
  VsumValidationService vsumValidationService;
  ApplicationEventPublisher applicationEventPublisher;

  /**
   * Creates a new VSUM with the specified details.
   *
   * @param vsumPostRequest DTO containing the VSUM creation details
   * @return the created Vsum entity
   */
  @Transactional
  public Vsum create(Long callerId, VsumPostRequest vsumPostRequest) {
    User user =
        userRepository.findByIdAndRemovedAtIsNull(callerId).orElseThrow(UnauthorizedException::new);
    Vsum vsum = vsumMapper.toVsum(vsumPostRequest);
    vsum.setUser(user);
    vsum = vsumRepository.save(vsum);
    vsumUserService.create(vsum, user, VsumRole.OWNER);
    return vsum;
  }

  /**
   * Updates the specified VSUM entity owned by the caller with the provided request data.
   *
   * <p>Only mutable fields defined in {@link VsumPutRequest} are updated. The operation is
   * transactional. Throws {@link NotFoundException} if the VSUM does not exist, is removed, or does
   * not belong to the caller.
   *
   * @param callerId the ID of the authenticated user; must own the VSUM
   * @param id the identifier of the VSUM to update
   * @param vsumPutRequest the request containing updated VSUM fields
   * @return the updated {@link VsumResponse}
   * @throws tools.vitruv.methodologist.exception.NotFoundException if the VSUM is not found or
   *     unauthorized
   */
  @Transactional
  public VsumResponse update(Long callerId, Long id, VsumPutRequest vsumPutRequest) {
    Vsum vsum =
        vsumRepository
            .findByIdAndUser_IdAndRemovedAtIsNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));
    vsumMapper.updateByVsumPutRequest(vsumPutRequest, vsum);
    vsumRepository.save(vsum);
    return vsumMapper.toVsumResponse(vsum);
  }

  /**
   * Update a VSUM owned by the caller and synchronize its meta-models and relations to match the
   * provided {@link VsumSyncChangesPutRequest}.
   *
   * <p>The method verifies the caller's membership and throws a {@link NotFoundException} when the
   * VSUM or membership is not found. Actual synchronization and persistence are delegated to {@link
   * VsumSyncService#applySyncChanges(Vsum, User, VsumSyncChangesPutRequest, boolean)}; when changes
   * occur a history entry may be created. Publishes a {@link VsumChangedByUserEvent}, so the
   * collaboration server reloads the VSUM once the change is committed.
   *
   * @param callerId the ID of the authenticated user; must be a member of the VSUM
   * @param id the identifier of the VSUM to update
   * @param vsumSyncChangesPutRequest DTO describing desired meta-model ids and relation
   *     definitions; may be {@code null}
   * @return the persisted, updated {@link Vsum}
   * @throws NotFoundException if the VSUM or the caller's membership is not found
   */
  @Transactional
  public Vsum update(Long callerId, Long id, VsumSyncChangesPutRequest vsumSyncChangesPutRequest) {
    VsumUser vsumUser =
        vsumUserRepository
            .findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));

    if (vsumUser.getRole() == VsumRole.VIEWER) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }

    Vsum vsum =
        vsumSyncService.applySyncChanges(
            vsumUser.getVsum(), vsumUser.getUser(), vsumSyncChangesPutRequest, true);
    requestValidationAfterCommit(id);
    applicationEventPublisher.publishEvent(new VsumChangedByUserEvent(id));
    return vsum;
  }

  /**
   * Synchronizes any VSUM with the desired state, without a membership check. Used by the
   * collaboration server's service account, which writes back the changes of all users of a
   * project.
   *
   * <p>The merged changes can't be attributed to one user, so the VSUM's owner is the acting user,
   * e.g. as owner of generated reaction files and creator of history entries. For the same reason,
   * relations may use reaction files that any owner or member of the VSUM uploaded, not only the
   * owner's, see {@link ReactionFileAccess#UPLOADED_BY_EDITORS}. Because the collaboration server
   * saves every few seconds, a change creates a history entry only when one is due, see {@link
   * VsumHistoryService#createBeforeCollaborationWriteback(Vsum)}. No {@link VsumChangedByUserEvent}
   * is published, since the collaboration server made the change itself and needs no reload.
   *
   * @param id the identifier of the VSUM to update
   * @param vsumSyncChangesPutRequest DTO describing desired meta-model ids and relation definitions
   * @return the persisted, updated {@link Vsum}
   * @throws NotFoundException if the VSUM is not found or removed
   */
  @Transactional
  public Vsum updateForService(Long id, VsumSyncChangesPutRequest vsumSyncChangesPutRequest) {
    Vsum vsum = findActiveVsum(id);
    Vsum updatedVsum =
        vsumSyncService.applySyncChanges(
            vsum,
            vsum.getUser(),
            vsumSyncChangesPutRequest,
            () -> vsumHistoryService.createBeforeCollaborationWriteback(vsum),
            ReactionFileAccess.UPLOADED_BY_EDITORS);
    requestValidationAfterCommit(id);
    return updatedVsum;
  }

  /**
   * Updates the name of a meta model within a VSUM without changing the corresponding model-library
   * entry. If the name changes, a {@link VsumChangedByUserEvent} is published.
   *
   * @param callerId the ID of the VSUM member requesting the change
   * @param vsumId the VSUM containing the meta model
   * @param sourceMetaModelId the ID of the source meta model in the model library
   * @param name the new project-specific name
   * @throws NotFoundException if the VSUM membership or meta model link does not exist
   * @throws AccessDeniedException if the caller is a VSUM viewer
   */
  @Transactional
  public void updateMetaModelName(Long callerId, Long vsumId, Long sourceMetaModelId, String name) {
    VsumUser vsumUser = findEditingVsumUser(callerId, vsumId);
    VsumMetaModel vsumMetaModel = findVsumMetaModel(vsumUser.getVsum(), sourceMetaModelId);

    if (Objects.equals(vsumMetaModel.getName(), name)) {
      return;
    }

    vsumHistoryService.create(vsumUser.getVsum(), vsumUser.getUser());
    vsumMetaModel.setName(name);
    vsumMetaModelRepository.save(vsumMetaModel);
    requestValidationAfterCommit(vsumId);
    applicationEventPublisher.publishEvent(new VsumChangedByUserEvent(vsumId));
  }

  /**
   * Replaces the meta-model groups of a VSUM's canvas, stored in its layout under {@value
   * #LAYOUT_META_MODEL_GROUPS}. The other layout keys are kept. Grouping only changes how the
   * canvas shows the project, so no history entry is created and no validation is requested. If the
   * groups change, a {@link VsumChangedByUserEvent} is published, so the collaboration server
   * shares them.
   *
   * @param callerId the ID of the VSUM member requesting the change
   * @param vsumId the VSUM whose groups are replaced
   * @param groups all groups of the canvas
   * @throws NotFoundException if the VSUM membership does not exist
   * @throws AccessDeniedException if the caller is a VSUM viewer
   */
  @Transactional
  public void updateMetaModelGroups(Long callerId, Long vsumId, List<MetaModelGroup> groups) {
    Vsum vsum = findEditingVsumUser(callerId, vsumId).getVsum();
    ArrayNode groupsNode = toJson(groups);
    JsonNode stored = vsum.getLayout();
    if (stored != null && groupsNode.equals(stored.get(LAYOUT_META_MODEL_GROUPS))) {
      return;
    }

    ObjectNode layout =
        stored instanceof ObjectNode storedObject
            ? storedObject.deepCopy()
            : JsonNodeFactory.instance.objectNode();
    layout.set(LAYOUT_META_MODEL_GROUPS, groupsNode);
    vsum.setLayout(layout);
    vsumRepository.save(vsum);
    applicationEventPublisher.publishEvent(new VsumChangedByUserEvent(vsumId));
  }

  private static ArrayNode toJson(List<MetaModelGroup> groups) {
    ArrayNode array = JsonNodeFactory.instance.arrayNode();
    for (MetaModelGroup group : groups) {
      ObjectNode node = array.addObject();
      node.put("id", group.id());
      node.put("primaryKey", group.primaryKey());
      group.memberKeys().forEach(node.putArray("memberKeys")::add);
      node.put("collapsed", group.collapsed());
    }
    return array;
  }

  /**
   * Replaces the Ecore content of a meta model within a VSUM.
   *
   * <p>Only the VSUM's own copy of the meta model is changed; its GenModel is generated when it is
   * downloaded. The model-library entry it was cloned from is not affected. If the content changes,
   * a {@link VsumChangedByUserEvent} is published.
   *
   * @param callerId the ID of the VSUM member requesting the change
   * @param vsumId the VSUM containing the meta model
   * @param sourceMetaModelId the ID of the source meta model in the model library
   * @param ecore the complete new Ecore content
   * @throws NotFoundException if the VSUM membership or meta model link does not exist
   * @throws AccessDeniedException if the caller is a VSUM viewer
   */
  @Transactional
  public void updateMetaModelEcore(
      Long callerId, Long vsumId, Long sourceMetaModelId, String ecore) {
    VsumUser vsumUser = findEditingVsumUser(callerId, vsumId);
    MetaModel projectMetaModel =
        findVsumMetaModel(vsumUser.getVsum(), sourceMetaModelId).getMetaModel();
    boolean changed =
        metaModelService.updateProjectEcore(
            projectMetaModel, ecore.getBytes(StandardCharsets.UTF_8));
    requestValidationAfterCommit(vsumId);
    if (changed) {
      applicationEventPublisher.publishEvent(new VsumChangedByUserEvent(vsumId));
    }
  }

  /**
   * Returns the Ecore content of a meta model within any VSUM, without a membership check. Used by
   * the collaboration server's service account, which loads it into the project's shared document.
   *
   * <p>The content is that of the VSUM's own copy of the meta model, as {@link
   * #updateMetaModelEcoreForService} saves it, decoded as UTF-8. Nothing is changed: no GenModel is
   * generated and no event is published.
   *
   * @param vsumId the VSUM containing the meta model
   * @param sourceMetaModelId the ID of the source meta model in the model library
   * @return the Ecore content; empty if the copy has none
   * @throws NotFoundException if the VSUM is not found or removed, or the meta model is not part of
   *     it (also if it was removed from the VSUM)
   */
  @Transactional(readOnly = true)
  public String findMetaModelEcoreForService(Long vsumId, Long sourceMetaModelId) {
    MetaModel projectMetaModel =
        findVsumMetaModel(findActiveVsum(vsumId), sourceMetaModelId).getMetaModel();
    FileStorage ecoreFile = projectMetaModel.getEcoreFile();
    byte[] content = ecoreFile == null ? null : ecoreFile.getData();
    return content == null ? "" : new String(content, StandardCharsets.UTF_8);
  }

  /**
   * Replaces the Ecore content of a meta model within any VSUM, without a membership check. Used by
   * the collaboration server's service account, which saves every few seconds.
   *
   * <p>Only the VSUM's own copy of the meta model is changed, and its Ecore file keeps its ID. The
   * GenModel is not regenerated, so it may be older than the Ecore. No {@link
   * VsumChangedByUserEvent} is published, since the collaboration server made the change itself and
   * needs no reload. If the content changed, the VSUM is validated after the commit.
   *
   * @param vsumId the VSUM containing the meta model
   * @param sourceMetaModelId the ID of the source meta model in the model library
   * @param ecore the complete new Ecore content
   * @throws NotFoundException if the VSUM is not found or removed, or the meta model is not part of
   *     it
   * @throws tools.vitruv.methodologist.exception.InvalidEcoreException if the content is not
   *     well-formed XML
   */
  @Transactional
  public void updateMetaModelEcoreForService(Long vsumId, Long sourceMetaModelId, String ecore) {
    MetaModel projectMetaModel =
        findVsumMetaModel(findActiveVsum(vsumId), sourceMetaModelId).getMetaModel();
    byte[] content = ecore.getBytes(StandardCharsets.UTF_8);
    EcoreWellFormedness.requireWellFormed(content);
    if (metaModelService.updateProjectEcore(projectMetaModel, content)) {
      requestValidationAfterCommit(vsumId);
    }
  }

  private void requestValidationAfterCommit(Long vsumId) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            try {
              vsumValidationService.requestValidation(vsumId);
            } catch (RuntimeException e) {
              log.error("Validation of VSUM {} could not be requested", vsumId, e);
            }
          }
        });
  }

  private VsumUser findEditingVsumUser(Long callerId, Long vsumId) {
    VsumUser vsumUser =
        vsumUserRepository
            .findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(vsumId, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));

    if (vsumUser.getRole() == VsumRole.VIEWER) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return vsumUser;
  }

  private VsumMetaModel findVsumMetaModel(Vsum vsum, Long sourceMetaModelId) {
    return vsumMetaModelRepository
        .findByVsumAndMetaModel_Source_Id(vsum, sourceMetaModelId)
        .orElseThrow(
            () -> new NotFoundException(METAMODEL_IDS_NOT_FOUND_IN_THIS_VSUM_NOT_FOUND_ERROR));
  }

  /**
   * Retrieves a VSUM by its ID.
   *
   * @param id the ID of the VSUM to retrieve
   * @return VsumResponse DTO containing the VSUM details
   * @throws tools.vitruv.methodologist.exception.NotFoundException if the VSUM ID is not found or
   *     is marked as removed
   */
  @Transactional
  public VsumResponse findById(Long callerId, Long id) {
    Vsum vsum =
        vsumRepository
            .findByIdAndUser_IdAndRemovedAtIsNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));
    return vsumMapper.toVsumResponse(vsum);
  }

  /**
   * Marks a VSUM as removed by setting its removal timestamp. Publishes a {@link VsumRemovedEvent},
   * so the collaboration server disconnects the users who still have the VSUM open.
   *
   * @param id the ID of the VSUM to remove
   * @return the removed Vsum entity
   * @throws tools.vitruv.methodologist.exception.NotFoundException if the VSUM ID is not found or
   *     is marked as removed
   */
  @Transactional
  public Vsum remove(Long callerId, Long id) {
    Vsum vsum =
        vsumRepository
            .findByIdAndUser_IdAndRemovedAtIsNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));
    vsum.setRemovedAt(Instant.now());
    vsumRepository.save(vsum);
    applicationEventPublisher.publishEvent(new VsumRemovedEvent(id));
    AuditLog.afterCommit(() -> log.info("VSUM {} moved to the trash", id));
    return vsum;
  }

  /**
   * Fetches a VSUM owned by the caller and returns its details together with the mapped meta-models
   * and views. Throws {@code NotFoundException} if the VSUM does not exist or does not belong to
   * the caller.
   *
   * <p>The response also carries the caller's role in the VSUM and the caller's user ID. The
   * collaboration server reads both when a user connects; the ID lets it find the user's
   * connections when it checks a project's members again. A caller with several memberships in the
   * VSUM gets the most privileged of their roles, the same one {@link #findMembersForService(Long)}
   * lists for them.
   *
   * @param callerId the ID of the authenticated user (owner of the VSUM)
   * @param id the VSUM id to fetch
   * @return a response DTO with VSUM data, meta-models, views, and the caller's role and ID
   * @throws NotFoundException if no matching VSUM is found
   */
  @Transactional(readOnly = true)
  public VsumMetaModelResponse findVsumWithDetails(Long callerId, Long id) {
    User user =
        userRepository
            .findByIdAndRemovedAtIsNull(callerId)
            .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));

    Vsum vsum = findActiveVsum(id);

    VsumUser callerVsumUser =
        vsum.getVsumUsers().stream()
            .filter(vsumUser -> vsumUser.getUser().equals(user))
            .min(Comparator.comparing(VsumUser::getRole, MOST_PRIVILEGED_FIRST))
            .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));

    VsumMetaModelResponse response = toDetailsResponse(vsum);
    response.setRole(callerVsumUser.getRole());
    response.setUserId(user.getId());
    return response;
  }

  /**
   * Returns the details of any VSUM, without a membership check. Used by the collaboration server's
   * service account. The response is the same as for {@link #findVsumWithDetails(Long, Long)},
   * except that it has no role and no user ID, because the service account is not a member, and
   * that it also lists the removed meta models and relations, so they can be shown and restored.
   *
   * @param id the VSUM id to fetch
   * @return a response DTO with VSUM data, meta-models, and views
   * @throws NotFoundException if the VSUM is not found or removed
   */
  @Transactional(readOnly = true)
  public VsumMetaModelResponse findVsumWithDetailsForService(Long id) {
    Vsum vsum = findActiveVsum(id);
    VsumMetaModelResponse response = toDetailsResponse(vsum);
    response.setRemovedMetaModels(
        vsumMetaModelRepository.findRemovedByVsumId(id).stream()
            .map(this::toProjectMetaModelResponse)
            .toList());
    response.setRemovedMetaModelsRelation(
        metaModelRelationRepository.findRemovedByVsumId(id).stream()
            .map(
                relation ->
                    metaModelRelationMapper.toMetaModelRelationResponse(
                        relation, lowCodeReactionRequestMapper))
            .toList());
    return response;
  }

  /**
   * Returns the active users of any VSUM with their roles, without a membership check. Used by the
   * collaboration server's service account to check the open connections of a project again after
   * the backend told it that access was taken away. Users who removed their account are left out.
   *
   * <p>Every user is listed once. A user with several memberships in the VSUM gets the most
   * privileged of their roles, the same one {@link #findVsumWithDetails(Long, Long)} returns to
   * them. The users keep the order in which their first membership was found.
   *
   * @param id the VSUM id
   * @return the user ID and role of every active user of the VSUM, the owner included
   * @throws NotFoundException if the VSUM is not found or removed
   */
  @Transactional(readOnly = true)
  public List<VsumMemberAccessResponse> findMembersForService(Long id) {
    // Checked without loading the VSUM, whose collections are fetched eagerly.
    if (!vsumRepository.existsByIdAndRemovedAtIsNull(id)) {
      throw new NotFoundException(VSUM_ID_NOT_FOUND_ERROR);
    }
    Map<Long, VsumRole> roleByUserId =
        vsumUserRepository.findAllByVsum_IdAndUser_RemovedAtIsNull(id).stream()
            .collect(
                Collectors.toMap(
                    vsumUser -> vsumUser.getUser().getId(),
                    VsumUser::getRole,
                    BinaryOperator.minBy(MOST_PRIVILEGED_FIRST),
                    LinkedHashMap::new));
    return roleByUserId.entrySet().stream()
        .map(entry -> new VsumMemberAccessResponse(entry.getKey(), entry.getValue()))
        .toList();
  }

  /**
   * Ranks a role for {@link #MOST_PRIVILEGED_FIRST}; the lower, the more privileged. A new role
   * does not compile until it is ranked here.
   */
  private static int privilegeRank(VsumRole role) {
    return switch (role) {
      case OWNER -> 0;
      case MEMBER -> 1;
      case VIEWER -> 2;
    };
  }

  private Vsum findActiveVsum(Long id) {
    return vsumRepository
        .findByIdAndRemovedAtIsNull(id)
        .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));
  }

  /**
   * Describes the VSUM as {@code GET /api/v1/vsums/{id}/details} returns it, without the caller's
   * role and user ID. Publishing stores this as what the canvas showed (see {@link
   * VsumVersionService}).
   *
   * @param vsum the VSUM; its meta models, relations and views must be loadable, i.e. the call has
   *     to run inside a transaction
   * @return a new response for the VSUM
   */
  VsumMetaModelResponse toDetailsResponse(Vsum vsum) {
    VsumMetaModelResponse response = vsumMapper.toVsumMetaModelResponse(vsum);

    List<VsumMetaModel> vsumMetaModels =
        vsum.getVsumMetaModels() == null ? List.of() : List.copyOf(vsum.getVsumMetaModels());
    Map<Long, String> projectMetaModelNames =
        vsumMetaModels.stream()
            .collect(
                Collectors.toMap(
                    vsumMetaModel -> vsumMetaModel.getMetaModel().getId(),
                    this::projectMetaModelName,
                    (first, second) -> first));

    List<MetaModelResponse> metaModels =
        vsumMetaModels.stream().map(this::toProjectMetaModelResponse).toList();
    response.setMetaModels(metaModels);

    List<MetaModelRelationResponse> metaModelRelation =
        (vsum.getMetaModelRelations() == null
                ? List.<MetaModelRelation>of()
                : vsum.getMetaModelRelations())
            .stream()
                .map(
                    relation ->
                        metaModelRelationMapper.toMetaModelRelationResponse(
                            relation, lowCodeReactionRequestMapper))
                .toList();
    response.setMetaModelsRelation(metaModelRelation);

    List<ViewsResponse> views =
        vsumViewRepository.findAllByVsum(vsum).stream()
            .map(vsumViewMapper::toViewsResponse)
            .toList();
    applyProjectMetaModelNames(views, projectMetaModelNames);
    response.setViews(views);

    return response;
  }

  private MetaModelResponse toProjectMetaModelResponse(VsumMetaModel vsumMetaModel) {
    MetaModelResponse response = metaModelMapper.toMetaModelResponse(vsumMetaModel.getMetaModel());
    response.setName(projectMetaModelName(vsumMetaModel));
    return response;
  }

  private String projectMetaModelName(VsumMetaModel vsumMetaModel) {
    return vsumMetaModel.getName() == null
        ? vsumMetaModel.getMetaModel().getName()
        : vsumMetaModel.getName();
  }

  private void applyProjectMetaModelNames(
      List<ViewsResponse> views, Map<Long, String> projectMetaModelNames) {
    for (ViewsResponse view : views) {
      if (view.getAssignedModels() == null) {
        continue;
      }
      for (MetaModelResponse assignedModel : view.getAssignedModels()) {
        String projectMetaModelName = projectMetaModelNames.get(assignedModel.getId());
        if (projectMetaModelName != null) {
          assignedModel.setName(projectMetaModelName);
        }
      }
    }
  }

  /**
   * Retrieves all active VSUMs associated with the specified user, optionally filtered by VSUM
   * name, with pagination.
   *
   * <p>If {@code name} is provided and not blank, only VSUMs whose names contain the substring
   * (case-insensitive) are returned. Otherwise, all active VSUMs for the user are fetched.
   *
   * @param callerId the ID of the user whose VSUMs to retrieve
   * @param name optional substring to filter VSUM names (case-insensitive)
   * @param pageable pagination information
   * @return list of {@link VsumResponse} DTOs representing the user's active VSUMs
   */
  @Transactional(readOnly = true)
  public List<VsumResponse> findAllByUser(Long callerId, String name, Pageable pageable) {
    final boolean hasName = name != null && !name.isBlank();

    List<VsumUser> vsumUsers =
        hasName
            ? vsumUserRepository
                .findAllByUser_IdAndVsum_NameContainingIgnoreCaseAndVsum_RemovedAtIsNull(
                    callerId, name, pageable)
            : vsumUserRepository.findAllByUser_IdAndVsum_RemovedAtIsNull(callerId, pageable);

    Map<Long, VsumUser> vsumUserMap =
        vsumUsers.stream()
            .collect(Collectors.toMap(vsumUser -> vsumUser.getVsum().getId(), Function.identity()));
    Map<Long, VsumResponse> response =
        vsumUsers.stream()
            .map(VsumUser::getVsum)
            .map(vsumMapper::toVsumResponse)
            .collect(Collectors.toMap(VsumResponse::getId, Function.identity()));

    vsumUserMap
        .keySet()
        .forEach(aLong -> response.get(aLong).setRole(vsumUserMap.get(aLong).getRole()));
    return response.values().stream().toList();
  }

  /**
   * Retrieves removed VSUMs associated with the specified user and maps them to response DTOs.
   *
   * <p>Returns VSUMs where the related {@code Vsum.removedAt} is not {@code null}. Results are
   * fetched via {@code vsumUserRepository.findAllByUser_IdAndVsum_RemovedAtIsNotNull(...)} and
   * mapped to {@link VsumResponse} instances using {@code vsumMapper}.
   *
   * @param callerId the ID of the user whose removed VSUMs should be retrieved
   * @param pageable pagination information
   * @return a list of {@link VsumResponse} DTOs for the user's removed VSUMs
   */
  @Transactional(readOnly = true)
  public List<VsumResponse> findAllRemoved(Long callerId, Pageable pageable) {
    List<VsumUser> vsumUsers =
        vsumUserRepository.findAllByUser_IdAndVsum_RemovedAtIsNotNull(callerId, pageable);

    return vsumUsers.stream().map(VsumUser::getVsum).map(vsumMapper::toVsumResponse).toList();
  }

  /**
   * Permanently deletes a {@link Vsum} from the trash of the calling owner, without waiting for the
   * 30-day cleanup.
   *
   * <p>Runs the same cleanup as {@link VsumCleanupService#delete()}: the project's user
   * relationships, history, meta-model copies, relations and builds are removed. Meta models of the
   * model library that were used only by this project can be deleted afterwards. The operation
   * cannot be undone. Publishes a {@link VsumRemovedEvent}, in case the collaboration server still
   * has the project open, e.g. because the notification of the move to the trash failed.
   *
   * @param callerId the ID of the authenticated user; must own the VSUM
   * @param id the identifier of the VSUM to delete permanently
   * @throws NotFoundException if the VSUM does not exist, is not in the trash, or is not owned by
   *     the caller
   */
  @Transactional
  public void deletePermanently(Long callerId, Long id) {
    Vsum vsum =
        vsumRepository
            .findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));

    vsumCleanupService.deleteProjectData(vsum);
    applicationEventPublisher.publishEvent(new VsumRemovedEvent(id));
  }

  /**
   * Restores a previously removed {@link Vsum} owned by the active user by clearing its removal
   * timestamp.
   *
   * @param callerId the ID of the authenticated user requesting recovery
   * @param id the identifier of the removed {@link Vsum} to recover
   * @throws tools.vitruv.methodologist.exception.NotFoundException if no matching removed VSUM is
   *     found
   */
  @Transactional
  public void recovery(Long callerId, Long id) {
    Vsum vsum =
        vsumRepository
            .findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(id, callerId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));

    vsum.setRemovedAt(null);
    vsumRepository.save(vsum);
    AuditLog.afterCommit(() -> log.info("VSUM {} restored from the trash", id));
  }
}
