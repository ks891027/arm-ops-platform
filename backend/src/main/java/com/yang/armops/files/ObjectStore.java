package com.yang.armops.files;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

/** Thin wrapper over the S3 API (MinIO client) shared by attachments and robot models. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ObjectStore {
    private final MinioClient minio;
    private final StorageProperties properties;
    private volatile boolean bucketReady;

    public void put(String key, InputStream content, long size, String contentType) {
        try {
            ensureBucket();
            minio.putObject(PutObjectArgs.builder().bucket(properties.bucket()).object(key)
                    .stream(content, size, -1).contentType(contentType).build());
        } catch (Exception ex) {
            throw new StorageException("Could not store " + key, ex);
        }
    }

    public void put(String key, byte[] content, String contentType) {
        put(key, new ByteArrayInputStream(content), content.length, contentType);
    }

    public InputStream get(String key) {
        try {
            return minio.getObject(GetObjectArgs.builder().bucket(properties.bucket()).object(key).build());
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code())) {
                return null;
            }
            throw new StorageException("Could not read " + key, ex);
        } catch (Exception ex) {
            throw new StorageException("Could not read " + key, ex);
        }
    }

    public byte[] getBytes(String key) {
        try (var in = get(key)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException ex) {
            throw new StorageException("Could not read " + key, ex);
        }
    }

    public void remove(String key) {
        try {
            minio.removeObject(RemoveObjectArgs.builder().bucket(properties.bucket()).object(key).build());
        } catch (Exception ex) {
            log.warn("Could not remove {}: {}", key, ex.getMessage());
        }
    }

    public void removePrefix(String prefix) {
        try {
            for (var item : minio.listObjects(ListObjectsArgs.builder()
                    .bucket(properties.bucket()).prefix(prefix).recursive(true).build())) {
                remove(item.get().objectName());
            }
        } catch (Exception ex) {
            log.warn("Could not remove objects under {}: {}", prefix, ex.getMessage());
        }
    }

    private synchronized void ensureBucket() throws Exception {
        if (bucketReady) {
            return;
        }
        var bucket = properties.bucket();
        if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            try {
                minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            } catch (ErrorResponseException ex) {
                if (!"BucketAlreadyOwnedByYou".equals(ex.errorResponse().code())) {
                    throw ex;
                }
            }
        }
        bucketReady = true;
    }
}
