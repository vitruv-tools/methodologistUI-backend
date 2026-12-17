package tools.vitruv.methodologist.vsum.model;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * Entity representing the association between a {@link Vsum} and a {@link MetaModel}.
 *
 * <p>This entity tracks which metamodels are linked to a given VSUM (Versioned System Under
 * Management) instance. It stores metadata about the relationship, including creation, update, and
 * optional removal timestamps.
 *
 * <p>Fields:
 *
 * <ul>
 *   <li><b>id</b> — unique identifier for the link entry.
 *   <li><b>vsum</b> — the owning VSUM to which the metamodel belongs (cannot be null).
 *   <li><b>metaModel</b> — the linked metamodel entity (cannot be null).
 *   <li><b>name</b> — the meta model's project-specific name.
 *   <li><b>createdAt</b> — timestamp automatically set when the link is created.
 *   <li><b>updatedAt</b> — timestamp automatically updated when the link is modified.
 *   <li><b>removedAt</b> — when the meta model was removed from the VSUM; {@code null} while it is
 *       part of it.
 * </ul>
 *
 * <p>A removed link keeps the VSUM's copy of the meta model, so adding the meta model back restores
 * the copy with its changes. Queries and the VSUM's collection only see links that are not removed;
 * {@link tools.vitruv.methodologist.vsum.model.repository.VsumMetaModelRepository} has native
 * queries for removed ones.
 */
@SQLRestriction("removed_at IS NULL")
@Data
@Builder
@Entity
@NoArgsConstructor
@AllArgsConstructor
public class VsumMetaModel {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @NotNull
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "vsum_id")
  private Vsum vsum;

  @NotNull
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "meta_model_id")
  private MetaModel metaModel;

  /**
   * The name used for this meta model within its VSUM. It is independent from the library meta
   * model's name.
   */
  @NotNull @NotBlank private String name;

  @CreationTimestamp private Instant createdAt;

  @UpdateTimestamp private Instant updatedAt;
  private Instant removedAt;
}
