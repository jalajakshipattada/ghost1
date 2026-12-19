package com.ghostcommunity.backend.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Uploads media objects to Cloudflare R2 via its S3-compatible API.
 */
@Slf4j
@Service
public class R2StorageService {

    private static final String CACHE_CONTROL_IMMUTABLE = "public, max-age=31536000, immutable";

    private static final Map<String, String> CONTENT_TYPE_EXTENSIONS = Map.ofEntries(
            Map.entry("image/jpeg", ".jpg"),
            Map.entry("image/jpg", ".jpg"),
            Map.entry("image/png", ".png"),
            Map.entry("image/webp", ".webp"),
            Map.entry("image/gif", ".gif"),
            Map.entry("image/heic", ".heic"),
            Map.entry("video/mp4", ".mp4"),
            Map.entry("video/quicktime", ".mov"),
            Map.entry("video/webm", ".webm"),
            Map.entry("audio/mpeg", ".mp3"),
            Map.entry("audio/mp4", ".m4a"),
            Map.entry("audio/x-m4a", ".m4a"),
            Map.entry("audio/aac", ".aac"),
            Map.entry("audio/wav", ".wav"),
            Map.entry("audio/ogg", ".ogg"),
            Map.entry("application/pdf", ".pdf")
    );

    private final String bucket;
    private final String endpoint;
    private final String publicUrl;
    private final String accessKeyId;
    private final String secretAccessKey;
    private volatile S3Client s3Client;

    @Autowired
    public R2StorageService(
            @Value("${r2.bucket:}") String bucket,
            @Value("${r2.endpoint:}") String endpoint,
            @Value("${r2.public-url:}") String publicUrl,
            @Value("${r2.access-key-id:}") String accessKeyId,
            @Value("${r2.secret-access-key:}") String secretAccessKey
    ) {
        this(bucket, endpoint, publicUrl, accessKeyId, secretAccessKey, null);
    }

    R2StorageService(
            String bucket,
            String endpoint,
            String publicUrl,
            String accessKeyId,
            String secretAccessKey,
            S3Client s3Client
    ) {
        this.bucket = safeTrim(bucket);
        this.endpoint = safeTrim(endpoint);
        this.publicUrl = stripTrailingSlashes(safeTrim(publicUrl));
        this.accessKeyId = safeTrim(accessKeyId);
        this.secretAccessKey = safeTrim(secretAccessKey);
        this.s3Client = s3Client;
    }

    /**
     * Returns true when all five R2 connection settings are present.
     */
    public boolean isConfigured() {
        return !bucket.isEmpty()
                && !endpoint.isEmpty()
                && !publicUrl.isEmpty()
                && !accessKeyId.isEmpty()
                && !secretAccessKey.isEmpty();
    }

    /**
     * Uploads a non-empty file to Cloudflare R2 and returns its public HTTPS URL.
     */
    public String uploadFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("File cannot be empty");
        }
        if (!isConfigured()) {
            throw new IllegalStateException("Cloudflare R2 storage is not fully configured");
        }

        String contentType = safeTrim(file.getContentType());
        if (contentType.isEmpty()) {
            contentType = "application/octet-stream";
        }
        String extension = resolveExtension(file.getOriginalFilename(), contentType);
        String objectKey = "media/" + UUID.randomUUID() + extension;

        try {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .cacheControl(CACHE_CONTROL_IMMUTABLE)
                    .build();

            getOrCreateClient().putObject(request, RequestBody.fromBytes(file.getBytes()));
            String resolvedUrl = buildPublicUrl(objectKey);
            log.info("Successfully uploaded file to Cloudflare R2: {}", resolvedUrl);
            return resolvedUrl;
        } catch (Exception e) {
            log.error("Cloudflare R2 upload failed: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to upload file to Cloudflare R2: " + e.getMessage(), e);
        }
    }

    String buildPublicUrl(String objectKey) {
        String normalizedKey = objectKey == null ? "" : objectKey.replaceFirst("^/+", "");
        return publicUrl + "/" + normalizedKey;
    }

    static String resolveExtension(String originalFilename, String contentType) {
        if (originalFilename != null) {
            int dotIndex = originalFilename.lastIndexOf('.');
            if (dotIndex >= 0 && dotIndex < originalFilename.length() - 1) {
                String candidate = originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT).trim();
                if (candidate.matches("[a-z0-9]{1,10}")) {
                    return "." + candidate;
                }
            }
        }
        String normalizedContentType = safeTrim(contentType).toLowerCase(Locale.ROOT);
        int semicolonIndex = normalizedContentType.indexOf(';');
        if (semicolonIndex >= 0) {
            normalizedContentType = normalizedContentType.substring(0, semicolonIndex).trim();
        }
        return CONTENT_TYPE_EXTENSIONS.getOrDefault(normalizedContentType, "");
    }

    S3Client getOrCreateClient() {
        S3Client client = this.s3Client;
        if (client != null) {
            return client;
        }
        synchronized (this) {
            if (this.s3Client == null) {
                this.s3Client = S3Client.builder()
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .endpointOverride(URI.create(endpoint))
                        .region(Region.of("auto"))
                        .credentialsProvider(
                                StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create(accessKeyId, secretAccessKey)
                                )
                        )
                        .serviceConfiguration(
                                S3Configuration.builder()
                                        .pathStyleAccessEnabled(true)
                                        .chunkedEncodingEnabled(false)
                                        .build()
                        )
                        .build();
            }
            return this.s3Client;
        }
    }

    @PreDestroy
    public void closeClient() {
        S3Client client = this.s3Client;
        if (client != null) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stripTrailingSlashes(String value) {
        return value.replaceAll("/+$", "");
    }
}
