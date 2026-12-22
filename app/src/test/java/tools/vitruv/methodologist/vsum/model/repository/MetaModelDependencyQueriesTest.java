package tools.vitruv.methodologist.vsum.model.repository;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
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
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.RoleType;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;

/**
 * Runs the queries the dependency resolution of library metamodels uses against an in-memory H2
 * database.
 */
@SpringBootTest(
    classes = MetaModelDependencyQueriesTest.JpaTestApplication.class,
    properties = {
      // jsonb columns are created as JSON
      "spring.datasource.url=jdbc:h2:mem:meta-model-dependencies;DB_CLOSE_DELAY=-1"
          + ";INIT=CREATE DOMAIN IF NOT EXISTS JSONB AS JSON",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.flyway.enabled=false"
    })
class MetaModelDependencyQueriesTest {

  @Autowired private MetaModelRepository metaModelRepository;
  @Autowired private VsumMetaModelRepository vsumMetaModelRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;

  @Test
  void queriesListTheLibraryWithoutCopies_andTheLibraryIdsOfAVsum() {
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    Fixture fixture = transactionTemplate.execute(status -> createFixture());

    List<LibraryMetaModelEcore> library =
        transactionTemplate.execute(status -> metaModelRepository.findAllLibraryMetaModelEcores());
    Set<Long> vsumSourceIds =
        transactionTemplate.execute(
            status -> vsumMetaModelRepository.findSourceIdsByVsumId(fixture.vsumId()));

    assertThat(library)
        .extracting(LibraryMetaModelEcore::metaModelId)
        .containsExactlyInAnyOrder(
            fixture.libraryA().getId(), fixture.libraryB().getId(), fixture.libraryC().getId());
    LibraryMetaModelEcore rowA =
        library.stream()
            .filter(row -> row.metaModelId().equals(fixture.libraryA().getId()))
            .findFirst()
            .orElseThrow();
    assertThat(rowA.ownerId()).isEqualTo(fixture.ownerId());
    assertThat(rowA.ecoreFileId()).isEqualTo(fixture.libraryA().getEcoreFile().getId());
    assertThat(rowA.ecoreFilename()).isEqualTo("a.ecore");
    assertThat(rowA.ecoreSha256()).isEqualTo("sha-a.ecore");
    assertThat(vsumSourceIds)
        .containsExactlyInAnyOrder(fixture.libraryA().getId(), fixture.libraryB().getId());
  }

  private Fixture createFixture() {
    User owner = user("owner");
    User removedUser = user("removed");
    removedUser.setRemovedAt(Instant.now());

    MetaModel libraryA = metaModel(owner, "a", null);
    final MetaModel libraryB = metaModel(owner, "b", null);
    MetaModel libraryC = metaModel(owner, "c", null);
    MetaModel removed = metaModel(owner, "removed", null);
    removed.setRemovedAt(Instant.now());
    metaModel(removedUser, "of-removed-user", null);

    MetaModel copyOfA = metaModel(owner, "a", libraryA);
    final MetaModel copyOfC = metaModel(owner, "c", libraryC);

    Vsum vsum = Vsum.builder().name("vsum").user(owner).build();
    entityManager.persist(vsum);
    link(vsum, copyOfA, null);
    link(vsum, libraryB, null);
    link(vsum, copyOfC, Instant.now());
    entityManager.flush();
    return new Fixture(vsum.getId(), owner.getId(), libraryA, libraryB, libraryC);
  }

  private void link(Vsum vsum, MetaModel metaModel, Instant removedAt) {
    entityManager.persist(
        VsumMetaModel.builder()
            .vsum(vsum)
            .metaModel(metaModel)
            .name(metaModel.getName())
            .removedAt(removedAt)
            .build());
  }

  private User user(String name) {
    User user =
        User.builder()
            .email(name + "@example.org")
            .roleType(RoleType.USER)
            .username(name)
            .firstName(name)
            .lastName(name)
            .build();
    entityManager.persist(user);
    return user;
  }

  private MetaModel metaModel(User user, String name, MetaModel source) {
    MetaModel metaModel =
        MetaModel.builder()
            .name(name)
            .description(name)
            .domain("test")
            .keyword(List.of())
            .user(user)
            .ecoreFile(file(user, name + ".ecore", FileEnumType.ECORE))
            .genModelFile(file(user, name + ".genmodel", FileEnumType.GEN_MODEL))
            .source(source)
            .build();
    entityManager.persist(metaModel);
    return metaModel;
  }

  private FileStorage file(User user, String name, FileEnumType type) {
    byte[] data = name.getBytes(StandardCharsets.UTF_8);
    FileStorage file = new FileStorage();
    file.setFilename(name);
    file.setType(type);
    file.setContentType("text/plain");
    file.setSizeBytes(data.length);
    file.setSha256("sha-" + name);
    file.setData(data);
    file.setUser(user);
    entityManager.persist(file);
    return file;
  }

  private record Fixture(
      Long vsumId, Long ownerId, MetaModel libraryA, MetaModel libraryB, MetaModel libraryC) {}

  /** Minimal application with only the data source, JPA and the two repositories. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    HibernateJpaAutoConfiguration.class,
    TransactionAutoConfiguration.class
  })
  @EntityScan(basePackages = "tools.vitruv.methodologist")
  @EnableJpaRepositories(
      basePackageClasses = MetaModelRepository.class,
      includeFilters =
          @ComponentScan.Filter(
              type = FilterType.ASSIGNABLE_TYPE,
              classes = {MetaModelRepository.class, VsumMetaModelRepository.class}))
  static class JpaTestApplication {}
}
