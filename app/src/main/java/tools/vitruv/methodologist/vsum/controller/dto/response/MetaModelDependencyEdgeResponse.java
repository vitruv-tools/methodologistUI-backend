package tools.vitruv.methodologist.vsum.controller.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A direct dependency between two library metamodels: an element of the source's Ecore file
 * references an element of the target's.
 */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class MetaModelDependencyEdgeResponse {

  /** Library ID of the metamodel whose Ecore file holds the reference. */
  private Long sourceId;

  /** Library ID of the referenced metamodel. */
  private Long targetId;
}
