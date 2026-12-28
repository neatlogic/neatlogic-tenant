package neatlogic.module.tenant.api.matrix;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.thread.ModuleInitApplicationListener;
import neatlogic.framework.asynchronization.threadlocal.InputFromContext;
import neatlogic.framework.asynchronization.threadlocal.RequestContext;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.common.constvalue.InputFrom;
import neatlogic.framework.dto.AuthenticationInfoVo;
import neatlogic.framework.dto.UserVo;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.matrix.core.IMatrixDataSourceHandler;
import neatlogic.framework.matrix.core.MatrixDataSourceHandlerFactory;
import neatlogic.framework.matrix.dao.mapper.MatrixMapper;
import neatlogic.framework.matrix.dto.MatrixAttributeVo;
import neatlogic.framework.matrix.dto.MatrixDataVo;
import neatlogic.framework.matrix.dto.MatrixVo;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static org.junit.Assert.*;

/** 用内存矩阵走完整 API，避免依赖租户数据库或修改实际配置。 */
public class MatrixColumnDataSearchForBatchApiTest {
    @Rule
    public final Timeout timeout = Timeout.seconds(20);

    private static final String TYPE = "test-forbatch";
    private final MatrixColumnDataSearchForBatchApi api = new MatrixColumnDataSearchForBatchApi();
    private final Logger logger = (Logger) LoggerFactory.getLogger(MatrixColumnDataSearchForBatchApi.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private Map<String, IMatrixDataSourceHandler> handlers;
    private Consumer<String> onQuery = uuid -> {};

    @BeforeClass
    public static void openModuleBarrier() {
        // 单元测试不启动 Spring，放行 BatchRunner 工作线程等待的模块初始化屏障。
        Phaser phaser = ModuleInitApplicationListener.getModuleinitphaser();
        if (phaser.getPhase() == 0 && phaser.getRegisteredParties() == 0) {
            phaser.register();
            phaser.arrive();
        }
    }

    @Before
    @SuppressWarnings("unchecked")
    public void setup() throws Exception {
        initContext("tenantA");
        Field field = MatrixColumnDataSearchForBatchApi.class.getDeclaredField("matrixMapper");
        field.setAccessible(true);
        field.set(api, proxy(MatrixMapper.class, (name, args) -> {
            MatrixVo matrix = new MatrixVo();
            matrix.setUuid((String) args[0]);
            matrix.setType(TYPE);
            return matrix;
        }));
        Field registry = MatrixDataSourceHandlerFactory.class.getDeclaredField("map");
        registry.setAccessible(true);
        handlers = (Map<String, IMatrixDataSourceHandler>) registry.get(null);
        handlers.put(TYPE, proxy(IMatrixDataSourceHandler.class, (name, args) -> {
            if ("getAttributeList".equals(name)) {
                MatrixAttributeVo attribute = new MatrixAttributeVo();
                attribute.setUuid("attr");
                return List.of(attribute);
            }
            assertEquals("searchTableDataNew", name);
            MatrixDataVo data = (MatrixDataVo) args[0];
            onQuery.accept(data.getMatrixUuid());
            JSONObject item = new JSONObject().fluentPut("text", "sample-private-text")
                    .fluentPut("value", data.getMatrixUuid());
            return List.of(Map.of("attr", item));
        }));
        logs.start();
        logger.addAppender(logs);
    }

    private static <T> T proxy(Class<T> type, java.util.function.BiFunction<String, Object[], Object> action) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (obj, method, args) -> action.apply(method.getName(), args)));
    }

    private static void initContext(String tenant) {
        TenantContext.init(tenant);
        RequestContext.init(null).setUrl("/" + tenant);
        UserContext.init(new UserVo(tenant, tenant, tenant), new AuthenticationInfoVo(tenant), "+08:00");
        InputFromContext.init(InputFrom.PAGE);
    }

    private static void releaseContext() {
        InputFromContext.get().release();
        UserContext.get().release();
        RequestContext.get().release();
        TenantContext.get().release();
    }

    @After
    public void cleanup() {
        logger.detachAppender(logs);
        logs.stop();
        if (handlers != null) handlers.remove(TYPE);
        releaseContext();
    }

    private JSONArray batch(String... ids) throws Exception {
        JSONArray params = new JSONArray();
        for (String id : ids) {
            JSONArray values = new JSONArray();
            values.add("sample-private-text");
            values.add("missing");
            values.add(new JSONObject().fluentPut("text", "direct").fluentPut("value", "v"));
            params.add(new JSONObject().fluentPut("matrixUuid", id).fluentPut("textField", "attr")
                    .fluentPut("valueField", "attr").fluentPut("defaultValue", values));
        }
        JSONObject output = (JSONObject) api.myDoService(new JSONObject().fluentPut("searchParamList", params));
        return output.getJSONArray("tbodyList");
    }

    @Test
    public void singleQueryAlsoUsesSharedPool() throws Exception {
        Thread caller = Thread.currentThread();
        onQuery = id -> {
            assertNotSame(caller, Thread.currentThread());
            assertEquals("MatrixForBatch", Thread.currentThread().getName());
        };
        assertEquals(1, batch("single").size());
    }

    @Test
    public void preservesInputOrderWhenLaterQueriesOvertakeFirst() throws Exception {
        String[] ids = {"a", "b", "c", "d", "e"};
        Thread caller = Thread.currentThread();
        CountDownLatch fifth = new CountDownLatch(1);
        onQuery = id -> {
            assertNotSame(caller, Thread.currentThread());
            if ("e".equals(id)) fifth.countDown();
            if ("a".equals(id)) await(fifth);
        };
        JSONArray parallel = batch(ids);
        assertEquals(ids.length, parallel.size());
        for (int i = 0; i < ids.length; i++) {
            JSONObject row = parallel.getJSONObject(i);
            assertEquals(ids[i], row.getString("matrixUuid"));
            JSONArray matches = row.getJSONArray("dataList");
            assertEquals(2, matches.size());
            assertEquals("v", matches.getJSONObject(0).getString("value"));
            assertEquals(ids[i], matches.getJSONObject(1).getString("value"));
        }
        List<String> messages = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertTrue(messages.stream().anyMatch(m -> m.contains("queryCount=5 taskCount=5 peak=")
                && m.contains("totalMs=") && m.contains("slowestIndex=") && m.contains("success=true")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("index=4") && m.contains("startDelayMs=") && m.contains("costMs=")));
        assertFalse(messages.stream().anyMatch(m -> m.contains("sample-private-text")));
    }

    @Test
    public void executesAllFiftyQueriesOnceAndReturnsInOrder() throws Exception {
        String[] ids = new String[50];
        Arrays.setAll(ids, i -> "matrix-" + i);
        Set<String> executed = ConcurrentHashMap.newKeySet();
        onQuery = id -> assertTrue("Duplicate query: " + id, executed.add(id));
        JSONArray results = batch(ids);
        assertEquals(Set.of(ids), executed);
        assertEquals(ids.length, results.size());
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], results.getJSONObject(i).getString("matrixUuid"));
        }
        assertTrue(logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("queryCount=50 taskCount=50")));
    }

    @Test
    public void noMatchesKeepTheirPositionAndInvalidInputStopsBeforeSubmitting() throws Exception {
        JSONArray params = new JSONArray();
        for (String id : List.of("first", "last")) {
            JSONArray values = new JSONArray();
            values.add("not-found");
            params.add(new JSONObject().fluentPut("matrixUuid", id).fluentPut("textField", "attr")
                    .fluentPut("valueField", "attr").fluentPut("defaultValue", values));
        }
        JSONObject request = new JSONObject().fluentPut("searchParamList", params);
        JSONArray results = ((JSONObject) api.myDoService(request)).getJSONArray("tbodyList");
        assertEquals(2, results.size());
        for (int i = 0; i < results.size(); i++) {
            assertEquals(params.getJSONObject(i).getString("matrixUuid"), results.getJSONObject(i).getString("matrixUuid"));
            assertTrue(results.getJSONObject(i).getJSONArray("dataList").isEmpty());
        }
        params.getJSONObject(1).remove("valueField");
        onQuery = id -> fail("Invalid batch must not submit queries");
        assertThrows(ParamNotExistsException.class, () -> api.myDoService(request));
        assertTrue(logs.list.get(logs.list.size() - 1).getFormattedMessage().contains("taskCount=0"));
    }

    @Test
    public void concurrentRequestsKeepTheirOwnTenantUserAndSource() throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(2);
        CountDownLatch started = new CountDownLatch(4);
        onQuery = tenant -> {
            started.countDown();
            await(started);
            assertEquals(tenant, TenantContext.get().getTenantUuid());
            assertEquals(tenant, UserContext.get().getUserUuid());
            assertEquals(tenant, UserContext.get().getAuthenticationInfoVo().getUserUuid());
            assertEquals("/" + tenant, RequestContext.get().getUrl());
            assertEquals(InputFrom.PAGE.getValue(), InputFromContext.get().getInputFrom());
        };
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (String tenant : List.of("one", "two")) {
                results.add(callers.submit(() -> {
                    initContext(tenant);
                    try {
                        return batch(tenant, tenant, tenant, tenant, tenant).size();
                    } finally {
                        releaseContext();
                    }
                }));
            }
            for (Future<Integer> future : results) assertEquals(5, future.get(10, TimeUnit.SECONDS).intValue());
            assertEquals("tenantA", TenantContext.get().getTenantUuid());
        } finally {
            callers.shutdownNow();
        }
    }

    @Test
    public void workerFailureIsReportedOnlyAfterOtherQueriesFinish() throws Exception {
        IllegalStateException error = new IllegalStateException("query failed");
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        onQuery = id -> {
            started.countDown();
            if ("failed".equals(id)) throw error;
            await(release);
        };
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<JSONArray> result = caller.submit(() -> {
                initContext("tenantA");
                try {
                    return batch("failed", "slow");
                } finally {
                    releaseContext();
                }
            });
            await(started);
            assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            ExecutionException ex = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            assertSame(error, ex.getCause());
        } finally {
            release.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    public void rethrowsOriginalFailureInInputOrder() {
        IllegalArgumentException first = new IllegalArgumentException("first failure");
        CountDownLatch second = new CountDownLatch(1);
        onQuery = id -> {
            if ("a".equals(id)) {
                await(second);
                throw first;
            }
            second.countDown();
            throw new IllegalStateException("second failure");
        };
        assertSame(first, assertThrows(IllegalArgumentException.class, () -> batch("a", "b")));
        assertTrue(logs.list.get(logs.list.size() - 1).getFormattedMessage().contains("success=false"));
    }

    @Test
    public void interruptedWaitCannotReturnPartialResults() {
        Thread caller = Thread.currentThread();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        onQuery = id -> {
            caller.interrupt();
            try {
                await(release);
            } finally {
                exited.countDown();
            }
        };
        try {
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> batch("slow"));
            assertTrue(error.getMessage().contains("before all queries completed"));
        } finally {
            release.countDown();
            await(exited);
        }
    }

    @Test
    public void emptyListSkipsBatchRunner() throws Exception {
        onQuery = id -> fail();
        assertTrue(batch().isEmpty());
        assertTrue(logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("queryCount=0 taskCount=0")));
    }

    @Test
    public void emptyElementsDoNotInvokeMatrixQueries() throws Exception {
        JSONArray params = new JSONArray();
        params.add(null);
        params.add(new JSONObject());
        onQuery = id -> fail();
        JSONObject result = (JSONObject) api.myDoService(new JSONObject().fluentPut("searchParamList", params));
        assertTrue(result.getJSONArray("tbodyList").isEmpty());
        assertTrue(logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("queryCount=0 taskCount=2")));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
