package tools.vitruv.methodologist;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * Runs a {@code @SpringBootTest} on PostgreSQL in a Docker container instead of H2, for what only
 * PostgreSQL has, such as partial indexes and {@code jsonb}. Flyway creates the schema with the
 * migrations, as in production, and Hibernate checks that the entities match it, so the context
 * does not start if a migration fails or a column is missing.
 *
 * <p>Every context has a container of its own, so its data doesn't affect other tests.
 *
 * <p>Without Docker, the tests are skipped, except on CI, where they fail.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@EnabledIf(
    value = "tools.vitruv.methodologist.PostgresTestConfiguration#isDockerAvailableOrRequired",
    disabledReason = "Docker is not available")
@Import(PostgresTestConfiguration.class)
@TestPropertySource(
    properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
public @interface PostgresTest {}
