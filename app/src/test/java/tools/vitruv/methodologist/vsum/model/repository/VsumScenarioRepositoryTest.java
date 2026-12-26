package tools.vitruv.methodologist.vsum.model.repository;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.function.Supplier;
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
import tools.vitruv.methodologist.vsum.model.ChangeKind;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumScenario;

/**
 * Stores scenarios through JPA in an in-memory H2 database in PostgreSQL mode, to check that their
 * steps survive the round trip through their JSON column in order, and that a scenario is only
 * found through its own VSUM. The context contains only the data source, JPA and {@link
 * VsumScenarioRepository}.
 */
@SpringBootTest(
    classes = VsumScenarioRepositoryTest.JpaTestApplication.class,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:vsum-scenario-repository;"
          + "MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.flyway.enabled=false"
    })
class VsumScenarioRepositoryTest {

  private static final String PERSONS = "http://persons/1.0";
  private static final List<ScenarioStep> STEPS =
      List.of(
          new ScenarioStep(PERSONS, PERSONS + "#PersonRegister", null, ChangeKind.CREATED),
          new ScenarioStep(
              PERSONS,
              PERSONS + "/people#Male",
              PERSONS + "#Person.name",
              ChangeKind.ATTRIBUTE_REPLACED),
          new ScenarioStep(PERSONS, PERSONS + "#Person", null, ChangeKind.DELETED));

  @Autowired private VsumScenarioRepository scenarioRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;

  private TransactionTemplate transactionTemplate;

  @BeforeEach
  void setUp() {
    transactionTemplate = new TransactionTemplate(transactionManager);
  }

  @Test
  void storesTheStepsInOrder() {
    Long vsumId = inTransaction(this::persistVsum);
    Long scenarioId = inTransaction(() -> save(vsumId, "Register a family", STEPS));

    VsumScenario stored =
        inTransaction(() -> scenarioRepository.findByIdAndVsumId(scenarioId, vsumId).orElseThrow());

    assertThat(stored.getName()).isEqualTo("Register a family");
    assertThat(stored.getSteps()).containsExactlyElementsOf(STEPS);
    assertThat(stored.getCreatedAt()).isNotNull();
  }

  @Test
  void keepsANewOrderOfTheSteps() {
    Long vsumId = inTransaction(this::persistVsum);
    Long scenarioId = inTransaction(() -> save(vsumId, "Register a family", STEPS));
    List<ScenarioStep> reordered = List.of(STEPS.get(2), STEPS.get(0), STEPS.get(1));

    inTransaction(
        () -> {
          VsumScenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
          scenario.setSteps(reordered);
          return scenarioRepository.save(scenario).getId();
        });

    VsumScenario stored =
        inTransaction(() -> scenarioRepository.findById(scenarioId).orElseThrow());
    assertThat(stored.getSteps()).containsExactlyElementsOf(reordered);
  }

  @Test
  void findsAScenarioOnlyThroughItsOwnVsum() {
    Long vsumId = inTransaction(this::persistVsum);
    Long otherVsumId = inTransaction(this::persistVsum);
    Long scenarioId = inTransaction(() -> save(vsumId, "Register a family", STEPS));

    assertThat(inTransaction(() -> scenarioRepository.findByIdAndVsumId(scenarioId, otherVsumId)))
        .isEmpty();
  }

  @Test
  void listsTheScenariosOfAVsumOldestFirst() {
    Long vsumId = inTransaction(this::persistVsum);
    Long otherVsumId = inTransaction(this::persistVsum);
    Long first = inTransaction(() -> save(vsumId, "First", STEPS));
    inTransaction(() -> save(otherVsumId, "Other", STEPS));
    Long second = inTransaction(() -> save(vsumId, "Second", List.of()));

    List<Long> ids =
        inTransaction(
            () ->
                scenarioRepository.findByVsumIdOrderByIdAsc(vsumId).stream()
                    .map(VsumScenario::getId)
                    .toList());

    assertThat(ids).containsExactly(first, second);
  }

  private <T> T inTransaction(Supplier<T> work) {
    return transactionTemplate.execute(status -> work.get());
  }

  private Long persistVsum() {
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
    return vsum.getId();
  }

  private Long save(Long vsumId, String name, List<ScenarioStep> steps) {
    VsumScenario scenario =
        VsumScenario.builder()
            .vsum(entityManager.getReference(Vsum.class, vsumId))
            .name(name)
            .steps(steps)
            .build();
    return scenarioRepository.save(scenario).getId();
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
