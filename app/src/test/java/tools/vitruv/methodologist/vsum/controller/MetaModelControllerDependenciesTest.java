package tools.vitruv.methodologist.vsum.controller;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.config.SecurityConfiguration;
import tools.vitruv.methodologist.exception.GlobalExceptionHandlerController;
import tools.vitruv.methodologist.user.service.UserService;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyEdgeResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.MetaModelResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.ResolvedMetaModelDependencyResponse;
import tools.vitruv.methodologist.vsum.controller.dto.response.UnresolvedEcoreReferenceResponse;
import tools.vitruv.methodologist.vsum.service.MetaModelDependencyService;
import tools.vitruv.methodologist.vsum.service.MetaModelService;

/**
 * Checks {@code GET /v1/meta-models/{id}/dependencies} with the real security configuration,
 * exception handling and JSON mapping. The context leaves out persistence.
 */
@SpringBootTest(classes = MetaModelControllerDependenciesTest.TestApplication.class)
class MetaModelControllerDependenciesTest {
  private static final Long CALLER_ID = 1L;

  @Autowired WebApplicationContext context;

  @MockitoBean MetaModelService metaModelService;
  @MockitoBean MetaModelDependencyService metaModelDependencyService;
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
  void findDependencies_serializesTheResolvedGraph() throws Exception {
    MetaModelDependencyResponse response =
        MetaModelDependencyResponse.builder()
            .metaModelId(10L)
            .metaModels(
                List.of(
                    new ResolvedMetaModelDependencyResponse(
                        MetaModelResponse.builder().id(12L).name("stoex").build(), true)))
            .dependencies(List.of(new MetaModelDependencyEdgeResponse(10L, 12L)))
            .unresolvedReferences(
                List.of(new UnresolvedEcoreReferenceResponse(10L, "missing.ecore")))
            .build();
    when(metaModelDependencyService.resolve(CALLER_ID, 10L, 7L)).thenReturn(response);

    mockMvc
        .perform(get("/api/v1/meta-models/10/dependencies").param("vsumId", "7").with(user()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.metaModelId").value(10))
        .andExpect(jsonPath("$.data.metaModels[0].metaModel.id").value(12))
        .andExpect(jsonPath("$.data.metaModels[0].metaModel.name").value("stoex"))
        .andExpect(jsonPath("$.data.metaModels[0].inVsum").value(true))
        .andExpect(jsonPath("$.data.dependencies[0].sourceId").value(10))
        .andExpect(jsonPath("$.data.dependencies[0].targetId").value(12))
        .andExpect(jsonPath("$.data.unresolvedReferences[0].metaModelId").value(10))
        .andExpect(jsonPath("$.data.unresolvedReferences[0].reference").value("missing.ecore"));
  }

  @Test
  void findDependencies_passesNoVsum_whenTheParameterIsMissing() throws Exception {
    when(metaModelDependencyService.resolve(CALLER_ID, 10L, null))
        .thenReturn(
            MetaModelDependencyResponse.builder()
                .metaModelId(10L)
                .metaModels(List.of())
                .dependencies(List.of())
                .unresolvedReferences(List.of())
                .build());

    mockMvc
        .perform(get("/api/v1/meta-models/10/dependencies").with(user()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.metaModelId").value(10));
  }

  @Test
  void findDependencies_answersForbidden_whenCallerIsNoMemberOfTheVsum() throws Exception {
    when(metaModelDependencyService.resolve(CALLER_ID, 10L, 7L))
        .thenThrow(new AccessDeniedException("denied"));

    mockMvc
        .perform(get("/api/v1/meta-models/10/dependencies").param("vsumId", "7").with(user()))
        .andExpect(status().isForbidden());
  }

  @Test
  void findDependencies_isForbidden_withoutAToken() throws Exception {
    mockMvc.perform(get("/api/v1/meta-models/10/dependencies")).andExpect(status().isForbidden());
  }

  private static RequestPostProcessor user() {
    Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("caller-sub").build();
    return authentication(
        new KeycloakAuthentication(
            jwt, List.of(new SimpleGrantedAuthority("ROLE_user")), CALLER_ID));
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
    MetaModelController.class
  })
  static class TestApplication {}
}
