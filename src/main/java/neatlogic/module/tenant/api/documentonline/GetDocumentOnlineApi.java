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

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.NoAuth;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.dto.DocumentOnlineVo;
import neatlogic.framework.documentonline.exception.DocumentOnlineNotFoundException;
import neatlogic.framework.documentonline.util.DocumentOnlineManager;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.FileSafeUtil;
import neatlogic.framework.util.RegexUtils;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.parser.Parser;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.StringWriter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

@Service
@AuthAction(action = NoAuth.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class GetDocumentOnlineApi extends PrivateApiComponentBase {

    @Override
    public String getName() {
        return "nmtad.getdocumentonlineapi.getname";
    }

    @Override
    public String getConfig() {
        return null;
    }

    @Input({
            @Param(name = "filePath", type = ApiParamType.STRING, isRequired = true, desc = "common.filepath")
    })
    @Output({
            @Param(explode = DocumentOnlineVo.class, desc = "term.framework.documentonlineinfo"),
            @Param(name = "relatedDocumentList", type = ApiParamType.JSONARRAY, desc = "nmtad.getdocumentonlineapi.relateddocumentlist")
    })
    @Description(desc = "nmtad.getdocumentonlineapi.getname")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        String filePath = paramObj.getString("filePath");
        String locationPattern = DocumentOnlineManager.getResourceLocationPatternByFilePath(filePath);
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource resource = resolver.getResource(locationPattern);
        if (!resource.exists()) {
            throw new DocumentOnlineNotFoundException(filePath);
        }
        String withinJarAbsoluteFilePath = DocumentOnlineManager.getWithinJarAbsoluteFilePathByURL(resource.getURL());
        DocumentOnlineDirectoryVo directory = DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(withinJarAbsoluteFilePath);
        if (directory == null) {
            throw new DocumentOnlineNotFoundException(withinJarAbsoluteFilePath);
        }
        String filename = resource.getFilename();
        if (filename != null) {
            filename = filename.substring(0, resource.getFilename().length() - 3);
        } else {
            filename = "无";
        }
        String content = null;
        try (StringWriter writer = new StringWriter(); InputStream inputStream = resource.getInputStream()) {
            IOUtils.copy(inputStream, writer, StandardCharsets.UTF_8);
            content = writer.toString();
        }
        DocumentOnlineVo documentOnlineVo = new DocumentOnlineVo();
        documentOnlineVo.setContent(replaceImagePath(content, filePath));
        documentOnlineVo.setFileName(filename);
        documentOnlineVo.setUpwardNameList(directory.getUpwardNameList());
        documentOnlineVo.setRelatedDocumentList(getRelatedDocuments(content, withinJarAbsoluteFilePath));
        return documentOnlineVo;
    }

    @Override
    public String getToken() {
        return "documentonline/get";
    }

    /** 从 Markdown 正文提取指向已加载帮助文档的链接，按首次引用排序。 */
    private List<DocumentOnlineVo> getRelatedDocuments(String content, String sourcePath) {
        Map<String, DocumentOnlineVo> documents = new LinkedHashMap<>();
        Parser.builder().build().parse(content).accept(new AbstractVisitor() {
            @Override
            public void visit(Link link) {
                DocumentOnlineVo document = resolveRelatedDocument(link.getDestination(), sourcePath);
                if (document != null) {
                    documents.putIfAbsent(document.getFilePath(), document);
                }
            }

            @Override
            public void visit(Image image) {
                // 图片说明不会渲染为可打开的正文链接。
            }
        });
        return new ArrayList<>(documents.values());
    }

    /** 以当前文档为基准解析相对链接，用文档索引返回实际的资源地址。 */
    private DocumentOnlineVo resolveRelatedDocument(String destination, String sourcePath) {
        if (StringUtils.isBlank(destination)) {
            return null;
        }
        try {
            String linkPath = URLDecoder.decode(StringUtils.substringBefore(destination, "#").replace("+", "%2B"), StandardCharsets.UTF_8);
            if (!StringUtils.endsWithIgnoreCase(linkPath, ".md") || linkPath.startsWith("/") || linkPath.contains(":")) {
                return null;
            }
            String path = FilenameUtils.normalize(StringUtils.substringBeforeLast(sourcePath, "/") + "/" + linkPath, true);
            if (sourcePath.equals(path) || !FileSafeUtil.isSafeClasspathResourcePath(path, "neatlogic/")) {
                return null;
            }
            DocumentOnlineDirectoryVo related = DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(path);
            if (related == null || !related.getIsFile()) {
                return null;
            }
            DocumentOnlineVo document = new DocumentOnlineVo();
            document.setFileName(related.getName());
            document.setFilePath(related.getFilePath());
            String anchorPoint = StringUtils.substringAfter(destination, "#");
            if (StringUtils.isNotBlank(anchorPoint)) {
                document.setAnchorPoint(URLDecoder.decode(anchorPoint.replace("+", "%2B"), StandardCharsets.UTF_8));
            }
            return document;
        } catch (IllegalArgumentException ex) {
            // 单条链接的编码错误不影响正文和其余引用。
            return null;
        }
    }

    /**
     * 将文档内容中图片相对路径转化为http请求url
     * @param content 文档内容
     * @param filePath 文档路径
     * @return
     */
    private String replaceImagePath(String content, String filePath) {
        StringBuilder stringBuilder = new StringBuilder();
        int beginIndex = 0;
        Matcher figureMatcher = RegexUtils.getPattern(RegexUtils.MARKDOWN_LINK).matcher(content);
        while (figureMatcher.find()) {
            String group = figureMatcher.group();
            int index = content.indexOf(group, beginIndex);
            String subStr = content.substring(beginIndex, index);
            stringBuilder.append(subStr);
            int lightParenthesisIndex = group.lastIndexOf(")");
            int leftParenthesisIndex = group.lastIndexOf("(", lightParenthesisIndex);
            // 截取出![xxx]部分，xxx可能存在图片格式或链接格式，需要继续解析
            String squareBrackets = group.substring(0, leftParenthesisIndex);
            stringBuilder.append(replaceImagePath(squareBrackets, filePath));
            stringBuilder.append("(");
            String url = null;
            String relativePath = group.substring(leftParenthesisIndex + 1, lightParenthesisIndex);
            String relativePathToLowerCase = relativePath.toLowerCase();
            if (relativePathToLowerCase.startsWith("http://") || relativePathToLowerCase.startsWith("https://")) {
                url = relativePath;
            } else {
                String absolutePath = relativePathToAbsolutePath(relativePath, filePath);
                if (group.startsWith("!")) {
                    url = "api/binary/classpath/image/download?filePath=" + absolutePath;
                } else {
                    url = "documentonline.html#/documentonline-detail?filePath=" + absolutePath;
                }
            }
            stringBuilder.append(url);
            stringBuilder.append(group.substring(lightParenthesisIndex));
            beginIndex = index + group.length();
        }
        stringBuilder.append(content.substring(beginIndex));
        return stringBuilder.toString();
    }

    /**
     * 将图片地址的相对路径转化成绝对路径
     * @param relativePath 相对路径
     * @param filePath 文档路径
     * @return 绝对路径
     */
    private String relativePathToAbsolutePath(String relativePath, String filePath) {
        int returnParentCount = 0;
        for (int i = 0; i < 100; i++) {
            if (relativePath.startsWith("/")) {
                relativePath = relativePath.substring(1);
            } else if (relativePath.startsWith("..")) {
                relativePath = relativePath.substring(2);
                returnParentCount++;
            } else if (relativePath.startsWith(".")) {
                relativePath = relativePath.substring(1);
            } else {
                break;
            }
        }
        int index = filePath.lastIndexOf("/");
        filePath = filePath.substring(0, index);
        for (int i = 0; i < returnParentCount; i++) {
            index = filePath.lastIndexOf("/");
            if (index == -1) {
                filePath = "";
                break;
            }
            filePath = filePath.substring(0, index);
        }
        if (StringUtils.isBlank(filePath)) {
            return relativePath;
        }
        return filePath + "/" + relativePath;
    }
}
