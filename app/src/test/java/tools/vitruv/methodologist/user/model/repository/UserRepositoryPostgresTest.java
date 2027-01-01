package tools.vitruv.methodologist.user.model.repository;

import org.springframework.boot.test.context.SpringBootTest;
import tools.vitruv.methodologist.PostgresTest;

/** Runs the queries of {@link UserRepositoryTest} on PostgreSQL. */
@PostgresTest
@SpringBootTest(classes = UserRepositoryTest.JpaTestApplication.class)
class UserRepositoryPostgresTest extends UserRepositoryTest {}
