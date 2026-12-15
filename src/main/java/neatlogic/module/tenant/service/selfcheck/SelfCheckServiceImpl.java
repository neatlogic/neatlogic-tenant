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
import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.asynchronization.threadpool.CachedThreadPool;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.restful.core.IApiComponent;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentFactory;
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.framework.selfcheck.annotation.SelfCheckApi;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;
import neatlogic.framework.selfcheck.core.ISelfCheckCleanupApi;
import neatlogic.framework.selfcheck.core.SelfCheckContextHolder;
import neatlogic.framework.selfcheck.dto.SelfCheckContextVo;
import neatlogic.framework.selfcheck.dto.SelfCheckScriptContextVo;
import neatlogic.framework.selfcheck.dto.SelfCheckScriptResultVo;
import neatlogic.framework.selfcheck.service.SelfCheckScriptService;
import neatlogic.framework.transaction.core.AfterTransactionJob;
import neatlogic.module.tenant.dao.mapper.SelfCheckMapper;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunItemVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioItemVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioVo;
import neatlogic.module.tenant.selfcheck.constvalue.SelfCheckCleanupStatus;
import neatlogic.module.tenant.selfcheck.constvalue.SelfCheckRunItemStatus;
import neatlogic.module.tenant.selfcheck.constvalue.SelfCheckRunStatus;
import neatlogic.module.tenant.selfcheck.constvalue.SelfCheckScenarioStatus;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class SelfCheckServiceImpl implements SelfCheckService {
    private static final Logger logger = LoggerFactory.getLogger(SelfCheckServiceImpl.class);
    private static final int DEFAULT_SCRIPT_TIMEOUT = 3;
    private static final int MAX_SCRIPT_TIMEOUT = 10;
    private static final int DEFAULT_API_TIMEOUT = 30;
    private static final int MAX_API_TIMEOUT = 120;
    private static final int MAX_SNAPSHOT_BYTES = 1024 * 1024;
    private static final Set<String> DEFAULT_SENSITIVE_KEY_SET = new HashSet<>(Arrays.asList(
            "password", "passwd", "pwd", "token", "accessToken", "refreshToken", "secret", "authorization", "cookie"
    ));

    @Resource
    private SelfCheckMapper selfCheckMapper;
    @Resource
    private SelfCheckScriptService selfCheckScriptService;
    /** 按模块分组查询当前租户已激活且通过代码准入的 API。 */
    @Override
    public JSONObject searchTarget(JSONObject paramObj) {
        String keyword = StringUtils.trimToEmpty(paramObj.getString("keyword"));
        Set<String> defaultTokenSet = new LinkedHashSet<>();
        JSONArray defaultValue = paramObj.getJSONArray("defaultValue");
        if (defaultValue != null) {
            for (Object value : defaultValue) {
                if (value != null) {
                    defaultTokenSet.add(String.valueOf(value));
                }
            }
        }

        List<ApiTarget> matchedTargetList = new ArrayList<>();
        Map<String, ApiTarget> defaultTargetMap = new LinkedHashMap<>();
        Map<String, Integer> moduleOrderMap = new LinkedHashMap<>();
        int moduleOrder = 0;
        List<ApiVo> activeApiList;
        try {
            activeApiList = PrivateApiComponentFactory.getTenantActiveApiList();
        } catch (CloneNotSupportedException ex) {
            throw new ApiRuntimeException(ex);
        }
        for (ApiVo apiVo : activeApiList) {
            String moduleGroup = StringUtils.defaultIfBlank(apiVo.getModuleGroup(), apiVo.getModuleId());
            if (!moduleOrderMap.containsKey(moduleGroup)) {
                moduleOrderMap.put(moduleGroup, moduleOrder++);
            }
            IApiComponent component = PrivateApiComponentFactory.getComponentMap().get(apiVo.getHandler());
            if (component == null) {
                continue;
            }
            SelfCheckApi selfCheckApi = AopUtils.getTargetClass(component).getAnnotation(SelfCheckApi.class);
            if (selfCheckApi == null) {
                continue;
            }
            if (selfCheckApi.risk() == SelfCheckRisk.SELF_CLEANING && !(component instanceof ISelfCheckCleanupApi)) {
                continue;
            }
            ApiTarget target = new ApiTarget(apiVo, component, selfCheckApi);
            if (matches(keyword, apiVo.getToken(), apiVo.getName(), apiVo.getModuleId(),
                    apiVo.getModuleGroup(), apiVo.getModuleGroupName())) {
                matchedTargetList.add(target);
            }
            if (defaultTokenSet.contains(apiVo.getToken())) {
                defaultTargetMap.put(apiVo.getToken(), target);
            }
        }
        matchedTargetList.sort(Comparator
                .comparing((ApiTarget target) -> moduleOrderMap.getOrDefault(
                        StringUtils.defaultIfBlank(target.apiVo.getModuleGroup(), target.apiVo.getModuleId()), Integer.MAX_VALUE))
                .thenComparing(target -> StringUtils.defaultString(target.apiVo.getName()), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(target -> target.apiVo.getToken(), String.CASE_INSENSITIVE_ORDER));

        int currentPage = normalizePageValue(paramObj.getInteger("currentPage"), 1, Integer.MAX_VALUE);
        int pageSize = normalizePageValue(paramObj.getInteger("pageSize"), 50, 100);
        int rowNum = matchedTargetList.size();
        int start = Math.min((currentPage - 1) * pageSize, rowNum);
        int end = Math.min(start + pageSize, rowNum);
        List<ApiTarget> pageTargetList = new ArrayList<>(matchedTargetList.subList(start, end));
        Set<String> pageTokenSet = new HashSet<>();
        for (ApiTarget target : pageTargetList) {
            pageTokenSet.add(target.apiVo.getToken());
        }
        for (String token : defaultTokenSet) {
            ApiTarget target = defaultTargetMap.get(token);
            if (target != null && pageTokenSet.add(token)) {
                pageTargetList.add(target);
            }
        }
        return buildGroupedTargetResult(pageTargetList, rowNum, currentPage, pageSize);
    }

    /** 保存场景，并使用后端脚本引擎固化校验结果。 */
    @Override
    @Transactional
    public SelfCheckScenarioVo saveScenario(SelfCheckScenarioVo scenarioVo) {
        validateAndFillItemList(scenarioVo);
        SelfCheckScenarioVo oldScenario = selfCheckMapper.getScenarioById(scenarioVo.getId());
        // 未指定状态时，新场景默认激活，编辑已有场景保留原状态。
        if (StringUtils.isBlank(scenarioVo.getStatus())) {
            if (oldScenario == null) {
                scenarioVo.setStatus(SelfCheckScenarioStatus.ENABLED.name());
            } else {
                scenarioVo.setStatus(oldScenario.getStatus());
            }
        }
        validateScenarioStatus(scenarioVo.getStatus());
        boolean enabled = Objects.equals(scenarioVo.getStatus(), SelfCheckScenarioStatus.ENABLED.name());
        if (enabled && hasInvalidActiveItem(scenarioVo.getItemList())) {
            throw new ApiRuntimeException("启用场景前必须修正所有已启用检查项的脚本");
        }
        String userUuid = UserContext.get().getUserUuid();
        if (oldScenario == null) {
            scenarioVo.setVersion(1);
            scenarioVo.setFcu(userUuid);
            scenarioVo.setLcu(userUuid);
            selfCheckMapper.insertScenario(scenarioVo);
        } else {
            scenarioVo.setLcu(userUuid);
            if (scenarioVo.getVersion() == null) {
                scenarioVo.setVersion(oldScenario.getVersion());
            }
            if (selfCheckMapper.updateScenario(scenarioVo) == 0) {
                throw new ApiRuntimeException("自检场景已被其他用户修改，请刷新后重试");
            }
            scenarioVo.setVersion(scenarioVo.getVersion() + 1);
            selfCheckMapper.deleteScenarioItemByScenarioId(scenarioVo.getId());
        }
        int sort = 1;
        if (CollectionUtils.isNotEmpty(scenarioVo.getItemList())) {
            for (SelfCheckScenarioItemVo itemVo : scenarioVo.getItemList()) {
                itemVo.setScenarioId(scenarioVo.getId());
                if (itemVo.getSort() == null) {
                    itemVo.setSort(sort);
                }
                selfCheckMapper.insertScenarioItem(itemVo);
                sort++;
            }
        }
        return getScenario(scenarioVo.getId());
    }

    /** 获取场景及其有序检查项。 */
    @Override
    public SelfCheckScenarioVo getScenario(Long id) {
        SelfCheckScenarioVo scenarioVo = selfCheckMapper.getScenarioById(id);
        if (scenarioVo == null) {
            throw new ApiRuntimeException("自检场景不存在");
        }
        List<SelfCheckScenarioItemVo> itemList = selfCheckMapper.getScenarioItemListByScenarioId(id);
        for (SelfCheckScenarioItemVo itemVo : itemList) {
            SelfCheckStepConfig.normalizePolling(itemVo.getExecutionConfig());
            fillApiMetadata(itemVo);
        }
        scenarioVo.setItemList(itemList);
        return scenarioVo;
    }

    /** 分页查询场景。 */
    @Override
    public JSONObject searchScenario(SelfCheckScenarioVo searchVo) {
        int rowNum = selfCheckMapper.searchScenarioCount(searchVo);
        searchVo.setRowNum(rowNum);
        JSONObject result = new JSONObject();
        if (rowNum == 0) {
            result.put("tbodyList", Collections.emptyList());
        } else {
            result.put("tbodyList", selfCheckMapper.searchScenario(searchVo));
        }
        result.put("rowNum", rowNum);
        result.put("currentPage", searchVo.getCurrentPage());
        result.put("pageSize", searchVo.getPageSize());
        result.put("pageCount", searchVo.getPageCount());
        return result;
    }

    /** 删除不在执行中的场景。 */
    @Override
    @Transactional
    public void deleteScenario(Long id) {
        if (selfCheckMapper.countRunningRunByScenarioId(id) > 0) {
            throw new ApiRuntimeException("自检场景正在执行，不能删除");
        }
        selfCheckMapper.deleteScenarioItemByScenarioId(id);
        selfCheckMapper.deleteScenarioById(id);
    }

    /** 通过乐观锁更新场景状态，启用前重新校验脚本。 */
    @Override
    public void updateScenarioStatus(Long id, String status, Integer version) {
        validateScenarioStatus(status);
        SelfCheckScenarioVo scenarioVo = getScenario(id);
        if (Objects.equals(status, SelfCheckScenarioStatus.ENABLED.name())) {
            validateActiveScripts(scenarioVo.getItemList());
            if (hasInvalidActiveItem(scenarioVo.getItemList())) {
                throw new ApiRuntimeException("启用场景前必须修正所有已启用检查项的脚本");
            }
        }
        if (selfCheckMapper.updateScenarioStatus(id, status, version, UserContext.get().getUserUuid()) == 0) {
            throw new ApiRuntimeException("自检场景已被其他用户修改，请刷新后重试");
        }
    }

    /** 仅编译脚本并返回诊断。 */
    @Override
    public SelfCheckScriptResultVo validateScript(String script) {
        return selfCheckScriptService.validate(script);
    }

    /** 按正式链路调试单个未保存检查项，并保留审计记录。 */
    @Override
    public SelfCheckRunItemVo testItem(JSONObject paramObj) {
        // JSONObject 的 Map 构造器共享原映射，先复制以免移除配置字段时丢失原请求参数。
        JSONObject itemBaseObj = new JSONObject(new HashMap<>(paramObj));
        itemBaseObj.remove("requestParam");
        SelfCheckScenarioItemVo itemVo = itemBaseObj.toJavaObject(SelfCheckScenarioItemVo.class);
        itemVo.setRequestParamObj(paramObj.getJSONObject("requestParam"));
        // 未保存的单项调试不经过场景排序，缺省为第一项以满足执行快照的非空约束。
        if (itemVo.getSort() == null) {
            itemVo.setSort(1);
        }
        fillAndValidateItem(itemVo);
        ScenarioExecution execution = new ScenarioExecution();
        if (paramObj.getJSONObject("variables") != null) {
            execution.variables.putAll(paramObj.getJSONObject("variables"));
            SelfCheckStepConfig.validateVariables(execution.variables, DEFAULT_SENSITIVE_KEY_SET);
        }
        SelfCheckRunVo runVo = new SelfCheckRunVo();
        runVo.setId(null);
        runVo.setScenarioId(null);
        runVo.setTriggerType("DEBUG");
        runVo.setStatus(SelfCheckRunStatus.RUNNING.name());
        runVo.setServerId(Config.SCHEDULE_SERVER_ID);
        runVo.setExecutorUuid(UserContext.get().getUserUuid());
        runVo.setFcu(runVo.getExecutorUuid());
        runVo.setStartTime(new Date());
        runVo.setScenarioName("单项调试");
        runVo.setItemCount(1);
        runVo.setSuccessCount(0);
        runVo.setFailedCount(0);
        selfCheckMapper.insertRun(runVo);
        SelfCheckRunItemVo result = executeItem(runVo, itemVo, execution);
        runVo.setEndTime(new Date());
        runVo.setDurationMs(runVo.getEndTime().getTime() - runVo.getStartTime().getTime());
        if (SelfCheckRunItemStatus.SKIPPED.name().equals(result.getStatus())) {
            runVo.setStatus(SelfCheckRunStatus.SUCCEED.name());
        } else if (Objects.equals(result.getStatus(), SelfCheckRunItemStatus.SUCCEED.name())) {
            runVo.setStatus(SelfCheckRunStatus.SUCCEED.name());
            runVo.setSuccessCount(1);
            runVo.setFailedCount(0);
        } else {
            runVo.setStatus(SelfCheckRunStatus.FAILED.name());
            runVo.setSuccessCount(0);
            runVo.setFailedCount(1);
        }
        selfCheckMapper.updateRun(runVo);
        return result;
    }

    /** 创建异步场景执行并通过事务后任务启动。 */
    @Override
    @Transactional
    public SelfCheckRunVo createRun(Long scenarioId, Integer version) {
        SelfCheckScenarioVo scenarioVo = selfCheckMapper.getScenarioLockById(scenarioId);
        if (scenarioVo == null) {
            throw new ApiRuntimeException("自检场景不存在");
        }
        // 风险提示针对用户刚查看的配置，不能执行确认期间被其他人更新的场景。
        if (version != null && !Objects.equals(version, scenarioVo.getVersion())) {
            throw new ApiRuntimeException("场景配置已变更，请重新核对后执行");
        }
        scenarioVo.setItemList(selfCheckMapper.getScenarioItemListByScenarioId(scenarioId));
        if (!Objects.equals(scenarioVo.getStatus(), SelfCheckScenarioStatus.ENABLED.name())) {
            throw new ApiRuntimeException("只有已启用的自检场景才能正式执行");
        }
        validateActiveScripts(scenarioVo.getItemList());
        if (hasInvalidActiveItem(scenarioVo.getItemList())) {
            throw new ApiRuntimeException("场景中存在脚本无效的检查项");
        }
        SelfCheckRunVo runVo = new SelfCheckRunVo();
        runVo.setScenarioId(scenarioId);
        runVo.setScenarioName(scenarioVo.getName());
        runVo.setScenarioVersion(scenarioVo.getVersion());
        runVo.setTriggerType("MANUAL");
        runVo.setStatus(SelfCheckRunStatus.PENDING.name());
        runVo.setRunningKey("SCENARIO:" + scenarioId);
        runVo.setServerId(Config.SCHEDULE_SERVER_ID);
        runVo.setExecutorUuid(UserContext.get().getUserUuid());
        runVo.setFcu(runVo.getExecutorUuid());
        runVo.setItemCount(countActiveItem(scenarioVo.getItemList()));
        runVo.setSuccessCount(0);
        runVo.setFailedCount(0);
        try {
            selfCheckMapper.insertRun(runVo);
            NeatLogicThread thread = new NeatLogicThread("SELF-CHECK-RUN-" + runVo.getId(), true) {
                @Override
                protected void execute() {
                    executeScenario(runVo, scenarioVo);
                }
            };
            AfterTransactionJob<NeatLogicThread> afterTransactionJob = new AfterTransactionJob<>("SELF-CHECK-RUN-MANAGER");
            afterTransactionJob.execute(thread);
        } catch (DuplicateKeyException ex) {
            throw new ApiRuntimeException("该自检场景正在执行，请勿重复提交");
        }
        return runVo;
    }

    /** 分页查询执行历史。 */
    @Override
    public JSONObject searchRun(SelfCheckRunVo searchVo) {
        int rowNum = selfCheckMapper.searchRunCount(searchVo);
        searchVo.setRowNum(rowNum);
        JSONObject result = new JSONObject();
        if (rowNum == 0) {
            result.put("tbodyList", Collections.emptyList());
        } else {
            result.put("tbodyList", selfCheckMapper.searchRun(searchVo));
        }
        result.put("rowNum", rowNum);
        result.put("currentPage", searchVo.getCurrentPage());
        result.put("pageSize", searchVo.getPageSize());
        result.put("pageCount", searchVo.getPageCount());
        return result;
    }

    /** 获取执行记录及检查项完整阶段证据。 */
    @Override
    public JSONObject getRun(Long runId) {
        SelfCheckRunVo runVo = selfCheckMapper.getRunById(runId);
        if (runVo == null) {
            throw new ApiRuntimeException("自检执行记录不存在");
        }
        JSONObject result = (JSONObject) JSON.toJSON(runVo);
        List<JSONObject> itemList = new ArrayList<>();
        for (SelfCheckRunItemVo itemVo : selfCheckMapper.getRunItemListByRunId(runId)) {
            itemList.add(itemVo.toDetailJson());
        }
        result.put("itemList", itemList);
        return result;
    }

    /** 每次运行独立持有变量和待清理动作，不向线程池或下一次执行泄漏状态。 */
    private static class ScenarioExecution {
        final JSONObject variables = new JSONObject();
        final Deque<Runnable> cleanup = new ArrayDeque<>();
        boolean stopped;
    }

    /** 串行调度，先完成逆序清理，再按最终状态汇总。 */
    private void executeScenario(SelfCheckRunVo runVo, SelfCheckScenarioVo scenarioVo) {
        Date startTime = new Date();
        ScenarioExecution execution = new ScenarioExecution();
        List<SelfCheckRunItemVo> results = new ArrayList<>();
        int failedCount = 0;
        try {
            runVo.setStatus(SelfCheckRunStatus.RUNNING.name());
            runVo.setStartTime(startTime);
            selfCheckMapper.updateRun(runVo);
            for (SelfCheckScenarioItemVo item : scenarioVo.getItemList()) {
                if (!Objects.equals(item.getIsActive(), 1)) {
                    continue;
                }
                boolean failed;
                try {
                    SelfCheckRunItemVo result = executeItem(runVo, item, execution);
                    results.add(result);
                    failed = isFailure(result);
                } catch (Exception ex) {
                    failedCount++;
                    failed = true;
                    recordUnexpectedItemFailure(runVo, item, ex);
                }
                if (failed && item.getExecutionConfig() != null && item.getExecutionConfig().getIntValue("stopOnFailure") == 1) {
                    execution.stopped = true;
                }
            }
        } catch (Exception ex) {
            runVo.setErrorMessage(limitText(ex.getMessage(), 2000));
            failedCount++;
        } finally {
            while (!execution.cleanup.isEmpty()) {
                try {
                    execution.cleanup.pop().run();
                } catch (Exception ex) {
                    logger.error("场景清理结果保存失败，runId={}", runVo.getId(), ex);
                    runVo.setErrorMessage("场景清理结果保存失败");
                    failedCount++;
                }
            }
            int successCount = 0;
            for (SelfCheckRunItemVo result : results) {
                if (isFailure(result)) {
                    failedCount++;
                } else if (SelfCheckRunItemStatus.SUCCEED.name().equals(result.getStatus())) {
                    successCount++;
                }
            }
            if (failedCount == 0) {
                runVo.setStatus(SelfCheckRunStatus.SUCCEED.name());
            } else {
                runVo.setStatus(SelfCheckRunStatus.FAILED.name());
            }
            Date endTime = new Date();
            runVo.setEndTime(endTime);
            runVo.setDurationMs(endTime.getTime() - startTime.getTime());
            runVo.setSuccessCount(successCount);
            runVo.setFailedCount(failedCount);
            runVo.setRunningKey(null);
            selfCheckMapper.updateRun(runVo);
        }
    }

    /** 条件未命中和前置步骤终止均不重复计为失败。 */
    private boolean isFailure(SelfCheckRunItemVo item) {
        return !SelfCheckRunItemStatus.SKIPPED.name().equals(item.getStatus())
                && !SelfCheckRunItemStatus.SUCCEED.name().equals(item.getStatus());
    }

    /** 按前置条件、请求绑定、目标执行、输出发布的顺序处理单个步骤。 */
    private SelfCheckRunItemVo executeItem(SelfCheckRunVo run, SelfCheckScenarioItemVo item, ScenarioExecution execution) {
        SelfCheckRunItemVo result = createRunItem(run, item);
        result.setExecutionConfig(item.getExecutionConfig());
        result.setAttempts(new JSONArray());
        JSONArray phases = new JSONArray();
        Date start = new Date();
        result.setStartTime(start);
        selfCheckMapper.insertRunItem(result);
        result.setStatus(SelfCheckRunItemStatus.RUNNING.name());
        try {
            if (execution.stopped) {
                skipItem(result, phases, "前置步骤失败，场景已终止");
            } else {
                executeConfiguredItem(run, item, execution, result, phases);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                execution.stopped = true;
            }
            logger.error("功能自检步骤失败，traceId={}", result.getTraceId(), ex);
            phases.add(buildErrorPhase("ORCHESTRATE", start, new Date(), ex.getClass().getSimpleName(), ex.getMessage(), result.getTraceId()));
            result.setStatus(SelfCheckRunItemStatus.TARGET_ERROR.name());
        }
        finishRunItem(result, phases, start);
        if (result.getOutputVariables() != null && SelfCheckRunItemStatus.SUCCEED.name().equals(result.getStatus())) {
            execution.variables.putAll(result.getOutputVariables());
        }
        return result;
    }

    /** 跳过时不解析可能不存在的变量，也不执行目标及清理。 */
    private void skipItem(SelfCheckRunItemVo result, JSONArray phases, String reason) {
        result.setStatus(SelfCheckRunItemStatus.SKIPPED.name());
        JSONObject skip = buildSuccessPhase("SKIP", result.getStartTime(), new Date());
        skip.put("status", result.getStatus());
        skip.put("message", reason);
        phases.add(skip);
    }

    /** 条件与验真共用沙箱，只有条件和脚本校验均通过才允许产生副作用。 */
    private void executeConfiguredItem(SelfCheckRunVo run, SelfCheckScenarioItemVo item, ScenarioExecution execution,
                                       SelfCheckRunItemVo result, JSONArray phases) throws Exception {
        SelfCheckApi api = resolveApiTarget(item.getApiToken()).annotation;
        SelfCheckStepConfig config = new SelfCheckStepConfig(item.getExecutionConfig(), api.risk());
        if (StringUtils.isNotBlank(config.conditionScript)) {
            Date now = new Date();
            SelfCheckScriptContextVo context = buildScriptContext(run, result, item, new TargetExecution(null, now, now, api));
            context.setVariables(execution.variables);
            SelfCheckScriptResultVo condition = selfCheckScriptService.execute(config.conditionScript, context, item.getScriptTimeout());
            phases.add(buildScriptPhase("CONDITION", condition));
            if (SelfCheckRunItemStatus.ASSERT_FAILED.name().equals(condition.getStatus())) {
                phases.getJSONObject(phases.size() - 1).put("status", SelfCheckRunItemStatus.SKIPPED.name());
                skipItem(result, phases, "前置条件未满足");
                return;
            }
            if (!Boolean.TRUE.equals(condition.getSuccess())) {
                copyScriptResult(result, condition);
                result.setStatus(SelfCheckRunItemStatus.CONDITION_ERROR.name());
                return;
            }
        }
        SelfCheckScriptResultVo validation = selfCheckScriptService.validate(item.getVerifyScript());
        phases.add(buildScriptPhase("SCRIPT_COMPILE", validation));
        if (!Boolean.TRUE.equals(validation.getValid())) {
            copyScriptResult(result, validation);
            result.setStatus(SelfCheckRunItemStatus.SCRIPT_SYNTAX_ERROR.name());
            return;
        }
        try {
            JSONObject request = item.getRequestParamObj();
            SelfCheckStepConfig.bind(request, execution.variables, new HashSet<>(Arrays.asList(api.reservedVariables())));
            item.setRequestParamObj(request);
            Snapshot snapshot = buildSnapshot(request, api.sensitiveParamPathList());
            result.setRequestSnapshot(snapshot.value);
            if (snapshot.truncated) {
                addTruncatedField(result, "requestSnapshot");
            }
        } catch (Exception ex) {
            variableError(result, phases, ex);
            return;
        }
        SelfCheckPoller.run(config, result, phases,
                deadline -> executeAttempt(run, item, execution, result, phases, config, api, deadline),
                () -> selfCheckMapper.updateRunItem(result));
        if (SelfCheckRunItemStatus.POLL_TIMEOUT.name().equals(result.getStatus())
                || SelfCheckRunItemStatus.POLL_EXHAUSTED.name().equals(result.getStatus())) {
            phases.add(buildErrorPhase("POLL", result.getStartTime(), new Date(), result.getStatus(),
                    "轮询结束，未在规定时间和次数内通过验真", result.getTraceId()));
        }
    }

    /** 单次调用及验真，返回目标是否已明确要求停止轮询。写入型步骤仅登记一次清理。 */
    private boolean executeAttempt(SelfCheckRunVo run, SelfCheckScenarioItemVo item, ScenarioExecution execution,
                                   SelfCheckRunItemVo result, JSONArray phases, SelfCheckStepConfig config,
                                   SelfCheckApi api, long deadline) {
        // 摘要只展示本次尝试的证据，避免上次响应被误认为本次超时的结果。
        result.setResponseSnapshot(null);
        result.setScriptResult(null);
        result.setDiagnosticList(null);
        result.setConsoleLogList(null);
        Date start = new Date();
        TargetExecution target = null;
        Exception error = null;
        try {
            target = executeTargetWithTimeout(run, result, item, deadline);
            phases.add(buildSuccessPhase("TARGET_EXECUTE", start, target.endTime));
            Snapshot snapshot = buildSnapshot(target.response, api.sensitiveResultPathList());
            result.setResponseSnapshot(snapshot.value);
            if (snapshot.truncated) {
                addTruncatedField(result, "responseSnapshot");
            }
            SelfCheckScriptContextVo context = buildScriptContext(run, result, item, target);
            context.setVariables(execution.variables);
            int timeout = normalizeTimeout(item.getScriptTimeout(), DEFAULT_SCRIPT_TIMEOUT, MAX_SCRIPT_TIMEOUT);
            if (config.pollInterval > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new TimeoutException();
                }
                timeout = (int) Math.min(timeout, 1 + TimeUnit.NANOSECONDS.toSeconds(remaining - 1));
            }
            SelfCheckScriptResultVo script = selfCheckScriptService.execute(item.getVerifyScript(), context, timeout);
            phases.add(buildScriptPhase("SCRIPT_EXECUTE", script));
            copyScriptResult(result, script);
            result.setStatus(script.getStatus());
            if (Boolean.TRUE.equals(script.getSuccess()) && !config.outputs.isEmpty()) {
                try {
                    extractOutputs(config, context, result, api);
                } catch (Exception ex) {
                    variableError(result, phases, ex);
                }
            }
        } catch (Exception ex) {
            error = ex;
            if (ex instanceof TimeoutException) {
                result.setStatus(SelfCheckRunItemStatus.TARGET_TIMEOUT.name());
                phases.add(buildErrorPhase("TARGET_EXECUTE", start, new Date(), "TimeoutException", "目标执行超时", result.getTraceId()));
            } else {
                logger.error("功能自检目标执行失败，traceId={}", result.getTraceId(), ex);
                result.setStatus(SelfCheckRunItemStatus.TARGET_ERROR.name());
                phases.add(buildErrorPhase("TARGET_EXECUTE", start, new Date(), ex.getClass().getSimpleName(), ex.getMessage(), result.getTraceId()));
            }
        } finally {
            if (api.risk() == SelfCheckRisk.SELF_CLEANING) {
                result.setCleanupStatus(SelfCheckCleanupStatus.PENDING.name());
                TargetExecution completed = target;
                Exception failure = error;
                if (config.cleanupAtEnd && !"DEBUG".equals(run.getTriggerType())) {
                    execution.cleanup.push(() -> {
                        cleanItem(run, result, item, completed, start, failure, phases);
                        finishRunItem(result, phases, result.getStartTime());
                    });
                } else {
                    cleanItem(run, result, item, completed, start, failure, phases);
                }
            }
        }
        return target != null && SelfCheckPoller.shouldStop(api.stopPollingField(), target.response);
    }

    /** 先验证所有映射再发布，禁止敏感路径被重命名后写入历史或下游请求。 */
    private void extractOutputs(SelfCheckStepConfig config, SelfCheckScriptContextVo context,
                                SelfCheckRunItemVo result, SelfCheckApi api) {
        JSONObject output = new JSONObject();
        for (Map.Entry<String, String> entry : config.outputs.entrySet()) {
            String path = entry.getValue();
            Object value = null;
            if (context.getResponse() instanceof JSONObject) {
                value = getPathValue((JSONObject) context.getResponse(), path);
            }
            for (String sensitive : api.sensitiveResultPathList()) {
                String key = StringUtils.removeStart(sensitive, "$.");
                if (path.equals(key) || path.startsWith(key + ".")) {
                    throw new ApiRuntimeException("禁止输出敏感字段");
                }
            }
            for (String part : path.split("\\.")) {
                if (DEFAULT_SENSITIVE_KEY_SET.stream().anyMatch(part::equalsIgnoreCase)) {
                    throw new ApiRuntimeException("禁止输出敏感字段");
                }
            }
            if (value == null || context.getSensitiveValueList().contains(String.valueOf(value))) {
                throw new ApiRuntimeException("输出变量 {0} 缺失或涉及敏感值", entry.getKey());
            }
            output.put(entry.getKey(), value);
        }
        JSONObject merged = new JSONObject(new HashMap<>(context.getVariables()));
        merged.putAll(output);
        SelfCheckStepConfig.validateVariables(merged, DEFAULT_SENSITIVE_KEY_SET);
        result.setOutputVariables(output);
    }

    /** 变量错误保留步骤诊断，不记录变量原值。 */
    private void variableError(SelfCheckRunItemVo result, JSONArray phases, Exception ex) {
        result.setStatus(SelfCheckRunItemStatus.VARIABLE_ERROR.name());
        phases.add(buildErrorPhase("VARIABLES", result.getStartTime(), new Date(), ex.getClass().getSimpleName(), ex.getMessage(), result.getTraceId()));
    }

    /** 立即清理与场景结束清理使用相同的审计及失败处理。 */
    private void cleanItem(SelfCheckRunVo run, SelfCheckRunItemVo result, SelfCheckScenarioItemVo item,
                           TargetExecution target, Date start, Throwable error, JSONArray phases) {
        Date cleanupStart = new Date();
        try {
            cleanupTarget(run, result, item, target, start, error);
            result.setCleanupStatus(SelfCheckCleanupStatus.SUCCEED.name());
            phases.add(buildSuccessPhase("CLEANUP", cleanupStart, new Date()));
        } catch (Exception ex) {
            logger.error("功能自检清理失败，traceId={}", result.getTraceId(), ex);
            result.setCleanupStatus(SelfCheckCleanupStatus.FAILED.name());
            result.setStatus(SelfCheckRunItemStatus.CLEANUP_FAILED.name());
            phases.add(buildErrorPhase("CLEANUP", cleanupStart, new Date(), ex.getClass().getSimpleName(), ex.getMessage(), result.getTraceId()));
        }
    }

    /** 固化检查项当前阶段结果与耗时。 */
    private SelfCheckRunItemVo finishRunItem(SelfCheckRunItemVo resultVo, JSONArray phaseList, Date startTime) {
        Date endTime = new Date();
        resultVo.setPhaseList(phaseList.toJSONString());
        resultVo.setEndTime(endTime);
        resultVo.setDurationMs(endTime.getTime() - startTime.getTime());
        selfCheckMapper.updateRunItem(resultVo);
        return resultVo;
    }

    /** 在独立线程中执行目标，并在超时时等待目标实际退出后再返回。 */
    private TargetExecution executeTargetWithTimeout(SelfCheckRunVo runVo, SelfCheckRunItemVo runItemVo,
                                                     SelfCheckScenarioItemVo itemVo, long deadline) throws Exception {
        FutureTask<TargetExecution> task = new FutureTask<>(() -> invokeTarget(runVo, runItemVo, itemVo));
        CountDownLatch workerFinishedLatch = new CountDownLatch(1);
        AtomicBoolean claimed = new AtomicBoolean();
        CachedThreadPool.execute(new NeatLogicThread("SELF-CHECK-TARGET-" + runItemVo.getId()) {
            @Override
            protected void execute() {
                // 超时时仍在排队的任务丢弃，避免饱和时父任务等待未启动的子任务。
                if (!claimed.compareAndSet(false, true)) {
                    return;
                }
                try {
                    task.run();
                } finally {
                    workerFinishedLatch.countDown();
                }
            }
        });
        int timeout = normalizeTimeout(itemVo.getApiTimeout(), DEFAULT_API_TIMEOUT, MAX_API_TIMEOUT);
        try {
            long wait = TimeUnit.SECONDS.toNanos(timeout);
            if (deadline != Long.MAX_VALUE) {
                wait = Math.min(wait, deadline - System.nanoTime());
            }
            return task.get(wait, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            task.cancel(true);
            if (!claimed.compareAndSet(false, true)) {
                awaitWorkerFinished(workerFinishedLatch);
            }
            Thread.currentThread().interrupt();
            throw ex;
        } catch (java.util.concurrent.TimeoutException ex) {
            task.cancel(true);
            // 已启动的目标需等到真正退出，避免清理与写入并发执行。
            if (!claimed.compareAndSet(false, true)) {
                awaitWorkerFinished(workerFinishedLatch);
            }
            throw new TimeoutException("目标执行超过 " + timeout + " 秒");
        }
    }

    /**
     * 不可中断地等待目标线程退出；等待期间收到中断时，在目标退出后恢复中断标记。
     */
    private void awaitWorkerFinished(CountDownLatch workerFinishedLatch) {
        boolean interrupted = false;
        while (workerFinishedLatch.getCount() > 0) {
            try {
                workerFinishedLatch.await();
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** 调用已通过显式准入的内部对象型 API。 */
    private TargetExecution invokeTarget(SelfCheckRunVo runVo, SelfCheckRunItemVo runItemVo,
                                         SelfCheckScenarioItemVo itemVo) throws Exception {
        Date startTime = new Date();
        SelfCheckContextVo contextVo = buildExecutionContext(runVo, runItemVo, itemVo, startTime);
        SelfCheckContextHolder.set(contextVo);
        try {
            ApiTarget apiTarget = resolveApiTarget(itemVo.getApiToken());
            Object response = apiTarget.component.doService(apiTarget.apiVo, itemVo.getRequestParamObj(), null);
            Date endTime = new Date();
            contextVo.setResponse(response);
            contextVo.setTargetEndTime(endTime);
            return new TargetExecution(response, startTime, endTime, apiTarget.annotation);
        } catch (Exception ex) {
            contextVo.setException(ex);
            contextVo.setTargetEndTime(new Date());
            throw ex;
        } finally {
            SelfCheckContextHolder.clear();
        }
    }

    /** 执行写入型 API 的幂等清理契约。 */
    private void cleanupTarget(SelfCheckRunVo runVo, SelfCheckRunItemVo runItemVo,
                               SelfCheckScenarioItemVo itemVo, TargetExecution targetExecution,
                               Date targetStartTime, Throwable targetException) {
        ApiTarget apiTarget = resolveApiTarget(itemVo.getApiToken());
        if (!(apiTarget.component instanceof ISelfCheckCleanupApi)) {
            throw new ApiRuntimeException("写入型自检 API 未实现清理契约");
        }
        Date startTime = targetStartTime;
        if (targetExecution != null) {
            startTime = targetExecution.startTime;
        }
        if (startTime == null) {
            startTime = new Date();
        }
        SelfCheckContextVo contextVo = buildExecutionContext(runVo, runItemVo, itemVo, startTime);
        if (targetExecution != null) {
            contextVo.setResponse(targetExecution.response);
            contextVo.setTargetEndTime(targetExecution.endTime);
        } else {
            contextVo.setTargetEndTime(new Date());
        }
        contextVo.setException(targetException);
        SelfCheckContextHolder.set(contextVo);
        try {
            ((ISelfCheckCleanupApi) apiTarget.component).cleanup(contextVo);
        } finally {
            SelfCheckContextHolder.clear();
        }
    }

    /** 解析 API 并再次校验显式准入与清理契约。 */
    private ApiTarget resolveApiTarget(String token) {
        try {
            ApiVo apiVo = null;
            for (ApiVo activeApiVo : PrivateApiComponentFactory.getTenantActiveApiList()) {
                if (Objects.equals(activeApiVo.getToken(), token)) {
                    apiVo = activeApiVo;
                    break;
                }
            }
            if (apiVo == null) {
                throw new ApiRuntimeException("自检 API 不存在、未加载或所属模块未激活：{0}", token);
            }
            IApiComponent component = PrivateApiComponentFactory.getComponentMap().get(apiVo.getHandler());
            if (component == null) {
                throw new ApiRuntimeException("自检 API 不是对象型接口：{0}", token);
            }
            SelfCheckApi annotation = AopUtils.getTargetClass(component).getAnnotation(SelfCheckApi.class);
            if (annotation == null) {
                throw new ApiRuntimeException("接口未通过自检准入：{0}", token);
            }
            if (annotation.risk() == SelfCheckRisk.SELF_CLEANING && !(component instanceof ISelfCheckCleanupApi)) {
                throw new ApiRuntimeException("写入型自检 API 未实现清理契约：{0}", token);
            }
            return new ApiTarget(apiVo, component, annotation);
        } catch (CloneNotSupportedException ex) {
            throw new ApiRuntimeException(ex);
        }
    }

    /** 构造只包含 JSON 数据的受限脚本上下文。 */
    private SelfCheckScriptContextVo buildScriptContext(SelfCheckRunVo runVo, SelfCheckRunItemVo runItemVo,
                                                        SelfCheckScenarioItemVo itemVo, TargetExecution targetExecution) {
        SelfCheckScriptContextVo contextVo = new SelfCheckScriptContextVo();
        contextVo.setRequest(itemVo.getRequestParamObj());
        contextVo.setResponse(JSON.toJSON(targetExecution.response));
        ApiTarget apiTarget = resolveApiTarget(itemVo.getApiToken());
        JSONObject target = new JSONObject();
        target.put("token", apiTarget.apiVo.getToken());
        target.put("name", apiTarget.apiVo.getName());
        target.put("moduleId", apiTarget.apiVo.getModuleId());
        target.put("risk", apiTarget.annotation.risk().name());
        contextVo.setTarget(target);
        JSONObject run = new JSONObject();
        run.put("runId", runVo.getId());
        run.put("runItemId", runItemVo.getId());
        run.put("scenarioId", runVo.getScenarioId());
        contextVo.setRun(run);
        JSONObject timing = new JSONObject();
        timing.put("startTime", targetExecution.startTime);
        timing.put("endTime", targetExecution.endTime);
        timing.put("durationMs", targetExecution.endTime.getTime() - targetExecution.startTime.getTime());
        contextVo.setTiming(timing);
        List<String> sensitiveValueList = new ArrayList<>();
        collectSensitiveValues(itemVo.getRequestParamObj(), sensitiveValueList);
        collectSensitiveValues(targetExecution.response, sensitiveValueList);
        if (targetExecution.selfCheckApi != null) {
            collectPathValues(itemVo.getRequestParamObj(), targetExecution.selfCheckApi.sensitiveParamPathList(), sensitiveValueList);
            collectPathValues(targetExecution.response, targetExecution.selfCheckApi.sensitiveResultPathList(), sensitiveValueList);
        }
        contextVo.setSensitiveValueList(sensitiveValueList);
        return contextVo;
    }

    /** 构造目标 API 与清理契约共享的执行上下文。 */
    private SelfCheckContextVo buildExecutionContext(SelfCheckRunVo runVo, SelfCheckRunItemVo runItemVo,
                                                     SelfCheckScenarioItemVo itemVo, Date startTime) {
        SelfCheckContextVo contextVo = new SelfCheckContextVo();
        contextVo.setRunId(runVo.getId());
        contextVo.setRunItemId(runItemVo.getId());
        contextVo.setScenarioId(runVo.getScenarioId());
        if (Objects.equals(runVo.getTriggerType(), "DEBUG")) {
            contextVo.setScenarioItemId(null);
        } else {
            contextVo.setScenarioItemId(itemVo.getId());
        }
        contextVo.setRequest(itemVo.getRequestParamObj());
        contextVo.setTargetStartTime(startTime);
        return contextVo;
    }

    /** 从检查项配置创建不可变审计快照。 */
    private SelfCheckRunItemVo createRunItem(SelfCheckRunVo runVo, SelfCheckScenarioItemVo itemVo) {
        SelfCheckRunItemVo resultVo = new SelfCheckRunItemVo();
        resultVo.setRunId(runVo.getId());
        if (!Objects.equals(runVo.getTriggerType(), "DEBUG")) {
            resultVo.setScenarioItemId(itemVo.getId());
        }
        resultVo.setSort(itemVo.getSort());
        ApiTarget apiTarget = resolveApiTarget(itemVo.getApiToken());
        resultVo.setApiToken(apiTarget.apiVo.getToken());
        resultVo.setItemName(apiTarget.getItemName());
        resultVo.setApiName(apiTarget.apiVo.getName());
        resultVo.setApiRisk(apiTarget.annotation.risk().name());
        resultVo.setApiTimeout(itemVo.getApiTimeout());
        resultVo.setScriptTimeout(itemVo.getScriptTimeout());
        String[] sensitivePathList = apiTarget.annotation.sensitiveParamPathList();
        Snapshot requestSnapshot = buildSnapshot(itemVo.getRequestParamObj(), sensitivePathList);
        resultVo.setRequestSnapshot(requestSnapshot.value);
        resultVo.setVerifyScript(itemVo.getVerifyScript());
        resultVo.setStatus(SelfCheckRunItemStatus.PENDING.name());
        resultVo.setCleanupStatus(SelfCheckCleanupStatus.NOT_REQUIRED.name());
        JSONArray truncatedFieldList = new JSONArray();
        if (requestSnapshot.truncated) {
            truncatedFieldList.add("requestSnapshot");
        }
        resultVo.setTruncatedFieldList(truncatedFieldList.toJSONString());
        resultVo.setTraceId(UUID.randomUUID().toString());
        return resultVo;
    }

    /** 将脚本结果、控制台与诊断序列化到执行记录。 */
    private void copyScriptResult(SelfCheckRunItemVo resultVo, SelfCheckScriptResultVo scriptResult) {
        // 自检脚本只允许返回 Boolean，历史快照直接保存本次布尔判定值。
        resultVo.setScriptResult(JSON.toJSONString(scriptResult.getSuccess()));
        resultVo.setDiagnosticList(JSON.toJSONString(scriptResult.getDiagnosticList()));
        resultVo.setConsoleLogList(JSON.toJSONString(scriptResult.getConsoleList()));
        if (Boolean.TRUE.equals(scriptResult.getLogTruncated())) {
            addTruncatedField(resultVo, "consoleLogList");
        }
    }

    /** 将脚本服务结果转换为统一阶段结果。 */
    private JSONObject buildScriptPhase(String phase, SelfCheckScriptResultVo resultVo) {
        JSONObject result = new JSONObject();
        result.put("phase", phase);
        result.put("status", resultVo.getStatus());
        result.put("durationMs", resultVo.getDurationMs());
        result.put("message", resultVo.getMessage());
        result.put("diagnosticList", resultVo.getDiagnosticList());
        Date endTime = new Date();
        Date startTime = endTime;
        if (resultVo.getDurationMs() != null) {
            startTime = new Date(endTime.getTime() - resultVo.getDurationMs());
        }
        result.put("startTime", startTime);
        result.put("endTime", endTime);
        if (CollectionUtils.isNotEmpty(resultVo.getDiagnosticList())) {
            JSONObject diagnostic = (JSONObject) JSON.toJSON(resultVo.getDiagnosticList().get(0));
            result.putAll(diagnostic);
            result.put("phase", phase);
            result.put("status", resultVo.getStatus());
        }
        return result;
    }

    /** 创建成功阶段记录。 */
    private JSONObject buildSuccessPhase(String phase, Date startTime, Date endTime) {
        JSONObject result = new JSONObject();
        result.put("phase", phase);
        result.put("status", "SUCCEED");
        result.put("startTime", startTime);
        result.put("endTime", endTime);
        result.put("durationMs", endTime.getTime() - startTime.getTime());
        return result;
    }

    /** 创建隐藏 Java 堆栈、包含追踪标识的失败阶段记录。 */
    private JSONObject buildErrorPhase(String phase, Date startTime, Date endTime, String errorType,
                                       String message, String traceId) {
        JSONObject result = new JSONObject();
        result.put("phase", phase);
        result.put("status", "FAILED");
        result.put("startTime", startTime);
        result.put("endTime", endTime);
        result.put("durationMs", endTime.getTime() - startTime.getTime());
        result.put("errorType", errorType);
        result.put("message", limitText(message, 2000));
        result.put("traceId", traceId);
        return result;
    }

    /** 校验场景检查项并填充默认值。 */
    private void validateAndFillItemList(SelfCheckScenarioVo scenarioVo) {
        if (CollectionUtils.isEmpty(scenarioVo.getItemList())) {
            throw new ApiRuntimeException("请至少添加一个检查项");
        }
        for (SelfCheckScenarioItemVo itemVo : scenarioVo.getItemList()) {
            fillAndValidateItem(itemVo);
        }
    }

    /** 预检条件脚本和执行策略，避免在发送真实消息后才发现下游配置错误。 */
    private void validateStepConfig(SelfCheckScenarioItemVo item) {
        ApiTarget target = resolveApiTarget(item.getApiToken());
        item.setName(target.getItemName());
        SelfCheckStepConfig config = new SelfCheckStepConfig(item.getExecutionConfig(), target.annotation.risk());
        if (StringUtils.isNotBlank(config.conditionScript)
                && !Boolean.TRUE.equals(selfCheckScriptService.validate(config.conditionScript).getValid())) {
            throw new ApiRuntimeException("步骤 {0} 的前置条件脚本无效", item.getName());
        }
    }

    /** 启用场景前使用当前脚本引擎重新校验全部启用项。 */
    private void validateActiveScripts(List<SelfCheckScenarioItemVo> itemList) {
        if (CollectionUtils.isEmpty(itemList)) {
            return;
        }
        for (SelfCheckScenarioItemVo itemVo : itemList) {
            if (!Objects.equals(itemVo.getIsActive(), 1)) {
                continue;
            }
            validateStepConfig(itemVo);
            SelfCheckScriptResultVo validation = selfCheckScriptService.validate(itemVo.getVerifyScript());
            if (Boolean.TRUE.equals(validation.getValid())) {
                itemVo.setIsScriptValid(1);
            } else {
                itemVo.setIsScriptValid(0);
                itemVo.setScriptDiagnosticList(JSON.toJSONString(validation.getDiagnosticList()));
            }
        }
    }

    /** 将编排层未预期异常转换为可查询的检查项失败记录。 */
    private void recordUnexpectedItemFailure(SelfCheckRunVo runVo, SelfCheckScenarioItemVo itemVo, Exception ex) {
        logger.error("功能自检检查项编排失败，runId={}，itemId={}", runVo.getId(), itemVo.getId(), ex);
        SelfCheckRunItemVo failureVo = new SelfCheckRunItemVo();
        failureVo.setRunId(runVo.getId());
        if (!Objects.equals(runVo.getTriggerType(), "DEBUG")) {
            failureVo.setScenarioItemId(itemVo.getId());
        }
        failureVo.setSort(itemVo.getSort());
        ApiTarget apiTarget = resolveApiTarget(itemVo.getApiToken());
        failureVo.setApiToken(apiTarget.apiVo.getToken());
        failureVo.setItemName(apiTarget.getItemName());
        failureVo.setApiName(apiTarget.apiVo.getName());
        failureVo.setApiRisk(apiTarget.annotation.risk().name());
        failureVo.setApiTimeout(itemVo.getApiTimeout());
        failureVo.setScriptTimeout(itemVo.getScriptTimeout());
        failureVo.setVerifyScript(itemVo.getVerifyScript());
        Snapshot requestSnapshot = buildSnapshot(itemVo.getRequestParamObj(), apiTarget.annotation.sensitiveParamPathList());
        failureVo.setRequestSnapshot(requestSnapshot.value);
        JSONArray truncatedFieldList = new JSONArray();
        if (requestSnapshot.truncated) {
            truncatedFieldList.add("requestSnapshot");
        }
        failureVo.setTruncatedFieldList(truncatedFieldList.toJSONString());
        failureVo.setStatus(SelfCheckRunItemStatus.TARGET_ERROR.name());
        failureVo.setCleanupStatus(SelfCheckCleanupStatus.NOT_REQUIRED.name());
        failureVo.setTraceId(UUID.randomUUID().toString());
        Date now = new Date();
        failureVo.setStartTime(now);
        failureVo.setEndTime(now);
        failureVo.setDurationMs(0L);
        JSONArray phaseList = new JSONArray();
        phaseList.add(buildErrorPhase("ORCHESTRATE", now, now, ex.getClass().getSimpleName(), ex.getMessage(), failureVo.getTraceId()));
        failureVo.setPhaseList(phaseList.toJSONString());
        selfCheckMapper.insertRunItem(failureVo);
    }

    /** 校验目标、超时和脚本配置并填充脚本诊断。 */
    private void fillAndValidateItem(SelfCheckScenarioItemVo itemVo) {
        if (itemVo.getIsActive() == null) {
            itemVo.setIsActive(1);
        }
        if (StringUtils.isBlank(itemVo.getApiToken())
                || StringUtils.isBlank(itemVo.getVerifyScript())) {
            throw new ApiRuntimeException("API标识和验真脚本不能为空");
        }
        validateStepConfig(itemVo);
        itemVo.setScriptTimeout(normalizeTimeout(itemVo.getScriptTimeout(), DEFAULT_SCRIPT_TIMEOUT, MAX_SCRIPT_TIMEOUT));
        itemVo.setApiTimeout(normalizeTimeout(itemVo.getApiTimeout(), DEFAULT_API_TIMEOUT, MAX_API_TIMEOUT));
        SelfCheckScriptResultVo validation = selfCheckScriptService.validate(itemVo.getVerifyScript());
        if (Boolean.TRUE.equals(validation.getValid())) {
            itemVo.setIsScriptValid(1);
        } else {
            itemVo.setIsScriptValid(0);
        }
        itemVo.setScriptDiagnosticList(JSON.toJSONString(validation.getDiagnosticList()));
    }

    /** 判断启用检查项中是否存在无效脚本。 */
    private boolean hasInvalidActiveItem(List<SelfCheckScenarioItemVo> itemList) {
        if (CollectionUtils.isEmpty(itemList)) {
            return true;
        }
        boolean hasActiveItem = false;
        for (SelfCheckScenarioItemVo itemVo : itemList) {
            if (Objects.equals(itemVo.getIsActive(), 1)) {
                hasActiveItem = true;
                if (!Objects.equals(itemVo.getIsScriptValid(), 1)) {
                    return true;
                }
            }
        }
        return !hasActiveItem;
    }

    /** 校验场景状态值。 */
    private void validateScenarioStatus(String status) {
        try {
            SelfCheckScenarioStatus.valueOf(status);
        } catch (Exception ex) {
            throw new ApiRuntimeException("不支持的自检场景状态：{0}", status);
        }
    }

    /** 将超时配置约束在平台允许范围内。 */
    private int normalizeTimeout(Integer timeout, int defaultTimeout, int maxTimeout) {
        if (timeout == null || timeout <= 0) {
            return defaultTimeout;
        }
        return Math.min(timeout, maxTimeout);
    }

    /** 获取准入注解声明的响应敏感路径。 */
    private String[] getSensitiveResultPathList(SelfCheckApi selfCheckApi) {
        if (selfCheckApi == null) {
            return new String[0];
        }
        return selfCheckApi.sensitiveResultPathList();
    }

    /** 判断任一候选文本是否包含查询关键字。 */
    private boolean matches(String keyword, String... values) {
        if (StringUtils.isBlank(keyword)) {
            return true;
        }
        String normalizedKeyword = keyword.toLowerCase(Locale.ROOT);
        for (String value : values) {
            if (value != null && value.toLowerCase(Locale.ROOT).contains(normalizedKeyword)) {
                return true;
            }
        }
        return false;
    }

    /** 将分页后的 API 元数据转换为前端分组选择器需要的结构。 */
    private JSONObject buildGroupedTargetResult(List<ApiTarget> targetList, int rowNum, int currentPage, int pageSize) {
        Map<String, JSONObject> groupMap = new LinkedHashMap<>();
        for (ApiTarget target : targetList) {
            ApiVo apiVo = target.apiVo;
            String moduleGroup = StringUtils.defaultIfBlank(apiVo.getModuleGroup(), apiVo.getModuleId());
            String moduleGroupName = StringUtils.defaultIfBlank(apiVo.getModuleGroupName(), moduleGroup);
            JSONObject group = groupMap.get(moduleGroup);
            if (group == null) {
                group = new JSONObject();
                group.put("moduleGroup", moduleGroup);
                group.put("moduleGroupName", moduleGroupName);
                group.put("apiList", new JSONArray());
                groupMap.put(moduleGroup, group);
            }
            JSONObject api = new JSONObject();
            api.put("token", apiVo.getToken());
            api.put("name", apiVo.getName());
            api.put("description", apiVo.getDescription());
            api.put("moduleId", apiVo.getModuleId());
            api.put("moduleGroup", moduleGroup);
            api.put("moduleGroupName", moduleGroupName);
            api.put("risk", target.annotation.risk().name());
            api.put("defaultScript", target.annotation.defaultScript());
            JSONObject help = target.component.help();
            JSONArray inputSchema = help.getJSONArray("input");
            if (inputSchema == null) {
                inputSchema = new JSONArray();
            }
            JSONArray outputSchema = help.getJSONArray("output");
            if (outputSchema == null) {
                outputSchema = new JSONArray();
            }
            if (StringUtils.isNotBlank(target.annotation.formConfig())) {
                try {
                    api.put("formConfig", loadFormConfig(target, inputSchema));
                } catch (Exception ex) {
                    // 独立配置损坏时保留 API 和 JSON 编辑能力，避免整个目标列表不可用。
                    logger.error("自检表单配置无效，目标：{}", apiVo.getToken(), ex);
                }
            }
            api.put("inputSchema", inputSchema);
            api.put("outputSchema", outputSchema);
            group.getJSONArray("apiList").add(api);
        }
        JSONObject result = new JSONObject();
        result.put("tbodyList", new ArrayList<>(groupMap.values()));
        result.put("rowNum", rowNum);
        result.put("currentPage", currentPage);
        result.put("pageSize", pageSize);
        if (rowNum == 0) {
            result.put("pageCount", 0);
        } else {
            result.put("pageCount", (rowNum + pageSize - 1) / pageSize);
        }
        return result;
    }

    /** 只读取目标类声明的模块资源。必填、枚举选项及字段描述复用当前语言的 API 元数据。 */
    private JSONObject loadFormConfig(ApiTarget target, JSONArray inputSchema) throws IOException {
        Class<?> type = AopUtils.getTargetClass(target.component);
        String path = target.annotation.formConfig();
        JSONObject config;
        try (InputStream stream = type.getResourceAsStream(path)) {
            if (stream == null) {
                throw new ApiRuntimeException("找不到自检表单资源 {0}", path);
            }
            config = JSON.parseObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        SelfCheckStepConfig.normalizePolling(config.getJSONObject("executionConfig"));
        Map<String, JSONObject> inputs = new HashMap<>();
        for (int i = 0; i < inputSchema.size(); i++) {
            JSONObject input = inputSchema.getJSONObject(i);
            inputs.put(input.getString("name"), input);
        }
        JSONArray fields = config.getJSONArray("fields");
        if (CollectionUtils.isEmpty(fields)) {
            throw new ApiRuntimeException("自检表单缺少字段配置");
        }
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = fields.getJSONObject(i);
            String name = field.getString("name");
            JSONObject input = inputs.remove(name);
            if (input == null) {
                throw new ApiRuntimeException("自检表单字段未声明或重复：{0}", name);
            }
            if (input.getBooleanValue("isRequired")) {
                field.put("required", true);
            }
            field.putIfAbsent("label", StringUtils.defaultIfBlank(input.getString("description"), name));
            if (!field.containsKey("url") && !field.containsKey("dynamicUrl")
                    && !field.containsKey("dataList") && input.containsKey("enumOptions")) {
                // 同一响应同时包含参数说明和表单，独立复制以免序列化成引用路径。
                field.put("dataList", JSON.parseArray(input.getString("enumOptions")));
            }
        }
        if (!inputs.isEmpty()) {
            throw new ApiRuntimeException("自检表单缺少接口参数：{0}", inputs.keySet());
        }
        return config;
    }

    /** 规范分页字段，限制用户传入的页大小。 */
    private int normalizePageValue(Integer value, int defaultValue, int maxValue) {
        if (value == null || value <= 0) {
            return defaultValue;
        }
        return Math.min(value, maxValue);
    }

    /** 记录具体被截断的执行证据字段，避免使用含义模糊的总开关。 */
    private void addTruncatedField(SelfCheckRunItemVo runItemVo, String field) {
        JSONArray fieldList = new JSONArray();
        if (StringUtils.isNotBlank(runItemVo.getTruncatedFieldList())) {
            fieldList = JSON.parseArray(runItemVo.getTruncatedFieldList());
        }
        if (!fieldList.contains(field)) {
            fieldList.add(field);
        }
        runItemVo.setTruncatedFieldList(fieldList.toJSONString());
    }

    /** 统计场景中本次实际参与执行的检查项。 */
    private int countActiveItem(List<SelfCheckScenarioItemVo> itemList) {
        int count = 0;
        if (CollectionUtils.isNotEmpty(itemList)) {
            for (SelfCheckScenarioItemVo itemVo : itemList) {
                if (Objects.equals(itemVo.getIsActive(), 1)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** 补充不持久化的 API 展示信息，API 下线时仍允许查看原 token。 */
    private void fillApiMetadata(SelfCheckScenarioItemVo itemVo) {
        try {
            ApiTarget target = resolveApiTarget(itemVo.getApiToken());
            itemVo.setApiName(target.apiVo.getName());
            itemVo.setApiRisk(target.annotation.risk().name());
        } catch (Exception ex) {
            itemVo.setApiName(itemVo.getApiToken());
        }
    }

    /** 对请求或响应深拷贝、脱敏并按字节上限截断。 */
    private Snapshot buildSnapshot(Object value, String[] sensitivePathList) {
        Object jsonValue = JSON.parse(JSON.toJSONString(value));
        redactSensitiveKeys(jsonValue);
        if (sensitivePathList != null) {
            for (String path : sensitivePathList) {
                redactPath(jsonValue, path);
            }
        }
        String text = JSON.toJSONString(jsonValue);
        if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_SNAPSHOT_BYTES) {
            return new Snapshot(text, false);
        }
        String truncatedText = limitText(text, MAX_SNAPSHOT_BYTES / 2);
        JSONObject wrapper = new JSONObject();
        wrapper.put("truncated", true);
        wrapper.put("content", truncatedText);
        return new Snapshot(wrapper.toJSONString(), true);
    }

    /** 递归遮蔽常见敏感字段。 */
    private void redactSensitiveKeys(Object value) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            for (String key : new ArrayList<>(object.keySet())) {
                boolean sensitive = DEFAULT_SENSITIVE_KEY_SET.stream().anyMatch(item -> item.equalsIgnoreCase(key));
                if (sensitive) {
                    object.put(key, "******");
                } else {
                    redactSensitiveKeys(object.get(key));
                }
            }
        } else if (value instanceof JSONArray) {
            for (Object item : (JSONArray) value) {
                redactSensitiveKeys(item);
            }
        }
    }

    /** 收集常见敏感字段原值供脚本日志二次脱敏。 */
    private void collectSensitiveValues(Object value, List<String> sensitiveValueList) {
        Object jsonValue = JSON.toJSON(value);
        if (jsonValue instanceof JSONObject) {
            JSONObject object = (JSONObject) jsonValue;
            for (String key : object.keySet()) {
                Object child = object.get(key);
                boolean sensitive = DEFAULT_SENSITIVE_KEY_SET.stream().anyMatch(item -> item.equalsIgnoreCase(key));
                if (sensitive && child != null) {
                    sensitiveValueList.add(String.valueOf(child));
                } else {
                    collectSensitiveValues(child, sensitiveValueList);
                }
            }
        } else if (jsonValue instanceof JSONArray) {
            for (Object item : (JSONArray) jsonValue) {
                collectSensitiveValues(item, sensitiveValueList);
            }
        }
    }

    /** 按准入注解路径收集敏感值。 */
    private void collectPathValues(Object value, String[] pathList, List<String> sensitiveValueList) {
        Object jsonValue = JSON.toJSON(value);
        if (!(jsonValue instanceof JSONObject) || pathList == null) {
            return;
        }
        for (String path : pathList) {
            Object pathValue = getPathValue((JSONObject) jsonValue, path);
            if (pathValue != null) {
                sensitiveValueList.add(String.valueOf(pathValue));
            }
        }
    }

    /** 读取点号分隔 JSON 路径的值。 */
    private Object getPathValue(JSONObject value, String path) {
        if (StringUtils.isBlank(path)) {
            return null;
        }
        String normalized = path;
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        }
        Object current = value;
        String[] parts = normalized.split("\\.");
        for (String part : parts) {
            if (!(current instanceof JSONObject)) {
                return null;
            }
            current = ((JSONObject) current).get(part);
        }
        return current;
    }

    /** 遮蔽点号分隔 JSON 路径对应的值。 */
    private void redactPath(Object value, String path) {
        if (!(value instanceof JSONObject) || StringUtils.isBlank(path)) {
            return;
        }
        String normalized = path;
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        }
        String[] parts = normalized.split("\\.");
        JSONObject current = (JSONObject) value;
        for (int i = 0; i < parts.length - 1; i++) {
            Object child = current.get(parts[i]);
            if (!(child instanceof JSONObject)) {
                return;
            }
            current = (JSONObject) child;
        }
        if (parts.length > 0 && current.containsKey(parts[parts.length - 1])) {
            current.put(parts[parts.length - 1], "******");
        }
    }

    /** 限制持久化错误文本长度。 */
    private String limitText(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "...[已截断]";
    }

    private static class ApiTarget {
        private final ApiVo apiVo;
        private final IApiComponent component;
        private final SelfCheckApi annotation;

        /** 兼容原检查项名称和执行快照的 100 字符限制，完整名称由 apiName 展示。 */
        private String getItemName() {
            return StringUtils.left(StringUtils.defaultIfBlank(apiVo.getName(), apiVo.getToken()), 100);
        }

        private ApiTarget(ApiVo apiVo, IApiComponent component, SelfCheckApi annotation) {
            this.apiVo = apiVo;
            this.component = component;
            this.annotation = annotation;
        }
    }

    private static class TargetExecution {
        private final Object response;
        private final Date startTime;
        private final Date endTime;
        private final SelfCheckApi selfCheckApi;

        private TargetExecution(Object response, Date startTime, Date endTime, SelfCheckApi selfCheckApi) {
            this.response = response;
            this.startTime = startTime;
            this.endTime = endTime;
            this.selfCheckApi = selfCheckApi;
        }
    }

    private static class Snapshot {
        private final String value;
        private final boolean truncated;

        private Snapshot(String value, boolean truncated) {
            this.value = value;
            this.truncated = truncated;
        }
    }
}
