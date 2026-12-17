package tools.vitruv.methodologist.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;

/**
 * Checks on a real Tomcat with the upload settings of the main {@code application.properties} that
 * a rejected upload within the request limit still gets its 413 {@link ErrorResponse}.
 *
 * <p>Tomcat answers as soon as a limit is exceeded and afterwards reads at most {@code
 * server.tomcat.max-swallow-size} of the remaining body before it closes the connection. If more is
 * left, the connection is reset and a client that sends the whole body before reading, such as a
 * browser or the JDK {@code HttpClient} used here, gets a network error instead of the response.
 *
 * <p>The main {@code application.properties} is read from the sources because the empty test one
 * hides it on the test classpath.
 */
@SpringBootTest(
    classes = MaxUploadSizeExceededTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1")
class UploadRejectionResponseTest {

  private static final String BOUNDARY = "upload-rejection-test";

  /** Room for the multipart boundaries and part headers, so the request stays within its limit. */
  private static final int MULTIPART_OVERHEAD = 64 * 1024;

  private static Properties applicationProperties;

  private final ObjectMapper mapper = new ObjectMapper();

  @LocalServerPort int port;

  @DynamicPropertySource
  static void uploadSettings(DynamicPropertyRegistry registry) throws IOException {
    applicationProperties = new Properties();
    try (Reader reader =
        Files.newBufferedReader(Path.of("src/main/resources/application.properties"))) {
      applicationProperties.load(reader);
    }
    for (String key :
        new String[] {
          "spring.servlet.multipart.max-file-size",
          "spring.servlet.multipart.max-request-size",
          "server.tomcat.max-swallow-size"
        }) {
      String value = applicationProperties.getProperty(key);
      if (value != null) {
        registry.add(key, () -> value);
      }
    }
  }

  private static long maxRequestSize() {
    return DataSize.parse(
            applicationProperties.getProperty("spring.servlet.multipart.max-request-size"))
        .toBytes();
  }

  private static byte[] multipartBody(int fileSize) throws IOException {
    var body = new ByteArrayOutputStream();
    body.writeBytes(
        ("--"
                + BOUNDARY
                + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"model.ecore\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII));
    body.write(new byte[fileSize]);
    body.writeBytes(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII));
    return body.toByteArray();
  }

  @Test
  void fileOverTheFileLimitFillingTheRequestLimit_getsTheJsonPayloadTooLarge() throws Exception {
    int fileSize = Math.toIntExact(maxRequestSize() - MULTIPART_OVERHEAD);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/test/upload"))
            .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
            .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody(fileSize)))
            .build();

    HttpResponse<String> response;
    try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      response = client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    assertThat(response.statusCode()).isEqualTo(413);
    JsonNode error = mapper.readTree(response.body());
    assertThat(error.get("error").asText()).isEqualTo("PAYLOAD_TOO_LARGE");
    assertThat(error.get("path").asText()).isEqualTo("/test/upload");
  }
}
