package com.example.chat_server.security;

import com.example.chat_server.exception.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

// Biến header "Authorization: Bearer <jwt>" thành Authentication cho REST API.
// Token thiếu/sai thì bỏ qua, để Spring Security trả 401 qua authenticationEntryPoint.
// Không đăng ký làm @Component: tạo bằng new trong SecurityConfig để khỏi chạy hai lần.
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String ERROR_CODE_ATTRIBUTE = JwtAuthenticationFilter.class.getName() + ".errorCode";

    private final JwtTokenProvider jwtTokenProvider;

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            try {
                String username = jwtTokenProvider.parse(header.substring(7)).subject();
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(username, null, List.of()));
            } catch (ApiException e) {
                // Ghi lại mã lỗi (TOKEN_EXPIRED/UNAUTHORIZED) để entry point trả đúng mã
                request.setAttribute(ERROR_CODE_ATTRIBUTE, e.getCode());
            }
        }
        chain.doFilter(request, response);
    }
}
