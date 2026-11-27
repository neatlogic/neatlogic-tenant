/*
 * Copyright (C) 2025 TechSure Co., Ltd. All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 */

package neatlogic.module.tenant.api.server;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.ADMIN;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.exception.type.ParamIrregularException;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.restful.annotation.Description;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.Objects;

/** 删除停机节点的注册信息和瞬时心跳计数，保留运行历史及任务数据。 */
@Service
@AuthAction(action = ADMIN.class)
@OperationType(type = OperationTypeEnum.DELETE)
public class DeleteServerApi extends PrivateApiComponentBase {
    private static final Logger logger = LoggerFactory.getLogger(DeleteServerApi.class);

    @Resource
    private ServerMapper serverMapper;

    /** 使用租户模块语言资源描述删除接口。 */
    @Override
    public String getName() {
        return "nmtas.deleteserverapi.getname";
    }

    /** 沿用服务器管理接口的路由前缀。 */
    @Override
    public String getToken() {
        return "server/delete";
    }

    /** 使用条件删除校验实时状态，不依赖主库切换时无法延续的外层事务。 */
    @Input({
            @Param(name = "serverId", type = ApiParamType.INTEGER, isRequired = true, desc = "term.framework.serverid")
    })
    @Description(desc = "nmtas.deleteserverapi.getname")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        String serverIdValue = paramObj.getString("serverId");
        if (StringUtils.isBlank(serverIdValue)) {
            throw new ParamNotExistsException("serverId");
        }
        Integer serverId;
        try {
            // 与 INTEGER 参数校验保持一致，禁止小数或超出 int 范围的值被转换截断后误删节点。
            serverId = Integer.valueOf(serverIdValue);
        } catch (NumberFormatException e) {
            throw new ParamIrregularException("serverId");
        }
        if (Objects.equals(serverId, Config.SCHEDULE_SERVER_ID)) {
            throw new ApiRuntimeException("nmtas.deleteserverapi.currentserver", serverId);
        }
        int deleted = serverMapper.deleteStoppedServerByServerId(serverId);
        if (deleted == 0 && serverMapper.getServerLockByServerId(serverId) != null) {
            // 页面显示停机后可能已恢复心跳，只有数据库中仍不存在的节点才能继续幂等清理。
            throw new ApiRuntimeException("nmtas.deleteserverapi.onlystopped", serverId);
        }
        try {
            // MEMORY 计数表独立清理；已删除节点仍可重试，SQL 会跳过已经重新注册的节点。
            serverMapper.deleteCounterByServerId(serverId);
        } catch (RuntimeException e) {
            logger.error("清理已删除服务器节点 {} 的心跳计数失败，可重试删除请求", serverId, e);
            throw e;
        }
        return null;
    }
}
