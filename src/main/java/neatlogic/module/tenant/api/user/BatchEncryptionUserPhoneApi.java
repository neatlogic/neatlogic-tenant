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
import neatlogic.framework.auth.label.ADMIN;
import neatlogic.framework.auth.label.USER_MODIFY;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.dao.mapper.UserMapper;
import neatlogic.framework.dto.UserVo;
import neatlogic.framework.restful.annotation.Description;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Output;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.transaction.util.TransactionUtil;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;

import javax.annotation.Resource;
import java.util.List;

@Service
@AuthAction(action = ADMIN.class)
@OperationType(type = OperationTypeEnum.UPDATE)
public class BatchEncryptionUserPhoneApi extends PrivateApiComponentBase {

    // 每页独立提交，限制单次事务持有的行锁数量。
    private static final int PAGE_SIZE = 500;

    @Resource
    private UserMapper userMapper;

    @Input({})
    @Output({
            @Param(name = "count", type = ApiParamType.INTEGER, desc = "查询到的候选记录数"),
            @Param(name = "successCount", type = ApiParamType.INTEGER, desc = "成功加密的记录数"),
            @Param(name = "skipCount", type = ApiParamType.INTEGER, desc = "因号码为空白或已变化而跳过的记录数")
    })
    @Description(desc = "批量加密用户电话号码")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        String lastUuid = null;
        int count = 0;
        int successCount = 0;
        while (true) {
            // 从上一页末尾继续查询，已加密的号码不会再次进入候选列表。
            List<UserVo> userList = userMapper.getUnencryptedUserPhoneList(lastUuid, PAGE_SIZE);
            if (userList.isEmpty()) {
                break;
            }
            int pageSuccessCount = 0;
            TransactionStatus tx = TransactionUtil.openNewTx();
            try {
                for (UserVo user : userList) {
                    // 补充过滤 MySQL TRIM 未去除的制表符、换行符等空白字符。
                    if (StringUtils.isBlank(user.getPhone())) {
                        continue;
                    }
                    // 原号码被其他请求修改时更新行数为零，保留最新号码。
                    pageSuccessCount += userMapper.updateUserPhoneCipher(user);
                }
                TransactionUtil.commitTx(tx);
            } finally {
                // 异常时仅回滚尚未完成的当前页事务，保留此前已提交的页。
                if (!tx.isCompleted()) {
                    TransactionUtil.rollbackTx(tx);
                }
            }
            // 提交后再统计和推进游标，即使整页都跳过也能继续下一页。
            count += userList.size();
            successCount += pageSuccessCount;
            lastUuid = userList.get(userList.size() - 1).getUuid();
        }
        // 仅返回统计信息，不返回号码或用户明细。
        JSONObject result = new JSONObject();
        result.put("count", count);
        result.put("successCount", successCount);
        result.put("skipCount", count - successCount);
        return result;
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
