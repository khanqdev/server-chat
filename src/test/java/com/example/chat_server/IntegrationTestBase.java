package com.example.chat_server;

import com.example.chat_server.model.User;
import com.example.chat_server.repository.UserRepository;
import com.example.chat_server.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.UUID;

// Nền chung cho integration test: MongoDB thật qua Testcontainers, bỏ qua (skipped) nếu không có Docker
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTestBase {

    @Autowired protected MockMvc mvc;
    @Autowired protected UserRepository userRepository;
    @Autowired protected JwtTokenProvider jwt;
    @Autowired protected MongoTemplate mongo;
    @MockitoBean protected SimpMessagingTemplate messaging;

    @BeforeEach
    void cleanDb() {
        // Chỉ xóa dữ liệu, giữ nguyên index (unique, partial) mà test cần
        mongo.getCollectionNames().forEach(c -> mongo.remove(new org.springframework.data.mongodb.core.query.Query(), c));
        Mockito.reset(messaging);
    }

    protected User user(String displayName) {
        User u = new User();
        String key = UUID.randomUUID().toString().substring(0, 8);
        u.setUsername("u" + key);
        u.setEmail("u" + key + "@example.com");
        u.setFullName(displayName);
        u.setCreatedAt(Instant.now());
        return userRepository.save(u);
    }

    protected String bearer(User u) {
        return "Bearer " + jwt.generateToken(u.getUsername());
    }
}
