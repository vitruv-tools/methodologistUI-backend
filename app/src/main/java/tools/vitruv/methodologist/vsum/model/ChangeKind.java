package tools.vitruv.methodologist.vsum.model;

/**
 * The kinds of change of the Reactions trigger language, as used by the change signatures of the
 * impact analysis (vitruv-tools/Vitruv-DSLs#780). The element kinds create, delete, or insert or
 * remove a whole element as root; the feature kinds change one feature of an element.
 */
public enum ChangeKind {
  CREATED(false),
  DELETED(false),
  INSERTED_AS_ROOT(false),
  REMOVED_AS_ROOT(false),
  INSERTED_IN(true),
  REMOVED_FROM(true),
  REPLACED_AT(true),
  ATTRIBUTE_INSERTED(true),
  ATTRIBUTE_REMOVED(true),
  ATTRIBUTE_REPLACED(true);

  private final boolean featureChange;

  ChangeKind(boolean featureChange) {
    this.featureChange = featureChange;
  }

  /**
   * Returns whether changes of this kind change a feature of an element.
   *
   * @return {@code true} for the reference and attribute kinds, {@code false} for the element kinds
   */
  public boolean isFeatureChange() {
    return featureChange;
  }
}
