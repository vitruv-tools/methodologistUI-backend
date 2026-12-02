package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.vitruv.methodologist.exception.MetaModelRelationCreationException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.vsum.controller.dto.request.FineGranularMetaModelRelationRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.MetaModelRelationRequest;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRelationRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;

@ExtendWith(MockitoExtension.class)
class MetaModelRelationServiceTest {

  private static final String CALLER = "u@ex.com";

  @Mock MetaModelRelationRepository metaModelRelationRepository;

  @Mock FileStorageRepository fileStorageRepository;

  @Mock VsumMetaModelRepository vsumMetaModelRepository;

  @Mock EntityManager entityManager;

  @InjectMocks MetaModelRelationService service;

  Vsum vsum;

  @BeforeEach
  void setup() {
    vsum = new Vsum();
    vsum.setId(1L);
  }

  @Test
  void create_savesRelations_whenAllValid() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();

    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    FileStorage file = FileStorage.builder().id(300L).type(FileEnumType.REACTION).build();

    MetaModelRelationRequest req = new MetaModelRelationRequest(100L, 200L, 300L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));
    when(fileStorageRepository.findAttachableReactionFiles(anySet(), eq(CALLER), eq(vsum)))
        .thenReturn(List.of(file));

    service.create(CALLER, vsum, List.of(req), ReactionFileAccess.UPLOADED_BY_CALLER);

    ArgumentCaptor<List<MetaModelRelation>> captor = ArgumentCaptor.forClass(List.class);
    verify(metaModelRelationRepository).saveAll(captor.capture());

    List<MetaModelRelation> saved = captor.getValue();

    assertThat(saved).hasSize(1);
    MetaModelRelation rel = saved.get(0);
    assertThat(sourceMM).isEqualTo(rel.getSource());
    assertThat(targetMM).isEqualTo(rel.getTarget());
    assertThat(file).isEqualTo(rel.getReactionFileStorage());
  }

  @Test
  void remove_marksRelationsRemoved_andDetachesThemFromTheVsum() {
    MetaModelRelation relation = MetaModelRelation.builder().id(5L).vsum(vsum).build();
    vsum.setMetaModelRelations(new HashSet<>(Set.of(relation)));

    service.remove(vsum, List.of(relation));

    assertThat(relation.getRemovedAt()).isNotNull();
    assertThat(vsum.getMetaModelRelations()).isEmpty();
    verify(metaModelRelationRepository).saveAll(List.of(relation));
  }

  @Test
  void restore_clearsRemovedAt_attachesToTheVsum_andFlushes() {
    MetaModelRelation relation =
        MetaModelRelation.builder().id(5L).vsum(vsum).removedAt(Instant.EPOCH).build();
    vsum.setMetaModelRelations(new HashSet<>());

    service.restore(vsum, List.of(relation));

    assertThat(relation.getRemovedAt()).isNull();
    assertThat(vsum.getMetaModelRelations()).containsExactly(relation);
    verify(metaModelRelationRepository).saveAll(List.of(relation));
    verify(entityManager).flush();
  }

  @Test
  void removeAndRestore_doNothing_withoutRelations() {
    service.remove(vsum, List.of());
    service.restore(vsum, List.of());

    verifyNoInteractions(metaModelRelationRepository, entityManager);
  }

  @Test
  void deleteByVsum_alsoDeletesRemovedRelations() {
    MetaModelRelation removed =
        MetaModelRelation.builder().id(5L).vsum(vsum).removedAt(Instant.EPOCH).build();
    when(metaModelRelationRepository.findRemovedByVsumId(1L)).thenReturn(List.of(removed));

    service.deleteByVsum(vsum);

    verify(metaModelRelationRepository).deleteMetaModelRelationByVsum(vsum);
    verify(metaModelRelationRepository).deleteAll(List.of(removed));
  }

  @Test
  void create_attachesReactionFileOfAnEditor_whenEditorsFilesAreAllowed() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);
    FileStorage file = FileStorage.builder().id(300L).type(FileEnumType.REACTION).build();
    MetaModelRelationRequest req = new MetaModelRelationRequest(100L, 200L, 300L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));
    when(fileStorageRepository.findReactionFilesAttachableByEditors(Set.of(300L), vsum))
        .thenReturn(List.of(file));

    Map<MetaModelRelationRequest, MetaModelRelation> created =
        service.create(CALLER, vsum, List.of(req), ReactionFileAccess.UPLOADED_BY_EDITORS);

    verify(fileStorageRepository, never()).findAttachableReactionFiles(any(), any(), any());
    assertThat(created.get(req).getReactionFileStorage()).isSameAs(file);
  }

  @Test
  void create_throwsNotFound_whenReactionFileNotAttachableByEditors() {
    MetaModel mm = MetaModel.builder().id(10L).source(MetaModel.builder().id(111L).build()).build();
    MetaModel other =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(222L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, mm, "model", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, other, "other", null, null, null);
    MetaModelRelationRequest req = new MetaModelRelationRequest(111L, 222L, 333L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));
    when(fileStorageRepository.findReactionFilesAttachableByEditors(Set.of(333L), vsum))
        .thenReturn(List.of());

    List<MetaModelRelationRequest> requests = List.of(req);

    assertThrows(
        NotFoundException.class,
        () -> service.create(CALLER, vsum, requests, ReactionFileAccess.UPLOADED_BY_EDITORS));
    verifyNoInteractions(metaModelRelationRepository);
  }

  @Test
  void create_throwsNotFound_whenMetaModelMissing() {
    MetaModelRelationRequest req = new MetaModelRelationRequest(111L, 222L, 333L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of());

    List<MetaModelRelationRequest> requests = List.of(req);

    assertThrows(
        NotFoundException.class,
        () -> service.create(CALLER, vsum, requests, ReactionFileAccess.UPLOADED_BY_CALLER));
  }

  @Test
  void create_throwsNotFound_whenReactionFileMissing() {
    MetaModel mm = MetaModel.builder().id(10L).source(MetaModel.builder().id(111L).build()).build();
    VsumMetaModel vmm = new VsumMetaModel(null, vsum, mm, "model", null, null, null);

    MetaModelRelationRequest req = new MetaModelRelationRequest(111L, 222L, 333L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm));
    when(fileStorageRepository.findAttachableReactionFiles(anySet(), eq(CALLER), eq(vsum)))
        .thenReturn(List.of());

    List<MetaModelRelationRequest> requests = List.of(req);

    assertThrows(
        NotFoundException.class,
        () -> service.create(CALLER, vsum, requests, ReactionFileAccess.UPLOADED_BY_CALLER));
    verifyNoInteractions(metaModelRelationRepository);
  }

  @Test
  void create_skipsDuplicates() {
    MetaModel src =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel tgt =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, src, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, tgt, "target", null, null, null);
    FileStorage file = FileStorage.builder().id(300L).type(FileEnumType.REACTION).build();

    MetaModelRelationRequest r1 = new MetaModelRelationRequest(100L, 200L, 300L);
    MetaModelRelationRequest r2 = new MetaModelRelationRequest(100L, 200L, 300L);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));
    when(fileStorageRepository.findAttachableReactionFiles(anySet(), eq(CALLER), eq(vsum)))
        .thenReturn(List.of(file));

    service.create(CALLER, vsum, List.of(r1, r2), ReactionFileAccess.UPLOADED_BY_CALLER);

    verify(metaModelRelationRepository)
        .saveAll(
            argThat(
                iter -> {
                  List<MetaModelRelation> list =
                      StreamSupport.stream(iter.spliterator(), false).toList();
                  return list.size() == 1;
                }));
  }

  @Test
  void create_doesNothing_whenEmptyInput() {
    service.create(CALLER, vsum, List.of(), ReactionFileAccess.UPLOADED_BY_CALLER);
    verifyNoInteractions(
        vsumMetaModelRepository, fileStorageRepository, metaModelRelationRepository);
  }

  @Test
  void delete_deletesAll() {
    List<MetaModelRelation> rels = List.of(new MetaModelRelation(), new MetaModelRelation());
    service.delete(rels);
    verify(metaModelRelationRepository).deleteAll(rels);
  }

  @Test
  void create_savesRelation_whenReactionFileNullAndFineGranularPresent() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    FineGranularMetaModelRelationRequest fgReq =
        FineGranularMetaModelRelationRequest.builder()
            .sourceId("Component")
            .targetId("Class")
            .reactionFileStorageId(14L)
            .build();
    MetaModelRelationRequest req =
        MetaModelRelationRequest.builder()
            .sourceId(100L)
            .targetId(200L)
            .fineGranularMetaModelRelationSet(new HashSet<>(Set.of(fgReq)))
            .build();

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));

    service.create(CALLER, vsum, List.of(req), ReactionFileAccess.UPLOADED_BY_CALLER);

    ArgumentCaptor<List<MetaModelRelation>> captor = ArgumentCaptor.forClass(List.class);
    verify(metaModelRelationRepository).saveAll(captor.capture());
    verifyNoInteractions(fileStorageRepository);

    List<MetaModelRelation> saved = captor.getValue();
    assertThat(saved).hasSize(1);
    assertThat(saved.get(0).getReactionFileStorage()).isNull();
    assertThat(saved.get(0).getSource()).isEqualTo(sourceMM);
    assertThat(saved.get(0).getTarget()).isEqualTo(targetMM);
  }

  @Test
  void create_throws_whenReactionFileNullAndFineGranularEmpty() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    MetaModelRelationRequest req = new MetaModelRelationRequest(100L, 200L, null);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));

    List<MetaModelRelationRequest> requests = List.of(req);
    assertThrows(
        MetaModelRelationCreationException.class,
        () -> service.create(CALLER, vsum, requests, ReactionFileAccess.UPLOADED_BY_CALLER));
    verifyNoInteractions(metaModelRelationRepository);
  }

  @Test
  void update_savesRelation_whenReactionFileNullAndFineGranularPresent() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    FineGranularMetaModelRelationRequest fgReq =
        FineGranularMetaModelRelationRequest.builder()
            .sourceId("Component")
            .targetId("Class")
            .reactionFileStorageId(14L)
            .build();
    MetaModelRelationRequest req =
        MetaModelRelationRequest.builder()
            .sourceId(100L)
            .targetId(200L)
            .fineGranularMetaModelRelationSet(new HashSet<>(Set.of(fgReq)))
            .build();
    MetaModelRelation existing =
        MetaModelRelation.builder()
            .id(5L)
            .vsum(vsum)
            .fineGranularMetaModelRelationSet(new HashSet<>())
            .build();

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));

    service.update(CALLER, vsum, Map.of(req, existing), ReactionFileAccess.UPLOADED_BY_CALLER);

    ArgumentCaptor<List<MetaModelRelation>> captor = ArgumentCaptor.forClass(List.class);
    verify(metaModelRelationRepository).saveAll(captor.capture());
    verifyNoInteractions(fileStorageRepository);

    List<MetaModelRelation> saved = captor.getValue();
    assertThat(saved).containsExactly(existing);
    assertThat(existing.getReactionFileStorage()).isNull();
    assertThat(existing.getSource()).isEqualTo(sourceMM);
    assertThat(existing.getTarget()).isEqualTo(targetMM);
  }

  @Test
  void update_throws_whenMappedRelationMissing() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    FineGranularMetaModelRelationRequest fgReq =
        FineGranularMetaModelRelationRequest.builder()
            .sourceId("Component")
            .targetId("Class")
            .reactionFileStorageId(14L)
            .build();
    MetaModelRelationRequest req =
        MetaModelRelationRequest.builder()
            .sourceId(100L)
            .targetId(200L)
            .fineGranularMetaModelRelationSet(new HashSet<>(Set.of(fgReq)))
            .build();
    Map<MetaModelRelationRequest, MetaModelRelation> requestToRelation = new HashMap<>();
    requestToRelation.put(req, null);

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));

    assertThrows(
        MetaModelRelationCreationException.class,
        () ->
            service.update(CALLER, vsum, requestToRelation, ReactionFileAccess.UPLOADED_BY_CALLER));
    verifyNoInteractions(metaModelRelationRepository);
  }

  @Test
  void update_throws_whenRequestIdDoesNotMatchExisting() {
    MetaModel sourceMM =
        MetaModel.builder().id(10L).source(MetaModel.builder().id(100L).build()).build();
    MetaModel targetMM =
        MetaModel.builder().id(20L).source(MetaModel.builder().id(200L).build()).build();
    VsumMetaModel vmm1 = new VsumMetaModel(null, vsum, sourceMM, "source", null, null, null);
    VsumMetaModel vmm2 = new VsumMetaModel(null, vsum, targetMM, "target", null, null, null);

    FineGranularMetaModelRelationRequest fgReq =
        FineGranularMetaModelRelationRequest.builder()
            .sourceId("Component")
            .targetId("Class")
            .reactionFileStorageId(14L)
            .build();
    MetaModelRelationRequest req =
        MetaModelRelationRequest.builder()
            .id(99L)
            .sourceId(100L)
            .targetId(200L)
            .fineGranularMetaModelRelationSet(new HashSet<>(Set.of(fgReq)))
            .build();
    MetaModelRelation existing =
        MetaModelRelation.builder()
            .id(5L)
            .vsum(vsum)
            .fineGranularMetaModelRelationSet(new HashSet<>())
            .build();

    when(vsumMetaModelRepository.findAllByVsumAndMetaModel_source_idIn(eq(vsum), anySet()))
        .thenReturn(List.of(vmm1, vmm2));

    Map<MetaModelRelationRequest, MetaModelRelation> requestToRelation = Map.of(req, existing);
    assertThrows(
        MetaModelRelationCreationException.class,
        () ->
            service.update(CALLER, vsum, requestToRelation, ReactionFileAccess.UPLOADED_BY_CALLER));
    verifyNoInteractions(metaModelRelationRepository);
  }
}
