package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.ECORE_FILE_ID_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.META_MODEL_ID_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.USER_EMAIL_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Message.META_MODEL_CREATED_SUCCESSFULLY;

import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.apihandler.SetupServiceApiHandler;
import tools.vitruv.methodologist.exception.CreateMwe2FileException;
import tools.vitruv.methodologist.exception.MetaModelUsedInVsumException;
import tools.vitruv.methodologist.exception.MetaModelVersionAlreadyExistsException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.controller.responsedto.FileStorageResponse;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.general.service.FileStorageService;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.controller.dto.request.MetaModelFilterRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.MetaModelPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.MetaModelPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelVsumUsageResponse;
import tools.vitruv.methodologist.vsum.mapper.MetaModelMapper;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelSpecifications;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;

/**
 * Service class for managing metamodel operations including creation and retrieval. Handles the
 * business logic for metamodel management while ensuring proper validation and relationships with
 * files and users.
 *
 * @see tools.vitruv.methodologist.vsum.model.MetaModel
 * @see tools.vitruv.methodologist.vsum.model.repository.MetaModelRepository
 * @see tools.vitruv.methodologist.general.model.repository.FileStorageRepository
 * @see tools.vitruv.methodologist.user.model.repository.UserRepository
 */
@Service
@Slf4j
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class MetaModelService {

  private static final String GEN_MODEL_EXTENSION = ".genmodel";
  private static final String DEFAULT_GEN_MODEL_BASE_NAME = "model";

  MetaModelMapper metaModelMapper;
  MetaModelRepository metaModelRepository;
  FileStorageRepository fileStorageRepository;
  UserRepository userRepository;
  MetamodelBuildService metamodelBuildService;
  FileStorageService fileStorageService;
  SetupServiceApiHandler setupServiceApiHandler;
  VsumMetaModelRepository vsumMetaModelRepository;

  /**
   * Constructs a new MetaModelService with all required dependencies.
   *
   * @param metaModelMapper mapper for converting between entities and DTOs
   * @param metaModelRepository repository for metamodel persistence
   * @param fileStorageRepository repository for file storage operations
   * @param userRepository repository for user data access
   * @param metamodelBuildService service for building metamodel artifacts
   * @param fileStorageService service for file storage management
   * @param setupServiceApiHandler handler for GenModel process/inspect calls to the setup-service
   * @param vsumMetaModelRepository repository for VSUM-metamodel relationships
   */
  public MetaModelService(
      MetaModelMapper metaModelMapper,
      MetaModelRepository metaModelRepository,
      FileStorageRepository fileStorageRepository,
      UserRepository userRepository,
      MetamodelBuildService metamodelBuildService,
      FileStorageService fileStorageService,
      SetupServiceApiHandler setupServiceApiHandler,
      VsumMetaModelRepository vsumMetaModelRepository) {
    this.metaModelMapper = metaModelMapper;
    this.metaModelRepository = metaModelRepository;
    this.fileStorageRepository = fileStorageRepository;
    this.userRepository = userRepository;
    this.metamodelBuildService = metamodelBuildService;
    this.fileStorageService = fileStorageService;
    this.setupServiceApiHandler = setupServiceApiHandler;
    this.vsumMetaModelRepository = vsumMetaModelRepository;
  }

  /**
   * Loads the user, mapped metamodel, and referenced Ecore file required to create a metamodel.
   *
   * @param callerId ID of the authenticated user
   * @param req creation request
   * @return the fully prepared create context
   */
  private CreateContext prepareCreateContext(Long callerId, MetaModelPostRequest req) {
    User user =
        userRepository
            .findByIdAndRemovedAtIsNull(callerId)
            .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));

    MetaModel metaModel = metaModelMapper.toMetaModel(req);

    FileStorage ecoreFile =
        fileStorageRepository
            .findByIdAndTypeAndUser_IdAndUser_RemovedAtIsNull(
                req.getEcoreFileId(), FileEnumType.ECORE, callerId)
            .orElseThrow(() -> new NotFoundException(ECORE_FILE_ID_NOT_FOUND_ERROR));

    return new CreateContext(user, metaModel, ecoreFile);
  }

  /**
   * Rejects a library metamodel when this user already has the same name and version. A different
   * version of the same name is allowed. Cloned metamodels are not part of the check.
   *
   * @param user the owning userfindAccessibleByProject
   * @param name the metamodel name
   * @param version the metamodel version
   * @param excludedId the metamodel id to ignore when updating, or {@code null} when creating
   */
  private void rejectDuplicateLibraryVersion(
      User user, String name, String version, Long excludedId) {
    boolean duplicate =
        excludedId == null
            ? metaModelRepository.existsLibraryMetamodel(user, name, version)
            : metaModelRepository.existsOtherLibraryMetamodel(user, name, version, excludedId);
    if (duplicate) {
      throw new MetaModelVersionAlreadyExistsException();
    }
  }

  private MetaModel savePendingMetaModel(CreateContext createContext, FileStorage genModelFile) {
    MetaModel metaModel = createContext.metaModel();
    metaModel.setUser(createContext.user());
    metaModel.setEcoreFile(createContext.ecoreFile());
    metaModel.setGenModelFile(genModelFile);
    metaModel.setGenModelEcoreSha256(createContext.ecoreFile().getSha256());
    return metaModelRepository.save(metaModel);
  }

  /**
   * Generates the GenModel for the given Ecore file via the setup-service and stores it as a new
   * GenModel file owned by the caller.
   *
   * @param callerId ID of the authenticated user
   * @param ecoreFile the Ecore file to generate the GenModel from
   * @return the stored GenModel file
   * @throws tools.vitruv.methodologist.exception.SetupServiceException if the setup-service call
   *     fails
   */
  private FileStorage storeGeneratedGenModel(Long callerId, FileStorage ecoreFile) {
    byte[] genModel = setupServiceApiHandler.generateGenModelOrThrow(ecoreFile);
    FileStorageResponse storedGenModel =
        fileStorageService.storeFile(
            callerId, genModel, genModelFilename(ecoreFile), null, FileEnumType.GEN_MODEL);
    return fileStorageService.getFile(storedGenModel.getId());
  }

  /**
   * Regenerates the GenModel from a changed Ecore file and writes it into the GenModel file of each
   * given metamodel, so the GenModel always matches the Ecore it belongs to. Records the Ecore's
   * sha256 as the one the GenModel was generated from.
   *
   * @param ecoreFile the new Ecore file
   * @param metaModels the metamodels that now use this Ecore file
   * @throws tools.vitruv.methodologist.exception.SetupServiceException if the setup-service call
   *     fails
   */
  private void regenerateGenModels(FileStorage ecoreFile, MetaModel... metaModels) {
    byte[] genModel = setupServiceApiHandler.generateGenModelOrThrow(ecoreFile);
    String filename = genModelFilename(ecoreFile);
    for (MetaModel metaModel : metaModels) {
      FileStorage genModelFile = metaModel.getGenModelFile();
      genModelFile.setFilename(filename);
      fileStorageService.overwriteStoredContent(genModelFile, genModel);
      metaModel.setGenModelEcoreSha256(ecoreFile.getSha256());
    }
  }

  /**
   * Returns the given file, and if it is a GenModel that is out of date, generates it again first.
   * A GenModel is out of date if the Ecore of a metamodel using it changed since it was generated;
   * saving a project's Ecore does not generate its GenModel, see {@link
   * #updateProjectEcore(MetaModel, byte[])}. Other files are returned unchanged.
   *
   * @param file a stored file
   * @return the file; a GenModel matches the current Ecore
   * @throws tools.vitruv.methodologist.exception.SetupServiceException if the GenModel cannot be
   *     generated, e.g. because the Ecore is invalid
   */
  @Transactional
  public FileStorage refreshOutdatedGenModel(FileStorage file) {
    if (file.getType() != FileEnumType.GEN_MODEL) {
      return file;
    }
    List<MetaModel> metaModels = metaModelRepository.findAllByGenModelFile_Id(file.getId());
    return metaModels.stream()
        .filter(MetaModelService::hasOutdatedGenModel)
        .findFirst()
        .map(
            outdated -> {
              FileStorage ecoreFile = outdated.getEcoreFile();
              MetaModel[] sharingEcore =
                  metaModels.stream()
                      .filter(m -> Objects.equals(m.getEcoreFile().getId(), ecoreFile.getId()))
                      .toArray(MetaModel[]::new);
              regenerateGenModels(ecoreFile, sharingEcore);
              metaModelRepository.saveAll(Arrays.asList(sharingEcore));
              return outdated.getGenModelFile();
            })
        .orElse(file);
  }

  private static boolean hasOutdatedGenModel(MetaModel metaModel) {
    return !Objects.equals(
        metaModel.getGenModelEcoreSha256(), metaModel.getEcoreFile().getSha256());
  }

  /**
   * Derives the GenModel filename from the Ecore filename, for example {@code model.ecore} becomes
   * {@code model.genmodel}.
   *
   * @param ecoreFile the Ecore file
   * @return the GenModel filename
   */
  private static String genModelFilename(FileStorage ecoreFile) {
    String ecoreFilename = ecoreFile.getFilename();
    if (ecoreFilename == null || ecoreFilename.isBlank()) {
      return DEFAULT_GEN_MODEL_BASE_NAME + GEN_MODEL_EXTENSION;
    }
    int extensionStart = ecoreFilename.lastIndexOf('.');
    String baseName =
        extensionStart > 0 ? ecoreFilename.substring(0, extensionStart) : ecoreFilename;
    return baseName + GEN_MODEL_EXTENSION;
  }

  /**
   * Creates a metamodel from the request.
   *
   * <p>Only the Ecore file is uploaded. The GenModel is generated from it by the setup-service
   * {@code generate} endpoint and stored as a new file, and the metamodel is then persisted and
   * built.
   *
   * @param callerId ID of the authenticated user
   * @param req creation request
   * @return the creation result holding the created metamodel and the success message
   */
  @Transactional
  public MetaModelCreationResult create(Long callerId, MetaModelPostRequest req) {
    CreateContext createContext = prepareCreateContext(callerId, req);
    rejectDuplicateLibraryVersion(
        createContext.user(),
        createContext.metaModel().getName(),
        createContext.metaModel().getVersion(),
        null);

    FileStorage genModelFile = storeGeneratedGenModel(callerId, createContext.ecoreFile());
    MetaModel metaModel = savePendingMetaModel(createContext, genModelFile);

    MetamodelBuildService.BuildResult result =
        metamodelBuildService.buildAndValidate(
            MetamodelBuildService.MetamodelBuildInput.builder()
                .metaModelId(metaModel.getId())
                .ecoreBytes(metaModel.getEcoreFile().getData())
                .genModelBytes(metaModel.getGenModelFile().getData())
                .runMwe2(true)
                .build());

    if (!result.isSuccess()) {
      throw new CreateMwe2FileException(result.getReport());
    }

    return new MetaModelCreationResult(metaModel, META_MODEL_CREATED_SUCCESSFULLY);
  }

  /**
   * Retrieves a paginated list of metamodels belonging to the given user, applying optional
   * filtering criteria.
   *
   * <p>This method constructs a {@link Specification} based on the caller's ID and the provided
   * filter request, executes the query with pagination, and maps the resulting entities to {@link
   * MetaModelResponse} DTOs.
   *
   * @param callerId the ID of the user whose metamodels are being requested
   * @param metaModelFilterRequest filter criteria to apply when searching for metamodels
   * @param pageable pagination information including page size and sort order
   * @return a paginated list of metamodel responses matching the user and filters
   */
  @Transactional
  public List<MetaModelResponse> findAll(
      Long callerId, MetaModelFilterRequest metaModelFilterRequest, Pageable pageable) {
    Specification<MetaModel> spec =
        Specification.where(
            MetaModelSpecifications.buildSpecification(callerId, metaModelFilterRequest));
    List<MetaModel> metaModels = metaModelRepository.findAll(spec, pageable);
    Map<Long, List<MetaModelVsumUsageResponse>> vsumsBySourceId =
        findVsumsUsing(metaModels, callerId);
    return metaModels.stream()
        .map(
            metaModel -> {
              MetaModelResponse response = metaModelMapper.toMetaModelResponse(metaModel);
              response.setVsums(vsumsBySourceId.getOrDefault(metaModel.getId(), List.of()));
              return response;
            })
        .toList();
  }

  /**
   * Finds the VSUMs that use the given library metamodels through their clones, using the same
   * relation as the deletion check in {@link #delete(Long, Long)}, so trashed VSUMs are included.
   *
   * <p>Every using VSUM yields one entry, so the entry count always matches the deletion check.
   * Details are only exposed for VSUMs the caller is a member of; entries for other users' VSUMs
   * stay empty so their names are not disclosed.
   *
   * @param metaModels the library metamodels to look up
   * @param callerId the ID of the requesting user
   * @return the using VSUMs grouped by library metamodel ID; metamodels without usage are absent
   */
  private Map<Long, List<MetaModelVsumUsageResponse>> findVsumsUsing(
      List<MetaModel> metaModels, Long callerId) {
    if (metaModels.isEmpty()) {
      return Map.of();
    }
    List<Long> sourceIds = metaModels.stream().map(MetaModel::getId).toList();
    return vsumMetaModelRepository.findAllByMetaModel_Source_IdIn(sourceIds).stream()
        .collect(
            Collectors.groupingBy(
                vsumMetaModel -> vsumMetaModel.getMetaModel().getSource().getId(),
                Collectors.collectingAndThen(
                    Collectors.mapping(VsumMetaModel::getVsum, Collectors.toList()),
                    vsums -> toVsumUsageResponses(vsums, callerId))));
  }

  private static List<MetaModelVsumUsageResponse> toVsumUsageResponses(
      List<Vsum> vsums, Long callerId) {
    Map<Boolean, List<Vsum>> byAccess =
        vsums.stream()
            .collect(Collectors.toMap(Vsum::getId, vsum -> vsum, (first, duplicate) -> first))
            .values()
            .stream()
            .collect(Collectors.partitioningBy(vsum -> isMember(vsum, callerId)));
    Stream<MetaModelVsumUsageResponse> visible =
        byAccess.get(true).stream()
            .sorted(Comparator.comparing(Vsum::getName, Comparator.nullsLast(String::compareTo)))
            .map(
                vsum ->
                    MetaModelVsumUsageResponse.builder()
                        .id(vsum.getId())
                        .name(vsum.getName())
                        .removedAt(vsum.getRemovedAt())
                        .build());
    Stream<MetaModelVsumUsageResponse> hidden =
        byAccess.get(false).stream().map(vsum -> new MetaModelVsumUsageResponse());
    return Stream.concat(visible, hidden).toList();
  }

  private static boolean isMember(Vsum vsum, Long callerId) {
    return vsum.getVsumUsers().stream()
        .anyMatch(vsumUser -> callerId.equals(vsumUser.getUser().getId()));
  }

  /**
   * Clones an existing MetaModel instance, including its associated files, and marks the cloned
   * model as a clone. The cloned MetaModel is saved in the repository.
   *
   * @param metaModel the MetaModel instance to clone
   * @return the cloned MetaModel instance
   */
  public MetaModel clone(MetaModel metaModel) {
    MetaModel clonedMetaModel = metaModelMapper.clone(metaModel);
    FileStorage ecoreFile = fileStorageService.clone(metaModel.getEcoreFile());
    FileStorage genModelFile = fileStorageService.clone(metaModel.getGenModelFile());
    clonedMetaModel.setSource(metaModel);
    clonedMetaModel.setEcoreFile(ecoreFile);
    clonedMetaModel.setGenModelFile(genModelFile);
    metaModelRepository.save(clonedMetaModel);
    return clonedMetaModel;
  }

  /**
   * Deletes a {@link MetaModel} owned by the specified user, along with its associated Ecore and
   * GenModel files.
   *
   * <p>If the metamodel is currently referenced by any VSUMs, deletion is prevented and a {@link
   * tools.vitruv.methodologist.exception.MetaModelUsedInVsumException} is thrown listing the
   * referencing VSUM names. VSUMs that are in the trash are marked with "(in trash)" and can be
   * deleted permanently to unblock the deletion. Copies that VSUMs removed don't block it; they are
   * deleted with it, since they can't be restored without the library metamodel.
   *
   * @param callerId the ID of the user who owns the metamodel
   * @param id the unique identifier of the metamodel to delete
   * @throws NotFoundException if no metamodel exists with the given ID for the specified user
   * @throws tools.vitruv.methodologist.exception.MetaModelUsedInVsumException if the metamodel is
   *     being used in any VSUM
   */
  @Transactional
  public void delete(Long callerId, Long id) {
    MetaModel metaModel =
        metaModelRepository
            .findByIdAndUser_Id(id, callerId)
            .orElseThrow(() -> new NotFoundException(META_MODEL_ID_NOT_FOUND_ERROR));

    List<VsumMetaModel> vsums = vsumMetaModelRepository.findAllByMetaModel_Source(metaModel);
    if (!vsums.isEmpty()) {
      throw new MetaModelUsedInVsumException(
          vsums.stream()
              .map(VsumMetaModel::getVsum)
              .map(MetaModelService::describeBlockingVsum)
              .collect(Collectors.joining(", ")));
    }

    deleteRemovedCopies(metaModel);
    metaModelRepository.delete(metaModel);
    fileStorageService.deleteFiles(List.of(metaModel.getEcoreFile(), metaModel.getGenModelFile()));
  }

  /** Deletes the copies of a library metamodel that VSUMs removed, with their links and files. */
  private void deleteRemovedCopies(MetaModel libraryMetaModel) {
    List<VsumMetaModel> removed =
        vsumMetaModelRepository.findRemovedBySourceId(libraryMetaModel.getId());
    if (removed.isEmpty()) {
      return;
    }
    List<MetaModel> copies = removed.stream().map(VsumMetaModel::getMetaModel).toList();
    vsumMetaModelRepository.deleteAll(removed);
    metaModelRepository.deleteAll(copies);
    List<FileStorage> files = new ArrayList<>();
    copies.forEach(
        copy -> {
          files.add(copy.getEcoreFile());
          files.add(copy.getGenModelFile());
        });
    fileStorageService.deleteFiles(files);
  }

  private static String describeBlockingVsum(Vsum vsum) {
    String name = String.valueOf(vsum.getName());
    return vsum.getRemovedAt() == null ? name : name + " (in trash)";
  }

  /**
   * Updates a MetaModel for the active user.
   *
   * <p>Any authenticated user may update any MetaModel. If the MetaModel is a clone of a shared
   * source that the caller does not own, the source is forked into a private copy instead of
   * modifying the shared original.
   *
   * @param callerId ID of the authenticated user
   * @param id MetaModel identifier
   * @param metaModelPutRequest requested changes (validated)
   * @throws AccessDeniedException if the caller cannot be resolved to a known user
   * @throws NotFoundException if the user or MetaModel cannot be found
   */
  @Transactional
  public void update(Long callerId, Long id, @Valid MetaModelPutRequest metaModelPutRequest) {

    User user =
        userRepository
            .findByIdAndRemovedAtIsNull(callerId)
            .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));

    MetaModel metaModel =
        metaModelRepository
            .findById(id)
            .orElseThrow(() -> new NotFoundException(META_MODEL_ID_NOT_FOUND_ERROR));

    if (metaModel.getSource() == null) {
      if (!isOwnedBy(metaModel, user)) {
        throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
      }

      FileStorage updatedEcore = resolveUpdatedEcore(callerId, metaModel, metaModelPutRequest);
      metaModelMapper.updateByMetaModelPutRequest(metaModelPutRequest, metaModel);
      if (updatedEcore != null) {
        metaModel.setEcoreFile(updatedEcore);
        regenerateGenModels(updatedEcore, metaModel);
      }
      rejectDuplicateLibraryVersion(
          metaModel.getUser(), metaModel.getName(), metaModel.getVersion(), metaModel.getId());
      metaModelRepository.save(metaModel);
      return;
    }

    MetaModel source = metaModel.getSource();

    if (isOwnedBy(source, user)) {
      FileStorage updatedEcore = resolveUpdatedEcore(callerId, metaModel, metaModelPutRequest);
      metaModelMapper.updateByMetaModelPutRequest(metaModelPutRequest, source);
      metaModelMapper.updateByMetaModelPutRequest(metaModelPutRequest, metaModel);
      if (updatedEcore != null) {
        source.setEcoreFile(updatedEcore);
        metaModel.setEcoreFile(updatedEcore);
        regenerateGenModels(updatedEcore, source, metaModel);
      }
      rejectDuplicateLibraryVersion(
          source.getUser(), source.getName(), source.getVersion(), source.getId());

      metaModelRepository.saveAll(List.of(source, metaModel));
      return;
    }

    final FileStorage updatedEcore = resolveUpdatedEcore(callerId, metaModel, metaModelPutRequest);
    MetaModel newSource = clone(source);
    newSource.setUser(user);
    newSource.setSource(null);

    metaModelMapper.updateByMetaModelPutRequest(metaModelPutRequest, newSource);
    metaModelMapper.updateByMetaModelPutRequest(metaModelPutRequest, metaModel);
    if (updatedEcore != null) {
      newSource.setEcoreFile(updatedEcore);
      metaModel.setEcoreFile(updatedEcore);
      regenerateGenModels(updatedEcore, newSource, metaModel);
    }
    rejectDuplicateLibraryVersion(
        user, newSource.getName(), newSource.getVersion(), newSource.getId());

    metaModelRepository.save(newSource);

    metaModel.setSource(newSource);
    metaModelRepository.save(metaModel);
  }

  /**
   * Replaces the Ecore content of a VSUM's own meta model copy. The GenModel is not generated here,
   * so saving never calls the setup-service and also stores an Ecore it would reject; the GenModel
   * is generated when it is downloaded, see {@link #refreshOutdatedGenModel(FileStorage)}.
   *
   * <p>The model-library entry the copy was cloned from is never modified. If the copy still shares
   * a file with the library entry, that file is cloned first, so the GenModel can later be written
   * into the copy's own file.
   *
   * @param projectMetaModel the VSUM's meta model copy; must have a library source
   * @param ecore the complete new Ecore content
   * @return {@code true} if the content changed, {@code false} if it was already the same
   */
  @Transactional
  public boolean updateProjectEcore(MetaModel projectMetaModel, byte[] ecore) {
    if (Arrays.equals(projectMetaModel.getEcoreFile().getData(), ecore)) {
      return false;
    }

    MetaModel libraryMetaModel = projectMetaModel.getSource();
    projectMetaModel.setEcoreFile(
        projectOwnedFile(projectMetaModel.getEcoreFile(), libraryMetaModel.getEcoreFile()));
    projectMetaModel.setGenModelFile(
        projectOwnedFile(projectMetaModel.getGenModelFile(), libraryMetaModel.getGenModelFile()));

    fileStorageService.overwriteStoredContent(projectMetaModel.getEcoreFile(), ecore);
    metaModelRepository.save(projectMetaModel);
    return true;
  }

  /**
   * Returns a file the project copy may overwrite: the file itself, or a clone of it if it is
   * shared with the library entry.
   */
  private FileStorage projectOwnedFile(FileStorage projectFile, FileStorage libraryFile) {
    if (libraryFile == null || !Objects.equals(projectFile.getId(), libraryFile.getId())) {
      return projectFile;
    }
    return fileStorageService.clone(projectFile);
  }

  private FileStorage resolveUpdatedEcore(
      Long callerId, MetaModel metaModel, MetaModelPutRequest request) {
    Long requestedId = request.getEcoreFileId();
    FileStorage currentFile = metaModel.getEcoreFile();
    if (requestedId == null
        || Objects.equals(requestedId, currentFile == null ? null : currentFile.getId())) {
      return null;
    }
    return fileStorageRepository
        .findByIdAndTypeAndUser_IdAndUser_RemovedAtIsNull(requestedId, FileEnumType.ECORE, callerId)
        .orElseThrow(() -> new NotFoundException(ECORE_FILE_ID_NOT_FOUND_ERROR));
  }

  boolean isOwnedBy(MetaModel metaModel, User user) {
    if (metaModel == null || metaModel.getUser() == null || user == null) {
      return false;
    }
    if (metaModel.getUser().getId() != null && user.getId() != null) {
      return metaModel.getUser().getId().equals(user.getId());
    }
    return metaModel.getUser().equals(user);
  }

  private record CreateContext(User user, MetaModel metaModel, FileStorage ecoreFile) {}

  /**
   * Result of {@link #create(Long, MetaModelPostRequest)}.
   *
   * @param metaModel the created metamodel
   * @param message the message to return to the caller
   */
  public record MetaModelCreationResult(MetaModel metaModel, String message) {}
}
