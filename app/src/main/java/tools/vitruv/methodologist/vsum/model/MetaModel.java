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
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.model.User;

/**
 * Represents a Virtual Single Underlying Model (VSUM) entity. Provides basic information about a
 * VSUM including its name and timestamps.
 */
@Data
@Builder
@Entity
@NoArgsConstructor
@AllArgsConstructor
public class MetaModel {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @NotNull @NotBlank private String name;

  /**
   * Identifies the version of this metamodel. Separate versions are stored as independent library
   * entries so they can be used and tested side by side.
   */
  @Builder.Default @NotNull @NotBlank private String version = "1.0";

  @NotNull @NotBlank private String description;
  @NotNull @NotBlank private String domain;
  @NotNull private List<String> keyword;

  @NotNull
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "user_id")
  private User user;

  @NotNull
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "ecore_file_id")
  private FileStorage ecoreFile;

  @NotNull
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "gen_model_file_id")
  private FileStorage genModelFile;

  /**
   * The sha256 of the Ecore {@link #genModelFile} was generated from. If it differs from the sha256
   * of {@link #ecoreFile}, the GenModel is out of date and is generated again when it is
   * downloaded.
   */
  private String genModelEcoreSha256;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "source_id")
  private MetaModel source;

  @CreationTimestamp private Instant createdAt;

  @UpdateTimestamp private Instant updatedAt;
  private Instant removedAt;
}
