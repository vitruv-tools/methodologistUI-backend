package tools.vitruv.methodologist.vsum.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.exception.GlobalExceptionHandlerController;
import tools.vitruv.methodologist.vsum.controller.dto.request.ScenarioPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.ScenarioResponse;
import tools.vitruv.methodologist.vsum.service.VsumScenarioService;

/**
 * Sends scenario requests through Spring MVC with the application's exception handler, to check
 * that invalid bodies are rejected with 400 before they reach the service.
 */
@ExtendWith(MockitoExtension.class)
class VsumScenarioControllerValidationTest {

  private static final String SCENARIOS_URL = "/api/v1/vsums/10/scenarios";
  private static final String SCENARIO_URL = SCENARIOS_URL + "/100";
  private static final String STEP =
      """
      {"metamodel":"http://persons/1.0","eClass":"http://persons/1.0#Person",\
      "feature":null,"kind":"CREATED"}""";

  @Mock VsumScenarioService service;

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    mockMvc =
        MockMvcBuilders.standaloneSetup(new VsumScenarioController(service))
            .setControllerAdvice(new GlobalExceptionHandlerController())
            .build();
  }

  private static String body(String name, String step) {
    return "{\"name\":\"" + name + "\",\"steps\":[" + step + "]}";
  }

  private static MockHttpServletRequestBuilder json(
      MockHttpServletRequestBuilder request, String body) {
    return request.contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private void expectBadRequest(MockHttpServletRequestBuilder request) throws Exception {
    mockMvc.perform(request).andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void create_acceptsAValidScenario() throws Exception {
    KeycloakAuthentication caller = mock(KeycloakAuthentication.class);
    when(caller.getUserId()).thenReturn(1L);
    when(service.create(eq(1L), eq(10L), any(ScenarioPostRequest.class)))
        .thenReturn(new ScenarioResponse(100L, 10L, "Register", List.of(), null, null));

    mockMvc
        .perform(json(post(SCENARIOS_URL), body("Register", STEP)).principal(caller))
        .andExpect(status().isCreated());
  }

  @Test
  void create_rejectsABlankName() throws Exception {
    expectBadRequest(json(post(SCENARIOS_URL), body("  ", STEP)));
  }

  @Test
  void update_rejectsANameLongerThan255Characters() throws Exception {
    expectBadRequest(json(put(SCENARIO_URL), body("n".repeat(256), STEP)));
  }

  @Test
  void create_rejectsAFeatureKindWithoutFeature() throws Exception {
    String step =
        """
        {"metamodel":"http://persons/1.0","eClass":"http://persons/1.0#Person",\
        "kind":"ATTRIBUTE_REPLACED"}""";

    expectBadRequest(json(post(SCENARIOS_URL), body("Rename", step)));
  }

  @Test
  void update_rejectsAnUnknownKind() throws Exception {
    String step =
        """
        {"metamodel":"http://persons/1.0","eClass":"http://persons/1.0#Person",\
        "kind":"RENAMED"}""";

    expectBadRequest(json(put(SCENARIO_URL), body("Rename", step)));
  }
}
