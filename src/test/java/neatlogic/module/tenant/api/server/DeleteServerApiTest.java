package neatlogic.module.tenant.api.server;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.RequestContext;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.core.AuthActionChecker;
import neatlogic.framework.auth.label.ADMIN;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.dao.mapper.UserMapper;
import neatlogic.framework.dto.AuthenticationInfoVo;
import neatlogic.framework.dto.UserVo;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.exception.type.ParamIrregularException;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.exception.type.PermissionDeniedException;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.dto.ApiVo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.*;

/** 使用 Mapper 替身和真实权限入口验证删除行为，不连接业务数据库。 */
public class DeleteServerApiTest {
    private final DeleteServerApi api = new DeleteServerApi();
    private final List<String> calls = new ArrayList<>();
    private int originalServerId;
    private boolean exists = true;
    private String status = ServerClusterVo.STOP;
    private boolean restoreHeartbeatBeforeDelete;
    private boolean failCounterCleanup;
    private int counters = 2;

    /** 初始化隔离的节点和请求语言，并仅替换当前测试接口的 Mapper。 */
    @Before
    public void setup() throws Exception {
        originalServerId = Config.SCHEDULE_SERVER_ID;
        Config.SCHEDULE_SERVER_ID = 1;
        RequestContext.init((RequestContext) null).setLocale(Locale.CHINESE);
        ServerMapper mapper = (ServerMapper) Proxy.newProxyInstance(ServerMapper.class.getClassLoader(),
                new Class<?>[]{ServerMapper.class}, (proxy, method, args) -> {
                    calls.add(method.getName());
                    assertEquals(Integer.valueOf(27), args[0]);
                    switch (method.getName()) {
                        case "deleteStoppedServerByServerId":
                            if (restoreHeartbeatBeforeDelete) {
                                status = ServerClusterVo.STARTUP;
                            }
                            if (exists && ServerClusterVo.STOP.equals(status)) {
                                exists = false;
                                return 1;
                            }
                            return 0;
                        case "getServerLockByServerId":
                            if (!exists) {
                                return null;
                            }
                            ServerClusterVo server = new ServerClusterVo();
                            server.setServerId(27);
                            server.setStatus(status);
                            return server;
                        case "deleteCounterByServerId":
                            if (failCounterCleanup) {
                                throw new IllegalStateException("counter cleanup failed");
                            }
                            int deleted = counters;
                            counters = 0;
                            return deleted;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
        Field field = DeleteServerApi.class.getDeclaredField("serverMapper");
        field.setAccessible(true);
        field.set(api, mapper);
    }

    /** 恢复全局节点配置和线程上下文，避免影响其他测试。 */
    @After
    public void cleanup() {
        Config.SCHEDULE_SERVER_ID = originalServerId;
        RequestContext.get().release();
        if (UserContext.get() != null) {
            UserContext.get().release();
        }
    }

    /** 停机节点先删除注册信息，再独立清理计数。 */
    @Test
    public void deletesStoppedNodeAndCounters() throws Exception {
        assertNull(api.myDoService(parameter(27)));
        assertFalse(exists);
        assertEquals(0, counters);
        assertEquals(Arrays.asList("deleteStoppedServerByServerId", "deleteCounterByServerId"), calls);
    }

    /** 无论页面展示什么状态，数据库条件删除拒绝运行节点后不能清理计数。 */
    @Test
    public void rejectsRunningNodeWithoutCleaningCounters() {
        status = ServerClusterVo.STARTUP;
        ApiRuntimeException error = assertThrows(ApiRuntimeException.class, () -> api.myDoService(parameter(27)));
        assertTrue(error.getMessage().contains("不是停机状态"));
        assertTrue(exists);
        assertEquals(2, counters);
        assertEquals(Arrays.asList("deleteStoppedServerByServerId", "getServerLockByServerId"), calls);
    }

    /** 页面仍显示停机但删除前恢复心跳时，条件删除结果决定拒绝。 */
    @Test
    public void rejectsNodeThatRecoversBeforeConditionalDelete() {
        restoreHeartbeatBeforeDelete = true;
        assertThrows(ApiRuntimeException.class, () -> api.myDoService(parameter(27)));
        assertTrue(exists);
        assertEquals(ServerClusterVo.STARTUP, status);
        assertEquals(2, counters);
        assertFalse(calls.contains("deleteCounterByServerId"));
    }

    /** 当前处理请求节点即使被误标记停机，也不能删除自身。 */
    @Test
    public void rejectsCurrentNodeBeforeMapperAccess() {
        ApiRuntimeException error = assertThrows(ApiRuntimeException.class, () -> api.myDoService(parameter(1)));
        assertTrue(error.getMessage().contains("当前处理请求"));
        assertTrue(calls.isEmpty());
    }

    /** 重复删除和已不存在节点均继续清理残余计数，返回成功。 */
    @Test
    public void repeatedDeleteIsIdempotent() throws Exception {
        api.myDoService(parameter("27"));
        calls.clear();
        assertNull(api.myDoService(parameter(27)));
        assertEquals(Arrays.asList("deleteStoppedServerByServerId", "getServerLockByServerId", "deleteCounterByServerId"), calls);
        assertFalse(exists);
        assertEquals(0, counters);
    }

    /** MEMORY 清理失败不能伪装成功，节点已删除后重试仍能完成清理。 */
    @Test
    public void cleanupFailureCanBeRetriedAfterNodeDeletion() throws Exception {
        failCounterCleanup = true;
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> api.myDoService(parameter(27)));
        assertEquals("counter cleanup failed", error.getMessage());
        assertFalse(exists);
        assertEquals(2, counters);
        failCounterCleanup = false;
        assertNull(api.myDoService(parameter(27)));
        assertEquals(0, counters);
    }

    /** 不允许空值、缺失、小数和越界数值通过转换截断后误删其他节点。 */
    @Test
    public void rejectsInvalidServerIdsBeforeMapperAccess() {
        assertThrows(ParamNotExistsException.class, () -> api.myDoService(new JSONObject()));
        for (Object value : Arrays.asList(null, "", " ")) {
            assertThrows(ParamNotExistsException.class, () -> api.myDoService(parameter(value)));
        }
        for (Object value : Arrays.asList(2147483648L, -2147483649L, new BigDecimal("27.5"), "27.0", "invalid", true)) {
            assertThrows(ParamIrregularException.class, () -> api.myDoService(parameter(value)));
        }
        assertTrue(calls.isEmpty());
    }

    /** 接口注册保持 ADMIN 私有删除约定，参数类型与数据库 int 一致。 */
    @Test
    public void declaresAdministratorDeleteApiAndRequiredIntegerParameter() throws Exception {
        assertEquals("server/delete", api.getToken());
        assertEquals(ADMIN.class, DeleteServerApi.class.getAnnotation(AuthAction.class).action());
        assertEquals(OperationTypeEnum.DELETE, DeleteServerApi.class.getAnnotation(OperationType.class).type());
        Param[] parameters = DeleteServerApi.class.getMethod("myDoService", JSONObject.class).getAnnotation(Input.class).value();
        assertEquals(1, parameters.length);
        assertEquals("serverId", parameters[0].name());
        assertEquals(ApiParamType.INTEGER, parameters[0].type());
        assertTrue(parameters[0].isRequired());
    }

    /** 真实 API 模板和权限校验器在调用 Mapper 前拒绝普通用户。 */
    @Test
    public void rejectsNonAdministratorThroughActualApiTemplate() throws Exception {
        Field field = AuthActionChecker.class.getDeclaredField("userMapper");
        field.setAccessible(true);
        Object original = field.get(null);
        field.set(null, Proxy.newProxyInstance(UserMapper.class.getClassLoader(), new Class<?>[]{UserMapper.class},
                (proxy, method, args) -> Collections.emptyList()));
        try {
            initUser(false);
            ApiVo apiVo = new ApiVo();
            apiVo.setToken(api.getToken());
            apiVo.setModuleId("tenant");
            apiVo.setNeedAudit(0);
            apiVo.setIsActive(1);
            assertThrows(PermissionDeniedException.class, () -> api.doService(apiVo, parameter(27), null));
            assertTrue(calls.isEmpty());
            initUser(true);
            assertTrue(AuthActionChecker.check(DeleteServerApi.class.getAnnotation(AuthAction.class).action()));
        } finally {
            field.set(null, original);
        }
    }

    /** 英文环境使用模块翻译，错误信息包含节点 ID。 */
    @Test
    public void rendersEnglishRejectionMessage() {
        RequestContext.get().setLocale(Locale.ENGLISH);
        status = ServerClusterVo.STARTUP;
        ApiRuntimeException error = assertThrows(ApiRuntimeException.class, () -> api.myDoService(parameter(27)));
        assertTrue(error.getMessage().contains("Server node 27 is not stopped"));
    }

    /** 构造真实用户上下文供 AuthActionChecker 复用。 */
    private void initUser(boolean administrator) {
        UserVo user = new UserVo();
        user.setUuid("server-delete-test-user");
        user.setUserId("server-delete-test-user");
        user.setIsSuperAdmin(administrator);
        user.setAuthorization("server-delete-test-authorization");
        UserContext.init(user, new AuthenticationInfoVo(user.getUuid()), "+08:00");
    }

    /** 保留原始 JSON 参数类型，覆盖数字、字符串及空值场景。 */
    private JSONObject parameter(Object serverId) {
        JSONObject parameter = new JSONObject();
        parameter.put("serverId", serverId);
        return parameter;
    }
}
