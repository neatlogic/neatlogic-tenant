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

import neatlogic.framework.restful.core.IApiComponent;
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import org.apache.commons.lang3.StringUtils;

/** 将已核对的处理器与当前租户配置绑定，供本次执行使用。 */
public final class SelfCheckApiTarget {
    final ApiVo apiVo;
    final IApiComponent component;
    final SelfCheckApiConfigVo config;

    /** 保存当前解析结果。 */
    SelfCheckApiTarget(ApiVo apiVo, IApiComponent component, SelfCheckApiConfigVo config) {
        this.apiVo = apiVo;
        this.component = component;
        this.config = config;
    }

    /** 获取检查项展示名称。 */
    String getItemName() {
        return StringUtils.left(StringUtils.defaultIfBlank(apiVo.getName(), apiVo.getToken()), 100);
    }

    /** 获取用于接口列表筛选的标识。 */
    public String getToken() {
        return apiVo.getToken();
    }
}
