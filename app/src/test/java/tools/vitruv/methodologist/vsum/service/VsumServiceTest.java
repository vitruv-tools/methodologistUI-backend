package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static tools.vitruv.methodologist.messages.Error.VSUM_ID_NOT_FOUND_ERROR;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.vitruv.methodologist.exception.InvalidEcoreException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.SetupServiceException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.general.event.VsumChangedByUserEvent;
import tools.vitruv.methodologist.general.event.VsumRemovedEvent;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelGroupsPutRequest.MetaModelGroup;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumPostRequest;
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
import tools.vitruv.methodologist.vsum.model.VsumView;
import tools.vitruv.methodologist.vsum.model.repository.MetaModelRelationRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumViewRepository;

@ExtendWith(MockitoExtension.class)
class VsumServiceTest {

  private static final Long EDITOR_ID = 5L;
  private static final Long CALLER_ID = 42L;

  @Mock private VsumMapper vsumMapper;
  @Mock private VsumRepository vsumRepository;
  @Mock private MetaModelMapper metaModelMapper;
  @Mock private UserRepository userRepository;
  @Mock private VsumUserRepository vsumUserRepository;
  @Mock private VsumUserService vsumUserService;
  @Mock private MetaModelRelationMapper metaModelRelationMapper;
  @Mock private VsumMetaModelRepository vsumMetaModelRepository;
  @Mock private MetaModelRelationRepository metaModelRelationRepository;
  @Mock private VsumHistoryService vsumHistoryService;
  @Mock private VsumViewRepository vsumViewRepository;
  @Mock private VsumViewMapper vsumViewMapper;
  @Mock private LowCodeReactionRequestMapper lowCodeReactionRequestMapper;
  @Mock private MetaModelService metaModelService;
  @Mock private VsumSyncService vsumSyncService;
  @Mock private VsumCleanupService vsumCleanupService;
  @Mock private VsumValidationService vsumValidationService;
  @Mock private ApplicationEventPublisher applicationEventPublisher;

  private VsumService service;

  private MetaModel original(long id) {
    MetaModel m = new MetaModel();
    m.setId(id);
    return m;
  }

  private MetaModel clonedMetaModel(long id, long originalId) {
    MetaModel metaModel = new MetaModel();
    metaModel.setId(id);
    metaModel.setSource(original(originalId));
    return metaModel;
  }

  private MetaModelRelation metaModelRelation(Vsum vsum, MetaModel src, MetaModel tgt) {
    return metaModelRelation(vsum, src, tgt, null);
  }

  private MetaModelRelation metaModelRelation(
      Vsum vsum, MetaModel src, MetaModel tgt, Long reactionFileId) {
    MetaModelRelation metaModelRelation = new MetaModelRelation();
    metaModelRelation.setVsum(vsum);
    metaModelRelation.setSource(src);
    metaModelRelation.setTarget(tgt);
    if (reactionFileId != null) {
      FileStorage reaction = new FileStorage();
      reaction.setId(reactionFileId);
      metaModelRelation.setReactionFileStorage(reaction);
    }
    return metaModelRelation;
  }

  private VsumMetaModel vsumMetaModel(Vsum vsum, MetaModel mm) {
    VsumMetaModel vsumMetaModel = new VsumMetaModel();
    vsumMetaModel.setVsum(vsum);
    vsumMetaModel.setMetaModel(mm);
    return vsumMetaModel;
  }

  private VsumUser vsumUser(Vsum vsum, User u) {
    VsumUser vsumUser = new VsumUser();
    vsumUser.setVsum(vsum);
    vsumUser.setUser(u);
    return vsumUser;
  }

  private VsumUser vsumUser(Vsum vsum, User u, VsumRole role) {
    VsumUser vsumUser = vsumUser(vsum, u);
    vsumUser.setRole(role);
    return vsumUser;
  }

  @BeforeEach
  void setUp() {
    service =
        new VsumService(
            vsumMapper,
            vsumRepository,
            metaModelMapper,
            userRepository,
            vsumUserRepository,
            vsumUserService,
            metaModelRelationMapper,
            vsumMetaModelRepository,
            metaModelRelationRepository,
            vsumHistoryService,
            vsumViewRepository,
            vsumViewMapper,
            lowCodeReactionRequestMapper,
            metaModelService,
            vsumSyncService,
            vsumCleanupService,
            vsumValidationService,
            applicationEventPublisher);

    lenient().when(vsumViewRepository.findAllByVsum(any(Vsum.class))).thenReturn(List.of());
    lenient()
        .when(vsumViewMapper.toViewsResponse(any(VsumView.class)))
        .thenAnswer(
            inv -> {
              VsumView view = inv.getArgument(0);
              ViewsResponse response = new ViewsResponse();
              response.setId(view.getId());
              response.setAssignedModels(List.of());
              return response;
            });
  }

  @Test
  void create_savesWithOwner_whenUserExists() {
    Long callerId = CALLER_ID;
    User user = new User();
    user.setId(callerId);
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));

    VsumPostRequest req = new VsumPostRequest();
    Vsum mapped = new Vsum();
    when(vsumMapper.toVsum(req)).thenReturn(mapped);

    Vsum saved = new Vsum();
    saved.setId(10L);
    when(vsumRepository.save(mapped)).thenReturn(saved);

    Vsum result = service.create(callerId, req);

    assertThat(result.getId()).isEqualTo(10L);
    assertThat(mapped.getUser()).isSameAs(user);
    verify(vsumRepository).save(mapped);
    verify(vsumUserService).create(saved, user, VsumRole.OWNER);
  }

  @Test
  void create_throwsUnauthorized_whenUserMissing() {
    Long callerId = 99L;
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.empty());

    VsumPostRequest request = new VsumPostRequest();

    assertThatThrownBy(() -> service.create(callerId, request))
        .isInstanceOf(UnauthorizedException.class);

    verify(vsumRepository, never()).save(any(Vsum.class));
  }

  @Test
  void updateMetaModelName_updatesOnlyTheProjectSpecificName() {
    Long callerId = CALLER_ID;
    User user = new User();
    user.setId(callerId);
    Vsum vsum = new Vsum();
    VsumUser vsumUser = vsumUser(vsum, user);
    vsumUser.setRole(VsumRole.MEMBER);
    MetaModel libraryMetaModel = original(10L);
    libraryMetaModel.setName("Library name");
    MetaModel projectMetaModel = new MetaModel();
    projectMetaModel.setId(101L);
    projectMetaModel.setSource(libraryMetaModel);
    VsumMetaModel vsumMetaModel = vsumMetaModel(vsum, projectMetaModel);
    vsumMetaModel.setName("Original project name");

    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            1L, callerId))
        .thenReturn(Optional.of(vsumUser));
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel));

    service.updateMetaModelName(callerId, 1L, 10L, "Renamed in project");

    assertThat(vsumMetaModel.getName()).isEqualTo("Renamed in project");
    assertThat(libraryMetaModel.getName()).isEqualTo("Library name");
    verify(vsumHistoryService).create(vsum, user);
    verify(vsumMetaModelRepository).save(vsumMetaModel);
    verify(applicationEventPublisher).publishEvent(new VsumChangedByUserEvent(1L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  private static final MetaModelGroup GROUP =
      new MetaModelGroup("g1", "mm:1", List.of("mm:1", "mm:2"), true);

  @Test
  void updateMetaModelGroups_storesTheGroupsInTheLayout_andKeepsTheOtherKeys() throws Exception {
    ObjectMapper json = new ObjectMapper();
    Vsum vsum = new Vsum();
    vsum.setLayout(json.readTree("{\"vsumCircle\":{\"r\":3},\"metaModelGroups\":[]}"));
    givenVsumMember(CALLER_ID, vsum, VsumRole.MEMBER);

    service.updateMetaModelGroups(CALLER_ID, 1L, List.of(GROUP));

    assertThat(vsum.getLayout())
        .isEqualTo(
            json.readTree(
                """
                {"vsumCircle":{"r":3},"metaModelGroups":[
                  {"id":"g1","primaryKey":"mm:1","memberKeys":["mm:1","mm:2"],"collapsed":true}]}
                """));
    verify(vsumRepository).save(vsum);
    verify(applicationEventPublisher).publishEvent(new VsumChangedByUserEvent(1L));
    verifyNoInteractions(vsumHistoryService, vsumValidationService);
  }

  @Test
  void updateMetaModelGroups_createsALayout_whenTheVsumHasNone() {
    Vsum vsum = new Vsum();
    givenVsumMember(CALLER_ID, vsum, VsumRole.OWNER);

    service.updateMetaModelGroups(CALLER_ID, 1L, List.of());

    assertThat(vsum.getLayout().get(VsumService.LAYOUT_META_MODEL_GROUPS).isArray()).isTrue();
    assertThat(vsum.getLayout().get(VsumService.LAYOUT_META_MODEL_GROUPS)).isEmpty();
    verify(vsumRepository).save(vsum);
  }

  @Test
  void updateMetaModelGroups_doesNothing_whenTheGroupsAreUnchanged() {
    Vsum vsum = new Vsum();
    givenVsumMember(CALLER_ID, vsum, VsumRole.MEMBER);
    service.updateMetaModelGroups(CALLER_ID, 1L, List.of(GROUP));

    service.updateMetaModelGroups(CALLER_ID, 1L, List.of(GROUP));

    verify(vsumRepository, times(1)).save(vsum);
    verify(applicationEventPublisher, times(1)).publishEvent(new VsumChangedByUserEvent(1L));
  }

  @Test
  void updateMetaModelGroups_deniesViewers() {
    Vsum vsum = new Vsum();
    givenVsumMember(CALLER_ID, vsum, VsumRole.VIEWER);
    List<MetaModelGroup> groups = List.of(GROUP);

    assertThatThrownBy(() -> service.updateMetaModelGroups(CALLER_ID, 1L, groups))
        .isInstanceOf(AccessDeniedException.class);

    assertThat(vsum.getLayout()).isNull();
    verify(vsumRepository, never()).save(any());
  }

  private void givenVsumMember(Long callerId, Vsum vsum, VsumRole role) {
    VsumUser vsumUser = vsumUser(vsum, new User());
    vsumUser.setRole(role);
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            1L, callerId))
        .thenReturn(Optional.of(vsumUser));
  }

  @Test
  void updateMetaModelEcore_delegatesProjectCopyToMetaModelService() {
    Long callerId = CALLER_ID;
    Vsum vsum = new Vsum();
    givenVsumMember(callerId, vsum, VsumRole.MEMBER);
    MetaModel projectMetaModel = clonedMetaModel(101L, 10L);
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel(vsum, projectMetaModel)));
    when(metaModelService.updateProjectEcore(
            projectMetaModel, "<edited/>".getBytes(StandardCharsets.UTF_8)))
        .thenReturn(true);

    service.updateMetaModelEcore(callerId, 1L, 10L, "<edited/>");

    verify(metaModelService)
        .updateProjectEcore(projectMetaModel, "<edited/>".getBytes(StandardCharsets.UTF_8));
    verify(applicationEventPublisher).publishEvent(new VsumChangedByUserEvent(1L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcore_publishesNoChangeEvent_whenTheContentIsUnchanged() {
    Long callerId = CALLER_ID;
    Vsum vsum = new Vsum();
    givenVsumMember(callerId, vsum, VsumRole.MEMBER);
    MetaModel projectMetaModel = clonedMetaModel(101L, 10L);
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel(vsum, projectMetaModel)));
    when(metaModelService.updateProjectEcore(
            projectMetaModel, "<same/>".getBytes(StandardCharsets.UTF_8)))
        .thenReturn(false);

    service.updateMetaModelEcore(callerId, 1L, 10L, "<same/>");

    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcore_throwsAccessDenied_whenViewer() {
    Long callerId = CALLER_ID;
    givenVsumMember(callerId, new Vsum(), VsumRole.VIEWER);

    assertThatThrownBy(() -> service.updateMetaModelEcore(callerId, 1L, 10L, "<edited/>"))
        .isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(metaModelService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcore_throwsNotFound_whenMetaModelNotInVsum() {
    Long callerId = CALLER_ID;
    Vsum vsum = new Vsum();
    givenVsumMember(callerId, vsum, VsumRole.MEMBER);
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.updateMetaModelEcore(callerId, 1L, 10L, "<edited/>"))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(metaModelService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void findById_returnsMapped_whenOwned() {
    Long callerId = CALLER_ID;
    Vsum entity = new Vsum();
    entity.setId(9L);
    when(vsumRepository.findByIdAndUser_IdAndRemovedAtIsNull(9L, callerId))
        .thenReturn(Optional.of(entity));

    VsumResponse dto = new VsumResponse();
    dto.setId(9L);
    when(vsumMapper.toVsumResponse(entity)).thenReturn(dto);

    VsumResponse result = service.findById(callerId, 9L);

    assertThat(result.getId()).isEqualTo(9L);
  }

  @Test
  void findById_throwsNotFound_whenMissing() {
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndRemovedAtIsNull(9L, callerId))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findById(callerId, 9L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
  }

  @Test
  void remove_setsRemovedAtSavesAndPublishesTheRemoval_whenOwned() {
    Long callerId = CALLER_ID;
    Vsum entity = new Vsum();
    entity.setId(3L);
    when(vsumRepository.findByIdAndUser_IdAndRemovedAtIsNull(3L, callerId))
        .thenReturn(Optional.of(entity));

    when(vsumRepository.save(any(Vsum.class))).thenAnswer(inv -> inv.getArgument(0));

    Vsum result = service.remove(callerId, 3L);

    assertThat(result.getRemovedAt()).isNotNull();
    assertThat(result.getRemovedAt()).isBeforeOrEqualTo(Instant.now());
    verify(vsumRepository).save(entity);
    verify(applicationEventPublisher).publishEvent(new VsumRemovedEvent(3L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  @Test
  void remove_throwsNotFound_whenMissing() {
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndRemovedAtIsNull(3L, callerId))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.remove(callerId, 3L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void findVsumWithDetails_handlesNullChildLists_metaModelsAndRelations() {
    Long callerId = CALLER_ID;

    User user = new User();
    user.setId(callerId);

    Vsum vsum = new Vsum();
    vsum.setId(77L);
    vsum.setVsumMetaModels(null);
    vsum.setMetaModelRelations(null);

    VsumUser vsumUser = new VsumUser();
    vsumUser.setUser(user);
    vsumUser.setVsum(vsum);
    vsum.setVsumUsers(Set.of(vsumUser));

    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(77L)).thenReturn(Optional.of(vsum));

    VsumMetaModelResponse base = new VsumMetaModelResponse();
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(base);

    VsumMetaModelResponse result = service.findVsumWithDetails(callerId, 77L);

    assertThat(result.getMetaModels()).isNotNull().isEmpty();
    assertThat(result.getMetaModelsRelation()).isNotNull().isEmpty();
    assertThat(result.getViews()).isNotNull().isEmpty();
    verifyNoInteractions(metaModelMapper, metaModelRelationMapper, vsumViewMapper);
  }

  @Test
  void findVsumWithDetails_mapsLists_whenPresent() {
    Long callerId = CALLER_ID;

    User user = new User();
    user.setId(callerId);

    Vsum vsum = new Vsum();
    vsum.setId(78L);

    VsumUser vsumUser = new VsumUser();
    vsumUser.setUser(user);
    vsumUser.setVsum(vsum);
    vsum.setVsumUsers(Set.of(vsumUser));

    MetaModel mm = clonedMetaModel(101L, 1L);
    VsumMetaModel vmm = vsumMetaModel(vsum, mm);
    vmm.setName("Project model name");
    vsum.setVsumMetaModels(Set.of(vmm));

    MetaModelRelation rel =
        metaModelRelation(vsum, clonedMetaModel(11L, 11L), clonedMetaModel(22L, 22L));
    vsum.setMetaModelRelations(Set.of(rel));

    VsumView view = new VsumView();
    view.setId(901L);

    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(78L)).thenReturn(Optional.of(vsum));
    when(vsumViewRepository.findAllByVsum(vsum)).thenReturn(List.of(view));

    VsumMetaModelResponse base = new VsumMetaModelResponse();
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(base);

    MetaModelResponse mmResp = new MetaModelResponse();
    when(metaModelMapper.toMetaModelResponse(mm)).thenReturn(mmResp);

    MetaModelRelationResponse relResp = new MetaModelRelationResponse();
    when(metaModelRelationMapper.toMetaModelRelationResponse(eq(rel), any())).thenReturn(relResp);

    ViewsResponse viewResp = new ViewsResponse();
    viewResp.setId(901L);
    viewResp.setAssignedModels(List.of(mmResp));
    when(vsumViewMapper.toViewsResponse(view)).thenReturn(viewResp);

    VsumMetaModelResponse result = service.findVsumWithDetails(callerId, 78L);

    assertThat(result.getMetaModels()).containsExactly(mmResp);
    assertThat(result.getMetaModels())
        .extracting(MetaModelResponse::getName)
        .containsExactly("Project model name");
    assertThat(result.getMetaModelsRelation()).containsExactly(relResp);
    assertThat(result.getViews()).containsExactly(viewResp);
    assertThat(result.getViews().get(0).getAssignedModels()).containsExactly(mmResp);
  }

  @Test
  void findVsumWithDetails_throwsNotFound_whenMissing() {
    Long callerId = CALLER_ID;

    User user = new User();
    user.setId(callerId);

    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findVsumWithDetails(callerId, 1L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);

    verify(userRepository).findByIdAndRemovedAtIsNull(callerId);
    verify(vsumRepository).findByIdAndRemovedAtIsNull(1L);
  }

  @Test
  void findVsumWithDetails_returnsOwnerRole_whenCallerIsOwner() {
    assertThat(findVsumWithDetailsAsCallerWithRoles(VsumRole.OWNER).getRole())
        .isEqualTo(VsumRole.OWNER);
  }

  @Test
  void findVsumWithDetails_returnsMemberRole_whenCallerIsMember() {
    assertThat(findVsumWithDetailsAsCallerWithRoles(VsumRole.MEMBER).getRole())
        .isEqualTo(VsumRole.MEMBER);
  }

  @Test
  void findVsumWithDetails_returnsViewerRole_whenCallerIsViewer() {
    assertThat(findVsumWithDetailsAsCallerWithRoles(VsumRole.VIEWER).getRole())
        .isEqualTo(VsumRole.VIEWER);
  }

  @Test
  void findVsumWithDetails_returnsTheCallersUserId_withTheRole() {
    VsumMetaModelResponse result = findVsumWithDetailsAsCallerWithRoles(VsumRole.MEMBER);

    assertThat(result.getUserId()).isEqualTo(CALLER_ID);
    assertThat(result.getRole()).isEqualTo(VsumRole.MEMBER);
  }

  @ParameterizedTest
  @CsvSource({
    "VIEWER, MEMBER, MEMBER",
    "MEMBER, VIEWER, MEMBER",
    "MEMBER, OWNER, OWNER",
    "OWNER, MEMBER, OWNER",
    "VIEWER, OWNER, OWNER",
    "OWNER, VIEWER, OWNER"
  })
  void findVsumWithDetails_returnsTheMostPrivilegedRole_whenCallerHasTwoMemberships(
      VsumRole first, VsumRole second, VsumRole expected) {
    assertThat(findVsumWithDetailsAsCallerWithRoles(first, second).getRole()).isEqualTo(expected);
  }

  @Test
  void findVsumWithDetails_throwsAccessDenied_whenCallerIsNotProjectUser() {
    User caller = new User();
    caller.setId(1L);

    User owner = new User();
    owner.setId(2L);
    owner.setEmail("owner@ex.com");

    Vsum vsum = new Vsum();
    vsum.setId(80L);

    VsumUser ownerVsumUser = new VsumUser();
    ownerVsumUser.setUser(owner);
    ownerVsumUser.setVsum(vsum);
    ownerVsumUser.setRole(VsumRole.OWNER);
    vsum.setVsumUsers(Set.of(ownerVsumUser));

    Long callerId = 1L;
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(caller));
    when(vsumRepository.findByIdAndRemovedAtIsNull(80L)).thenReturn(Optional.of(vsum));

    assertThatThrownBy(() -> service.findVsumWithDetails(callerId, 80L))
        .isInstanceOf(AccessDeniedException.class);

    verifyNoInteractions(vsumMapper, vsumViewRepository);
  }

  /**
   * Fetches the details of a VSUM in which the caller has one membership per given role. The VSUM
   * lists the memberships in the given order.
   */
  private VsumMetaModelResponse findVsumWithDetailsAsCallerWithRoles(VsumRole... roles) {

    User user = new User();
    user.setId(CALLER_ID);

    Vsum vsum = new Vsum();
    vsum.setId(79L);

    Set<VsumUser> vsumUsers = new LinkedHashSet<>();
    for (VsumRole role : roles) {
      vsumUsers.add(vsumUser(vsum, user, role));
    }
    vsum.setVsumUsers(vsumUsers);

    Long callerId = CALLER_ID;
    when(userRepository.findByIdAndRemovedAtIsNull(callerId)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(79L)).thenReturn(Optional.of(vsum));
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(new VsumMetaModelResponse());

    return service.findVsumWithDetails(callerId, 79L);
  }

  @Test
  void findAllByUser_mapsList() {
    Vsum a = new Vsum();
    a.setId(1L);

    VsumUser x = new VsumUser();
    x.setId(1L);
    x.setVsum(a);
    x.setRole(VsumRole.OWNER);

    Vsum b = new Vsum();
    b.setId(2L);

    VsumUser y = new VsumUser();
    y.setId(1L);
    y.setVsum(b);
    y.setRole(VsumRole.MEMBER);

    Long callerId = CALLER_ID;
    when(vsumUserRepository.findAllByUser_IdAndVsum_RemovedAtIsNull(callerId, Pageable.ofSize(1)))
        .thenReturn(List.of(x, y));

    VsumResponse ra = new VsumResponse();
    ra.setId(1L);
    ra.setRole(VsumRole.OWNER);
    VsumResponse rb = new VsumResponse();
    rb.setId(2L);
    rb.setRole(VsumRole.MEMBER);

    when(vsumMapper.toVsumResponse(any(Vsum.class)))
        .thenAnswer(
            inv -> {
              Vsum v = inv.getArgument(0);
              VsumResponse dto = new VsumResponse();
              dto.setId(v.getId());
              return dto;
            });

    List<VsumResponse> result = service.findAllByUser(callerId, null, Pageable.ofSize(1));

    assertThat(result).extracting(VsumResponse::getId).containsExactly(1L, 2L);
    assertThat(result)
        .extracting(VsumResponse::getRole)
        .containsExactly(VsumRole.OWNER, VsumRole.MEMBER);
  }

  @Test
  void update_throwsNotFound_whenNotOwnedOrMissing() {
    Long callerId = CALLER_ID;
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            7L, callerId))
        .thenReturn(Optional.empty());

    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();

    assertThatThrownBy(() -> service.update(callerId, 7L, put))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);

    verifyNoInteractions(vsumSyncService, vsumMetaModelRepository, vsumHistoryService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void update_delegatesTheSyncToVsumSyncService_withHistory() {
    Long callerId = CALLER_ID;
    Vsum vsum = new Vsum();
    vsum.setId(1L);
    User member = new User();
    member.setId(callerId);
    VsumUser vsumUser = vsumUser(vsum, member);
    vsumUser.setRole(VsumRole.MEMBER);
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            1L, callerId))
        .thenReturn(Optional.of(vsumUser));
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();
    when(vsumSyncService.applySyncChanges(vsum, member, put, true)).thenReturn(vsum);

    Vsum result = service.update(callerId, 1L, put);

    assertThat(result).isSameAs(vsum);
    verify(applicationEventPublisher).publishEvent(new VsumChangedByUserEvent(1L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  @Test
  void update_throwsAccessDenied_whenViewer() {
    Long callerId = CALLER_ID;
    givenVsumMember(callerId, new Vsum(), VsumRole.VIEWER);
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();

    assertThatThrownBy(() -> service.update(callerId, 1L, put))
        .isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(vsumSyncService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void findAllRemoved_returnsMappedResponses_forRemovedVsums() {
    Pageable pageable = PageRequest.of(0, 50, Sort.by("id").descending());

    Vsum vsum1 = Vsum.builder().id(1L).name("First").build();
    Vsum vsum2 = Vsum.builder().id(2L).name("Second").build();

    VsumUser u1 = VsumUser.builder().vsum(vsum1).build();
    VsumUser u2 = VsumUser.builder().vsum(vsum2).build();

    Long callerId = CALLER_ID;
    when(vsumUserRepository.findAllByUser_IdAndVsum_RemovedAtIsNotNull(callerId, pageable))
        .thenReturn(List.of(u1, u2));

    when(vsumMapper.toVsumResponse(any(Vsum.class)))
        .thenAnswer(
            inv -> {
              Vsum v = inv.getArgument(0);
              VsumResponse resp = new VsumResponse();
              resp.setId(v.getId());
              return resp;
            });

    List<VsumResponse> result = service.findAllRemoved(callerId, pageable);

    assertThat(result).hasSize(2);
    verify(vsumUserRepository, times(1))
        .findAllByUser_IdAndVsum_RemovedAtIsNotNull(callerId, pageable);
    verify(vsumMapper, times(2)).toVsumResponse(any(Vsum.class));
  }

  @Test
  void recovery_clearsRemovedAtAndSaves_whenOwned() {
    Vsum entity = new Vsum();
    entity.setId(42L);
    entity.setRemovedAt(Instant.now());
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(
            42L, callerId))
        .thenReturn(Optional.of(entity));
    when(vsumRepository.save(any(Vsum.class))).thenAnswer(inv -> inv.getArgument(0));

    service.recovery(callerId, 42L);

    assertThat(entity.getRemovedAt()).isNull();
    verify(vsumRepository).save(entity);
  }

  @Test
  void recovery_throwsNotFound_whenMissing() {
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(
            99L, callerId))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.recovery(callerId, 99L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);

    verify(vsumRepository, never()).save(any(Vsum.class));
  }

  @Test
  void deletePermanently_deletesTheProjectDataAndPublishesTheRemoval_whenOwnedAndInTrash() {
    Vsum entity = new Vsum();
    entity.setId(42L);
    entity.setRemovedAt(Instant.now());
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(
            42L, callerId))
        .thenReturn(Optional.of(entity));

    service.deletePermanently(callerId, 42L);

    verify(vsumCleanupService).deleteProjectData(entity);
    verify(applicationEventPublisher).publishEvent(new VsumRemovedEvent(42L));
    verifyNoMoreInteractions(applicationEventPublisher);
  }

  @Test
  void deletePermanently_throwsNotFound_whenNotOwnedOrNotInTrash() {
    Long callerId = CALLER_ID;
    when(vsumRepository.findByIdAndUser_IdAndUser_RemovedAtIsNullAndRemovedAtIsNotNull(
            99L, callerId))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.deletePermanently(callerId, 99L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);

    verifyNoInteractions(vsumCleanupService, applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcore_requestsValidationOnlyAfterTheCommit() {
    givenEditableMetaModel();
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.updateMetaModelEcore(EDITOR_ID, 1L, 10L, "<edited/>");
          verifyNoInteractions(vsumValidationService);
        });

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void updateMetaModelEcore_doesNotRequestValidation_whenTheTransactionRollsBack() {
    givenEditableMetaModel();
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.updateMetaModelEcore(EDITOR_ID, 1L, 10L, "<edited/>");
          status.setRollbackOnly();
        });

    verifyNoInteractions(vsumValidationService);
  }

  @Test
  void updateMetaModelEcore_doesNotRequestValidation_whenTheUpdateFails() {
    MetaModel projectMetaModel = givenEditableMetaModel();
    doThrow(new SetupServiceException("genmodel"))
        .when(metaModelService)
        .updateProjectEcore(projectMetaModel, "<edited/>".getBytes(StandardCharsets.UTF_8));
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status -> service.updateMetaModelEcore(EDITOR_ID, 1L, 10L, "<edited/>")))
        .isInstanceOf(SetupServiceException.class);

    verifyNoInteractions(vsumValidationService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcore_doesNotRequestValidation_withoutATransaction() {
    givenEditableMetaModel();

    service.updateMetaModelEcore(EDITOR_ID, 1L, 10L, "<edited/>");

    verifyNoInteractions(vsumValidationService);
  }

  @Test
  void updateMetaModelEcore_keepsTheCommittedSave_whenRequestingValidationFails() {
    givenEditableMetaModel();
    doThrow(new IllegalStateException("executor gone"))
        .when(vsumValidationService)
        .requestValidation(1L);
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> service.updateMetaModelEcore(EDITOR_ID, 1L, 10L, "<edited/>"));

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void updateMetaModelName_requestsValidationAfterTheCommit_whenTheNameChanged() {
    Vsum vsum = new Vsum();
    givenVsumMember(EDITOR_ID, vsum, VsumRole.OWNER);
    VsumMetaModel vsumMetaModel = vsumMetaModel(vsum, clonedMetaModel(101L, 10L));
    vsumMetaModel.setName("Old");
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel));
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> service.updateMetaModelName(EDITOR_ID, 1L, 10L, "New"));

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void updateMetaModelName_doesNotRequestValidation_whenTheNameIsUnchanged() {
    Vsum vsum = new Vsum();
    givenVsumMember(EDITOR_ID, vsum, VsumRole.MEMBER);
    VsumMetaModel vsumMetaModel = vsumMetaModel(vsum, clonedMetaModel(101L, 10L));
    vsumMetaModel.setName("Same");
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel));
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> service.updateMetaModelName(EDITOR_ID, 1L, 10L, "Same"));

    verifyNoInteractions(vsumValidationService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void update_requestsValidationAfterTheCommitOfTheSyncChanges() {
    Vsum vsum = new Vsum();
    vsum.setId(1L);
    User member = new User();
    VsumUser vsumUser = vsumUser(vsum, member);
    vsumUser.setRole(VsumRole.MEMBER);
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            1L, EDITOR_ID))
        .thenReturn(Optional.of(vsumUser));
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();
    when(vsumSyncService.applySyncChanges(vsum, member, put, true)).thenReturn(vsum);
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.update(EDITOR_ID, 1L, put);
          verifyNoInteractions(vsumValidationService);
        });

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void update_doesNotRequestValidation_whenTheSyncTransactionRollsBack() {
    Vsum vsum = new Vsum();
    User member = new User();
    VsumUser vsumUser = vsumUser(vsum, member);
    vsumUser.setRole(VsumRole.MEMBER);
    when(vsumUserRepository.findByVsum_IdAndUser_IdAndUser_RemovedAtIsNullAndVsum_RemovedAtIsNull(
            1L, EDITOR_ID))
        .thenReturn(Optional.of(vsumUser));
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();
    when(vsumSyncService.applySyncChanges(vsum, member, put, true)).thenReturn(vsum);
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.update(EDITOR_ID, 1L, put);
          status.setRollbackOnly();
        });

    verifyNoInteractions(vsumValidationService);
  }

  @Test
  void findVsumWithDetailsForService_returnsTheDetails_withoutMembershipCheckAndRole() {
    Vsum vsum = new Vsum();
    vsum.setId(79L);
    when(vsumRepository.findByIdAndRemovedAtIsNull(79L)).thenReturn(Optional.of(vsum));
    VsumMetaModelResponse base = new VsumMetaModelResponse();
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(base);

    VsumMetaModelResponse result = service.findVsumWithDetailsForService(79L);

    assertThat(result).isSameAs(base);
    assertThat(result.getRole()).isNull();
    assertThat(result.getUserId()).isNull();
    assertThat(result.getMetaModels()).isNotNull().isEmpty();
    assertThat(result.getMetaModelsRelation()).isNotNull().isEmpty();
    assertThat(result.getViews()).isNotNull().isEmpty();
    verifyNoInteractions(userRepository, vsumUserRepository);
  }

  @Test
  void findVsumWithDetailsForService_listsRemovedMetaModelsAndRelations() {
    Vsum vsum = new Vsum();
    vsum.setId(79L);
    when(vsumRepository.findByIdAndRemovedAtIsNull(79L)).thenReturn(Optional.of(vsum));
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(new VsumMetaModelResponse());
    MetaModel copy = MetaModel.builder().id(100L).name("library name").build();
    VsumMetaModel removed =
        VsumMetaModel.builder().vsum(vsum).metaModel(copy).name("project name").build();
    when(vsumMetaModelRepository.findRemovedByVsumId(79L)).thenReturn(List.of(removed));
    MetaModelResponse copyResponse = new MetaModelResponse();
    when(metaModelMapper.toMetaModelResponse(copy)).thenReturn(copyResponse);
    MetaModelRelation removedRelation = MetaModelRelation.builder().id(5L).build();
    when(metaModelRelationRepository.findRemovedByVsumId(79L)).thenReturn(List.of(removedRelation));
    MetaModelRelationResponse relationResponse = new MetaModelRelationResponse();
    when(metaModelRelationMapper.toMetaModelRelationResponse(
            removedRelation, lowCodeReactionRequestMapper))
        .thenReturn(relationResponse);

    VsumMetaModelResponse result = service.findVsumWithDetailsForService(79L);

    assertThat(result.getRemovedMetaModels()).containsExactly(copyResponse);
    assertThat(copyResponse.getName()).isEqualTo("project name");
    assertThat(result.getRemovedMetaModelsRelation()).containsExactly(relationResponse);
  }

  @Test
  void findVsumWithDetails_doesNotListRemovedMetaModels() {
    User user = new User();
    user.setId(7L);
    Vsum vsum = new Vsum();
    vsum.setId(79L);
    VsumUser member = vsumUser(vsum, user);
    member.setRole(VsumRole.MEMBER);
    vsum.setVsumUsers(java.util.Set.of(member));
    when(userRepository.findByIdAndRemovedAtIsNull(7L)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(79L)).thenReturn(Optional.of(vsum));
    when(vsumMapper.toVsumMetaModelResponse(vsum)).thenReturn(new VsumMetaModelResponse());

    VsumMetaModelResponse result = service.findVsumWithDetails(7L, 79L);

    assertThat(result.getRemovedMetaModels()).isNull();
    assertThat(result.getRemovedMetaModelsRelation()).isNull();
    verifyNoInteractions(metaModelRelationRepository);
  }

  @Test
  void findVsumWithDetailsForService_throwsNotFound_whenMissingOrRemoved() {
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findVsumWithDetailsForService(1L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
  }

  @Test
  void findMembersForService_returnsTheUserIdAndRoleOfEveryActiveUser() {
    Vsum vsum = new Vsum();
    vsum.setId(79L);
    User owner = new User();
    owner.setId(7L);
    owner.setEmail("owner@ex.com");
    User viewer = new User();
    viewer.setId(12L);
    viewer.setEmail("viewer@ex.com");
    VsumUser ownerVsumUser = vsumUser(vsum, owner);
    ownerVsumUser.setRole(VsumRole.OWNER);
    VsumUser viewerVsumUser = vsumUser(vsum, viewer);
    viewerVsumUser.setRole(VsumRole.VIEWER);
    when(vsumRepository.existsByIdAndRemovedAtIsNull(79L)).thenReturn(true);
    when(vsumUserRepository.findAllByVsum_IdAndUser_RemovedAtIsNull(79L))
        .thenReturn(List.of(ownerVsumUser, viewerVsumUser));

    List<VsumMemberAccessResponse> result = service.findMembersForService(79L);

    assertThat(result)
        .extracting(VsumMemberAccessResponse::getUserId, VsumMemberAccessResponse::getRole)
        .containsExactly(tuple(7L, VsumRole.OWNER), tuple(12L, VsumRole.VIEWER));
    verify(vsumRepository, never()).findByIdAndRemovedAtIsNull(any());
  }

  @Test
  void findMembersForService_listsEveryUserOnce_withTheMostPrivilegedOfTheirRoles() {
    Vsum vsum = new Vsum();
    vsum.setId(79L);
    User owner = new User();
    owner.setId(7L);
    User member = new User();
    member.setId(9L);
    User otherMember = new User();
    otherMember.setId(12L);
    when(vsumRepository.existsByIdAndRemovedAtIsNull(79L)).thenReturn(true);
    when(vsumUserRepository.findAllByVsum_IdAndUser_RemovedAtIsNull(79L))
        .thenReturn(
            List.of(
                vsumUser(vsum, member, VsumRole.VIEWER),
                vsumUser(vsum, owner, VsumRole.OWNER),
                vsumUser(vsum, otherMember, VsumRole.MEMBER),
                vsumUser(vsum, member, VsumRole.MEMBER),
                vsumUser(vsum, otherMember, VsumRole.VIEWER),
                vsumUser(vsum, owner, VsumRole.MEMBER)));

    List<VsumMemberAccessResponse> result = service.findMembersForService(79L);

    assertThat(result)
        .extracting(VsumMemberAccessResponse::getUserId, VsumMemberAccessResponse::getRole)
        .containsExactly(
            tuple(9L, VsumRole.MEMBER), tuple(7L, VsumRole.OWNER), tuple(12L, VsumRole.MEMBER));
  }

  @Test
  void findMembersForService_throwsNotFound_withoutListingMembers_whenMissingOrRemoved() {
    when(vsumRepository.existsByIdAndRemovedAtIsNull(1L)).thenReturn(false);

    assertThatThrownBy(() -> service.findMembersForService(1L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
    verifyNoInteractions(vsumUserRepository);
  }

  @Test
  void updateForService_syncsAsTheOwner_andPassesTheWritebackSnapshotAsBeforeChange() {
    User owner = new User();
    owner.setEmail("owner@ex.com");
    Vsum vsum = new Vsum();
    vsum.setId(1L);
    vsum.setUser(owner);
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.of(vsum));
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();
    ArgumentCaptor<Runnable> beforeChange = ArgumentCaptor.forClass(Runnable.class);
    when(vsumSyncService.applySyncChanges(
            eq(vsum),
            eq(owner),
            eq(put),
            beforeChange.capture(),
            eq(ReactionFileAccess.UPLOADED_BY_EDITORS)))
        .thenReturn(vsum);

    Vsum result = service.updateForService(1L, put);

    assertThat(result).isSameAs(vsum);
    verifyNoInteractions(vsumHistoryService);
    beforeChange.getValue().run();
    verify(vsumHistoryService).createBeforeCollaborationWriteback(vsum);
    verifyNoMoreInteractions(vsumHistoryService);
    verifyNoInteractions(vsumUserRepository);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateForService_throwsNotFound_whenMissingOrRemoved() {
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.empty());
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();

    assertThatThrownBy(() -> service.updateForService(1L, put))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
    verifyNoInteractions(vsumHistoryService);
    verifyNoInteractions(vsumSyncService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateForService_requestsValidationAfterTheCommit() {
    Vsum vsum = new Vsum();
    vsum.setUser(new User());
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.of(vsum));
    VsumSyncChangesPutRequest put = new VsumSyncChangesPutRequest();
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.updateForService(1L, put);
          verifyNoInteractions(vsumValidationService);
        });

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void findMetaModelEcoreForService_returnsTheCopysEcore_withoutMembershipCheckOrChanges() {
    MetaModel projectMetaModel = givenServiceMetaModel();
    FileStorage ecoreFile = new FileStorage();
    ecoreFile.setData("<ecore:EPackage name=\"café\"/>".getBytes(StandardCharsets.UTF_8));
    projectMetaModel.setEcoreFile(ecoreFile);

    assertThat(service.findMetaModelEcoreForService(1L, 10L))
        .isEqualTo("<ecore:EPackage name=\"café\"/>");
    verifyNoInteractions(vsumUserRepository);
    verifyNoInteractions(metaModelService);
    verifyNoInteractions(applicationEventPublisher);
    verifyNoInteractions(vsumValidationService);
  }

  @Test
  void findMetaModelEcoreForService_returnsEmpty_whenTheCopyHasNoEcore() {
    MetaModel projectMetaModel = givenServiceMetaModel();

    assertThat(service.findMetaModelEcoreForService(1L, 10L)).isEmpty();

    projectMetaModel.setEcoreFile(new FileStorage());
    assertThat(service.findMetaModelEcoreForService(1L, 10L)).isEmpty();
  }

  @Test
  void findMetaModelEcoreForService_throwsNotFound_whenTheVsumIsMissingOrRemoved() {
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findMetaModelEcoreForService(1L, 10L))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
    verifyNoInteractions(vsumMetaModelRepository);
  }

  @Test
  void findMetaModelEcoreForService_throwsNotFound_whenTheMetaModelIsNotInTheVsum() {
    Vsum vsum = new Vsum();
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.of(vsum));
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.findMetaModelEcoreForService(1L, 10L))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void updateMetaModelEcoreForService_savesWithoutMembershipCheckGenModelOrEvent() {
    MetaModel projectMetaModel = givenServiceMetaModel();
    byte[] content = "<edited/>".getBytes(StandardCharsets.UTF_8);
    when(metaModelService.updateProjectEcore(projectMetaModel, content)).thenReturn(true);

    service.updateMetaModelEcoreForService(1L, 10L, "<edited/>");

    verify(metaModelService).updateProjectEcore(projectMetaModel, content);
    verifyNoMoreInteractions(metaModelService);
    verifyNoInteractions(vsumUserRepository);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcoreForService_requestsValidationOnlyAfterTheCommit() {
    MetaModel projectMetaModel = givenServiceMetaModel();
    when(metaModelService.updateProjectEcore(
            projectMetaModel, "<edited/>".getBytes(StandardCharsets.UTF_8)))
        .thenReturn(true);
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> {
          service.updateMetaModelEcoreForService(1L, 10L, "<edited/>");
          verifyNoInteractions(vsumValidationService);
        });

    verify(vsumValidationService).requestValidation(1L);
  }

  @Test
  void updateMetaModelEcoreForService_doesNotRequestValidation_whenTheContentIsUnchanged() {
    MetaModel projectMetaModel = givenServiceMetaModel();
    when(metaModelService.updateProjectEcore(
            projectMetaModel, "<same/>".getBytes(StandardCharsets.UTF_8)))
        .thenReturn(false);
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    transaction.executeWithoutResult(
        status -> service.updateMetaModelEcoreForService(1L, 10L, "<same/>"));

    verifyNoInteractions(vsumValidationService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcoreForService_throwsNotFound_whenTheVsumIsMissingOrRemoved() {
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.updateMetaModelEcoreForService(1L, 10L, "<edited/>"))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(VSUM_ID_NOT_FOUND_ERROR);
    verifyNoInteractions(metaModelService);
    verifyNoInteractions(vsumUserRepository);
  }

  @Test
  void updateMetaModelEcoreForService_throwsNotFound_whenTheMetaModelIsNotInTheVsum() {
    Vsum vsum = new Vsum();
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.of(vsum));
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.updateMetaModelEcoreForService(1L, 10L, "<edited/>"))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(metaModelService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not xml", "<unclosed>", "<a></b>", "<a/><b/>"})
  void updateMetaModelEcoreForService_savesNothing_whenTheEcoreIsNotWellFormed(String ecore) {
    givenServiceMetaModel();
    TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status -> service.updateMetaModelEcoreForService(1L, 10L, ecore)))
        .isInstanceOf(InvalidEcoreException.class)
        .hasMessage(InvalidEcoreException.MESSAGE);
    verifyNoInteractions(metaModelService);
    verifyNoInteractions(vsumValidationService);
    verifyNoInteractions(applicationEventPublisher);
  }

  @Test
  void updateMetaModelEcoreForService_rejectsDoctypeDeclarations() {
    givenServiceMetaModel();
    String ecore = "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><a>&x;</a>";

    assertThatThrownBy(() -> service.updateMetaModelEcoreForService(1L, 10L, ecore))
        .isInstanceOf(InvalidEcoreException.class);
    verifyNoInteractions(metaModelService);
  }

  private MetaModel givenServiceMetaModel() {
    Vsum vsum = new Vsum();
    when(vsumRepository.findByIdAndRemovedAtIsNull(1L)).thenReturn(Optional.of(vsum));
    MetaModel projectMetaModel = clonedMetaModel(101L, 10L);
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel(vsum, projectMetaModel)));
    return projectMetaModel;
  }

  private MetaModel givenEditableMetaModel() {
    Vsum vsum = new Vsum();
    givenVsumMember(EDITOR_ID, vsum, VsumRole.MEMBER);
    MetaModel projectMetaModel = clonedMetaModel(101L, 10L);
    when(vsumMetaModelRepository.findByVsumAndMetaModel_Source_Id(vsum, 10L))
        .thenReturn(Optional.of(vsumMetaModel(vsum, projectMetaModel)));
    return projectMetaModel;
  }

  private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
      // no real resource to begin; only the synchronization callbacks are under test
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
      // nothing to commit; only the synchronization callbacks are under test
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
      // nothing to roll back; only the synchronization callbacks are under test
    }
  }
}
