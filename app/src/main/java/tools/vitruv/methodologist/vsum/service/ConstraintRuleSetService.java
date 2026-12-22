package tools.vitruv.methodologist.vsum.service;

import static tools.vitruv.methodologist.messages.Error.USER_DOES_NOT_HAVE_ACCESS;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.vitruv.methodologist.exception.NotFoundException;
import tools.vitruv.methodologist.exception.UnauthorizedException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.event.VsumRuleSetsChangedEvent;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.user.model.repository.UserRepository;
import tools.vitruv.methodologist.vsum.controller.dto.request.RuleSetPostRequest;
import tools.vitruv.methodologist.vsum.controller.dto.request.RuleSetPutRequest;
import tools.vitruv.methodologist.vsum.controller.dto.response.RuleSetResponse;
import tools.vitruv.methodologist.vsum.model.ConstraintRuleSet;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.repository.ConstraintRuleSetRepository;
import tools.vitruv.methodologist.vsum.model.repository.VsumRepository;

/**
 * Service for managing OCL constraint rule sets associated with VSUMs. Every change publishes a
 * {@link VsumRuleSetsChangedEvent}, so the collaboration server tells the other users of the VSUM
 * once it is committed.
 */
@Service
@Slf4j
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ConstraintRuleSetService {

  ConstraintRuleSetRepository ruleSetRepository;
  VsumRepository vsumRepository;
  UserRepository userRepository;
  ApplicationEventPublisher applicationEventPublisher;

  /**
   * Returns all rule sets for the given VSUM.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @return list of rule set responses
   */
  @Transactional(readOnly = true)
  public List<RuleSetResponse> findAll(Long callerId, Long vsumId) {
    User user = resolveUser(callerId);
    resolveAccessibleVsum(user, vsumId);
    return ruleSetRepository.findByVsumId(vsumId).stream().map(this::toResponse).toList();
  }

  /**
   * Creates a new rule set for the given VSUM.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param request the creation request
   * @return the created rule set response
   */
  @Transactional
  public RuleSetResponse create(Long callerId, Long vsumId, RuleSetPostRequest request) {
    User user = resolveUser(callerId);
    Vsum vsum = resolveEditableVsum(user, vsumId);

    String content = request.oclContent() != null ? request.oclContent() : "";
    FileStorage oclFile = buildFileStorage(request.name(), content, user);

    ConstraintRuleSet ruleSet =
        ConstraintRuleSet.builder()
            .vsum(vsum)
            .name(request.name())
            .color(request.color() != null ? request.color() : "#3b82f6")
            .description(request.description())
            .oclFile(oclFile)
            .build();

    RuleSetResponse response = toResponse(ruleSetRepository.save(ruleSet));
    applicationEventPublisher.publishEvent(new VsumRuleSetsChangedEvent(vsumId));
    return response;
  }

  /**
   * Updates an existing rule set.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param ruleSetId the rule set ID
   * @param request the update request
   * @return the updated rule set response
   */
  @Transactional
  public RuleSetResponse update(
      Long callerId, Long vsumId, Long ruleSetId, RuleSetPutRequest request) {
    final User user = resolveUser(callerId);
    resolveEditableVsum(user, vsumId);
    ConstraintRuleSet ruleSet =
        ruleSetRepository
            .findByIdAndVsumId(ruleSetId, vsumId)
            .orElseThrow(() -> new NotFoundException("RuleSet"));

    ruleSet.setName(request.name());
    if (request.color() != null) {
      ruleSet.setColor(request.color());
    }
    ruleSet.setDescription(request.description());

    String content = request.oclContent() != null ? request.oclContent() : "";
    if (ruleSet.getOclFile() == null) {
      ruleSet.setOclFile(buildFileStorage(request.name(), content, user));
    } else {
      // changed in place: replacing it deletes the old file, which fails for concurrent updates
      fillFileStorage(ruleSet.getOclFile(), request.name(), content, user);
    }

    RuleSetResponse response = toResponse(ruleSetRepository.save(ruleSet));
    applicationEventPublisher.publishEvent(new VsumRuleSetsChangedEvent(vsumId));
    return response;
  }

  /**
   * Deletes a rule set by ID.
   *
   * @param callerId ID of the authenticated user
   * @param vsumId the VSUM ID
   * @param ruleSetId the rule set ID to delete
   */
  @Transactional
  public void delete(Long callerId, Long vsumId, Long ruleSetId) {
    User user = resolveUser(callerId);
    resolveEditableVsum(user, vsumId);
    ConstraintRuleSet ruleSet =
        ruleSetRepository
            .findByIdAndVsumId(ruleSetId, vsumId)
            .orElseThrow(() -> new NotFoundException("RuleSet"));
    ruleSetRepository.delete(ruleSet);
    applicationEventPublisher.publishEvent(new VsumRuleSetsChangedEvent(vsumId));
  }

  // ── helpers ──────────────────────────────────────────────────────────────

  private RuleSetResponse toResponse(ConstraintRuleSet rs) {
    String content = "";
    if (rs.getOclFile() != null && rs.getOclFile().getData() != null) {
      content = new String(rs.getOclFile().getData(), StandardCharsets.UTF_8);
    }
    return new RuleSetResponse(
        rs.getId(),
        rs.getVsum().getId(),
        rs.getName(),
        rs.getColor(),
        rs.getDescription(),
        content,
        rs.getCreatedAt(),
        rs.getUpdatedAt());
  }

  private FileStorage buildFileStorage(String ruleSetName, String content, User user) {
    FileStorage file = new FileStorage();
    fillFileStorage(file, ruleSetName, content, user);
    return file;
  }

  private void fillFileStorage(FileStorage file, String ruleSetName, String content, User user) {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    file.setFilename(toSafeFilename(ruleSetName) + ".ocl");
    file.setType(FileEnumType.OCL);
    file.setContentType("text/plain");
    file.setSizeBytes(bytes.length);
    file.setSha256(sha256(bytes));
    file.setData(bytes);
    file.setUser(user);
  }

  private String toSafeFilename(String name) {
    return name.replaceAll("[^A-Za-z0-9_\\-]", "_");
  }

  private String sha256(byte[] bytes) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  private User resolveUser(Long callerId) {
    return userRepository
        .findByIdAndRemovedAtIsNull(callerId)
        .orElseThrow(UnauthorizedException::new);
  }

  private Vsum resolveAccessibleVsum(User user, Long vsumId) {
    Vsum vsum = findVsum(vsumId);
    findMembership(vsum, user);
    return vsum;
  }

  /** Like {@link #resolveAccessibleVsum}, but also rejects read-only members. */
  private Vsum resolveEditableVsum(User user, Long vsumId) {
    Vsum vsum = findVsum(vsumId);
    if (!findMembership(vsum, user).getRole().canWrite()) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return vsum;
  }

  private Vsum findVsum(Long vsumId) {
    return vsumRepository
        .findByIdAndRemovedAtIsNull(vsumId)
        .orElseThrow(() -> new NotFoundException("VSUM"));
  }

  private VsumUser findMembership(Vsum vsum, User user) {
    if (vsum.getVsumUsers() == null) {
      throw new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS);
    }
    return vsum.getVsumUsers().stream()
        .filter(vsumUser -> belongsToUser(vsumUser, user))
        .findFirst()
        .orElseThrow(() -> new AccessDeniedException(USER_DOES_NOT_HAVE_ACCESS));
  }

  private boolean belongsToUser(VsumUser vsumUser, User user) {
    User candidate = vsumUser.getUser();
    if (candidate == null) {
      return false;
    }
    if (user.getId() != null && candidate.getId() != null) {
      return user.getId().equals(candidate.getId());
    }
    return user.getEmail() != null && user.getEmail().equalsIgnoreCase(candidate.getEmail());
  }
}
