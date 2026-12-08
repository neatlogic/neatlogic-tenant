package neatlogic.module.tenant.api.module;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.common.util.ModuleUtil;
import neatlogic.framework.dao.mapper.TenantMapper;
import neatlogic.framework.dto.AuthenticationInfoVo;
import neatlogic.framework.dto.TenantModuleVo;
import neatlogic.framework.dto.UserVo;
import neatlogic.framework.dto.module.ModuleVo;
import neatlogic.framework.exception.type.PermissionDeniedException;
import neatlogic.module.tenant.api.changelog.GetChangeLogVersionApi;
import neatlogic.module.tenant.api.changelog.SearchChangeLogVersionApi;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.*;

/** 验证安装信息查询兼容现有模块列表、租户分组和缺少元数据的商业制品。 */
public class SearchModuleApiTest {
    private static final String TENANT_UUID = "module-search-test";
    private static final long PACKAGED_AT = 1796688000000L;

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    /** 商业扩展跟随基础模块排序，授权失效时仍可查询安装信息。 */
    @Test
    @SuppressWarnings("unchecked")
    public void returnsOnlyInstalledExtensionsInActiveGroupsWhenRequested() throws Exception {
        Path directory = tempDir.newFolder("modules with spaces").toPath();
        URL baseJar = createJar(directory.resolve("neatlogic-cmdb-4.1.0.jar"), Map.of(
                "neatlogic/resources/cmdb/changelog/2026-10-13/neatlogic_tenant.sql", "-- 基础 SQL",
                "neatlogic/resources/cmdb/changelog/2026-12-01/version.json", "{}"));
        URL cmdbJar = createCommercialJar(directory, "cmdb", "cmdb", "4.1.0-SNAPSHOT", null, Map.of(
                "changelog/2026-10-13/neatlogic_tenant.sql", "-- 商业 SQL",
                "cs/changelog/2026-11-26/version.json", "{\"content\":[{\"type\":\"功能\"}]}"));
        URL itsmJar = createCommercialJar(directory, "process", "itsm", "4.2.0", "4.2.1", Map.of());
        URL rdmJar = createCommercialJar(directory, "rdm", "rdm", "4.3.0", null, Map.of(
                "commercial/changelog/2026-11-24/neatlogic_tenant.sql", "-- RDM 商业 SQL"));
        ModuleVo cmdb = module("cmdb", "CMDB", "cmdb");
        cmdb.setHasInitialData(true);
        ModuleVo process = module("process", "ITSM", "process");
        ModuleVo rdm = module("rdm", "RDM", "rdm");
        ModuleVo inspect = module("inspect", "巡检", "inspect");
        ModuleVo diagram = module("diagram", "Diagram", "diagram");
        diagram.setCommercial(true);
        List<ModuleVo> registered = List.of(cmdb, process, rdm, inspect, diagram);
        Map<String, List<String>> tenantGroups = (Map<String, List<String>>) field(TenantContext.class, "tenantModuleGroupListMap").get(null);
        Set<String> invalidModules = (Set<String>) field(ModuleUtil.class, "invalidatedModuleSet").get(null);
        boolean wasInvalid = invalidModules.contains("cmdb");
        ClassLoader originalLoader = Thread.currentThread().getContextClassLoader();

        try (URLClassLoader loader = new URLClassLoader(new URL[]{baseJar, cmdbJar, itsmJar, rdmJar}, originalLoader)) {
            Thread.currentThread().setContextClassLoader(loader);
            tenantGroups.put(TENANT_UUID, new ArrayList<>(List.of("cmdb", "process", "inspect", "diagram")));
            TenantContext.init(TENANT_UUID);
            registered.forEach(ModuleUtil::addModule);
            ModuleUtil.addInvalidatedModule("cmdb");

            TenantModuleVo changelog = new TenantModuleVo();
            changelog.setModuleId("cmdb");
            changelog.setVersion("2026-12-01");
            SearchModuleApi api = new SearchModuleApi();
            TenantMapper mapper = (TenantMapper) Proxy.newProxyInstance(TenantMapper.class.getClassLoader(),
                    new Class<?>[]{TenantMapper.class}, (proxy, method, arguments) -> {
                        assertEquals("getTenantModuleByTenantUuid", method.getName());
                        assertEquals(TENANT_UUID, arguments[0]);
                        return List.of(changelog);
                    });
            field(SearchModuleApi.class, "tenantMapper").set(api, mapper);

            Map<String, List<JSONObject>> existing = groups(api.myDoService(new JSONObject()));
            assertEquals(List.of("cmdb"), ids(existing.get("cmdb")));
            assertEquals(List.of("process"), ids(existing.get("process")));

            JSONObject params = new JSONObject();
            params.put("includeCommercial", "true");
            Map<String, List<JSONObject>> inventory = groups(api.myDoService(params));
            assertEquals(List.of("cmdb", "cmdb-commercial"), ids(inventory.get("cmdb")));
            assertEquals(List.of("process", "itsm-commercial"), ids(inventory.get("process")));
            assertEquals(List.of("inspect"), ids(inventory.get("inspect")));
            assertFalse(inventory.containsKey("rdm"));

            JSONObject base = inventory.get("cmdb").get(0);
            assertTrue(base.getBooleanValue("hasInitialData"));
            assertEquals("2026-12-01", base.getString("changelogVersion"));
            assertNull(cmdb.getChangelogVersion());
            assertNull(ModuleUtil.getModuleById("cmdb-commercial"));
            JSONObject extension = inventory.get("cmdb").get(1);
            assertEquals("CMDB", extension.getString("name"));
            assertTrue(extension.getBooleanValue("commercial"));
            assertTrue(extension.getBooleanValue("commercialExtension"));
            assertFalse(extension.getBooleanValue("hasInitialData"));
            assertEquals("2026-11-26", extension.getString("changelogVersion"));
            assertEquals("4.1.0-SNAPSHOT", extension.getString("version"));
            assertEquals(PACKAGED_AT, extension.getLongValue("lastModified"));
            assertEquals("4.2.1", inventory.get("process").get(1).getString("version"));
            assertNull(inventory.get("process").get(1).getString("changelogVersion"));
            JSONObject standalone = inventory.get("diagram").get(0);
            assertTrue(standalone.getBooleanValue("commercial"));
            assertNull(standalone.getBoolean("commercialExtension"));
            verifyChangelogs();
        } finally {
            Thread.currentThread().setContextClassLoader(originalLoader);
            TenantContext.get().release();
            TenantContext.removeTenantCache(TENANT_UUID);
            if (UserContext.get() != null) {
                UserContext.get().release();
            }
            registered.forEach(ModuleUtil::removeModule);
            if (!wasInvalid) {
                invalidModules.remove("cmdb");
            }
        }
    }

    /** 校验日志接口沿用模块管理权限，并且只读取所请求商业 JAR 的资源。 */
    private void verifyChangelogs() throws Exception {
        SearchChangeLogVersionApi searchApi = new SearchChangeLogVersionApi();
        GetChangeLogVersionApi getApi = new GetChangeLogVersionApi();
        JSONObject detail = JSON.parseObject("{\"moduleId\":\"cmdb-commercial\",\"date\":\"2026-10-13\"}");
        assertThrows(PermissionDeniedException.class, () -> searchApi.myDoService(detail));
        assertThrows(PermissionDeniedException.class, () -> getApi.myDoService(detail));

        UserVo admin = new UserVo();
        admin.setUuid("module-search-test-admin");
        admin.setIsSuperAdmin(true);
        UserContext.init(admin, new AuthenticationInfoVo(admin.getUuid()), "+08:00");
        JSONObject search = (JSONObject) searchApi.myDoService(detail);
        assertEquals(List.of("2026-11-26", "2026-10-13"), search.getJSONArray("versionList").toJavaList(String.class));
        JSONObject sql = (JSONObject) getApi.myDoService(detail);
        assertEquals(List.of("-- 商业 SQL"), sql.getJSONArray("neatlogic_tenant").toJavaList(String.class));
        detail.put("date", "2026-11-26");
        JSONObject notes = JSON.parseObject(JSON.toJSONString(getApi.myDoService(detail)));
        assertEquals("功能", notes.getJSONObject("version").getJSONArray("content").getJSONObject(0).getString("type"));

        detail.put("moduleId", "rdm-commercial");
        JSONObject inactive = (JSONObject) searchApi.myDoService(detail);
        assertTrue(inactive.getJSONArray("versionList").isEmpty());
        assertTrue(((JSONObject) getApi.myDoService(detail)).isEmpty());
    }

    /** 构造包含定位资源和可选 Maven 元数据的商业 JAR，类内容无需可执行。 */
    private URL createCommercialJar(Path directory, String moduleId, String artifactModuleName, String fileVersion,
                                    String mavenVersion, Map<String, String> changelogs) throws Exception {
        String artifactId = "neatlogic-" + artifactModuleName + "-commercial";
        Path path = directory.resolve(artifactId + "-" + fileVersion + ".jar");
        Map<String, String> entries = new HashMap<>();
        entries.put("neatlogic/module/" + moduleId + "/cs/utils/LicenseUtil.class", "");
        if (mavenVersion != null) {
            entries.put("META-INF/maven/com.neatlogic/" + artifactId + "/pom.properties", "version=" + mavenVersion);
        }
        changelogs.forEach((name, content) -> entries.put("neatlogic/resources/" + moduleId + "/" + name, content));
        return createJar(path, entries);
    }

    /** 写入独立的基础或商业测试归档。 */
    private URL createJar(Path path, Map<String, String> entries) throws Exception {
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(path))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        Files.setLastModifiedTime(path, FileTime.fromMillis(PACKAGED_AT));
        return path.toUri().toURL();
    }

    /** 生成租户模块列表中的框架注册项。 */
    private ModuleVo module(String id, String name, String group) {
        ModuleVo module = new ModuleVo(id, name, null, null, group, name, "1", null, null, null, false);
        module.setHasInitialData(false);
        return module;
    }

    /** 按 HTTP 响应的序列化字段核对模块，避免测试依赖内部 Vo 的字段名。 */
    private Map<String, List<JSONObject>> groups(Object result) {
        Map<String, List<JSONObject>> groups = new HashMap<>();
        for (JSONObject group : JSON.parseArray(JSON.toJSONString(result), JSONObject.class)) {
            groups.put(group.getString("group"), group.getJSONArray("moduleList").toJavaList(JSONObject.class));
        }
        return groups;
    }

    /** 按接口输出顺序提取模块标识。 */
    private List<String> ids(List<JSONObject> modules) {
        return modules.stream().map(module -> module.getString("id")).toList();
    }

    /** 在测试中短期替换租户上下文和 Mapper。 */
    private Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
