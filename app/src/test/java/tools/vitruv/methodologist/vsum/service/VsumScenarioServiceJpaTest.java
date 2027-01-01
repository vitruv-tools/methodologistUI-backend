package tools.vitruv.methodologist.vsum.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.vitruv.methodologist.user.RoleType;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumScenarioRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumUserRepository;

/**
 * Runs the scenario service on a real {@link VsumScenarioRepository} in an in-memory H2 database,
 * to check that a response shows the timestamps that are stored, which Hibernate only sets when it
 * writes the row, and that a restore from a history snapshot only changes the scenarios of its own
 * VSUM. Access is granted by mocked repositories.
 */
@SpringBootTest(
    classes = VsumScenarioServiceJpaTest.JpaTestApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:vsum-scenario-service;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.flyway.enabled=false"
    })
class VsumScenarioServiceJpaTest {

  private static final Long CALLER_ID = 1L;
  private static final Instant LONG_AGO = Instant.parse("2020-01-01T00:00:00Z");
  private static final ScenarioStep STEP =
      new ScenarioStep("http://persons/1.0", "http://persons/1.0#Person", null, ChangeKind.CREATED);
  private static final ScenarioStep DELETE =
      new ScenarioStep("http://persons/1.0", "http://persons/1.0#Person", null, ChangeKind.DELETED);

  @Autowired private VsumScenarioRepository scenarioRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;

  private final VsumRepository vsumRepository = mock(VsumRepository.class);
  private final UserRepository userRepository = mock(UserRepository.class);
  private final VsumUserRepository vsumUserRepository = mock(VsumUserRepository.class);
  private VsumScenarioService service;
  private TransactionTemplate transaction;

  @BeforeEach
  void setUp() {
    service =
        new VsumScenarioService(
            scenarioRepository, vsumRepository, userRepository, vsumUserRepository);
    transaction = new TransactionTemplate(transactionManager);
  }

  @Test
  void create_returnsTheStoredTimestamps() {
    Vsum vsum = transaction.execute(status -> persistVsumWithMember());

    ScenarioResponse created =
        transaction.execute(
            status ->
                service.create(
                    CALLER_ID, vsum.getId(), new ScenarioPostRequest("Register", List.of(STEP))));

    VsumScenario stored = load(created.id());
    assertThat(created.createdAt()).isCloseTo(stored.getCreatedAt(), within(1, ChronoUnit.MILLIS));
    assertThat(created.updatedAt()).isCloseTo(stored.getUpdatedAt(), within(1, ChronoUnit.MILLIS));
  }

  @Test
  void update_returnsTheNewUpdateTimestamp() {
    Vsum vsum = transaction.execute(status -> persistVsumWithMember());
    Long scenarioId =
        transaction
            .execute(
                status ->
                    service.create(
                        CALLER_ID, vsum.getId(), new ScenarioPostRequest("Register", List.of())))
            .id();
    transaction.executeWithoutResult(status -> setUpdatedAt(scenarioId, LONG_AGO));
    assertThat(load(scenarioId).getUpdatedAt()).isEqualTo(LONG_AGO);

    ScenarioResponse updated =
        transaction.execute(
            status ->
                service.update(
                    CALLER_ID,
                    vsum.getId(),
                    scenarioId,
                    new ScenarioPutRequest("Renamed", List.of(STEP))));

    VsumScenario stored = load(scenarioId);
    assertThat(stored.getUpdatedAt()).isAfter(LONG_AGO);
    assertThat(updated.updatedAt()).isCloseTo(stored.getUpdatedAt(), within(1, ChronoUnit.MILLIS));
    assertThat(stored.getName()).isEqualTo("Renamed");
    assertThat(stored.getSteps()).containsExactly(STEP);
  }

  @Test
  void restore_makesTheVsumsScenariosEqualToTheSnapshot_andLeavesOtherVsumsAlone() {
    Vsum vsum = transaction.execute(status -> persistVsum("restore"));
    Vsum other = transaction.execute(status -> persistVsum("restore-other"));
    Long edited = persistScenario(vsum, "Edited", List.of(STEP));
    final Long newer = persistScenario(vsum, "Newer", List.of(STEP));
    Long foreign = persistScenario(other, "Foreign", List.of(STEP));
    Long deleted = persistScenario(vsum, "Deleted", List.of(DELETE));
    transaction.executeWithoutResult(status -> scenarioRepository.deleteById(deleted));
    List<VsumRepresentation.Scenario> snapshot =
        List.of(
            snapshotScenario(edited, "Original", List.of(DELETE, STEP)),
            snapshotScenario(deleted, "Deleted", List.of(DELETE)),
            snapshotScenario(foreign, "Not foreign", List.of(STEP, DELETE)));

    transaction.executeWithoutResult(status -> service.restore(vsum, snapshot));

    List<VsumScenario> restored = scenariosOf(vsum);
    assertThat(restored)
        .extracting(VsumScenario::getName, VsumScenario::getSteps)
        .containsExactly(
            tuple("Original", List.of(DELETE, STEP)),
            tuple("Deleted", List.of(DELETE)),
            tuple("Not foreign", List.of(STEP, DELETE)));
    assertThat(restored.get(0).getId()).isEqualTo(edited);
    assertThat(restored).extracting(VsumScenario::getId).doesNotContain(newer, foreign, deleted);
    assertThat(scenariosOf(other))
        .singleElement()
        .satisfies(
            untouched -> {
              assertThat(untouched.getId()).isEqualTo(foreign);
              assertThat(untouched.getName()).isEqualTo("Foreign");
              assertThat(untouched.getSteps()).containsExactly(STEP);
            });
  }

  @Test
  void restore_removesAllScenariosOfTheVsum_whenTheSnapshotHadNone() {
    Vsum vsum = transaction.execute(status -> persistVsum("restore-empty"));
    Vsum other = transaction.execute(status -> persistVsum("restore-empty-other"));
    persistScenario(vsum, "First", List.of(STEP));
    persistScenario(vsum, "Second", List.of());
    Long foreign = persistScenario(other, "Foreign", List.of(STEP));

    transaction.executeWithoutResult(status -> service.restore(vsum, List.of()));

    assertThat(scenariosOf(vsum)).isEmpty();
    assertThat(scenariosOf(other)).extracting(VsumScenario::getId).containsExactly(foreign);
  }

  @Test
  void restore_keepsTheScenarios_whenTheSnapshotHasNoScenarioData() {
    Vsum vsum = transaction.execute(status -> persistVsum("restore-null"));
    Long scenario = persistScenario(vsum, "Kept", List.of(STEP));

    transaction.executeWithoutResult(status -> service.restore(vsum, null));

    assertThat(scenariosOf(vsum))
        .extracting(VsumScenario::getId, VsumScenario::getName)
        .containsExactly(tuple(scenario, "Kept"));
  }

  private Vsum persistVsum(String key) {
    User user =
        User.builder()
            .email(key + "@example.com")
            .roleType(RoleType.USER)
            .username(key)
            .firstName("X")
            .lastName("Y")
            .build();
    entityManager.persist(user);
    Vsum vsum = Vsum.builder().name(key).user(user).build();
    entityManager.persist(vsum);
    return vsum;
  }

  private Long persistScenario(Vsum vsum, String name, List<ScenarioStep> steps) {
    return transaction.execute(
        status ->
            scenarioRepository
                .save(
                    VsumScenario.builder()
                        .vsum(vsum)
                        .name(name)
                        .steps(new ArrayList<>(steps))
                        .build())
                .getId());
  }

  private static VsumRepresentation.Scenario snapshotScenario(
      Long id, String name, List<ScenarioStep> steps) {
    return VsumRepresentation.Scenario.builder().id(id).name(name).steps(steps).build();
  }

  private List<VsumScenario> scenariosOf(Vsum vsum) {
    return transaction.execute(status -> scenarioRepository.findByVsumIdOrderByIdAsc(vsum.getId()));
  }

  private Vsum persistVsumWithMember() {
    User user =
        User.builder()
            .email("x@y.com")
            .roleType(RoleType.USER)
            .username("x")
            .firstName("X")
            .lastName("Y")
            .build();
    entityManager.persist(user);
    Vsum vsum = Vsum.builder().name("vsum").user(user).build();
    entityManager.persist(vsum);
    VsumUser member = VsumUser.builder().vsum(vsum).user(user).role(VsumRole.OWNER).build();
    when(userRepository.findByIdAndRemovedAtIsNull(CALLER_ID)).thenReturn(Optional.of(user));
    when(vsumRepository.findByIdAndRemovedAtIsNull(vsum.getId())).thenReturn(Optional.of(vsum));
    when(vsumUserRepository.findByVsumAndUser_IdAndUser_RemovedAtIsNull(any(), eq(CALLER_ID)))
        .thenReturn(Optional.of(member));
    return vsum;
  }

  private void setUpdatedAt(Long scenarioId, Instant updatedAt) {
    entityManager
        .createQuery("UPDATE VsumScenario s SET s.updatedAt = :updatedAt WHERE s.id = :id")
        .setParameter("updatedAt", updatedAt)
        .setParameter("id", scenarioId)
        .executeUpdate();
  }

  private VsumScenario load(Long scenarioId) {
    return transaction.execute(status -> scenarioRepository.findById(scenarioId).orElseThrow());
  }

  @SpringBootConfiguration
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    HibernateJpaAutoConfiguration.class,
    TransactionAutoConfiguration.class
  })
  @EntityScan(basePackages = "tools.vitruv.methodologist")
  @EnableJpaRepositories(
      basePackageClasses = VsumScenarioRepository.class,
      includeFilters =
          @ComponentScan.Filter(
              type = FilterType.ASSIGNABLE_TYPE,
              classes = VsumScenarioRepository.class))
  static class JpaTestApplication {}
}
