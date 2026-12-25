package com.example.chat_server;

import com.example.chat_server.model.Upload;
import com.example.chat_server.model.User;
import com.example.chat_server.service.UploadService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M5-01, M5-02: upload thật lên storage S3 trong Docker, gửi tin kèm file, thu hồi, dọn dẹp
class UploadIT extends GroupChatTestSupport {

    private static final GenericContainer<?> STORAGE = new GenericContainer<>("versity/versitygw:v1.12.0")
            .withEnv("ROOT_ACCESS_KEY", "test")
            .withEnv("ROOT_SECRET_KEY", "test-secret")
            .withEnv("VGW_CORS_ALLOW_ORIGIN", "*")
            .withCreateContainerCmdModifier(c -> c.withEntrypoint("sh", "-c",
                    "mkdir -p /tmp/data/webchat && exec versitygw --port :9000 --health /health posix /tmp/data"))
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/health").forPort(9000));

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Autowired private UploadService uploadService;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        // Container dùng chung cả lớp; Ryuk dọn khi JVM thoát
        STORAGE.start();
        registry.add("app.s3.endpoint", UploadIT::endpoint);
        registry.add("app.s3.bucket", () -> "webchat");
        registry.add("app.s3.access-key", () -> "test");
        registry.add("app.s3.secret-key", () -> "test-secret");
    }

    @BeforeAll
    static void bucketExists() {
        STORAGE.start();
        try (S3Client s3 = S3Client.builder().endpointOverride(URI.create(endpoint())).region(Region.US_EAST_1)
                .forcePathStyle(true).credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test-secret"))).build()) {
            s3.headBucket(r -> r.bucket("webchat"));
        }
    }

    private static String endpoint() {
        return "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(9000);
    }

    private static byte[] image(String format, int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out);
        return out.toByteArray();
    }

    private ResultActions ticket(User who, String name, String mime, long size, String purpose) throws Exception {
        return call(who, post("/api/v1/uploads"), "{\"fileName\":\"" + name + "\",\"mimeType\":\"" + mime
                + "\",\"size\":" + size + ",\"purpose\":\"" + purpose + "\"}");
    }

    private static int putTo(String url, String mime, byte[] bytes) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", mime)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpResponse<byte[]> download(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private ResultActions complete(User who, String fileId) throws Exception {
        return call(who, post("/api/v1/uploads/" + fileId + "/complete"), null);
    }

    private String uploaded(User who, String name, String mime, byte[] bytes, String purpose) throws Exception {
        ResultActions t = ticket(who, name, mime, bytes.length, purpose).andExpect(status().isCreated());
        String id = read(t, "$.fileId");
        assertThat(putTo(read(t, "$.uploadUrl"), mime, bytes)).isEqualTo(200);
        complete(who, id).andExpect(status().isOk());
        return id;
    }

    private ResultActions sendFiles(User who, String conversationId, String clientMsgId, String type,
                                    String content, String replyToId, String... fileIds) throws Exception {
        return call(who, post(API + "/" + conversationId + "/messages"), "{\"clientMsgId\":\"" + clientMsgId
                + "\",\"type\":\"" + type + "\",\"content\":\"" + content + "\",\"attachmentFileIds\":[\""
                + String.join("\",\"", fileIds) + "\"]"
                + (replyToId == null ? "" : ",\"replyToId\":\"" + replyToId + "\"") + "}");
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }

    @Test
    void imageRoundTripSingleUseAndRecall() throws Exception {
        User a = user("A");
        User b = friendOf(a, "B");
        User c = friendOf(a, "C");
        String group = groupOk(a, b, c);
        byte[] png = image("png", 1000, 500);
        String file = uploaded(a, "anh.png", "image/png", png, "attachment");

        // Chỉ người upload mới gắn được
        sendFiles(b, group, uuid(), "image", "", null, file).andExpect(status().is(422))
                .andExpect(jsonPath("$.error.code").value("UPLOAD_NOT_FOUND"));

        String clientMsgId = uuid();
        ResultActions sent = sendFiles(a, group, clientMsgId, "image", "", null, file).andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("image"))
                .andExpect(jsonPath("$.attachments[0].width").value(1000))
                .andExpect(jsonPath("$.attachments[0].height").value(500));
        String messageId = read(sent, "$.id");
        String url = read(sent, "$.attachments[0].url");
        HttpResponse<byte[]> original = download(url);
        assertThat(original.body()).isEqualTo(png);
        assertThat(original.headers().firstValue("content-type")).contains("image/png");
        assertThat(original.headers().firstValue("content-disposition")).contains("inline");
        BufferedImage thumb = ImageIO.read(new java.io.ByteArrayInputStream(
                download(read(sent, "$.attachments[0].thumbUrl")).body()));
        assertThat(thumb.getWidth()).isEqualTo(480);
        assertThat(thumb.getHeight()).isEqualTo(240);
        fetch(b, "/" + group).andExpect(jsonPath("$.lastMessage.type").value("image"))
                .andExpect(jsonPath("$.lastMessage.text").value("anh.png"));

        sendFiles(a, group, clientMsgId, "image", "", null, file).andExpect(status().isOk());
        sendFiles(a, group, uuid(), "image", "", null, file).andExpect(status().is(422));

        call(a, post("/api/v1/messages/" + messageId + "/recall"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments").isEmpty());
        assertThat(download(url).statusCode()).isEqualTo(404);
        assertThat(mongo.findAll(Upload.class)).isEmpty();
    }

    @Test
    void filesBeforeJoiningStayHidden() throws Exception {
        User a = user("A");
        User b = friendOf(a, "B");
        User c = friendOf(a, "C");
        User late = friendOf(a, "D");
        String group = groupOk(a, b, c);
        String file = uploaded(a, "mat.pdf", "application/pdf", "pdf".getBytes(), "attachment");
        String old = read(sendFiles(a, group, uuid(), "file", "bi mat", null, file), "$.id");
        add(a, group, late).andExpect(status().isOk());

        fetch(late, "/" + group + "/messages").andExpect(jsonPath("$.items.length()").value(1));
        call(late, put("/api/v1/messages/" + old + "/reaction"), "{\"type\":\"love\"}").andExpect(status().isNotFound());
        ResultActions reply = say(a, group, "tra loi", old).andExpect(jsonPath("$.replyTo.type").value("file"));
        assertThat((String) read(reply, "$.replyTo.preview")).isEqualTo("bi mat");
        fetch(late, "/" + group + "/messages")
                .andExpect(jsonPath("$.items[1].replyTo.preview").doesNotExist())
                .andExpect(jsonPath("$.items[1].replyTo.sender").doesNotExist());
        assertThat(events(late, "message.new").toString()).doesNotContain("bi mat").doesNotContain("X-Amz-");
    }

    @Test
    void htmlIsOnlyEverDownloaded() throws Exception {
        User a = user("A");
        User b = user("B");
        String chat = read(call(a, post(API + "/direct"), "{\"userId\":\"" + b.getId() + "\"}"), "$.id");
        String file = uploaded(a, "x.html", "text/html", "<script>alert(1)</script>".getBytes(), "attachment");
        sendFiles(a, chat, uuid(), "image", "", null, file).andExpect(status().isBadRequest());
        ResultActions sent = sendFiles(a, chat, uuid(), "file", "", null, file).andExpect(status().isCreated())
                .andExpect(jsonPath("$.attachments[0].thumbUrl").doesNotExist());
        var response = download(read(sent, "$.attachments[0].url"));
        assertThat(response.headers().firstValue("content-type")).contains("application/octet-stream");
        assertThat(response.headers().firstValue("content-disposition").orElseThrow()).startsWith("attachment");
    }

    @Test
    void rejectsBadUploads() throws Exception {
        User a = user("A");
        User other = user("B");
        for (String name : new String[]{"a.exe", "a.EXE.", "a.bat . .", "a.\\u202eexe"}) {
            ticket(a, name, "application/octet-stream", 1, "attachment").andExpect(status().is(422))
                    .andExpect(jsonPath("$.error.code").value("FILE_TYPE_BLOCKED"));
        }
        ticket(a, "big.bin", "application/zip", 100L * 1024 * 1024 + 1, "attachment").andExpect(status().is(413));
        ticket(a, "big.png", "image/png", 5L * 1024 * 1024 + 1, "group_avatar").andExpect(status().is(413));
        ticket(a, "x.svg", "image/svg+xml", 10, "group_avatar").andExpect(status().isBadRequest());
        ticket(a, "x.png", "image/png", 10, "avatar").andExpect(status().isBadRequest());

        ResultActions t = ticket(a, "a.png", "image/png", 3, "attachment");
        String id = read(t, "$.fileId");
        String url = read(t, "$.uploadUrl");
        complete(a, id).andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("UPLOAD_NOT_FOUND"));
        complete(other, id).andExpect(status().isNotFound());
        // Chữ ký gồm cỡ và loại file
        assertThat(putTo(url, "image/png", new byte[4])).isGreaterThanOrEqualTo(400);
        assertThat(putTo(url, "text/html", new byte[3])).isGreaterThanOrEqualTo(400);
        assertThat(putTo(url, "image/png", "<p>".getBytes())).isEqualTo(200);
        complete(a, id).andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("FILE_MISMATCH"));

        var preflight = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://localhost:5173").header("Access-Control-Request-Method", "PUT")
                .header("Access-Control-Request-Headers", "content-type").build(), HttpResponse.BodyHandlers.discarding());
        assertThat(preflight.statusCode()).isLessThan(300);
    }

    @Test
    void overwritingAfterCompleteChangesNothingAndHugeImageGetsNoThumbnail() throws Exception {
        User a = user("A");
        User b = user("B");
        String chat = read(call(a, post(API + "/direct"), "{\"userId\":\"" + b.getId() + "\"}"), "$.id");
        byte[] bomb = image("png", 7000, 6000);
        ResultActions t = ticket(a, "to.png", "image/png", bomb.length, "attachment");
        String id = read(t, "$.fileId");
        putTo(read(t, "$.uploadUrl"), "image/png", bomb);
        complete(a, id).andExpect(status().isOk()).andExpect(jsonPath("$.thumbUrl").doesNotExist())
                .andExpect(jsonPath("$.width").doesNotExist());
        putTo(read(t, "$.uploadUrl"), "image/png", new byte[bomb.length]);
        ResultActions sent = sendFiles(a, chat, uuid(), "image", "", null, id).andExpect(status().isCreated());
        assertThat(download(read(sent, "$.attachments[0].url")).body()).isEqualTo(bomb);
    }

    @Test
    void groupAvatarAndCleanup() throws Exception {
        User a = user("A");
        User b = friendOf(a, "B");
        User c = friendOf(a, "C");
        String group = groupOk(a, b, c);
        String first = uploaded(a, "1.png", "image/png", image("png", 20, 20), "group_avatar");
        String second = uploaded(a, "2.jpg", "image/jpeg", image("jpg", 20, 20), "group_avatar");

        ResultActions changed = call(a, patch(API + "/" + group), "{\"avatarFileId\":\"" + first + "\"}")
                .andExpect(status().isOk());
        String firstUrl = read(changed, "$.avatarUrl");
        assertThat(download(firstUrl).statusCode()).isEqualTo(200);
        call(a, patch(API + "/" + group), "{\"avatarFileId\":\"" + second + "\"}").andExpect(status().isOk());
        assertThat(download(firstUrl).statusCode()).isEqualTo(404);
        fetch(b, "/" + group + "/messages").andExpect(jsonPath("$.items[1].system.event").value("group.avatarChanged"));

        // Quá 24 giờ mà không gắn vào đâu thì bị xóa; file đang dùng được giữ lại
        uploaded(a, "thua.txt", "text/plain", "x".getBytes(), "attachment");
        mongo.updateMulti(new Query(), new Update().set("createdAt", Instant.now().minus(25, ChronoUnit.HOURS)),
                Upload.class);
        uploadService.cleanUp();
        assertThat(mongo.findAll(Upload.class)).extracting(Upload::id).containsExactly(second);
    }
}
