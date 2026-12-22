package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import tools.vitruv.methodologist.exception.InvalidEcoreException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyEdgeResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ResolvedMetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.UnresolvedEcoreReferenceResponse;
import tools.vitruv.methodologist.vsum.mapper.MetaModelMapper;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.LibraryMetaModelEcore;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;

class MetaModelDependencyServiceTest {

  private static final Long CALLER_ID = 1L;
  private static final Long OTHER_USER_ID = 2L;
  private static final Long VSUM_ID = 50L;
  private static final long FILE_ID_OFFSET = 1000L;

  private static final long PCM = 10L;
  private static final long IDENTIFIER = 11L;
  private static final long STOEX = 12L;
  private static final long UNITS = 13L;
  private static final long PROBFUNCTION = 14L;

  private VsumRepository vsumRepository;
  private VsumMetaModelRepository vsumMetaModelRepository;
  private FileStorageRepository fileStorageRepository;
  private MetaModelDependencyService service;
  private final List<MetaModel> library = new ArrayList<>();

  @BeforeEach
  void setUp() {
    final MetaModelRepository metaModelRepository = mock(MetaModelRepository.class);
    vsumRepository = mock(VsumRepository.class);
    vsumMetaModelRepository = mock(VsumMetaModelRepository.class);
    fileStorageRepository = mock(FileStorageRepository.class);
    MetaModelMapper metaModelMapper = mock(MetaModelMapper.class);
    when(metaModelMapper.toMetaModelResponse(any(MetaModel.class)))
        .thenAnswer(
            invocation -> {
              MetaModel metaModel = invocation.getArgument(0);
              return MetaModelResponse.builder()
                  .id(metaModel.getId())
                  .name(metaModel.getName())
                  .build();
            });
    when(metaModelRepository.findAllLibraryMetaModelEcores())
        .thenAnswer(
            invocation -> library.stream().map(MetaModelDependencyServiceTest::row).toList());
    when(fileStorageRepository.findById(anyLong()))
        .thenAnswer(
            invocation ->
                library.stream()
                    .map(MetaModel::getEcoreFile)
                    .filter(file -> file.getId().equals(invocation.getArgument(0)))
                    .findFirst());
    when(metaModelRepository.findAllById(any()))
        .thenAnswer(
            invocation -> {
              Collection<Long> ids = invocation.getArgument(0);
              return library.stream().filter(mm -> ids.contains(mm.getId())).toList();
            });
    service =
        new MetaModelDependencyService(
            metaModelRepository,
            vsumRepository,
            vsumMetaModelRepository,
            fileStorageRepository,
            metaModelMapper);
  }

  @Test
  void resolve_followsReferencesTransitively_byFileNameAndNsUri() {
    addPalladioLibrary();

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(response.getMetaModelId()).isEqualTo(PCM);
    assertThat(ids(response)).containsExactly(IDENTIFIER, STOEX, PROBFUNCTION, UNITS);
    assertThat(response.getMetaModels())
        .extracting(ResolvedMetaModelDependencyResponse::isInVsum)
        .containsOnly(false);
    assertThat(response.getDependencies())
        .extracting(
            MetaModelDependencyEdgeResponse::getSourceId,
            MetaModelDependencyEdgeResponse::getTargetId)
        .containsExactly(
            tuple(PCM, IDENTIFIER),
            tuple(PCM, STOEX),
            tuple(PCM, PROBFUNCTION),
            tuple(STOEX, UNITS),
            tuple(PROBFUNCTION, UNITS));
    assertThat(response.getUnresolvedReferences()).isEmpty();
  }

  @Test
  void resolve_reportsReferencesWithoutMatchingLibraryMetaModel() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore(
                "http://example.org/pcm",
                List.of(),
                "platform:/plugin/missing/model/missing.ecore#//X",
                "http://example.org/unknown#//Y")));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(response.getMetaModels()).isEmpty();
    assertThat(response.getUnresolvedReferences())
        .extracting(
            UnresolvedEcoreReferenceResponse::getMetaModelId,
            UnresolvedEcoreReferenceResponse::getReference)
        .containsExactly(
            tuple(PCM, "platform:/plugin/missing/model/missing.ecore"),
            tuple(PCM, "http://example.org/unknown"));
  }

  @Test
  void resolve_doesNotMatchAFileWithTheSameName_thatLacksTheReferencedElement() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore("http://example.org/pcm", List.of(), "model.ecore#//Person")));
    library.add(
        metaModel(
            2L, OTHER_USER_ID, "model.ecore", ecore("http://example.org/other", List.of("Car"))));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(response.getMetaModels()).isEmpty();
    assertThat(response.getUnresolvedReferences())
        .extracting(UnresolvedEcoreReferenceResponse::getReference)
        .containsExactly("model.ecore");
  }

  @Test
  void resolve_terminatesOnCyclicReferences() {
    library.add(
        metaModel(
            1L, CALLER_ID, "a.ecore", ecore("http://example.org/a", List.of("A"), "b.ecore#//B")));
    library.add(
        metaModel(
            2L, CALLER_ID, "b.ecore", ecore("http://example.org/b", List.of("B"), "a.ecore#//A")));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, 1L, null);

    assertThat(ids(response)).containsExactly(2L);
    assertThat(response.getDependencies()).hasSize(2);
  }

  @Test
  void resolve_prefersMetaModelsOfTheVsum_thenOwnOnes_thenTheNewest() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore("http://example.org/pcm", List.of(), "stoex.ecore#//E", "units.ecore#//U")));
    library.add(
        metaModel(
            20L, OTHER_USER_ID, "stoex.ecore", ecore("http://example.org/stoex/1", List.of("E"))));
    library.add(
        metaModel(
            21L, CALLER_ID, "stoex.ecore", ecore("http://example.org/stoex/2", List.of("E"))));
    library.add(
        metaModel(
            30L, OTHER_USER_ID, "units.ecore", ecore("http://example.org/u/3", List.of("U"))));
    library.add(
        metaModel(31L, CALLER_ID, "units.ecore", ecore("http://example.org/u/1", List.of("U"))));
    library.add(
        metaModel(32L, CALLER_ID, "units.ecore", ecore("http://example.org/u/2", List.of("U"))));
    givenVsumWithMember(CALLER_ID, 20L);

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, VSUM_ID);

    assertThat(ids(response)).containsExactly(20L, 32L);
    assertThat(response.getMetaModels())
        .extracting(ResolvedMetaModelDependencyResponse::isInVsum)
        .containsExactly(true, false);
  }

  @Test
  void resolve_reusesAResolvedVersion_insteadOfAddingASecondOne() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore(
                "http://example.org/pcm",
                List.of(),
                "http://example.org/units/2#//U",
                "stoex.ecore#//E")));
    library.add(
        metaModel(
            STOEX,
            CALLER_ID,
            "stoex.ecore",
            ecore("http://example.org/stoex", List.of("E"), "units.ecore#//U")));
    library.add(
        metaModel(
            30L, OTHER_USER_ID, "units.ecore", ecore("http://example.org/units/2", List.of("U"))));
    // Another version with the same file name, owned by the caller: the preference for own
    // metamodels must not add it next to the version that is already resolved.
    library.add(
        metaModel(
            31L, CALLER_ID, "units.ecore", ecore("http://example.org/units/1", List.of("U"))));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(ids(response)).containsExactly(30L, STOEX);
    assertThat(response.getDependencies())
        .extracting(
            MetaModelDependencyEdgeResponse::getSourceId,
            MetaModelDependencyEdgeResponse::getTargetId)
        .contains(tuple(STOEX, 30L));
  }

  @Test
  void resolve_skipsCandidatesDeclaringPackagesThatAreAlreadyResolved() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore("http://example.org/pcm", List.of(), "http://example.org/identifier#//I")));
    library.add(
        metaModel(
            IDENTIFIER,
            CALLER_ID,
            "identifier.ecore",
            ecore("http://example.org/identifier", List.of("I"))));
    // A newer bundle that also declares the root's package; it must not be picked for identifier.
    library.add(
        metaModel(
            99L,
            CALLER_ID,
            "bundle.ecore",
            bundle("http://example.org/pcm", "http://example.org/identifier")));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(ids(response)).containsExactly(IDENTIFIER);
  }

  @Test
  void resolve_marksDependenciesAlreadyInTheVsum() {
    addPalladioLibrary();
    givenVsumWithMember(CALLER_ID, IDENTIFIER);

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, VSUM_ID);

    assertThat(response.getMetaModels())
        .filteredOn(ResolvedMetaModelDependencyResponse::isInVsum)
        .extracting(r -> r.getMetaModel().getId())
        .containsExactly(IDENTIFIER);
  }

  @Test
  void resolve_loadsAndParsesEachEcoreFileOnlyOnce() {
    addPalladioLibrary();

    service.resolve(CALLER_ID, PCM, null);
    service.resolve(CALLER_ID, STOEX, null);

    verify(fileStorageRepository, times(library.size())).findById(anyLong());
  }

  @Test
  void resolve_skipsLibraryMetaModelsWithMalformedEcore() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore("http://example.org/pcm", List.of(), "x.ecore#//X")));
    library.add(metaModel(2L, CALLER_ID, "x.ecore", "<not-closed"));

    MetaModelDependencyResponse response = service.resolve(CALLER_ID, PCM, null);

    assertThat(response.getMetaModels()).isEmpty();
    assertThat(response.getUnresolvedReferences()).hasSize(1);
  }

  @Test
  void resolve_rejectsAMalformedEcoreOfTheRequestedMetaModel() {
    library.add(metaModel(PCM, CALLER_ID, "pcm.ecore", "<not-closed"));

    assertThatThrownBy(() -> service.resolve(CALLER_ID, PCM, null))
        .isInstanceOf(InvalidEcoreException.class);
  }

  @Test
  void resolve_throwsNotFound_whenMetaModelIsNotInTheLibrary() {
    assertThatThrownBy(() -> service.resolve(CALLER_ID, 404L, null))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void resolve_throwsNotFound_whenVsumDoesNotExist() {
    addPalladioLibrary();
    when(vsumRepository.findByIdAndRemovedAtIsNull(VSUM_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.resolve(CALLER_ID, PCM, VSUM_ID))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void resolve_deniesAccess_whenCallerIsNoMemberOfTheVsum() {
    addPalladioLibrary();
    givenVsumWithMember(OTHER_USER_ID);

    assertThatThrownBy(() -> service.resolve(CALLER_ID, PCM, VSUM_ID))
        .isInstanceOf(AccessDeniedException.class);
  }

  private void addPalladioLibrary() {
    library.add(
        metaModel(
            PCM,
            CALLER_ID,
            "pcm.ecore",
            ecore(
                "http://palladiosimulator.org/PalladioComponentModel/5.2",
                List.of(),
                "../../de.uka.ipd.sdq.identifier/model/identifier.ecore#//Identifier",
                "platform:/plugin/de.uka.ipd.sdq.stoex/model/stoex.ecore#//Expression",
                "http://sdq.ipd.uka.de/ProbFunction/1.0#//ProbabilityFunction")));
    library.add(
        metaModel(
            IDENTIFIER,
            CALLER_ID,
            "identifier.ecore",
            ecore("http://sdq.ipd.uka.de/Identifier", List.of("Identifier"))));
    library.add(
        metaModel(
            STOEX,
            CALLER_ID,
            "stoex.ecore",
            ecore(
                "http://sdq.ipd.uka.de/StochasticExpressions/2.2",
                List.of("Expression"),
                "http://sdq.ipd.uka.de/Units/1.0#//Unit")));
    library.add(
        metaModel(
            UNITS,
            CALLER_ID,
            "units.ecore",
            ecore("http://sdq.ipd.uka.de/Units/1.0", List.of("Unit", "UnitCarryingElement"))));
    library.add(
        metaModel(
            PROBFUNCTION,
            CALLER_ID,
            "ProbabilityFunction.ecore",
            ecore(
                "http://sdq.ipd.uka.de/ProbFunction/1.0",
                List.of("ProbabilityFunction"),
                "Units.ecore#//UnitCarryingElement")));
  }

  private void givenVsumWithMember(Long memberId, Long... sourceIds) {
    Vsum vsum = Vsum.builder().id(VSUM_ID).name("Project").build();
    VsumUser member = VsumUser.builder().user(User.builder().id(memberId).build()).build();
    vsum.setVsumUsers(Set.of(member));
    when(vsumRepository.findByIdAndRemovedAtIsNull(VSUM_ID)).thenReturn(Optional.of(vsum));
    when(vsumMetaModelRepository.findSourceIdsByVsumId(VSUM_ID)).thenReturn(Set.of(sourceIds));
  }

  private static LibraryMetaModelEcore row(MetaModel metaModel) {
    FileStorage file = metaModel.getEcoreFile();
    return new LibraryMetaModelEcore(
        metaModel.getId(),
        metaModel.getUser().getId(),
        file.getId(),
        file.getFilename(),
        file.getSha256());
  }

  private static List<Long> ids(MetaModelDependencyResponse response) {
    return response.getMetaModels().stream().map(r -> r.getMetaModel().getId()).toList();
  }

  private static MetaModel metaModel(Long id, Long ownerId, String fileName, String ecore) {
    long fileId = id + FILE_ID_OFFSET;
    return MetaModel.builder()
        .id(id)
        .name(fileName.replace(".ecore", ""))
        .user(User.builder().id(ownerId).build())
        .ecoreFile(
            FileStorage.builder()
                .id(fileId)
                .filename(fileName)
                .sha256("sha-" + fileId)
                .data(ecore.getBytes(StandardCharsets.UTF_8))
                .build())
        .build();
  }

  /**
   * An Ecore package with the given nsURI that declares the given classes and one more class per
   * reference, with a feature typed by the reference.
   */
  private static String ecore(String nsUri, List<String> declared, String... references) {
    StringBuilder classes = new StringBuilder();
    for (String name : declared) {
      classes.append("  <eClassifiers xsi:type=\"ecore:EClass\" name=\"%s\"/>%n".formatted(name));
    }
    for (int i = 0; i < references.length; i++) {
      classes.append(
          """
            <eClassifiers xsi:type="ecore:EClass" name="C%d">
              <eStructuralFeatures xsi:type="ecore:EReference" name="r" eType="ecore:EClass %s"/>
            </eClassifiers>
          """
              .formatted(i, references[i]));
    }
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <ecore:EPackage xmlns:xmi="http://www.omg.org/XMI"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
            xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="p" nsURI="%s">
        %s</ecore:EPackage>
        """
        .formatted(nsUri, classes);
  }

  /** An XMI document with one empty package per nsURI. */
  private static String bundle(String... nsUris) {
    StringBuilder packages = new StringBuilder();
    for (String nsUri : nsUris) {
      packages.append("  <ecore:EPackage name=\"p\" nsURI=\"%s\"/>%n".formatted(nsUri));
    }
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <xmi:XMI xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
            xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore">
        %s</xmi:XMI>
        """
        .formatted(packages);
  }
}
