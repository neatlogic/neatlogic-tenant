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
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.Objects;

/** 删除停机节点的注册信息和瞬时心跳计数，保留运行历史及任务数据。 */
@Service
@AuthAction(action = ADMIN.class)
@OperationType(type = OperationTypeEnum.DELETE)
@Transactional
public class DeleteServerApi extends PrivateApiComponentBase {
    private static final Logger logger = LoggerFactory.getLogger(DeleteServerApi.class);

    @Resource
    private ServerMapper serverMapper;

    @Override
    public String getName() {
        return "nmtas.deleteserverapi.getname";
    }

    @Override
    public String getToken() {
        return "server/delete";
    }

    @Input({
            @Param(name = "serverId", type = ApiParamType.INTEGER, isRequired = true, desc = "term.framework.serverid")
    })
    @Description(desc = "nmtas.deleteserverapi.getname")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        Integer serverId = paramObj.getInteger("serverId");
        if (!Objects.equals(serverId, Config.SCHEDULE_SERVER_ID)) {
            serverMapper.deleteStoppedServerByServerId(serverId);
            if (serverMapper.getServerLockByServerId(serverId) == null) {
                serverMapper.deleteCounterByServerId(serverId);
            }
        }
        return null;
    }
}
