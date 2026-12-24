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

package neatlogic.module.tenant.api.dependency;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.NoAuth;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.common.dto.BasePageVo;
import neatlogic.framework.common.dto.ValueTextVo;
import neatlogic.framework.common.util.PageUtil;
import neatlogic.framework.dependency.core.DependencyManager;
import neatlogic.framework.dependency.core.FromTypeFactory;
import neatlogic.framework.dependency.core.IFromType;
import neatlogic.framework.dependency.dto.DependencyInfoVo;
import neatlogic.framework.exception.type.ParamIrregularException;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 通用的查询引用列表接口
 *
 * @author: linbq
 * @since: 2021/4/2 11:06
 **/
@Service
@AuthAction(action = NoAuth.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class DependencyListApi extends PrivateApiComponentBase {

    /**
     * @return String
     * @Author: chenqiwei
     * @Time:Jun 19, 2020
     * @Description: 接口唯一标识，也是访问URI
     */
    @Override
    public String getToken() {
        return "dependency/list";
    }

    /**
     * @return String
     * @Author: chenqiwei
     * @Time:Jun 19, 2020
     * @Description: 接口中文名
     */
    @Override
    public String getName() {
        return "查询引用列表";
    }

    /**
     * @return String
     * @Author: chenqiwei
     * @Time:Jun 19, 2020
     * @Description: 额外配置
     */
    @Override
    public String getConfig() {
        return null;
    }

    @Input({
            @Param(name = "id", type = ApiParamType.LONG, desc = "被调用者唯一标识是数字类型的时候，通过id参数传入"),
            @Param(name = "uuid", type = ApiParamType.STRING, desc = "被调用者唯一标识是字符串类型的时候，通过uuid参数传入"),
            @Param(name = "calleeType", type = ApiParamType.STRING, isRequired = true, desc = "被调用者类型"),
            @Param(name = "pageSize", type = ApiParamType.INTEGER, desc = "每页条目"),
            @Param(name = "currentPage", type = ApiParamType.INTEGER, desc = "当前页")
    })
    @Output({
            @Param(explode = BasePageVo.class),
            @Param(name = "list", explode = DependencyInfoVo[].class, desc = "引用列表"),
            @Param(name = "dependencyHandler2CountMap", type = ApiParamType.JSONOBJECT, desc = "按处理器名称汇总的原始引用数，包含未能解析为明细的引用")
    })
    @Description(desc = "查询引用列表")
    @Override
    public Object myDoService(JSONObject jsonObj) throws Exception {
        Object callee;
        Long id = jsonObj.getLong("id");
        if (id != null) {
            callee = id;
        } else {
            String uuid = jsonObj.getString("uuid");
            if (StringUtils.isNotBlank(uuid)) {
                callee = uuid;
            } else {
                throw new ParamNotExistsException("id", "uuid");
            }
        }
        IFromType calleeType = FromTypeFactory.getCalleeType(jsonObj.getString("calleeType"));
        if (calleeType == null) {
            throw new ParamIrregularException("calleeType（被调用者类型）", FromTypeFactory.getAllCalleeTypeToString());
        }
        BasePageVo basePageVo = JSON.toJavaObject(jsonObj, BasePageVo.class);
        JSONObject resultObj = new JSONObject();
        Map<String, Integer> dependencyHandler2CountMap = DependencyManager.getDependencyCountMap(calleeType, callee);
        int rowNum = dependencyHandler2CountMap.values().stream().mapToInt(Integer::intValue).sum();
        int pageCount = 0;
        if (rowNum > 0) {
            pageCount = PageUtil.getPageCount(rowNum, basePageVo.getPageSize());
            List<DependencyInfoVo> list = DependencyManager.getDependencyList(calleeType, callee, basePageVo);
            resultObj.put("list", list);
        } else {
            resultObj.put("list", new ArrayList<>());
        }
        resultObj.put("currentPage", basePageVo.getCurrentPage());
        resultObj.put("pageSize", basePageVo.getPageSize());
        resultObj.put("pageCount", pageCount);
        resultObj.put("rowNum", rowNum);
        resultObj.put("dependencyHandler2CountMap", dependencyHandler2CountMap);
        return resultObj;
    }
}
