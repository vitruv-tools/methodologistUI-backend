package tools.vitruv.methodologist.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.vitruv.methodologist.Await;
import tools.vitruv.methodologist.PostgresTest;
import tools.vitruv.methodologist.apihandler.KeycloakApiHandler;
import tools.vitruv.methodologist.general.service.SmtpMailService;
import tools.vitruv.methodologist.user.controller.UserController;
import tools.vitruv.methodologist.user.mapper.UserMapperImpl;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.user.service.KeycloakService;
import tools.vitruv.methodologist.user.service.UserService;
import tools.vitruv.methodologist.vsum.service.VsumInvitationService;

/**
 * Sends the first two requests of a new user at the same time, through the real security
 * configuration and user service. On PostgreSQL, the second insert waits for the first transaction
 * and then violates the unique index on the Keycloak ID, after which {@link SecurityConfiguration}
 * syncs the user again. Everything around the users is mocked.
 */
@PostgresTest
@SpringBootTest(
    classes = ConcurrentSignInPostgresTest.TestApplication.class,
    properties = "app.otp.ttlMinutes=5")
class ConcurrentSignInPostgresTest {

  private static final String SUB = "4f2a0c1e-8b7d-4e3a-9c6f-1d2e3f4a5b6c";
  private static final Duration TIMEOUT = Duration.ofSeconds(20);

  @Autowired WebApplicationContext context;
  @Autowired UserRepository userRepository;
  @Autowired JdbcTemplate jdbcTemplate;

  @MockitoSpyBean UserService userService;
  @MockitoBean KeycloakService keycloakService;
  @MockitoBean KeycloakApiHandler keycloakApiHandler;
  @MockitoBean SmtpMailService mailService;
  @MockitoBean VsumInvitationService vsumInvitationService;
  @MockitoBean JwtDecoder jwtDecoder;

  @Test
  void firstRequestsOfANewUser_atTheSameTime_bothSucceed_andCreateOneUser() throws Exception {
    when(jwtDecoder.decode("token")).thenReturn(userToken());
    // The role is assigned after the insert and before the commit, so this keeps the first
    // request's transaction open.
    CountDownLatch inserted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              inserted.countDown();
              assertThat(commit.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
              return null;
            })
        .doNothing()
        .when(keycloakService)
        .assignUserRole(any(), any());

    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(context)
            .apply(SecurityMockMvcConfigurers.springSecurity())
            .build();
    ExecutorService requests = Executors.newFixedThreadPool(2);
    try {
      final Future<Integer> first = requests.submit(() -> signIn(mockMvc));
      assertThat(inserted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
      final Future<Integer> second = requests.submit(() -> signIn(mockMvc));
      Await.until(
          "waiting for the first insert",
          TIMEOUT,
          Duration.ofMillis(20),
          this::isATransactionWaiting);
      commit.countDown();

      assertThat(first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(200);
      assertThat(second.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(200);
    } finally {
      commit.countDown();
      requests.shutdownNow();
    }

    assertThat(userRepository.findAll()).extracting(User::getKeycloakId).containsExactly(SUB);
    // Once for the first request, and twice for the second
    verify(userService, times(3))
        .syncWithKeycloak(SUB, "alice@example.com", "alice", "Alice", "Liddell");
  }

  private static int signIn(MockMvc mockMvc) throws Exception {
    return mockMvc
        .perform(get("/api/v1/users").header("Authorization", "Bearer token"))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private boolean isATransactionWaiting() {
    return Boolean.TRUE.equals(
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted)", Boolean.class));
  }

  /** A decoded Keycloak access token of a user with the 'user' realm role. */
  private static Jwt userToken() {
    return Jwt.withTokenValue("token")
        .header("alg", "none")
        .subject(SUB)
        .claim("email", "alice@example.com")
        .claim("preferred_username", "alice")
        .claim("given_name", "Alice")
        .claim("family_name", "Liddell")
        .claim("realm_access", Map.of("roles", List.of("user")))
        .build();
  }

  /** Security configuration and the users, with their real database. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EntityScan(basePackages = "tools.vitruv.methodologist")
  @EnableJpaRepositories(
      basePackages = "tools.vitruv.methodologist",
      includeFilters =
          @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = UserRepository.class))
  @Import({
    SecurityConfiguration.class,
    UserController.class,
    UserService.class,
    UserMapperImpl.class
  })
  static class TestApplication {}
}
