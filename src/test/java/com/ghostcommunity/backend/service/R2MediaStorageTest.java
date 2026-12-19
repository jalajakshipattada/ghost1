package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.controller.MediaController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class R2MediaStorageTest {

    @Mock
    private S3Client s3Client;

    @Mock
    private CloudinaryService cloudinaryService;

    @Test
    void isConfiguredRequiresAllFiveSettings() {
        R2StorageService missingSecret = new R2StorageService(
                "ghost-media",
                "https://123.r2.cloudflarestorage.com",
                "https://pub-test.r2.dev",
                "access-key",
                "   ",
                s3Client
        );
        assertFalse(missingSecret.isConfigured());

        R2StorageService complete = new R2StorageService(
                "ghost-media",
                "https://123.r2.cloudflarestorage.com",
                "https://pub-test.r2.dev/",
                "access-key",
                "secret-key",
                s3Client
        );
        assertTrue(complete.isConfigured());
    }

    @Test
    void uploadFileStoresObjectInR2AndReturnsNormalizedPublicUrl() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        R2StorageService r2Service = new R2StorageService(
                "ghost-media",
                "https://123.r2.cloudflarestorage.com",
                "https://pub-test.r2.dev///",
                "access-key",
                "secret-key",
                s3Client
        );

        MockMultipartFile image = new MockMultipartFile(
                "file",
                "cat_sticker.PNG",
                "image/png",
                "fake-png-bytes".getBytes(StandardCharsets.UTF_8)
        );

        String url = r2Service.uploadFile(image);

        ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(requestCaptor.capture(), any(RequestBody.class));

        PutObjectRequest captured = requestCaptor.getValue();
        assertEquals("ghost-media", captured.bucket());
        assertEquals("image/png", captured.contentType());
        assertEquals("public, max-age=31536000, immutable", captured.cacheControl());
        assertTrue(captured.key().startsWith("media/"));
        assertTrue(captured.key().endsWith(".png"));

        assertTrue(url.startsWith("https://pub-test.r2.dev/media/"));
        assertFalse(url.contains(".r2.dev//"));
        assertTrue(url.endsWith(".png"));
    }

    @Test
    void resolveExtensionFallsBackToContentTypeWhenFilenameHasNoExtension() {
        assertEquals(".mp4", R2StorageService.resolveExtension("clip", "video/mp4"));
        assertEquals(".m4a", R2StorageService.resolveExtension(null, "audio/mp4; codecs=mp4a.40.2"));
        assertEquals(".webp", R2StorageService.resolveExtension("sticker.", "image/webp"));
        assertEquals(".jpg", R2StorageService.resolveExtension("photo.JPG", "application/octet-stream"));
    }

    @Test
    void uploadFileRejectsEmptyFileAndUnconfiguredService() {
        R2StorageService r2Service = new R2StorageService(
                "ghost-media",
                "https://123.r2.cloudflarestorage.com",
                "https://pub-test.r2.dev",
                "access-key",
                "secret-key",
                s3Client
        );
        MockMultipartFile empty = new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> r2Service.uploadFile(empty));

        R2StorageService unconfigured = new R2StorageService("", "", "", "", "", s3Client);
        MockMultipartFile valid = new MockMultipartFile("file", "ok.jpg", "image/jpeg", new byte[]{1, 2, 3});
        assertThrows(IllegalStateException.class, () -> unconfigured.uploadFile(valid));
    }

    @Test
    void mediaStorageServiceRoutesToR2WhenConfiguredAndCloudinaryOtherwise() {
        MockMultipartFile file = new MockMultipartFile("file", "voice.m4a", "audio/mp4", new byte[]{1, 2, 3});

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());
        R2StorageService configuredR2 = new R2StorageService(
                "ghost-media",
                "https://123.r2.cloudflarestorage.com",
                "https://pub-test.r2.dev",
                "access-key",
                "secret-key",
                s3Client
        );
        MediaStorageService r2Router = new MediaStorageService(configuredR2, cloudinaryService);
        String r2Url = r2Router.uploadFile(file);
        assertTrue(r2Url.startsWith("https://pub-test.r2.dev/media/"));
        verifyNoInteractions(cloudinaryService);

        when(cloudinaryService.uploadFile(file)).thenReturn("https://res.cloudinary.com/demo/voice.m4a");
        R2StorageService unconfiguredR2 = new R2StorageService("", "", "", "", "", s3Client);
        MediaStorageService fallbackRouter = new MediaStorageService(unconfiguredR2, cloudinaryService);
        assertEquals("https://res.cloudinary.com/demo/voice.m4a", fallbackRouter.uploadFile(file));
        verify(cloudinaryService).uploadFile(file);
    }

    @Test
    void mediaControllerReturnsExpectedStatuses() {
        MediaStorageService storageService = mock(MediaStorageService.class);
        MediaController controller = new MediaController(storageService);

        MockMultipartFile valid = new MockMultipartFile("file", "post.mp4", "video/mp4", new byte[]{1, 2, 3});
        when(storageService.uploadFile(valid)).thenReturn("https://pub-test.r2.dev/media/abc.mp4");

        ResponseEntity<?> ok = controller.uploadFile(valid);
        assertEquals(200, ok.getStatusCode().value());
        assertEquals(
                Map.of(
                        "url", "https://pub-test.r2.dev/media/abc.mp4",
                        "fileName", "post.mp4",
                        "fileType", "video/mp4"
                ),
                ok.getBody()
        );

        MockMultipartFile empty = new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]);
        when(storageService.uploadFile(empty)).thenThrow(new IllegalArgumentException("File cannot be empty"));
        ResponseEntity<?> badRequest = controller.uploadFile(empty);
        assertEquals(400, badRequest.getStatusCode().value());

        MockMultipartFile broken = new MockMultipartFile("file", "err.jpg", "image/jpeg", new byte[]{1});
        when(storageService.uploadFile(broken)).thenThrow(new RuntimeException("S3 timeout"));
        ResponseEntity<?> serverError = controller.uploadFile(broken);
        assertEquals(500, serverError.getStatusCode().value());
    }

    @Test
    void buildsRealS3ClientWithoutApacheHttpClientClassConflict() {
        R2StorageService realClientService = new R2StorageService(
                "ghost-media",
                "https://198a49cfbf915221243e42ff07cacd27.r2.cloudflarestorage.com",
                "https://pub-4b00e12a09bb4334a54218b82818f536.r2.dev",
                "access-key",
                "secret-key"
        );
        try {
            S3Client client = realClientService.getOrCreateClient();
            assertNotNull(client);
        } finally {
            realClientService.closeClient();
        }
    }
}
