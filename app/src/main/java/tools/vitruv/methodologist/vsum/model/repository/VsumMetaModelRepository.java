package tools.vitruv.methodologist.vsum.model.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;

/**
 * Repository interface for accessing and managing {@link VsumMetaModel} entities.
 *
 * <p>Provides methods for querying relationships between {@link
 * tools.vitruv.methodologist.vsum.model.Vsum} and {@link
 * tools.vitruv.methodologist.vsum.model.MetaModel}, including filtering by user ownership and
 * removal state.
 *
 * <p>Methods:
 *
 * <ul>
 *   <li><b>findAllByUser_emailAndRemovedAtIsNull</b> — retrieves all active {@link VsumMetaModel}
 *       associations for a given user, excluding removed entries.
 * </ul>
 */
@Repository
public interface VsumMetaModelRepository extends CrudRepository<VsumMetaModel, Long> {
  /**
   * Retrieves all {@link VsumMetaModel} entries that belong to the specified {@link Vsum}.
   *
   * @param vsum the Vsum entity whose associated VsumMetaModels should be fetched
   * @return list of VsumMetaModel entities linked to the given Vsum
   */
  List<VsumMetaModel> findAllByVsum(Vsum vsum);

  /**
   * Finds the project-specific link for a library meta model source within a VSUM.
   *
   * @param vsum the VSUM containing the meta model
   * @param sourceId the ID of the source meta model in the model library
   * @return the matching project meta model link, if one exists
   */
  @SuppressWarnings("checkstyle:MethodName")
  Optional<VsumMetaModel> findByVsumAndMetaModel_Source_Id(Vsum vsum, Long sourceId);

  /**
   * Retrieves all VsumMetaModel entries where the given MetaModel is used as a source.
   *
   * @param metaModel the MetaModel to search for as a source
   * @return a list of VsumMetaModel entities where the specified MetaModel is used as a source,
   *     returns an empty list if no matches are found
   */
  @SuppressWarnings("checkstyle:MethodName")
  List<VsumMetaModel> findAllByMetaModel_Source(MetaModel metaModel);

  /**
   * Retrieves all VsumMetaModel entries whose metamodel is a clone of one of the given library
   * metamodels. The owning VSUM with its members and the clone are fetched eagerly so callers can
   * read project data, membership and the source ID without additional queries.
   *
   * @param sourceIds the IDs of the library metamodels; must not be {@code null}
   * @return the matching VsumMetaModel entities, or an empty list if none match
   */
  @SuppressWarnings("checkstyle:MethodName")
  @EntityGraph(attributePaths = {"vsum", "vsum.vsumUsers", "vsum.vsumUsers.user", "metaModel"})
  List<VsumMetaModel> findAllByMetaModel_Source_IdIn(Collection<Long> sourceIds);

  /**
   * Retrieves all {@link VsumMetaModel} entities associated with the given {@link Vsum} whose
   * {@code metaModel.source.id} is contained in the provided list of IDs.
   *
   * <p>Returns an empty list if no entities match. Order is unspecified. Duplicate IDs are ignored.
   *
   * @param vsum the VSUM aggregate to filter by; must not be {@code null}
   * @param ids the list of nested {@code metaModel.source.id} values to match; must not be {@code
   *     null} (may be empty)
   * @return a list of matching {@link VsumMetaModel} entities
   */
  @SuppressWarnings("checkstyle:MethodName")
  List<VsumMetaModel> findAllByVsumAndMetaModel_source_idIn(Vsum vsum, Set<Long> ids);

  /**
   * Deletes all {@link VsumMetaModel} associations linked to the specified {@link Vsum}.
   *
   * @param vsum the VSUM whose metamodel associations should be deleted
   */
  void deleteVsumMetaModelByVsum(Vsum vsum);

  /**
   * Finds all VsumMetaModel associations for a given VSUM ID.
   *
   * @param vsumid the ID of the VSUM
   * @return list of VsumMetaModel associations for that VSUM
   */
  List<VsumMetaModel> findByVsumId(Long vsumid);

  /**
   * Finds all VsumMetaModel associations for a given VSUM ID, fetching each metamodel together with
   * its Ecore file in the same query.
   *
   * @param vsumId the ID of the VSUM
   * @return list of VsumMetaModel associations for that VSUM
   */
  @SuppressWarnings("checkstyle:MethodName")
  @EntityGraph(attributePaths = {"metaModel", "metaModel.ecoreFile"})
  List<VsumMetaModel> findAllWithEcoreFileByVsum_Id(Long vsumId);

  /**
   * Finds the library IDs of the meta models of a VSUM: the source of each copy, or the meta model
   * itself if it is no copy. Removed links are left out.
   *
   * @param vsumId the ID of the VSUM
   * @return the library IDs of the VSUM's meta models
   */
  @Query(
      """
      SELECT COALESCE(s.id, m.id) FROM VsumMetaModel vm
      JOIN vm.metaModel m LEFT JOIN m.source s
      WHERE vm.vsum.id = :vsumId
      """)
  Set<Long> findSourceIdsByVsumId(@Param("vsumId") Long vsumId);

  /**
   * Finds the links of a VSUM whose meta model was removed. They are hidden from all other queries
   * (see {@link VsumMetaModel}), so this query is native.
   *
   * @param vsumId the ID of the VSUM
   * @return the removed links of the VSUM
   */
  @Query(
      value = "SELECT * FROM vsum_meta_model WHERE vsum_id = :vsumId AND removed_at IS NOT NULL",
      nativeQuery = true)
  List<VsumMetaModel> findRemovedByVsumId(@Param("vsumId") Long vsumId);

  /**
   * Finds the removed links, in any VSUM, whose copy was cloned from the given library meta model.
   *
   * @param sourceId the ID of the library meta model
   * @return the removed links to copies of that meta model
   */
  @Query(
      value =
          """
          SELECT vmm.* FROM vsum_meta_model vmm
          JOIN meta_model copy ON copy.id = vmm.meta_model_id
          WHERE copy.source_id = :sourceId AND vmm.removed_at IS NOT NULL
          """,
      nativeQuery = true)
  List<VsumMetaModel> findRemovedBySourceId(@Param("sourceId") Long sourceId);
}
