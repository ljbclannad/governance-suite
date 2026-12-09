package com.health.agent.learning.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.TypeReference;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;

import java.util.List;
import java.util.Map;
import java.util.Optional;

final class LearningSupport {
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private LearningSupport() {}

    static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static <T> T val(T current, T next) {
        return next != null ? next : current;
    }

    static String jsonOr(String current, Object next) {
        return next != null ? JSON.toJSONString(next) : current;
    }

    static List<String> parseList(String json) {
        return isBlank(json) ? List.of() : JSON.parseObject(json, STRING_LIST_TYPE);
    }

    static Map<String, Object> parseMap(String json, Map<String, Object> blankDefault) {
        return isBlank(json) ? blankDefault : JSON.parseObject(json, MAP_TYPE);
    }

    static <E> Optional<E> selectByRunId(BaseMapper<E> mapper, SFunction<E, String> getter, String runId) {
        if (isBlank(runId)) return Optional.empty();
        return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<E>().eq(getter, runId).last("LIMIT 1")));
    }
}
