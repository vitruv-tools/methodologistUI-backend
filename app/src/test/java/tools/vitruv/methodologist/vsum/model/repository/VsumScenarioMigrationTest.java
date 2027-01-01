package tools.vitruv.methodologist.vsum.model.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * Applies the migration that adds the {@code vsum_scenario} table on an in-memory H2 database in
 * PostgreSQL mode. The earlier migrations use PostgreSQL features H2 lacks, so the {@code vsum}
 * table it references is stubbed.
 */
class VsumScenarioMigrationTest {

  @Test
  void addsTheScenarioTable_whoseRowsAreDeletedWithTheirVsum() throws SQLException {
    try (Connection connection = migratedDatabase("vsum-scenario-migration");
        Statement statement = connection.createStatement()) {
      statement.execute(
          "INSERT INTO vsum_scenario (vsum_id, name, steps)"
              + " VALUES (1, 'Register a family', '[{\"kind\":\"CREATED\"}]' FORMAT JSON)");
      try (ResultSet row = statement.executeQuery("SELECT name, steps FROM vsum_scenario")) {
        assertThat(row.next()).isTrue();
        assertThat(row.getString("name")).isEqualTo("Register a family");
        assertThat(row.getString("steps")).contains("\"kind\":\"CREATED\"");
      }

      statement.execute("DELETE FROM vsum WHERE id = 1");
      try (ResultSet count = statement.executeQuery("SELECT COUNT(*) FROM vsum_scenario")) {
        assertThat(count.next()).isTrue();
        assertThat(count.getInt(1)).isZero();
      }
    }
  }

  @Test
  void requiresTheSteps() throws SQLException {
    try (Connection connection = migratedDatabase("vsum-scenario-migration-steps");
        Statement statement = connection.createStatement()) {
      assertThatThrownBy(
              () ->
                  statement.execute(
                      "INSERT INTO vsum_scenario (vsum_id, name) VALUES (1, 'No steps')"))
          .isInstanceOf(SQLException.class);
    }
  }

  /** Opens a new database with a stubbed VSUM 1 and applies the migration to it. */
  private static Connection migratedDatabase(String name) throws SQLException {
    Connection connection =
        DriverManager.getConnection(
            "jdbc:h2:mem:" + name + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", "sa", "");
    try (Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE vsum (id BIGINT PRIMARY KEY)");
      statement.execute("INSERT INTO vsum (id) VALUES (1)");
    }
    ScriptUtils.executeSqlScript(
        connection, new ClassPathResource("db/migration/V29__VSUM_SCENARIO.sql"));
    return connection;
  }
}
