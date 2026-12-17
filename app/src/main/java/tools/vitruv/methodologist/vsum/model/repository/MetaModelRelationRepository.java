package tools.vitruv.methodologist.vsum.model.repository;

import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;

/**
 * Repository for managing {@link MetaModelRelation} entities. Provides CRUD operations through
 * {@link CrudRepository}.
 */
@Repository
public interface MetaModelRelationRepository extends CrudRepository<MetaModelRelation, Long> {
  /**
   * Retrieves all {@link MetaModelRelation} entities associated with the given {@link Vsum}.
   *
   * <p>Returns an empty list if no relations are found. Order is unspecified.
   *
   * @param vsum the VSUM aggregate to filter by; must not be {@code null}
   * @return a list of matching {@link MetaModelRelation} entities
   */
  List<MetaModelRelation> findAllByVsum(Vsum vsum);

  /**
   * Deletes all {@link MetaModelRelation} entities associated with the specified {@link Vsum}.
   *
   * @param vsum the VSUM whose metamodel relations should be deleted
   */
  void deleteMetaModelRelationByVsum(Vsum vsum);

  /**
   * Returns the ids of the VSUMs whose relations use the given reaction file.
   *
   * @param reactionFileId the id of the reaction file
   * @return the distinct VSUM ids; empty if no relation uses the file
   */
  @Query(
      """
          select distinct r.vsum.id from MetaModelRelation r
          where r.reactionFileStorage.id = ?1""")
  List<Long> findVsumIdsByReactionFileId(Long reactionFileId);

  /**
   * Finds the relations of a VSUM that were removed together with one of their meta models. They
   * are hidden from all other queries (see {@link MetaModelRelation#getRemovedAt()}), so this query
   * is native.
   *
   * @param vsumId the ID of the VSUM
   * @return the removed relations of the VSUM
   */
  @Query(
      value =
          "SELECT * FROM meta_model_relation WHERE vsum_id = :vsumId AND removed_at IS NOT NULL",
      nativeQuery = true)
  List<MetaModelRelation> findRemovedByVsumId(@Param("vsumId") Long vsumId);
}
