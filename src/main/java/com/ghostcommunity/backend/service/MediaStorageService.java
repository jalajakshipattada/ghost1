package com.ghostcommunity.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Routes media uploads to Cloudflare R2 when configured, falling back to Cloudinary otherwise.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaStorageService {

    private final R2StorageService r2StorageService;
    private final CloudinaryService cloudinaryService;

    /**
     * Uploads a media file using the active storage provider and returns its public URL.
     */
    public String uploadFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("File cannot be empty");
        }
        if (r2StorageService.isConfigured()) {
            return r2StorageService.uploadFile(file);
        }
        log.debug("R2 storage is not configured; falling back to Cloudinary");
        return cloudinaryService.uploadFile(file);
    }
}
