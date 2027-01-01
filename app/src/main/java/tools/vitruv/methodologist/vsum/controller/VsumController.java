package tools.vitruv.methodologist.vsum.controller;

import static tools.vitruv.methodologist.messages.Message.VSUM_CREATED_SUCCESSFULLY;
import static tools.vitruv.methodologist.messages.Message.VSUM_DELETED_PERMANENTLY_SUCCESSFULLY;
import static tools.vitruv.methodologist.messages.Message.VSUM_RECOVERY_WAS_SUCCESSFULLY;
import static tools.vitruv.methodologist.messages.Message.VSUM_REMOVED_SUCCESSFULLY;
import static tools.vitruv.methodologist.messages.Message.VSUM_UPDATED_SUCCESSFULLY;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.vitruv.methodologist.ResponseTemplateDto;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelEcorePutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelGroupsPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelNamePutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumSyncChangesPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumMetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumResponse;
import tools.vitruv.methodologist.vsum.service.VsumService;

/**
 * REST controller for managing VSUM (Virtual Single Underlying Model) resources. Provides endpoints
 * for CRUD operations on VSUMs.
 */
@RestController
@RequestMapping("/api/")
@Validated
public class VsumController {
  private final VsumService vsumService;

  /**
   * Constructs a new VSUM controller with the required service dependencies.
   *
   * @param vsumService the service component for VSUM operations
   */
  public VsumController(VsumService vsumService) {
    this.vsumService = vsumService;
  }

  /**
   * Creates a new VSUM resource.
   *
   * @param authentication the Keycloak authentication object for the current user
   * @param vsumPostRequest the request containing VSUM creation data
   * @return response indicating successful VSUM creation
   */
  @PostMapping("/v1/vsums")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> create(
      KeycloakAuthentication authentication, @Valid @RequestBody VsumPostRequest vsumPostRequest) {
    Long callerId = authentication.getUserId();
    vsumService.create(callerId, vsumPostRequest);
    return ResponseTemplateDto.<Void>builder().message(VSUM_CREATED_SUCCESSFULLY).build();
  }

  /**
   * Retrieves a VSUM by its ID.
   *
   * @param authentication the Keycloak authentication object for the current user
   * @param id the ID of the VSUM to retrieve
   * @return response containing the requested VSUM data
   */
  @GetMapping("/v1/vsums/{id}")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<VsumResponse> findById(
      KeycloakAuthentication authentication, @PathVariable Long id) {
    Long callerId = authentication.getUserId();
    return ResponseTemplateDto.<VsumResponse>builder()
        .data(vsumService.findById(callerId, id))
        .build();
  }

  /**
   * Updates an existing VSUM resource with the provided data.
   *
   * @param authentication the Keycloak authentication for the current user
   * @param id the ID of the VSUM to update
   * @param vsumPutRequest the request containing updated VSUM fields
   * @return response containing the updated VSUM and a success message
   */
  @PutMapping("/v1/vsums/{id}")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<VsumResponse> update(
      KeycloakAuthentication authentication,
      @PathVariable Long id,
      @Valid @RequestBody VsumPutRequest vsumPutRequest) {
    Long callerId = authentication.getUserId();
    VsumResponse vsumResponse = vsumService.update(callerId, id, vsumPutRequest);
    return ResponseTemplateDto.<VsumResponse>builder()
        .data(vsumResponse)
        .message(VSUM_UPDATED_SUCCESSFULLY)
        .build();
  }

  /**
   * Updates an existing VSUM resource.
   *
   * @param authentication the Keycloak authentication object for the current user
   * @param id the ID of the VSUM to update
   * @param vsumSyncChangesPutRequest the request containing VSUM update data
   * @return response indicating successful VSUM update
   */
  @PutMapping("/v1/vsums/{id}/sync-changes")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> update(
      KeycloakAuthentication authentication,
      @PathVariable Long id,
      @Valid @RequestBody VsumSyncChangesPutRequest vsumSyncChangesPutRequest) {
    Long callerId = authentication.getUserId();
    vsumService.update(callerId, id, vsumSyncChangesPutRequest);
    return ResponseTemplateDto.<Void>builder().message(VSUM_UPDATED_SUCCESSFULLY).build();
  }

  /**
   * Renames a meta model within a VSUM without changing the name of its model-library entry.
   *
   * @param authentication the authenticated VSUM member
   * @param vsumId the VSUM containing the meta model
   * @param metaModelId the source meta-model ID from the model library
   * @param request the project-specific name to assign
   * @return a response indicating the project was updated
   */
  @PutMapping("/v1/vsums/{vsumId}/meta-models/{metaModelId}/name")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> updateMetaModelName(
      KeycloakAuthentication authentication,
      @PathVariable Long vsumId,
      @PathVariable Long metaModelId,
      @Valid @RequestBody VsumMetaModelNamePutRequest request) {
    Long callerId = authentication.getUserId();
    vsumService.updateMetaModelName(callerId, vsumId, metaModelId, request.name());
    return ResponseTemplateDto.<Void>builder().message(VSUM_UPDATED_SUCCESSFULLY).build();
  }

  /**
   * Replaces the meta-model groups of a VSUM's canvas, which are stored in its layout. The canvas
   * calls this whenever the user changes a group, so groups don't wait for the next save.
   *
   * @param authentication the authenticated VSUM member
   * @param id the VSUM whose groups are replaced
   * @param request all groups of the canvas
   * @return a response indicating the project was updated
   */
  @PutMapping("/v1/vsums/{id}/meta-model-groups")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> updateMetaModelGroups(
      KeycloakAuthentication authentication,
      @PathVariable Long id,
      @Valid @RequestBody VsumMetaModelGroupsPutRequest request) {
    vsumService.updateMetaModelGroups(authentication.getUserId(), id, request.metaModelGroups());
    return ResponseTemplateDto.<Void>builder().message(VSUM_UPDATED_SUCCESSFULLY).build();
  }

  /**
   * Replaces the Ecore content of a meta model within a VSUM. Only the project's own copy is
   * changed; the model-library entry stays untouched.
   *
   * @param authentication the authenticated VSUM member
   * @param vsumId the VSUM containing the meta model
   * @param metaModelId the source meta-model ID from the model library
   * @param request the new Ecore content
   * @return a response indicating the project was updated
   */
  @PutMapping("/v1/vsums/{vsumId}/meta-models/{metaModelId}/ecore")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> updateMetaModelEcore(
      KeycloakAuthentication authentication,
      @PathVariable Long vsumId,
      @PathVariable Long metaModelId,
      @Valid @RequestBody VsumMetaModelEcorePutRequest request) {
    Long callerId = authentication.getUserId();
    vsumService.updateMetaModelEcore(callerId, vsumId, metaModelId, request.ecore());
    return ResponseTemplateDto.<Void>builder().message(VSUM_UPDATED_SUCCESSFULLY).build();
  }

  /**
   * Removes a VSUM resource.
   *
   * @param authentication the Keycloak authentication object for the current user
   * @param id the ID of the VSUM to remove
   * @return response indicating successful VSUM removal
   */
  @DeleteMapping("/v1/vsums/{id}")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> remove(
      KeycloakAuthentication authentication, @PathVariable Long id) {
    Long callerId = authentication.getUserId();
    vsumService.remove(callerId, id);
    return ResponseTemplateDto.<Void>builder().message(VSUM_REMOVED_SUCCESSFULLY).build();
  }

  /**
   * Permanently deletes a VSUM that is in the trash. The VSUM must be owned by the authenticated
   * user and already removed; this cannot be undone.
   *
   * @param authentication the Keycloak authentication object for the current user
   * @param id the ID of the trashed VSUM to delete permanently
   * @return response indicating the VSUM was deleted permanently
   * @throws tools.vitruv.methodologist.exception.NotFoundException if no matching trashed VSUM is
   *     found
   */
  @DeleteMapping("/v1/vsums/{id}/permanent")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> deletePermanently(
      KeycloakAuthentication authentication, @PathVariable Long id) {
    Long callerId = authentication.getUserId();
    vsumService.deletePermanently(callerId, id);
    return ResponseTemplateDto.<Void>builder()
        .message(VSUM_DELETED_PERMANENTLY_SUCCESSFULLY)
        .build();
  }

  /**
   * Retrieves all {@link tools.vitruv.methodologist.vsum.model.Vsum} records that belong to the
   * currently authenticated user.
   *
   * <p>The caller's ID is taken from the provided {@link KeycloakAuthentication} token and used to
   * query associated VSUMs.
   *
   * @param authentication the Keycloak authentication containing the caller's ID
   * @return a {@link ResponseTemplateDto} wrapping a list of {@link VsumResponse} objects
   */
  @GetMapping("/v1/vsums/find-all")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<List<VsumResponse>> findAllByUser(
      KeycloakAuthentication authentication,
      @RequestParam(required = false) String name,
      @RequestParam(defaultValue = "0") int pageNumber,
      @RequestParam(defaultValue = "50") int pageSize) {
    Long callerId = authentication.getUserId();
    Pageable pageable = PageRequest.of(pageNumber, pageSize, Sort.by("id").descending());
    return ResponseTemplateDto.<List<VsumResponse>>builder()
        .data(vsumService.findAllByUser(callerId, name, pageable))
        .build();
  }

  /**
   * Retrieves removed VSUMs owned by the authenticated user and returns them as a paginated list.
   *
   * <p>The caller's ID is taken from the provided {@link KeycloakAuthentication} token and used to
   * fetch VSUMs whose {@code removedAt} timestamp is not {@code null}.
   *
   * @param authentication the Keycloak authentication containing the caller's identity
   * @param pageNumber zero-based page index (default 0)
   * @param pageSize the size of the page to be returned (default 50)
   * @return a {@link ResponseTemplateDto} wrapping a {@code List<VsumResponse>} representing the
   *     user's removed VSUMs
   */
  @GetMapping("/v1/vsums/find-all-removed")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<List<VsumResponse>> findAllRemoved(
      KeycloakAuthentication authentication,
      @RequestParam(defaultValue = "0") int pageNumber,
      @RequestParam(defaultValue = "50") int pageSize) {
    Long callerId = authentication.getUserId();
    Pageable pageable = PageRequest.of(pageNumber, pageSize, Sort.by("id").descending());
    return ResponseTemplateDto.<List<VsumResponse>>builder()
        .data(vsumService.findAllRemoved(callerId, pageable))
        .build();
  }

  /**
   * Retrieves detailed information about a specific {@link
   * tools.vitruv.methodologist.vsum.model.Vsum} owned by the authenticated user. Includes the VSUM
   * metadata and its associated metamodels.
   *
   * <p>The VSUM is looked up by its identifier, ensuring it belongs to the user identified by the
   * provided {@link KeycloakAuthentication}.
   *
   * @param authentication the Keycloak authentication containing the caller's ID
   * @param id the identifier of the VSUM to retrieve
   * @return a {@link ResponseTemplateDto} wrapping the detailed {@link VsumMetaModelResponse}
   */
  @GetMapping("/v1/vsums/{id}/details")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<VsumMetaModelResponse> findVsumWithDetails(
      KeycloakAuthentication authentication, @PathVariable Long id) {
    Long callerId = authentication.getUserId();
    return ResponseTemplateDto.<VsumMetaModelResponse>builder()
        .data(vsumService.findVsumWithDetails(callerId, id))
        .build();
  }

  /**
   * Restores a previously removed {@link tools.vitruv.methodologist.vsum.model.Vsum} owned by the
   * authenticated user.
   *
   * @param authentication the Keycloak authentication containing the caller's identity
   * @param id the identifier of the VSUM to recover
   * @return a {@link tools.vitruv.methodologist.ResponseTemplateDto} with {@code Void} data and a
   *     success message indicating recovery (see {@code VSUM_RECOVERY_WAS_SUCCESSFULLY})
   * @throws tools.vitruv.methodologist.exception.NotFoundException if no matching removed VSUM is
   *     found
   */
  @PutMapping("/v1/vsums/{id}/recovery")
  @PreAuthorize("hasRole('user')")
  public ResponseTemplateDto<Void> recovery(
      KeycloakAuthentication authentication, @PathVariable Long id) {
    Long callerId = authentication.getUserId();
    vsumService.recovery(callerId, id);
    return ResponseTemplateDto.<Void>builder().message(VSUM_RECOVERY_WAS_SUCCESSFULLY).build();
  }
}
