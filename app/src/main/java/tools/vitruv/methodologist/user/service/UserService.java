package tools.vitruv.methodologist.user.service;

import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.USER_EMAIL_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_WRONG_PASSWORD_ERROR;

import jakarta.ws.rs.BadRequestException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.apihandler.KeycloakApiHandler;
import tools.vitruv.methodologist.apihandler.dto.response.KeycloakWebToken;
import tools.vitruv.methodologist.exception.EmailExistsException;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.exception.UsernameExistsException;
import tools.vitruv.methodologist.exception.ValidationCodeExpiredException;
import tools.vitruv.methodologist.exception.ValidationCodeNotExpiredYetException;
import tools.vitruv.methodologist.exception.VerificationCodeException;
import tools.vitruv.methodologist.general.event.UserRemovedEvent;
import tools.vitruv.methodologist.general.service.SmtpMailService;
import tools.vitruv.methodologist.log.AuditLog;
import tools.vitruv.methodologist.user.RoleType;
import tools.vitruv.methodologist.user.controller.dto.KeycloakUser;
import tools.vitruv.methodologist.user.controller.dto.request.PostAccessTokenByRefreshTokenRequest;
import tools.vitruv.methodologist.user.controller.dto.request.PostAccessTokenRequest;
import tools.vitruv.methodologist.user.controller.dto.request.UserPostForgotPasswordRequest;
import tools.vitruv.methodologist.user.controller.dto.request.UserPostRequest;
import tools.vitruv.methodologist.user.controller.dto.request.UserPutChangePasswordRequest;
import tools.vitruv.methodologist.user.controller.dto.request.UserPutRequest;
import tools.vitruv.methodologist.user.controller.dto.request.UserPutVerifyRequest;
import tools.vitruv.methodologist.user.controller.dto.response.UserResponse;
import tools.vitruv.methodologist.user.controller.dto.response.UserWebToken;
import tools.vitruv.methodologist.user.mapper.UserMapper;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.service.VsumInvitationService;

/**
 * Service class for managing user operations. Handles business logic for creating, updating,
 * retrieving, and removing users.
 */
@Service
@Slf4j
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class UserService {
  UserMapper userMapper;
  UserRepository userRepository;
  KeycloakService keycloakService;
  KeycloakApiHandler keycloakApiHandler;
  int ttlMinutes;
  SmtpMailService mailService;
  VsumInvitationService vsumInvitationService;
  ApplicationEventPublisher applicationEventPublisher;

  /**
   * Constructs a UserService with required dependencies and loads the OTP mail template.
   *
   * <p>Initializes injected collaborators and reads the OTP email template from the provided {@link
   * Resource}. The template content is stored in the instance field {@code sendOtpMailTemplate}.
   */
  public UserService(
      UserMapper userMapper,
      UserRepository userRepository,
      KeycloakService keycloakService,
      KeycloakApiHandler keycloakApiHandler,
      SmtpMailService mailService,
      VsumInvitationService vsumInvitationService,
      ApplicationEventPublisher applicationEventPublisher,
      @Value("${app.otp.ttlMinutes}") int ttlMinutes) {
    this.userMapper = userMapper;
    this.userRepository = userRepository;
    this.keycloakService = keycloakService;
    this.keycloakApiHandler = keycloakApiHandler;
    this.ttlMinutes = ttlMinutes;
    this.mailService = mailService;
    this.vsumInvitationService = vsumInvitationService;
    this.applicationEventPublisher = applicationEventPublisher;
  }

  /**
   * Generates a 6-digit numeric one-time password (OTP), computes its BCrypt hash, and returns the
   * OTP together with its hash and expiry instant.
   *
   * <p>The OTP is zero-padded to 6 digits (range `000000`–`999999`) using thread-local randomness.
   * The raw OTP is hashed with BCrypt. The returned {@code OtpResult} contains:
   *
   * <ul>
   *   <li>{@code code} — the plain OTP string
   *   <li>{@code hash} — the BCrypt hash of the OTP
   *   <li>{@code expiresAt} — an {@link Instant} representing now plus the provided TTL
   * </ul>
   *
   * @param ttl time-to-live for the OTP; must be non-null and represent the desired lifetime
   * @return an {@code OtpResult} containing the plain OTP, its BCrypt hash, and expiry instant
   * @throws NullPointerException if {@code ttl} is null
   */
  public OtpResult generateOtp(Duration ttl) {
    String code = String.format("%06d", ThreadLocalRandom.current().nextInt(0, 1_000_000));

    String hash = BCrypt.hashpw(code, BCrypt.gensalt());
    Instant expiresAt = Instant.now().plus(ttl);

    return new OtpResult(code, hash, expiresAt);
  }

  /**
   * Verifies the one-time password (OTP) for the user identified by {@code callerEmail}.
   *
   * <p>Looks up an active, not-yet-verified user by email. If found, checks that the stored OTP has
   * not expired and that the provided input code matches the stored BCrypt hash. On success the
   * user is marked as verified and persisted.
   *
   * @param callerEmail the email address of the caller to verify
   * @param userPutVerifyRequest request containing the input OTP to validate
   * @throws AccessDeniedException if no active unverified user exists for {@code callerEmail}
   * @throws ValidationCodeExpiredException if the stored OTP has already expired
   * @throws VerificationCodeException if the provided OTP does not match the stored hash
   */
  public void verifyOtp(String callerEmail, UserPutVerifyRequest userPutVerifyRequest) {
    User user =
        userRepository
            .findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail)
            .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));

    if (Instant.now().isAfter(user.getOtpExpiresAt())) {
      throw new ValidationCodeExpiredException();
    }

    if (!BCrypt.checkpw(userPutVerifyRequest.getInputCode(), user.getOtpSecret())) {
      throw new VerificationCodeException();
    }
    user.setVerified(true);
    userRepository.save(user);
    AuditLog.afterCommit(() -> log.info("User {} verified the account", user.getId()));
  }

  /**
   * Resends a one-time password (OTP) to the user identified by {@code callerEmail}.
   *
   * <p>Looks up an active, not-yet-verified user by email. If a previously issued OTP has not yet
   * expired, a {@link ValidationCodeNotExpiredYetException} is thrown. Otherwise a new OTP is
   * generated, sent to the user's email, its BCrypt hash and new expiry are stored, and the user
   * entity is persisted.
   *
   * @param callerEmail the email address of the caller to resend the OTP for (case-insensitive)
   * @throws AccessDeniedException if no active unverified user exists for {@code callerEmail}
   * @throws ValidationCodeNotExpiredYetException if the existing OTP has not yet expired
   */
  public void resendOtp(String callerEmail) {
    User user =
        userRepository
            .findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail)
            .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));

    if (Instant.now().isBefore(user.getOtpExpiresAt())) {
      throw new ValidationCodeNotExpiredYetException();
    }
    OtpResult otp = generateOtp(Duration.ofMinutes(ttlMinutes));
    sendOtp(user.getEmail(), user.getLastName(), otp.code(), ttlMinutes);
    user.setOtpSecret(otp.hash());
    user.setOtpExpiresAt(otp.expiresAt());
    userRepository.save(user);
  }

  /**
   * Retrieves a user access token using the provided username and password. The request is
   * validated through Keycloak, and if successful, the response is converted into an
   * application-specific UserWebToken. If validation fails or an unexpected error occurs, an
   * UnauthorizedException is thrown.
   */
  @Transactional
  public UserWebToken getAccessToken(PostAccessTokenRequest postAccessTokenRequest) {
    try {
      KeycloakWebToken response =
          keycloakApiHandler.getAccessTokenOrThrow(
              postAccessTokenRequest.getUsername(), postAccessTokenRequest.getPassword());

      return userMapper.toUserWebToken(response);
    } catch (UnauthorizedException e) {
      log.warn("Login rejected by Keycloak: invalid credentials or inactive account");
      throw e;
    } catch (RuntimeException e) {
      log.error("Login failed: the token request to Keycloak failed", e);
      throw new UnauthorizedException();
    }
  }

  /**
   * Retrieves a new access token using the provided refresh token. The refresh token is sent to
   * Keycloak for validation and exchange. If successful, the response is converted into a
   * UserWebToken. If validation fails or an error occurs, an UnauthorizedException is thrown.
   */
  @Transactional
  public UserWebToken getAccessTokenByRefreshToken(
      PostAccessTokenByRefreshTokenRequest postAccessTokenByRefreshTokenRequest) {
    try {
      KeycloakWebToken response =
          keycloakApiHandler.getAccessTokenByRefreshToken(
              postAccessTokenByRefreshTokenRequest.getRefreshToken());

      return userMapper.toUserWebToken(response);
    } catch (UnauthorizedException e) {
      log.info("Token refresh rejected by Keycloak: invalid or expired refresh token");
      throw e;
    } catch (RuntimeException e) {
      log.error("Token refresh failed: the token request to Keycloak failed", e);
      throw new UnauthorizedException();
    }
  }

  /**
   * Creates a new user from the provided sign-up request. The verification code is mailed only
   * after the Keycloak user was created, so a failed sign-up sends no mail. If the mail fails, the
   * Keycloak user is removed again and the sign-up fails.
   *
   * @param userPostRequest the request containing user sign-up information
   * @return the created User entity
   * @throws EmailExistsException if the email already exists
   * @throws UsernameExistsException if the username is already taken
   */
  @Transactional
  public User create(UserPostRequest userPostRequest) {
    checkEmailExistsOrThrow(userPostRequest.getEmail());
    checkUsernameExistsOrThrow(userPostRequest.getUsername());
    User user = userMapper.toUser(userPostRequest);
    OtpResult otp = generateOtp(Duration.ofMinutes(ttlMinutes));
    user.setOtpSecret(otp.hash());
    user.setOtpExpiresAt(otp.expiresAt());
    userRepository.save(user);

    vsumInvitationService.applyPendingInvitations(user);

    KeycloakUser keycloakUser =
        KeycloakUser.builder()
            .firstName(user.getFirstName())
            .lastName(user.getLastName())
            .email(user.getEmail())
            .username(user.getUsername())
            .password(userPostRequest.getPassword())
            .role(user.getRoleType().getName())
            .roleType(user.getRoleType())
            .build();
    keycloakService.createUser(keycloakUser);
    sendSignUpOtpOrRemoveKeycloakUser(user, otp.code());
    AuditLog.afterCommit(() -> log.info("User {} signed up", user.getId()));
    return user;
  }

  /**
   * Mails the verification code of a new user. If that fails, the user's Keycloak account is
   * removed again, since the database changes are rolled back, and the mail failure is rethrown.
   */
  private void sendSignUpOtpOrRemoveKeycloakUser(User user, String otpCode) {
    try {
      sendOtp(user.getEmail(), user.getLastName(), otpCode, ttlMinutes);
    } catch (RuntimeException mailFailure) {
      try {
        keycloakService.removeUser(user.getUsername());
      } catch (RuntimeException removalFailure) {
        mailFailure.addSuppressed(removalFailure);
      }
      throw mailFailure;
    }
  }

  /**
   * Synchronizes a user account with Keycloak, creating or updating the user as needed.
   *
   * <p>Searches for the non-removed user with the given Keycloak ID, then for a non-removed user
   * without a Keycloak ID by username, which finds rows created before users were matched by that
   * ID and rows created by sign-up. If found, stores the Keycloak ID and updates the user's email
   * and username, which Keycloak owns, so a user renamed in Keycloak keeps their row. If not found,
   * creates a new user with the provided credentials, marking them as verified by default with the
   * USER role.
   *
   * <p>After the user is persisted, the Keycloak user role is assigned or updated for the given
   * username to synchronize role information across systems.
   *
   * <p>This method is transactional and ensures atomic creation/update of the user entity and role
   * assignment. Only one active user may have a Keycloak ID: if two calls create the same new user
   * at the same time, one of them fails with a {@link
   * org.springframework.dao.DataIntegrityViolationException} and finds that user when called again.
   *
   * @param keycloakId Keycloak's ID of the user, the {@code sub} claim of their token
   * @param email the email address of the user to sync or create
   * @param username the username of the user to sync or create (used for role assignment)
   * @param firstName the first name of the user
   * @param lastName the last name of the user
   * @throws IllegalArgumentException if any parameter is null or blank
   * @see KeycloakService#assignUserRole(String, String)
   */
  @Transactional
  public void syncWithKeycloak(
      String keycloakId, String email, String username, String firstName, String lastName) {
    validateSyncParameters(keycloakId, email, username, firstName, lastName);

    Optional<User> existingUser =
        userRepository
            .findByKeycloakIdAndRemovedAtIsNull(keycloakId)
            .or(() -> userRepository.findOldestWithoutKeycloakIdByUsername(username));
    boolean isNewUser = existingUser.isEmpty();

    User userToSave =
        existingUser
            .map(user -> updateExistingUser(user, keycloakId, email, username))
            .orElseGet(() -> createNewUser(keycloakId, email, username, firstName, lastName));

    userRepository.save(userToSave);
    keycloakService.assignUserRole(username, userToSave.getRoleType().getName());

    if (isNewUser) {
      vsumInvitationService.applyPendingInvitations(userToSave);
    }
  }

  /**
   * Checks whether a non-removed user has the given Keycloak ID, for example because another
   * request created the user.
   *
   * @param keycloakId Keycloak's ID of the user, the {@code sub} claim of their token
   * @return {@code true} if a user that is not removed has the ID
   */
  @Transactional(readOnly = true)
  public boolean existsByKeycloakId(String keycloakId) {
    return userRepository.existsByKeycloakIdAndRemovedAtIsNull(keycloakId);
  }

  /**
   * Validates the required parameters for the sync with Keycloak operation.
   *
   * @param keycloakId the Keycloak ID to validate
   * @param email the email address to validate
   * @param username the username to validate
   * @param firstName the first name to validate
   * @param lastName the last name to validate
   * @throws IllegalArgumentException if any parameter is null or blank
   */
  private void validateSyncParameters(
      String keycloakId, String email, String username, String firstName, String lastName) {
    if (keycloakId == null || keycloakId.isBlank()) {
      throw new IllegalArgumentException("Keycloak ID cannot be null or blank");
    }
    if (email == null || email.isBlank()) {
      throw new IllegalArgumentException("Email cannot be null or blank");
    }
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or blank");
    }
    if (firstName == null || firstName.isBlank()) {
      throw new IllegalArgumentException("FirstName cannot be null or blank");
    }
    if (lastName == null || lastName.isBlank()) {
      throw new IllegalArgumentException("LastName cannot be null or blank");
    }
  }

  /**
   * Updates an existing user with Keycloak-owned identity information.
   *
   * @param user the existing user to update
   * @param keycloakId Keycloak's ID of the user, stored if the user has none yet
   * @param email the new email address
   * @param username the new username
   * @return the updated user entity
   */
  private User updateExistingUser(User user, String keycloakId, String email, String username) {
    if (user.getKeycloakId() == null) {
      // Found by username. When this no longer appears, the username fallback can go (#472).
      AuditLog.afterCommit(
          () -> log.info("User {} was matched by username and got its Keycloak ID", user.getId()));
    }
    user.setKeycloakId(keycloakId);
    user.setEmail(email);
    user.setUsername(username);
    return user;
  }

  /**
   * Creates a new user with the provided information, marked as verified by default with USER role.
   *
   * @param keycloakId Keycloak's ID of the new user
   * @param email the email address for the new user
   * @param username the username for the new user
   * @param firstName the first name for the new user
   * @param lastName the last name for the new user
   * @return a new user entity (not yet persisted)
   */
  private User createNewUser(
      String keycloakId, String email, String username, String firstName, String lastName) {
    return User.builder()
        .keycloakId(keycloakId)
        .email(email)
        .firstName(firstName)
        .lastName(lastName)
        .username(username)
        .verified(Boolean.TRUE)
        .roleType(RoleType.USER)
        .build();
  }

  /**
   * Sends an OTP email to the given recipient by applying the configured template.
   *
   * <p>The method replaces the template placeholders:
   *
   * <ul>
   *   <li>{@code {{otp}}} - the one-time password to display
   *   <li>{@code {{ttlMinutes}}} - the OTP time-to-live in minutes
   *   <li>{@code {{year}}} - the current year
   *   <li>{@code {{appName}}} - the application name shown in the email
   * </ul>
   *
   * @param to recipient email address
   * @param otp one-time password to embed into the email template
   * @param ttlMinutes time-to-live for the OTP (in minutes) shown in the email
   */
  public void sendOtp(String to, String toName, String otp, int ttlMinutes) {
    mailService.sendOtpMail(to, toName, otp, ttlMinutes);
  }

  /**
   * Checks if a user with the given email already exists in either the application database or
   * Keycloak authentication system.
   *
   * @param email the email address to check for existence
   * @throws EmailExistsException if the email already exists in either system
   */
  public void checkEmailExistsOrThrow(String email) {
    boolean existsInDb = userRepository.findByEmailIgnoreCase(email).isPresent();
    boolean existsInKeycloak = keycloakService.existUserByEmail(email);

    if (existsInDb || existsInKeycloak) {
      throw new EmailExistsException(email);
    }
  }

  /**
   * Checks if a user with the given username already exists in either the application database or
   * Keycloak. Removed users count too, since Keycloak keeps their accounts.
   *
   * @param username the username to check for existence
   * @throws UsernameExistsException if the username already exists in either system
   */
  public void checkUsernameExistsOrThrow(String username) {
    if (userRepository.existsByUsernameIgnoreCase(username)
        || Boolean.TRUE.equals(keycloakService.existUser(username))) {
      throw new UsernameExistsException(username);
    }
  }

  /**
   * Updates the caller's own account with the provided update request.
   *
   * @param callerEmail the email of the authenticated caller
   * @param id the ID of the user to update, which must be the caller's own
   * @param userPutRequest the request containing updated user information
   * @return the updated User entity
   * @throws AccessDeniedException if {@code id} is not the ID of the caller's active account
   */
  @Transactional
  public User update(String callerEmail, Long id, UserPutRequest userPutRequest) {
    User user = findOwnAccountOrThrow(callerEmail, id);
    userMapper.updateByUserPutRequest(userPutRequest, user);
    keycloakService.updateUserProfile(user.getUsername(), user.getFirstName(), user.getLastName());
    userRepository.save(user);
    return user;
  }

  /**
   * Retrieves user information for an active user by their email address. Only returns users that
   * have not been marked as removed.
   *
   * @param email the email address of the user to retrieve (case-insensitive)
   * @return UserResponse containing the user's information
   * @throws NotFoundException if no active user is found with the given email
   */
  @Transactional
  public UserResponse findByEmail(String email) {
    User user =
        userRepository
            .findByEmailIgnoreCaseAndRemovedAtIsNull(email)
            .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));
    return userMapper.toUserResponse(user);
  }

  /**
   * Resets the password for the active user identified by the given email.
   *
   * <p>Finds an active (not removed) user by email, generates a secure random password, updates the
   * password in Keycloak, and sends the new password to the user's email via Mailjet. The operation
   * is executed within a transaction.
   *
   * @param userPostForgotPasswordRequest case-insensitive email address of the user to reset the
   *     password for
   * @throws NotFoundException if no active user is found with the provided email
   * @throws RuntimeException if updating Keycloak or sending the email fails (underlying exceptions
   *     will propagate)
   */
  @Transactional
  public void forgotPassword(UserPostForgotPasswordRequest userPostForgotPasswordRequest) {
    User user =
        userRepository
            .findByEmailIgnoreCaseAndRemovedAtIsNull(userPostForgotPasswordRequest.getEmail())
            .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));

    String newPassword = new RandomPasswordGenerator().generateSecureRandomPassword();
    keycloakService.setPassword(user.getUsername(), newPassword);
    // Keycloak does not take part in the transaction: the password is reset even if the mail fails
    log.info("Password of user {} was reset", user.getId());

    mailService.sendForgotPasswordMail(user.getEmail(), user.getLastName(), newPassword);
  }

  /**
   * Changes the password of the active user identified by the provided email.
   *
   * <p>Looks up an active (not removed) user by email, verifies the provided current password
   * against Keycloak, then delegates the password update to {@code keycloakService.setPassword}.
   * The provided {@link UserPutChangePasswordRequest} is expected to be validated before calling
   * this method (see its {@code @Pattern} constraint for password requirements).
   *
   * <p>The operation is executed within a transaction but does not modify the application user
   * entity in the database — only the Keycloak credential is updated.
   *
   * @param email the case-insensitive email address of the user whose password will be changed
   * @param userPutChangePasswordRequest the validated request DTO containing the current and new
   *     password
   * @throws NotFoundException if no active user is found for the given email
   */
  @Transactional
  public void changePassword(
      String email, UserPutChangePasswordRequest userPutChangePasswordRequest) {
    User user =
        userRepository
            .findByEmailIgnoreCaseAndRemovedAtIsNull(email)
            .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));
    try {
      keycloakApiHandler.getAccessTokenOrThrow(
          user.getUsername(), userPutChangePasswordRequest.getCurrentPassword());
    } catch (UnauthorizedException exception) {
      log.warn("Password change of user {} rejected: wrong current password", user.getId());
      throw new BadRequestException(USER_WRONG_PASSWORD_ERROR);
    } catch (RuntimeException exception) {
      log.error(
          "Password change of user {} failed: the token request to Keycloak failed",
          user.getId(),
          exception);
      throw new BadRequestException(USER_WRONG_PASSWORD_ERROR);
    }
    keycloakService.setPassword(user.getUsername(), userPutChangePasswordRequest.getNewPassword());
    log.info("User {} changed the password", user.getId());
  }

  /**
   * Marks the caller's own account as removed by setting the removedAt timestamp. Publishes a
   * {@link UserRemovedEvent}, so the collaboration server disconnects the user from every project
   * once the removal is committed.
   *
   * @param callerEmail the email of the authenticated caller
   * @param id the ID of the user to remove, which must be the caller's own
   * @return the updated User entity with removedAt set
   * @throws AccessDeniedException if {@code id} is not the ID of the caller's active account
   */
  @Transactional
  public User remove(String callerEmail, Long id) {
    User user = findOwnAccountOrThrow(callerEmail, id);
    user.setRemovedAt(Instant.now());
    userRepository.save(user);
    applicationEventPublisher.publishEvent(new UserRemovedEvent(user.getId()));
    AuditLog.afterCommit(() -> log.info("User {} removed the account", user.getId()));
    return user;
  }

  /**
   * Returns the caller's active account if it has the given ID. Any other ID is rejected the same
   * way, whether it exists or not, so the response does not reveal which user IDs exist.
   */
  private User findOwnAccountOrThrow(String callerEmail, Long id) {
    return userRepository
        .findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail)
        .filter(caller -> caller.getId().equals(id))
        .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));
  }

  /**
   * Searches for users by name or email, excluding the caller. Only active users are returned.
   *
   * <p>If {@code queryParam} is blank or null, all users except the caller are listed. Otherwise,
   * users matching the query by name or email are returned, excluding the caller. Results are
   * paginated.
   *
   * @param callerEmail the email address of the authenticated caller (excluded from results)
   * @param queryParam the search query for name or email; if blank, returns all except caller
   * @param pageable pagination and sorting information
   * @return a list of user responses matching the search criteria
   * @throws NotFoundException if the caller is not found or is marked as removed
   */
  @Transactional(readOnly = true)
  public List<UserResponse> searchUserByNameAndEmail(
      String callerEmail, String queryParam, Pageable pageable) {
    userRepository
        .findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail)
        .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));
    List<User> users =
        (queryParam == null || queryParam.isBlank())
            ? userRepository.findAllExcludingEmailOrderByName(callerEmail, pageable)
            : userRepository.searchByNameOrEmailExcludingCaller(
                callerEmail, queryParam.trim(), pageable);

    return users.stream().map(userMapper::toUserResponse).toList();
  }

  /**
   * Immutable holder for a generated one-time password (OTP), its stored hash, and expiry.
   *
   * <p>The record contains the plain OTP string (for sending to the user), a BCrypt hash suitable
   * for secure storage and verification, and the instant when the OTP becomes invalid.
   *
   * @param code the plain 6-digit OTP string (zero-padded)
   * @param hash the BCrypt hash of the OTP for secure storage
   * @param expiresAt the {@link java.time.Instant} when the OTP expires
   */
  public record OtpResult(String code, String hash, Instant expiresAt) {}
}
