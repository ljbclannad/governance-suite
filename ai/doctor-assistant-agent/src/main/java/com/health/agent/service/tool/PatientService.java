package com.health.agent.service.tool;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.health.agent.mapper.ChatMessageMapper;
import com.health.agent.mapper.PatientProfileMapper;
import com.health.agent.mapper.PrescriptionRecordMapper;
import com.health.agent.mapper.WeightRecordMapper;
import com.health.agent.model.ChatMessage;
import com.health.agent.model.PatientProfile;
import com.health.agent.model.PrescriptionRecord;
import com.health.agent.model.WeightRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Slf4j
@Service
public class PatientService {
    @Autowired
    private PatientProfileMapper profileMapper;
    @Autowired
    private WeightRecordMapper weightMapper;
    @Autowired
    private ChatMessageMapper chatMapper;
    @Autowired
    private PrescriptionRecordMapper prescriptionMapper;

    @Cacheable(value = "patientProfile", key = "#customerId", unless = "#result == null")
    public PatientProfile getProfile(String customerId) {
        log.debug("从数据库查询患者档案: customerId={}", customerId);
        PatientProfile profile = profileMapper.selectOne(new LambdaQueryWrapper<PatientProfile>()
                .eq(PatientProfile::getCustomerId, customerId));
        if (profile == null) log.warn("患者档案不存在: {}", customerId);
        return profile;
    }

    @Cacheable(value = "weightRecords", key = "#customerId + '_' + #days")
    public List<WeightRecord> getWeightHistory(String customerId, int days) {
        log.debug("从数据库查询体重记录: customerId={}, days={}", customerId, days);
        return weightMapper.selectList(new LambdaQueryWrapper<WeightRecord>()
                .eq(WeightRecord::getCustomerId, customerId)
                .ge(WeightRecord::getRecordDate, LocalDate.now().minusDays(days))
                .orderByDesc(WeightRecord::getRecordDate));
    }

    @Cacheable(value = "chatHistory", key = "#customerId + '_' + #limit")
    public List<ChatMessage> getChatHistory(String customerId, int limit) {
        log.debug("从数据库查询聊天记录: customerId={}, limit={}", customerId, limit);
        return chatMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getCustomerId, customerId)
                .orderByDesc(ChatMessage::getCreatedAt)
                .last("LIMIT " + limit));
    }

    @Cacheable(value = "prescriptionHistory", key = "#customerId + '_' + #limit")
    public List<PrescriptionRecord> getPrescriptionHistory(String customerId, int limit) {
        log.debug("从数据库查询处方历史: customerId={}, limit={}", customerId, limit);
        return prescriptionMapper.selectList(new LambdaQueryWrapper<PrescriptionRecord>()
                .eq(PrescriptionRecord::getCustomerId, customerId)
                .orderByDesc(PrescriptionRecord::getCreatedAt)
                .last("LIMIT " + limit));
    }

    @CacheEvict(value = "patientProfile", key = "#profile.customerId")
    public void saveProfile(PatientProfile profile) {
        profileMapper.insert(profile);
        log.info("保存患者档案: customerId={}", profile.getCustomerId());
    }

    @CacheEvict(value = "weightRecords", allEntries = true)
    public void saveWeightRecord(WeightRecord record) {
        weightMapper.insert(record);
        log.info("保存体重记录: customerId={}, weight={}", record.getCustomerId(), record.getWeight());
    }

    @CacheEvict(value = "chatHistory", allEntries = true)
    public void saveChatMessage(ChatMessage message) {
        chatMapper.insert(message);
        log.debug("保存聊天记录: customerId={}", message.getCustomerId());
    }

    public void saveAgentMessage(String customerId, String message) {
        saveChatMessage(ChatMessage.builder().customerId(customerId).sender("AGENT").message(message).build());
    }

    @CacheEvict(value = "prescriptionHistory", allEntries = true)
    public void savePrescription(PrescriptionRecord prescription) {
        prescriptionMapper.insert(prescription);
        log.info("保存处方记录: customerId={}, medication={}", prescription.getCustomerId(), prescription.getMedication());
    }
}
