package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.general.service.FileStorageService.NEO_JOIN_EXTENSION;
import static tools.vitruv.methodologist.messages.Error.LAYOUT_MUST_BE_JSON_OBJECT_ERROR;
import static tools.vitruv.methodologist.messages.Error.LAYOUT_TOO_LARGE_ERROR;
import static tools.vitruv.methodologist.messages.Error.VIEW_FILE_REQUIRED_ERROR;
import static tools.vitruv.methodologist.messages.Error.VIEW_ID_NOT_UNIQUE_ERROR;
import static tools.vitruv.methodologist.messages.Error.VIEW_NAME_NOT_UNIQUE_ERROR;
import static tools.vitruv.methodologist.messages.Error.VIEW_NAME_TOO_LONG_ERROR;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.BadRequestException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.InvalidLayoutException;
import tools.vitruv.methodologist.general.MemoizedSupplier;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.controller.dto.request.MetaModelRelationRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ViewRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumSyncChangesPutRequest;
import tools.vitruv.methodologist.vsum.mapper.LowCodeReactionRequestMapper;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;
import tools.vitruv.methodologist.vsum.model.VsumView;
import tools.vitruv.methodologist.vsum.model.VsumViewMetaModel;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRelationRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumViewMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumViewRepository;

/**
 * Service that synchronizes the meta models, meta-model relations and views of a {@link Vsum} with
 * a desired state.
 *
 * <p>Used when a member saves the changes made to a VSUM, when the collaboration server writes a
 * VSUM back (see {@link VsumService}), and when a VSUM is reverted to an earlier history entry (see
 * {@link VsumHistoryService}).
 */
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class VsumSyncService {

  static final int MAX_LAYOUT_BYTES = 1024 * 1024;

  /** Maximum length of a view name, the size of its column. */
  private static final int MAX_VIEW_NAME_LENGTH = 255;

  /** Name of a new view whose file name gives none. */
  private static final String DEFAULT_VIEW_NAME = "view";

  VsumRepository vsumRepository;
  VsumMetaModelService vsumMetaModelService;
  VsumMetaModelRepository vsumMetaModelRepository;
  MetaModelRelationService metaModelRelationService;
  MetaModelRelationRepository metaModelRelationRepository;
  VsumHistoryService vsumHistoryService;
  VsumViewMetaModelService vsumViewMetaModelService;
  VsumViewService vsumViewService;
  VsumViewRepository vsumViewRepository;
  VsumViewMetaModelRepository vsumViewMetaModelRepository;
  FineGranularMetaModelRelationService fineGranularMetaModelRelationService;
  LowCodeReactionRequestMapper lowCodeReactionRequestMapper;

  /**
   * Synchronize the given {@link Vsum} to match the desired state described by the {@link
   * VsumSyncChangesPutRequest}.
   *
   * <p>The method will:
   *
   * <p>Change persistence and creation/deletion work is delegated to domain services. If {@code
   * createHistory} is {@code true} and any change is detected, a history entry for the provided
   * {@code user} is created. The updated {@link Vsum} is saved before being returned. Relations may
   * only use reaction files {@code user} uploaded or the VSUM already uses ({@link
   * ReactionFileAccess#UPLOADED_BY_CALLER}).
   *
   * <p>Runtime exceptions from delegated services (for example {@link
   * tools.vitruv.methodologist.exception.NotFoundException} or {@link
   * org.springframework.security.access.AccessDeniedException}) may be propagated.
   *
   * @param vsum the target {@link Vsum} to update; must not be {@code null}
   * @param user the acting {@link User} used for history creation when changes occur
   * @param vsumSyncChangesPutRequest DTO describing desired meta-model ids and relation requests;
   *     may be {@code null} and will be treated as empty
   * @param createHistory when {@code true}, create a history record if any modifications are made
   * @return the persisted, updated {@link Vsum}
   */
  @Transactional
  public Vsum applySyncChanges(
      Vsum vsum,
      User user,
      VsumSyncChangesPutRequest vsumSyncChangesPutRequest,
      boolean createHistory) {
    return syncChanges(
        vsum,
        user,
        vsumSyncChangesPutRequest,
        createHistory ? () -> vsumHistoryService.create(vsum, user) : () -> {},
        ReactionFileAccess.UPLOADED_BY_CALLER);
  }

  /**
   * Synchronizes the given {@link Vsum} like {@link #applySyncChanges(Vsum, User,
   * VsumSyncChangesPutRequest, boolean)}, but runs {@code beforeChange} instead of creating a
   * history record: once, before the first modification, and only if any modifications are made. A
   * change of only the layout does not run it.
   *
   * @param vsum the target {@link Vsum} to update; must not be {@code null}
   * @param user the acting {@link User}
   * @param vsumSyncChangesPutRequest DTO describing the desired state
   * @param beforeChange runs before the first modification, e.g. to snapshot the VSUM
   * @param reactionFileAccess whose reaction files the requested relations may use
   * @return the persisted, updated {@link Vsum}
   */
  @Transactional
  public Vsum applySyncChanges(
      Vsum vsum,
      User user,
      VsumSyncChangesPutRequest vsumSyncChangesPutRequest,
      Runnable beforeChange,
      ReactionFileAccess reactionFileAccess) {
    return syncChanges(vsum, user, vsumSyncChangesPutRequest, beforeChange, reactionFileAccess);
  }

  /**
   * The synchronization of both {@code applySyncChanges} methods, called directly so that it runs
   * in their transaction.
   */
  private Vsum syncChanges(
      Vsum vsum,
      User user,
      VsumSyncChangesPutRequest vsumSyncChangesPutRequest,
      Runnable beforeChange,
      ReactionFileAccess reactionFileAccess) {
    VsumSyncPlan plan = buildSyncPlan(vsum, vsumSyncChangesPutRequest);
    applySyncPlan(vsum, user, plan, beforeChange, reactionFileAccess);
    vsumRepository.save(vsum);
    return vsum;
  }

  /**
   * Plans how the VSUM becomes the desired state of the request: its layout, meta models, relations
   * and views. Changes nothing.
   *
   * @throws InvalidLayoutException if the request's layout is invalid
   */
  private VsumSyncPlan buildSyncPlan(Vsum vsum, VsumSyncChangesPutRequest request) {
    JsonNode layoutToStore = validatedLayout(request).orElse(null);
    List<MetaModelRelationRequest> desiredRelations =
        normalizeMetaModelRelationRequests(request.getMetaModelRelationRequests());
    MetaModelSyncPlan metaModelSyncPlan = planMetaModels(vsum, request);
    RelationSyncPlan relationSyncPlan =
        planRelations(
            vsum,
            desiredRelations,
            normalizeMetaModelRelationRequests(request.getRemovedMetaModelRelationRequests()),
            metaModelSyncPlan.permanentlyDeletedIds());
    ViewSyncPlan viewSyncPlan =
        buildViewSyncPlan(vsum, request.getViewRequests(), metaModelSyncPlan.desiredIds());
    return new VsumSyncPlan(
        layoutToStore, desiredRelations, metaModelSyncPlan, relationSyncPlan, viewSyncPlan);
  }

  /**
   * Applies a plan of {@link #buildSyncPlan}. Runs {@code beforeChange} before the first
   * modification if the plan changes anything but the layout. Relations and views that reference
   * meta models are removed before, and added after, the meta models they reference.
   */
  private void applySyncPlan(
      Vsum vsum,
      User user,
      VsumSyncPlan plan,
      Runnable beforeChange,
      ReactionFileAccess reactionFileAccess) {
    MemoizedSupplier<Boolean> vsumHistorySaveSupplier =
        new MemoizedSupplier<>(
            () -> {
              beforeChange.run();
              return true;
            });

    if (plan.hasChanges()) {
      vsumHistorySaveSupplier.get();
    }

    removeMetaModelRelations(vsum, plan.relations());
    removeViews(vsum, plan.views());
    removeVsumMetaModels(vsum, plan.metaModels());
    addVsumMetaModels(vsum, plan.metaModels());
    renameVsumMetaModels(plan.metaModels());
    addViews(vsum, plan.views());
    applyRelationChanges(vsum, user, plan, vsumHistorySaveSupplier, reactionFileAccess);

    if (plan.layout() != null) {
      vsum.setLayout(plan.layout());
    }
  }

  /**
   * Restores, creates and updates the relations of the plan, then updates their fine-granular
   * relations.
   */
  private void applyRelationChanges(
      Vsum vsum,
      User user,
      VsumSyncPlan plan,
      MemoizedSupplier<Boolean> vsumHistorySaveSupplier,
      ReactionFileAccess reactionFileAccess) {
    RelationSyncPlan relationSyncPlan = plan.relations();
    metaModelRelationService.restore(vsum, relationSyncPlan.toRestore());

    Map<MetaModelRelationRequest, MetaModelRelation> requestToRelation =
        new HashMap<>(relationSyncPlan.toUpdate());
    requestToRelation.putAll(
        addMetaModelRelations(
            vsum,
            user,
            plan.desiredRelations(),
            relationSyncPlan.toAddPairs(),
            reactionFileAccess));
    requestToRelation.putAll(
        updateMetaModelRelations(vsum, user, relationSyncPlan.toUpdate(), reactionFileAccess));

    fineGranularMetaModelRelationService.update(
        user.getEmail(), requestToRelation, vsumHistorySaveSupplier, reactionFileAccess);
  }

  /**
   * Plans the changes of the VSUM's meta models.
   *
   * <ul>
   *   <li>Without meta model IDs, the VSUM keeps its meta models; an empty list removes them all.
   *   <li>Meta models the request leaves out are removed, unless they are deleted for good.
   *   <li>Kept meta models whose desired name differs from their current one are renamed.
   * </ul>
   */
  private MetaModelSyncPlan planMetaModels(Vsum vsum, VsumSyncChangesPutRequest request) {
    List<Long> metaModelIds = request.getMetaModelIds();
    List<VsumMetaModel> existingVsumMetaModels = vsumMetaModelRepository.findAllByVsum(vsum);
    Map<Long, String> desiredNames = normalizeMetaModelNames(request.getMetaModelNames());

    Set<Long> existingIds =
        existingVsumMetaModels.stream().map(VsumSyncService::sourceId).collect(Collectors.toSet());

    Set<Long> desiredIds =
        metaModelIds == null
            ? existingIds
            : metaModelIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());

    Set<Long> permanentlyDeletedIds = normalizeIds(request.getPermanentlyDeletedMetaModelIds());
    permanentlyDeletedIds.removeAll(desiredIds);
    List<VsumMetaModel> toDeletePermanently =
        permanentlyDeletedVsumMetaModels(vsum, existingVsumMetaModels, permanentlyDeletedIds);

    List<VsumMetaModel> toRemove =
        existingVsumMetaModels.stream()
            .filter(
                vsumMetaModel -> {
                  Long sourceId = sourceId(vsumMetaModel);
                  return !desiredIds.contains(sourceId)
                      && !permanentlyDeletedIds.contains(sourceId);
                })
            .toList();

    Set<Long> toAddIds = new HashSet<>(desiredIds);
    toAddIds.removeAll(existingIds);

    List<VsumMetaModel> toRename =
        existingVsumMetaModels.stream()
            .filter(
                vsumMetaModel -> {
                  Long sourceId = sourceId(vsumMetaModel);
                  String name = desiredNames.get(sourceId);
                  return desiredIds.contains(sourceId)
                      && name != null
                      && !name.equals(projectMetaModelName(vsumMetaModel));
                })
            .toList();

    return new MetaModelSyncPlan(
        desiredIds,
        desiredNames,
        permanentlyDeletedIds,
        toRemove,
        toDeletePermanently,
        toAddIds,
        toRename);
  }

  /** Returns the library ID of the meta model a VSUM's meta model is a copy of. */
  private static Long sourceId(VsumMetaModel vsumMetaModel) {
    return vsumMetaModel.getMetaModel().getSource().getId();
  }

  /** Returns the existing relations whose desired request differs from what is stored. */
  private Map<MetaModelRelationRequest, MetaModelRelation> changedMetaModelRelations(
      List<MetaModelRelationRequest> desiredMetaModelRelation,
      Map<String, MetaModelRelation> existingByPair) {
    Map<MetaModelRelationRequest, MetaModelRelation> changed = new HashMap<>();
    for (MetaModelRelationRequest request : desiredMetaModelRelation) {
      String key = request.getSourceId() + ":" + request.getTargetId();
      MetaModelRelation existing = existingByPair.get(key);
      if (existing != null && !request.equals(lowCodeReactionRequestMapper, existing)) {
        changed.put(request, existing);
      }
    }
    return changed;
  }

  /**
   * Plans the changes of the VSUM's relations, one per pair of meta models.
   *
   * <ul>
   *   <li>A desired pair updates the relation of that pair, restores it if it was removed, or
   *       creates it.
   *   <li>A relation the request leaves out is kept as removed if the request lists it as removed,
   *       and deleted otherwise. So is a removed relation.
   *   <li>Relations of permanently deleted meta models are deleted.
   * </ul>
   */
  private RelationSyncPlan planRelations(
      Vsum vsum,
      List<MetaModelRelationRequest> desired,
      List<MetaModelRelationRequest> removedRequests,
      Set<Long> permanentlyDeletedIds) {
    Map<String, MetaModelRelation> existingByPair =
        byPair(metaModelRelationRepository.findAllByVsum(vsum));
    Map<String, MetaModelRelation> removedByPair =
        byPair(metaModelRelationRepository.findRemovedByVsumId(vsum.getId()));
    Set<String> desiredPairs =
        desired.stream().map(VsumSyncService::pairKey).collect(Collectors.toSet());
    Set<String> keptRemovedPairs =
        removedRequests.stream().map(VsumSyncService::pairKey).collect(Collectors.toSet());

    List<MetaModelRelation> toDelete = new ArrayList<>();
    List<MetaModelRelation> toMarkRemoved = new ArrayList<>();
    existingByPair.forEach(
        (pair, relation) -> {
          if (desiredPairs.contains(pair) && !touches(relation, permanentlyDeletedIds)) {
            return;
          }
          if (keptRemovedPairs.contains(pair) && !touches(relation, permanentlyDeletedIds)) {
            toMarkRemoved.add(relation);
          } else {
            toDelete.add(relation);
          }
        });

    Map<String, MetaModelRelation> toRestore = new HashMap<>();
    removedByPair.forEach(
        (pair, relation) -> {
          if (touches(relation, permanentlyDeletedIds)) {
            toDelete.add(relation);
          } else if (desiredPairs.contains(pair)) {
            toRestore.put(pair, relation);
          } else if (!keptRemovedPairs.contains(pair)) {
            toDelete.add(relation);
          }
        });

    Map<String, MetaModelRelation> existingOrRestored = new HashMap<>(existingByPair);
    existingOrRestored.putAll(toRestore);
    Set<String> toAddPairs = new HashSet<>(desiredPairs);
    toAddPairs.removeAll(existingOrRestored.keySet());

    return new RelationSyncPlan(
        toDelete,
        toMarkRemoved,
        List.copyOf(toRestore.values()),
        toAddPairs,
        changedMetaModelRelations(desired, existingOrRestored));
  }

  private static Map<String, MetaModelRelation> byPair(List<MetaModelRelation> relations) {
    Map<String, MetaModelRelation> byPair = new HashMap<>();
    for (MetaModelRelation relation : relations) {
      byPair.put(
          relation.getSource().getSource().getId() + ":" + relation.getTarget().getSource().getId(),
          relation);
    }
    return byPair;
  }

  private static String pairKey(MetaModelRelationRequest request) {
    return request.getSourceId() + ":" + request.getTargetId();
  }

  /** Whether a relation connects a meta model whose library ID is in {@code metaModelIds}. */
  private static boolean touches(MetaModelRelation relation, Set<Long> metaModelIds) {
    return metaModelIds.contains(relation.getSource().getSource().getId())
        || metaModelIds.contains(relation.getTarget().getSource().getId());
  }

  /** Deletes the relations the plan deletes, and marks those it keeps as removed. */
  private void removeMetaModelRelations(Vsum vsum, RelationSyncPlan plan) {
    if (!plan.toDelete().isEmpty()) {
      metaModelRelationService.delete(plan.toDelete());
      if (vsum.getMetaModelRelations() != null) {
        plan.toDelete().forEach(vsum.getMetaModelRelations()::remove);
      }
    }
    metaModelRelationService.remove(vsum, plan.toMarkRemoved());
  }

  /**
   * Returns the links, removed ones included, of the meta models to delete for good.
   *
   * @param vsum the VSUM
   * @param existing the links that are not removed
   * @param permanentlyDeletedIds library IDs of the meta models to delete
   */
  private List<VsumMetaModel> permanentlyDeletedVsumMetaModels(
      Vsum vsum, List<VsumMetaModel> existing, Set<Long> permanentlyDeletedIds) {
    if (permanentlyDeletedIds.isEmpty()) {
      return List.of();
    }
    List<VsumMetaModel> links = new ArrayList<>(existing);
    links.addAll(vsumMetaModelRepository.findRemovedByVsumId(vsum.getId()));
    return links.stream()
        .filter(link -> permanentlyDeletedIds.contains(link.getMetaModel().getSource().getId()))
        .toList();
  }

  private static Set<Long> normalizeIds(List<Long> ids) {
    if (ids == null) {
      return new HashSet<>();
    }
    return ids.stream().filter(Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
  }

  /**
   * The planned changes of a VSUM's relations; see {@link #planRelations}.
   *
   * @param toDelete relations to delete
   * @param toMarkRemoved relations to keep as removed
   * @param toRestore removed relations to restore before they are updated
   * @param toAddPairs pairs of library IDs ({@code source:target}) to create relations for
   * @param toUpdate desired requests whose relation, existing or restored, has to change
   */
  private record RelationSyncPlan(
      List<MetaModelRelation> toDelete,
      List<MetaModelRelation> toMarkRemoved,
      List<MetaModelRelation> toRestore,
      Set<String> toAddPairs,
      Map<MetaModelRelationRequest, MetaModelRelation> toUpdate) {

    boolean hasChanges() {
      return !toDelete.isEmpty()
          || !toMarkRemoved.isEmpty()
          || !toRestore.isEmpty()
          || !toAddPairs.isEmpty()
          || !toUpdate.isEmpty();
    }
  }

  /**
   * Removes the meta models the request leaves out and deletes those to delete for good. Removed
   * ones are only marked as removed, so adding them back restores the VSUM's copies with their
   * changes (see {@link #addVsumMetaModels}).
   */
  private void removeVsumMetaModels(Vsum vsum, MetaModelSyncPlan plan) {
    if (!plan.toRemove().isEmpty()) {
      vsumMetaModelService.remove(vsum, plan.toRemove());
    }
    if (!plan.toDeletePermanently().isEmpty()) {
      vsumMetaModelService.delete(vsum, plan.toDeletePermanently());
    }
  }

  /** Adds meta models: restores removed ones with their copies, and clones the others. */
  private void addVsumMetaModels(Vsum vsum, MetaModelSyncPlan plan) {
    Set<Long> toAddIds = plan.toAddIds();
    Map<Long, String> desiredMetaModelNames = plan.desiredNames();
    if (toAddIds.isEmpty()) {
      return;
    }
    Set<Long> toCreateIds = new HashSet<>(toAddIds);
    toCreateIds.removeAll(vsumMetaModelService.restore(vsum, toAddIds, desiredMetaModelNames));
    if (toCreateIds.isEmpty()) {
      return;
    }
    if (desiredMetaModelNames.isEmpty()) {
      vsumMetaModelService.create(vsum, toCreateIds);
    } else {
      vsumMetaModelService.create(vsum, toCreateIds, desiredMetaModelNames);
    }
  }

  private void renameVsumMetaModels(MetaModelSyncPlan plan) {
    List<VsumMetaModel> renamedVsumMetaModels = plan.toRename();
    if (renamedVsumMetaModels.isEmpty()) {
      return;
    }
    renamedVsumMetaModels.forEach(
        vsumMetaModel -> vsumMetaModel.setName(plan.desiredNames().get(sourceId(vsumMetaModel))));
    vsumMetaModelRepository.saveAll(renamedVsumMetaModels);
  }

  /**
   * The planned changes of a VSUM's meta models; see {@link #planMetaModels}.
   *
   * @param desiredIds library IDs of the meta models the VSUM has afterwards
   * @param desiredNames desired names by library ID
   * @param permanentlyDeletedIds library IDs of the meta models to delete for good
   * @param toRemove meta models to mark as removed
   * @param toDeletePermanently meta models, removed ones included, to delete for good
   * @param toAddIds library IDs of the meta models to restore or add
   * @param toRename kept meta models to rename
   */
  private record MetaModelSyncPlan(
      Set<Long> desiredIds,
      Map<Long, String> desiredNames,
      Set<Long> permanentlyDeletedIds,
      List<VsumMetaModel> toRemove,
      List<VsumMetaModel> toDeletePermanently,
      Set<Long> toAddIds,
      List<VsumMetaModel> toRename) {

    boolean hasChanges() {
      return !toRemove.isEmpty()
          || !toDeletePermanently.isEmpty()
          || !toAddIds.isEmpty()
          || !toRename.isEmpty();
    }
  }

  /**
   * The planned synchronization of a VSUM; see {@link #buildSyncPlan}.
   *
   * @param layout the layout to store, or {@code null} to keep the stored one
   * @param desiredRelations the normalized requests of the relations the VSUM has afterwards
   * @param metaModels the planned changes of the meta models
   * @param relations the planned changes of the relations
   * @param views the planned changes of the views
   */
  private record VsumSyncPlan(
      JsonNode layout,
      List<MetaModelRelationRequest> desiredRelations,
      MetaModelSyncPlan metaModels,
      RelationSyncPlan relations,
      ViewSyncPlan views) {

    /** Whether the plan changes anything but the layout. */
    boolean hasChanges() {
      return metaModels.hasChanges() || relations.hasChanges() || views.hasChanges();
    }
  }

  /** Creates the new relations; returns them by request, or an empty map if none were created. */
  private Map<MetaModelRelationRequest, MetaModelRelation> addMetaModelRelations(
      Vsum vsum,
      User user,
      List<MetaModelRelationRequest> desiredMetaModelRelation,
      Set<String> toAddPairs,
      ReactionFileAccess reactionFileAccess) {
    if (toAddPairs.isEmpty()) {
      return Map.of();
    }
    List<MetaModelRelationRequest> creations =
        desiredMetaModelRelation.stream()
            .filter(
                request -> toAddPairs.contains(request.getSourceId() + ":" + request.getTargetId()))
            .toList();
    Map<MetaModelRelationRequest, MetaModelRelation> created =
        metaModelRelationService.create(user.getEmail(), vsum, creations, reactionFileAccess);
    return created == null ? Map.of() : created;
  }

  /** Updates changed relations; returns them by request, or an empty map if none were updated. */
  private Map<MetaModelRelationRequest, MetaModelRelation> updateMetaModelRelations(
      Vsum vsum,
      User user,
      Map<MetaModelRelationRequest, MetaModelRelation> toUpdate,
      ReactionFileAccess reactionFileAccess) {
    if (toUpdate.isEmpty()) {
      return Map.of();
    }
    Map<MetaModelRelationRequest, MetaModelRelation> updated =
        metaModelRelationService.update(user.getEmail(), vsum, toUpdate, reactionFileAccess);
    return updated == null ? Map.of() : updated;
  }

  /**
   * Returns the layout to store, or empty if the request carries none (missing or JSON {@code
   * null}), in which case the stored layout is kept.
   *
   * @throws InvalidLayoutException if the layout is not a JSON object or is larger than 1 MB
   */
  private Optional<JsonNode> validatedLayout(VsumSyncChangesPutRequest request) {
    JsonNode layout = request.getLayout();
    if (layout == null || layout.isNull()) {
      return Optional.empty();
    }
    if (!layout.isObject()) {
      throw new InvalidLayoutException(LAYOUT_MUST_BE_JSON_OBJECT_ERROR);
    }
    if (layout.toString().getBytes(StandardCharsets.UTF_8).length > MAX_LAYOUT_BYTES) {
      throw new InvalidLayoutException(LAYOUT_TOO_LARGE_ERROR);
    }
    return Optional.of(layout);
  }

  private String projectMetaModelName(VsumMetaModel vsumMetaModel) {
    return vsumMetaModel.getName() == null
        ? vsumMetaModel.getMetaModel().getName()
        : vsumMetaModel.getName();
  }

  private List<MetaModelRelationRequest> normalizeMetaModelRelationRequests(
      List<MetaModelRelationRequest> requests) {
    if (requests == null) {
      return List.of();
    }

    return requests.stream()
        .filter(Objects::nonNull)
        .filter(request -> request.getSourceId() != null && request.getTargetId() != null)
        .toList();
  }

  private Map<Long, String> normalizeMetaModelNames(Map<Long, String> metaModelNames) {
    if (metaModelNames == null || metaModelNames.isEmpty()) {
      return Map.of();
    }

    return metaModelNames.entrySet().stream()
        .filter(entry -> entry.getKey() != null && entry.getValue() != null)
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /**
   * Normalizes the view requests. A request that names a view (by ID or name) must have a file, a
   * request without either is dropped if it lacks a file or meta models, as before views had names.
   * The meta model IDs of a request are reduced to those the VSUM keeps: a view can only be linked
   * to meta models of its VSUM. A request without either that repeats the file and meta models of
   * an earlier one describes the same view and is dropped.
   */
  private List<ViewRequest> normalizeViewRequests(
      List<ViewRequest> requests, Set<Long> desiredMetaModelIds) {
    List<ViewRequest> normalized = new ArrayList<>();
    // file and sorted meta model IDs of the requests without ID and name
    Set<List<Object>> unnamedViews = new HashSet<>();
    for (ViewRequest request : requests) {
      ViewRequest normalizedRequest =
          request == null ? null : normalizeViewRequest(request, desiredMetaModelIds);
      if (normalizedRequest == null) {
        continue;
      }
      boolean identified = normalizedRequest.getId() != null || normalizedRequest.getName() != null;
      if (identified
          || unnamedViews.add(
              List.of(normalizedRequest.getFileStorageId(), normalizedRequest.getMetaModelIds()))) {
        normalized.add(normalizedRequest);
      }
    }
    return normalized;
  }

  /**
   * Returns the normalized request, or {@code null} if it has neither ID nor name and lacks a file
   * or meta models.
   *
   * @throws BadRequestException if it has an ID or a name but no file
   */
  private static ViewRequest normalizeViewRequest(
      ViewRequest request, Set<Long> desiredMetaModelIds) {
    List<Long> metaModelIds =
        request.getMetaModelIds() == null
            ? List.of()
            : request.getMetaModelIds().stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
    String name = blankToNull(request.getName());
    boolean identified = request.getId() != null || name != null;
    if (identified && request.getFileStorageId() == null) {
      throw new BadRequestException(
          String.format(VIEW_FILE_REQUIRED_ERROR, name != null ? name : request.getId()));
    }
    if (!identified && (request.getFileStorageId() == null || metaModelIds.isEmpty())) {
      return null;
    }
    return ViewRequest.builder()
        .id(request.getId())
        .name(name)
        .description(normalizeDescription(request.getDescription()))
        .fileStorageId(request.getFileStorageId())
        .metaModelIds(metaModelIds.stream().filter(desiredMetaModelIds::contains).toList())
        .build();
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  /** Keeps {@code null} (the description stays as it is), and turns a blank one into "". */
  private static String normalizeDescription(String description) {
    return description == null ? null : description.strip();
  }

  /**
   * Plans how the views of the VSUM become the desired ones. Each request is matched to an existing
   * view, which keeps its ID and is changed in place: first by ID, then by name, and a request
   * without a name by its file and meta models (the matching of requests from before views had
   * names). Requests that match no view create one; views that no request matches are deleted.
   *
   * <p>Without requests ({@code null}), the views stay as they are; they only lose their links to
   * meta models the VSUM removes. An empty list of requests deletes all views.
   */
  private ViewSyncPlan buildViewSyncPlan(
      Vsum vsum, List<ViewRequest> viewRequests, Set<Long> desiredMetaModelIds) {
    List<VsumView> existingViews = vsumViewRepository.findAllByVsum(vsum);

    Map<Long, List<VsumViewMetaModel>> linksByViewId = new HashMap<>();
    if (!existingViews.isEmpty()) {
      List<VsumViewMetaModel> allLinks =
          vsumViewMetaModelRepository.findAllByVsumViewIn(existingViews);
      for (VsumViewMetaModel link : allLinks) {
        linksByViewId.computeIfAbsent(link.getVsumView().getId(), k -> new ArrayList<>()).add(link);
      }
    }

    List<ViewRequest> desiredViewRequests =
        normalizeViewRequests(
            viewRequests == null ? describeViews(existingViews, linksByViewId) : viewRequests,
            desiredMetaModelIds);
    List<VsumView> matches =
        matchViews(desiredViewRequests, existingViews, linksByViewId, desiredMetaModelIds);
    List<String> names = resolveViewNames(desiredViewRequests, matches);

    List<ViewUpdate> toUpdateViews = new ArrayList<>();
    List<ViewCreation> toCreateViews = new ArrayList<>();
    Set<Long> matchedIds = new HashSet<>();
    for (int i = 0; i < desiredViewRequests.size(); i++) {
      ViewRequest request = desiredViewRequests.get(i);
      VsumView match = matches.get(i);
      if (match == null) {
        toCreateViews.add(
            new ViewCreation(
                request.getFileStorageId(),
                names.get(i),
                resolveDescription(request, null),
                Set.copyOf(request.getMetaModelIds())));
      } else {
        matchedIds.add(match.getId());
        ViewUpdate update =
            planUpdate(
                match, linksByViewId.getOrDefault(match.getId(), List.of()), request, names.get(i));
        if (update != null) {
          toUpdateViews.add(update);
        }
      }
    }

    List<VsumView> toDeleteViews =
        existingViews.stream().filter(view -> !matchedIds.contains(view.getId())).toList();

    return new ViewSyncPlan(toDeleteViews, toUpdateViews, toCreateViews);
  }

  /**
   * Describes the views as they are: each request has the ID, file and source meta model IDs of a
   * view, and no name or description, so that the view keeps them.
   */
  private static List<ViewRequest> describeViews(
      List<VsumView> views, Map<Long, List<VsumViewMetaModel>> linksByViewId) {
    return views.stream()
        .map(
            view ->
                ViewRequest.builder()
                    .id(view.getId())
                    .fileStorageId(view.getFileStorage().getId())
                    .metaModelIds(
                        linksByViewId.getOrDefault(view.getId(), List.of()).stream()
                            .map(VsumViewMetaModelService::sourceMetaModelId)
                            .toList())
                    .build())
        .toList();
  }

  /** Returns the changes of an existing view, {@code null} if the request describes it as it is. */
  private static ViewUpdate planUpdate(
      VsumView view, List<VsumViewMetaModel> links, ViewRequest request, String name) {
    Set<Long> desiredIds = Set.copyOf(request.getMetaModelIds());
    Set<Long> keptIds = new HashSet<>();
    List<VsumViewMetaModel> removedLinks = new ArrayList<>();
    for (VsumViewMetaModel link : links) {
      Long sourceId = VsumViewMetaModelService.sourceMetaModelId(link);
      if (!desiredIds.contains(sourceId) || !keptIds.add(sourceId)) {
        removedLinks.add(link);
      }
    }
    Set<Long> addedIds = new HashSet<>(desiredIds);
    addedIds.removeAll(keptIds);

    String description = resolveDescription(request, view);
    boolean unchanged =
        removedLinks.isEmpty()
            && addedIds.isEmpty()
            && Objects.equals(view.getName(), name)
            && Objects.equals(view.getDescription(), description)
            && view.getFileStorage() != null
            && Objects.equals(view.getFileStorage().getId(), request.getFileStorageId());
    return unchanged
        ? null
        : new ViewUpdate(
            view, request.getFileStorageId(), name, description, removedLinks, addedIds);
  }

  /**
   * Returns the description a view gets: the requested one, none if it is blank, or the current one
   * of the view if the request has none.
   */
  private static String resolveDescription(ViewRequest request, VsumView view) {
    if (request.getDescription() == null) {
      return view == null ? null : view.getDescription();
    }
    return request.getDescription().isEmpty() ? null : request.getDescription();
  }

  /**
   * Returns the existing view each request describes, {@code null} for a new view. A request
   * without a name matches a view with its file whose links to the meta models the VSUM keeps are
   * the request's meta models.
   */
  private List<VsumView> matchViews(
      List<ViewRequest> requests,
      List<VsumView> existingViews,
      Map<Long, List<VsumViewMetaModel>> linksByViewId,
      Set<Long> desiredMetaModelIds) {
    List<VsumView> matches = new ArrayList<>(Collections.nCopies(requests.size(), null));
    Map<Long, VsumView> unmatched = new LinkedHashMap<>();
    existingViews.forEach(view -> unmatched.put(view.getId(), view));

    Set<Long> requestedIds = new HashSet<>();
    for (int i = 0; i < requests.size(); i++) {
      Long id = requests.get(i).getId();
      if (id != null && !requestedIds.add(id)) {
        throw new BadRequestException(String.format(VIEW_ID_NOT_UNIQUE_ERROR, id));
      }
      if (id != null) {
        matches.set(i, unmatched.remove(id));
      }
    }

    matchRemaining(
        requests,
        matches,
        unmatched,
        (request, view) -> request.getName() != null && request.getName().equals(view.getName()));
    matchRemaining(
        requests,
        matches,
        unmatched,
        (request, view) ->
            request.getName() == null
                && hasFileAndMetaModels(
                    view,
                    linksByViewId.getOrDefault(view.getId(), List.of()),
                    request,
                    desiredMetaModelIds));
    return matches;
  }

  /** Matches each request without a view to the first unmatched view that fits it. */
  private static void matchRemaining(
      List<ViewRequest> requests,
      List<VsumView> matches,
      Map<Long, VsumView> unmatched,
      BiPredicate<ViewRequest, VsumView> fits) {
    for (int i = 0; i < requests.size(); i++) {
      ViewRequest request = requests.get(i);
      if (matches.get(i) != null) {
        continue;
      }
      VsumView view =
          unmatched.values().stream().filter(v -> fits.test(request, v)).findFirst().orElse(null);
      if (view != null) {
        matches.set(i, unmatched.remove(view.getId()));
      }
    }
  }

  /**
   * Returns the name each requested view gets: the requested name, or else the current name of the
   * matched view, or else, for a new view, the name of its file without the extension, numbered if
   * that name is taken.
   *
   * @throws BadRequestException if a name is too long or two views would get the same name
   */
  private List<String> resolveViewNames(List<ViewRequest> requests, List<VsumView> matches) {
    List<String> names = new ArrayList<>(Collections.nCopies(requests.size(), null));
    Set<String> usedNames = new HashSet<>();
    for (int i = 0; i < requests.size(); i++) {
      String requested = requests.get(i).getName();
      if (requested != null && length(requested) > MAX_VIEW_NAME_LENGTH) {
        throw new BadRequestException(
            String.format(VIEW_NAME_TOO_LONG_ERROR, MAX_VIEW_NAME_LENGTH));
      }
      String name =
          requested != null || matches.get(i) == null ? requested : matches.get(i).getName();
      if (name != null && !usedNames.add(name)) {
        throw new BadRequestException(String.format(VIEW_NAME_NOT_UNIQUE_ERROR, name));
      }
      names.set(i, name);
    }

    for (int i = 0; i < requests.size(); i++) {
      if (names.get(i) == null && matches.get(i) == null) {
        String name = nameOfNewView(requests.get(i).getFileStorageId(), usedNames);
        usedNames.add(name);
        names.set(i, name);
      }
    }
    return names;
  }

  private String nameOfNewView(Long fileStorageId, Set<String> usedNames) {
    String fileName = vsumViewService.findNeoJoinFile(fileStorageId).getFilename();
    String base = fileName == null ? "" : fileName.strip();
    if (base.endsWith(NEO_JOIN_EXTENSION)) {
      base = base.substring(0, base.length() - NEO_JOIN_EXTENSION.length()).strip();
    }
    if (base.isEmpty()) {
      base = DEFAULT_VIEW_NAME;
    }

    String name = withSuffix(base, "");
    for (int counter = 2; usedNames.contains(name); counter++) {
      name = withSuffix(base, " (" + counter + ")");
    }
    return name;
  }

  /** Appends the suffix, shortening the base so that the result fits into a view name. */
  private static String withSuffix(String base, String suffix) {
    int room = MAX_VIEW_NAME_LENGTH - length(suffix);
    String fitted =
        length(base) > room ? base.substring(0, base.offsetByCodePoints(0, room)) : base;
    return fitted + suffix;
  }

  private static int length(String value) {
    return value.codePointCount(0, value.length());
  }

  private static boolean hasFileAndMetaModels(
      VsumView view,
      List<VsumViewMetaModel> links,
      ViewRequest request,
      Set<Long> desiredMetaModelIds) {
    return view.getFileStorage() != null
        && Objects.equals(view.getFileStorage().getId(), request.getFileStorageId())
        && links.stream()
            .map(VsumViewMetaModelService::sourceMetaModelId)
            .filter(desiredMetaModelIds::contains)
            .collect(Collectors.toSet())
            .equals(Set.copyOf(request.getMetaModelIds()));
  }

  /**
   * Deletes the views no request describes and the links to meta models views lose. Runs before the
   * VSUM's meta models are deleted, whose rows the links reference.
   */
  private void removeViews(Vsum vsum, ViewSyncPlan plan) {
    for (VsumView vsumView : plan.toDeleteViews()) {
      vsumViewMetaModelService.deleteByVsumView(vsumView);
      vsumViewService.delete(vsum, vsumView);
    }
    for (ViewUpdate update : plan.toUpdateViews()) {
      if (!update.removedLinks().isEmpty()) {
        vsumViewMetaModelService.delete(update.removedLinks());
      }
    }
  }

  /**
   * Changes the kept views, links them to the meta models they gain and creates the new views. Runs
   * after the VSUM's new meta models are added, which the links reference.
   */
  private void addViews(Vsum vsum, ViewSyncPlan plan) {
    for (ViewUpdate update : plan.toUpdateViews()) {
      vsumViewService.update(
          update.view(), update.fileStorageId(), update.name(), update.description());
      if (!update.addedMetaModelIds().isEmpty()) {
        vsumViewMetaModelService.create(update.view(), update.addedMetaModelIds());
      }
    }

    for (ViewCreation creation : plan.toCreateViews()) {
      VsumView createdView =
          vsumViewService.create(
              vsum, creation.fileStorageId(), creation.name(), creation.description());
      vsumViewMetaModelService.create(createdView, creation.metaModelIds());
    }
  }

  /**
   * An existing view that changes: its new file, name and description, the links it loses and the
   * source IDs of the meta models it gains.
   */
  private record ViewUpdate(
      VsumView view,
      Long fileStorageId,
      String name,
      String description,
      List<VsumViewMetaModel> removedLinks,
      Set<Long> addedMetaModelIds) {}

  /** A view to create, with the source IDs of its meta models. */
  private record ViewCreation(
      Long fileStorageId, String name, String description, Set<Long> metaModelIds) {}

  private record ViewSyncPlan(
      List<VsumView> toDeleteViews,
      List<ViewUpdate> toUpdateViews,
      List<ViewCreation> toCreateViews) {
    private boolean hasChanges() {
      return !toDeleteViews.isEmpty() || !toUpdateViews.isEmpty() || !toCreateViews.isEmpty();
    }
  }
}
