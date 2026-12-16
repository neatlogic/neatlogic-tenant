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
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.IApiComponent;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentFactory;
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.framework.restful.enums.ApiType;
import neatlogic.framework.selfcheck.annotation.SelfCheckApi;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;
import neatlogic.framework.selfcheck.core.ISelfCheckCleanupApi;
import neatlogic.framework.selfcheck.dto.SelfCheckScriptResultVo;
import neatlogic.framework.selfcheck.service.SelfCheckScriptService;
import neatlogic.module.tenant.dao.mapper.SelfCheckApiConfigMapper;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioVo;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo.CUSTOM;
import static neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo.DEFAULT;

/** 统一解析租户配置与出厂定义，按调用重新校验目标。 */
@Service
public class SelfCheckApiConfigServiceImpl implements SelfCheckApiConfigService {
    private static final Logger logger = LoggerFactory.getLogger(SelfCheckApiConfigServiceImpl.class);
    private static final String CONFLICT = "自检配置或接口实现已变更，请重新打开配置";
    private static final Set<String> CONTROLS = new HashSet<>(Arrays.asList(
            "text", "textarea", "number", "select", "radio", "checkbox", "switch"));

    @Resource
    private SelfCheckApiConfigMapper mapper;
    @Resource
    private SelfCheckScriptService scriptService;

    /** 仅接受系统注册、当前租户可用且无需路径参数的私有对象接口。 */
    @Override
    public String disabledReason(ApiVo api, ApiVo status) {
        if (api == null || !Boolean.TRUE.equals(api.getIsPrivate()) || !ApiType.OBJECT.getValue().equals(api.getType())) {
            return "仅支持已注册的私有对象型接口";
        }
        if (CollectionUtils.isNotEmpty(api.getPathVariableList())) {
            return "不支持路径变量接口";
        }
        String token = api.getToken();
        if (token.startsWith("apimanage/") || (token.startsWith("selfcheck/") && !token.startsWith("selfcheck/probe/"))) {
            return "接口管理及自检管理接口不能作为自检目标";
        }
        if (status == null) {
            status = api;
        }
        if (!Objects.equals(status.getIsActive(), 1) || (status.getExpire() != null && !status.getExpire().after(new Date()))) {
            return "接口未激活或已过期";
        }
        if (!PrivateApiComponentFactory.getComponentMap().containsKey(api.getHandler())) {
            return "接口处理器未加载";
        }
        return null;
    }

    /** 按租户过滤模块，避免直接使用全局注册表。 */
    private List<ApiVo> activeApis() {
        try {
            return PrivateApiComponentFactory.getTenantActiveApiList();
        } catch (CloneNotSupportedException ex) {
            throw new ApiRuntimeException(ex);
        }
    }

    /** 仅精确匹配当前租户激活模块中的接口，不解析正则路由。 */
    private SelfCheckApiTarget lookup(String token, boolean checkStatus) {
        ApiVo api = PrivateApiComponentFactory.getApiMap().get(token);
        if (api == null || !token.equals(api.getToken()) || TenantContext.get().getActiveModuleList().stream()
                .noneMatch(module -> module.getId().equals(api.getModuleId()))) {
            throw new ApiRuntimeException("自检接口不存在或模块未激活：{0}", token);
        }
        ApiVo status = null;
        if (checkStatus) {
            status = mapper.getApiStatus(token);
        }
        String reason = disabledReason(api, status);
        if (reason != null) {
            throw new ApiRuntimeException(reason);
        }
        try {
            return new SelfCheckApiTarget(PrivateApiComponentFactory.getApiByToken(token),
                    PrivateApiComponentFactory.getComponentMap().get(api.getHandler()), null);
        } catch (CloneNotSupportedException ex) {
            throw new ApiRuntimeException(ex);
        }
    }

    /** 从实际业务类读取出厂约束，兼容 Spring 代理。 */
    private SelfCheckApi annotation(IApiComponent component) {
        if (component == null) {
            return null;
        }
        return AopUtils.getTargetClass(component).getAnnotation(SelfCheckApi.class);
    }

    /** 批量获取当前租户的全部记录，停用状态也必须覆盖注解。 */
    @Override
    public Map<String, SelfCheckApiConfigVo> listConfigMap() {
        return indexConfigs(mapper.listSummaries());
    }

    /** 以规范化标识索引配置，供接口列表和自检目标解析复用。 */
    private Map<String, SelfCheckApiConfigVo> indexConfigs(List<SelfCheckApiConfigVo> rows) {
        Map<String, SelfCheckApiConfigVo> configs = new HashMap<>();
        for (SelfCheckApiConfigVo config : rows) {
            configs.put(config.getToken(), config);
        }
        return configs;
    }

    /** 自定义配置与注解独立存在，出厂模式需仍有注解。 */
    @Override
    public String getMode(ApiVo api, SelfCheckApiConfigVo config) {
        if (api == null) {
            return null;
        }
        if (config != null && CUSTOM.equals(config.getConfigMode())) {
            return CUSTOM;
        }
        if ((config == null || DEFAULT.equals(config.getConfigMode()))
                && annotation(PrivateApiComponentFactory.getComponentMap().get(api.getHandler())) != null) {
            return DEFAULT;
        }
        return null;
    }

    /** 处理器变更后禁止复用旧授权，清理模式只能由已有清理实现提供。 */
    @Override
    public boolean isEnabled(ApiVo api, SelfCheckApiConfigVo config) {
        if (api == null || (config != null && (!Objects.equals(config.getIsActive(), 1)
                || !api.getToken().equals(config.getToken()) || !api.getHandler().equals(config.getHandler())))) {
            return false;
        }
        IApiComponent component = PrivateApiComponentFactory.getComponentMap().get(api.getHandler());
        SelfCheckApi defaults = annotation(component);
        SelfCheckRisk risk;
        if (config != null && CUSTOM.equals(config.getConfigMode())) {
            risk = config.getRisk();
            if (defaults != null) {
                risk = defaults.risk();
            }
        } else if (defaults != null && (config == null || DEFAULT.equals(config.getConfigMode()))) {
            risk = defaults.risk();
        } else {
            return false;
        }
        return component != null && risk != null && (risk != SelfCheckRisk.SELF_CLEANING || component instanceof ISelfCheckCleanupApi);
    }

    /** 出厂模式只持久化启停、来源和并发控制信息，后续升级仍读取最新注解。 */
    private SelfCheckApiConfigVo defaultRow(ApiVo api, Integer active, Integer version) {
        SelfCheckApiConfigVo config = new SelfCheckApiConfigVo();
        config.setToken(api.getToken());
        config.setHandler(api.getHandler());
        config.setIsActive(active);
        config.setVersion(version);
        config.setConfigMode(DEFAULT);
        return config;
    }

    /** 读取模块自带的表单，独立提取执行策略，资源异常时退回 JSON 编辑。 */
    private SelfCheckApiConfigVo defaults(ApiVo api, IApiComponent component, SelfCheckApi source) {
        SelfCheckApiConfigVo config = defaultRow(api, 1, 0);
        config.setDefaultScript(source.defaultScript());
        config.setStopPollingField(source.stopPollingField());
        applyConstraints(config, source);
        if (StringUtils.isNotBlank(source.formConfig())) {
            try (InputStream stream = AopUtils.getTargetClass(component).getResourceAsStream(source.formConfig())) {
                if (stream == null) {
                    throw new ApiRuntimeException("找不到自检表单资源 {0}", source.formConfig());
                }
                JSONObject form = JSON.parseObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                JSONObject execution = form.getJSONObject("executionConfig");
                SelfCheckStepConfig.normalizePolling(execution);
                form.remove("executionConfig");
                config.setExecutionConfig(execution);
                if (!form.isEmpty()) {
                    config.setFormConfig(form);
                }
            } catch (Exception ex) {
                logger.warn("读取自检表单失败，目标：{}", api.getToken(), ex);
            }
        }
        return config;
    }

    /** 自定义配置整份覆盖，仅保留代码声明的安全限制。 */
    void applyConstraints(SelfCheckApiConfigVo config, SelfCheckApi source) {
        if (source != null) {
            config.setRisk(source.risk());
            if (StringUtils.isNotBlank(source.stopPollingField())) {
                config.setStopPollingField(source.stopPollingField());
            }
            config.setReservedVariables(union(source.reservedVariables(), config.getReservedVariables()));
            config.setSensitiveParamPathList(union(source.sensitiveParamPathList(), config.getSensitiveParamPathList()));
            config.setSensitiveResultPathList(union(source.sensitiveResultPathList(), config.getSensitiveResultPathList()));
        }
    }

    /** 出厂约束优先并按声明顺序去重。 */
    private String[] union(String[] defaults, String[] custom) {
        Set<String> values = new LinkedHashSet<>(Arrays.asList(defaults));
        Collections.addAll(values, custom);
        return values.toArray(new String[0]);
    }

    /** 仅读取本次请求内的配置，避免跨租户复用或污染注册对象。 */
    private SelfCheckApiTarget effective(ApiVo api, SelfCheckApiConfigVo config) {
        IApiComponent component = PrivateApiComponentFactory.getComponentMap().get(api.getHandler());
        SelfCheckApi source = annotation(component);
        if (config != null && CUSTOM.equals(config.getConfigMode())) {
            applyConstraints(config, source);
        } else {
            SelfCheckApiConfigVo current = defaults(api, component, source);
            if (config != null) {
                current.setVersion(config.getVersion());
            }
            config = current;
        }
        return new SelfCheckApiTarget(api, component, config);
    }

    /** 每次调用前重新检查准入。 */
    @Override
    public SelfCheckApiTarget resolve(String token) {
        ApiVo api = lookup(token, true).apiVo;
        SelfCheckApiConfigVo config = mapper.getConfig(token);
        if (!isEnabled(api, config)) {
            throw new ApiRuntimeException("接口未启用自检或实现已变更：{0}", token);
        }
        return effective(api, config);
    }

    /** 一次读取配置及停用接口，不对每个出厂目标单独查询。 */
    @Override
    public List<SelfCheckApiTarget> listTargets() {
        Map<String, SelfCheckApiConfigVo> configs = indexConfigs(mapper.listConfigs());
        Set<String> inactive = new HashSet<>(mapper.listInactiveTokens());
        List<SelfCheckApiTarget> result = new ArrayList<>();
        for (ApiVo api : activeApis()) {
            SelfCheckApiConfigVo config = configs.get(api.getToken());
            if (!inactive.contains(api.getToken()) && isEnabled(api, config) && disabledReason(api, null) == null) {
                result.add(effective(api, config));
            }
        }
        return result;
    }

    /** 仅向管理员返回场景名称和标识，不暴露场景参数或脚本。 */
    @Override
    public JSONObject get(String token) {
        SelfCheckApiTarget target = lookup(token, true);
        ApiVo api = target.apiVo;
        SelfCheckApiConfigVo config = mapper.getConfig(token);
        SelfCheckApi source = annotation(target.component);
        JSONObject result = new JSONObject();
        result.put("token", token);
        result.put("version", 0);
        result.put("isActive", 0);
        result.put("hasDefaultConfig", source != null);
        String mode = getMode(api, config);
        result.put("configMode", StringUtils.defaultIfBlank(mode, CUSTOM));
        if (source != null) {
            result.put("defaultConfig", defaults(api, target.component, source));
        }
        if (config != null) {
            result.put("version", config.getVersion());
            if (CUSTOM.equals(mode)) {
                applyConstraints(config, source);
                result.put("customConfig", config);
            }
        }
        if (isEnabled(api, config)) {
            result.put("isActive", 1);
        }
        result.put("handlerChanged", config != null && !api.getHandler().equals(config.getHandler()));
        result.put("handler", target.apiVo.getHandler());
        result.put("supportCleanup", target.component instanceof ISelfCheckCleanupApi);
        JSONObject help = target.component.help();
        result.put("inputSchema", schema(help, "input"));
        result.put("outputSchema", schema(help, "output"));
        JSONArray scenarios = new JSONArray();
        for (SelfCheckScenarioVo scenario : mapper.listScenarios(token)) {
            JSONObject item = new JSONObject();
            item.put("id", scenario.getId());
            item.put("name", scenario.getName());
            scenarios.add(item);
        }
        result.put("scenarioList", scenarios);
        return result;
    }

    /** 无参数接口使用空数组。 */
    private JSONArray schema(JSONObject help, String key) {
        JSONArray schema = help.getJSONArray(key);
        if (schema == null) {
            return new JSONArray();
        }
        return schema;
    }

    /** 仅使用服务端数据决定启停和恢复操作的实际内容。 */
    private SelfCheckApiTarget prepare(SelfCheckApiConfigVo request) {
        SelfCheckApiTarget target = lookup(request.getToken(), true);
        ApiVo api = target.apiVo;
        if (!api.getHandler().equals(request.getHandler())) {
            throw new ApiRuntimeException(CONFLICT);
        }
        SelfCheckApiConfigVo config = request;
        if (Boolean.TRUE.equals(request.getStatusOnly())) {
            config = mapper.getConfig(api.getToken());
            if (config == null) {
                config = defaultRow(api, request.getIsActive(), 0);
            }
            if (!api.getHandler().equals(config.getHandler()) || !Objects.equals(config.getVersion(), request.getVersion())) {
                throw new ApiRuntimeException(CONFLICT);
            }
            config.setIsActive(request.getIsActive());
        }
        SelfCheckApi source = annotation(target.component);
        if (DEFAULT.equals(config.getConfigMode())) {
            if (source == null) {
                throw new ApiRuntimeException("该接口没有出厂自检配置");
            }
            config = defaults(api, target.component, source);
            config.setVersion(request.getVersion());
            config.setIsActive(request.getIsActive());
        } else if (CUSTOM.equals(config.getConfigMode())) {
            if (config.getRisk() == null) {
                throw new ApiRuntimeException("请选择自检执行方式");
            }
            if (!Boolean.TRUE.equals(request.getStatusOnly()) && source != null && config.getRisk() != source.risk()) {
                throw new ApiRuntimeException("不可修改出厂自检执行方式");
            }
            applyConstraints(config, source);
        } else {
            throw new ApiRuntimeException("请选择自检配置来源");
        }
        return new SelfCheckApiTarget(api, target.component, config);
    }

    /** 预览与保存共用同一份校验逻辑。 */
    @Override
    public JSONObject validate(SelfCheckApiConfigVo config) {
        return validateTarget(prepare(config));
    }

    /** 校验清理能力、轮询策略和脚本。 */
    private JSONObject validateTarget(SelfCheckApiTarget target) {
        SelfCheckApiConfigVo config = target.config;
        if (config.getRisk() == SelfCheckRisk.SELF_CLEANING && !(target.component instanceof ISelfCheckCleanupApi)) {
            throw new ApiRuntimeException("该接口未实现自检清理契约");
        }
        SelfCheckStepConfig step = new SelfCheckStepConfig(config.getExecutionConfig(), config.getRisk());
        validateScript(config.getDefaultScript());
        validateScript(step.conditionScript);
        String stop = StringUtils.trimToNull(config.getStopPollingField());
        config.setStopPollingField(stop);
        if (stop != null && !stop.matches("[a-zA-Z0-9_-]+")) {
            throw new ApiRuntimeException("停止轮询字段应为顶层字段名");
        }
        validateList(config.getReservedVariables(), "[a-zA-Z_][a-zA-Z0-9_]{0,63}");
        String path = "(\\$\\.)?[a-zA-Z0-9_-]+(\\.[a-zA-Z0-9_-]+)*";
        validateList(config.getSensitiveParamPathList(), path);
        validateList(config.getSensitiveResultPathList(), path);
        JSONObject result = new JSONObject();
        result.put("formConfig", buildFormConfig(target, schema(target.component.help(), "input"), true));
        result.put("executionConfig", config.getExecutionConfig());
        return result;
    }

    /** 防止脱敏路径和保留变量中出现不支持的语法。 */
    private void validateList(String[] values, String pattern) {
        Set<String> seen = new HashSet<>();
        for (String value : values) {
            if (value == null || !value.matches(pattern) || !seen.add(value)) {
                throw new ApiRuntimeException("变量名或脱敏路径格式错误或重复：{0}", value);
            }
        }
    }

    /** 只编译，不调用目标。 */
    private void validateScript(String script) {
        if (StringUtils.isNotBlank(script)) {
            SelfCheckScriptResultVo result = scriptService.validate(script);
            if (!Boolean.TRUE.equals(result.getValid())) {
                throw new ApiRuntimeException("脚本校验失败：{0}", result.getMessage());
            }
        }
    }

    /** 新增时依赖唯一键避免覆盖，已有配置通过版本号并发控制。 */
    @Override
    @Transactional
    public void save(SelfCheckApiConfigVo request) {
        SelfCheckApiTarget target = prepare(request);
        SelfCheckApiConfigVo config = target.config;
        boolean statusOnly = Boolean.TRUE.equals(request.getStatusOnly());
        // 配置损坏时仍允许管理员单独停用。
        if (!statusOnly || Objects.equals(config.getIsActive(), 1)) {
            validateTarget(target);
        }
        String user = UserContext.get().getUserUuid();
        if (statusOnly && !Objects.equals(config.getVersion(), 0)) {
            if (mapper.updateStatus(config, user) != 1) {
                throw new ApiRuntimeException(CONFLICT);
            }
            return;
        }
        if (DEFAULT.equals(config.getConfigMode())) {
            SelfCheckApiConfigVo row = defaultRow(target.apiVo, config.getIsActive(), config.getVersion());
            row.setRisk(config.getRisk());
            config = row;
        }
        if (Objects.equals(config.getVersion(), 0)) {
            try {
                mapper.insertConfig(config, user);
            } catch (DuplicateKeyException ex) {
                throw new ApiRuntimeException(CONFLICT);
            }
        } else if (mapper.updateConfig(config, user) != 1) {
            throw new ApiRuntimeException(CONFLICT);
        }
    }

    /** 基于副本补充当前语言字段说明、必填及枚举，避免将展示元数据固化到数据库。 */
    @Override
    public JSONObject buildFormConfig(SelfCheckApiTarget target, JSONArray inputSchema) {
        return buildFormConfig(target, inputSchema, false);
    }

    /** 保存时额外核实数据源状态，目标列表避免逐个访问数据库。 */
    private JSONObject buildFormConfig(SelfCheckApiTarget target, JSONArray inputSchema, boolean checkStatus) {
        if (target.config.getFormConfig() == null) {
            return null;
        }
        JSONObject form = JSON.parseObject(target.config.getFormConfig().toJSONString());
        if (form.size() != 1 || !(form.get("fields") instanceof JSONArray) || form.getJSONArray("fields").isEmpty()) {
            throw new ApiRuntimeException("自检表单应仅包含非空 fields 数组");
        }
        Map<String, JSONObject> inputs = new HashMap<>();
        for (int i = 0; i < inputSchema.size(); i++) {
            JSONObject input = inputSchema.getJSONObject(i);
            inputs.put(input.getString("name"), input);
        }
        Set<String> names = new HashSet<>(inputs.keySet());
        for (Object entry : form.getJSONArray("fields")) {
            if (!(entry instanceof JSONObject)) {
                throw new ApiRuntimeException("表单字段应为对象");
            }
            JSONObject field = (JSONObject) entry;
            String name = field.getString("name");
            JSONObject input = inputs.remove(name);
            if (input == null || !CONTROLS.contains(field.getString("type"))) {
                throw new ApiRuntimeException("自检字段未声明、重复或控件类型无效：{0}", name);
            }
            validateOptions(field, names, checkStatus);
            if (input.getBooleanValue("isRequired")) {
                field.put("required", true);
            }
            field.putIfAbsent("label", StringUtils.defaultIfBlank(input.getString("description"), name));
            if (!field.containsKey("url") && !field.containsKey("dynamicUrl")
                    && !field.containsKey("dataList") && input.containsKey("enumOptions")) {
                field.put("dataList", JSON.parseArray(input.getString("enumOptions")));
            }
        }
        if (!inputs.isEmpty()) {
            throw new ApiRuntimeException("自检表单缺少接口参数：{0}", inputs.keySet());
        }
        return form;
    }

    /** 仅允许已注册的站内查询接口，前端取数仍需经过接口自身鉴权。 */
    private void validateOptions(JSONObject field, Set<String> names, boolean checkStatus) {
        int count = 0;
        for (String key : Arrays.asList("url", "dynamicUrl", "dataList")) {
            if (field.containsKey(key)) {
                count++;
            }
        }
        if (count > 1 || (field.containsKey("dataList") && !(field.get("dataList") instanceof JSONArray))) {
            throw new ApiRuntimeException("表单选项来源配置错误");
        }
        for (String key : Arrays.asList("url", "dynamicUrl")) {
            if (!field.containsKey(key)) {
                continue;
            }
            String url = field.getString(key);
            if (url == null || !url.matches("/api/rest/[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*")) {
                throw new ApiRuntimeException("表单选项仅支持站内接口");
            }
            SelfCheckApiTarget source = lookup(url.substring("/api/rest/".length()), checkStatus);
            OperationType operation = AopUtils.getTargetClass(source.component).getAnnotation(OperationType.class);
            if (operation == null || operation.type() != OperationTypeEnum.SEARCH) {
                throw new ApiRuntimeException("表单选项仅支持查询接口");
            }
        }
        JSONObject dependencies = field.getJSONObject("paramFields");
        if (dependencies != null) {
            for (Object name : dependencies.values()) {
                if (!names.contains(name) || name.equals(field.getString("name"))) {
                    throw new ApiRuntimeException("表单联动字段无效：{0}", name);
                }
            }
        }
        JSONObject previous = field.getJSONObject("previousParams");
        if (previous != null) {
            for (String key : previous.keySet()) {
                JSONObject source = previous.getJSONObject(key);
                if (source == null || StringUtils.isAnyBlank(source.getString("apiToken"), source.getString("field"))) {
                    throw new ApiRuntimeException("前序步骤参数来源无效：{0}", key);
                }
            }
        }
    }
}
