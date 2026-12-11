package tools.vitruv.methodologist.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.Assert.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;
import static tools.vitruv.methodologist.messages.Error.USER_EMAIL_NOT_FOUND_ERROR;
import static tools.vitruv.methodologist.messages.Error.USER_WRONG_PASSWORD_ERROR;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.ws.rs.BadRequestException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.bcrypt.BCrypt;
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

@ExtendWith(MockitoExtension.class)
class UserServiceTest {
  private static final String KEYCLOAK_ID = "4f2a0c1e-8b7d-4e3a-9c6f-1d2e3f4a5b6c";

  @Mock private UserMapper userMapper;
  @Mock private UserRepository userRepository;
  @Mock private KeycloakService keycloakService;
  @Mock private KeycloakApiHandler keycloakApiHandler;
  @Mock private SmtpMailService mailService;
  @Mock private VsumInvitationService vsumInvitationService;
  @Mock private ApplicationEventPublisher applicationEventPublisher;

  private UserService userService;

  private PostAccessTokenRequest accessReq;
  private PostAccessTokenByRefreshTokenRequest refreshReq;
  private UserWebToken userWebToken;

  @BeforeEach
  void setUp() {
    accessReq = new PostAccessTokenRequest("alice", "p@ssw0rd");
    refreshReq = new PostAccessTokenByRefreshTokenRequest("refresh-123");
    userWebToken =
        new UserWebToken(
            "access-abc",
            "refresh-xyz",
            3600,
            86400,
            "Bearer",
            0,
            "session-1",
            "openid profile email");

    int ttlMinutes = 5;

    userService =
        new UserService(
            userMapper,
            userRepository,
            keycloakService,
            keycloakApiHandler,
            mailService,
            vsumInvitationService,
            applicationEventPublisher,
            ttlMinutes);
  }

  @Test
  void getAccessToken_returnsUserWebToken_onSuccess() {
    KeycloakWebToken keycloakToken =
        new tools.vitruv.methodologist.apihandler.dto.response.KeycloakWebToken();
    when(keycloakApiHandler.getAccessTokenOrThrow("alice", "p@ssw0rd")).thenReturn(keycloakToken);
    when(userMapper.toUserWebToken(keycloakToken)).thenReturn(userWebToken);

    UserWebToken result = userService.getAccessToken(accessReq);

    assertThat(result).isEqualTo(userWebToken);
    verify(keycloakApiHandler).getAccessTokenOrThrow("alice", "p@ssw0rd");
    verify(userMapper).toUserWebToken(keycloakToken);
  }

  @Test
  void getAccessToken_throwsUnauthorized_onAnyError() {
    when(keycloakApiHandler.getAccessTokenOrThrow("alice", "p@ssw0rd"))
        .thenThrow(new RuntimeException("boom"));

    assertThatThrownBy(() -> userService.getAccessToken(accessReq))
        .isInstanceOf(UnauthorizedException.class);
  }

  @Test
  void getAccessTokenByRefreshToken_returnsUserWebToken_onSuccess() {
    KeycloakWebToken keycloakToken =
        new tools.vitruv.methodologist.apihandler.dto.response.KeycloakWebToken();
    when(keycloakApiHandler.getAccessTokenByRefreshToken("refresh-123")).thenReturn(keycloakToken);
    when(userMapper.toUserWebToken(keycloakToken)).thenReturn(userWebToken);

    UserWebToken result = userService.getAccessTokenByRefreshToken(refreshReq);

    assertThat(result).isEqualTo(userWebToken);
    verify(keycloakApiHandler).getAccessTokenByRefreshToken("refresh-123");
    verify(userMapper).toUserWebToken(keycloakToken);
  }

  @Test
  void getAccessTokenByRefreshToken_throwsUnauthorized_onAnyError() {
    when(keycloakApiHandler.getAccessTokenByRefreshToken("refresh-123"))
        .thenThrow(new RuntimeException("token invalid"));

    assertThatThrownBy(() -> userService.getAccessTokenByRefreshToken(refreshReq))
        .isInstanceOf(UnauthorizedException.class);
  }

  @Test
  void create_persistsUser_andCreatesKeycloakUser_whenEmailFree() {
    when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.empty());

    User entity = new User();
    entity.setFirstName("Alice");
    entity.setLastName("Doe");
    entity.setEmail("alice@example.com");
    entity.setUsername("alice");
    entity.setRoleType(tools.vitruv.methodologist.user.RoleType.USER);

    when(userMapper.toUser(any(UserPostRequest.class))).thenReturn(entity);

    UserPostRequest req =
        UserPostRequest.builder()
            .firstName("Alice")
            .lastName("Doe")
            .email("alice@example.com")
            .username("alice")
            .password("p@ssw0rd")
            .roleType(tools.vitruv.methodologist.user.RoleType.USER)
            .build();

    User result = userService.create(req);

    assertThat(result).isEqualTo(entity);
    verify(keycloakService).createUser(any(KeycloakUser.class));

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());
    assertThat(savedCaptor.getValue().getEmail()).isEqualTo("alice@example.com");
    assertThat(savedCaptor.getValue().getOtpSecret()).isNotNull();
  }

  @Test
  void create_throwsEmailExists_whenEmailAlreadyUsed() {
    UserPostRequest req =
        UserPostRequest.builder()
            .email("alice@example.com")
            .username("alice")
            .password("x")
            .roleType(tools.vitruv.methodologist.user.RoleType.USER)
            .build();

    when(userRepository.findByEmailIgnoreCase("alice@example.com"))
        .thenReturn(Optional.of(new User()));

    assertThatThrownBy(() -> userService.create(req)).isInstanceOf(EmailExistsException.class);

    verify(userMapper, never()).toUser(any());
    verify(keycloakService, never()).createUser(any());
    verify(userRepository, never()).save(any());
  }

  @Test
  void create_throwsEmailExists_whenEmailAlreadyExistInKeycloak() {
    UserPostRequest req =
        UserPostRequest.builder()
            .email("alice@example.com")
            .username("alice")
            .password("x")
            .roleType(tools.vitruv.methodologist.user.RoleType.USER)
            .build();

    when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.empty());

    when(keycloakService.existUserByEmail("alice@example.com")).thenReturn(true);

    assertThatThrownBy(() -> userService.create(req)).isInstanceOf(EmailExistsException.class);

    verify(userMapper, never()).toUser(any());
    verify(keycloakService, never()).createUser(any());
    verify(userRepository, never()).save(any());
  }

  @Test
  void create_throwsUsernameExists_whenUsernameAlreadyUsed() {
    UserPostRequest req = signUpRequest();
    when(userRepository.existsByUsernameIgnoreCase("alice")).thenReturn(true);

    assertThatThrownBy(() -> userService.create(req)).isInstanceOf(UsernameExistsException.class);

    verify(userMapper, never()).toUser(any());
    verify(keycloakService, never()).createUser(any());
    verify(userRepository, never()).save(any());
    verifyNoInteractions(mailService);
  }

  @Test
  void create_throwsUsernameExists_whenUsernameAlreadyExistsInKeycloak() {
    UserPostRequest req = signUpRequest();
    when(keycloakService.existUser("alice")).thenReturn(true);

    assertThatThrownBy(() -> userService.create(req)).isInstanceOf(UsernameExistsException.class);

    verify(keycloakService, never()).createUser(any());
    verify(userRepository, never()).save(any());
    verifyNoInteractions(mailService);
  }

  @Test
  void create_sendsOtp_onlyAfterTheKeycloakUserIsCreated() {
    when(userMapper.toUser(any(UserPostRequest.class))).thenReturn(signUpUser());

    userService.create(signUpRequest());

    InOrder inOrder = inOrder(keycloakService, mailService);
    inOrder.verify(keycloakService).createUser(any(KeycloakUser.class));
    inOrder
        .verify(mailService)
        .sendOtpMail(eq("alice@example.com"), eq("Doe"), anyString(), anyInt());
  }

  @Test
  void create_sendsNoOtp_whenKeycloakRejectsTheUser() {
    when(userMapper.toUser(any(UserPostRequest.class))).thenReturn(signUpUser());
    UsernameExistsException rejection = new UsernameExistsException("alice");
    doThrow(rejection).when(keycloakService).createUser(any(KeycloakUser.class));
    UserPostRequest req = signUpRequest();

    assertThatThrownBy(() -> userService.create(req)).isSameAs(rejection);

    verifyNoInteractions(mailService);
  }

  @Test
  void create_removesTheKeycloakUserAgain_whenTheOtpMailFails() {
    when(userMapper.toUser(any(UserPostRequest.class))).thenReturn(signUpUser());
    RuntimeException mailFailure = new RuntimeException("smtp down");
    doThrow(mailFailure).when(mailService).sendOtpMail(any(), any(), any(), anyInt());
    UserPostRequest req = signUpRequest();

    assertThatThrownBy(() -> userService.create(req)).isSameAs(mailFailure);

    verify(keycloakService).removeUser("alice");
  }

  @Test
  void create_keepsTheMailFailure_whenRemovingTheKeycloakUserAlsoFails() {
    when(userMapper.toUser(any(UserPostRequest.class))).thenReturn(signUpUser());
    RuntimeException mailFailure = new RuntimeException("smtp down");
    RuntimeException removalFailure = new RuntimeException("keycloak down");
    doThrow(mailFailure).when(mailService).sendOtpMail(any(), any(), any(), anyInt());
    doThrow(removalFailure).when(keycloakService).removeUser("alice");
    UserPostRequest req = signUpRequest();

    assertThatThrownBy(() -> userService.create(req))
        .isSameAs(mailFailure)
        .satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(removalFailure));
  }

  private static UserPostRequest signUpRequest() {
    return UserPostRequest.builder()
        .firstName("Alice")
        .lastName("Doe")
        .email("alice@example.com")
        .username("alice")
        .password("p@ssw0rd")
        .roleType(RoleType.USER)
        .build();
  }

  private static User signUpUser() {
    User user = new User();
    user.setFirstName("Alice");
    user.setLastName("Doe");
    user.setEmail("alice@example.com");
    user.setUsername("alice");
    user.setRoleType(RoleType.USER);
    return user;
  }

  @Test
  void update_appliesChanges_andSaves_whenUpdatingOwnAccount() {
    long id = 42L;
    User existing = new User();
    existing.setId(id);
    existing.setEmail("alice@example.com");
    existing.setUsername("alice");

    UserPutRequest put = UserPutRequest.builder().firstName("Alicia").lastName("Doe").build();

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("alice@example.com"))
        .thenReturn(Optional.of(existing));
    doAnswer(
            invocation -> {
              User user = invocation.getArgument(1);
              user.setFirstName(put.getFirstName());
              user.setLastName(put.getLastName());
              return null;
            })
        .when(userMapper)
        .updateByUserPutRequest(put, existing);

    User result = userService.update("alice@example.com", id, put);

    assertThat(result).isSameAs(existing);
    verify(userMapper).updateByUserPutRequest(eq(put), eq(existing));
    verify(keycloakService).updateUserProfile("alice", "Alicia", "Doe");
    verify(userRepository).save(existing);
  }

  @Test
  void update_propagatesKeycloakError_andDoesNotSave() {
    long id = 42L;
    User existing = new User();
    existing.setId(id);
    existing.setEmail("alice@example.com");
    existing.setUsername("alice");
    UserPutRequest put = UserPutRequest.builder().firstName("Alicia").lastName("Doe").build();

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("alice@example.com"))
        .thenReturn(Optional.of(existing));
    doAnswer(
            invocation -> {
              User user = invocation.getArgument(1);
              user.setFirstName(put.getFirstName());
              user.setLastName(put.getLastName());
              return null;
            })
        .when(userMapper)
        .updateByUserPutRequest(put, existing);
    doThrow(new RuntimeException("Keycloak service down"))
        .when(keycloakService)
        .updateUserProfile("alice", "Alicia", "Doe");

    assertThatThrownBy(() -> userService.update("alice@example.com", id, put))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Keycloak service down");

    verify(userRepository, never()).save(any());
  }

  @Test
  void update_throwsAccessDenied_forAnotherUsersId_withoutLookingItUp() {
    User caller = activeUser(42L, "alice@example.com");
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("alice@example.com"))
        .thenReturn(Optional.of(caller));
    UserPutRequest put = UserPutRequest.builder().firstName("Changed").lastName("X").build();

    // The same answer whether user 8 exists or not, so IDs cannot be probed.
    assertThatThrownBy(() -> userService.update("alice@example.com", 8L, put))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessage(USER_DOES_NOT_HAVE_ACCESS);

    verify(userRepository, never()).findByIdAndRemovedAtIsNull(any());
    verify(userMapper, never()).updateByUserPutRequest(any(), any());
    verify(keycloakService, never()).updateUserProfile(any(), any(), any());
    verify(userRepository, never()).save(any());
  }

  @Test
  void update_throwsAccessDenied_whenCallerHasNoActiveAccount() {
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("ghost@example.com"))
        .thenReturn(Optional.empty());
    UserPutRequest put = UserPutRequest.builder().build();

    assertThatThrownBy(() -> userService.update("ghost@example.com", 42L, put))
        .isInstanceOf(AccessDeniedException.class);

    verify(userRepository, never()).save(any());
  }

  @Test
  void findByEmail_returnsMappedResponse_whenUserExists() {
    long id = 1L;
    String callerEmail = "dummy@dummy.com";
    User user = new User();
    user.setId(id);
    UserResponse resp = UserResponse.builder().id(id).build();

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.of(user));
    when(userMapper.toUserResponse(user)).thenReturn(resp);

    UserResponse result = userService.findByEmail(callerEmail);

    assertThat(result).isEqualTo(resp);
  }

  @Test
  void findByEmail_throwsNotFound_whenUserMissing() {
    String callerEmail = "dummy@dummy.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> userService.findByEmail(callerEmail))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void remove_setsRemovedAt_andSaves_whenRemovingOwnAccount() {
    long id = 11L;
    User user = activeUser(id, "bob@example.com");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("bob@example.com"))
        .thenReturn(Optional.of(user));

    User result = userService.remove("bob@example.com", id);

    assertThat(result).isSameAs(user);
    assertThat(user.getRemovedAt()).isNotNull();
    assertThat(user.getRemovedAt()).isBeforeOrEqualTo(Instant.now());
    verify(userRepository).save(user);
  }

  @Test
  void remove_publishesTheRemovalOfTheUser_afterMarkingItRemoved() {
    long id = 11L;
    User user = activeUser(id, "bob@example.com");
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("bob@example.com"))
        .thenReturn(Optional.of(user));
    doAnswer(
            invocation -> {
              assertThat(user.getRemovedAt()).isNotNull();
              return null;
            })
        .when(applicationEventPublisher)
        .publishEvent(any(Object.class));

    userService.remove("bob@example.com", id);

    verify(applicationEventPublisher).publishEvent(new UserRemovedEvent(id));
  }

  @Test
  void remove_throwsAccessDenied_forAnotherUsersId_withoutLookingItUp() {
    User caller = activeUser(11L, "bob@example.com");
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull("bob@example.com"))
        .thenReturn(Optional.of(caller));

    assertThatThrownBy(() -> userService.remove("bob@example.com", 77L))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessage(USER_DOES_NOT_HAVE_ACCESS);

    assertThat(caller.getRemovedAt()).isNull();
    verify(userRepository, never()).findByIdAndRemovedAtIsNull(any());
    verify(userRepository, never()).save(any());
    verifyNoInteractions(applicationEventPublisher);
  }

  private static User activeUser(long id, String email) {
    User user = new User();
    user.setId(id);
    user.setEmail(email);
    return user;
  }

  @Test
  void searchUserByNameAndEmail_returnsAllExcludingCaller_whenQueryBlank() {
    String callerEmail = "caller@example.com";
    User caller = new User();
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.of(caller));

    User u1 = new User();
    u1.setId(1L);
    User u2 = new User();
    u2.setId(2L);
    Pageable pageable = PageRequest.of(0, 10);
    when(userRepository.findAllExcludingEmailOrderByName(callerEmail, pageable))
        .thenReturn(List.of(u1, u2));

    UserResponse r1 = UserResponse.builder().id(1L).build();
    UserResponse r2 = UserResponse.builder().id(2L).build();
    when(userMapper.toUserResponse(u1)).thenReturn(r1);
    when(userMapper.toUserResponse(u2)).thenReturn(r2);

    List<UserResponse> result = userService.searchUserByNameAndEmail(callerEmail, "  ", pageable);

    assertThat(result).containsExactly(r1, r2);
    verify(userRepository).findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail);
    verify(userRepository).findAllExcludingEmailOrderByName(callerEmail, pageable);
    verify(userRepository, never()).searchByNameOrEmailExcludingCaller(any(), any(), any());
  }

  @Test
  void searchUserByNameAndEmail_searchesByNameOrEmail_whenQueryProvided() {
    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.of(new User()));

    User u1 = new User();
    u1.setId(10L);
    String query = "ali";
    Pageable pageable = PageRequest.of(1, 5);
    when(userRepository.searchByNameOrEmailExcludingCaller(callerEmail, query, pageable))
        .thenReturn(List.of(u1));

    UserResponse r1 = UserResponse.builder().id(10L).build();
    when(userMapper.toUserResponse(u1)).thenReturn(r1);

    List<UserResponse> result = userService.searchUserByNameAndEmail(callerEmail, query, pageable);

    assertThat(result).containsExactly(r1);
    verify(userRepository).findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail);
    verify(userRepository).searchByNameOrEmailExcludingCaller(callerEmail, query, pageable);
    verify(userRepository, never()).findAllExcludingEmailOrderByName(any(), any());
  }

  @Test
  void searchUserByNameAndEmail_trimsQuery_beforeSearching() {
    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.of(new User()));

    User u = new User();
    u.setId(5L);
    String trimmed = "Alice@example.com";
    Pageable pageable = PageRequest.of(0, 20);
    when(userRepository.searchByNameOrEmailExcludingCaller(callerEmail, trimmed, pageable))
        .thenReturn(List.of(u));

    UserResponse r = UserResponse.builder().id(5L).build();
    when(userMapper.toUserResponse(u)).thenReturn(r);

    String rawQuery = "  Alice@example.com  ";
    List<UserResponse> result =
        userService.searchUserByNameAndEmail(callerEmail, rawQuery, pageable);

    assertThat(result).containsExactly(r);
    verify(userRepository).searchByNameOrEmailExcludingCaller(callerEmail, trimmed, pageable);
  }

  @Test
  void searchUserByNameAndEmail_throwsNotFound_whenCallerMissing() {
    String callerEmail = "missing@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(callerEmail))
        .thenReturn(Optional.empty());

    Pageable pageable = PageRequest.of(0, 10);
    assertThatThrownBy(() -> userService.searchUserByNameAndEmail(callerEmail, "any", pageable))
        .isInstanceOf(NotFoundException.class);

    verify(userRepository, never()).findAllExcludingEmailOrderByName(any(), any());
    verify(userRepository, never()).searchByNameOrEmailExcludingCaller(any(), any(), any());
  }

  @Test
  void generateOtp_returnsValidResult() {
    Duration ttl = Duration.ofMinutes(5);

    UserService.OtpResult otpResult = userService.generateOtp(ttl);

    assertNotNull(otpResult);
    assertNotNull(otpResult.code());
    assertNotNull(otpResult.hash());
    assertNotNull(otpResult.expiresAt());
  }

  @Test
  void generateOtp_codeIsSixDigits_numeric_andAllowsLeadingZeros() {
    UserService.OtpResult otpResult = userService.generateOtp(Duration.ofMinutes(5));

    assertTrue(otpResult.code().matches("\\d{6}"));
  }

  @Test
  void generateOtp_hashMatchesCode_bcryptCheckPasses() {
    UserService.OtpResult otpResult = userService.generateOtp(Duration.ofMinutes(5));

    assertTrue(BCrypt.checkpw(otpResult.code(), otpResult.hash()));
  }

  @Test
  void generateOtp_expiresAt_isNowPlusTtlWithinTolerance() {
    Duration ttl = Duration.ofSeconds(30);

    Instant before = Instant.now();
    UserService.OtpResult otpResult = userService.generateOtp(ttl);
    Instant after = Instant.now();

    Instant minExpected = before.plus(ttl);
    Instant maxExpected = after.plus(ttl);

    assertFalse(otpResult.expiresAt().isBefore(minExpected));
    assertFalse(otpResult.expiresAt().isAfter(maxExpected));
  }

  @Test
  void generateOtp_ttlZero_expiresAtIsNowWithinTolerance() {
    Duration ttl = Duration.ZERO;

    Instant before = Instant.now();
    UserService.OtpResult otpResult = userService.generateOtp(ttl);
    Instant after = Instant.now();

    assertFalse(otpResult.expiresAt().isBefore(before));
    assertFalse(otpResult.expiresAt().isAfter(after));
  }

  @Test
  void generateOtp_negativeTtl_expiresAtInPast() {
    Duration ttl = Duration.ofSeconds(-10);

    Instant before = Instant.now();
    UserService.OtpResult otpResult = userService.generateOtp(ttl);

    assertTrue(otpResult.expiresAt().isBefore(before));
  }

  @Test
  void generateOtp_nullTtl_throwsException() {
    assertThrows(NullPointerException.class, () -> userService.generateOtp(null));
  }

  @Test
  void generateOtp_twoCalls_shouldDiffer_mostOfTheTime() {
    UserService.OtpResult otpResultA = userService.generateOtp(Duration.ofMinutes(5));
    UserService.OtpResult otpResultB = userService.generateOtp(Duration.ofMinutes(5));

    assertNotEquals(otpResultA.code(), otpResultB.code());
    assertNotEquals(otpResultA.hash(), otpResultB.hash());
    assertNotEquals(otpResultA.expiresAt(), otpResultB.expiresAt());
  }

  @Test
  void verifyOtp_setsVerifiedTrue_andSaves_whenCodeValidAndNotExpired() {
    User user = new User();
    user.setVerified(false);
    user.setOtpExpiresAt(Instant.now().plusSeconds(60));
    user.setOtpSecret(BCrypt.hashpw("123456", BCrypt.gensalt()));

    UserPutVerifyRequest req = new UserPutVerifyRequest();
    req.setInputCode("123456");

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.of(user));

    userService.verifyOtp(callerEmail, req);

    assertThat(user.getVerified()).isTrue();
    verify(userRepository).save(user);
  }

  @Test
  void verifyOtp_throwsAccessDenied_whenUserNotFoundOrAlreadyVerified() {
    UserPutVerifyRequest req = new UserPutVerifyRequest();
    req.setInputCode("123456");

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> userService.verifyOtp(callerEmail, req))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(USER_DOES_NOT_HAVE_ACCESS);

    verify(userRepository, never()).save(any());
  }

  @Test
  void verifyOtp_throwsValidationCodeExpired_whenOtpExpired() {

    User user = new User();
    user.setVerified(false);
    user.setOtpExpiresAt(Instant.now().minusSeconds(1));
    user.setOtpSecret(BCrypt.hashpw("123456", BCrypt.gensalt()));

    UserPutVerifyRequest req = new UserPutVerifyRequest();
    req.setInputCode("123456");

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.of(user));

    assertThatThrownBy(() -> userService.verifyOtp(callerEmail, req))
        .isInstanceOf(ValidationCodeExpiredException.class);

    verify(userRepository, never()).save(any());
  }

  @Test
  void verifyOtp_throwsVerificationCodeException_whenCodeInvalid() {

    User user = new User();
    user.setVerified(false);
    user.setOtpExpiresAt(Instant.now().plusSeconds(60));
    user.setOtpSecret(BCrypt.hashpw("123456", BCrypt.gensalt()));

    UserPutVerifyRequest req = new UserPutVerifyRequest();
    req.setInputCode("000000");

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.of(user));

    assertThatThrownBy(() -> userService.verifyOtp(callerEmail, req))
        .isInstanceOf(VerificationCodeException.class);

    verify(userRepository, never()).save(any());
  }

  @Test
  void resendOtp_generatesNewOtp_andSaves_whenExpired() {

    User user = new User();
    user.setVerified(false);
    user.setOtpExpiresAt(Instant.now().minusSeconds(10));
    user.setEmail("caller@example.com");
    user.setLastName("dummy");

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.of(user));

    UserService spyService = spy(userService);
    UserService.OtpResult otp =
        new UserService.OtpResult(
            "123456", BCrypt.hashpw("123456", BCrypt.gensalt()), Instant.now().plusSeconds(300));

    doReturn(otp).when(spyService).generateOtp(any());
    doNothing().when(spyService).sendOtp(anyString(), anyString(), anyString(), anyInt());

    spyService.resendOtp(callerEmail);

    assertThat(user.getOtpSecret()).isEqualTo(otp.hash());
    assertThat(user.getOtpExpiresAt()).isEqualTo(otp.expiresAt());
    verify(userRepository).save(user);
  }

  @Test
  void resendOtp_throwsAccessDenied_whenUserNotFoundOrAlreadyVerified() {
    String callerEmail = "caller@example.com";

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> userService.resendOtp(callerEmail))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(USER_DOES_NOT_HAVE_ACCESS);

    verify(userRepository, never()).save(any());
  }

  @Test
  void resendOtp_throwsValidationCodeNotExpiredYet_whenOtpStillValid() {

    User user = new User();
    user.setVerified(false);
    user.setOtpExpiresAt(Instant.now().plusSeconds(60));

    String callerEmail = "caller@example.com";
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNullAndVerifiedIsFalse(callerEmail))
        .thenReturn(Optional.of(user));

    assertThatThrownBy(() -> userService.resendOtp(callerEmail))
        .isInstanceOf(ValidationCodeNotExpiredYetException.class);

    verify(userRepository, never()).save(any());
  }

  @Test
  void forgotPassword_setsNewPassword_andSendsEmail_whenUserExists() {
    String email = "caller@example.com";

    User user = new User();
    user.setEmail(email);
    user.setUsername("kc-user-1");
    user.setLastName("dummy");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));

    UserService spyService = spy(userService);

    UserPostForgotPasswordRequest userPostForgotPasswordRequest =
        UserPostForgotPasswordRequest.builder().email(email).build();
    spyService.forgotPassword(userPostForgotPasswordRequest);

    verify(keycloakService).setPassword(eq(user.getUsername()), anyString());
  }

  @Test
  void forgotPassword_throwsNotFound_whenUserMissing() {
    String email = "missing@example.com";

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.empty());

    UserPostForgotPasswordRequest userPostForgotPasswordRequest =
        UserPostForgotPasswordRequest.builder().email(email).build();
    assertThatThrownBy(() -> userService.forgotPassword(userPostForgotPasswordRequest))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(USER_EMAIL_NOT_FOUND_ERROR);

    verify(keycloakService, never()).setPassword(anyString(), anyString());
    verify(mailService, never()).sendForgotPasswordMail(any(), any(), any());
  }

  @Test
  void forgotPassword_propagates_whenMailjetFails_afterKeycloakPasswordSet() {
    String email = "caller@example.com";

    User user = new User();
    user.setEmail(email);
    user.setUsername("kc-user-1");
    user.setLastName("dummy");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));

    UserService spyService = spy(userService);

    doThrow(new RuntimeException("Mailjet failed"))
        .when(mailService)
        .sendForgotPasswordMail(any(), any(), any());

    UserPostForgotPasswordRequest userPostForgotPasswordRequest =
        UserPostForgotPasswordRequest.builder().email(email).build();
    user.setId(7L);
    List<ILoggingEvent> logs =
        logsOf(
            () ->
                assertThatThrownBy(() -> spyService.forgotPassword(userPostForgotPasswordRequest))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("Mailjet failed"));

    verify(keycloakService).setPassword(eq(user.getUsername()), anyString());
    // the password was reset in Keycloak, so the reset is recorded although the mail failed
    assertThat(logs)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly("Password of user 7 was reset");
  }

  @Test
  void changePassword_setsPassword_whenUserExists() {
    String email = "caller@example.com";

    User user = new User();
    user.setEmail(email);
    user.setUsername("kc-user-1");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));

    UserPutChangePasswordRequest req = new UserPutChangePasswordRequest();
    req.setCurrentPassword("CurrentPass#12345");
    req.setNewPassword("StrongPass#12345");

    when(keycloakApiHandler.getAccessTokenOrThrow(user.getUsername(), req.getCurrentPassword()))
        .thenReturn(new KeycloakWebToken());

    userService.changePassword(email, req);

    verify(keycloakApiHandler).getAccessTokenOrThrow(user.getUsername(), req.getCurrentPassword());
    verify(keycloakService).setPassword(user.getUsername(), req.getNewPassword());
  }

  @Test
  void changePassword_throwsNotFound_whenUserMissing() {
    String email = "missing@example.com";

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.empty());

    UserPutChangePasswordRequest req = new UserPutChangePasswordRequest();
    req.setCurrentPassword("CurrentPass#12345");
    req.setNewPassword("StrongPass#12345");

    assertThatThrownBy(() -> userService.changePassword(email, req))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining(USER_EMAIL_NOT_FOUND_ERROR);

    verify(keycloakApiHandler, never()).getAccessTokenOrThrow(anyString(), anyString());
    verify(keycloakService, never()).setPassword(anyString(), anyString());
  }

  @Test
  void changePassword_throwsBadRequest_andDoesNotUpdatePassword_whenCurrentPasswordIsWrong() {
    String email = "caller@example.com";

    User user = new User();
    user.setEmail(email);
    user.setUsername("kc-user-1");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));

    UserPutChangePasswordRequest req = new UserPutChangePasswordRequest();
    req.setCurrentPassword("WrongPass#12345");
    req.setNewPassword("StrongPass#12345");

    doThrow(new UnauthorizedException())
        .when(keycloakApiHandler)
        .getAccessTokenOrThrow(user.getUsername(), req.getCurrentPassword());

    assertThatThrownBy(() -> userService.changePassword(email, req))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(USER_WRONG_PASSWORD_ERROR);

    verify(keycloakApiHandler).getAccessTokenOrThrow(user.getUsername(), req.getCurrentPassword());
    verify(keycloakService, never()).setPassword(anyString(), anyString());
  }

  @Test
  void changePassword_propagates_whenKeycloakFails() {
    String email = "caller@example.com";

    User user = new User();
    user.setEmail(email);
    user.setUsername("kc-user-1");

    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));

    UserPutChangePasswordRequest req = new UserPutChangePasswordRequest();
    req.setCurrentPassword("CurrentPass#12345");
    req.setNewPassword("StrongPass#12345");

    doThrow(new RuntimeException("Keycloak down"))
        .when(keycloakService)
        .setPassword(user.getUsername(), req.getNewPassword());

    assertThatThrownBy(() -> userService.changePassword(email, req))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Keycloak down");
  }

  @Test
  void syncWithKeycloak_findsUserByKeycloakId_andTakesOverARenamedUsernameAndEmail() {
    User existing = new User();
    existing.setId(7L);
    existing.setKeycloakId(KEYCLOAK_ID);
    existing.setEmail("old@example.com");
    existing.setUsername("oldname");
    existing.setFirstName("Old");
    existing.setLastName("Name");
    existing.setRoleType(RoleType.USER);
    when(userRepository.findByKeycloakIdAndRemovedAtIsNull(KEYCLOAK_ID))
        .thenReturn(Optional.of(existing));

    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", "newname", "John", "Doe");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());
    User saved = savedCaptor.getValue();
    assertThat(saved.getId()).isEqualTo(7L);
    assertThat(saved.getKeycloakId()).isEqualTo(KEYCLOAK_ID);
    assertThat(saved.getEmail()).isEqualTo("new@example.com");
    assertThat(saved.getUsername()).isEqualTo("newname");
    assertThat(saved.getFirstName()).isEqualTo("Old");
    verify(userRepository, never()).findOldestWithoutKeycloakIdByUsername(anyString());
    verify(keycloakService).assignUserRole("newname", "user");
    verify(vsumInvitationService, never()).applyPendingInvitations(any());
  }

  @Test
  void syncWithKeycloak_storesTheKeycloakId_ofAUserFoundByUsername() {
    User existing = new User();
    existing.setId(3L);
    existing.setEmail("john@example.com");
    existing.setUsername("john");
    existing.setFirstName("John");
    existing.setLastName("Doe");
    existing.setRoleType(RoleType.USER);
    when(userRepository.findOldestWithoutKeycloakIdByUsername("john"))
        .thenReturn(Optional.of(existing));

    userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "john", "John", "Doe");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());
    assertThat(savedCaptor.getValue().getId()).isEqualTo(3L);
    assertThat(savedCaptor.getValue().getKeycloakId()).isEqualTo(KEYCLOAK_ID);
    verify(vsumInvitationService, never()).applyPendingInvitations(any());
  }

  @Test
  void syncWithKeycloak_logsTheUserId_whenItMatchedTheUserByUsername() {
    User existing = existingJohn(null);
    when(userRepository.findOldestWithoutKeycloakIdByUsername("john"))
        .thenReturn(Optional.of(existing));

    List<ILoggingEvent> events =
        logsOf(
            () ->
                userService.syncWithKeycloak(
                    KEYCLOAK_ID, "john@example.com", "john", "John", "Doe"));

    assertThat(events)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly("User 3 was matched by username and got its Keycloak ID");
  }

  @Test
  void syncWithKeycloak_logsNothing_whenItFoundTheUserByKeycloakId() {
    User existing = existingJohn(KEYCLOAK_ID);
    when(userRepository.findByKeycloakIdAndRemovedAtIsNull(KEYCLOAK_ID))
        .thenReturn(Optional.of(existing));

    List<ILoggingEvent> events =
        logsOf(
            () ->
                userService.syncWithKeycloak(
                    KEYCLOAK_ID, "john@example.com", "john", "John", "Doe"));

    assertThat(events).isEmpty();
  }

  @Test
  void existsByKeycloakId_asksTheRepositoryForAUserThatIsNotRemoved() {
    when(userRepository.existsByKeycloakIdAndRemovedAtIsNull(KEYCLOAK_ID)).thenReturn(true);

    assertThat(userService.existsByKeycloakId(KEYCLOAK_ID)).isTrue();
    assertThat(userService.existsByKeycloakId("another-id")).isFalse();
  }

  private static User existingJohn(String keycloakId) {
    User existing = new User();
    existing.setId(3L);
    existing.setKeycloakId(keycloakId);
    existing.setEmail("john@example.com");
    existing.setUsername("john");
    existing.setFirstName("John");
    existing.setLastName("Doe");
    existing.setRoleType(RoleType.USER);
    return existing;
  }

  @Test
  void syncWithKeycloak_createsANewUserWithTheKeycloakId_andAppliesItsInvitations() {
    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", "newuser", "John", "Doe");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());
    assertThat(savedCaptor.getValue().getId()).isNull();
    assertThat(savedCaptor.getValue().getKeycloakId()).isEqualTo(KEYCLOAK_ID);
    verify(vsumInvitationService).applyPendingInvitations(savedCaptor.getValue());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenKeycloakIdNull() {
    assertThatThrownBy(
            () -> userService.syncWithKeycloak(null, "john@example.com", "john", "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Keycloak ID cannot be null or blank");

    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenKeycloakIdBlank() {
    assertThatThrownBy(
            () -> userService.syncWithKeycloak(" ", "john@example.com", "john", "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Keycloak ID cannot be null or blank");

    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_createsNewUser_whenUsernameNotFound() {
    String email = "newuser@example.com";
    String username = "newuser";
    String firstName = "John";
    String lastName = "Doe";

    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.empty());

    userService.syncWithKeycloak(KEYCLOAK_ID, email, username, firstName, lastName);

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());

    User savedUser = savedCaptor.getValue();
    assertThat(savedUser.getEmail()).isEqualTo(email);
    assertThat(savedUser.getUsername()).isEqualTo(username);
    assertThat(savedUser.getFirstName()).isEqualTo(firstName);
    assertThat(savedUser.getLastName()).isEqualTo(lastName);
    assertThat(savedUser.getVerified()).isTrue();
    assertThat(savedUser.getRoleType()).isEqualTo(RoleType.USER);

    verify(keycloakService).assignUserRole(username, RoleType.USER.getName());
  }

  @Test
  void syncWithKeycloak_preservesExistingNames_whenUsernameFound() {
    User existingUser = new User();
    existingUser.setId(1L);
    existingUser.setEmail("oldemail@example.com");
    String username = "existinguser";
    existingUser.setUsername(username);
    existingUser.setFirstName("Old");
    existingUser.setLastName("Name");
    existingUser.setVerified(true);
    existingUser.setRoleType(RoleType.USER);

    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.of(existingUser));

    String newEmail = "updatedemail@example.com";
    userService.syncWithKeycloak(KEYCLOAK_ID, newEmail, username, "Jane", "Smith");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());

    User savedUser = savedCaptor.getValue();
    assertThat(savedUser.getId()).isEqualTo(1L);
    assertThat(savedUser.getEmail()).isEqualTo(newEmail);
    assertThat(savedUser.getUsername()).isEqualTo(username);
    assertThat(savedUser.getFirstName()).isEqualTo("Old");
    assertThat(savedUser.getLastName()).isEqualTo("Name");
    assertThat(savedUser.getVerified()).isTrue();

    verify(keycloakService).assignUserRole(username, RoleType.USER.getName());
  }

  @Test
  void syncWithKeycloak_preservesUserIdAndVerifiedStatus_whenUpdating() {
    String username = "user123";
    User existingUser = new User();
    existingUser.setId(99L);
    existingUser.setVerified(true);
    existingUser.setEmail("old@example.com");
    existingUser.setUsername(username);
    existingUser.setFirstName("Old");
    existingUser.setLastName("Value");
    existingUser.setRoleType(RoleType.USER);

    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.of(existingUser));

    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", username, "New", "Value");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());

    User saved = savedCaptor.getValue();
    assertThat(saved.getId()).isEqualTo(99L);
    assertThat(saved.getVerified()).isTrue();
    assertThat(saved.getFirstName()).isEqualTo("Old");
    assertThat(saved.getLastName()).isEqualTo("Value");
  }

  @Test
  void syncWithKeycloak_callsKeycloakRoleAssignment_forNewUser() {
    String username = "newuser";
    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.empty());

    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", username, "John", "Doe");

    verify(keycloakService).assignUserRole(username, "user");
  }

  @Test
  void syncWithKeycloak_callsKeycloakRoleAssignment_forExistingUser() {
    String username = "existinguser";
    User existing = new User();
    existing.setId(1L);
    existing.setEmail("old@example.com");
    existing.setUsername(username);
    existing.setFirstName("Old");
    existing.setLastName("Name");
    existing.setRoleType(RoleType.USER);

    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.of(existing));

    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", username, "John", "Doe");

    verify(keycloakService).assignUserRole(username, "user");
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenEmailNull() {
    assertThatThrownBy(
            () -> userService.syncWithKeycloak(KEYCLOAK_ID, null, "username", "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Email cannot be null or blank");

    verify(userRepository, never()).findOldestWithoutKeycloakIdByUsername(anyString());
    verify(userRepository, never()).save(any());
    verify(keycloakService, never()).assignUserRole(anyString(), anyString());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenEmailBlank() {
    assertThatThrownBy(
            () -> userService.syncWithKeycloak(KEYCLOAK_ID, "  ", "username", "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Email cannot be null or blank");

    verify(userRepository, never()).findOldestWithoutKeycloakIdByUsername(anyString());
    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenUsernameNull() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", null, "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Username cannot be null or blank");

    verify(userRepository, never()).save(any());
    verify(keycloakService, never()).assignUserRole(anyString(), anyString());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenUsernameBlank() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "   ", "John", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Username cannot be null or blank");

    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenFirstNameNull() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "john", null, "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("FirstName cannot be null or blank");

    verify(userRepository, never()).save(any());
    verify(keycloakService, never()).assignUserRole(anyString(), anyString());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenFirstNameBlank() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "john", "  ", "Doe"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("FirstName cannot be null or blank");

    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenLastNameNull() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "john", "John", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("LastName cannot be null or blank");

    verify(userRepository, never()).save(any());
    verify(keycloakService, never()).assignUserRole(anyString(), anyString());
  }

  @Test
  void syncWithKeycloak_throwsIllegalArgumentException_whenLastNameBlank() {
    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(KEYCLOAK_ID, "john@example.com", "john", "John", "  "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("LastName cannot be null or blank");

    verify(userRepository, never()).save(any());
  }

  @Test
  void syncWithKeycloak_usernameSearchIsCaseInsensitive() {
    User existing = new User();
    existing.setId(1L);
    existing.setEmail("john@example.com");
    existing.setUsername("johndoe");
    existing.setFirstName("John");
    existing.setLastName("Doe");
    existing.setRoleType(RoleType.USER);

    String username = "JohnDoe";
    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.of(existing));

    userService.syncWithKeycloak(KEYCLOAK_ID, "newemail@example.com", username, "John", "Doe");

    verify(userRepository).findOldestWithoutKeycloakIdByUsername(username);
    verify(keycloakService).assignUserRole(username, "user");
  }

  @Test
  void syncWithKeycloak_doesNotUpdateRemovedUsers() {
    String username = "removeduser";
    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.empty());

    userService.syncWithKeycloak(KEYCLOAK_ID, "new@example.com", username, "John", "Doe");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());

    User savedUser = savedCaptor.getValue();
    assertThat(savedUser.getRemovedAt()).isNull();
  }

  @Test
  void syncWithKeycloak_newUserHasUserRoleByDefault() {
    when(userRepository.findOldestWithoutKeycloakIdByUsername("newuser"))
        .thenReturn(Optional.empty());

    userService.syncWithKeycloak(KEYCLOAK_ID, "user@example.com", "newuser", "Test", "User");

    ArgumentCaptor<User> savedCaptor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(savedCaptor.capture());

    assertThat(savedCaptor.getValue().getRoleType()).isEqualTo(RoleType.USER);
  }

  @Test
  void syncWithKeycloak_propagatesRepositorySaveException() {
    String username = "erroruser";
    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.empty());
    doThrow(new RuntimeException("Database error")).when(userRepository).save(any());

    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(
                    KEYCLOAK_ID, "error@example.com", username, "John", "Doe"))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Database error");

    verify(keycloakService, never()).assignUserRole(anyString(), anyString());
  }

  @Test
  void syncWithKeycloak_propagatesKeycloakRoleAssignmentException() {
    String username = "keycloakerror";
    when(userRepository.findOldestWithoutKeycloakIdByUsername(username))
        .thenReturn(Optional.empty());
    doThrow(new RuntimeException("Keycloak service down"))
        .when(keycloakService)
        .assignUserRole(username, "user");

    assertThatThrownBy(
            () ->
                userService.syncWithKeycloak(
                    KEYCLOAK_ID, "error@example.com", username, "John", "Doe"))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Keycloak service down");
  }

  @Test
  void getAccessToken_logsARejectedLogin_atWarn_withoutTheCredentials() {
    when(keycloakApiHandler.getAccessTokenOrThrow("alice", "p@ssw0rd"))
        .thenThrow(new UnauthorizedException());

    List<ILoggingEvent> events =
        logsOf(
            () ->
                assertThatThrownBy(() -> userService.getAccessToken(accessReq))
                    .isInstanceOf(UnauthorizedException.class));

    assertThat(events).extracting(ILoggingEvent::getLevel).containsExactly(Level.WARN);
    assertThat(events.getFirst().getFormattedMessage())
        .contains("rejected")
        .doesNotContain("alice", "p@ssw0rd");
    assertThat(events.getFirst().getThrowableProxy()).isNull();
  }

  @Test
  void getAccessToken_logsAFailingKeycloak_atError_withTheCause() {
    RuntimeException unreachable = new IllegalStateException("Connection refused");
    when(keycloakApiHandler.getAccessTokenOrThrow("alice", "p@ssw0rd")).thenThrow(unreachable);

    List<ILoggingEvent> events =
        logsOf(
            () ->
                assertThatThrownBy(() -> userService.getAccessToken(accessReq))
                    .isInstanceOf(UnauthorizedException.class));

    assertThat(events).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR);
    assertThat(events.getFirst().getFormattedMessage()).doesNotContain("alice", "p@ssw0rd");
    assertThat(events.getFirst().getThrowableProxy().getMessage()).isEqualTo("Connection refused");
  }

  @Test
  void getAccessTokenByRefreshToken_logsARejectedToken_atInfo_andAFailingKeycloak_atError() {
    when(keycloakApiHandler.getAccessTokenByRefreshToken("refresh-123"))
        .thenThrow(new UnauthorizedException())
        .thenThrow(new IllegalStateException("Connection refused"));

    List<ILoggingEvent> events =
        logsOf(
            () -> {
              assertThatThrownBy(() -> userService.getAccessTokenByRefreshToken(refreshReq))
                  .isInstanceOf(UnauthorizedException.class);
              assertThatThrownBy(() -> userService.getAccessTokenByRefreshToken(refreshReq))
                  .isInstanceOf(UnauthorizedException.class);
            });

    assertThat(events).extracting(ILoggingEvent::getLevel).containsExactly(Level.INFO, Level.ERROR);
    assertThat(events)
        .allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain("refresh-123"));
  }

  @Test
  void changePassword_logsAFailingKeycloak_atError_andStillRejectsTheChange() {
    String email = "caller@example.com";
    User user = new User();
    user.setId(7L);
    user.setEmail(email);
    user.setUsername("kc-user-1");
    when(userRepository.findByEmailIgnoreCaseAndRemovedAtIsNull(email))
        .thenReturn(Optional.of(user));
    UserPutChangePasswordRequest req = new UserPutChangePasswordRequest();
    req.setCurrentPassword("CurrentPass#12345");
    req.setNewPassword("StrongPass#12345");
    doThrow(new IllegalStateException("Connection refused"))
        .when(keycloakApiHandler)
        .getAccessTokenOrThrow(user.getUsername(), req.getCurrentPassword());

    List<ILoggingEvent> events =
        logsOf(
            () ->
                assertThatThrownBy(() -> userService.changePassword(email, req))
                    .isInstanceOf(BadRequestException.class));

    assertThat(events).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR);
    assertThat(events.getFirst().getFormattedMessage())
        .contains("7")
        .doesNotContain(email, "kc-user-1", "CurrentPass#12345");
    verify(keycloakService, never()).setPassword(anyString(), anyString());
  }

  /** Runs the code and returns what {@link UserService} logged. */
  private static List<ILoggingEvent> logsOf(Runnable code) {
    Logger logger = (Logger) LoggerFactory.getLogger(UserService.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      code.run();
    } finally {
      logger.detachAppender(appender);
    }
    return appender.list;
  }
}
