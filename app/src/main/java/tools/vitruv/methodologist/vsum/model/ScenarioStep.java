package tools.vitruv.methodologist.vsum.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.io.Serializable;

/**
 * One step of a {@link VsumScenario}: a kind of change on instances of a class and, for the feature
 * kinds, on one feature of them. It carries what a change signature of the impact analysis
 * (vitruv-tools/Vitruv-DSLs#780) is made of. Only the form is checked; the elements do not have to
 * exist in the VSUM's metamodels.
 *
 * @param metamodel the namespace URI of the root package of the metamodel
 * @param eClass the changed class as {@code nsURI#Class}, with the namespace URI of the package
 *     that contains the class, which may be a subpackage
 * @param feature the changed feature as {@code nsURI#DeclaringClass.feature}, with the class that
 *     declares the feature, which may be a supertype of {@code eClass}; {@code null} for the
 *     element kinds
 * @param kind the kind of change
 */
public record ScenarioStep(
    @NotNull @Pattern(regexp = NS_URI) String metamodel,
    @NotNull @Pattern(regexp = CLASS_ID) String eClass,
    @Pattern(regexp = FEATURE_ID) String feature,
    @NotNull ChangeKind kind)
    implements Serializable {

  /** A namespace URI: no whitespace and no {@code #}, which separates it from the element. */
  private static final String NS_URI = "[^#\\s]+";

  /** The name of a class or feature, a Java identifier as Ecore requires. */
  private static final String NAME = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*";

  private static final String CLASS_ID = NS_URI + "#" + NAME;

  private static final String FEATURE_ID = CLASS_ID + "\\." + NAME;

  /**
   * Returns whether the step has a feature exactly when its kind changes one.
   *
   * @return {@code true} if the feature fits the kind, or the kind is missing
   */
  @JsonIgnore
  @AssertTrue(message = "feature is required for the feature kinds and not allowed otherwise")
  public boolean isFeatureFittingKind() {
    return kind == null || kind.isFeatureChange() == (feature != null);
  }
}
