package com.lx.governance.profile.controller;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.lx.governance.profile.dto.UserProfileDTO;
import com.lx.governance.profile.service.RedisProfileService;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserProfileQueryControllerTest {
    @Test
    void distinguishesEmptyProfileMissingUserAndUnavailableDependency() throws Exception {
        var profiles = mock(RedisProfileService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new UserProfileQueryController(profiles, "synthetic")).build();
        when(profiles.getProfile("p")).thenReturn(new UserProfileDTO(), null)
                .thenThrow(new IllegalStateException("合成依赖故障"));
        mvc.perform(get("/internal/profiles/p").header("X-AI-Context-Token", "synthetic")
                .header("X-Correlation-Id", "test-trace"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").isMap()).andExpect(jsonPath("$.correlationId").value("test-trace"));
        mvc.perform(get("/internal/profiles/p").header("X-AI-Context-Token", "synthetic"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(false));
        mvc.perform(get("/internal/profiles/p").header("X-AI-Context-Token", "synthetic"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void rejectsMissingInvalidAndUnconfiguredCredentialsBeforeReadingData() throws Exception {
        var profiles = mock(RedisProfileService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new UserProfileQueryController(profiles, "synthetic")).build();
        mvc.perform(get("/internal/profiles/p")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/profiles/p").header("X-AI-Context-Token", "wrong"))
                .andExpect(status().isUnauthorized());
        var unconfigured = MockMvcBuilders.standaloneSetup(new UserProfileQueryController(profiles, "")).build();
        unconfigured.perform(get("/internal/profiles/p")).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(profiles);
    }
}
