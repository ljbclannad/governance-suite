package com.lx.governance.aichat.dto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FollowUpState {
    private String conversationId;
    @Builder.Default
    private int currentRound = 0;
    @Builder.Default
    private List<String> askedQuestions = new ArrayList<>();
    @Builder.Default
    private Set<String> askedFieldPaths = new HashSet<>();
    private long firstFollowUpTime;
    private long lastFollowUpTime;
    private boolean completed;
}
