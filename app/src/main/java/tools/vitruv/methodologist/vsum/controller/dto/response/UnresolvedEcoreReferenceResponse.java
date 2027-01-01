package tools.vitruv.methodologist.vsum.controller.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A reference of an Ecore file to another document that no metamodel of the model library matches,
 * so the dependency has to be added to the library or the VSUM by hand.
 */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class UnresolvedEcoreReferenceResponse {

  /** Library ID of the metamodel whose Ecore file holds the reference. */
  private Long metaModelId;

  /**
   * The referenced location as written in the Ecore file, e.g. {@code
   * platform:/plugin/de.uka.ipd.sdq.units/model/Units.ecore} or a namespace URI.
   */
  private String reference;
}
