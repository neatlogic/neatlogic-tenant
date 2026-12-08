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

package neatlogic.module.tenant.util;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.auth.core.AuthActionChecker;
import neatlogic.framework.auth.label.MODULE_MODIFY;
import neatlogic.framework.dto.module.ModuleVo;
import neatlogic.framework.exception.type.PermissionDeniedException;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.util.ResourceUtils;
import org.springframework.web.util.UriUtils;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 从同一个商业扩展 JAR 读取安装信息和版本日志。 */
public final class CommercialModulePackage {
    private static final Logger LOGGER = LoggerFactory.getLogger(CommercialModulePackage.class);
    private static final String ARTIFACT_PREFIX = "neatlogic-";
    private static final String JAR_SUFFIX = ".jar";
    private static final Map<String, String> ARTIFACTS = Map.of(
            "alert", "neatlogic-alert-commercial",
            "autoexec", "neatlogic-autoexec-commercial",
            "cmdb", "neatlogic-cmdb-commercial",
            "deploy", "neatlogic-deploy-commercial",
            "inspect", "neatlogic-inspect-commercial",
            "knowledge", "neatlogic-knowledge-commercial",
            "process", "neatlogic-itsm-commercial",
            "rdm", "neatlogic-rdm-commercial",
            "tenant", "neatlogic-tenant-commercial");

    private CommercialModulePackage() {
    }

    /** 组装模块管理页的展示记录，changelog 版本取制品中最新的日志日期。 */
    public static ModuleVo findExtension(ModuleVo baseModule) {
        Archive archive = findArchive(baseModule.getId());
        if (archive == null) {
            return null;
        }
        String version = readVersion(archive);
        if (StringUtils.isBlank(version)) {
            version = archive.filename().substring(archive.artifactId().length() + 1, archive.filename().length() - JAR_SUFFIX.length());
        }
        ModuleVo extension = new ModuleVo();
        extension.setId(archive.artifactId().substring(ARTIFACT_PREFIX.length()));
        extension.setName(baseModule.getNameWithoutTranslate());
        extension.setGroup(baseModule.getGroup());
        extension.setCommercial(true);
        extension.setCommercialExtension(true);
        extension.setHasInitialData(false);
        extension.setVersion(version);
        extension.setLastModified(readArchiveDate(archive.location()));
        try {
            NavigableMap<String, List<Resource>> changelogs = readChangelogs(archive);
            if (!changelogs.isEmpty()) {
                extension.setChangelogVersion(changelogs.lastKey());
            }
        } catch (IOException ex) {
            LOGGER.warn("无法读取商业扩展 {} 的版本日志", extension.getId(), ex);
        }
        return extension;
    }

    /** 判断模块标识是否对应模块管理页中的一条商业扩展记录。 */
    public static boolean isExtensionId(String moduleId) {
        return ARTIFACTS.containsValue(ARTIFACT_PREFIX + moduleId);
    }

    /** 按日期查询当前租户可查看的商业扩展日志，权限与模块管理页一致。 */
    public static Map<String, List<Resource>> getChangelogs(String moduleId) throws IOException, PermissionDeniedException {
        if (!Boolean.TRUE.equals(AuthActionChecker.check(MODULE_MODIFY.class))) {
            throw new PermissionDeniedException();
        }
        for (Map.Entry<String, String> artifact : ARTIFACTS.entrySet()) {
            if (artifact.getValue().equals(ARTIFACT_PREFIX + moduleId) && TenantContext.get().containsModule(artifact.getKey())) {
                Archive archive = findArchive(artifact.getKey());
                if (archive != null) {
                    return readChangelogs(archive);
                }
            }
        }
        return Map.of();
    }

    /** 以类资源定位实际安装的 JAR，无需装载商业类。 */
    private static Archive findArchive(String baseId) {
        String artifactId = ARTIFACTS.get(baseId);
        if (artifactId == null) {
            return null;
        }

        URL marker;
        try {
            marker = new ClassPathResource("neatlogic/module/" + baseId + "/cs/utils/LicenseUtil.class").getURL();
        } catch (FileNotFoundException ignored) {
            return null;
        } catch (IOException ex) {
            LOGGER.debug("无法定位商业扩展 {}", artifactId, ex);
            return null;
        }

        String location = marker.toExternalForm();
        int entrySeparator = location.lastIndexOf(ResourceUtils.JAR_URL_SEPARATOR);
        if (!ResourceUtils.isJarURL(marker) || entrySeparator < 0) {
            return null;
        }
        String archive = location.substring(marker.getProtocol().length() + 1, entrySeparator);
        String archiveName = UriUtils.decode(StringUtils.substringAfterLast(archive, "/"), StandardCharsets.UTF_8);
        String archivePrefix = artifactId + "-";
        if (!archiveName.startsWith(archivePrefix) || !archiveName.endsWith(JAR_SUFFIX)) {
            return null;
        }

        String root = location.substring(0, entrySeparator + ResourceUtils.JAR_URL_SEPARATOR.length());
        return new Archive(baseId, artifactId, marker, root, archive, archiveName);
    }

    /** 枚举同一 JAR 内的日志，兼容直接目录以及 cs、commercial 等子目录。 */
    private static NavigableMap<String, List<Resource>> readChangelogs(Archive archive) throws IOException {
        Pattern path = Pattern.compile("neatlogic/resources/" + Pattern.quote(archive.baseId())
                + "/(?:[^/]+/)*changelog/(\\d{4}-\\d{2}-\\d{2}(?:-\\d{2})?)/(?:version\\.json|[^/]+\\.sql)");
        NavigableMap<String, List<Resource>> changelogs = new TreeMap<>();
        if (!(archive.marker().openConnection() instanceof JarURLConnection connection)) {
            throw new IOException("无法打开商业扩展 JAR：" + archive.artifactId());
        }
        connection.setUseCaches(false);
        try (JarFile jar = connection.getJarFile()) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                Matcher matcher = path.matcher(name);
                if (matcher.matches()) {
                    Resource resource = new UrlResource(new URL(archive.marker(), archive.root() + name));
                    changelogs.computeIfAbsent(matcher.group(1), date -> new ArrayList<>()).add(resource);
                }
            }
        }
        return changelogs;
    }

    /** 从定位到的同一个 JAR 读取 Maven 版本，兼容制品省略 Maven 元数据的情况。 */
    private static String readVersion(Archive archive) {
        try {
            URL metadata = new URL(archive.marker(), archive.root() + "META-INF/maven/com.neatlogic/" + archive.artifactId() + "/pom.properties");
            URLConnection connection = metadata.openConnection();
            connection.setUseCaches(false);
            try (InputStream input = connection.getInputStream()) {
                Properties properties = new Properties();
                properties.load(input);
                return StringUtils.trimToNull(properties.getProperty("version"));
            }
        } catch (FileNotFoundException ignored) {
            return null;
        } catch (IOException | IllegalArgumentException ex) {
            LOGGER.debug("无法读取商业扩展 {} 的 Maven 版本", archive.artifactId(), ex);
            return null;
        }
    }

    /** 普通 JAR 使用文件修改时间，嵌套 JAR 使用外层归档中的相应条目时间。 */
    private static Date readArchiveDate(String archive) {
        try {
            String location = archive;
            String warPrefix = ResourceUtils.URL_PROTOCOL_WAR + ":";
            if (location.startsWith(warPrefix)) {
                location = location.substring(warPrefix.length());
            }
            int separator = location.indexOf(ResourceUtils.WAR_URL_SEPARATOR);
            if (separator < 0) {
                separator = location.indexOf(ResourceUtils.JAR_URL_SEPARATOR);
            }
            if (separator < 0) {
                Path jarPath = ResourceUtils.getFile(new URL(location)).toPath();
                return new Date(Files.getLastModifiedTime(jarPath).toMillis());
            }
            String entryName = UriUtils.decode(location.substring(separator + ResourceUtils.JAR_URL_SEPARATOR.length()), StandardCharsets.UTF_8);
            try (ZipFile outerArchive = new ZipFile(ResourceUtils.getFile(new URL(location.substring(0, separator))))) {
                ZipEntry entry = outerArchive.getEntry(entryName);
                if (entry != null) {
                    FileTime time = entry.getLastModifiedTime();
                    if (time != null) {
                        return new Date(time.toMillis());
                    }
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            LOGGER.debug("无法读取商业扩展 JAR 的打包日期：{}", archive, ex);
        }
        return null;
    }

    /** 保存已定位归档及其类路径资源地址。 */
    private record Archive(String baseId, String artifactId, URL marker, String root, String location, String filename) {
    }
}
