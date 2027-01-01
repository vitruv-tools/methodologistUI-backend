package tools.vitruv.methodologist.vsum.controller;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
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
import tools.vitruv.methodologist.user.service.UserService;
import tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelGroupsPutRequest.MetaModelGroup;
import tools.vitruv.methodologist.vsum.service.VsumService;

/** Checks {@code PUT /v1/vsums/{id}/meta-model-groups} with the real security and validation. */
@SpringBootTest(classes = VsumControllerDetailsTest.TestApplication.class)
class VsumControllerMetaModelGroupsTest {
  private static final Long CALLER_ID = 1L;
  private static final String URL = "/api/v1/vsums/7/meta-model-groups";

  @Autowired WebApplicationContext context;

  @MockitoBean VsumService vsumService;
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
  void updateMetaModelGroups_passesTheGroupsOfTheCallerToTheService() throws Exception {
    String body =
        """
        {"metaModelGroups":[
          {"id":"g1","primaryKey":"mm:1","memberKeys":["mm:1","mm:2"],"collapsed":true}
        ]}
        """;

    mockMvc.perform(request(body).with(user())).andExpect(status().isOk());

    verify(vsumService)
        .updateMetaModelGroups(
            CALLER_ID,
            7L,
            List.of(new MetaModelGroup("g1", "mm:1", List.of("mm:1", "mm:2"), true)));
  }

  @Test
  void updateMetaModelGroups_acceptsNoGroups() throws Exception {
    mockMvc.perform(request("{\"metaModelGroups\":[]}").with(user())).andExpect(status().isOk());

    verify(vsumService).updateMetaModelGroups(CALLER_ID, 7L, List.of());
  }

  @Test
  void updateMetaModelGroups_rejectsAGroupWithOneMember() throws Exception {
    String body =
        """
        {"metaModelGroups":[{"id":"g1","primaryKey":"mm:1","memberKeys":["mm:1"],"collapsed":true}]}
        """;

    mockMvc.perform(request(body).with(user())).andExpect(status().isBadRequest());

    verifyNoInteractions(vsumService);
  }

  @Test
  void updateMetaModelGroups_rejectsAMissingList() throws Exception {
    mockMvc.perform(request("{}").with(user())).andExpect(status().isBadRequest());

    verifyNoInteractions(vsumService);
  }

  @Test
  void updateMetaModelGroups_answersForbidden_forAViewer() throws Exception {
    doThrow(new AccessDeniedException("denied"))
        .when(vsumService)
        .updateMetaModelGroups(eq(CALLER_ID), eq(7L), anyList());

    mockMvc
        .perform(request("{\"metaModelGroups\":[]}").with(user()))
        .andExpect(status().isForbidden());
  }

  @Test
  void updateMetaModelGroups_isRejected_withoutAToken() throws Exception {
    mockMvc.perform(request("{\"metaModelGroups\":[]}")).andExpect(status().isForbidden());

    verifyNoInteractions(vsumService);
  }

  private static MockHttpServletRequestBuilder request(String body) {
    return put(URL).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static RequestPostProcessor user() {
    Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("caller-sub").build();
    return authentication(
        new KeycloakAuthentication(
            jwt, List.of(new SimpleGrantedAuthority("ROLE_user")), CALLER_ID));
  }
}
