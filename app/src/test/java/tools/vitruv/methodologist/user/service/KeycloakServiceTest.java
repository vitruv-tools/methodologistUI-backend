package tools.vitruv.methodologist.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tools.vitruv.methodologist.messages.Error.KEYCLOAK_USER_REJECTED_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_WRONG_PASSWORD_ERROR;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.http.HttpStatus;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UncheckedRuntimeException;
import tools.vitruv.methodologist.exception.UsernameExistsException;
import tools.vitruv.methodologist.user.controller.dto.KeycloakUser;

class KeycloakServiceTest {

  private FakeKeycloakGateway keycloakGateway;
  private KeycloakService keycloakService;

  @BeforeEach
  void setUp() {
    keycloakGateway = new FakeKeycloakGateway();
    keycloakService = new KeycloakService(keycloakGateway);
  }

  @Test
  void assignUserRole_assignsRole_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.assignUserRole("alice", "USER");

    assertThat(keycloakGateway.assignedRoleUserId).isEqualTo("user-1");
    assertThat(keycloakGateway.assignedRole).isEqualTo("USER");
  }

  @Test
  void assignUserRole_throwsNotFound_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.assignUserRole("missing", "USER"))
        .isInstanceOf(NotFoundException.class);

    assertThat(keycloakGateway.assignedRole).isNull();
  }

  @Test
  void createUser_createsUserAndAssignsRole_whenKeycloakCreatesUser() {
    keycloakService.createUser(createKeycloakUser());

    final UserRepresentation createdUser = keycloakGateway.createdUserRepresentation;
    assertThat(createdUser.getUsername()).isEqualTo("alice");
    assertThat(createdUser.getEmail()).isEqualTo("alice@example.com");
    assertThat(createdUser.getFirstName()).isEqualTo("Alice");
    assertThat(createdUser.getLastName()).isEqualTo("Doe");
    assertThat(createdUser.isEnabled()).isTrue();
    assertThat(createdUser.getAttributes())
        .containsEntry(KeycloakService.USER_CONFIRMED, List.of("false"))
        .containsEntry(KeycloakService.ROLE_TYPE, List.of("USER"));
    assertThat(createdUser.getCredentials()).hasSize(1);
    assertThat(createdUser.getCredentials().get(0).getValue()).isEqualTo("p@ssw0rd");
    assertThat(createdUser.getCredentials().get(0).isTemporary()).isFalse();
    assertThat(keycloakGateway.assignedRoleUserId).isEqualTo("user-1");
    assertThat(keycloakGateway.assignedRole).isEqualTo("USER");
  }

  @Test
  void createUser_throwsBadRequest_whenKeycloakRejectsTheUserDetails() {
    keycloakGateway.creationResult =
        new KeycloakGateway.UserCreationResult(HttpStatus.BAD_REQUEST.value(), "Bad Request");
    final KeycloakUser keycloakUser = createKeycloakUser();

    assertThatThrownBy(() -> keycloakService.createUser(keycloakUser))
        .isInstanceOf(BadRequestException.class)
        .hasMessage(KEYCLOAK_USER_REJECTED_ERROR);

    assertThat(keycloakGateway.createdUserRepresentation).isNotNull();
    assertThat(keycloakGateway.assignedRole).isNull();
  }

  @Test
  void createUser_throwsUsernameExists_whenKeycloakReportsAConflict() {
    keycloakGateway.creationResult =
        new KeycloakGateway.UserCreationResult(HttpStatus.CONFLICT.value(), "Conflict");
    final KeycloakUser keycloakUser = createKeycloakUser();

    assertThatThrownBy(() -> keycloakService.createUser(keycloakUser))
        .isInstanceOf(UsernameExistsException.class);

    assertThat(keycloakGateway.assignedRole).isNull();
  }

  @Test
  void createUser_throwsServerError_whenKeycloakFails() {
    keycloakGateway.creationResult =
        new KeycloakGateway.UserCreationResult(
            HttpStatus.INTERNAL_SERVER_ERROR.value(), "Internal Server Error");
    final KeycloakUser keycloakUser = createKeycloakUser();

    assertThatThrownBy(() -> keycloakService.createUser(keycloakUser))
        .isInstanceOf(WebApplicationException.class)
        .isNotInstanceOf(ClientErrorException.class);

    assertThat(keycloakGateway.assignedRole).isNull();
  }

  @Test
  void createUser_removesCreatedUser_whenRoleAssignmentFails() {
    final RuntimeException roleError = new RuntimeException("role error");
    keycloakGateway.assignRoleException = roleError;
    final KeycloakUser keycloakUser = createKeycloakUser();

    assertThatThrownBy(() -> keycloakService.createUser(keycloakUser)).isSameAs(roleError);

    assertThat(keycloakGateway.removedUserIds).containsExactly("user-1");
  }

  @Test
  void removeUser_removesUser_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.removeUser("alice");

    assertThat(keycloakGateway.removedUserIds).containsExactly("user-1");
  }

  @Test
  void removeUser_throwsNotFound_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.removeUser("missing"))
        .isInstanceOf(NotFoundException.class);

    assertThat(keycloakGateway.removedUserIds).isEmpty();
  }

  @Test
  void updateUserProfile_updatesNames_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.updateUserProfile("alice", "Alicia", "Smith");

    assertThat(keycloakGateway.updatedUserId).isEqualTo("user-1");
    assertThat(keycloakGateway.updatedFirstName).isEqualTo("Alicia");
    assertThat(keycloakGateway.updatedLastName).isEqualTo("Smith");
  }

  @Test
  void updateUserProfile_throwsNotFound_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.updateUserProfile("missing", "Alicia", "Smith"))
        .isInstanceOf(NotFoundException.class);

    assertThat(keycloakGateway.updatedUserId).isNull();
  }

  @Test
  void verifyUserPasswordOrThrow_doesNotThrow_whenPasswordIsValid() {
    keycloakService.verifyUserPasswordOrThrow("alice", "correct-password");

    assertThat(keycloakGateway.verifiedUsername).isEqualTo("alice");
    assertThat(keycloakGateway.verifiedPassword).isEqualTo("correct-password");
  }

  @Test
  void verifyUserPasswordOrThrow_throwsBadRequest_whenPasswordIsWrong() {
    keycloakGateway.verifyPasswordException = new NotAuthorizedException("Bearer");

    assertThatThrownBy(() -> keycloakService.verifyUserPasswordOrThrow("alice", "wrong-password"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(USER_WRONG_PASSWORD_ERROR);
  }

  @Test
  void verifyUserPasswordOrThrow_throwsBadRequest_whenKeycloakReturnsInvalidGrant() {
    keycloakGateway.verifyPasswordException = new BadRequestException("invalid_grant");

    assertThatThrownBy(() -> keycloakService.verifyUserPasswordOrThrow("alice", "wrong-password"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(USER_WRONG_PASSWORD_ERROR);
  }

  @Test
  void verifyUserPasswordOrThrow_throwsUncheckedRuntime_withTheCause_whenKeycloakFails() {
    WebApplicationException serverError =
        new WebApplicationException("server error", HttpStatus.INTERNAL_SERVER_ERROR.value());
    keycloakGateway.verifyPasswordException = serverError;

    assertThatThrownBy(() -> keycloakService.verifyUserPasswordOrThrow("alice", "password"))
        .isInstanceOf(UncheckedRuntimeException.class)
        .hasCause(serverError);
  }

  @Test
  void verifyUserPasswordOrThrow_throwsUncheckedRuntime_withTheCause_whenKeycloakIsUnreachable() {
    ProcessingException connectionError = new ProcessingException("connection refused");
    keycloakGateway.verifyPasswordException = connectionError;

    assertThatThrownBy(() -> keycloakService.verifyUserPasswordOrThrow("alice", "password"))
        .isInstanceOf(UncheckedRuntimeException.class)
        .hasCause(connectionError);
  }

  @Test
  void verifyUserPasswordOrThrow_doesNotWrapUnexpectedRuntimeExceptions() {
    IllegalStateException unexpected = new IllegalStateException("unexpected");
    keycloakGateway.verifyPasswordException = unexpected;

    assertThatThrownBy(() -> keycloakService.verifyUserPasswordOrThrow("alice", "password"))
        .isSameAs(unexpected);
  }

  @Test
  void resetPassword_resetsPassword_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.resetPassword("alice", "new-password");

    final CredentialRepresentation credentialRepresentation =
        keycloakGateway.resetPasswordCredential;
    assertThat(keycloakGateway.resetPasswordUserId).isEqualTo("user-1");
    assertThat(credentialRepresentation.getType()).isEqualTo(CredentialRepresentation.PASSWORD);
    assertThat(credentialRepresentation.getValue()).isEqualTo("new-password");
    assertThat(credentialRepresentation.isTemporary()).isFalse();
  }

  @Test
  void resetPassword_throwsIndexOutOfBounds_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.resetPassword("missing", "new-password"))
        .isInstanceOf(IndexOutOfBoundsException.class);

    assertThat(keycloakGateway.resetPasswordCredential).isNull();
  }

  @Test
  void sendResetPasswordEmail_sendsUpdatePasswordEmail_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.sendResetPasswordEmail("alice");

    assertThat(keycloakGateway.actionsEmailUserId).isEqualTo("user-1");
    assertThat(keycloakGateway.actionsEmailActions).containsExactly("UPDATE_PASSWORD");
  }

  @Test
  void sendResetPasswordEmail_throwsIndexOutOfBounds_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.sendResetPasswordEmail("missing"))
        .isInstanceOf(IndexOutOfBoundsException.class);

    assertThat(keycloakGateway.actionsEmailActions).isEmpty();
  }

  @Test
  void setPassword_resetsPassword_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    keycloakService.setPassword("alice", "new-password");

    final CredentialRepresentation credentialRepresentation =
        keycloakGateway.resetPasswordCredential;
    assertThat(keycloakGateway.resetPasswordUserId).isEqualTo("user-1");
    assertThat(credentialRepresentation.getType()).isEqualTo(CredentialRepresentation.PASSWORD);
    assertThat(credentialRepresentation.getValue()).isEqualTo("new-password");
    assertThat(credentialRepresentation.isTemporary()).isFalse();
  }

  @Test
  void setPassword_throwsIndexOutOfBounds_whenUserDoesNotExist() {
    assertThatThrownBy(() -> keycloakService.setPassword("missing", "new-password"))
        .isInstanceOf(IndexOutOfBoundsException.class);

    assertThat(keycloakGateway.resetPasswordCredential).isNull();
  }

  @Test
  void existUser_returnsTrue_whenUserExists() {
    keycloakGateway.addUser("alice", "user-1");

    final Boolean result = keycloakService.existUser("alice");

    assertThat(result).isTrue();
  }

  @Test
  void existUser_returnsFalse_whenUserDoesNotExist() {
    final Boolean result = keycloakService.existUser("missing");

    assertThat(result).isFalse();
  }

  @Test
  void existUserByEmail_returnsTrue_whenEmailExists() {
    keycloakGateway.addUser("alice", "alice@example.com", "user-1");

    final boolean result = keycloakService.existUserByEmail("alice@example.com");

    assertThat(result).isTrue();
  }

  @Test
  void existUserByEmail_returnsFalse_whenEmailDoesNotExist() {
    keycloakGateway.addUser("alice", "alice@example.com", "user-1");

    final boolean result = keycloakService.existUserByEmail("missing@example.com");

    assertThat(result).isFalse();
  }

  @Test
  void preparePasswordRepresentation_returnsPasswordCredential() {
    final CredentialRepresentation credentialRepresentation =
        keycloakService.preparePasswordRepresentation("password", true);

    assertThat(credentialRepresentation.getType()).isEqualTo(CredentialRepresentation.PASSWORD);
    assertThat(credentialRepresentation.getValue()).isEqualTo("password");
    assertThat(credentialRepresentation.isTemporary()).isTrue();
  }

  private KeycloakUser createKeycloakUser() {
    return KeycloakUser.builder()
        .username("alice")
        .email("alice@example.com")
        .firstName("Alice")
        .lastName("Doe")
        .password("p@ssw0rd")
        .role("USER")
        .build();
  }

  private static final class FakeKeycloakGateway implements KeycloakGateway {

    private final Map<String, UserRepresentation> usersByUsername = new HashMap<>();
    private final List<String> removedUserIds = new ArrayList<>();
    private final List<String> actionsEmailActions = new ArrayList<>();

    private UserCreationResult creationResult =
        new UserCreationResult(HttpStatus.CREATED.value(), "Created");
    private RuntimeException assignRoleException;
    private RuntimeException verifyPasswordException;
    private UserRepresentation createdUserRepresentation;
    private String updatedUserId;
    private String updatedFirstName;
    private String updatedLastName;
    private String assignedRoleUserId;
    private String assignedRole;
    private String verifiedUsername;
    private String verifiedPassword;
    private String resetPasswordUserId;
    private CredentialRepresentation resetPasswordCredential;
    private String actionsEmailUserId;

    @Override
    public UserCreationResult createUser(UserRepresentation userRepresentation) {
      createdUserRepresentation = userRepresentation;
      if (creationResult.status() == HttpStatus.CREATED.value()) {
        addUser(userRepresentation.getUsername(), "user-1");
      }
      return creationResult;
    }

    @Override
    public Optional<UserRepresentation> findUser(String username) {
      return Optional.ofNullable(usersByUsername.get(username));
    }

    @Override
    public Optional<UserRepresentation> findUserByEmail(String email) {
      return usersByUsername.values().stream()
          .filter(userRepresentation -> email.equals(userRepresentation.getEmail()))
          .findFirst();
    }

    @Override
    public void assignRealmRole(String userId, String role) {
      if (assignRoleException != null) {
        throw assignRoleException;
      }
      assignedRoleUserId = userId;
      assignedRole = role;
    }

    @Override
    public void removeUser(String userId) {
      removedUserIds.add(userId);
      usersByUsername
          .values()
          .removeIf(userRepresentation -> userId.equals(userRepresentation.getId()));
    }

    @Override
    public void updateUserProfile(String userId, String firstName, String lastName) {
      updatedUserId = userId;
      updatedFirstName = firstName;
      updatedLastName = lastName;
    }

    @Override
    public void verifyPassword(String username, String password) {
      verifiedUsername = username;
      verifiedPassword = password;
      if (verifyPasswordException != null) {
        throw verifyPasswordException;
      }
    }

    @Override
    public void resetPassword(String userId, CredentialRepresentation credentialRepresentation) {
      resetPasswordUserId = userId;
      resetPasswordCredential = credentialRepresentation;
    }

    @Override
    public void executeActionsEmail(String userId, List<String> actions) {
      actionsEmailUserId = userId;
      actionsEmailActions.clear();
      actionsEmailActions.addAll(actions);
    }

    private void addUser(String username, String userId) {
      addUser(username, null, userId);
    }

    private void addUser(String username, String email, String userId) {
      final UserRepresentation userRepresentation = new UserRepresentation();
      userRepresentation.setUsername(username);
      userRepresentation.setEmail(email);
      userRepresentation.setId(userId);
      usersByUsername.put(username, userRepresentation);
    }
  }
}
