package com.example.chat_server.api;

import com.example.chat_server.TestcontainersConfiguration;
import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.UserRepository;
import com.example.chat_server.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.Locale;

// Nền chung cho test tích hợp: Mongo thật (Testcontainers), MockMvc và JWT thật
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
public abstract class ApiTestBase {

    protected static final String API = "/api/v1";

    @Autowired protected MockMvc mvc;
    @Autowired protected MongoTemplate mongo;
    @Autowired protected UserRepository userRepository;
    @Autowired protected JwtTokenProvider jwt;
    @Value("${app.jwt.secret}") protected String jwtSecret;

    @BeforeEach
    void cleanDatabase() {
        mongo.remove(new org.springframework.data.mongodb.core.query.Query(), User.class);
        mongo.remove(new org.springframework.data.mongodb.core.query.Query(), FriendRequest.class);
        mongo.remove(new org.springframework.data.mongodb.core.query.Query(), Friendship.class);
    }

    protected User user(String displayName, String email) {
        User user = new User();
        user.setUsername(email.substring(0, email.indexOf('@')) + System.nanoTime());
        user.setEmail(email.toLowerCase(Locale.ROOT));
        user.setFullName(displayName);
        user.setCreatedAt(Instant.now());
        return userRepository.save(user);
    }

    protected String token(User user) {
        return jwt.generateToken(user.getId());
    }

    protected <T extends MockHttpServletRequestBuilder> T as(User user, T request) {
        request.header("Authorization", "Bearer " + token(user));
        return request;
    }
}
