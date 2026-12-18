package tools.vitruv.methodologist.config;

import java.util.Collection;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.vitruv.methodologist.user.service.UserService;

/**
 * Spring Security configuration for the application.
 *
 * <p>Configures CORS, stateless session management, and JWT-based OAuth2 resource server support.
 * Method security is enabled via annotations.
 */
@Slf4j
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(jsr250Enabled = true, prePostEnabled = true)
public class SecurityConfiguration {

  /**
   * Realm role of the collaboration server's service account (see {@code realm/methodologist.json}
   * in vitruv-tools/VitruvAuthService). Only this role may call {@code /api/internal/**}.
   */
  public static final String COLLABORATION_SERVICE_ROLE = "collaboration-service";

  private static final String COLLABORATION_SERVICE_AUTHORITY =
      "ROLE_" + COLLABORATION_SERVICE_ROLE;

  private final UserService userService;

  @Value("${allowed.origins:*}")
  private String allowedOrigins;

  @Value("${allowed.headers:*}")
  private String allowedHeaders;

  /**
   * Constructs a new SecurityConfiguration.
   *
   * @param userService the {@link UserService} used for user synchronization and related logic.
   */
  public SecurityConfiguration(UserService userService) {
    this.userService = userService;
  }

  /**
   * Defines the security filter chain.
   *
   * @param http the {@link HttpSecurity} to configure
   * @return the built {@link SecurityFilterChain}
   * @throws Exception on configuration errors
   */
  @Bean
  public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
    return http.csrf(csrf -> csrf.disable())
        .cors(cors -> cors.configurationSource(corsConfigurationSource()))
        .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.OPTIONS, "/**")
                    .permitAll()
                    // Probes must work without a token; details are still only shown to
                    // authenticated users (management.endpoint.health.show-details).
                    .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**")
                    .permitAll()
                    // Actuator endpoints have no @PreAuthorize, so the catch-all below would
                    // otherwise leave every other one open.
                    .requestMatchers("/actuator/**")
                    .hasRole("user")
                    // The LSP handshakes carry their token as a WebSocket subprotocol, see
                    // WebSocketBearerTokenResolver.
                    .requestMatchers(
                        HttpMethod.GET,
                        WebSocketBearerTokenResolver.LSP_PATHS.toArray(String[]::new))
                    .hasRole("user")
                    // Also checked here, so an internal endpoint that misses its @PreAuthorize
                    // is not open.
                    .requestMatchers("/api/internal/**")
                    .hasRole(COLLABORATION_SERVICE_ROLE)
                    .anyRequest()
                    .permitAll())
        .oauth2ResourceServer(
            oauth2 ->
                oauth2
                    .bearerTokenResolver(new WebSocketBearerTokenResolver())
                    .jwt(jwt -> jwt.jwtAuthenticationConverter(customJwtConverter())))
        .addFilterAfter(new UserIdMdcFilter(), BearerTokenAuthenticationFilter.class)
        .build();
  }

  private Converter<Jwt, ? extends AbstractAuthenticationToken> customJwtConverter() {
    return jwt -> {
      var grantedAuthoritiesConverter = new GrantedAuthoritiesConverter();
      var authorities = grantedAuthoritiesConverter.convert(jwt);

      // The collaboration server's service account has no email and is not a platform user.
      Long userId = isCollaborationService(authorities) ? null : syncUser(jwt);

      return new KeycloakAuthentication(jwt, authorities, userId);
    };
  }

  /**
   * Creates or updates the token's user. The first requests of a new user may arrive at the same
   * time and all try to create its row; only one succeeds, since a Keycloak ID is unique, and the
   * others find that row when they try again. Any other integrity violation is thrown.
   *
   * <p>The violation is recognized by the row that now exists, not by the constraint's name:
   * Hibernate reads that name from PostgreSQL's error message, which depends on the server's
   * language.
   *
   * @return the ID of the user's row
   */
  private Long syncUser(Jwt jwt) {
    try {
      return syncWithKeycloak(jwt);
    } catch (DataIntegrityViolationException e) {
      if (!userService.existsByKeycloakId(jwt.getSubject())) {
        throw e;
      }
      log.info("Another request created the token's user at the same time; syncing it again");
      return syncWithKeycloak(jwt);
    }
  }

  private Long syncWithKeycloak(Jwt jwt) {
    return userService.syncWithKeycloak(
        jwt.getSubject(),
        jwt.getClaimAsString("email"),
        jwt.getClaimAsString("preferred_username"),
        jwt.getClaimAsString("given_name"),
        jwt.getClaimAsString("family_name"));
  }

  private static boolean isCollaborationService(Collection<GrantedAuthority> authorities) {
    return authorities != null
        && authorities.stream()
            .map(GrantedAuthority::getAuthority)
            .anyMatch(COLLABORATION_SERVICE_AUTHORITY::equals);
  }

  /**
   * Builds the CORS configuration source used by Spring Security.
   *
   * <p>Configuration includes:
   *
   * <ul>
   *   <li>Allowed origin patterns from {@code allowedOrigins}.
   *   <li>Allowed HTTP methods and headers.
   *   <li>Credentials support and exposed headers (Authorization, Content-Type, Cache-Control,
   *       Pragma, Expires).
   *   <li>Max age for preflight responses.
   * </ul>
   *
   * @return the {@link CorsConfigurationSource} registered for all paths
   */
  @Bean
  public CorsConfigurationSource corsConfigurationSource() {
    var cfg = new CorsConfiguration();
    cfg.setAllowedOriginPatterns(List.of(allowedOrigins.split(",")));
    cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"));
    cfg.setAllowedHeaders(List.of(allowedHeaders.split(",")));
    cfg.setAllowCredentials(true);
    cfg.setExposedHeaders(
        List.of("Authorization", "Content-Type", "Cache-Control", "Pragma", "Expires"));
    cfg.setMaxAge(3600L);
    var source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", cfg);
    return source;
  }
}
