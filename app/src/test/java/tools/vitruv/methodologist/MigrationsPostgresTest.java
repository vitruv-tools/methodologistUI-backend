package tools.vitruv.methodologist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Arrays;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Applies all Flyway migrations to an empty PostgreSQL database and checks what they create. That
 * the entities match the migrated schema needs no test of its own: Hibernate validates it when the
 * context starts.
 */
@PostgresTest
@SpringBootTest(classes = MigrationsPostgresTest.SchemaTestApplication.class)
class MigrationsPostgresTest {

  private static final String KEYCLOAK_ID = "4f2a0c1e-8b7d-4e3a-9c6f-1d2e3f4a5b6c";

  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void setUp() {
    jdbcTemplate.update("DELETE FROM usr");
  }

  @Test
  void everyMigrationFile_isApplied() throws IOException {
    // Flyway ignores a file whose name doesn't follow its pattern, so compare with the folder.
    Resource[] files =
        new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/*");

    assertThat(flyway.info().all())
        .allSatisfy(migration -> assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS))
        .extracting(MigrationInfo::getScript)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(files).map(Resource::getFilename).toList());
  }

  @Test
  void keycloakId_isUnique_amongActiveUsers() {
    insertUser(KEYCLOAK_ID, null);

    assertThatThrownBy(() -> insertUser(KEYCLOAK_ID, null))
        .isInstanceOf(DuplicateKeyException.class)
        .hasMessageContaining("uq_usr_keycloak_id_active");
  }

  @Test
  void keycloakId_mayBeRepeated_byRemovedUsers() {
    insertUser(KEYCLOAK_ID, "2026-01-01");
    insertUser(KEYCLOAK_ID, "2026-01-02");

    assertThatCode(() -> insertUser(KEYCLOAK_ID, null)).doesNotThrowAnyException();
  }

  @Test
  void keycloakId_mayBeMissing_forSeveralActiveUsers() {
    insertUser(null, null);

    assertThatCode(() -> insertUser(null, null)).doesNotThrowAnyException();
  }

  private void insertUser(String keycloakId, String removedAt) {
    jdbcTemplate.update(
        """
        INSERT INTO usr (email, role_type, username, first_name, last_name, verified, keycloak_id,
                         removed_at)
        VALUES ('alice@example.com', 'USER', 'alice', 'Alice', 'Liddell', true, ?,
                CAST(? AS TIMESTAMP))
        """,
        keycloakId,
        removedAt);
  }

  /** Minimal application with only the data source and all entities. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    HibernateJpaAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class
  })
  @EntityScan(basePackages = "tools.vitruv.methodologist")
  static class SchemaTestApplication {}
}
