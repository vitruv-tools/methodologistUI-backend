package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.META_MODEL_ID_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.VSUM_ID_NOT_FOUND_ERROR;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.InvalidEcoreException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyEdgeResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ResolvedMetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.UnresolvedEcoreReferenceResponse;
import tools.vitruv.methodologist.vsum.mapper.MetaModelMapper;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.repository.LibraryMetaModelEcore;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.utilitymethod.EcoreReferences;

/**
 * Resolves the metamodels of the model library that a library metamodel depends on.
 *
 * <p>The Ecore file of a metamodel references elements of other Ecore files, e.g. {@code pcm.ecore}
 * references {@code identifier.ecore} and {@code stoex.ecore}, which in turn references {@code
 * units.ecore}. Each reference is matched against the library metamodels by the namespace URI of
 * one of their packages or, for a file location, by the file name of their Ecore file, provided the
 * file declares the referenced top-level element. The matches are resolved again until no new
 * metamodel is found.
 *
 * <p>If several library metamodels match a reference, e.g. different versions of the same
 * metamodel, one already resolved wins, then the one used by the given VSUM, then one owned by the
 * caller, then the most recently created one. A candidate that declares a namespace URI of an
 * already resolved metamodel is not picked, so no package ends up twice in the VSUM.
 *
 * <p>The references of an Ecore file are cached by the sha256 of its content, so the library's
 * files are only loaded and parsed once.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MetaModelDependencyService {

  private static final int REFERENCE_CACHE_SIZE = 512;

  private final MetaModelRepository metaModelRepository;
  private final VsumRepository vsumRepository;
  private final VsumMetaModelRepository vsumMetaModelRepository;
  private final FileStorageRepository fileStorageRepository;
  private final MetaModelMapper metaModelMapper;

  private final Map<String, EcoreReferences> referencesBySha256 =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, EcoreReferences> eldest) {
              return size() > REFERENCE_CACHE_SIZE;
            }
          });

  /**
   * Resolves the transitive dependencies of a library metamodel.
   *
   * @param callerId ID of the authenticated user
   * @param metaModelId ID of the library metamodel
   * @param vsumId ID of the VSUM the metamodel is added to, or {@code null}; its metamodels are
   *     preferred and marked as {@code inVsum}
   * @return the resolved dependencies
   * @throws NotFoundException if the metamodel is not in the library or the VSUM does not exist
   * @throws AccessDeniedException if the caller is not a member of the VSUM
   * @throws InvalidEcoreException if the Ecore file of the metamodel is not well-formed
   */
  @Transactional(readOnly = true)
  public MetaModelDependencyResponse resolve(Long callerId, Long metaModelId, Long vsumId) {
    Set<Long> vsumSourceIds = vsumId == null ? Set.of() : sourceIdsOfVsum(callerId, vsumId);
    List<LibraryMetaModelEcore> rows = metaModelRepository.findAllLibraryMetaModelEcores();
    LibraryMetaModelEcore rootRow =
        rows.stream()
            .filter(row -> row.metaModelId().equals(metaModelId))
            .findFirst()
            .orElseThrow(() -> new NotFoundException(META_MODEL_ID_NOT_FOUND_ERROR));
    LibraryEntry root = new LibraryEntry(rootRow, referencesOf(rootRow));

    List<LibraryEntry> library = new ArrayList<>();
    for (LibraryMetaModelEcore row : rows) {
      if (row != rootRow) {
        readEntry(row).ifPresent(library::add);
      }
    }
    library.add(root);

    Resolution resolution = new Resolution(library, callerId, vsumSourceIds);
    resolution.resolveFrom(root);

    log.debug(
        "Metamodel {} depends on {} library metamodels, {} references unresolved",
        metaModelId,
        resolution.dependencies.size(),
        resolution.unresolved.size());
    return toResponse(metaModelId, resolution, vsumSourceIds);
  }

  private Set<Long> sourceIdsOfVsum(Long callerId, Long vsumId) {
    Vsum vsum =
        vsumRepository
            .findByIdAndRemovedAtIsNull(vsumId)
            .orElseThrow(() -> new NotFoundException(VSUM_ID_NOT_FOUND_ERROR));
    boolean member =
        vsum.getVsumUsers().stream()
            .anyMatch(vsumUser -> callerId.equals(vsumUser.getUser().getId()));
    if (!member) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return vsumMetaModelRepository.findSourceIdsByVsumId(vsumId);
  }

  private Optional<LibraryEntry> readEntry(LibraryMetaModelEcore row) {
    try {
      return Optional.of(new LibraryEntry(row, referencesOf(row)));
    } catch (InvalidEcoreException e) {
      log.debug("Skipping metamodel {}: its Ecore file is not well-formed", row.metaModelId());
      return Optional.empty();
    }
  }

  private EcoreReferences referencesOf(LibraryMetaModelEcore row) {
    EcoreReferences cached = referencesBySha256.get(row.ecoreSha256());
    if (cached != null) {
      return cached;
    }
    byte[] data =
        fileStorageRepository
            .findById(row.ecoreFileId())
            .map(FileStorage::getData)
            .orElseThrow(() -> new NotFoundException(META_MODEL_ID_NOT_FOUND_ERROR));
    EcoreReferences references = EcoreReferences.read(data);
    referencesBySha256.put(row.ecoreSha256(), references);
    return references;
  }

  private MetaModelDependencyResponse toResponse(
      Long metaModelId, Resolution resolution, Set<Long> vsumSourceIds) {
    List<Long> ids = resolution.dependencies.stream().map(LibraryEntry::id).toList();
    Map<Long, MetaModel> metaModelsById = new HashMap<>();
    metaModelRepository.findAllById(ids).forEach(mm -> metaModelsById.put(mm.getId(), mm));
    List<ResolvedMetaModelDependencyResponse> metaModels =
        ids.stream()
            .filter(metaModelsById::containsKey)
            .map(
                id ->
                    ResolvedMetaModelDependencyResponse.builder()
                        .metaModel(metaModelMapper.toMetaModelResponse(metaModelsById.get(id)))
                        .inVsum(vsumSourceIds.contains(id))
                        .build())
            .toList();
    List<MetaModelDependencyEdgeResponse> edges =
        resolution.edges.stream()
            .map(edge -> new MetaModelDependencyEdgeResponse(edge.sourceId(), edge.targetId()))
            .toList();
    return MetaModelDependencyResponse.builder()
        .metaModelId(metaModelId)
        .metaModels(metaModels)
        .dependencies(edges)
        .unresolvedReferences(List.copyOf(resolution.unresolved))
        .build();
  }

  /** A library metamodel with the references of its Ecore file. */
  private record LibraryEntry(LibraryMetaModelEcore row, EcoreReferences references) {
    Long id() {
      return row.metaModelId();
    }

    String ecoreFileName() {
      return EcoreReferences.fileNameOf(row.ecoreFilename());
    }

    /** Whether a reference into the file, given by the first fragment segments, fits it. */
    boolean declaresAll(Set<String> fragmentHeads) {
      return references.topLevelNames().containsAll(fragmentHeads);
    }
  }

  private record Edge(Long sourceId, Long targetId) {}

  /** Breadth-first resolution from one library metamodel. */
  private static final class Resolution {
    private final Map<String, List<LibraryEntry>> byNsUri = new HashMap<>();
    private final Map<String, List<LibraryEntry>> byFileName = new HashMap<>();
    private final Comparator<LibraryEntry> preference;
    private final Set<Long> resolvedIds = new HashSet<>();
    private final Set<String> resolvedNsUris = new HashSet<>();
    private final List<LibraryEntry> dependencies = new ArrayList<>();
    private final Set<Edge> edges = new LinkedHashSet<>();
    private final List<UnresolvedEcoreReferenceResponse> unresolved = new ArrayList<>();

    Resolution(List<LibraryEntry> library, Long callerId, Set<Long> vsumSourceIds) {
      for (LibraryEntry entry : library) {
        for (String nsUri : entry.references().declaredNsUris()) {
          byNsUri.computeIfAbsent(nsUri, key -> new ArrayList<>()).add(entry);
        }
        byFileName.computeIfAbsent(entry.ecoreFileName(), key -> new ArrayList<>()).add(entry);
      }
      Function<LibraryEntry, Boolean> notResolved = entry -> !resolvedIds.contains(entry.id());
      this.preference =
          Comparator.comparing(notResolved)
              .thenComparing(entry -> !vsumSourceIds.contains(entry.id()))
              .thenComparing(entry -> !callerId.equals(entry.row().ownerId()))
              .thenComparing(LibraryEntry::id, Comparator.reverseOrder());
    }

    void resolveFrom(LibraryEntry root) {
      markResolved(root);
      Deque<LibraryEntry> pending = new ArrayDeque<>();
      pending.add(root);
      while (!pending.isEmpty()) {
        LibraryEntry current = pending.poll();
        current
            .references()
            .externalLocations()
            .forEach((location, heads) -> follow(current, location, heads, pending));
      }
    }

    private void follow(
        LibraryEntry current, String location, Set<String> heads, Deque<LibraryEntry> pending) {
      Optional<LibraryEntry> target = find(location, heads);
      if (target.isEmpty()) {
        unresolved.add(new UnresolvedEcoreReferenceResponse(current.id(), location));
        return;
      }
      LibraryEntry dependency = target.get();
      if (dependency.id().equals(current.id())) {
        return;
      }
      edges.add(new Edge(current.id(), dependency.id()));
      if (!resolvedIds.contains(dependency.id())) {
        markResolved(dependency);
        dependencies.add(dependency);
        pending.add(dependency);
      }
    }

    private Optional<LibraryEntry> find(String location, Set<String> heads) {
      List<LibraryEntry> candidates = byNsUri.getOrDefault(location, List.of());
      if (candidates.isEmpty() && EcoreReferences.isFileLocation(location)) {
        candidates =
            byFileName.getOrDefault(EcoreReferences.fileNameOf(location), List.of()).stream()
                .filter(entry -> entry.declaresAll(heads))
                .toList();
      }
      return candidates.stream().filter(this::isCompatible).min(preference);
    }

    /** A candidate must be resolved already or declare none of the resolved packages. */
    private boolean isCompatible(LibraryEntry candidate) {
      return resolvedIds.contains(candidate.id())
          || Collections.disjoint(candidate.references().declaredNsUris(), resolvedNsUris);
    }

    private void markResolved(LibraryEntry entry) {
      resolvedIds.add(entry.id());
      resolvedNsUris.addAll(entry.references().declaredNsUris());
    }
  }
}
