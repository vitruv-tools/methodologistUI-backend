package tools.vitruv.methodologist.exception;

/**
 * Thrown when submitted Ecore content is not well-formed XML. The message never repeats the
 * content.
 */
public class InvalidEcoreException extends RuntimeException {
  public static final String MESSAGE = "The ecore is not well-formed XML.";

  /**
   * Constructs the exception with {@link #MESSAGE}.
   *
   * @param cause the parser error describing the problem
   */
  public InvalidEcoreException(Throwable cause) {
    super(MESSAGE, cause);
  }
}
