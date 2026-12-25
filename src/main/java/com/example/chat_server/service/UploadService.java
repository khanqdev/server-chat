package com.example.chat_server.service;

import com.example.chat_server.dto.AttachmentDto;
import com.example.chat_server.dto.UploadBody;
import com.example.chat_server.dto.UploadTicket;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.StoredFile;
import com.example.chat_server.model.Upload;
import com.example.chat_server.model.User;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

// Upload thẳng lên object storage (M5-01, M5-02): xin URL, xác nhận, gắn một lần, dọn file thừa
@Service
public class UploadService {

    static final String ATTACHMENT = "attachment";
    static final String GROUP_AVATAR = "group_avatar";
    private static final long MAX_SIZE = 100L * 1024 * 1024;
    private static final long MAX_AVATAR_SIZE = 5L * 1024 * 1024;
    private static final long MAX_PIXELS = 40_000_000;
    private static final int THUMB_EDGE = 480;
    private static final int NAME_MAX = 255;
    private static final String GC = "gc";
    private static final Duration UNATTACHED_TTL = Duration.ofHours(24);
    private static final Pattern MIME = Pattern.compile("[a-z0-9!#$&^_.+-]{1,60}/[a-z0-9!#$&^_.+-]{1,80}");
    private static final Set<String> BLOCKED = Set.of("exe", "bat", "cmd", "com", "scr", "msi", "msp", "apk", "jar",
            "vbs", "vbe", "jse", "wsf", "wsh", "ps1", "hta", "cpl", "pif", "reg", "lnk", "dll");
    private static final Logger log = LoggerFactory.getLogger(UploadService.class);

    private record Thumb(String key, Integer width, Integer height) {}

    private final UserService userService;
    private final StorageService storage;
    private final MongoTemplate mongo;

    public UploadService(UserService userService, StorageService storage, MongoTemplate mongo) {
        this.userService = userService;
        this.storage = storage;
        this.mongo = mongo;
    }

    public UploadTicket create(String username, UploadBody body) {
        User me = userService.requireCurrent(username);
        storage.requireConfigured();
        boolean avatar = GROUP_AVATAR.equals(body.purpose());
        if (!avatar && !ATTACHMENT.equals(body.purpose())) {
            throw UserService.invalid("purpose", "purpose must be attachment or group_avatar");
        }
        // Bỏ ký tự điều khiển/đảo chiều chữ (U+202E giả đuôi file) và ký tự đường dẫn
        String name = body.fileName() == null ? ""
                : body.fileName().replaceAll("\\p{C}", "").replaceAll("[\\\\/]", "_").strip();
        // Windows bỏ dấu chấm và khoảng trắng cuối tên, nên "a.exe." vẫn là .exe
        String bare = name.replaceAll("[.\\s]+$", "");
        if (bare.isEmpty() || name.length() > NAME_MAX) {
            throw UserService.invalid("fileName", "fileName must be 1 to " + NAME_MAX + " characters");
        }
        if (BLOCKED.contains(bare.substring(bare.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT))
                && bare.contains(".")) {
            throw unprocessable(ErrorCode.FILE_TYPE_BLOCKED, "This file type is not allowed");
        }
        String mime = body.mimeType() == null ? "" : body.mimeType().toLowerCase(Locale.ROOT);
        if (!MIME.matcher(mime).matches() || avatar && !StorageService.INLINE_TYPES.contains(mime)) {
            throw UserService.invalid("mimeType", "mimeType is not allowed");
        }
        if (body.size() == null || body.size() < 1) {
            throw UserService.invalid("size", "size must be a positive number");
        }
        if (body.size() > (avatar ? MAX_AVATAR_SIZE : MAX_SIZE)) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, ErrorCode.FILE_TOO_LARGE, "File is too large");
        }
        Upload upload = new Upload(new ObjectId().toHexString(), me.getId(), name, mime, body.size(), body.purpose(),
                null, null, null, null, false, null, Instant.now().truncatedTo(ChronoUnit.MILLIS));
        mongo.insert(upload);
        return new UploadTicket(upload.id(), storage.presignPut(upload.pendingKey(), mime, upload.size()), "PUT",
                Map.of("Content-Type", mime), Instant.now().plus(StorageService.PUT_TTL));
    }

    public AttachmentDto complete(String username, String fileId) {
        User me = userService.requireCurrent(username);
        storage.requireConfigured();
        Upload upload = find(fileId);
        if (upload == null || !upload.ownerId().equals(me.getId()) || GC.equals(upload.attachedTo())) {
            throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "Upload not found");
        }
        if (upload.completed()) {
            return dto(upload.stored());
        }
        // Kiểm tra trên bản sao: URL PUT còn hạn nên client vẫn ghi đè được bản gốc sau khi kiểm tra
        String key = "f/" + upload.id() + "/" + new ObjectId();
        if (!storage.copy(upload.pendingKey(), key)) {
            Upload now = find(fileId);
            if (now != null && now.completed()) {
                return dto(now.stored());
            }
            throw unprocessable(ErrorCode.UPLOAD_NOT_FOUND, "The file has not been uploaded");
        }
        Thumb thumb;
        try {
            var head = storage.head(key);
            if (head.contentLength() != upload.size() || !upload.mimeType().equalsIgnoreCase(head.contentType())) {
                throw mismatch();
            }
            thumb = StorageService.INLINE_TYPES.contains(upload.mimeType())
                    ? inspectImage(upload, key) : new Thumb(null, null, null);
        } catch (RuntimeException e) {
            storage.delete(key);
            throw e;
        }
        Upload done = mongo.findAndModify(Query.query(Criteria.where("id").is(upload.id()).and("completed").is(false)
                        .and("attachedTo").is(null)),
                new Update().set("completed", true).set("key", key).set("thumbKey", thumb.key())
                        .set("width", thumb.width()).set("height", thumb.height()),
                FindAndModifyOptions.options().returnNew(true), Upload.class);
        if (done == null) {
            // Một lần complete khác đã xong trước
            storage.delete(key);
            if (thumb.key() != null) {
                storage.delete(thumb.key());
            }
            Upload now = find(fileId);
            if (now == null || !now.completed()) {
                throw unprocessable(ErrorCode.UPLOAD_NOT_FOUND, "The file has not been uploaded");
            }
            return dto(now.stored());
        }
        storage.delete(done.pendingKey());
        return dto(done.stored());
    }

    // synchronized: giải mã ảnh tốn RAM, mỗi lúc chỉ một ảnh
    private synchronized Thumb inspectImage(Upload upload, String key) {
        Path file = null;
        try {
            file = Files.createTempFile("upload", null);
            storage.download(key, file);
            if ("image/webp".equals(upload.mimeType())) {
                // JDK không đọc được webp: chỉ kiểm tra chữ ký file, không tạo thumbnail
                try (InputStream in = Files.newInputStream(file)) {
                    byte[] h = in.readNBytes(12);
                    if (h.length < 12 || !new String(h, "ISO-8859-1").matches("(?s)RIFF....WEBP")) {
                        throw mismatch();
                    }
                }
                return new Thumb(null, null, null);
            }
            try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) {
                    throw mismatch();
                }
                ImageReader reader = readers.next();
                try {
                    if (!upload.mimeType().equals("image/" + reader.getFormatName().toLowerCase(Locale.ROOT))) {
                        throw mismatch();
                    }
                    reader.setInput(in);
                    return thumbnail(upload, reader);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (file != null) {
                file.toFile().delete();
            }
        }
    }

    // Ảnh hỏng hoặc quá lớn vẫn gửi được, chỉ không có kích thước và thumbnail
    private Thumb thumbnail(Upload upload, ImageReader reader) {
        int width;
        int height;
        BufferedImage source;
        try {
            // Đọc kích thước từ header trước khi giải mã để chặn "bom ảnh"
            width = reader.getWidth(0);
            height = reader.getHeight(0);
            if ((long) width * height > MAX_PIXELS) {
                return new Thumb(null, null, null);
            }
            ImageReadParam param = reader.getDefaultReadParam();
            int step = Math.max(1, Math.max(width, height) / (THUMB_EDGE * 2));
            param.setSourceSubsampling(step, step, 0, 0);
            source = reader.read(0, param);
        } catch (IOException | RuntimeException e) {
            log.warn("Could not decode image {}: {}", upload.id(), e.getMessage());
            return new Thumb(null, null, null);
        }
        double scale = Math.min(1.0, (double) THUMB_EDGE / Math.max(source.getWidth(), source.getHeight()));
        boolean jpeg = "image/jpeg".equals(upload.mimeType());
        // shortcut: bỏ qua hướng xoay EXIF (client đã vẽ lại ảnh trước khi gửi); đọc EXIF nếu có client khác
        BufferedImage small = new BufferedImage(Math.max(1, (int) (source.getWidth() * scale)),
                Math.max(1, (int) (source.getHeight() * scale)),
                jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, 0, 0, small.getWidth(), small.getHeight(), null);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(small, jpeg ? "jpeg" : "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String key = "t/" + upload.id() + "/" + new ObjectId();
        storage.put(key, thumbType(upload.mimeType()), out.toByteArray());
        return new Thumb(key, width, height);
    }

    private static String thumbType(String mimeType) {
        return "image/jpeg".equals(mimeType) ? "image/jpeg" : "image/png";
    }

    // Gắn file cho owner (một lần); claim lặp lại cùng ref thì vẫn được, để gửi lại không lỗi
    List<StoredFile> claim(String ownerId, List<String> fileIds, String purpose, String ref) {
        List<StoredFile> files = new ArrayList<>();
        for (String id : fileIds) {
            Upload u = id == null || !ObjectId.isValid(id) ? null : mongo.findAndModify(
                    Query.query(Criteria.where("id").is(id).and("ownerId").is(ownerId).and("purpose").is(purpose)
                            .and("completed").is(true).and("attachedTo").in(Arrays.asList(null, ref))),
                    new Update().set("attachedTo", ref),
                    FindAndModifyOptions.options().returnNew(true), Upload.class);
            if (u == null) {
                release(fileIds.subList(0, files.size()), ref);
                throw unprocessable(ErrorCode.UPLOAD_NOT_FOUND, "File is missing, not completed or already used");
            }
            files.add(u.stored());
        }
        return files;
    }

    void release(Collection<String> fileIds, String ref) {
        mongo.updateMulti(Query.query(Criteria.where("id").in(fileIds).and("attachedTo").is(ref)),
                new Update().set("attachedTo", null), Upload.class);
    }

    // Thu hồi tin hoặc thay ảnh nhóm: xóa ngay; lỗi thì job dọn dẹp thử lại
    void discard(List<StoredFile> files) {
        for (StoredFile f : files) {
            Upload u = mongo.findAndModify(Query.query(Criteria.where("id").is(f.fileId())),
                    new Update().set("attachedTo", GC).set("completed", false), Upload.class);
            if (u != null) {
                delete(u);
            }
        }
    }

    // File không gắn vào đâu sau 24 giờ
    @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = java.util.concurrent.TimeUnit.MINUTES)
    public void cleanUp() {
        Criteria stale = new Criteria().orOperator(Criteria.where("attachedTo").is(GC),
                Criteria.where("attachedTo").is(null).and("createdAt").lt(Instant.now().minus(UNATTACHED_TTL)));
        for (Upload u : mongo.find(Query.query(stale).limit(1000), Upload.class)) {
            // Giành lại có điều kiện: file vừa được gắn thì bỏ qua
            boolean mine = mongo.updateFirst(Query.query(Criteria.where("id").is(u.id())
                            .and("attachedTo").is(u.attachedTo())),
                    new Update().set("attachedTo", GC).set("completed", false), Upload.class).getMatchedCount() > 0;
            if (mine) {
                delete(u);
            }
        }
    }

    private void delete(Upload u) {
        try {
            storage.requireConfigured();
            storage.delete(u.pendingKey());
            if (u.key() != null) {
                storage.delete(u.key());
            }
            if (u.thumbKey() != null) {
                storage.delete(u.thumbKey());
            }
            mongo.remove(u);
        } catch (RuntimeException e) {
            log.warn("Could not delete upload {}: {}", u.id(), e.getMessage());
        }
    }

    AttachmentDto dto(StoredFile f) {
        return new AttachmentDto(f.fileId(), f.name(), f.mimeType(), f.size(),
                storage.presignGet(f.key(), f.mimeType(), f.name()),
                f.thumbKey() == null ? null : storage.presignGet(f.thumbKey(), thumbType(f.mimeType()), f.name()),
                f.width(), f.height(), null);
    }

    // Ảnh nhóm: ưu tiên bản thu nhỏ
    String avatarUrl(StoredFile f) {
        if (f == null) {
            return null;
        }
        AttachmentDto dto = dto(f);
        return dto.thumbUrl() != null ? dto.thumbUrl() : dto.url();
    }

    private Upload find(String fileId) {
        return fileId != null && ObjectId.isValid(fileId) ? mongo.findById(fileId, Upload.class) : null;
    }

    private static ApiException mismatch() {
        return unprocessable(ErrorCode.FILE_MISMATCH, "The uploaded file does not match what was declared");
    }

    private static ApiException unprocessable(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }
}
