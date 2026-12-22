package tools.vitruv.methodologist.vsum.controller.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request payload that replaces the meta-model groups of a VSUM's canvas. The groups are stored in
 * the VSUM layout under {@code metaModelGroups}; the backend does not interpret them further.
 *
 * @param metaModelGroups all groups of the canvas; an empty list removes every group
 */
public record VsumMetaModelGroupsPutRequest(
    @NotNull @Size(max = 200) List<@Valid @NotNull MetaModelGroup> metaModelGroups) {

  /**
   * One group of meta models that the canvas can show as a stacked card.
   *
   * @param id the group's ID, chosen by the client
   * @param primaryKey the key of the member whose name the group shows
   * @param memberKeys the keys of the meta models in the group
   * @param collapsed whether the group is shown as one stacked card
   */
  public record MetaModelGroup(
      @NotBlank @Size(max = 512) String id,
      @NotBlank @Size(max = 512) String primaryKey,
      @NotNull @Size(min = 2, max = 200) List<@NotBlank @Size(max = 512) String> memberKeys,
      boolean collapsed) {}
}
