package tools.vitruv.methodologist.vsum.controller.dto.response;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * The metamodels of the model library that a library metamodel depends on through the references of
 * its Ecore file, resolved transitively.
 *
 * <p>Returned by {@code GET /api/v1/meta-models/{id}/dependencies}. The UI adds the listed
 * metamodels that are not yet part of the VSUM together with the requested one, and shows {@link
 * #dependencies} as {@code <<depends on>>} edges.
 */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class MetaModelDependencyResponse {

  /** ID of the library metamodel whose dependencies were resolved. */
  private Long metaModelId;

  /**
   * The library metamodels it depends on, directly or transitively, nearest first. The requested
   * metamodel itself is not listed.
   */
  private List<ResolvedMetaModelDependencyResponse> metaModels;

  /** The direct dependencies between the requested metamodel and the listed ones, by library ID. */
  private List<MetaModelDependencyEdgeResponse> dependencies;

  /** References of the Ecore files that no library metamodel matches. */
  private List<UnresolvedEcoreReferenceResponse> unresolvedReferences;
}
