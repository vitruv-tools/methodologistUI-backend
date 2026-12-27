package tools.vitruv.methodologist.vsum;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import tools.vitruv.methodologist.vsum.model.ScenarioStep;

/**
 * Serializable DTO representing a VSUM configuration: meta models, their relations, and users.
 *
 * <p>Used to persist or transfer a snapshot of a VSUM in JSON form and to rebuild VSUM state.
 *
 * <p>Lombok generates getters, setters, builders, and constructors.
 */
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class VsumRepresentation implements Serializable {
  @Serial private static final long serialVersionUID = 1L;
  private Set<Long> metaModels;
  private Map<Long, String> metaModelNames;
  private Set<MetaModelRelation> metaModelsRealation;
  private Set<Long> vsumUsers;
  private Set<View> views;

  /**
   * The change scenarios of the VSUM, oldest first. {@code null} in snapshots taken before
   * scenarios were stored, and in the manifest of a {@code VsumVersion}, whose scenarios are in its
   * content; a revert to such a snapshot keeps the current scenarios. An empty list means the VSUM
   * had none.
   */
  private List<Scenario> scenarios;

  /** Describes a relation between two meta models and its backing file. */
  @Getter
  @Setter
  @NoArgsConstructor
  @AllArgsConstructor
  @Builder
  public static class MetaModelRelation implements Serializable {
    @Serial private static final long serialVersionUID = 1L;
    private Long sourceId;
    private Long targetId;
    private Long relationFileStorage;
    private Set<FineGranularMetaModelRelation> fineGranularMetaModelRelationSet;
  }

  /** Describes an element-level mapping under a coarse meta-model relation. */
  @Getter
  @Setter
  @NoArgsConstructor
  @AllArgsConstructor
  @Builder
  public static class FineGranularMetaModelRelation implements Serializable {
    @Serial private static final long serialVersionUID = 1L;
    private String sourceId;
    private String targetId;
    private Long reactionFileStorageId;
    private String lowCodeReactionTemplate;
    private Map<String, Object> lowCodeReactionTemplateParams;
  }

  /**
   * Describes a view: its NeoJoin file and the source IDs of its meta models. Snapshots taken
   * before views had names have no {@code id}, {@code name} and {@code description}.
   */
  @Getter
  @Setter
  @NoArgsConstructor
  @AllArgsConstructor
  @Builder
  public static class View implements Serializable {
    @Serial private static final long serialVersionUID = 1L;
    private Long id;
    private String name;
    private String description;
    private List<Long> metaModelIds;
    private Long fileStorageId;
  }

  /** Describes a change scenario: its name and its steps in order. */
  @Getter
  @Setter
  @NoArgsConstructor
  @AllArgsConstructor
  @Builder
  public static class Scenario implements Serializable {
    @Serial private static final long serialVersionUID = 1L;
    private Long id;
    private String name;
    private List<ScenarioStep> steps;
  }
}
