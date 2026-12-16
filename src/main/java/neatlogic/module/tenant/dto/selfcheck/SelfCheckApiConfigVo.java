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
package neatlogic.module.tenant.dto.selfcheck;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.annotation.JSONField;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;

/** 按租户保存的接口自检配置。 */
public class SelfCheckApiConfigVo {
    public static final String DEFAULT = "DEFAULT";
    public static final String CUSTOM = "CUSTOM";
    private String configMode;
    private Boolean statusOnly;
    private String token;
    private String handler;
    private Integer version;
    private Integer isActive;
    private SelfCheckRisk risk;
    private String defaultScript;
    private String stopPollingField;
    private JSONObject formConfig;
    private JSONObject executionConfig;
    private String[] reservedVariables;
    private String[] sensitiveParamPathList;
    private String[] sensitiveResultPathList;

    /** 读取配置来源。 */
    public String getConfigMode() {
        return configMode;
    }

    /** 设置配置来源。 */
    public void setConfigMode(String configMode) {
        this.configMode = configMode;
    }

    /** 仅切换状态时必须忽略客户端的配置内容。 */
    public Boolean getStatusOnly() {
        return statusOnly;
    }

    /** 标记本次请求仅切换状态。 */
    public void setStatusOnly(Boolean statusOnly) {
        this.statusOnly = statusOnly;
    }

    /** 获取接口标识。 */
    public String getToken() {
        return token;
    }

    /** 设置接口标识。 */
    public void setToken(String value) {
        token = value;
    }

    /** 获取接口处理器。 */
    public String getHandler() {
        return handler;
    }

    /** 设置接口处理器。 */
    public void setHandler(String value) {
        handler = value;
    }

    /** 获取配置版本。 */
    public Integer getVersion() {
        return version;
    }

    /** 设置配置版本。 */
    public void setVersion(Integer value) {
        version = value;
    }

    /** 获取启用状态。 */
    public Integer getIsActive() {
        return isActive;
    }

    /** 设置启用状态。 */
    public void setIsActive(Integer value) {
        isActive = value;
    }

    /** 获取风险类型。 */
    public SelfCheckRisk getRisk() {
        return risk;
    }

    /** 设置风险类型。 */
    public void setRisk(SelfCheckRisk value) {
        risk = value;
    }

    /** 获取默认验真脚本。 */
    public String getDefaultScript() {
        return defaultScript;
    }

    /** 设置默认验真脚本。 */
    public void setDefaultScript(String value) {
        defaultScript = value;
    }

    /** 获取停止轮询字段。 */
    public String getStopPollingField() {
        return stopPollingField;
    }

    /** 设置停止轮询字段。 */
    public void setStopPollingField(String value) {
        stopPollingField = value;
    }

    /** 获取请求表单。 */
    public JSONObject getFormConfig() {
        return formConfig;
    }

    /** 设置请求表单。 */
    public void setFormConfig(JSONObject value) {
        formConfig = value;
    }

    /** 序列化请求表单。 */
    @JSONField(serialize = false, deserialize = false)
    public String getFormConfigStr() {
        if (formConfig == null) {
            return null;
        }
        return JSON.toJSONString(formConfig);
    }

    /** 从数据库恢复请求表单。 */
    @JSONField(serialize = false, deserialize = false)
    public void setFormConfigStr(String value) {
        formConfig = JSON.parseObject(value, JSONObject.class);
    }

    /** 获取执行策略。 */
    public JSONObject getExecutionConfig() {
        return executionConfig;
    }

    /** 设置执行策略。 */
    public void setExecutionConfig(JSONObject value) {
        executionConfig = value;
    }

    /** 序列化执行策略。 */
    @JSONField(serialize = false, deserialize = false)
    public String getExecutionConfigStr() {
        if (executionConfig == null) {
            return null;
        }
        return JSON.toJSONString(executionConfig);
    }

    /** 从数据库恢复执行策略。 */
    @JSONField(serialize = false, deserialize = false)
    public void setExecutionConfigStr(String value) {
        executionConfig = JSON.parseObject(value, JSONObject.class);
    }

    /** 获取保留变量。 */
    public String[] getReservedVariables() {
        if (reservedVariables == null) {
            return new String[0];
        }
        return reservedVariables;
    }

    /** 设置保留变量。 */
    public void setReservedVariables(String[] value) {
        reservedVariables = value;
    }

    /** 序列化保留变量。 */
    @JSONField(serialize = false, deserialize = false)
    public String getReservedVariablesStr() {
        if (reservedVariables == null) {
            return null;
        }
        return JSON.toJSONString(reservedVariables);
    }

    /** 从数据库恢复保留变量。 */
    @JSONField(serialize = false, deserialize = false)
    public void setReservedVariablesStr(String value) {
        reservedVariables = JSON.parseObject(value, String[].class);
    }

    /** 获取请求脱敏路径。 */
    public String[] getSensitiveParamPathList() {
        if (sensitiveParamPathList == null) {
            return new String[0];
        }
        return sensitiveParamPathList;
    }

    /** 设置请求脱敏路径。 */
    public void setSensitiveParamPathList(String[] value) {
        sensitiveParamPathList = value;
    }

    /** 序列化请求脱敏路径。 */
    @JSONField(serialize = false, deserialize = false)
    public String getSensitiveParamPathListStr() {
        if (sensitiveParamPathList == null) {
            return null;
        }
        return JSON.toJSONString(sensitiveParamPathList);
    }

    /** 从数据库恢复请求脱敏路径。 */
    @JSONField(serialize = false, deserialize = false)
    public void setSensitiveParamPathListStr(String value) {
        sensitiveParamPathList = JSON.parseObject(value, String[].class);
    }

    /** 获取响应脱敏路径。 */
    public String[] getSensitiveResultPathList() {
        if (sensitiveResultPathList == null) {
            return new String[0];
        }
        return sensitiveResultPathList;
    }

    /** 设置响应脱敏路径。 */
    public void setSensitiveResultPathList(String[] value) {
        sensitiveResultPathList = value;
    }

    /** 序列化响应脱敏路径。 */
    @JSONField(serialize = false, deserialize = false)
    public String getSensitiveResultPathListStr() {
        if (sensitiveResultPathList == null) {
            return null;
        }
        return JSON.toJSONString(sensitiveResultPathList);
    }

    /** 从数据库恢复响应脱敏路径。 */
    @JSONField(serialize = false, deserialize = false)
    public void setSensitiveResultPathListStr(String value) {
        sensitiveResultPathList = JSON.parseObject(value, String[].class);
    }
}
