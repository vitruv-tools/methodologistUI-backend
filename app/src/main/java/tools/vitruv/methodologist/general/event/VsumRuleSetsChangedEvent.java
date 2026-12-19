package tools.vitruv.methodologist.general.event;

/**
 * Published when a constraint rule set of a VSUM was created, updated or deleted. It carries no
 * rule sets; the collaboration server only tells the users who have the project open, and they load
 * the rule sets again.
 *
 * @param vsumId the id of the VSUM whose rule sets changed
 */
public record VsumRuleSetsChangedEvent(Long vsumId) {}
