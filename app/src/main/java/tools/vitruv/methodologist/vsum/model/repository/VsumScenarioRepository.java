package tools.vitruv.methodologist.vsum.model.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import tools.vitruv.methodologist.vsum.model.VsumScenario;

/** JPA repository for {@link VsumScenario} entities. */
public interface VsumScenarioRepository extends JpaRepository<VsumScenario, Long> {

  /**
   * Returns all scenarios of the given VSUM, oldest first.
   *
   * @param vsumId the VSUM ID
   * @return the VSUM's scenarios
   */
  List<VsumScenario> findByVsumIdOrderByIdAsc(Long vsumId);

  /**
   * Returns the scenario with the given ID if it belongs to the given VSUM.
   *
   * @param id the scenario ID
   * @param vsumId the VSUM ID
   * @return the matching scenario, or empty
   */
  Optional<VsumScenario> findByIdAndVsumId(Long id, Long vsumId);
}
