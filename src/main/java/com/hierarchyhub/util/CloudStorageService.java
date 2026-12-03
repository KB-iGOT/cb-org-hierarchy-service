package com.hierarchyhub.util;

import com.hierarchyhub.config.ExternalServiceProperties;
import com.hierarchyhub.dto.Constants;
import com.hierarchyhub.exception.ErrorCode;
import com.hierarchyhub.exception.ServiceException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.sunbird.cloud.storage.BaseStorageService;
import org.sunbird.cloud.storage.factory.StorageConfig;
import org.sunbird.cloud.storage.factory.StorageServiceFactory;
import scala.Option;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Component
public class CloudStorageService {

    private static final Logger log = LoggerFactory.getLogger(CloudStorageService.class);

    private final ExternalServiceProperties externalServiceProperties;
    private BaseStorageService storageService;

    public CloudStorageService(ExternalServiceProperties externalServiceProperties) {
        this.externalServiceProperties = externalServiceProperties;
    }

    @PostConstruct
    public void init() {
        storageService = StorageServiceFactory.getStorageService(new StorageConfig(
                externalServiceProperties.getCloudStorageTypeName(), externalServiceProperties.getCloudStorageKey(),
                externalServiceProperties.getCloudStorageSecret().replace("\\n", "\n"),
                Option.apply(externalServiceProperties.getCloudStorageEndpoint()), Option.empty()));
    }

    public String upload(byte[] content, String objectKey) {
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(Constants.BULK_LINK_UPLOAD_TEMP_FILE_PREFIX, Constants.XLSX_FILE_EXTENSION);
            Files.write(tempFile, content);
            String realKey = fullCloudKey(objectKey);
            String url = storageService.upload(externalServiceProperties.getBulkUploadContainerName(), tempFile.toAbsolutePath().toString(),
                    realKey, Option.apply(false), Option.apply(1), Option.apply(5), Option.empty());
            log.debug("bulkLink cloud storage upload succeeded: container={}, objectKey={}, url={}",
                    externalServiceProperties.getBulkUploadContainerName(), realKey, url);
            return url;
        } catch (Exception e) { // the Scala SDK's own exceptions (auth, network, ...) are not all IOException
            log.error("bulkLink cloud storage upload failed: objectKey={}, error={}", objectKey, e.getMessage(), e);
            throw new ServiceException(ErrorCode.DEPENDENCY_FAILURE, "Could not upload file to cloud storage: " + e.getMessage());
        } finally {
            deleteQuietly(tempFile);
        }
    }

    public byte[] download(String objectKey) {
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(Constants.BULK_LINK_DOWNLOAD_TEMP_DIR_PREFIX);
            String realKey = fullCloudKey(objectKey);
            log.debug("bulkLink cloud storage download starting: container={}, objectKey={}",
                    externalServiceProperties.getBulkUploadContainerName(), realKey);

            storageService.download(externalServiceProperties.getBulkUploadContainerName(), realKey,
                    tempDir.toAbsolutePath() + "/", Option.apply(false));
            Path downloaded = tempDir.resolve(objectKey);
            return Files.readAllBytes(downloaded);
        } catch (Exception e) { // the Scala SDK's own exceptions (auth, network, ...) are not all IOException
            log.error("bulkLink cloud storage download failed: objectKey={}, error={}", objectKey, e.getMessage(), e);
            throw new ServiceException(ErrorCode.DEPENDENCY_FAILURE, "Could not download file from cloud storage: " + e.getMessage());
        } finally {
            deleteQuietly(tempDir);
        }
    }

    public String newObjectKey(String fileName) {
        return UUID.randomUUID() + "_" + fileName;
    }

    private String fullCloudKey(String objectKey) {
        return externalServiceProperties.getBulkUploadObjectKeyPrefix() + "/" + objectKey;
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best-effort temp-file cleanup; never fail the request over it
        }
    }
}
