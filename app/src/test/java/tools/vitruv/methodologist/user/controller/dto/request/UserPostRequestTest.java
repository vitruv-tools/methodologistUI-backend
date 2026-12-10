package tools.vitruv.methodologist.user.controller.dto.request;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UserPostRequestTest {

  private static ValidatorFactory validatorFactory;
  private static Validator validator;

  @BeforeAll
  static void setUpValidator() {
    validatorFactory = Validation.buildDefaultValidatorFactory();
    validator = validatorFactory.getValidator();
  }

  @AfterAll
  static void closeValidatorFactory() {
    validatorFactory.close();
  }

  @ParameterizedTest
  @ValueSource(strings = {"john doe", " john", "john ", "jöhn", "john#1", "john/doe", "john!"})
  void validate_rejectsUsername_withDisallowedCharacters(String username) {
    Set<ConstraintViolation<UserPostRequest>> violations =
        validator.validate(withUsername(username));

    assertThat(violations)
        .anySatisfy(
            violation -> {
              assertThat(violation.getPropertyPath()).hasToString("username");
              assertThat(violation.getMessage()).isEqualTo(UserPostRequest.USERNAME_RULE_MESSAGE);
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"john", "John.Doe", "john_doe", "john-doe", "john@kit", "jd2026"})
  void validate_acceptsUsername_withAllowedCharacters(String username) {
    assertThat(validator.validate(withUsername(username))).isEmpty();
  }

  private static UserPostRequest withUsername(String username) {
    return UserPostRequest.builder()
        .email("alice@example.com")
        .username(username)
        .firstName("Alice")
        .lastName("Doe")
        .password("StrongPass#12345")
        .build();
  }
}
