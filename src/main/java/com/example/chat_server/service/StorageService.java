package com.example.chat_server.service;

import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Set;

// Object storage kiểu S3. Thiếu cấu hình thì mọi thao tác trả 503
@Service
public class StorageService {

    static final Duration PUT_TTL = Duration.ofMinutes(15);
    private static final Duration GET_TTL = Duration.ofHours(1);
    // Chỉ các loại này được hiển thị trong trình duyệt; HTML, SVG... luôn bị tải về
    static final Set<String> INLINE_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");

    private final String bucket;
    private final S3Client client;
    private final S3Presigner presigner;

    public StorageService(@Value("${app.s3.endpoint:}") String endpoint,
                          @Value("${app.s3.region:us-east-1}") String region,
                          @Value("${app.s3.bucket:}") String bucket,
                          @Value("${app.s3.access-key:}") String accessKey,
                          @Value("${app.s3.secret-key:}") String secretKey) {
        this.bucket = bucket;
        if (endpoint.isBlank() || bucket.isBlank() || accessKey.isBlank() || secretKey.isBlank()) {
            client = null;
            presigner = null;
            return;
        }
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
        var pathStyle = S3Configuration.builder().pathStyleAccessEnabled(true).build();
        // WHEN_REQUIRED: không chèn checksum vào URL ký sẵn, trình duyệt và R2 không đáp ứng được
        client = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.of(region))
                .credentialsProvider(credentials).serviceConfiguration(pathStyle)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
        presigner = S3Presigner.builder().endpointOverride(URI.create(endpoint)).region(Region.of(region))
                .credentialsProvider(credentials).serviceConfiguration(pathStyle).build();
    }

    public void requireConfigured() {
        if (client == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.INTERNAL_ERROR,
                    "File storage is not configured");
        }
    }

    // Content-Type và Content-Length nằm trong chữ ký: PUT khác loại hoặc khác cỡ bị từ chối
    String presignPut(String key, String mimeType, long size) {
        return presigner.presignPutObject(p -> p.signatureDuration(PUT_TTL)
                .putObjectRequest(r -> r.bucket(bucket).key(key).contentType(mimeType).contentLength(size)))
                .url().toString();
    }

    // Tên file chỉ dùng khi tải về; null nếu chưa cấu hình storage
    String presignGet(String key, String mimeType, String fileName) {
        if (presigner == null || key == null) {
            return null;
        }
        boolean inline = INLINE_TYPES.contains(mimeType);
        String disposition = inline ? "inline"
                : ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString();
        return presigner.presignGetObject(p -> p.signatureDuration(GET_TTL)
                .getObjectRequest(r -> r.bucket(bucket).key(key).responseContentDisposition(disposition)
                        .responseContentType(inline ? mimeType : "application/octet-stream")))
                .url().toString();
    }

    // false nếu chưa có object nguồn
    boolean copy(String from, String to) {
        try {
            client.copyObject(r -> r.sourceBucket(bucket).sourceKey(from).destinationBucket(bucket).destinationKey(to));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (software.amazon.awssdk.services.s3.model.S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }

    HeadObjectResponse head(String key) {
        return client.headObject(r -> r.bucket(bucket).key(key));
    }

    void download(String key, Path to) throws IOException {
        try (InputStream in = client.getObject(r -> r.bucket(bucket).key(key))) {
            Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    void put(String key, String mimeType, byte[] bytes) {
        client.putObject(r -> r.bucket(bucket).key(key).contentType(mimeType), RequestBody.fromBytes(bytes));
    }

    void delete(String key) {
        client.deleteObject(r -> r.bucket(bucket).key(key));
    }

    @PreDestroy
    void close() {
        if (client != null) {
            client.close();
            presigner.close();
        }
    }
}
