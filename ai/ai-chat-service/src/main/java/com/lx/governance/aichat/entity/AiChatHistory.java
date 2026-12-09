package com.lx.governance.aichat.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;
@Data
@TableName("t_ai_chat_history")
public class AiChatHistory {
    private String followUpKey;
    private Integer followUpConfirmed;
    @TableId(type = IdType.AUTO)
    private Long id;
    private String customerId;
    private String conversationId;
    private String userMessage;
    private String aiResponse;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private LocalDateTime createTime;
    private Integer isDeleted;
}
