package tools.vitruv.methodologist.vsum.controller.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import tools.vitruv.methodologist.vsum.VsumRole;

/**
 * Response DTO representing a VsumMetaModel and its associated metadata. Contains identifying
 * information, timestamps, the caller's ID and role in the VSUM, and the list of linked MetaModels,
 * MetaModel relations, and views.
 */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class VsumMetaModelResponse {
  private Long id;
  private String name;
  private Instant createdAt;
  private Instant updatedAt;
  private Instant removedAt;
  private List<MetaModelResponse> metaModels;
  private List<MetaModelRelationResponse> metaModelsRelation;
  private List<ViewsResponse> views;

  /**
   * Meta models removed from the VSUM that can still be restored, with their project-specific
   * names. Set only for the collaboration server ({@code GET /api/internal/v1/vsums/{id}/details}).
   */
  private List<MetaModelResponse> removedMetaModels;

  /**
   * Relations removed together with one of their meta models. Set only for the collaboration
   * server, like {@link #removedMetaModels}.
   */
  private List<MetaModelRelationResponse> removedMetaModelsRelation;

  private VsumRole role;

  /**
   * ID of the calling user, whose role is {@code role}. Set only by {@code GET
   * /api/v1/vsums/{id}/details}; the collaboration server identifies its connections by it.
   */
  private Long userId;

  private JsonNode layout;
}
