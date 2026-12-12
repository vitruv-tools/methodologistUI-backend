package tools.vitruv.methodologist.general.event;

/**
 * Published when a publish of a VSUM starts or ends: its snapshot was taken, its build succeeded
 * and gave the version its number, or its build failed or was abandoned and the pending version was
 * deleted. It carries no status; the collaboration server asks the backend for the current one.
 *
 * @param vsumId the id of the published VSUM
 */
public record VsumPublishStatusChangedEvent(Long vsumId) {}
