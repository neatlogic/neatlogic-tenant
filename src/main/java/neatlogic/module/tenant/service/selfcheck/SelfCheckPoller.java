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

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunItemVo;
import neatlogic.module.tenant.selfcheck.constvalue.SelfCheckRunItemStatus;

import java.util.Date;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;

/** 管理单步的执行预算与尝试记录，不持有场景、API 或租户状态。 */
final class SelfCheckPoller {
    private SelfCheckPoller() {
    }

    /** 仅识别目标显式声明的布尔标记，使用原始响应避免快照脱敏、截断影响判定。 */
    static boolean shouldStop(String field, Object response) {
        return !field.isEmpty() && response instanceof Map && Boolean.TRUE.equals(((Map<?, ?>) response).get(field));
    }

    /** 首次立即调用，后续按固定间隔重试。总预算包含目标调用、验真和等待。 */
    static void run(SelfCheckStepConfig config, SelfCheckRunItemVo result, JSONArray phases,
                    LongPredicate executeAndStop, Runnable persist) throws InterruptedException {
        long deadline = Long.MAX_VALUE;
        if (config.pollInterval > 0) {
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SelfCheckStepConfig.MAX_POLL_SECONDS);
        }
        runUntil(config, result, phases, executeAndStop, persist, deadline);
    }

    /** 目标明确要求停止时保留本次结果，不再等待下一次查询。 */
    static void runUntil(SelfCheckStepConfig config, SelfCheckRunItemVo result, JSONArray phases,
                         LongPredicate executeAndStop, Runnable persist, long deadline) throws InterruptedException {
        for (int attempt = 1; attempt <= config.maxAttempts; attempt++) {
            if (System.nanoTime() >= deadline) {
                result.setStatus(SelfCheckRunItemStatus.POLL_TIMEOUT.name());
                break;
            }
            Date start = new Date();
            boolean stopPolling = executeAndStop.test(deadline);
            if (System.nanoTime() >= deadline && (retryable(result.getStatus())
                    || SelfCheckRunItemStatus.SUCCEED.name().equals(result.getStatus()))) {
                result.setStatus(SelfCheckRunItemStatus.POLL_TIMEOUT.name());
                result.setOutputVariables(null);
            }
            JSONObject detail = new JSONObject();
            detail.put("attempt", attempt);
            detail.put("startTime", start);
            detail.put("durationMs", System.currentTimeMillis() - start.getTime());
            detail.put("status", result.getStatus());
            detail.put("message", phases.getJSONObject(phases.size() - 1).getString("message"));
            result.getAttempts().add(detail);
            if (stopPolling || config.pollInterval == 0 || !retryable(result.getStatus())) {
                return;
            }
            if (attempt == config.maxAttempts) {
                result.setStatus(SelfCheckRunItemStatus.POLL_EXHAUSTED.name());
                break;
            }
            result.setStatus(SelfCheckRunItemStatus.RUNNING.name());
            result.setPhaseList(phases.toJSONString());
            persist.run();
            // 剩余预算不足一个间隔时不提前发起下一次调用。
            long delay = TimeUnit.SECONDS.toNanos(config.pollInterval);
            if (delay >= deadline - System.nanoTime()) {
                result.setStatus(SelfCheckRunItemStatus.POLL_TIMEOUT.name());
                return;
            }
            TimeUnit.NANOSECONDS.sleep(delay);
        }
    }

    /** 只读目标仅重试断言未满足或单次请求超时，脚本异常和业务异常立即终止。 */
    private static boolean retryable(String status) {
        return SelfCheckRunItemStatus.ASSERT_FAILED.name().equals(status)
                || SelfCheckRunItemStatus.TARGET_TIMEOUT.name().equals(status);
    }
}
