/*
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package neatlogic.module.tenant.api.user;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.USER_MODIFY;
import neatlogic.framework.dao.mapper.UserMapper;
import neatlogic.framework.restful.annotation.Description;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Output;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

@Service
@AuthAction(action = USER_MODIFY.class)
@OperationType(type = OperationTypeEnum.UPDATE)
public class BatchEncryptionUserPhoneApi extends PrivateApiComponentBase {

    @Resource
    private UserMapper userMapper;

    @Input({})
    @Output({})
    @Description(desc = "批量加密用户电话号码")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        return null;
    }

    @Override
    public String getToken() {
        return "user/phone/Encryption/batch";
    }

    @Override
    public String getName() {
        return "批量加密用户电话号码";
    }
}
