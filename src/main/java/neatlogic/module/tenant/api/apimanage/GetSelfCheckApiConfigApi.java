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
import neatlogic.module.tenant.service.selfcheck.SelfCheckApiConfigService;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

@Service
@AuthAction(action = INTERFACE_MODIFY.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class GetSelfCheckApiConfigApi extends PrivateApiComponentBase {
    @Resource
    private SelfCheckApiConfigService configService;

    /** 返回接口标识。 */
    @Override
    public String getToken() {
        return "apimanage/selfcheck/get";
    }

    /** 返回接口名称。 */
    @Override
    public String getName() {
        return "获取接口自检配置";
    }

    /** 获取当前租户的接口自检配置。 */
    @Input({
            @Param(name = "token", type = ApiParamType.STRING, maxLength = 255, isRequired = true, desc = "接口标识")
    })
    @Description(desc = "获取当前租户的接口自检配置")
    @Override
    public Object myDoService(JSONObject params) {
        return configService.get(params.getString("token"));
    }
}
