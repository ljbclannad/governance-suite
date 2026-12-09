package com.lx.governance.aichat.dto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationMessage {
    private Role role;
    private String content;
    private LocalDateTime timestamp;
    private Integer tokenCount;
    public enum Role {
        USER("user"),
        ASSISTANT("assistant");
        private final String value;
        Role(String value) {
            this.value = value;
        }
        public String getValue() {
            return value;
        }
    }
}
