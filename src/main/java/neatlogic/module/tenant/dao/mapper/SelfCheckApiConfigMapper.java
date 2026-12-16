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
package neatlogic.module.tenant.dao.mapper;

import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioVo;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface SelfCheckApiConfigMapper {
    /** 读取配置。 */
    SelfCheckApiConfigVo getConfig(String token);
    /** 接口列表只需匹配处理器、状态和来源，避免载入脚本和表单。 */
    List<SelfCheckApiConfigVo> listSummaries();
    /** 批量读取全部配置。 */
    List<SelfCheckApiConfigVo> listConfigs();
    /** 出厂目标可能没有配置行，独立批量排除被关闭或过期的接口。 */
    List<String> listInactiveTokens();
    /** 只更新启用状态与版本。 */
    int updateStatus(@Param("c") SelfCheckApiConfigVo config, @Param("user") String user);
    /** 获取引用场景。 */
    List<SelfCheckScenarioVo> listScenarios(String token);
    /** 读取接口状态，避免接口缓存导致其他节点延迟感知停用。 */
    ApiVo getApiStatus(String token);
    /** 新建配置。 */
    void insertConfig(@Param("c") SelfCheckApiConfigVo config, @Param("user") String user);
    /** 使用乐观锁更新配置。 */
    int updateConfig(@Param("c") SelfCheckApiConfigVo config, @Param("user") String user);
}
