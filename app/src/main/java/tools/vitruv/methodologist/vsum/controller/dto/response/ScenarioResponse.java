package tools.vitruv.methodologist.vsum.controller.dto.response;

import java.time.Instant;
import java.util.List;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;

/** Response DTO representing a change scenario of a VSUM, with its steps in order. */
public record ScenarioResponse(
    Long id,
    Long vsumId,
    String name,
    List<ScenarioStep> steps,
    Instant createdAt,
    Instant updatedAt) {}
