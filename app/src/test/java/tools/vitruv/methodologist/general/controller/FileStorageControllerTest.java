package tools.vitruv.methodologist.general.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static tools.vitruv.methodologist.messages.Message.FILE_UPLOADED_SUCCESSFULLY;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import tools.vitruv.methodologist.ResponseTemplateDto;
import tools.vitruv.methodologist.config.KeycloakAuthentication;
import tools.vitruv.methodologist.exception.SetupServiceException;
import tools.vitruv.methodologist.general.FileEnumType;
import tools.vitruv.methodologist.general.controller.responsedto.FileStorageResponse;
import tools.vitruv.methodologist.general.model.FileStorage;
import tools.vitruv.methodologist.general.service.FileStorageService;
import tools.vitruv.methodologist.vsum.service.MetaModelService;

@ExtendWith(MockitoExtension.class)
class FileStorageControllerTest {

  private static final Long CALLER_ID = 1L;

  @InjectMocks FileStorageController controller;
  @Mock FileStorageService fileStorageService;
  @Mock MetaModelService metaModelService;
  @Mock KeycloakAuthentication authentication;

  @Test
  void updateNeoJoin_updatesTheFileAsANeoJoinFile() throws Exception {
    when(authentication.getUserId()).thenReturn(CALLER_ID);
    MockMultipartFile file =
        new MockMultipartFile("file", "Brake.nj", "text/plain", "export Brake".getBytes());
    FileStorageResponse updated = FileStorageResponse.builder().id(20L).build();
    when(fileStorageService.updateFile(CALLER_ID, 20L, FileEnumType.NEO_JOIN, file))
        .thenReturn(updated);

    ResponseTemplateDto<FileStorageResponse> response =
        controller.updateNeoJoin(authentication, file, 20L);

    assertThat(response.getData()).isSameAs(updated);
    assertThat(response.getMessage()).isEqualTo(FILE_UPLOADED_SUCCESSFULLY);
  }

  @Test
  void download_returnsTheGenModelGeneratedForTheCurrentEcore() {
    when(authentication.getUserId()).thenReturn(CALLER_ID);
    FileStorage stored = file(20L, "old-gen");
    FileStorage refreshed = file(20L, "new-gen");
    when(fileStorageService.getReadableFile(CALLER_ID, 20L)).thenReturn(stored);
    when(metaModelService.refreshOutdatedGenModel(stored)).thenReturn(refreshed);

    ResponseEntity<ByteArrayResource> response = controller.download(authentication, 20L);

    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getByteArray()).isEqualTo("new-gen".getBytes());
    assertThat(response.getHeaders().getContentLength()).isEqualTo("new-gen".length());
    assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"family.genmodel\"");
  }

  @Test
  void download_propagatesGenModelGenerationFailure() {
    when(authentication.getUserId()).thenReturn(CALLER_ID);
    FileStorage stored = file(20L, "old-gen");
    when(fileStorageService.getReadableFile(CALLER_ID, 20L)).thenReturn(stored);
    when(metaModelService.refreshOutdatedGenModel(stored))
        .thenThrow(new SetupServiceException("invalid ecore"));

    assertThatThrownBy(() -> controller.download(authentication, 20L))
        .isInstanceOf(SetupServiceException.class);
  }

  private static FileStorage file(Long id, String content) {
    FileStorage file = new FileStorage();
    file.setId(id);
    file.setType(FileEnumType.GEN_MODEL);
    file.setFilename("family.genmodel");
    file.setData(content.getBytes());
    return file;
  }
}
