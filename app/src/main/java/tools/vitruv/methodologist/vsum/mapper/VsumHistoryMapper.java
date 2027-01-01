package tools.vitruv.methodologist.vsum.mapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.controller.dto.response.VsumHistoryResponse;
import tools.vitruv.methodologist.vsum.model.FineGranularMetaModelRelation;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumHistory;
import tools.vitruv.methodologist.vsum.model.VsumScenario;
import tools.vitruv.methodologist.vsum.model.VsumView;

/**
 * MapStruct mapper that converts a domain {@link Vsum} aggregate into a serializable {@link
 * VsumRepresentation} used for VSUM history snapshots.
 *
 * <p>Unmapped targets are ignored and the mapper is exposed as a Spring bean.
 *
 * @see Mapper
 */
@Mapper(unmappedTargetPolicy = ReportingPolicy.IGNORE, componentModel = "spring")
public interface VsumHistoryMapper {

  /**
   * Builds a {@link VsumRepresentation} from the given {@link Vsum}.
   *
   * <p>Populates: \- \`vsumUsers\`: IDs of users from the VSUM aggregate. \- \`metaModels\`: IDs of
   * meta model sources. \- \`metaModelsRealation\`: Relation DTOs produced by {@link
   * #toMetaModelsRelation(Set)}.
   *
   * @param vsum the aggregate to transform; must not be \`null\`
   * @return a new representation reflecting the current VSUM state
   */
  default VsumRepresentation toVsumRepresentation(Vsum vsum) {
    return VsumRepresentation.builder()
        .vsumUsers(
            vsum.getVsumUsers().stream()
                .map(vsumUser -> vsumUser.getUser().getId())
                .collect(Collectors.toSet()))
        .metaModels(
            vsum.getVsumMetaModels().stream()
                .map(metaModel -> metaModel.getMetaModel().getSource().getId())
                .collect(Collectors.toSet()))
        .metaModelNames(
            vsum.getVsumMetaModels().stream()
                .collect(
                    Collectors.toMap(
                        metaModel -> metaModel.getMetaModel().getSource().getId(),
                        metaModel ->
                            metaModel.getName() == null
                                ? metaModel.getMetaModel().getName()
                                : metaModel.getName(),
                        (first, second) -> first,
                        HashMap::new)))
        .metaModelsRealation(toMetaModelsRelation(vsum.getMetaModelRelations()))
        .views(toView(vsum.getViews()))
        .build();
  }

  /**
   * Like {@link #toVsumRepresentation(Vsum)}, and also holds the given change scenarios of the
   * VSUM.
   *
   * @param vsum the aggregate to transform; must not be {@code null}
   * @param scenarios the VSUM's scenarios in their order; must not be {@code null}
   * @return a new representation reflecting the current VSUM state with its scenarios
   */
  default VsumRepresentation toVsumRepresentation(Vsum vsum, List<VsumScenario> scenarios) {
    VsumRepresentation representation = toVsumRepresentation(vsum);
    representation.setScenarios(toScenarios(scenarios));
    return representation;
  }

  /**
   * Maps change scenarios to representation DTOs, keeping their order. Each DTO gets its own copy
   * of the steps, so the snapshot does not share a list with the entity.
   *
   * @param scenarios the scenarios to transform; must not be {@code null}
   * @return a list of scenario DTOs in the same order
   */
  default List<VsumRepresentation.Scenario> toScenarios(List<VsumScenario> scenarios) {
    return scenarios.stream()
        .map(
            scenario ->
                VsumRepresentation.Scenario.builder()
                    .id(scenario.getId())
                    .name(scenario.getName())
                    .steps(new ArrayList<>(scenario.getSteps()))
                    .build())
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /**
   * Maps domain {@link MetaModelRelation} entities to representation DTOs.
   *
   * <p>Extracts \`sourceId\`, \`targetId\`, and \`relationFileStorage\`.
   *
   * @param metaModelRelations the relations to transform; must not be \`null\`
   * @return a set of relation DTOs for the representation
   */
  default Set<VsumRepresentation.MetaModelRelation> toMetaModelsRelation(
      Set<MetaModelRelation> metaModelRelations) {
    if (metaModelRelations == null) {
      return Set.of();
    }
    return metaModelRelations.stream()
        .map(
            metaModelRelation ->
                VsumRepresentation.MetaModelRelation.builder()
                    .sourceId(metaModelRelation.getSource().getSource().getId())
                    .targetId(metaModelRelation.getTarget().getSource().getId())
                    .relationFileStorage(
                        metaModelRelation.getReactionFileStorage() == null
                            ? null
                            : metaModelRelation.getReactionFileStorage().getId())
                    .fineGranularMetaModelRelationSet(
                        toFineGranularMetaModelRelations(
                            metaModelRelation.getFineGranularMetaModelRelationSet()))
                    .build())
        .collect(Collectors.toSet());
  }

  /**
   * Maps domain fine-granular relations to history representation DTOs.
   *
   * @param relations the fine-granular relations; may be {@code null}
   * @return a set of fine-granular DTOs for the representation
   */
  default Set<VsumRepresentation.FineGranularMetaModelRelation> toFineGranularMetaModelRelations(
      Set<FineGranularMetaModelRelation> relations) {
    if (relations == null || relations.isEmpty()) {
      return Set.of();
    }
    return relations.stream()
        .map(
            relation ->
                VsumRepresentation.FineGranularMetaModelRelation.builder()
                    .sourceId(relation.getSourceId())
                    .targetId(relation.getTargetId())
                    .reactionFileStorageId(
                        relation.getReactionFileStorage() == null
                            ? null
                            : relation.getReactionFileStorage().getId())
                    .lowCodeReactionTemplate(relation.getLowCodeReactionTemplate())
                    .lowCodeReactionTemplateParams(
                        relation.getLowCodeReactionTemplateParams() == null
                            ? null
                            : new HashMap<>(relation.getLowCodeReactionTemplateParams()))
                    .build())
        .collect(Collectors.toCollection(HashSet::new));
  }

  /**
   * Maps domain {@link VsumView} entities to representation view DTOs.
   *
   * <p>Each mapped view contains its ID, name and description, the related meta model source IDs
   * and its associated file storage identifier.
   *
   * @param views the VSUM views to transform; must not be {@code null}
   * @return a set of mapped {@link VsumRepresentation.View} entries for history representation
   */
  default Set<VsumRepresentation.View> toView(Set<VsumView> views) {
    return views.stream()
        .map(
            view ->
                VsumRepresentation.View.builder()
                    .id(view.getId())
                    .name(view.getName())
                    .description(view.getDescription())
                    .metaModelIds(
                        view.getViewMetaModels().stream()
                            .map(
                                vsumViewMetaModel ->
                                    vsumViewMetaModel.getMetaModel().getSource().getId())
                            .sorted()
                            .toList())
                    .fileStorageId(view.getFileStorage().getId())
                    .build())
        .collect(Collectors.toSet());
  }

  /**
   * Converts a {@link VsumHistory} domain entity into a {@link VsumHistoryResponse} DTO.
   *
   * <p>This mapping exposes the fields required by API clients (for example {@code id} and {@code
   * createdAt}) and is intended to be used by MapStruct-generated implementations. Implementations
   * should handle a {@code null} source by returning {@code null}.
   *
   * @param vsumHistory the source history entity to map; may be {@code null}
   * @return a populated {@link VsumHistoryResponse} or {@code null} when {@code vsumHistory} is
   *     {@code null}
   */
  VsumHistoryResponse toVsumHistoryResponse(VsumHistory vsumHistory);
}
