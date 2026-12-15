/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 */
package neatlogic.module.tenant.service.selfcheck;


import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 单步执行策略。解析一次后只读，运行变量仅由场景持有。 */
final class SelfCheckStepConfig {
    private static final String NAME = "[a-zA-Z_][a-zA-Z0-9_]{0,63}";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(" + NAME + ")}");
    private static final Pattern PATH = Pattern.compile("response(\\.[a-zA-Z0-9_-]+)+");
    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList("__proto__", "prototype", "constructor"));
    static final int MAX_POLL_SECONDS = 600;
    final int pollInterval;
    final int maxAttempts;
    final boolean cleanupAtEnd;
    final String conditionScript;
    final Map<String, String> outputs = new LinkedHashMap<>();

    /** 保存与执行共用同一套边界校验，避免目标风险变更后重放写请求。 */
    SelfCheckStepConfig(JSONObject config, SelfCheckRisk risk) {
        if (config == null) {
            config = new JSONObject();
        }
        normalizePolling(config);
        pollInterval = number(config, "pollInterval", 0, 0, MAX_POLL_SECONDS);
        int attempts = number(config, "maxAttempts", 1, 1, 100);
        if (pollInterval > 0) {
            if (risk != SelfCheckRisk.READ_ONLY) {
                throw new ApiRuntimeException("仅只读自检目标允许轮询");
            }
            maxAttempts = attempts;
        } else {
            maxAttempts = 1;
        }
        number(config, "stopOnFailure", 0, 0, 1);
        cleanupAtEnd = number(config, "cleanupAtEnd", 0, 0, 1) == 1;
        if (cleanupAtEnd && risk != SelfCheckRisk.SELF_CLEANING) {
            throw new ApiRuntimeException("仅实现清理契约的目标支持场景结束清理");
        }
        conditionScript = config.getString("conditionScript");
        JSONArray list = config.getJSONArray("outputs");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                JSONObject output = list.getJSONObject(i);
                if (output == null) {
                    throw new ApiRuntimeException("输出变量不能为空");
                }
                String name = output.getString("name");
                String path = output.getString("path");
                checkName(name);
                if (path == null || !PATH.matcher(path).matches() || outputs.put(name, path.substring(9)) != null) {
                    throw new ApiRuntimeException("输出路径应为 response.字段，且变量名不能重复");
                }
            }
        }
    }

    /** 旧配置按总时限除以执行次数向上取整，避免转换后查询更频繁。历史运行快照不转换。 */
    static void normalizePolling(JSONObject config) {
        if (config == null || !config.containsKey("pollTimeout")) {
            return;
        }
        if (!config.containsKey("pollInterval")) {
            int timeout = number(config, "pollTimeout", 0, 0, MAX_POLL_SECONDS);
            int attempts = number(config, "maxAttempts", 1, 1, 100);
            config.put("pollInterval", (timeout + attempts - 1) / attempts);
        }
        config.remove("pollTimeout");
    }

    /** 嵌套配置字段不经过顶层 API 参数校验，拒绝小数和溢出。 */
    private static int number(JSONObject config, String name, int fallback, int min, int max) {
        Object value = config.get(name);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number) value).longValue() < min || ((Number) value).longValue() > max) {
            throw new ApiRuntimeException("执行配置 {0} 必须是 {1} 到 {2} 之间的整数", name, min, max);
        }
        return ((Number) value).intValue();
    }

    /** 变量名称只用于普通属性读取。 */
    private static void checkName(String name) {
        if (name == null || !name.matches(NAME) || RESERVED.contains(name)) {
            throw new ApiRuntimeException("自检变量名无效");
        }
    }

    /** 仅接受非敏感标量，避免通过别名转存包含凭据的整段响应。 */
    static void validateVariables(JSONObject variables, Set<String> sensitiveKeys) {
        for (String key : variables.keySet()) {
            checkName(key);
            Object value = variables.get(key);
            if (sensitiveKeys.stream().anyMatch(key::equalsIgnoreCase)
                    || !(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                throw new ApiRuntimeException("变量 {0} 必须为非敏感的字符串、数字或布尔值", key);
            }
        }
        if (JSON.toJSONString(variables).getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) {
            throw new ApiRuntimeException("场景变量总大小不能超过 1MB");
        }
    }

    /** 在解析出的请求副本上逐值替换。完整占位符保留类型，嵌入文本只替换一次。 */
    static Object bind(Object input, JSONObject variables, Set<String> reserved) {
        if (input instanceof JSONObject) {
            for (Map.Entry<String, Object> entry : ((JSONObject) input).entrySet()) {
                entry.setValue(bind(entry.getValue(), variables, reserved));
            }
        } else if (input instanceof JSONArray) {
            JSONArray list = (JSONArray) input;
            for (int i = 0; i < list.size(); i++) {
                list.set(i, bind(list.get(i), variables, reserved));
            }
        } else if (input instanceof String) {
            Matcher matcher = PLACEHOLDER.matcher((String) input);
            StringBuffer buffer = new StringBuffer();
            while (matcher.find()) {
                String key = matcher.group(1);
                if (reserved.contains(key)) {
                    continue;
                }
                if (!variables.containsKey(key)) {
                    throw new ApiRuntimeException("缺少场景变量 {0}", key);
                }
                if (matcher.start() == 0 && matcher.end() == ((String) input).length()) {
                    return variables.get(key);
                }
                matcher.appendReplacement(buffer, Matcher.quoteReplacement(String.valueOf(variables.get(key))));
            }
            return matcher.appendTail(buffer).toString();
        }
        return input;
    }
}
