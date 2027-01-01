package tools.vitruv.methodologist.vsum.model.repository;

/**
 * A metamodel of the model library with the identity of its Ecore file, without the file content.
 *
 * @param metaModelId the ID of the library metamodel
 * @param ownerId the ID of the user who owns the metamodel
 * @param ecoreFileId the ID of its Ecore file
 * @param ecoreFilename the file name of its Ecore file
 * @param ecoreSha256 the sha256 of the content of its Ecore file
 */
public record LibraryMetaModelEcore(
    Long metaModelId, Long ownerId, Long ecoreFileId, String ecoreFilename, String ecoreSha256) {}
