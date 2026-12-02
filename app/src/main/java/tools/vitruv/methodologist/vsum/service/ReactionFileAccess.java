package tools.vitruv.methodologist.vsum.service;

import java.util.List;
import java.util.Set;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.model.repository.FileStorageRepository;
import tools.vitruv.methodologist.vsum.model.Vsum;

/** Whose reaction files may be attached to the relations of a VSUM. */
public enum ReactionFileAccess {

  /**
   * Files the acting user uploaded, and files the VSUM already uses. For changes of a single user.
   */
  UPLOADED_BY_CALLER,

  /**
   * Files any owner or member of the VSUM uploaded, and files the VSUM already uses. For the
   * collaboration server's writeback, which saves the changes of several users as the VSUM's owner.
   */
  UPLOADED_BY_EDITORS;

  /**
   * Finds the reaction files among {@code fileIds} that may be attached to relations of {@code
   * vsum}.
   *
   * @param fileStorageRepository the repository to query
   * @param fileIds the requested file ids
   * @param callerEmail the email of the acting user
   * @param vsum the VSUM the relations belong to
   * @return the matching reaction files; ids that are missing from the result must be rejected
   */
  List<FileStorage> findAttachable(
      FileStorageRepository fileStorageRepository,
      Set<Long> fileIds,
      String callerEmail,
      Vsum vsum) {
    return switch (this) {
      case UPLOADED_BY_CALLER ->
          fileStorageRepository.findAttachableReactionFiles(fileIds, callerEmail, vsum);
      case UPLOADED_BY_EDITORS ->
          fileStorageRepository.findReactionFilesAttachableByEditors(fileIds, vsum);
    };
  }
}
