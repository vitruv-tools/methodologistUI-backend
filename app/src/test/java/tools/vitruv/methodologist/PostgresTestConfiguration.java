package tools.vitruv.methodologist;

import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

/** The database of a {@link PostgresTest}: a PostgreSQL container and the Flyway migrations. */
@TestConfiguration(proxyBeanMethods = false)
@ImportAutoConfiguration({ServiceConnectionAutoConfiguration.class, FlywayAutoConfiguration.class})
class PostgresTestConfiguration {

  /** The image of {@code methodologist-postgresdb} in {@code docker-compose.yaml}. */
  private static final String IMAGE = "postgres:17.2-alpine";

  @Bean
  @ServiceConnection
  PostgreSQLContainer<?> postgres() {
    return new PostgreSQLContainer<>(IMAGE);
  }

  /**
   * Whether to run the tests: if Docker is available, and always on CI, so that they cannot be
   * skipped there unnoticed.
   */
  static boolean isDockerAvailableOrRequired() {
    return System.getenv("CI") != null || DockerClientFactory.instance().isDockerAvailable();
  }
}
