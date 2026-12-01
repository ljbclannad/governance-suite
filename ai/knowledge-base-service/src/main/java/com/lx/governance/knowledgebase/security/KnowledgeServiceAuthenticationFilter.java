package com.lx.governance.knowledgebase.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.common.api.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/** 知识库业务接口仅接受配置了服务身份的调用方；健康探针不使用业务凭据。 */
@Component
public class KnowledgeServiceAuthenticationFilter extends OncePerRequestFilter {
    private final String expectedToken;
    private final ObjectMapper json;

    public KnowledgeServiceAuthenticationFilter(@Value("${knowledge-base.service-token:}") String expectedToken,
                                                ObjectMapper json) {
        this.expectedToken = expectedToken;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return !("/api/kb".equals(path) || path.startsWith("/api/kb/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (expectedToken.isBlank()) {
            reject(response, 503, "SERVICE_AUTH_NOT_CONFIGURED", "知识库服务身份未配置");
            return;
        }
        String supplied = request.getHeader("X-KB-Service-Token");
        if (supplied == null || !MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8))) {
            reject(response, 401, "SERVICE_UNAUTHORIZED", "知识库服务身份校验失败");
            return;
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ApiResponse.fail(code, message, null));
    }
}
