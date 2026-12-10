/*
 * Copyright 2018-2019 adorsys GmbH & Co KG
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package tools.vitruv.methodologist.exception;

import jakarta.servlet.ServletException;
import jakarta.ws.rs.BadRequestException;
import java.sql.SQLException;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * Handles exceptions thrown by controllers in the application and returns standardized error
 * responses. Provides specific handlers for common exceptions and logs error details for debugging.
 */
@Slf4j
@RestControllerAdvice(basePackages = "tools.vitruv.methodologist")
@RequiredArgsConstructor
public class GlobalExceptionHandlerController {
  private static final String FORMAT_ERROR = "FORMAT_ERROR";
  private static final String INTERNAL_SERVER_ERROR = "INTERNAL_SERVER_ERROR";
  private static final String NOT_FOUND_ERROR = "NOT_FOUND";
  private static final String FORBIDDEN_ERROR = "FORBIDDEN";
  private static final String BAD_REQUEST_ERROR = "BAD_REQUEST_ERROR";
  private static final String TEMPORARY_UNAVAILABLE_ERROR = "TEMPORARY_UNAVAILABLE_ERROR";
  private static final String LSP_PROCESS_ERROR = "LSP_PROCESS_ERROR";
  private static final String CONFLICT_ERROR = "CONFLICT";
  private static final String UNKNOWN = "unknown";
  private static final String UNREADABLE_BODY_MESSAGE = "Request body is missing or malformed";
  private static final String INVALID_PARAMETER_MESSAGE = "Invalid value for parameter '%s'";
  private static final String UNEXPECTED_ERROR_MESSAGE =
      "An unexpected error occurred. Please try again later.";

  /**
   * Handles {@link ValidationCodeNotExpiredYetException} thrown when a previously issued
   * validation/verification code is still valid and a new one cannot be generated yet.
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing: - the
   * exception message as the client-facing message - the request path where the error occurred
   *
   * @param ex the thrown {@link ValidationCodeNotExpiredYetException}
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with the exception message and request path
   */
  @ExceptionHandler(value = ValidationCodeNotExpiredYetException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse validationCodeNotExpiredYetException(
      ValidationCodeNotExpiredYetException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link ValidationCodeExpiredException} thrown when a validation or verification code
   * has expired (for example during email or token verification).
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing: - the
   * exception message as the client-facing message - the request path where the error occurred
   *
   * @param ex the thrown {@link ValidationCodeExpiredException}
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with the exception message and request path
   */
  @ExceptionHandler(value = ValidationCodeExpiredException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse validationCodeExpiredException(
      ValidationCodeExpiredException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link VerificationCodeException} thrown during verification flows.
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing: - a
   * standardized error code from {@link VerificationCodeException#VERIFICATION_CODE_IS_NOT_VALID} -
   * the exception message - the request path where the error occurred
   *
   * @param ex the thrown {@link VerificationCodeException}
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with error code, message and request path
   */
  @ExceptionHandler(value = VerificationCodeException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse verificationCodeException(
      VerificationCodeException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(VerificationCodeException.VERIFICATION_CODE_IS_NOT_VALID)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link BuildArtifactCreationException} thrown when creating the build artifact fails.
   *
   * <p>Responds with HTTP 500 (Internal Server Error) and returns a standardized {@link
   * ErrorResponse} containing the exception message and the request path.
   *
   * @param ex the thrown {@link BuildArtifactCreationException}
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with the failure message and request path
   */
  @ExceptionHandler(value = BuildArtifactCreationException.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ResponseBody
  public ErrorResponse buildArtifactCreationException(
      BuildArtifactCreationException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logServerError(ex, handlerMethod);
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link CLIExecuteException} thrown when execution of the external Vitruv-CLI fails (for
   * example an I/O error or an interruption while running the process).
   *
   * <p>Responds with HTTP 500 (Internal Server Error) and returns a standardized {@link
   * ErrorResponse} containing the exception message and the request path.
   *
   * @param ex the {@code CLIExecuteException} that was thrown
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with the failure message and request path
   */
  @ExceptionHandler(value = CLIExecuteException.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ResponseBody
  public ErrorResponse cliExecuteException(
      CLIExecuteException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logServerError(ex, handlerMethod);
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link VsumBuildingException} thrown during a VSUM build operation.
   *
   * <p>Responds with HTTP 400 (Bad Request) and a standardized {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the {@code VsumBuildingException} that was thrown
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} with the failure message and request path
   */
  @ExceptionHandler(value = VsumBuildingException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse vsumBuildingException(
      VsumBuildingException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(VsumBuildingException.ERROR_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link PublishInProgressException} thrown when a VSUM is published while an earlier
   * publish of it is still building.
   *
   * <p>Responds with HTTP 409 (Conflict) and returns an {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the thrown {@code PublishInProgressException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the conflict
   */
  @ExceptionHandler(value = PublishInProgressException.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  @ResponseBody
  public ErrorResponse publishInProgressException(
      PublishInProgressException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link LatestChangesNotSavedException} thrown when a VSUM is published but the
   * collaboration server could not save the latest changes of its shared document.
   *
   * <p>Responds with HTTP 422 (Unprocessable Entity), not 409: clients read a 409 of a publish as
   * "a publish is already running". Returns an {@link ErrorResponse} with the message, which
   * contains the reason, and the request path.
   *
   * @param ex the thrown {@code LatestChangesNotSavedException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} saying why the changes could not be saved
   */
  @ExceptionHandler(value = LatestChangesNotSavedException.class)
  @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
  @ResponseBody
  public ErrorResponse latestChangesNotSavedException(
      LatestChangesNotSavedException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link OwnerCannotAddSelfAsMemberException} thrown when an owner attempts to add
   * themselves as a member to a VSUM. Returns an {@link ErrorResponse} with HTTP 400 (Bad Request)
   * status, including the error message and request path.
   *
   * @param ex the thrown {@code OwnerCannotAddSelfAsMemberException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the forbidden self-add operation
   */
  @ExceptionHandler(value = OwnerCannotAddSelfAsMemberException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse ownerCannotAddSelfAsMemberException(
      OwnerCannotAddSelfAsMemberException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link OwnerRoleRemovalException} thrown when an attempt is made to remove the OWNER
   * role from a VSUM. Returns an {@link ErrorResponse} with HTTP 400 (Bad Request) status,
   * including the error message and request path.
   *
   * @param ex the thrown {@code OwnerRoleRemovalException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the forbidden owner role removal
   */
  @ExceptionHandler(value = OwnerRoleRemovalException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse ownerRoleRemovalException(
      OwnerRoleRemovalException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link DuplicateVsumMembershipException} thrown when attempting to add a user who is
   * already a member of a VSUM. Returns an {@link ErrorResponse} with HTTP 400 (Bad Request)
   * status, including the error message and request path.
   *
   * @param ex the thrown {@code VsumUserAlreadyMemberException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the duplicate membership error
   */
  @ExceptionHandler(value = DuplicateVsumMembershipException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse duplicateVsumMembershipException(
      DuplicateVsumMembershipException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link VsumInvitationAlreadyExistsException} thrown when a pending invitation already
   * exists for the same email and VSUM. Returns an {@link ErrorResponse} with HTTP 400 (Bad
   * Request), including the error message and request path.
   *
   * @param ex the thrown {@code VsumInvitationAlreadyExistsException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the duplicate invitation
   */
  @ExceptionHandler(value = VsumInvitationAlreadyExistsException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse vsumInvitationAlreadyExistsException(
      VsumInvitationAlreadyExistsException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(VsumInvitationAlreadyExistsException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link OwnerRequiredException} thrown when an operation requires ownership. The caller
   * is authenticated but not allowed, so this returns an {@link ErrorResponse} with HTTP 403
   * (Forbidden) status, including the error message and request path.
   *
   * @param ex the thrown {@code OwnerRequiredException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the forbidden access
   */
  @ExceptionHandler(value = OwnerRequiredException.class)
  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ResponseBody
  public ErrorResponse ownerRequiredException(
      OwnerRequiredException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link FileHashingException} thrown when computing a file's SHA-256 fails. Returns an
   * {@link ErrorResponse} with HTTP 500 (Internal Server Error), including the error code, message,
   * and request path.
   *
   * @param ex the thrown {@code FileHashingException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the hashing failure
   */
  @ExceptionHandler(value = FileHashingException.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ResponseBody
  public ErrorResponse fileHashingException(
      FileHashingException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logServerError(ex, handlerMethod);
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles exceptions when attempting to upload a duplicate file. Returns a BAD_REQUEST (400)
   * response with details about the duplicate file.
   *
   * @param ex the exception containing details about the duplicate file
   * @param handlerMethod the handler method where the exception occurred
   * @param request the current web request
   * @return an ErrorResponse containing the error message and request path
   */
  @ExceptionHandler(value = FileAlreadyExistsException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse fileAlreadyExistsException(
      FileAlreadyExistsException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(FileAlreadyExistsException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles creation or update of a library metamodel whose name and version are already used by
   * the same user. Returns a BAD_REQUEST (400) response.
   *
   * @param ex the exception describing the duplicate name and version
   * @param handlerMethod the handler method where the exception occurred
   * @param request the current web request
   * @return an ErrorResponse containing the error message and request path
   */
  @ExceptionHandler(value = MetaModelVersionAlreadyExistsException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse metaModelVersionAlreadyExistsException(
      MetaModelVersionAlreadyExistsException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(MetaModelVersionAlreadyExistsException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles exceptions when attempting to add a user to a VSUM with a role they already have.
   * Returns a BAD_REQUEST (400) response with details about the duplicate user-role assignment.
   *
   * @param ex the exception containing details about the duplicate user-role assignment
   * @param handlerMethod the handler method where the exception occurred
   * @param request the current web request
   * @return an ErrorResponse containing the error details and request path
   */
  @ExceptionHandler(value = UserAlreadyExistInVsumWithSameRoleException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse userAlreadyExistInVsumWithSameRoleException(
      UserAlreadyExistInVsumWithSameRoleException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(UserAlreadyExistInVsumWithSameRoleException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link MetaModelUsedInVsumException} thrown when a metamodel is in use by a VSUM.
   * Returns an {@link ErrorResponse} with HTTP 400 (Bad Request) status, including the error
   * message and request path.
   *
   * @param ex the thrown {@code MetaModelUsingInVsumException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return an {@code ErrorResponse} describing the conflict
   */
  @ExceptionHandler(value = MetaModelUsedInVsumException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse metaModelUsedInVsumException(
      MetaModelUsedInVsumException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link MetaModelRelationCreationException} thrown when a coarse or fine-granular
   * meta-model relation cannot be created or updated (for example because neither a reaction file
   * nor a low-code template was provided).
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the thrown {@code MetaModelRelationCreationException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the relation creation failure
   */
  @ExceptionHandler(value = MetaModelRelationCreationException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse metaModelRelationCreationException(
      MetaModelRelationCreationException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link LowCodeTemplateException} thrown when a FreeMarker reaction template cannot be
   * loaded or applied.
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the thrown {@code LowCodeTemplateException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the template failure
   */
  @ExceptionHandler(value = LowCodeTemplateException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse lowCodeTemplateException(
      LowCodeTemplateException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link UtilityMethodValidationException} thrown when a utility method cannot be saved
   * or deleted.
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the thrown {@code UtilityMethodValidationException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the problem
   */
  @ExceptionHandler(value = UtilityMethodValidationException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse utilityMethodValidationException(
      UtilityMethodValidationException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link InvalidLayoutException} thrown when a VSUM layout is not a JSON object or is too
   * large.
   *
   * <p>Responds with HTTP 400 (Bad Request) and returns an {@link ErrorResponse} containing the
   * exception message and the request path.
   *
   * @param ex the thrown {@code InvalidLayoutException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the problem
   */
  @ExceptionHandler(value = InvalidLayoutException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse invalidLayoutException(
      InvalidLayoutException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link DataIntegrityViolationException} thrown when a database operation violates a
   * constraint, instead of letting it fall through to the generic 500 handler. Status and message
   * are chosen from the SQLState of the most specific cause:
   *
   * <ul>
   *   <li>{@code 23503} (foreign key violation, e.g. deleting a {@code FileStorage} still
   *       referenced by a {@code MetaModel}) — 409 "This resource is still in use and cannot be
   *       deleted."
   *   <li>{@code 23505} (unique violation) — 409 "A resource with these values already exists."
   *   <li>{@code 22001} (string data right truncation) — 400 "A value exceeds the maximum allowed
   *       length."
   *   <li>any other or no SQLState — 409 "The request conflicts with existing data."
   * </ul>
   *
   * <p>The exception message and the database message may contain the offending values, so they are
   * neither logged nor returned; only the SQLState and the constraint name are logged at WARN.
   *
   * @param ex the thrown {@code DataIntegrityViolationException}
   * @param handlerMethod the controller method where the exception was raised
   * @param request the current {@code ServletWebRequest}
   * @return a {@code ResponseEntity} with the chosen status and an {@code ErrorResponse}
   */
  @ExceptionHandler(value = DataIntegrityViolationException.class)
  public ResponseEntity<ErrorResponse> dataIntegrityViolationException(
      DataIntegrityViolationException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    String sqlState = sqlState(ex);
    log.warn(
        "{} handled in {} (SQLState {}, constraint {})",
        ex.getClass().getSimpleName(),
        controllerName(handlerMethod),
        Objects.requireNonNullElse(sqlState, UNKNOWN),
        constraintName(ex));
    IntegrityViolationResponse violation = IntegrityViolationResponse.forSqlState(sqlState);
    ErrorResponse errorResponse =
        ErrorResponse.builder()
            .error(violation.error())
            .message(violation.message())
            .path(getPath(request))
            .build();
    return new ResponseEntity<>(errorResponse, violation.status());
  }

  /**
   * Handles cases where building or validating an MWE2 file fails. When a {@link
   * CreateMwe2FileException} is thrown anywhere in the application, this handler captures it and
   * returns a structured {@link ErrorResponse}. The response includes: The response is sent with
   * HTTP 400 (Bad Request).
   *
   * @param ex the thrown exception containing the reason for rejection
   * @param handlerMethod the controller method where the exception was raised
   * @param request the web request containing request context
   * @return an {@link ErrorResponse} describing the failure
   */
  @ExceptionHandler(value = CreateMwe2FileException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse createMwe2FileException(
      CreateMwe2FileException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(CreateMwe2FileException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link tools.vitruv.methodologist.exception.UnauthorizedException} thrown by controller
   * methods. Returns an {@link tools.vitruv.methodologist.exception.ErrorResponse} with HTTP 401
   * (Unauthorized) status, including the error message, error code, and request path. This method
   * ensures clients receive a consistent error response format when authentication or authorization
   * fails.
   *
   * @param ex the {@code UnauthorizedException} that was thrown
   * @param handlerMethod the Spring {@code HandlerMethod} where the exception occurred
   * @param request the current {@code ServletWebRequest}
   * @return a standardized {@code ErrorResponse} describing the unauthorized error
   */
  @ExceptionHandler(value = UnauthorizedException.class)
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  @ResponseBody
  public ErrorResponse unauthorizedException(
      UnauthorizedException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder()
        .error(UnauthorizedException.MESSAGE_TEMPLATE)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles conflict exceptions related to user operations.
   *
   * @param ex the caught ConflictException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with conflict details
   */
  @ExceptionHandler(value = EmailExistsException.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  public ErrorResponse emailExistsException(
      EmailExistsException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    return ErrorResponse.builder().message(ex.getMessage()).path(getPath(request)).build();
  }

  /**
   * Handles bad request exceptions from HTTP client operations.
   *
   * @param ex the caught BadRequest exception
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with bad request details
   */
  @ExceptionHandler(value = HttpClientErrorException.BadRequest.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse badRequestException(
      HttpClientErrorException.BadRequest ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(BAD_REQUEST_ERROR)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles bad request exceptions from JAX-RS operations.
   *
   * @param ex the caught BadRequest exception
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with bad request details
   */
  @ExceptionHandler(value = BadRequestException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse badRequestException(
      BadRequestException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(BAD_REQUEST_ERROR)
        .message(Objects.requireNonNull(ex.getMessage()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles validation exceptions for method arguments.
   *
   * @param ex the caught MethodArgumentNotValidException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with validation error details
   */
  @ExceptionHandler(value = MethodArgumentNotValidException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse methodArgumentNotValidException(
      MethodArgumentNotValidException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    var fieldError = ex.getBindingResult().getFieldError();

    String clientMessage;
    if (fieldError != null) {
      String fieldName = Objects.requireNonNullElse(fieldError.getField(), "field");
      String defaultMessage =
          Objects.requireNonNullElse(fieldError.getDefaultMessage(), "Invalid value");
      clientMessage = fieldName + ": " + defaultMessage;
    } else {
      clientMessage = Objects.requireNonNullElse(ex.getMessage(), "Validation failed");
    }

    return ErrorResponse.builder()
        .error(FORMAT_ERROR)
        .message(clientMessage)
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link MethodArgumentTypeMismatchException} thrown when a path variable or request
   * parameter cannot be converted to its declared type (for example text where a numeric id is
   * expected). Responds with HTTP 400 (Bad Request) instead of letting it reach the generic 500
   * handler.
   *
   * @param ex the thrown {@code MethodArgumentTypeMismatchException}
   * @param handlerMethod the controller method whose argument could not be converted
   * @param request the current {@code ServletWebRequest}
   * @return an {@code ErrorResponse} naming the invalid parameter
   */
  @ExceptionHandler(value = MethodArgumentTypeMismatchException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse methodArgumentTypeMismatchException(
      MethodArgumentTypeMismatchException ex,
      HandlerMethod handlerMethod,
      ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(FORMAT_ERROR)
        .message(String.format(INVALID_PARAMETER_MESSAGE, ex.getName()))
        .path(getPath(request))
        .build();
  }

  /**
   * Handles a required request parameter or multipart part that is missing from the request.
   * Responds with HTTP 400 (Bad Request) and an {@link ErrorResponse} carrying Spring's message,
   * which names the missing parameter or part.
   *
   * @param ex the thrown {@code MissingServletRequestParameterException} or {@code
   *     MissingServletRequestPartException}
   * @param handlerMethod the controller method whose argument is missing
   * @param request the current {@code ServletWebRequest}
   * @return an {@code ErrorResponse} naming the missing parameter or part
   */
  @ExceptionHandler(
      value = {
        MissingServletRequestParameterException.class,
        MissingServletRequestPartException.class
      })
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ResponseBody
  public ErrorResponse missingRequestValueException(
      ServletException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(BAD_REQUEST_ERROR)
        .message(ex.getMessage())
        .path(getPath(request))
        .build();
  }

  /**
   * Handles access denied exceptions for unauthorized operations.
   *
   * @param ex the caught AccessDeniedException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with forbidden access details
   */
  @ExceptionHandler(value = AccessDeniedException.class)
  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ResponseBody
  public ErrorResponse accessDeniedException(
      AccessDeniedException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(FORBIDDEN_ERROR)
        .message(ex.getMessage())
        .path(getPath(request))
        .build();
  }

  /**
   * Handles general HTTP client errors.
   *
   * @param ex the caught HttpClientErrorException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ResponseEntity containing ErrorResponse with client error details
   */
  @ExceptionHandler(value = HttpClientErrorException.class)
  public ResponseEntity<ErrorResponse> clientErrorException(
      HttpClientErrorException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    ErrorResponse errorResponse =
        ErrorResponse.builder().error(ex.getMessage().toUpperCase()).path(getPath(request)).build();
    return new ResponseEntity<>(errorResponse, ex.getStatusCode());
  }

  /**
   * Handles not found exceptions for missing resources.
   *
   * @param ex the caught NotFoundException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with not found details
   */
  @ExceptionHandler(value = NotFoundException.class)
  @ResponseStatus(HttpStatus.NOT_FOUND)
  public ErrorResponse notFoundException(
      NotFoundException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(NOT_FOUND_ERROR)
        .message(ex.getMessage())
        .path(getPath(request))
        .build();
  }

  /**
   * Handles {@link LspProcessException} thrown when managing the lifecycle of an LSP server process
   * fails (for example while waiting for the process to terminate during session cleanup). Logs the
   * underlying cause and responds with HTTP 500 (Internal Server Error) and a standardized {@link
   * ErrorResponse} containing the failure message and request path.
   *
   * @param ex the thrown {@code LspProcessException}
   * @param handlerMethod the controller method where the exception originated
   * @param request the current {@link ServletWebRequest} providing request context
   * @return an {@link ErrorResponse} describing the LSP process failure
   */
  @ExceptionHandler(value = LspProcessException.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ResponseBody
  public ErrorResponse lspProcessException(
      LspProcessException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logServerError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(LSP_PROCESS_ERROR)
        .message(ex.getMessage())
        .path(getPath(request))
        .build();
  }

  /**
   * Handles failed setup-service calls. Requests the setup-service rejected (4xx, e.g. an invalid
   * metamodel) are reported as {@code 400 Bad Request}; failures and outages as {@code 502 Bad
   * Gateway}. The error code and problems of the setup-service are passed on, so that clients can
   * tell faulty uploads from an unavailable build environment and show where the uploads are wrong.
   * Rejections and the failures of finished builds, which the build logged already, are logged at
   * DEBUG only.
   *
   * @param ex the caught SetupServiceException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return an {@link ErrorResponse} describing the setup-service failure
   */
  @ExceptionHandler(value = SetupServiceException.class)
  public ResponseEntity<ErrorResponse> setupServiceException(
      SetupServiceException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    if (ex.isRejectedBySetupService() || ex instanceof StoredBuildFailureException) {
      logClientError(ex, handlerMethod);
    } else {
      logServerError(ex, handlerMethod);
    }
    ErrorResponse errorResponse =
        ErrorResponse.builder()
            .error(SetupServiceException.ERROR_TEMPLATE)
            .message(Objects.requireNonNull(ex.getMessage()))
            .path(getPath(request))
            .errorCode(ex.getErrorCode())
            .problems(ex.getProblems())
            .build();
    HttpStatus status =
        ex.isRejectedBySetupService() ? HttpStatus.BAD_REQUEST : HttpStatus.BAD_GATEWAY;
    return new ResponseEntity<>(errorResponse, status);
  }

  /**
   * Handles uncaught runtime exceptions. These indicate a server-side failure, so they are logged
   * at ERROR level. The client gets a fixed, readable message; the exception's own message stays in
   * the log because it may expose internals.
   *
   * @param ex the caught RuntimeException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with internal server error details
   */
  @ExceptionHandler(value = RuntimeException.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  public ErrorResponse uncaughtException(
      RuntimeException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logServerError(ex, handlerMethod);

    return ErrorResponse.builder()
        .error(INTERNAL_SERVER_ERROR)
        .message(UNEXPECTED_ERROR_MESSAGE)
        .path(getPath(request))
        .build();
  }

  /**
   * Handles exceptions for malformed request bodies. Provides specific error messages for type
   * resolution and deserialization issues.
   *
   * @param ex the caught HttpMessageNotReadableException
   * @param handlerMethod the handler method that threw the exception
   * @param request the current web request
   * @return ErrorResponse with format error details
   */
  @ExceptionHandler(value = HttpMessageNotReadableException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ErrorResponse httpMessageNotReadableException(
      HttpMessageNotReadableException ex, HandlerMethod handlerMethod, ServletWebRequest request) {
    logClientError(ex, handlerMethod);
    return ErrorResponse.builder()
        .error(FORMAT_ERROR)
        .message(unreadableBodyMessage(ex))
        .path(getPath(request))
        .build();
  }

  /**
   * Builds the client-facing message for an unreadable request body. A missing body has no root
   * cause, so a fixed message is returned in that case instead of dereferencing it.
   *
   * @param ex the caught HttpMessageNotReadableException
   * @return the message describing why the request body could not be read
   */
  private static String unreadableBodyMessage(HttpMessageNotReadableException ex) {
    Throwable rootCause = ex.getRootCause();
    if (rootCause == null || rootCause.getMessage() == null) {
      return UNREADABLE_BODY_MESSAGE;
    }
    String rootMessage = rootCause.getMessage();
    if (rootMessage.startsWith("Could not resolve type id")) {
      return rootMessage.split("as")[0].trim();
    }
    if (rootMessage.startsWith("Cannot deserialize value of type")) {
      return rootMessage.split(":")[0].trim();
    }
    return rootMessage;
  }

  /**
   * Logs an expected client error at DEBUG, without its message and stack trace. The request filter
   * already logs the request with its status; the message may repeat user input such as rejected
   * values, parts of an unreadable body or the values of a violated database constraint.
   */
  private static void logClientError(Exception ex, HandlerMethod handlerMethod) {
    log.debug("{} handled in {}", ex.getClass().getSimpleName(), controllerName(handlerMethod));
  }

  /** Logs an unexpected failure at ERROR with its stack trace. */
  private static void logServerError(Exception ex, HandlerMethod handlerMethod) {
    log.error("{} handled in {}", ex.getClass().getSimpleName(), controllerName(handlerMethod), ex);
  }

  /**
   * Returns the SQLState of the most specific cause of the given exception.
   *
   * @param ex the caught DataIntegrityViolationException
   * @return the SQLState, or {@code null} if the most specific cause is no {@link SQLException}
   */
  private static String sqlState(DataIntegrityViolationException ex) {
    return NestedExceptionUtils.getMostSpecificCause(ex) instanceof SQLException sqlException
        ? sqlException.getSQLState()
        : null;
  }

  /**
   * Returns the name of the violated constraint if Hibernate reported it.
   *
   * @param ex the caught DataIntegrityViolationException
   * @return the constraint name, or {@code "unknown"} if it is not available
   */
  private static String constraintName(DataIntegrityViolationException ex) {
    return ex.getCause() instanceof ConstraintViolationException violation
            && violation.getConstraintName() != null
        ? violation.getConstraintName()
        : UNKNOWN;
  }

  /**
   * Status, error code and client-facing message returned for a data integrity violation.
   *
   * @param status the HTTP status of the response
   * @param error the error code of the response
   * @param message the message shown to the client, free of database values
   */
  private record IntegrityViolationResponse(HttpStatus status, String error, String message) {
    private static IntegrityViolationResponse forSqlState(String sqlState) {
      return switch (sqlState) {
        case "23503" ->
            new IntegrityViolationResponse(
                HttpStatus.CONFLICT,
                CONFLICT_ERROR,
                "This resource is still in use and cannot be deleted.");
        case "23505" ->
            new IntegrityViolationResponse(
                HttpStatus.CONFLICT,
                CONFLICT_ERROR,
                "A resource with these values already exists.");
        case "22001" ->
            new IntegrityViolationResponse(
                HttpStatus.BAD_REQUEST,
                BAD_REQUEST_ERROR,
                "A value exceeds the maximum allowed length.");
        case null, default ->
            new IntegrityViolationResponse(
                HttpStatus.CONFLICT, CONFLICT_ERROR, "The request conflicts with existing data.");
      };
    }
  }

  private static String controllerName(HandlerMethod handlerMethod) {
    return handlerMethod == null
        ? UNKNOWN
        : handlerMethod.getMethod().getDeclaringClass().getSimpleName();
  }

  /**
   * Extracts the request URI from the web request.
   *
   * @param request the current web request
   * @return the request URI as a string
   */
  private String getPath(ServletWebRequest request) {
    return request.getRequest().getRequestURI();
  }
}
