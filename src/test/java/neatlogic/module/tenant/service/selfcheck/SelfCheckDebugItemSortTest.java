/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the Sustainable Use License (SUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 */

package neatlogic.module.tenant.service.selfcheck;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.common.util.ModuleUtil;
import neatlogic.framework.dto.module.ModuleVo;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.restful.core.IApiComponent;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentFactory;
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.framework.restful.enums.ApiType;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;
import neatlogic.framework.selfcheck.core.ISelfCheckCleanupApi;
import neatlogic.framework.selfcheck.dto.SelfCheckScriptResultVo;
import neatlogic.framework.selfcheck.service.SelfCheckScriptService;
import neatlogic.module.tenant.dao.mapper.SelfCheckApiConfigMapper;
import neatlogic.module.tenant.dao.mapper.SelfCheckMapper;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunItemVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckRunVo;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckScenarioItemVo;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.MDC;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 验证未保存检查项经真实调试链路生成的入库快照排序，隔离数据库与目标调用。 */
public class SelfCheckDebugItemSortTest {
    private static final String TEST_TENANT = "selfcheck_debug_sort_test";
    private static final String TEST_MODULE = "selfcheck_debug_sort_test_module";
    private SelfCheckServiceImpl service;
    private SelfCheckRunItemVo insertedItem;
    private ApiVo apiVo;
    private ApiVo previousApi;
    private SelfCheckApiConfigVo config;
    private SelfCheckApiConfigServiceImpl configs;
    private ModuleVo moduleVo;
    private IApiComponent previousComponent;
    private Map<String, List<String>> tenantModuleCache;
    private List<String> previousTenantModules;
    private ThreadLocal<TenantContext> tenantContextHolder;
    private ThreadLocal<UserContext> userContextHolder;
    private TenantContext previousTenantContext;
    private UserContext previousUserContext;
    private Map<String, String> previousMdc;

    /** 安装独立租户、准入目标与持久化替身，入库检查项时立即停止以避免实际执行。 */
    @Before
    @SuppressWarnings("unchecked")
    public void setup() throws Exception {
        tenantContextHolder = (ThreadLocal<TenantContext>) field(TenantContext.class, "instance").get(null);
        userContextHolder = (ThreadLocal<UserContext>) field(UserContext.class, "instance").get(null);
        previousTenantContext = tenantContextHolder.get();
        previousUserContext = userContextHolder.get();
        previousMdc = MDC.getCopyOfContextMap();
        tenantModuleCache = (Map<String, List<String>>) field(TenantContext.class, "tenantModuleGroupListMap").get(null);
        previousTenantModules = tenantModuleCache.put(TEST_TENANT, new ArrayList<>(Collections.singletonList(TEST_MODULE)));
        TenantContext.init(TEST_TENANT);
        // 直接构造测试上下文，避免默认初始化触发租户时区等外部配置读取。
        Constructor<UserContext> constructor = UserContext.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        UserContext userContext = constructor.newInstance();
        userContext.setUserUuid("debug-sort-test-user");
        userContextHolder.set(userContext);

        Assert.assertNull(ModuleUtil.getModuleById(TEST_MODULE));
        moduleVo = new ModuleVo();
        moduleVo.setId(TEST_MODULE);
        moduleVo.setGroup(TEST_MODULE);
        ModuleUtil.addModule(moduleVo);
        DebugTargetApi target = new DebugTargetApi();
        apiVo = new ApiVo();
        apiVo.setToken(target.getToken());
        apiVo.setName(target.getName());
        apiVo.setHandlerName(target.getName());
        apiVo.setHandler(DebugTargetApi.class.getName());
        apiVo.setModuleId(TEST_MODULE);
        apiVo.setIsPrivate(true);
        apiVo.setType(ApiType.OBJECT.getValue());
        apiVo.setIsActive(1);
        previousApi = PrivateApiComponentFactory.getApiMap().put(apiVo.getToken(), apiVo);
        PrivateApiComponentFactory.getApiList().add(apiVo);
        previousComponent = PrivateApiComponentFactory.getComponentMap().put(apiVo.getHandler(), target);

        SelfCheckMapper mapper = (SelfCheckMapper) Proxy.newProxyInstance(SelfCheckMapper.class.getClassLoader(),
                new Class<?>[]{SelfCheckMapper.class}, (proxy, method, args) -> {
                    if ("insertRun".equals(method.getName())) {
                        ((SelfCheckRunVo) args[0]).setId(101L);
                        return 1;
                    }
                    if ("insertRunItem".equals(method.getName())) {
                        insertedItem = (SelfCheckRunItemVo) args[0];
                        throw new StopBeforeTargetExecution();
                    }
                    throw new AssertionError("不应调用其他持久化方法：" + method.getName());
                });
        SelfCheckScriptService scriptService = (SelfCheckScriptService) Proxy.newProxyInstance(
                SelfCheckScriptService.class.getClassLoader(), new Class<?>[]{SelfCheckScriptService.class},
                (proxy, method, args) -> {
                    if ("validate".equals(method.getName())) {
                        SelfCheckScriptResultVo result = new SelfCheckScriptResultVo();
                        result.setValid(true);
                        return result;
                    }
                    throw new AssertionError("测试不应执行验证脚本");
                });
        config = new SelfCheckApiConfigVo();
        config.setToken(apiVo.getToken());
        config.setHandler(apiVo.getHandler());
        config.setConfigMode(SelfCheckApiConfigVo.CUSTOM);
        config.setIsActive(1);
        config.setVersion(1);
        config.setRisk(SelfCheckRisk.READ_ONLY);
        config.setSensitiveParamPathList(new String[]{"privateField", "$.rows.mobile"});
        SelfCheckApiConfigMapper configMapper = (SelfCheckApiConfigMapper) Proxy.newProxyInstance(
                SelfCheckApiConfigMapper.class.getClassLoader(), new Class<?>[]{SelfCheckApiConfigMapper.class},
                (proxy, method, args) -> {
                    if ("getConfig".equals(method.getName())) {
                        return JSON.parseObject(JSON.toJSONString(config), SelfCheckApiConfigVo.class);
                    }
                    if ("getApiStatus".equals(method.getName())) {
                        return null;
                    }
                    if ("listInactiveTokens".equals(method.getName())) {
                        return Collections.emptyList();
                    }
                    if ("listConfigs".equals(method.getName())) {
                        return Collections.singletonList(config);
                    }
                    throw new AssertionError("不应调用其他配置持久化方法：" + method.getName());
                });
        configs = new SelfCheckApiConfigServiceImpl();
        field(SelfCheckApiConfigServiceImpl.class, "mapper").set(configs, configMapper);
        field(SelfCheckApiConfigServiceImpl.class, "scriptService").set(configs, scriptService);
        service = new SelfCheckServiceImpl();
        field(SelfCheckServiceImpl.class, "configService").set(service, configs);
        field(SelfCheckServiceImpl.class, "selfCheckMapper").set(service, mapper);
        field(SelfCheckServiceImpl.class, "selfCheckScriptService").set(service, scriptService);
    }

    /** 完整恢复注册表、租户缓存、线程上下文与日志上下文，避免污染同进程其他测试。 */
    @After
    public void teardown() {
        if (apiVo != null) {
            PrivateApiComponentFactory.getApiList().remove(apiVo);
            if (previousApi == null) {
                PrivateApiComponentFactory.getApiMap().remove(apiVo.getToken());
            } else {
                PrivateApiComponentFactory.getApiMap().put(apiVo.getToken(), previousApi);
            }
            if (previousComponent == null) {
                PrivateApiComponentFactory.getComponentMap().remove(apiVo.getHandler());
            } else {
                PrivateApiComponentFactory.getComponentMap().put(apiVo.getHandler(), previousComponent);
            }
        }
        if (moduleVo != null) {
            ModuleUtil.removeModule(moduleVo);
        }
        if (tenantModuleCache != null) {
            if (previousTenantModules == null) {
                tenantModuleCache.remove(TEST_TENANT);
            } else {
                tenantModuleCache.put(TEST_TENANT, previousTenantModules);
            }
        }
        restoreContext(tenantContextHolder, previousTenantContext);
        restoreContext(userContextHolder, previousUserContext);
        MDC.clear();
        if (previousMdc != null) {
            MDC.setContextMap(previousMdc);
        }
    }

    /** 普通接口缺省脚本使用调用成功语义，数组内每条记录都需要遮蔽。 */
    @Test
    public void shouldMaskArrayFieldsAndDefaultToCallSuccess() {
        JSONObject params = debugParams();
        params.remove("verifyScript");
        params.put("requestParam", JSON.parseObject("{\"privateField\":\"value\",\"rows\":[{\"mobile\":\"one\"},{\"mobile\":\"two\"}]}"));
        Assert.assertThrows(StopBeforeTargetExecution.class, () -> service.testItem(params));
        Assert.assertEquals("return true;", insertedItem.getVerifyScript());
        JSONObject snapshot = JSON.parseObject(insertedItem.getRequestSnapshot());
        Assert.assertEquals("******", snapshot.getString("privateField"));
        Assert.assertEquals("******", snapshot.getJSONArray("rows").getJSONObject(0).getString("mobile"));
        Assert.assertEquals("******", snapshot.getJSONArray("rows").getJSONObject(1).getString("mobile"));
        Assert.assertEquals("value", params.getJSONObject("requestParam").getString("privateField"));
    }

    /** 调试不能通过伪造停用状态绕过自检目标准入。 */
    @Test
    public void shouldRejectDisabledOrChangedTargetsBeforeInsert() {
        JSONObject params = debugParams();
        params.put("isActive", 0);
        config.setIsActive(0);
        Assert.assertThrows(ApiRuntimeException.class, () -> service.testItem(params));
        config.setIsActive(1);
        config.setHandler("changed");
        Assert.assertThrows(ApiRuntimeException.class, () -> service.testItem(params));
        config.setHandler(apiVo.getHandler());
        config.setRisk(SelfCheckRisk.SELF_CLEANING);
        Assert.assertThrows(ApiRuntimeException.class, () -> service.testItem(params));
        Assert.assertNull(insertedItem);
    }

    /** 目标列表仅返回当前启用的配置，停用后不能通过默认值重新选中。 */
    @Test
    public void shouldFilterTargetListByEffectiveConfig() {
        IApiComponent component = (IApiComponent) Proxy.newProxyInstance(IApiComponent.class.getClassLoader(),
                new Class<?>[]{IApiComponent.class}, (proxy, method, args) -> new JSONObject());
        PrivateApiComponentFactory.getComponentMap().put(apiVo.getHandler(), component);
        JSONObject search = new JSONObject();
        search.put("keyword", apiVo.getToken());
        JSONObject result = service.searchTarget(search);
        Assert.assertEquals(1, result.getIntValue("rowNum"));
        JSONObject api = result.getJSONArray("tbodyList").getJSONObject(0).getJSONArray("apiList").getJSONObject(0);
        Assert.assertEquals("return true;", api.getString("defaultScript"));
        config.setIsActive(0);
        search.put("defaultValue", Collections.singletonList(apiVo.getToken()));
        Assert.assertTrue(service.searchTarget(search).getJSONArray("tbodyList").isEmpty());
    }

    /** 验证相同预检快照只能在配置和处理器均未变化时调用。 */
    @Test
    public void shouldCheckVersionBeforeEachInvocation() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        config.setRisk(SelfCheckRisk.SELF_CLEANING);
        IApiComponent component = (IApiComponent) Proxy.newProxyInstance(IApiComponent.class.getClassLoader(),
                new Class<?>[]{IApiComponent.class, ISelfCheckCleanupApi.class}, (proxy, method, args) -> {
                    if ("cleanup".equals(method.getName())) {
                        cleanups.incrementAndGet();
                    }
                    if ("doService".equals(method.getName())) {
                        calls.incrementAndGet();
                        return new JSONObject();
                    }
                    return null;
                });
        PrivateApiComponentFactory.getComponentMap().put(apiVo.getHandler(), component);
        SelfCheckApiTarget expected = configs.resolve(apiVo.getToken());
        SelfCheckRunVo run = new SelfCheckRunVo();
        run.setId(101L);
        run.setTriggerType("DEBUG");
        SelfCheckRunItemVo result = new SelfCheckRunItemVo();
        result.setId(102L);
        SelfCheckScenarioItemVo item = new SelfCheckScenarioItemVo();
        item.setApiToken(apiVo.getToken());
        item.setRequestParamObj(new JSONObject());
        Method invoke = SelfCheckServiceImpl.class.getDeclaredMethod("invokeTarget", SelfCheckRunVo.class,
                SelfCheckRunItemVo.class, SelfCheckScenarioItemVo.class, SelfCheckApiTarget.class, AtomicBoolean.class);
        invoke.setAccessible(true);
        AtomicBoolean invoked = new AtomicBoolean();
        Object completed = invoke.invoke(service, run, result, item, expected, invoked);
        Assert.assertTrue(invoked.get());
        invoked.set(false);
        config.setVersion(2);
        InvocationTargetException error = Assert.assertThrows(InvocationTargetException.class,
                () -> invoke.invoke(service, run, result, item, expected, invoked));
        Assert.assertTrue(error.getCause() instanceof ApiRuntimeException);
        Assert.assertFalse(invoked.get());
        Assert.assertEquals(1, calls.get());

        // 接口已停用时仍要通过预检时的组件清理先前已执行的操作。
        config.setIsActive(0);
        PrivateApiComponentFactory.getComponentMap().remove(apiVo.getHandler());
        Method cleanup = SelfCheckServiceImpl.class.getDeclaredMethod("cleanupTarget", SelfCheckRunVo.class,
                SelfCheckRunItemVo.class, SelfCheckScenarioItemVo.class, completed.getClass(), Date.class,
                Throwable.class, SelfCheckApiTarget.class);
        cleanup.setAccessible(true);
        cleanup.invoke(service, run, result, item, completed, null, null, expected);
        Assert.assertEquals(1, cleanups.get());
    }

    /** 新建检查项未传排序时，执行快照必须按第一项入库。 */
    @Test
    public void shouldDefaultMissingSortBeforeInsertingDebugItem() {
        assertInsertedSort(debugParams(), 1);
    }

    /** 客户端显式传入空排序时，行为与缺省字段保持一致。 */
    @Test
    public void shouldDefaultExplicitNullSortBeforeInsertingDebugItem() {
        JSONObject params = debugParams();
        params.put("sort", null);
        assertInsertedSort(params, 1);
    }

    /** 只为空排序补值，不覆盖已存在的零值或正整数。 */
    @Test
    public void shouldPreserveExistingDebugSort() {
        for (int sort : new int[]{0, 7}) {
            JSONObject params = debugParams();
            params.put("sort", sort);
            assertInsertedSort(params, sort);
        }
    }

    /** 在真实 Mapper 边界验证排序及快照内容，并确认尚未调用目标接口。 */
    private void assertInsertedSort(JSONObject params, int expectedSort) {
        insertedItem = null;
        Assert.assertThrows(StopBeforeTargetExecution.class, () -> service.testItem(params));
        Assert.assertNotNull(insertedItem);
        Assert.assertEquals(Integer.valueOf(expectedSort), insertedItem.getSort());
        Assert.assertEquals(Long.valueOf(101L), insertedItem.getRunId());
        Assert.assertNull(insertedItem.getScenarioItemId());
        Assert.assertEquals("调试排序测试目标", insertedItem.getItemName());
        Assert.assertEquals(DebugTargetApi.TOKEN, insertedItem.getApiToken());
        Assert.assertEquals("return false;", insertedItem.getVerifyScript());
        Assert.assertEquals(1, JSON.parseObject(insertedItem.getRequestSnapshot()).getIntValue("pageSize"));
        Assert.assertEquals(1, params.getJSONObject("requestParam").getIntValue("pageSize"));
    }

    /** 构造与新建检查项调试相同的最小请求。 */
    private JSONObject debugParams() {
        JSONObject params = new JSONObject();
        params.put("apiToken", DebugTargetApi.TOKEN);
        params.put("verifyScript", "return false;");
        params.put("requestParam", JSON.parseObject("{\"pageSize\":1}"));
        return params;
    }

    /** 仅测试通过反射访问既有字段，不扩展生产装配接口。 */
    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** 恢复原线程状态，原本为空时移除测试状态。 */
    private static <T> void restoreContext(ThreadLocal<T> holder, T original) {
        if (holder != null) {
            if (original == null) {
                holder.remove();
            } else {
                holder.set(original);
            }
        }
    }

    /** 标记已到达执行快照入库点，随后无需执行目标或脚本。 */
    private static class StopBeforeTargetExecution extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** 只提供准入元数据，任何真实调用均令测试失败。 */
    public static class DebugTargetApi extends PrivateApiComponentBase {
        private static final String TOKEN = "demo/test/debug-sort-target";

        /** 返回独立测试目标标识。 */
        @Override
        public String getToken() { return TOKEN; }

        /** 返回无需语言资源加载的测试目标名称。 */
        @Override
        public String getName() { return "调试排序测试目标"; }

        /** 快照入库前后均不应实际执行目标查询。 */
        @Override
        public Object myDoService(JSONObject params) {
            throw new AssertionError("测试不应执行真实目标接口");
        }
    }
}
