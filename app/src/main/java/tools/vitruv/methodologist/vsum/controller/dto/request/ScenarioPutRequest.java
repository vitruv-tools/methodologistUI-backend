package tools.vitruv.methodologist.vsum.controller.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;

/**
 * Request DTO for updating a change scenario. It replaces the name and all steps, so steps are
 * reordered by sending them in the new order.
 *
 * @param name the scenario's name, at most 255 characters; need not be unique
 * @param steps the steps in the order of the scenario; may be empty
 */
public record ScenarioPutRequest(
    @NotBlank @Size(max = 255) String name, @NotNull List<@NotNull @Valid ScenarioStep> steps) {}
