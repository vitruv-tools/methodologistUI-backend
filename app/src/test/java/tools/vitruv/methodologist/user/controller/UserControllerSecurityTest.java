package tools.vitruv.methodologist.user.controller;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.config.SecurityConfiguration;
import tools.vitruv.methodologist.exception.GlobalExceptionHandlerController;
import tools.vitruv.methodologist.user.service.UserService;

/**
 * Checks that updating and removing users goes through method security, with the real security
 * configuration and exception handling. The context leaves out persistence, so no database is
 * needed; MockMvc is built by hand for the reason given in {@code ActuatorSecurityTest}.
 */
@SpringBootTest(classes = UserControllerSecurityTest.TestApplication.class)
class UserControllerSecurityTest {
  private static final String CALLER_EMAIL = "alice@example.com";
  private static final Long CALLER_ID = 3L;
  private static final String CALLER_SUB = "4f2a0c1e-8b7d-4e3a-9c6f-1d2e3f4a5b6c";
  private static final String RENAME_BODY = "{\"firstName\":\"Changed\",\"lastName\":\"Name\"}";

  @Autowired WebApplicationContext context;

  @MockitoBean UserService userService;
  @MockitoBean JwtDecoder jwtDecoder;

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    mockMvc =
        MockMvcBuilders.webAppContextSetup(context)
            .apply(SecurityMockMvcConfigurers.springSecurity())
            .build();
  }

  @Test
  void update_isForbidden_withoutAToken() throws Exception {
    mockMvc.perform(rename(8)).andExpect(status().isForbidden());

    verify(userService, never()).update(any(), any(), any());
  }

  @Test
  void remove_isForbidden_withoutAToken() throws Exception {
    mockMvc.perform(delete("/api/v1/users/8")).andExpect(status().isForbidden());

    verify(userService, never()).remove(any(), any());
  }

  @Test
  void updateAndRemove_areForbidden_forATokenWithoutTheUserRole() throws Exception {
    mockMvc.perform(rename(8).with(caller(List.of()))).andExpect(status().isForbidden());
    mockMvc
        .perform(delete("/api/v1/users/8").with(caller(List.of())))
        .andExpect(status().isForbidden());

    verify(userService, never()).update(any(), any(), any());
    verify(userService, never()).remove(any(), any());
  }

  @Test
  void update_passesTheCallersId_toTheService() throws Exception {
    mockMvc.perform(rename(8).with(user())).andExpect(status().isOk());

    verify(userService).update(eq(CALLER_ID), eq(8L), any());
  }

  @Test
  void remove_answersForbidden_whenTheServiceRejectsTheId() throws Exception {
    when(userService.remove(CALLER_ID, 8L)).thenThrow(new AccessDeniedException("denied"));

    mockMvc
        .perform(delete("/api/v1/users/8").with(user()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("denied"));
  }

  @Test
  void bearerToken_syncsItsUser_byTheSubClaim() throws Exception {
    when(jwtDecoder.decode("token")).thenReturn(userToken());
    when(userService.syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell"))
        .thenReturn(CALLER_ID);

    mockMvc
        .perform(get("/api/v1/users").header("Authorization", "Bearer token"))
        .andExpect(status().isOk());

    verify(userService).syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell");
    verify(userService).findCaller(CALLER_ID);
  }

  @Test
  void bearerToken_syncsItsUserAgain_whenAnotherRequestCreatedItAtTheSameTime() throws Exception {
    when(jwtDecoder.decode("token")).thenReturn(userToken());
    when(userService.syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell"))
        .thenThrow(new DataIntegrityViolationException("duplicate Keycloak ID"))
        .thenReturn(CALLER_ID);
    when(userService.existsByKeycloakId(CALLER_SUB)).thenReturn(true);

    mockMvc
        .perform(get("/api/v1/users").header("Authorization", "Bearer token"))
        .andExpect(status().isOk());

    verify(userService, times(2))
        .syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell");
    verify(userService).findCaller(CALLER_ID);
  }

  @Test
  void bearerToken_doesNotSyncAgain_whenTheViolationIsNotAnotherRequestsUser() {
    when(jwtDecoder.decode("token")).thenReturn(userToken());
    DataIntegrityViolationException violation =
        new DataIntegrityViolationException("value too long for type character varying(255)");
    doThrow(violation)
        .when(userService)
        .syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell");

    assertThatThrownBy(
            () -> mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer token")))
        .isSameAs(violation);

    verify(userService).syncWithKeycloak(CALLER_SUB, CALLER_EMAIL, "alice", "Alice", "Liddell");
    verify(userService).existsByKeycloakId(CALLER_SUB);
    verify(userService, never()).findCaller(any());
  }

  /** A decoded Keycloak access token of a user with the 'user' realm role. */
  private static Jwt userToken() {
    return Jwt.withTokenValue("token")
        .header("alg", "none")
        .subject(CALLER_SUB)
        .claim("email", CALLER_EMAIL)
        .claim("preferred_username", "alice")
        .claim("given_name", "Alice")
        .claim("family_name", "Liddell")
        .claim("realm_access", Map.of("roles", List.of("user")))
        .build();
  }

  private static MockHttpServletRequestBuilder rename(long id) {
    return put("/api/v1/users/" + id).contentType(MediaType.APPLICATION_JSON).content(RENAME_BODY);
  }

  private static RequestPostProcessor user() {
    return caller(List.of(new SimpleGrantedAuthority("ROLE_user")));
  }

  /** A caller as the security configuration would authenticate it from a Keycloak token. */
  private static RequestPostProcessor caller(List<GrantedAuthority> authorities) {
    Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(CALLER_SUB).build();
    return authentication(new KeycloakAuthentication(jwt, authorities, CALLER_ID));
  }

  /** Security configuration, exception handling and the controller; persistence is left out. */
  @SpringBootConfiguration
  @EnableAutoConfiguration(
      exclude = {
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        JpaRepositoriesAutoConfiguration.class,
        FlywayAutoConfiguration.class
      })
  @Import({
    SecurityConfiguration.class,
    GlobalExceptionHandlerController.class,
    UserController.class
  })
  static class TestApplication {}
}
