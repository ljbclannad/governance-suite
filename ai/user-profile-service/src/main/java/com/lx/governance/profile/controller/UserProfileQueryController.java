package com.lx.governance.profile.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.lx.governance.profile.dto.UserProfileResponseMessage;
import com.lx.governance.profile.service.RedisProfileService;
import lombok.extern.slf4j.Slf4j;

/** 供聊天服务调用的内部画像查询接口。 */
@Slf4j
@RestController
@RequestMapping("/internal/profiles")
public class UserProfileQueryController {
    private final RedisProfileService profiles;
    private final String token;

    public UserProfileQueryController(RedisProfileService profiles,
            @Value("${ai-context.service-token:}") String token) {
        this.profiles = profiles;
        this.token = token;
    }

    @GetMapping("/{customerId}")
    public UserProfileResponseMessage query(@PathVariable("customerId") String customerId,
            @RequestHeader(value = "X-AI-Context-Token", required = false) String suppliedToken,
            @RequestHeader(value = "X-Correlation-Id", required = false) String correlationId) {
        authorize(suppliedToken);
        if (customerId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "customerId 不能为空");
        }
        UserProfileResponseMessage response = new UserProfileResponseMessage();
        response.setCorrelationId(correlationId);
        response.setTimestamp(System.currentTimeMillis());
        try {
            var profile = profiles.getProfile(customerId);
            response.setSuccess(profile != null);
            response.setData(profile);
            if (profile == null) {
                response.setErrorMessage("用户不存在");
            }
            return response;
        } catch (Exception ex) {
            log.error("画像查询失败 - correlationId: {}", correlationId, ex);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "画像查询暂不可用");
        }
    }

    private void authorize(String suppliedToken) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "内部服务凭据未配置");
        }
        if (suppliedToken == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "内部服务认证失败");
        }
    }
}
