package tools.vitruv.methodologist.exception;

import static tools.vitruv.methodologist.messages.Error.LATEST_CHANGES_NOT_SAVED_ERROR;

/**
 * Thrown when a VSUM is published but the collaboration server could not save the latest changes of
 * its shared document, so the snapshot would miss them.
 */
public class LatestChangesNotSavedException extends RuntimeException {
  /**
   * Creates a new exception.
   *
   * @param reason why the collaboration server could not save the changes, as its users see it
   */
  public LatestChangesNotSavedException(String reason) {
    super(String.format(LATEST_CHANGES_NOT_SAVED_ERROR, reason));
  }
}
