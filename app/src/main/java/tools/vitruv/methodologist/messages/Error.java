package tools.vitruv.methodologist.messages;

/** Contains error message constants used throughout the application. */
public class Error {
  private Error() {}

  public static final String CLIENT_NOT_FOUND_ERROR = "Client";
  public static final String USER_ID_NOT_FOUND_ERROR = "User id";
  public static final String VSUM_ID_NOT_FOUND_ERROR = "Vsum id";
  public static final String VSUM_HISTORY_ID_NOT_FOUND_ERROR = "Vsum history id";
  public static final String VSUM_BUILD_ID_NOT_FOUND_ERROR = "Vsum build id";
  public static final String VSUM_BUILD_ARTIFACT_NOT_FOUND_ERROR = "Vsum build artifact";
  public static final String VSUM_VERSION_NOT_FOUND_ERROR = "Vsum version";
  public static final String PUBLISH_IN_PROGRESS_ERROR =
      "This project is already being published, please wait until that build has finished.";
  public static final String LATEST_CHANGES_NOT_SAVED_ERROR =
      "The latest changes could not be saved: %s";
  public static final String USER_DOES_NOT_HAVE_ACCESS = "You don't have access";
  public static final String VIEW_FILE_ID_NOT_FOUND_ERROR = "View file id";
  public static final String VIEW_NAME_NOT_UNIQUE_ERROR =
      "The views of a VSUM need different names, but this name is used more than once: %s";
  public static final String VIEW_NAME_TOO_LONG_ERROR =
      "A view name must not be longer than %d characters";
  public static final String VIEW_FILE_REQUIRED_ERROR = "A view needs a NeoJoin file: %s";
  public static final String VIEW_ID_NOT_UNIQUE_ERROR =
      "Each view may only be described once, but this view id is used more than once: %s";
  public static final String NEO_JOIN_FILE_EXTENSION_ERROR =
      "The name of a NeoJoin file must end in .nj";
  public static final String ECORE_FILE_ID_NOT_FOUND_ERROR = "Ecore file id";
  public static final String USER_EMAIL_NOT_FOUND_ERROR = "Email";
  public static final String USER_WRONG_PASSWORD_ERROR = "Wrong password";
  public static final String META_MODEL_ID_NOT_FOUND_ERROR = "Meta model id";
  public static final String FILE_HASHING_EXCEPTION = "Failed to compute SHA-256 hash";
  public static final String REACTION_FILE_IDS_ID_NOT_FOUND_ERROR = "Reaction files";
  public static final String MEMBER_IN_VSUM_NOT_FOUND_ERROR = "Member in VSUM";
  public static final String FILE_ID_NOT_FOUND_ERROR = "File";
  public static final String METAMODEL_PAIR_COUNT_MISMATCH_ERROR =
      "Number of Ecore files must match number of GenModel files";
  public static final String METAMODEL_PAIR_REQUIRED_ERROR =
      "At least one metamodel (Ecore/GenModel pair) must be provided.";
  public static final String METAMODEL_IDS_NOT_FOUND_IN_THIS_VSUM_NOT_FOUND_ERROR =
      "MetaModel Ids in this VSUM";
  public static final String NO_TEMPLATE_PROVIDED_ERROR =
      "No template provided for fine-granular reaction.";
  public static final String METAMODEL_RELATION_REACTION_OR_FG_REQUIRED_ERROR =
      "Metamodel relation must have a reaction file or at least one fine-grained meta-model"
          + " relation.";
  public static final String FINE_GRANULAR_RELATION_ID_NOT_FOUND_ERROR =
      "Fine-granular meta-model relation";
  public static final String METAMODEL_RELATION_UPDATE_NOT_ALLOWED_ERROR =
      "Not allowed to update metamodel relation with the given id";
  public static final String FINE_GRANULAR_RELATION_UPDATE_NOT_ALLOWED_ERROR =
      "Not allowed to update fine-granular relation with the given id";
  public static final String LOWCODE_TEMPLATE_APPLY_ERROR =
      "Failed to apply low-code reaction template";
  public static final String REACTION_FILE_REQUIRED_ERROR =
      "At least one reactions file must be provided";
  public static final String FAT_JAR_NOT_FOUND_ERROR = "Fat jar not found at: ";
  public static final String VITRUV_CLI_EXECUTION_FAILED_ERROR = "Vitruv-CLI execution failed: ";
  public static final String VITRUV_CLI_ERROR = "Vitruv-CLI Error: ";
  public static final String LSP_PROCESS_WAIT_ERROR = "Failed to wait for LSP process to exit";
  public static final String LAYOUT_MUST_BE_JSON_OBJECT_ERROR = "The layout must be a JSON object";
  public static final String LAYOUT_TOO_LARGE_ERROR = "The layout must not be larger than 1 MB";
  public static final String KEYCLOAK_USER_REJECTED_ERROR =
      "The username or email is not accepted. Please check them and try again.";
}
