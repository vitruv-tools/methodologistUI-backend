package tools.vitruv.methodologist.general.model.repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.model.Vsum;

/**
 * Spring Data repository interface for managing StoredFile entities. Provides CRUD operations and
 * custom queries for StoredFile persistence.
 */
public interface FileStorageRepository extends CrudRepository<FileStorage, Long> {

  /**
   * Checks if a file with the specified user, SHA-256 hash, and size already exists in storage,
   * ignoring files of one type. This method helps prevent duplicate file storage by comparing file
   * attributes.
   *
   * @param user the user who owns the file
   * @param sha256 the SHA-256 hash of the file content
   * @param sizeBytes the size of the file in bytes
   * @param ignoredType files of this type do not count, e.g. the copies held by stable versions
   * @return true if a matching file of another type exists, false otherwise
   */
  boolean existsByUserAndSha256AndSizeBytesAndTypeNot(
      User user, String sha256, long sizeBytes, FileEnumType ignoredType);

  /**
   * Finds a {@link tools.vitruv.methodologist.general.model.FileStorage} by its unique identifier
   * and file type. This method is useful when multiple file records may exist with the same
   * identifier but different {@link tools.vitruv.methodologist.general.FileEnumType}, ensuring that
   * the correct type of file is retrieved.
   *
   * @param id the unique identifier of the file storage entry (must not be {@code null})
   * @param type the {@link tools.vitruv.methodologist.general.FileEnumType} representing the
   *     expected file type (must not be {@code null})
   * @return an {@link java.util.Optional} containing the matching {@link
   *     tools.vitruv.methodologist.general.model.FileStorage} if found, or an empty {@link
   *     java.util.Optional} if no match exists
   */
  Optional<FileStorage> findByIdAndType(Long id, FileEnumType type);

  /**
   * Finds a file storage entry by id, type, and owning user email when the user is active.
   *
   * @param id the identifier of the file storage entry
   * @param type the expected file type
   * @param callerId the ID of the owning active user
   * @return the matching file storage entry if it exists, belongs to the caller, and has the
   *     expected type; otherwise an empty optional
   */
  @SuppressWarnings("checkstyle:MethodName")
  Optional<FileStorage> findByIdAndTypeAndUser_IdAndUser_RemovedAtIsNull(
      Long id, FileEnumType type, Long callerId);

  /**
   * Retrieves all {@link FileStorage} entities matching the given set of IDs and file type.
   *
   * @param fileIds the set of file storage IDs to search for (must not be {@code null})
   * @param type the {@link FileEnumType} to filter by (must not be {@code null})
   * @return a list of matching {@link FileStorage} entities; empty if none found
   */
  List<FileStorage> findAllByIdInAndType(Set<Long> fileIds, FileEnumType type);

  /**
   * Finds a {@link tools.vitruv.methodologist.general.model.FileStorage} by its id when the owning
   * user's ID matches the supplied callerId and the user has not been removed (i.e. {@code
   * user.removedAt} is {@code null}).
   *
   * @param id the identifier of the file storage entry (must not be {@code null})
   * @param callerId the ID of the caller / owning user to match (must not be {@code null})
   * @return an {@link java.util.Optional} containing the matching {@link
   *     tools.vitruv.methodologist.general.model.FileStorage} if present and the user is not
   *     removed; otherwise an empty {@link java.util.Optional}
   */
  @SuppressWarnings("checkstyle:MethodName")
  Optional<FileStorage> findByIdAndUser_IdAndUser_RemovedAtIsNull(Long id, Long callerId);

  /**
   * Checks whether the active user with the given ID may read a file: either they uploaded it, it
   * is the Ecore or GenModel file of a metamodel in the shared Model Library, or they are a member
   * of a non-removed VSUM that references it as a metamodel Ecore or GenModel file, a reaction
   * file, an OCL file, a view file, a build artifact, or a copy that the content of one of its
   * published versions refers to.
   *
   * <p>A Model Library metamodel is one the metamodel list shows to every user: it is not removed,
   * not a VSUM's clone ({@code source} is {@code null}), and its owner is not removed. See {@link
   * tools.vitruv.methodologist.vsum.model.repository.MetaModelSpecifications}.
   *
   * @param fileId the identifier of the file storage entry
   * @param callerId the ID of the requesting user
   * @return {@code true} if the file exists and the caller may read it
   */
  @Query(
      """
      select count(f) > 0 from FileStorage f
      where f.id = :fileId
        and (
          (f.user.id = :callerId and f.user.removedAt is null)
          or (
            exists (
              select 1 from User caller
              where caller.id = :callerId and caller.removedAt is null)
            and exists (
              select 1 from MetaModel m
              where (m.ecoreFile = f or m.genModelFile = f)
                and m.source is null
                and m.removedAt is null
                and m.user.removedAt is null))
          or exists (
            select 1 from VsumUser vu
            where vu.user.id = :callerId
              and vu.user.removedAt is null
              and vu.vsum.removedAt is null
              and (
                exists (
                  select 1 from VsumMetaModel vmm
                  where vmm.vsum = vu.vsum
                    and vmm.removedAt is null
                    and (vmm.metaModel.ecoreFile = f or vmm.metaModel.genModelFile = f))
                or exists (
                  select 1 from MetaModelRelation r
                  where r.vsum = vu.vsum and r.reactionFileStorage = f)
                or exists (
                  select 1 from FineGranularMetaModelRelation g
                  where g.metaModelRelation.vsum = vu.vsum and g.reactionFileStorage = f)
                or exists (
                  select 1 from ConstraintRuleSet c
                  where c.vsum = vu.vsum and c.oclFile = f)
                or exists (
                  select 1 from VsumView v
                  where v.vsum = vu.vsum and v.fileStorage = f)
                or exists (
                  select 1 from VsumBuild b
                  where b.vsum = vu.vsum and b.artifact = f)
                or exists (
                  select 1 from VsumVersion ver join ver.contentFiles cf
                  where ver.vsum = vu.vsum and cf = f))))
      """)
  boolean isReadableBy(@Param("fileId") Long fileId, @Param("callerId") Long callerId);

  /**
   * Finds the reaction files among the given ids that may be attached to relations of a VSUM: those
   * the caller uploaded, and those already used by a relation or fine-granular relation of that
   * VSUM, so collaborators can keep a reaction file another member uploaded. Files of any other
   * type, and files that do not exist, are not returned.
   *
   * @param fileIds the file ids requested by the caller
   * @param callerId the ID of the requesting user
   * @param vsum the VSUM the relations belong to
   * @return the matching reaction files; ids that are missing from the result must be rejected
   */
  @Query(
      """
      SELECT f FROM FileStorage f
      WHERE f.id IN :fileIds
        AND f.type = tools.vitruv.methodologist.general.FileEnumType.REACTION
        AND (
          (f.user.id = :callerId AND f.user.removedAt IS NULL)
          OR EXISTS (
            SELECT 1 FROM MetaModelRelation r
            WHERE r.vsum = :vsum AND r.reactionFileStorage = f)
          OR EXISTS (
            SELECT 1 FROM FineGranularMetaModelRelation g
            WHERE g.metaModelRelation.vsum = :vsum AND g.reactionFileStorage = f))
      """)
  List<FileStorage> findAttachableReactionFiles(
      @Param("fileIds") Set<Long> fileIds,
      @Param("callerId") Long callerId,
      @Param("vsum") Vsum vsum);

  /**
   * Finds the reaction files among the given ids that may be attached to relations of a VSUM when
   * the changes of several users are saved at once: those an owner or member of that VSUM uploaded,
   * and those already used by a relation or fine-granular relation of that VSUM. Files of viewers,
   * of removed users and of users outside the VSUM are not returned, nor are files of any other
   * type or files that do not exist.
   *
   * @param fileIds the requested file ids
   * @param vsum the VSUM the relations belong to
   * @return the matching reaction files; ids that are missing from the result must be rejected
   */
  @Query(
      """
      SELECT f FROM FileStorage f
      WHERE f.id IN :fileIds
        AND f.type = tools.vitruv.methodologist.general.FileEnumType.REACTION
        AND (
          EXISTS (
            SELECT 1 FROM VsumUser vu
            WHERE vu.vsum = :vsum
              AND vu.user = f.user
              AND vu.user.removedAt IS NULL
              AND vu.role IN (
                tools.vitruv.methodologist.vsum.VsumRole.OWNER,
                tools.vitruv.methodologist.vsum.VsumRole.MEMBER))
          OR EXISTS (
            SELECT 1 FROM MetaModelRelation r
            WHERE r.vsum = :vsum AND r.reactionFileStorage = f)
          OR EXISTS (
            SELECT 1 FROM FineGranularMetaModelRelation g
            WHERE g.metaModelRelation.vsum = :vsum AND g.reactionFileStorage = f))
      """)
  List<FileStorage> findReactionFilesAttachableByEditors(
      @Param("fileIds") Set<Long> fileIds, @Param("vsum") Vsum vsum);
}
