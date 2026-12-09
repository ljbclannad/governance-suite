package com.lx.governance.aichat.document;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.annotations.Setting;
import java.time.LocalDateTime;
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(indexName = "chat_history")
@Setting(settingPath = "elasticsearch/chat-history-settings.json")
public class ChatHistoryDocument {
    @Id
    private String id;
    @Field(type = FieldType.Keyword)
    private String customerId;
    @Field(type = FieldType.Keyword)
    private String conversationId;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String userMessage;
    @Field(type = FieldType.Text, analyzer = "standard", searchAnalyzer = "standard")
    private String aiResponse;
    @Field(type = FieldType.Integer)
    private Integer promptTokens;
    @Field(type = FieldType.Integer)
    private Integer completionTokens;
    @Field(type = FieldType.Integer)
    private Integer totalTokens;
    @Field(type = FieldType.Date, format = {}, pattern = "uuuu-MM-dd'T'HH:mm:ss")
    private LocalDateTime createTime;
}
