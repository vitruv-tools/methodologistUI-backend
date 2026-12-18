package tools.vitruv.methodologist.user.model.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import tools.vitruv.methodologist.user.RoleType;
import tools.vitruv.methodologist.user.model.User;

/**
 * Finds users through JPA in an in-memory H2 database, to check the queries that match the user of
 * a token: by Keycloak's ID, and by username for a row that has no Keycloak ID yet; and the user
 * searches, which leave out the caller. The context contains only the data source, JPA and {@link
 * UserRepository}.
 */
@SpringBootTest(
    classes = UserRepositoryTest.JpaTestApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:user-repository;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.flyway.enabled=false"
    })
class UserRepositoryTest {

  private static final String KEYCLOAK_ID = "4f2a0c1e-8b7d-4e3a-9c6f-1d2e3f4a5b6c";

  @Autowired private UserRepository userRepository;

  @BeforeEach
  void setUp() {
    userRepository.deleteAll();
  }

  @Test
  void findByKeycloakId_findsTheActiveUser_andNotARemovedAccountWithTheSameId() {
    userRepository.save(user("alice", KEYCLOAK_ID, Instant.parse("2026-01-01T00:00:00Z")));
    User active = userRepository.save(user("alice", KEYCLOAK_ID, null));

    assertThat(userRepository.findByKeycloakIdAndRemovedAtIsNull(KEYCLOAK_ID))
        .get()
        .extracting(User::getId)
        .isEqualTo(active.getId());
    assertThat(userRepository.findByKeycloakIdAndRemovedAtIsNull("another-id")).isEmpty();
  }

  @Test
  void findOldestWithoutKeycloakId_ignoresUsersWithAnIdAndRemovedUsers_andReturnsTheOldest() {
    userRepository.save(user("alice", KEYCLOAK_ID, null));
    userRepository.save(user("alice", null, Instant.parse("2026-01-01T00:00:00Z")));
    User oldest = userRepository.save(user("ALICE", null, null));
    userRepository.save(user("Alice", null, null));

    assertThat(userRepository.findOldestWithoutKeycloakIdByUsername("aLiCe"))
        .get()
        .extracting(User::getId)
        .isEqualTo(oldest.getId());
  }

  @Test
  void findOldestWithoutKeycloakId_findsNothing_whenEveryUserWithTheUsernameHasAnId() {
    userRepository.save(user("alice", KEYCLOAK_ID, null));

    assertThat(userRepository.findOldestWithoutKeycloakIdByUsername("alice")).isEmpty();
  }

  @Test
  void existsByKeycloakId_isTrueOnlyForAnActiveUserWithTheId() {
    userRepository.save(user("bob", "removed-id", Instant.parse("2026-01-01T00:00:00Z")));
    userRepository.save(user("alice", KEYCLOAK_ID, null));

    assertThat(userRepository.existsByKeycloakIdAndRemovedAtIsNull(KEYCLOAK_ID)).isTrue();
    assertThat(userRepository.existsByKeycloakIdAndRemovedAtIsNull("removed-id")).isFalse();
    assertThat(userRepository.existsByKeycloakIdAndRemovedAtIsNull("another-id")).isFalse();
  }

  @Test
  void findAllExcludingCaller_leavesOutTheCallersRow_butNotAnotherUserWithTheSameEmail() {
    User caller = userRepository.save(user("alice", KEYCLOAK_ID, null));
    User sameEmail = userRepository.save(user("Alice", null, null));
    User other = userRepository.save(user("bob", null, null));

    assertThat(
            userRepository.findAllExcludingCallerOrderByName(caller.getId(), PageRequest.of(0, 10)))
        .extracting(User::getId)
        .containsExactlyInAnyOrder(sameEmail.getId(), other.getId());
  }

  @Test
  void searchExcludingCaller_leavesOutTheCallersRow_butNotAnotherUserWithTheSameEmail() {
    User caller = userRepository.save(user("alice", KEYCLOAK_ID, null));
    User sameEmail = userRepository.save(user("Alice", null, null));
    userRepository.save(user("bob", null, null));

    assertThat(
            userRepository.searchByNameOrEmailExcludingCaller(
                caller.getId(), "ALICE@", PageRequest.of(0, 10)))
        .extracting(User::getId)
        .containsExactly(sameEmail.getId());
  }

  private static User user(String username, String keycloakId, Instant removedAt) {
    return User.builder()
        .keycloakId(keycloakId)
        .email(username.toLowerCase() + "@example.com")
        .username(username)
        .firstName("Alice")
        .lastName("Liddell")
        .roleType(RoleType.USER)
        .removedAt(removedAt)
        .build();
  }

  /** Minimal application with only the data source, JPA and the user repository. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    HibernateJpaAutoConfiguration.class,
    TransactionAutoConfiguration.class
  })
  @EntityScan(basePackages = "tools.vitruv.methodologist")
  @EnableJpaRepositories(
      basePackages = "tools.vitruv.methodologist",
      includeFilters =
          @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = UserRepository.class))
  static class JpaTestApplication {}
}
