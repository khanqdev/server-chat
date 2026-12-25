package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Document(collection = "messages")
@CompoundIndexes({
        @CompoundIndex(name = "uniq_seq", def = "{'conversationId': 1, 'seq': 1}", unique = true),
        @CompoundIndex(name = "uniq_client_msg", def = "{'senderId': 1, 'clientMsgId': 1}", unique = true)
})
public class Message {

    public record SystemInfo(String event, String actorId, List<String> targetIds, Map<String, String> data) {}

    @Id
    private String id;
    private String conversationId;
    private long seq;
    private String senderId;
    private String clientMsgId;
    private String content;
    private Instant createdAt;
    // null = "text" (tài liệu S5)
    private String type;
    private SystemInfo system;
    private String replyToId;
    // userId -> loại reaction; null = chưa có
    private Map<String, String> reactions;
    private boolean recalled;
    private List<StoredFile> attachments;

    public String getReplyToId() { return replyToId; }
    public void setReplyToId(String replyToId) { this.replyToId = replyToId; }
    public Map<String, String> getReactions() { return reactions == null ? Map.of() : reactions; }
    public boolean isRecalled() { return recalled; }

    public List<StoredFile> getAttachments() { return attachments == null ? List.of() : attachments; }
    public void setAttachments(List<StoredFile> attachments) { this.attachments = attachments; }
    public boolean isSystem() { return "system".equals(type); }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public SystemInfo getSystem() { return system; }
    public void setSystem(SystemInfo system) { this.system = system; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
    public long getSeq() { return seq; }
    public void setSeq(long seq) { this.seq = seq; }
    public String getSenderId() { return senderId; }
    public void setSenderId(String senderId) { this.senderId = senderId; }
    public String getClientMsgId() { return clientMsgId; }
    public void setClientMsgId(String clientMsgId) { this.clientMsgId = clientMsgId; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
