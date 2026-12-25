package com.example.chat_server.controller;

import com.example.chat_server.dto.FocusBody;
import com.example.chat_server.dto.MessageAck;
import com.example.chat_server.dto.SendMessageBody;
import com.example.chat_server.dto.SeqBody;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.service.ChatService;
import com.example.chat_server.service.FocusRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import java.security.Principal;

// /app/* của contract mục 3.1. Ack chỉ trả về đúng phiên đã gửi; lỗi không bao giờ thành frame ERROR.
@Controller
public class ChatSocketController {

    private static final Logger log = LoggerFactory.getLogger(ChatSocketController.class);

    private final ChatService chatService;
    private final FocusRegistry focusRegistry;

    public ChatSocketController(ChatService chatService, FocusRegistry focusRegistry) {
        this.focusRegistry = focusRegistry;
        this.chatService = chatService;
    }

    @MessageMapping("/messages.send")
    @SendToUser(value = "/queue/acks", broadcast = false)
    public MessageAck send(SendMessageBody body, Principal principal) {
        try {
            return new MessageAck(body.clientMsgId(), true,
                    chatService.send(principal.getName(), body.conversationId(), body).message(), null);
        } catch (ApiException e) {
            return new MessageAck(body.clientMsgId(), false, null,
                    new MessageAck.Error(e.getCode(), e.getDetails()));
        } catch (RuntimeException e) {
            log.error("Could not send a message", e);
            return new MessageAck(body.clientMsgId(), false, null,
                    new MessageAck.Error(ErrorCode.INTERNAL_ERROR, null));
        }
    }

    @MessageMapping("/messages.delivered")
    public void delivered(SeqBody body, Principal principal) {
        chatService.delivered(principal.getName(), body.conversationId(), body.seq());
    }

    @MessageMapping("/messages.read")
    public void read(SeqBody body, Principal principal) {
        chatService.read(principal.getName(), body.conversationId(), body.seq());
    }

    // Chỉ dùng để quyết định có gửi push; gắn theo phiên, không theo dữ liệu client tự khai là ai
    @MessageMapping("/focus")
    public void focus(FocusBody body, @Header("simpSessionId") String sessionId) {
        focusRegistry.focus(sessionId, body.conversationId());
    }

    // Body không đọc được thì không biết clientMsgId
    @MessageExceptionHandler(MessageConversionException.class)
    @SendToUser(value = "/queue/acks", broadcast = false)
    public MessageAck unreadable() {
        return new MessageAck(null, false, null, new MessageAck.Error(ErrorCode.VALIDATION_FAILED, null));
    }

    // delivered/read sai thì bỏ qua: chúng không có ack
    @MessageExceptionHandler(ApiException.class)
    public void ignore(ApiException e) {
        log.debug("Rejected STOMP frame: {}", e.getMessage());
    }
}
