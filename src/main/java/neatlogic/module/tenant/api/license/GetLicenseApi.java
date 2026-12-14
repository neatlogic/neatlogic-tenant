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

package neatlogic.module.tenant.api.license;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.ADMIN;
import neatlogic.framework.auth.label.LICENSE_MODIFY;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.dto.license.LicenseVo;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.LicenseUtil;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

@Service
@AuthAction(action = ADMIN.class)
@AuthAction(action = LICENSE_MODIFY.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class GetLicenseApi extends PrivateApiComponentBase {

    @Override
    public String getToken() {
        return "license/get";
    }

    @Override
    public String getName() {
        return "nmtal.getlicenseapi.getname";
    }

    @Override
    public String getConfig() {
        return null;
    }

    // 仅在管理页显式请求且没有可用许可时，返回申请许可所需的当前环境信息。
    @Input({@Param(name = "includeUnlicensed", type = ApiParamType.INTEGER, rule = "0,1", desc = "是否返回未授权环境信息")})
    @Output({
            @Param(explode = LicenseVo.class),
            @Param(name = "hasLicense", type = ApiParamType.BOOLEAN, desc = "无可用许可时返回 false"),
            @Param(name = "currentDbUrl", type = ApiParamType.STRING, desc = "当前环境用于许可核验的数据库连接串")
    })
    @Description(desc = "nmtal.getlicenseapi.getname")
    @Override
    public Object myDoService(JSONObject jsonObj) throws Exception {
        String licensePk = Config.LICENSE_PK();
        String license = Config.LICENSE();
        if (StringUtils.isNotBlank(license) && StringUtils.isNotBlank(licensePk)) {
            LicenseVo licenseVo = LicenseUtil.deLicense(license, licensePk);
            if (licenseVo != null) {
                return licenseVo;
            }
        }
        if (Integer.valueOf(1).equals(jsonObj.getInteger("includeUnlicensed"))) {
            JSONObject result = new JSONObject();
            result.put("hasLicense", false);
            // 与 LicenseVo#getIsValid 使用同一原值，不能重排或重新编码连接参数。
            result.put("currentDbUrl", Config.DB_URL());
            return result;
        }
        return null;
    }
}
