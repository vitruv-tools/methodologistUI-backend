package tools.vitruv.methodologist.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.Reader;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

/**
 * Checks on a real Tomcat with the upload settings of the main {@code application.properties} that
 * a client which reads the response only after it has sent the whole body gets the 413 {@link
 * ErrorResponse} for every upload the request limit admits.
 *
 * <p>Tomcat answers as soon as a limit is exceeded and then reads at most {@code
 * server.tomcat.max-swallow-size} of the rest of the body. If more is left, closing the connection
 * resets it, and such a client, like the JDK {@code HttpClient} used here, gets an I/O error
 * instead of the response. Spring's multipart writer gives each part a Content-Length, so Tomcat
 * rejects a file over the limit right after the part headers and nearly the whole request is left
 * unread; a browser omits it, and Tomcat reads up to the file limit first.
 *
 * <p>The main {@code application.properties} is read from the sources because the empty test one
 * hides it.
 */
@SpringBootTest(
    classes = MaxUploadSizeExceededTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1")
class MaxUploadSizeSwallowTest {

  private static final List<String> UPLOAD_SETTINGS =
      List.of(
          "spring.servlet.multipart.max-file-size",
          "spring.servlet.multipart.max-request-size",
          "server.tomcat.max-swallow-size");

  /** Room for the multipart boundaries and part headers, so the request stays within its limit. */
  private static final int MULTIPART_OVERHEAD = 64 * 1024;

  private final ObjectMapper mapper = new ObjectMapper();

  @LocalServerPort int port;

  @Value("${spring.servlet.multipart.max-file-size}")
  DataSize maxFileSize;

  @Value("${spring.servlet.multipart.max-request-size}")
  DataSize maxRequestSize;

  private record Result(int status, String body) {}

  @DynamicPropertySource
  static void uploadSettingsFromApplicationProperties(DynamicPropertyRegistry registry)
      throws IOException {
    Properties properties = new Properties();
    try (Reader reader =
        Files.newBufferedReader(Path.of("src/main/resources/application.properties"))) {
      properties.load(reader);
    }
    for (String key : UPLOAD_SETTINGS) {
      String value =
          Objects.requireNonNull(
              properties.getProperty(key), key + " is not set in application.properties");
      registry.add(key, () -> value);
    }
  }

  /**
   * Uploads a file of the given size. Buffering gives the request a Content-Length, as a browser
   * sends it, and the JDK client sends the whole body before it reads the response.
   */
  private Result upload(long size) {
    var body = new LinkedMultiValueMap<String, Object>();
    body.add(
        "file",
        new ByteArrayResource(new byte[Math.toIntExact(size)]) {
          @Override
          public String getFilename() {
            return "model.ecore";
          }
        });
    var httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    return RestClient.builder()
        .requestFactory(
            new BufferingClientHttpRequestFactory(new JdkClientHttpRequestFactory(httpClient)))
        .baseUrl("http://127.0.0.1:" + port)
        .build()
        .post()
        .uri("/test/upload")
        .contentType(MediaType.MULTIPART_FORM_DATA)
        .body(body)
        .exchange(
            (request, response) ->
                new Result(
                    response.getStatusCode().value(),
                    new String(response.getBody().readAllBytes())));
  }

  private void assertPayloadTooLarge(Result result) throws IOException {
    assertThat(result.status()).isEqualTo(413);
    JsonNode error = mapper.readTree(result.body());
    assertThat(error.get("error").asText()).isEqualTo("PAYLOAD_TOO_LARGE");
    assertThat(error.get("path").asText()).isEqualTo("/test/upload");
  }

  @Test
  void fileJustOverTheFileLimit_isPayloadTooLarge() throws IOException {
    assertPayloadTooLarge(upload(maxFileSize.toBytes() + 1024));
  }

  @Test
  void fileFillingTheWholeRequestLimit_isPayloadTooLarge() throws IOException {
    assertPayloadTooLarge(upload(maxRequestSize.toBytes() - MULTIPART_OVERHEAD));
  }
}
