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

package neatlogic.module.tenant.api.apimanage;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.INTERFACE_MODIFY;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.restful.annotation.Description;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import neatlogic.module.tenant.service.selfcheck.SelfCheckApiConfigService;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

@Service
@AuthAction(action = INTERFACE_MODIFY.class)
@OperationType(type = OperationTypeEnum.OPERATE)
public class SaveSelfCheckApiConfigApi extends PrivateApiComponentBase {
    @Resource
    private SelfCheckApiConfigService configService;

    /** 返回接口标识。 */
    @Override
    public String getToken() {
        return "apimanage/selfcheck/save";
    }

    /** 返回接口名称。 */
    @Override
    public String getName() {
        return "保存接口自检配置";
    }

    /** 保存当前租户的接口自检配置。 */
    @Input({
            @Param(name = "token", type = ApiParamType.STRING, maxLength = 255, isRequired = true, desc = "接口标识"),
            @Param(name = "handler", type = ApiParamType.STRING, maxLength = 512, isRequired = true, desc = "接口处理器"),
            @Param(name = "version", type = ApiParamType.INTEGER, isRequired = true, desc = "配置版本"),
            @Param(name = "isActive", type = ApiParamType.INTEGER, rule = "0,1", isRequired = true, desc = "是否启用自检"),
            @Param(name = "configMode", type = ApiParamType.ENUM, rule = "DEFAULT,CUSTOM", isRequired = true, desc = "配置来源"),
            @Param(name = "statusOnly", type = ApiParamType.BOOLEAN, desc = "仅切换启用状态"),
            @Param(name = "risk", type = ApiParamType.ENUM, rule = "READ_ONLY,SELF_CLEANING,EXTERNAL_EFFECT", desc = "执行影响"),
            @Param(name = "defaultScript", type = ApiParamType.STRING, maxLength = 65536, desc = "默认验真脚本"),
            @Param(name = "formConfig", type = ApiParamType.JSONOBJECT, desc = "请求表单"),
            @Param(name = "executionConfig", type = ApiParamType.JSONOBJECT, desc = "默认执行策略"),
            @Param(name = "stopPollingField", type = ApiParamType.STRING, maxLength = 255, desc = "停止轮询字段"),
            @Param(name = "reservedVariables", type = ApiParamType.JSONARRAY, desc = "保留变量"),
            @Param(name = "sensitiveParamPathList", type = ApiParamType.JSONARRAY, desc = "请求脱敏路径"),
            @Param(name = "sensitiveResultPathList", type = ApiParamType.JSONARRAY, desc = "响应脱敏路径")
    })
    @Description(desc = "保存当前租户的接口自检配置")
    @Override
    public Object myDoService(JSONObject params) {
        configService.save(params.toJavaObject(SelfCheckApiConfigVo.class));
        return null;
    }
}
