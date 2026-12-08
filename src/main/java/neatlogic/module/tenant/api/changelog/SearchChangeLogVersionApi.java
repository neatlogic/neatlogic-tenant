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
package neatlogic.module.tenant.api.changelog;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.NoAuth;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.TimeUtil;
import neatlogic.module.tenant.util.CommercialModulePackage;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
@AuthAction(action = NoAuth.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class SearchChangeLogVersionApi extends PrivateApiComponentBase {
    @Override
    public String getName() {
        return "nmtac.searchchangelogversionapi.getname";
    }

    @Input({
            @Param(name = "moduleId", type = ApiParamType.STRING, isRequired = true, desc = "term.cmdb.moduleid"),
            @Param(name = "startTime", type = ApiParamType.JSONOBJECT, desc = "common.time")
    })
    @Output({
            @Param(name = "versionList", type = ApiParamType.JSONARRAY, desc = "nmtac.searchchangelogversionapi.output.param.desc")
    })

    @Example(title = "common.example", description = "nf.api.example.replacevalues", example = "{\"moduleId\":\"framework\"}")
    @Description(desc = "nmtac.getchangelogversionapi.description.desc")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        JSONObject result = new JSONObject();
        List<String> versions = new ArrayList<>();
        int startTimeStart = 0;
        int startTimeEnd = 0;
        if (paramObj.containsKey("startTime") && MapUtils.isNotEmpty(paramObj.getJSONObject("startTime"))) {
            JSONObject startTimeFilter = TimeUtil.getStartTimeAndEndTimeByDateJson(paramObj.getJSONObject("startTime"));
            if (MapUtils.isNotEmpty(startTimeFilter)) {
                startTimeStart = Integer.parseInt((startTimeFilter.getString("startTime").substring(0, 10).replace("-", StringUtils.EMPTY)));
                startTimeEnd = Integer.parseInt((startTimeFilter.getString("endTime").substring(0, 10).replace("-", StringUtils.EMPTY)));
            }
        }

        String moduleId = paramObj.getString("moduleId");
        if (CommercialModulePackage.isExtensionId(moduleId)) {
            versions.addAll(CommercialModulePackage.getChangelogs(moduleId).keySet());
        } else {
            ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] resources = resolver.getResources("classpath*:neatlogic/resources/" + moduleId + "/changelog/*/");
            for (Resource resource : resources) {
                String path = resource.getURL().getPath();
                String directory = path.substring(0, path.lastIndexOf('/'));
                versions.add(directory.substring(directory.lastIndexOf('/') + 1));
            }
        }
        List<String> list = new ArrayList<>();
        for (String version : versions) {
            int versionTmp = Integer.parseInt(version.replace("-", StringUtils.EMPTY).substring(0, 8));
            if ((startTimeStart == 0 && startTimeEnd == 0) || (startTimeStart != 0 && startTimeEnd != 0 && versionTmp >= startTimeStart && versionTmp <= startTimeEnd)) {
                list.add(version);
            }
        }
        list.sort(Comparator.reverseOrder());
        result.put("versionList", list);
        return result;
    }

    @Override
    public String getToken() {
        return "/module/changelog/search";
    }
}
