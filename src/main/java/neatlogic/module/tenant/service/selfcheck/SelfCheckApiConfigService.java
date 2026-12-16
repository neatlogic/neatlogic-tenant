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
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import java.util.List;
import java.util.Map;

/** 接口管理与自检执行统一使用的准入服务。 */
public interface SelfCheckApiConfigService {
    /** 批量返回租户自检配置摘要，包含覆盖出厂启用状态的停用记录。 */
    Map<String, SelfCheckApiConfigVo> listConfigMap();
    /** 接口管理按有效配置来源展示，未配置时返回空。 */
    String getMode(ApiVo api, SelfCheckApiConfigVo config);
    /** 仅判断自检准入，接口本身可用性由 disabledReason 判断。 */
    boolean isEnabled(ApiVo api, SelfCheckApiConfigVo config);
    /** 获取新建或已保存的自检配置和接口元数据。 */
    JSONObject get(String token);
    /** 校验配置并返回可预览的表单。 */
    JSONObject validate(SelfCheckApiConfigVo config);
    /** 按版本保存当前租户配置。 */
    void save(SelfCheckApiConfigVo config);
    /** 解析执行目标，拒绝不可用的接口。 */
    SelfCheckApiTarget resolve(String token);
    /** 按框架注册顺序获取全部可用目标。 */
    List<SelfCheckApiTarget> listTargets();
    /** 将自检表单与当前语言的参数元数据合并。 */
    JSONObject buildFormConfig(SelfCheckApiTarget target, JSONArray inputSchema);
    /** 返回接口不支持自检的原因，可用时为空。 */
    String disabledReason(ApiVo api, ApiVo status);
}
