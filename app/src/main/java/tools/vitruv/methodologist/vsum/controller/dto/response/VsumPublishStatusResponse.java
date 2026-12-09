package tools.vitruv.methodologist.vsum.controller.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Response DTO for the collaboration server telling whether a publish of a VSUM is running and
 * which version is the newest, so it can show both to everyone who has the project open.
 */
@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class VsumPublishStatusResponse {

  /** {@code true} while a publish is building its snapshot. */
  private boolean running;

  /** First and last name of the user who started the running publish; {@code null} if none runs. */
  private String startedBy;

  /** Number of the newest stable version; {@code null} if nothing has been published yet. */
  private Integer latestVersion;
}
