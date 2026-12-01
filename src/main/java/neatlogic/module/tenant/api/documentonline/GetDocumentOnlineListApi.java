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

package neatlogic.module.tenant.api.documentonline;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.RequestContext;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.NoAuth;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.common.dto.BasePageVo;
import neatlogic.framework.common.util.PageUtil;
import neatlogic.framework.documentonline.dto.DocumentOnlineConfigVo;
import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.dto.DocumentOnlineVo;
import neatlogic.framework.documentonline.util.DocumentOnlineManager;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.TableResultUtil;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
@AuthAction(action = NoAuth.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class GetDocumentOnlineListApi extends PrivateApiComponentBase {

    @Override
    public String getName() {
        return "nmtad.getdocumentonlinelistapi.getname";
    }

    @Override
    public String getConfig() {
        return null;
    }

    @Input({
            @Param(name = "upwardNameList", type = ApiParamType.JSONARRAY, desc = "common.upwardnamelist"),
            @Param(name = "moduleGroup", type = ApiParamType.STRING, desc = "common.modulegroup"),
            @Param(name = "menu", type = ApiParamType.STRING, desc = "common.menu"),
            @Param(name = "extendedSummary", type = ApiParamType.BOOLEAN, desc = "nmtad.getdocumentonlinelistapi.extendedsummary"),
            @Param(name = "currentPage", type = ApiParamType.INTEGER, desc = "common.currentpage"),
            @Param(name = "pageSize", type = ApiParamType.INTEGER, desc = "common.pagesize")
    })
    @Output({
            @Param(explode = BasePageVo.class),
            @Param(name = "tbodyList", explode = DocumentOnlineVo[].class, desc = "common.tbodylist"),
            @Param(name = "primaryDocument", type = ApiParamType.JSONOBJECT, desc = "term.framework.documentonlineinfo")
    })
    @Description(desc = "nmtad.getdocumentonlinelistapi.getname")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        BasePageVo basePageVo = paramObj.toJavaObject(BasePageVo.class);
        List<DocumentOnlineVo> tbodyList = new ArrayList<>();
        DocumentOnlineDirectoryVo directory = null;
        Locale locale = RequestContext.get() != null ? RequestContext.get().getLocale() : Locale.getDefault();
        for (DocumentOnlineDirectoryVo localeLevel : DocumentOnlineManager.getDocumentOnlineDirectoryRoot().getChildren()) {
            if (Objects.equals(localeLevel.getName(), locale.getLanguage())) {
                directory = localeLevel;
            }
        }
        if (directory == null) {
            return TableResultUtil.getResult(tbodyList, basePageVo);
        }
        JSONArray upwardNameArray = paramObj.getJSONArray("upwardNameList");
        if (CollectionUtils.isNotEmpty(upwardNameArray)) {
            List<String> upwardNameList = upwardNameArray.toJavaList(String.class);
            for (String upwardName : upwardNameList) {
                for (DocumentOnlineDirectoryVo child : directory.getChildren()) {
                    if (child.getIsFile()) {
                        continue;
                    }
                    if (Objects.equals(upwardName, child.getName())) {
                        directory = child;
                        break;
                    }
                }
                if (directory == null) {
                    break;
                }
            }
            if (directory == null) {
                return TableResultUtil.getResult(tbodyList, basePageVo);
            }
        }
        String moduleGroup = paramObj.getString("moduleGroup");
        String menu = paramObj.getString("menu");
        if (menu == null) {
            menu = StringUtils.EMPTY;
        }
        tbodyList = DocumentOnlineManager.getAllFileList(directory, moduleGroup, menu);
        if (CollectionUtils.isEmpty(tbodyList)) {
            return TableResultUtil.getResult(tbodyList, basePageVo);
        }
        JSONObject primaryDocument = null;
        if (StringUtils.isNoneBlank(moduleGroup, menu)) {
            primaryDocument = findPrimaryDocument(tbodyList, moduleGroup, menu);
        }
        basePageVo.setRowNum(tbodyList.size());
        tbodyList = PageUtil.subList(tbodyList, basePageVo);
        // 卡片需要更长的摘要，其他调用方沿用现有摘要长度。
        int summaryLength = 120;
        if (paramObj.getBooleanValue("extendedSummary")) {
            summaryLength = 400;
        }
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (DocumentOnlineVo tbody : tbodyList) {
            String locationPattern = DocumentOnlineManager.getResourceLocationPatternByFilePath(tbody.getFilePath());
            Resource resource = resolver.getResource(locationPattern);
            if (!resource.exists()) {
                continue;
            }
            String content = DocumentOnlineManager.interceptsSpecifiedNumberOfCharacters(resource.getInputStream(), 0, summaryLength);
            tbody.setContent(content);
        }
        JSONObject result = TableResultUtil.getResult(tbodyList, basePageVo);
        if (primaryDocument != null) {
            result.put("primaryDocument", primaryDocument);
        }
        return result;
    }

    /** 在分页前确定路由直达目标。多个显式主文档存在冲突时，由用户从列表选择。 */
    private JSONObject findPrimaryDocument(List<DocumentOnlineVo> documents, String moduleGroup, String menu) {
        DocumentOnlineVo primaryDocument = null;
        String anchorPoint = null;
        for (DocumentOnlineVo document : documents) {
            for (DocumentOnlineConfigVo config : document.getConfigList()) {
                if (!Boolean.TRUE.equals(config.getPrimary())
                        || !moduleGroup.equals(config.getModuleGroup()) || !menu.equals(config.getMenu())) {
                    continue;
                }
                if (primaryDocument != null) {
                    return null;
                }
                primaryDocument = document;
                anchorPoint = config.getAnchorPoint();
            }
        }
        if (primaryDocument == null) {
            if (documents.size() != 1) {
                return null;
            }
            primaryDocument = documents.get(0);
            anchorPoint = primaryDocument.getAnchorPoint();
        }
        JSONObject target = new JSONObject();
        target.put("filePath", primaryDocument.getFilePath());
        if (StringUtils.isNotBlank(anchorPoint)) {
            target.put("anchorPoint", anchorPoint);
        }
        return target;
    }

    @Override
    public String getToken() {
        return "documentonline/list";
    }

}
