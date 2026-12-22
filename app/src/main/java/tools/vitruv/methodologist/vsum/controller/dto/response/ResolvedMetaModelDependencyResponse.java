package tools.vitruv.methodologist.vsum.controller.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A library metamodel that another metamodel depends on. */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ResolvedMetaModelDependencyResponse {

  /** The library metamodel. */
  private MetaModelResponse metaModel;

  /**
   * Whether the VSUM given with the request already contains a copy of the metamodel, so it is
   * reused instead of being added again. Always {@code false} if no VSUM was given.
   */
  private boolean inVsum;
}
