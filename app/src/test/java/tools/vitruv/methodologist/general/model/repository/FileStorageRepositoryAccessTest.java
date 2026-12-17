package tools.vitruv.methodologist.general.model.repository;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.user.RoleType;
import tools.vitruv.methodologist.user.model.User;
import tools.vitruv.methodologist.vsum.VsumRepresentation;
import tools.vitruv.methodologist.vsum.VsumRole;
import tools.vitruv.methodologist.vsum.model.MetaModel;
import tools.vitruv.methodologist.vsum.model.MetaModelRelation;
import tools.vitruv.methodologist.vsum.model.Vsum;
import tools.vitruv.methodologist.vsum.model.VsumBuild;
import tools.vitruv.methodologist.vsum.model.VsumBuildStatus;
import tools.vitruv.methodologist.vsum.model.VsumMetaModel;
import tools.vitruv.methodologist.vsum.model.VsumUser;
import tools.vitruv.methodologist.vsum.model.VsumVersion;

/**
 * Runs the JPQL of {@link FileStorageRepository#isReadableBy(Long, Long)}, {@link
 * FileStorageRepository#findAttachableReactionFiles(Set, Long, Vsum)} and {@link
 * FileStorageRepository#findReactionFilesAttachableByEditors(Set, Vsum)} against an in-memory H2
 * database, since a mocked repository cannot show that the access rule itself is right. The
 * persistence unit is built by hand, without a Spring Boot context.
 */
class FileStorageRepositoryAccessTest {

  private static LocalContainerEntityManagerFactoryBean factoryBean;
  private static EntityManagerFactory emf;

  private EntityManager em;
  private User uploader;
  private User member;
  private User stranger;
  private FileStorage ecore;
  private Vsum vsum;

  @BeforeAll
  static void startPersistence() {
    var dataSource =
        new DriverManagerDataSource(
            // H2 has no jsonb type, which FineGranularMetaModelRelation maps to.
            "jdbc:h2:mem:file-access;DB_CLOSE_DELAY=-1;"
                + "INIT=CREATE DOMAIN IF NOT EXISTS jsonb AS JSON",
            "sa",
            "");
    factoryBean = new LocalContainerEntityManagerFactoryBean();
    factoryBean.setDataSource(dataSource);
    factoryBean.setPackagesToScan("tools.vitruv.methodologist");
    factoryBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
    factoryBean.setJpaPropertyMap(
        Map.of(
            "hibernate.hbm2ddl.auto",
            "create-drop",
            // Spring Boot's default naming, which the entities' column names assume.
            "hibernate.physical_naming_strategy",
            "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy",
            "hibernate.implicit_naming_strategy",
            "org.springframework.boot.orm.jpa.hibernate.SpringImplicitNamingStrategy"));
    factoryBean.afterPropertiesSet();
    emf = factoryBean.getObject();
  }

  @AfterAll
  static void stopPersistence() {
    factoryBean.destroy();
  }

  @BeforeEach
  void setUp() {
    em = emf.createEntityManager();
    em.getTransaction().begin();
    em.createQuery("delete from MetaModelRelation").executeUpdate();
    em.createQuery("delete from VsumMetaModel").executeUpdate();
    em.createQuery("delete from VsumUser").executeUpdate();
    em.createQuery("delete from MetaModel").executeUpdate();
    em.createQuery("delete from Vsum").executeUpdate();
    em.createQuery("delete from FileStorage").executeUpdate();
    em.createQuery("delete from User").executeUpdate();

    uploader = persist(user("uploader@example.com"));
    member = persist(user("member@example.com"));
    stranger = persist(user("stranger@example.com"));
    ecore = persist(file(uploader, FileEnumType.ECORE));

    vsum = new Vsum();
    vsum.setName("project");
    vsum.setUser(member);
    persist(vsum);

    // A VSUM holds a clone of a library metamodel, whose files are not shared with every user.
    FileStorage genModel = persist(file(uploader, FileEnumType.GEN_MODEL));
    MetaModel clone =
        MetaModel.builder()
            .name("mm")
            .description("d")
            .domain("d")
            .keyword(List.of("k"))
            .user(uploader)
            .ecoreFile(ecore)
            .genModelFile(genModel)
            .source(persist(metaModel("library")))
            .build();
    persist(clone);
    persist(VsumMetaModel.builder().vsum(vsum).metaModel(clone).name("mm").build());
    persist(VsumUser.builder().vsum(vsum).user(member).role(VsumRole.MEMBER).build());
    em.flush();
  }

  @org.junit.jupiter.api.AfterEach
  void tearDown() {
    em.getTransaction().rollback();
    em.close();
  }

  @Test
  void uploaderCanRead() {
    assertThat(isReadableBy(ecore, uploader)).isTrue();
  }

  @Test
  void vsumMemberCanReadFileUploadedBySomeoneElse() {
    assertThat(isReadableBy(ecore, member)).isTrue();
  }

  @Test
  void strangerCannotRead() {
    assertThat(isReadableBy(ecore, stranger)).isFalse();
  }

  @Test
  void vsumMemberCanReadAVersionCopyOfTheProject() {
    FileStorage copy = persistVersionWithContentCopy(vsum, uploader);

    assertThat(isReadableBy(copy, member)).isTrue();
  }

  @Test
  void strangerCannotReadAVersionCopy() {
    FileStorage copy = persistVersionWithContentCopy(vsum, uploader);

    assertThat(isReadableBy(copy, stranger)).isFalse();
  }

  @Test
  void memberOfAnotherProjectCannotReadAVersionCopy() {
    Vsum other = new Vsum();
    other.setName("other");
    other.setUser(stranger);
    persist(other);
    persist(VsumUser.builder().vsum(other).user(stranger).role(VsumRole.MEMBER).build());
    FileStorage copy = persistVersionWithContentCopy(vsum, uploader);

    assertThat(isReadableBy(copy, stranger)).isFalse();
  }

  @Test
  void removedVsumNoLongerGrantsAccess() {
    vsum.setRemovedAt(Instant.now());
    em.flush();

    assertThat(isReadableBy(ecore, member)).isFalse();
  }

  @Test
  void removedMemberCannotRead() {
    member.setRemovedAt(Instant.now());
    em.flush();

    assertThat(isReadableBy(ecore, member)).isFalse();
  }

  @Test
  void removedUploaderCannotReadOwnFile() {
    uploader.setRemovedAt(Instant.now());
    em.flush();

    assertThat(isReadableBy(ecore, uploader)).isFalse();
  }

  @Test
  void anyUserCanReadTheFilesOfALibraryMetamodel() {
    MetaModel library = persistFlushed(metaModel("library"));

    assertThat(isReadableBy(library.getEcoreFile(), stranger)).isTrue();
    assertThat(isReadableBy(library.getGenModelFile(), stranger)).isTrue();
  }

  @Test
  void removedLibraryMetamodelIsNotReadableByOthers() {
    MetaModel library = metaModel("library");
    library.setRemovedAt(Instant.now());
    persistFlushed(library);

    assertThat(isReadableBy(library.getEcoreFile(), stranger)).isFalse();
  }

  @Test
  void libraryMetamodelOfARemovedOwnerIsNotReadableByOthers() {
    MetaModel library = persistFlushed(metaModel("library"));
    uploader.setRemovedAt(Instant.now());
    em.flush();

    assertThat(isReadableBy(library.getEcoreFile(), stranger)).isFalse();
  }

  @Test
  void removedCallerCannotReadALibraryMetamodel() {
    MetaModel library = persistFlushed(metaModel("library"));
    stranger.setRemovedAt(Instant.now());
    em.flush();

    assertThat(isReadableBy(library.getEcoreFile(), stranger)).isFalse();
  }

  @Test
  void libraryAccessDoesNotExtendToOtherFilesOfTheOwner() {
    FileStorage reaction = persist(file(uploader, FileEnumType.REACTION));
    persistFlushed(metaModel("library"));

    assertThat(isReadableBy(reaction, stranger)).isFalse();
  }

  @Test
  void unknownFileIsNotReadable() {
    assertThat(isReadableBy(-1L, uploader.getId())).isFalse();
  }

  @Test
  void ownReactionFileIsAttachable() {
    FileStorage reaction = persist(file(uploader, FileEnumType.REACTION));

    assertThat(attachable(reaction, uploader)).containsExactly(reaction);
  }

  @Test
  void otherUsersReactionFileIsNotAttachable() {
    FileStorage reaction = persist(file(uploader, FileEnumType.REACTION));

    assertThat(attachable(reaction, stranger)).isEmpty();
    assertThat(attachable(reaction, member)).isEmpty();
  }

  @Test
  void reactionFileAlreadyUsedInTheVsumStaysAttachableForMembers() {
    FileStorage reaction = persist(file(uploader, FileEnumType.REACTION));
    persistRelation(vsum, reaction);

    assertThat(attachable(reaction, member)).containsExactly(reaction);
  }

  @Test
  void reactionFileUsedInAnotherVsumIsNotAttachable() {
    Vsum other = new Vsum();
    other.setName("other");
    other.setUser(stranger);
    persist(other);
    FileStorage reaction = persist(file(uploader, FileEnumType.REACTION));
    persistRelation(other, reaction);

    assertThat(attachable(reaction, member)).isEmpty();
  }

  @Test
  void ownFileOfAnotherTypeIsNotAttachableAsReaction() {
    assertThat(attachable(ecore, uploader)).isEmpty();
  }

  @Test
  void memberReactionFileIsAttachableForEditors() {
    FileStorage reaction = persist(file(member, FileEnumType.REACTION));

    assertThat(attachableForEditors(reaction)).containsExactly(reaction);
  }

  @Test
  void ownerReactionFileIsAttachableForEditors() {
    User owner = persist(user("owner@example.com"));
    persist(VsumUser.builder().vsum(vsum).user(owner).role(VsumRole.OWNER).build());
    FileStorage reaction = persist(file(owner, FileEnumType.REACTION));

    assertThat(attachableForEditors(reaction)).containsExactly(reaction);
  }

  @Test
  void viewerReactionFileIsNotAttachableForEditors() {
    User viewer = persist(user("viewer@example.com"));
    persist(VsumUser.builder().vsum(vsum).user(viewer).role(VsumRole.VIEWER).build());
    FileStorage reaction = persist(file(viewer, FileEnumType.REACTION));

    assertThat(attachableForEditors(reaction)).isEmpty();
  }

  @Test
  void strangerReactionFileIsNotAttachableForEditors() {
    FileStorage reaction = persist(file(stranger, FileEnumType.REACTION));

    assertThat(attachableForEditors(reaction)).isEmpty();
  }

  @Test
  void reactionFileOfAMemberOfAnotherVsumIsNotAttachableForEditors() {
    Vsum other = new Vsum();
    other.setName("other");
    other.setUser(stranger);
    persist(other);
    persist(VsumUser.builder().vsum(other).user(stranger).role(VsumRole.MEMBER).build());
    FileStorage reaction = persist(file(stranger, FileEnumType.REACTION));

    assertThat(attachableForEditors(reaction)).isEmpty();
  }

  @Test
  void removedMemberReactionFileIsNotAttachableForEditors() {
    FileStorage reaction = persist(file(member, FileEnumType.REACTION));
    member.setRemovedAt(Instant.now());
    em.flush();

    assertThat(attachableForEditors(reaction)).isEmpty();
  }

  @Test
  void reactionFileAlreadyUsedInTheVsumStaysAttachableForEditors() {
    FileStorage reaction = persist(file(stranger, FileEnumType.REACTION));
    persistRelation(vsum, reaction);

    assertThat(attachableForEditors(reaction)).containsExactly(reaction);
  }

  @Test
  void memberFileOfAnotherTypeIsNotAttachableForEditors() {
    FileStorage memberEcore = persist(file(member, FileEnumType.ECORE));

    assertThat(attachableForEditors(memberEcore)).isEmpty();
  }

  private List<FileStorage> attachable(FileStorage file, User caller) {
    return em.createQuery(
            query("findAttachableReactionFiles", Set.class, Long.class, Vsum.class),
            FileStorage.class)
        .setParameter("fileIds", Set.of(file.getId()))
        .setParameter("callerId", caller.getId())
        .setParameter("vsum", vsum)
        .getResultList();
  }

  private List<FileStorage> attachableForEditors(FileStorage file) {
    return em.createQuery(
            query("findReactionFilesAttachableByEditors", Set.class, Vsum.class), FileStorage.class)
        .setParameter("fileIds", Set.of(file.getId()))
        .setParameter("vsum", vsum)
        .getResultList();
  }

  /**
   * A published version of {@code project} whose content refers to a copy owned by its publisher.
   */
  private FileStorage persistVersionWithContentCopy(Vsum project, User publisher) {
    VsumBuild build =
        persist(
            VsumBuild.builder()
                .vsum(project)
                .requestedBy(publisher)
                .fingerprint("f")
                .status(VsumBuildStatus.SUCCEEDED)
                .build());
    FileStorage copy = persist(file(publisher, FileEnumType.VSUM_VERSION_FILE));
    persist(
        VsumVersion.builder()
            .vsum(project)
            .number(1)
            .createdBy(publisher)
            .build(build)
            .manifest(new VsumRepresentation())
            .contentFiles(List.of(copy))
            .build());
    em.flush();
    return copy;
  }

  private void persistRelation(Vsum owner, FileStorage reaction) {
    MetaModel source = persist(metaModel("src"));
    MetaModel target = persist(metaModel("tgt"));
    persist(
        MetaModelRelation.builder()
            .vsum(owner)
            .source(source)
            .target(target)
            .reactionFileStorage(reaction)
            .build());
    em.flush();
  }

  private MetaModel metaModel(String name) {
    return MetaModel.builder()
        .name(name)
        .description("d")
        .domain("d")
        .keyword(List.of("k"))
        .user(uploader)
        .ecoreFile(persist(file(uploader, FileEnumType.ECORE)))
        .genModelFile(persist(file(uploader, FileEnumType.GEN_MODEL)))
        .build();
  }

  private boolean isReadableBy(FileStorage file, User caller) {
    return isReadableBy(file.getId(), caller.getId());
  }

  private boolean isReadableBy(Long fileId, Long callerId) {
    return em.createQuery(readableQuery(), Boolean.class)
        .setParameter("fileId", fileId)
        .setParameter("callerId", callerId)
        .getSingleResult();
  }

  private static String readableQuery() {
    return query("isReadableBy", Long.class, Long.class);
  }

  /** Reads the JPQL from the repository annotation so the test cannot drift from production. */
  private static String query(String method, Class<?>... parameterTypes) {
    try {
      return FileStorageRepository.class
          .getMethod(method, parameterTypes)
          .getAnnotation(org.springframework.data.jpa.repository.Query.class)
          .value();
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  private <T> T persist(T entity) {
    em.persist(entity);
    return entity;
  }

  private <T> T persistFlushed(T entity) {
    persist(entity);
    em.flush();
    return entity;
  }

  private static User user(String email) {
    return User.builder()
        .email(email)
        .roleType(RoleType.USER)
        .username(email)
        .firstName("f")
        .lastName("l")
        .build();
  }

  private static FileStorage file(User owner, FileEnumType type) {
    return FileStorage.builder()
        .filename("a.ecore")
        .type(type)
        .contentType("application/xml")
        .sizeBytes(1)
        .sha256("x")
        .data(new byte[] {1})
        .user(owner)
        .build();
  }
}
