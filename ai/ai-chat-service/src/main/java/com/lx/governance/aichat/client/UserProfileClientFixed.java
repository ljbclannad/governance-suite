package com.lx.governance.aichat.client;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.dto.UserProfileResponseMessage;
import com.lx.governance.common.trace.Trace;

/** 用户画像同步 HTTP 客户端，保留原类型名以减少调用方变动。 */
@Component
public class UserProfileClientFixed {
    private final RestClient restClient;

    public UserProfileClientFixed(@Qualifier("userProfileRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public UserProfileDTO requestUserProfile(String customerId) {
        UserProfileResponseMessage response = restClient.get()
                .uri("/internal/profiles/{customerId}", customerId)
                .header("X-Correlation-Id", Trace.getOrCreate())
                .retrieve().body(UserProfileResponseMessage.class);
        if (response == null || !Boolean.TRUE.equals(response.getSuccess()) || response.getData() == null) {
            throw new IllegalStateException("画像服务未返回有效结果");
        }
        return response.getData();
    }
}
