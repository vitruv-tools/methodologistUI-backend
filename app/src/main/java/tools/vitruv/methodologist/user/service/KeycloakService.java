package tools.vitruv.methodologist.user.service;

import static tools.vitruv.methodologist.messages.Error.KEYCLOAK_USER_REJECTED_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_EMAIL_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_WRONG_PASSWORD_ERROR;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UncheckedRuntimeException;
import tools.vitruv.methodologist.exception.UsernameExistsException;
import tools.vitruv.methodologist.user.controller.dto.KeycloakUser;

/**
 * Service component that handles user management operations with Keycloak authentication server.
 * Provides functionality for user creation, role management, password operations, and user profile
 * updates.
 */
@Component
@Slf4j
public class KeycloakService {
  public static final String USER_CONFIRMED;
  public static final String ROLE_TYPE;

  static {
    USER_CONFIRMED = "user_confirmed";
    ROLE_TYPE = "role_type";
  }

  private final KeycloakGateway keycloakGateway;

  /**
   * Constructs a new KeycloakService with the specified Keycloak gateway.
   *
   * @param keycloakGateway gateway for Keycloak operations
   */
  public KeycloakService(KeycloakGateway keycloakGateway) {
    this.keycloakGateway = keycloakGateway;
  }

  /**
   * Builds a Keycloak {@link CredentialRepresentation} for a password.
   *
   * <p>Sets the credential {@code type} to {@link CredentialRepresentation#PASSWORD}, assigns the
   * provided plaintext password as the {@code value}, and marks it as temporary or permanent based
   * on the {@code temporary} flag.
   *
   * <p>Executed within a Spring transaction.
   *
   * @param password the plaintext password to set; must not be {@code null}
   * @param temporary whether the password is temporary (forces update on next login)
   * @return a populated {@link CredentialRepresentation}
   */
  public CredentialRepresentation preparePasswordRepresentation(
      String password, Boolean temporary) {
    CredentialRepresentation credentialRepresentation = new CredentialRepresentation();
    credentialRepresentation.setTemporary(temporary);
    credentialRepresentation.setType(CredentialRepresentation.PASSWORD);
    credentialRepresentation.setValue(password);
    return credentialRepresentation;
  }

  /**
   * Builds a Keycloak {@link UserRepresentation} from the provided {@link KeycloakUser}.
   *
   * <p>Populates username, email, first name, last name, enables the user, attaches a password
   * credential marked as non-temporary, and sets custom attributes: {@code user_confirmed} to
   * {@code "false"} and {@code role_type} to the user's role.
   *
   * <p>This method does not persist the user or assign roles; callers must use the Keycloak Admin
   * API to create the user and manage role assignments. <implNote>First-login password change is
   * disabled by creating the credential with {@code temporary = false}.</implNote>
   *
   * @param keycloakUser the source DTO containing username, email, first name, last name, password,
   *     and role
   * @return a populated {@link UserRepresentation} ready for creation via the Keycloak Admin API
   */
  private UserRepresentation prepareUserRepresentation(KeycloakUser keycloakUser) {
    UserRepresentation userRepresentation = new UserRepresentation();

    CredentialRepresentation credentialRepresentation =
        preparePasswordRepresentation(keycloakUser.getPassword(), false);

    userRepresentation.setUsername(keycloakUser.getUsername());
    userRepresentation.setEmail(keycloakUser.getEmail());
    userRepresentation.setFirstName(keycloakUser.getFirstName());
    userRepresentation.setLastName(keycloakUser.getLastName());
    userRepresentation.setCredentials(List.of(credentialRepresentation));
    userRepresentation.setEnabled(true);
    userRepresentation.singleAttribute(USER_CONFIRMED, "false");
    userRepresentation.singleAttribute(ROLE_TYPE, keycloakUser.getRole());
    return userRepresentation;
  }

  /**
   * Assigns a role to a user in Keycloak.
   *
   * @param keycloakId Keycloak's ID of the user, the {@code sub} claim of their tokens
   * @param role the role to assign
   */
  public void assignUserRole(String keycloakId, String role) {
    keycloakGateway.assignRealmRole(keycloakId, role);
  }

  /**
   * Creates a new user in Keycloak with the specified details and assigns roles.
   *
   * @param keycloakUser the user details to create
   * @throws UsernameExistsException if Keycloak already has a user with this username; the email is
   *     checked before, so a conflict means the username
   * @throws BadRequestException if Keycloak rejects the user details, e.g. an invalid username
   * @throws WebApplicationException if Keycloak fails to create the user for another reason
   */
  @Transactional
  public void createUser(KeycloakUser keycloakUser) {
    final UserRepresentation userRepresentation = prepareUserRepresentation(keycloakUser);

    final KeycloakGateway.UserCreationResult creationResult =
        keycloakGateway.createUser(userRepresentation);
    if (creationResult.status() != HttpStatus.CREATED.value()) {
      log.warn("Keycloak refused to create a user with status {}", creationResult.status());
      throw creationFailure(creationResult, keycloakUser.getUsername());
    }

    /* assign role user to the new user in keycloak, if not remove the created user */
    final String userName = keycloakUser.getUsername();
    try {
      assignUserRole(getUserRepresentationOrThrow(userName).getId(), keycloakUser.getRole());
    } catch (RuntimeException any) {
      // Any failure must remove the half-created user again before it is rethrown.
      log.error("Assigning the role to a new Keycloak user failed, removing the user again", any);
      removeUser(userName);
      throw any;
    }
  }

  /**
   * The exception for a user Keycloak did not create: a conflict and other client errors become 4xx
   * responses, anything else stays a server error.
   */
  private static RuntimeException creationFailure(
      KeycloakGateway.UserCreationResult creationResult, String username) {
    final HttpStatus status = HttpStatus.resolve(creationResult.status());
    if (status == HttpStatus.CONFLICT) {
      return new UsernameExistsException(username);
    }
    if (status != null && status.is4xxClientError()) {
      return new BadRequestException(KEYCLOAK_USER_REJECTED_ERROR);
    }
    return new WebApplicationException(creationResult.reasonPhrase(), creationResult.status());
  }

  /**
   * Removes a user from Keycloak.
   *
   * @param username the username of the user to remove
   */
  public void removeUser(String username) {
    final UserRepresentation userRepresentation = getUserRepresentationOrThrow(username);
    keycloakGateway.removeUser(userRepresentation.getId());
  }

  /**
   * Updates a user's editable profile names in Keycloak.
   *
   * @param keycloakId Keycloak's ID of the user to update, the {@code sub} claim of their tokens
   * @param firstName the first name to persist
   * @param lastName the last name to persist
   */
  @Transactional
  public void updateUserProfile(String keycloakId, String firstName, String lastName) {
    keycloakGateway.updateUserProfile(keycloakId, firstName, lastName);
  }

  /**
   * Verifies a user's password against Keycloak.
   *
   * @param username the username
   * @param password the password to verify
   * @throws jakarta.ws.rs.BadRequestException if the password is incorrect
   * @throws tools.vitruv.methodologist.exception.UncheckedRuntimeException for other authentication
   *     errors
   */
  @Transactional
  public void verifyUserPasswordOrThrow(String username, String password) {
    try {
      keycloakGateway.verifyPassword(username, password);
    } catch (NotAuthorizedException | BadRequestException wrongPasswordException) {
      throw new BadRequestException(USER_WRONG_PASSWORD_ERROR);
    } catch (WebApplicationException | ProcessingException e) {
      throw new UncheckedRuntimeException("Verifying the password with Keycloak failed", e);
    }
  }

  /**
   * Resets a user's password in Keycloak.
   *
   * @param username the username of the user
   * @param password the new password to set
   */
  @Transactional
  public void resetPassword(String username, String password) {
    final CredentialRepresentation credentialRepresentation =
        preparePasswordRepresentation(password, false);
    final UserRepresentation userRepresentation =
        keycloakGateway.findUser(username).orElseThrow(IndexOutOfBoundsException::new);
    keycloakGateway.resetPassword(userRepresentation.getId(), credentialRepresentation);
  }

  /**
   * Sends a reset password email to the user with instructions. Triggers Keycloak's built-in
   * password reset email workflow.
   *
   * @param username the username of the user to send reset email to
   */
  @Transactional
  public void sendResetPasswordEmail(String username) {
    final UserRepresentation userRepresentation =
        keycloakGateway.findUser(username).orElseThrow(IndexOutOfBoundsException::new);
    keycloakGateway.executeActionsEmail(userRepresentation.getId(), List.of("UPDATE_PASSWORD"));
  }

  /**
   * Retrieves a user's representation from Keycloak.
   *
   * @param username the username to look up
   * @return UserRepresentation of the found user
   * @throws tools.vitruv.methodologist.exception.NotFoundException if the user doesn't exist
   */
  private UserRepresentation getUserRepresentationOrThrow(String username) {
    return keycloakGateway
        .findUser(username)
        .orElseThrow(() -> new NotFoundException(USER_EMAIL_NOT_FOUND_ERROR));
  }

  /**
   * Sets a new password for a user in Keycloak. Similar to resetPassword but used in different
   * contexts.
   *
   * @param username the username of the user
   * @param password the new password to set
   */
  @Transactional
  public void setPassword(String username, String password) {
    final CredentialRepresentation credentialRepresentation =
        preparePasswordRepresentation(password, false);
    final UserRepresentation userRepresentation =
        keycloakGateway.findUser(username).orElseThrow(IndexOutOfBoundsException::new);
    keycloakGateway.resetPassword(userRepresentation.getId(), credentialRepresentation);
  }

  /**
   * Checks if a user exists in Keycloak.
   *
   * @param username the username to check
   * @return true if the user exists, false otherwise
   */
  @Transactional
  public Boolean existUser(String username) {
    return keycloakGateway.findUser(username).isPresent();
  }

  /**
   * Checks if a user with the given email exists in Keycloak.
   *
   * @param email the email to check
   * @return true if a user with exactly this email exists, false otherwise
   */
  @Transactional
  public boolean existUserByEmail(String email) {
    return keycloakGateway.findUserByEmail(email).isPresent();
  }

  /**
   * Finds the Keycloak user who has the given email now.
   *
   * @param email the email to look up, matched exactly
   * @return the user's Keycloak ID and username, or empty if no Keycloak user has the email
   */
  public Optional<KeycloakAccount> findAccountByEmail(String email) {
    return keycloakGateway
        .findUserByEmail(email)
        .map(user -> new KeycloakAccount(user.getId(), user.getUsername()));
  }

  /**
   * A Keycloak user's identity.
   *
   * @param id Keycloak's ID of the user, the {@code sub} claim of their tokens
   * @param username the user's username
   */
  public record KeycloakAccount(String id, String username) {}
}
