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

package neatlogic.module.tenant.api.scheduler;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.SCHEDULE_JOB_MODIFY;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.common.util.ModuleUtil;
import neatlogic.framework.common.util.PageUtil;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.scheduler.core.SchedulerManager;
import neatlogic.framework.scheduler.dto.JobClassVo;
import neatlogic.framework.util.TableResultUtil;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
@AuthAction(action = SCHEDULE_JOB_MODIFY.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class JobClassSearchApi extends PrivateApiComponentBase {

    @Override
    public String getToken() {
        return "job/class/search";
    }

    @Override
    public String getName() {
        return "nmtas.jobclasssearchapi.getname";
    }

    @Override
    public String getConfig() {
        return null;
    }

    @Input({
            @Param(name = "currentPage", type = ApiParamType.INTEGER, desc = "common.currentpage"),
            @Param(name = "pageSize", type = ApiParamType.INTEGER, desc = "common.pagesize"),
            @Param(name = "keyword", type = ApiParamType.STRING, desc = "common.keyword"),
            @Param(name = "moduleId", type = ApiParamType.STRING, desc = "term.cmdb.moduleid"),
            @Param(name = "defaultValue", type = ApiParamType.JSONARRAY, desc = "common.defaultvalue")
    })
    @Description(desc = "nmtas.jobclasssearchapi.getname")
    @Output({
            @Param(explode = JobClassVo.class, desc = "nmtas.jobclasssearchapi.output.param.desc")})
    @Override
    public Object myDoService(JSONObject jsonObj) throws Exception {
        JobClassVo jobClassVo = jsonObj.toJavaObject(JobClassVo.class);
        List<JobClassVo> jobClassList = searchJobClassList(jobClassVo);
        return TableResultUtil.getResult(jobClassList, jobClassVo);
    }

    private List<JobClassVo> searchJobClassList(JobClassVo searchVo) {
        List<JobClassVo> jobClassList = SchedulerManager.getAllPublicJobClassList();
        List<JobClassVo> jobClassFilterList = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(searchVo.getDefaultValue())) {
            List<String> handlerList = searchVo.getDefaultValue().toJavaList(String.class);
            for (JobClassVo jobClass : jobClassList) {
                if (handlerList.contains(jobClass.getClassName())) {
                    jobClassFilterList.add(jobClass);
                }
            }
            return jobClassFilterList;
        }
        List<String> moduleList = new ArrayList<>();
        if (StringUtils.isNotBlank(searchVo.getModuleId())) {
            moduleList = ModuleUtil.getModuleGroup(searchVo.getModuleId()).getModuleIdList();
        }
        for (JobClassVo jobClass : jobClassList) {
            if (!TenantContext.get().containsModule(jobClass.getModuleId())) {
                continue;
            }
            if (CollectionUtils.isNotEmpty(moduleList) && !moduleList.contains(jobClass.getModuleId())) {
                continue;
            }
            if (searchVo.getKeyword() != null && !jobClass.getName().toUpperCase().contains(searchVo.getKeyword().toUpperCase())) {
                continue;
            }
            jobClassFilterList.add(jobClass);
        }

        int pageSize = searchVo.getPageSize();
        int rowNum = jobClassFilterList.size();
        int pageCount = PageUtil.getPageCount(rowNum, pageSize);
        searchVo.setPageCount(pageCount);
        searchVo.setRowNum(rowNum);
        int startNum = searchVo.getStartNum();
        int endNum = startNum + pageSize;
        endNum = Math.min(endNum, rowNum);
        return jobClassFilterList.subList(startNum, endNum);
    }

}
