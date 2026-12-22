package tools.vitruv.methodologist.vsum.controller.dto.response;

/**
 * Response payload with the Ecore content of a meta model within a VSUM, the counterpart of {@link
 * tools.vitruv.methodologist.vsum.controller.dto.request.VsumMetaModelEcorePutRequest}.
 *
 * @param ecore the complete serialized Ecore (XMI) content of the project's meta model copy
 */
public record VsumMetaModelEcoreResponse(String ecore) {}
