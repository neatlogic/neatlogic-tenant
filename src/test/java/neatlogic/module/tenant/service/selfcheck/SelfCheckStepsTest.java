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
import neatlogic.module.tenant.api.selfcheck.SaveSelfCheckScenarioApi;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunItemVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioVo;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/** 覆盖执行策略边界及变量、模板在保存和运行过程中的行为。 */
public class SelfCheckStepsTest {
    /** 真实操作与自清理接口都不允许通过轮询重放。 */
    @Test
    public void rejectRepeatedWrites() {
        JSONObject config = JSON.parseObject("{pollInterval:3,maxAttempts:2}");
        for (SelfCheckRisk risk : new SelfCheckRisk[]{SelfCheckRisk.EXTERNAL_EFFECT, SelfCheckRisk.SELF_CLEANING}) {
            Assert.assertThrows(ApiRuntimeException.class, () -> new SelfCheckStepConfig(config, risk));
        }
        Assert.assertEquals(1, new SelfCheckStepConfig(null, SelfCheckRisk.EXTERNAL_EFFECT).maxAttempts);
        config.put("maxAttempts", 101);
        Assert.assertThrows(ApiRuntimeException.class, () -> new SelfCheckStepConfig(config, SelfCheckRisk.READ_ONLY));
    }

    /** 原时限按次数折算，显式间隔优先，关闭轮询后仅执行一次。 */
    @Test
    public void normalizeLegacyPolling() {
        JSONObject legacy = JSON.parseObject("{pollTimeout:30,maxAttempts:10}");
        Assert.assertEquals(3, new SelfCheckStepConfig(legacy, SelfCheckRisk.READ_ONLY).pollInterval);
        Assert.assertFalse(legacy.containsKey("pollTimeout"));
        Assert.assertEquals(3, legacy.getIntValue("pollInterval"));
        Assert.assertEquals(4, new SelfCheckStepConfig(JSON.parseObject("{pollTimeout:31,maxAttempts:10}"), SelfCheckRisk.READ_ONLY).pollInterval);
        Assert.assertEquals(1, new SelfCheckStepConfig(JSON.parseObject("{pollInterval:0,pollTimeout:30,maxAttempts:10}"), SelfCheckRisk.READ_ONLY).maxAttempts);
        Assert.assertThrows(ApiRuntimeException.class, () -> new SelfCheckStepConfig(JSON.parseObject("{pollInterval:601}"), SelfCheckRisk.READ_ONLY));
    }

    /** 精确引用保留类型，嵌套模板不会把变量内容再次当作表达式。 */
    @Test
    public void resolveOnce() {
        JSONObject variables = JSON.parseObject("{id:21,flag:false}");
        variables.put("literal", "$1\\x${id}");
        JSONObject input = JSON.parseObject("{id:'${id}',list:['${flag}','${testId}:${literal}']}");
        SelfCheckStepConfig.bind(input, variables, Collections.singleton("testId"));
        Assert.assertEquals(21, input.get("id"));
        Assert.assertEquals(false, input.getJSONArray("list").get(0));
        Assert.assertEquals("${testId}:$1\\x${id}", input.getJSONArray("list").get(1));
        Assert.assertThrows(ApiRuntimeException.class, () -> SelfCheckStepConfig.bind("${missing}", variables, Collections.emptySet()));
        variables.put("secret", "hidden");
        Assert.assertThrows(ApiRuntimeException.class, () -> SelfCheckStepConfig.validateVariables(variables, Collections.singleton("secret")));
    }

    /** 在真实保存入口验证映射，不访问数据库。 */
    @Test
    public void preserveRequest() throws Exception {
        SaveSelfCheckScenarioApi api = new SaveSelfCheckScenarioApi();
        Field service = SaveSelfCheckScenarioApi.class.getDeclaredField("selfCheckService");
        service.setAccessible(true);
        service.set(api, Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SelfCheckService.class},
                (proxy, method, args) -> args[0]));
        JSONObject input = JSON.parseObject("{itemList:[{requestParam:{testId:'${testId}'},executionConfig:{pollTimeout:30}}]}");
        SelfCheckScenarioVo scenario = (SelfCheckScenarioVo) api.myDoService(input);
        Assert.assertEquals("${testId}", scenario.getItemList().get(0).getRequestParamObj().getString("testId"));
        Assert.assertEquals(30, scenario.getItemList().get(0).getExecutionConfig().getIntValue("pollTimeout"));
        Assert.assertTrue(input.getJSONArray("itemList").getJSONObject(0).containsKey("requestParam"));
    }

    /** 模拟查询返回状态，实际经过限时限次调度和尝试记录。 */
    private SelfCheckRunItemVo run(String... states) throws Exception {
        SelfCheckStepConfig config = new SelfCheckStepConfig(JSON.parseObject("{pollInterval:1,maxAttempts:3}"), SelfCheckRisk.READ_ONLY);
        SelfCheckRunItemVo result = new SelfCheckRunItemVo();
        result.setAttempts(new JSONArray());
        JSONArray phases = new JSONArray();
        AtomicInteger index = new AtomicInteger();
        AtomicInteger persisted = new AtomicInteger();
        SelfCheckPoller.run(config, result, phases, deadline -> {
            result.setStatus(states[index.getAndIncrement()]);
            phases.add(new JSONObject());
            return false;
        }, persisted::incrementAndGet);
        Assert.assertEquals(states.length, result.getAttempts().size());
        Assert.assertEquals(states.length - 1, persisted.get());
        return result;
    }

    /** 通过后提前结束、次数耗尽、单次超时重试以及异常立即退出。 */
    @Test
    public void pollUntilSuccessOrFailure() throws Exception {
        long start = System.nanoTime();
        Assert.assertEquals("SUCCEED", run("ASSERT_FAILED", "SUCCEED").getStatus());
        Assert.assertTrue(System.nanoTime() - start >= java.util.concurrent.TimeUnit.SECONDS.toNanos(1));
        Assert.assertEquals("POLL_EXHAUSTED", run("TARGET_TIMEOUT", "ASSERT_FAILED", "ASSERT_FAILED").getStatus());
        Assert.assertEquals("TARGET_ERROR", run("TARGET_ERROR").getStatus());
        Assert.assertEquals("SCRIPT_RUNTIME_ERROR", run("SCRIPT_RUNTIME_ERROR").getStatus());
    }

    /** 待处理后收到明确失败时不再休眠或重试，也不覆盖为次数耗尽。 */
    @Test
    public void stopAtTerminalFailure() throws Exception {
        SelfCheckStepConfig config = new SelfCheckStepConfig(JSON.parseObject("{pollInterval:1,maxAttempts:3}"), SelfCheckRisk.READ_ONLY);
        SelfCheckRunItemVo result = new SelfCheckRunItemVo();
        result.setAttempts(new JSONArray());
        JSONArray phases = new JSONArray();
        AtomicInteger persisted = new AtomicInteger();
        SelfCheckPoller.run(config, result, phases, deadline -> {
            result.setStatus("ASSERT_FAILED");
            phases.add(new JSONObject());
            JSONObject response = new JSONObject();
            response.put("terminalFailure", phases.size() == 2);
            result.setResponseSnapshot(response.toJSONString());
            return SelfCheckPoller.shouldStop("terminalFailure", response);
        }, persisted::incrementAndGet);
        Assert.assertEquals("ASSERT_FAILED", result.getStatus());
        Assert.assertTrue(JSON.parseObject(result.getResponseSnapshot()).getBooleanValue("terminalFailure"));
        Assert.assertEquals(2, result.getAttempts().size());
        Assert.assertEquals(1, persisted.get());
    }

    /** 普通目标、空响应和字符串值均不得改变原有重试逻辑。 */
    @Test
    public void ignoreUndeclaredOrInvalidSignal() {
        Assert.assertFalse(SelfCheckPoller.shouldStop("", JSON.parseObject("{terminalFailure:true}")));
        Assert.assertFalse(SelfCheckPoller.shouldStop("terminalFailure", null));
        Assert.assertFalse(SelfCheckPoller.shouldStop("terminalFailure", JSON.parseObject("{terminalFailure:'true'}")));
    }

    /** 超时返回的结果不应向后续步骤发布变量。 */
    @Test
    public void rejectLateSuccess() throws Exception {
        SelfCheckStepConfig config = new SelfCheckStepConfig(JSON.parseObject("{pollInterval:1,maxAttempts:3}"), SelfCheckRisk.READ_ONLY);
        SelfCheckRunItemVo result = new SelfCheckRunItemVo();
        result.setAttempts(new JSONArray());
        JSONArray phases = new JSONArray();
        SelfCheckPoller.runUntil(config, result, phases, deadline -> {
            result.setStatus("SUCCEED");
            result.setOutputVariables(new JSONObject());
            phases.add(new JSONObject());
            while (System.nanoTime() < deadline) {
                java.util.concurrent.locks.LockSupport.parkNanos(deadline - System.nanoTime());
            }
            return false;
        }, () -> Assert.fail("不应重试"), System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(100));
        Assert.assertEquals("POLL_TIMEOUT", result.getStatus());
        Assert.assertNull(result.getOutputVariables());
    }
}
