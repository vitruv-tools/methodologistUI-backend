package tools.vitruv.methodologist.apihandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.netty.handler.timeout.ReadTimeoutException;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.vitruv.methodologist.apihandler.dto.response.KeycloakWebToken;
import tools.vitruv.methodologist.exception.LatestChangesNotSavedException;
import tools.vitruv.methodologist.exception.UncheckedRuntimeException;

@ExtendWith(MockitoExtension.class)
class CollaborationServiceApiHandlerTest {

  private static final String CLIENT_ID = "methodologist-backend";
  private static final String CLIENT_SECRET = "backend-secret";
  private static final int MAX_RETRIES = 2;
  private static final Duration RETRY_DELAY = Duration.ofMillis(1);

  @Mock private KeycloakApiHandler keycloakApiHandler;

  private MockWebServer collaborationServer;
  private CollaborationServiceApiHandler handler;

  @BeforeEach
  void setUp() throws IOException {
    collaborationServer = new MockWebServer();
    collaborationServer.start();
    handler = handlerFor(collaborationServer.url("/").toString(), CLIENT_ID, CLIENT_SECRET);
  }

  @AfterEach
  void tearDown() throws IOException {
    collaborationServer.shutdown();
  }

  @Test
  void requestReload_postsToTheReloadEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestReload(42L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/42/reload");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
  }

  @Test
  void requestReload_reusesTheCachedToken() throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestReload(1L);
    handler.requestReload(2L);

    verify(keycloakApiHandler, times(1)).getClientCredentialsTokenOrThrow(CLIENT_ID, CLIENT_SECRET);
    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(collaborationServer.takeRequest(1, TimeUnit.SECONDS).getHeader("Authorization"))
        .isEqualTo("Bearer service-token");
  }

  @Test
  void requestReload_retriesWithANewToken_afterTheCollaborationServerRejectedTheCachedOne()
      throws InterruptedException {
    givenTokens("revoked-token", "new-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestReload(1L);

    assertThat(collaborationServer.takeRequest(1, TimeUnit.SECONDS).getHeader("Authorization"))
        .isEqualTo("Bearer revoked-token");
    assertThat(collaborationServer.takeRequest(1, TimeUnit.SECONDS).getHeader("Authorization"))
        .isEqualTo("Bearer new-token");
  }

  @Test
  void requestReload_fails_whenTheNewTokenIsRejectedToo_andFetchesAnotherOneNextTime()
      throws InterruptedException {
    givenTokens("revoked-token", "rejected-token", "next-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.requestReload(1L))
        .isInstanceOf(WebClientResponseException.Unauthorized.class);
    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
    handler.requestReload(1L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(collaborationServer.takeRequest(1, TimeUnit.SECONDS).getHeader("Authorization"))
        .isEqualTo("Bearer next-token");
  }

  @Test
  void requestReload_retriesWithTheSameToken_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestReload(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
    verify(keycloakApiHandler, times(1)).getClientCredentialsTokenOrThrow(CLIENT_ID, CLIENT_SECRET);
  }

  @Test
  void requestReload_retries_whenTheCollaborationServerAsksToWait() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(429));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestReload(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void requestReload_failsWithTheLastError_afterTheLastRetry() {
    givenTokens("service-token");
    for (int i = 0; i <= MAX_RETRIES; i++) {
      collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    }
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.requestReload(1L))
        .isInstanceOf(WebClientResponseException.ServiceUnavailable.class);
    assertThat(collaborationServer.getRequestCount()).isEqualTo(1 + MAX_RETRIES);
  }

  @Test
  void requestReload_doesNotRetry_whenTheCollaborationServerRejectsTheRequest() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(400));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.requestReload(1L))
        .isInstanceOf(WebClientResponseException.BadRequest.class);
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void requestReload_fails_whenTheCollaborationServerCannotBeReached() throws IOException {
    givenTokens("service-token");
    collaborationServer.shutdown();

    assertThatThrownBy(() -> handler.requestReload(1L))
        .isInstanceOf(WebClientRequestException.class)
        .hasMessageNotContaining("service-token");
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS) // guards against a hang; the timeout itself is 3 s
  void requestReload_failsWithTheResponseTimeout_whenTheCollaborationServerDoesNotAnswer() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
    // without retries, so the test waits for one timeout only
    CollaborationServiceApiHandler withoutRetries =
        new CollaborationServiceApiHandler(
            collaborationServer.url("/").toString(),
            CLIENT_ID,
            CLIENT_SECRET,
            0,
            RETRY_DELAY,
            keycloakApiHandler);

    assertThatThrownBy(() -> withoutRetries.requestReload(1L))
        .isInstanceOf(WebClientRequestException.class)
        .hasRootCauseInstanceOf(ReadTimeoutException.class);
  }

  @Test
  void requestClose_postsToTheCloseEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestClose(42L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/42/close");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
  }

  @Test
  void requestClose_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestClose(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void requestClose_retriesWithANewToken_afterTheCollaborationServerRejectedTheCachedOne()
      throws InterruptedException {
    givenTokens("revoked-token", "new-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestClose(1L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    RecordedRequest retried = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(retried.getPath()).isEqualTo("/internal/projects/1/close");
    assertThat(retried.getHeader("Authorization")).isEqualTo("Bearer new-token");
  }

  @Test
  void requestClose_doesNotRetry_whenTheCollaborationServerRejectsTheRequest() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(400));

    assertThatThrownBy(() -> handler.requestClose(1L))
        .isInstanceOf(WebClientResponseException.BadRequest.class);
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void requestFlush_postsToTheFlushEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(204));

    handler.requestFlush(42L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/42/flush");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
  }

  @Test
  void requestFlush_failsWithTheReason_whenTheChangesCouldNotBeSaved_withoutRetrying() {
    givenTokens("service-token");
    collaborationServer.enqueue(
        new MockResponse()
            .setResponseCode(409)
            .setHeader("Content-Type", "text/plain")
            .setBody("View names must be unique"));

    assertThatThrownBy(() -> handler.requestFlush(1L))
        .isInstanceOf(LatestChangesNotSavedException.class)
        .hasMessage("The latest changes could not be saved: View names must be unique");
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void requestFlush_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(204));

    handler.requestFlush(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void requestAccessCheck_postsToTheProjectCheckAccessEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestAccessCheck(7L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/7/check-access");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
    assertThat(request.getBodySize()).isZero();
  }

  @Test
  void requestUserAccessCheck_postsToTheUserCheckAccessEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestUserAccessCheck(42L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/users/42/check-access");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
    assertThat(request.getBodySize()).isZero();
  }

  @Test
  void requestAccessCheck_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestAccessCheck(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void requestUserAccessCheck_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestUserAccessCheck(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void requestAccessCheck_retries_whenTheConnectionFails() throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(
        new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestAccessCheck(1L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    RecordedRequest retried = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(retried.getPath()).isEqualTo("/internal/projects/1/check-access");
  }

  @Test
  void requestAccessCheck_retriesWithANewToken_afterTheCachedOneWasRejected()
      throws InterruptedException {
    givenTokens("revoked-token", "new-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestAccessCheck(1L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    RecordedRequest retried = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(retried.getPath()).isEqualTo("/internal/projects/1/check-access");
    assertThat(retried.getHeader("Authorization")).isEqualTo("Bearer new-token");
  }

  @Test
  void requestUserAccessCheck_retriesWithANewToken_afterTheCachedOneWasRejected()
      throws InterruptedException {
    givenTokens("revoked-token", "new-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.requestUserAccessCheck(42L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    RecordedRequest retried = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(retried.getPath()).isEqualTo("/internal/users/42/check-access");
    assertThat(retried.getHeader("Authorization")).isEqualTo("Bearer new-token");
  }

  @Test
  void requestAccessCheck_doesNotRetry_whenTheCollaborationServerDoesNotKnowTheEndpoint() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(404));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.requestAccessCheck(1L))
        .isInstanceOf(WebClientResponseException.NotFound.class);
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void requestUserAccessCheck_doesNotRetry_whenTheCollaborationServerDoesNotKnowTheEndpoint() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(404));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.requestUserAccessCheck(1L))
        .isInstanceOf(WebClientResponseException.NotFound.class);
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void notifyPublishStatusChanged_postsToThePublishStatusEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.notifyPublishStatusChanged(7L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/7/publish-status");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
    assertThat(request.getBodySize()).isZero();
  }

  @Test
  void notifyPublishStatusChanged_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.notifyPublishStatusChanged(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void notifyPublishStatusChanged_retriesWithANewToken_afterTheCachedOneWasRejected()
      throws InterruptedException {
    givenTokens("old-token", "new-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(401));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.notifyPublishStatusChanged(7L);

    collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    RecordedRequest retried = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(retried.getPath()).isEqualTo("/internal/projects/7/publish-status");
    assertThat(retried.getHeader("Authorization")).isEqualTo("Bearer new-token");
  }

  @Test
  void notifyPublishStatusChanged_doesNotRetry_whenTheCollaborationServerDoesNotKnowTheEndpoint() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(404));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    assertThatThrownBy(() -> handler.notifyPublishStatusChanged(1L))
        .isInstanceOf(WebClientResponseException.NotFound.class);
    assertThat(collaborationServer.getRequestCount()).isOne();
  }

  @Test
  void notifyRuleSetsChanged_postsToTheRuleSetsEndpoint_withTheServiceAccountToken()
      throws InterruptedException {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.notifyRuleSetsChanged(7L);

    RecordedRequest request = collaborationServer.takeRequest(1, TimeUnit.SECONDS);
    assertThat(request).isNotNull();
    assertThat(request.getMethod()).isEqualTo("POST");
    assertThat(request.getPath()).isEqualTo("/internal/projects/7/rule-sets");
    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer service-token");
    assertThat(request.getBodySize()).isZero();
  }

  @Test
  void notifyRuleSetsChanged_retries_whenTheCollaborationServerFails() {
    givenTokens("service-token");
    collaborationServer.enqueue(new MockResponse().setResponseCode(503));
    collaborationServer.enqueue(new MockResponse().setResponseCode(202));

    handler.notifyRuleSetsChanged(1L);

    assertThat(collaborationServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  void isTransient_onlyForFailuresThatMayPassWhenSentAgain() {
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(500))).isTrue();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(502))).isTrue();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(503))).isTrue();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(429))).isTrue();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(400))).isFalse();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(401))).isFalse();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(403))).isFalse();
    assertThat(CollaborationServiceApiHandler.isTransient(responseError(404))).isFalse();
    assertThat(CollaborationServiceApiHandler.isTransient(new IllegalStateException("bug")))
        .isFalse();
  }

  @Test
  void requestReload_sendsNothing_whenNoTokenCanBeFetched() {
    when(keycloakApiHandler.getClientCredentialsTokenOrThrow(CLIENT_ID, CLIENT_SECRET))
        .thenThrow(new UncheckedRuntimeException("Keycloak down"));

    assertThatThrownBy(() -> handler.requestReload(1L))
        .isInstanceOf(UncheckedRuntimeException.class);
    assertThat(collaborationServer.getRequestCount()).isZero();
  }

  @Test
  void isDisabledAndSendsNothing_whenTheCollaborationUrlIsMissing() {
    CollaborationServiceApiHandler unconfigured = handlerFor("", CLIENT_ID, CLIENT_SECRET);

    unconfigured.requestReload(1L);
    unconfigured.requestClose(1L);
    unconfigured.requestAccessCheck(1L);
    unconfigured.requestUserAccessCheck(1L);
    unconfigured.requestFlush(1L);

    assertThat(unconfigured.isEnabled()).isFalse();
    verifyNoInteractions(keycloakApiHandler);
  }

  @Test
  void isDisabledAndSendsNothing_whenTheClientCredentialsAreMissing() {
    String url = collaborationServer.url("/").toString();
    CollaborationServiceApiHandler withoutSecret = handlerFor(url, CLIENT_ID, "");
    CollaborationServiceApiHandler withoutClientId = handlerFor(url, " ", CLIENT_SECRET);

    withoutSecret.requestReload(1L);
    withoutClientId.requestReload(1L);
    withoutSecret.requestClose(1L);
    withoutClientId.requestClose(1L);
    withoutSecret.requestAccessCheck(1L);
    withoutClientId.requestUserAccessCheck(1L);

    assertThat(withoutSecret.isEnabled()).isFalse();
    assertThat(withoutClientId.isEnabled()).isFalse();
    verifyNoInteractions(keycloakApiHandler);
    assertThat(collaborationServer.getRequestCount()).isZero();
  }

  @Test
  void isEnabled_whenUrlAndClientCredentialsAreConfigured() {
    assertThat(handler.isEnabled()).isTrue();
  }

  private CollaborationServiceApiHandler handlerFor(
      String url, String clientId, String clientSecret) {
    return new CollaborationServiceApiHandler(
        url, clientId, clientSecret, MAX_RETRIES, RETRY_DELAY, keycloakApiHandler);
  }

  private static WebClientResponseException responseError(int status) {
    return WebClientResponseException.create(status, "error", null, null, null);
  }

  private void givenTokens(String first, String... more) {
    KeycloakWebToken[] moreTokens = new KeycloakWebToken[more.length];
    for (int i = 0; i < more.length; i++) {
      moreTokens[i] = token(more[i]);
    }
    when(keycloakApiHandler.getClientCredentialsTokenOrThrow(CLIENT_ID, CLIENT_SECRET))
        .thenReturn(token(first), moreTokens);
  }

  private static KeycloakWebToken token(String accessToken) {
    return KeycloakWebToken.builder().accessToken(accessToken).expiresIn(300).build();
  }
}
