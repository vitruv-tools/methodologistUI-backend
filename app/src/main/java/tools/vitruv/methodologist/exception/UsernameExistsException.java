package tools.vitruv.methodologist.exception;

/**
 * Exception thrown when a user signs up with a username that is already taken, in the application
 * database or in Keycloak.
 */
public class UsernameExistsException extends RuntimeException {
  public static final String MESSAGE_TEMPLATE = "Username %s is already taken.";

  /**
   * Constructs a new {@code UsernameExistsException} with a formatted message.
   *
   * @param username the username that is already taken
   */
  public UsernameExistsException(String username) {
    super(String.format(MESSAGE_TEMPLATE, username));
  }
}
