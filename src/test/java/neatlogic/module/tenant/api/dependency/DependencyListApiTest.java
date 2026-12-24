package neatlogic.module.tenant.api.dependency;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.dependency.constvalue.FrameworkFromType;
import neatlogic.framework.dependency.core.DefaultDependencyHandlerBase;
import neatlogic.framework.dependency.core.DependencyHandlerFactory;
import neatlogic.framework.dependency.core.DependencyManager;
import neatlogic.framework.dependency.core.IDependencyHandler;
import neatlogic.framework.dependency.core.IFromType;
import neatlogic.framework.dependency.dto.DependencyInfoVo;
import neatlogic.framework.dependency.dto.DependencyVo;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DependencyListApiTest {
    private static final IFromType TYPE = FrameworkFromType.MATRIX;

    @Test
    public void mergesNamesAndKeepsRawCountsEvenWhenDetailsAreEmpty() throws Exception {
        JSONObject response = query(List.of(handler("shared", 100, true), handler("shared", 1, true),
                handler("other", 1, true), handler("unused", 0, true), handler("excluded", 8, false)));

        assertEquals(Map.of("shared", 101, "other", 1, "unused", 0), response.get("dependencyHandler2CountMap"));
        assertEquals(102, response.getIntValue("rowNum"));
        assertEquals(11, response.getIntValue("pageCount"));
        assertTrue(response.getJSONArray("list").isEmpty());
    }

    @Test
    public void countsEveryRegistrationOfTheSameInstance() throws Exception {
        IDependencyHandler repeated = handler("shared", 50, true);
        JSONObject response = query(List.of(repeated, repeated, handler("other", 2, true)));
        assertEquals(Map.of("shared", 100, "other", 2), response.get("dependencyHandler2CountMap"));
        assertEquals(102, response.getIntValue("rowNum"));
    }

    @Test
    public void retainsZeroCountsAndReturnsEmptyObjectWithoutHandlers() throws Exception {
        JSONObject response = query(List.of(handler("unused", 0, true)));
        assertEquals(Map.of("unused", 0), response.get("dependencyHandler2CountMap"));
        assertEquals(0, response.getIntValue("rowNum"));
        assertEquals(0, response.getIntValue("pageCount"));
        assertTrue(response.getJSONArray("list").isEmpty());
        assertEquals(Map.of(), query(List.of()).get("dependencyHandler2CountMap"));
    }

    @SuppressWarnings("unchecked")
    private JSONObject query(List<IDependencyHandler> handlers) throws Exception {
        Map<IFromType, List<IDependencyHandler>> registry = (Map<IFromType, List<IDependencyHandler>>)
                ReflectionTestUtils.getField(DependencyHandlerFactory.class, "calleeHandlerListMap");
        List<IDependencyHandler> previous = registry.put(TYPE, handlers);
        try {
            JSONObject request = new JSONObject();
            request.put("calleeType", TYPE.getValue());
            request.put("id", 42L);
            request.put("currentPage", 1);
            request.put("pageSize", 10);
            JSONObject response = (JSONObject) new DependencyListApi().myDoService(request);
            assertEquals(DependencyManager.getDependencyCount(TYPE, 42L), response.getIntValue("rowNum"));
            return response;
        } finally {
            if (previous == null) {
                registry.remove(TYPE);
            } else {
                registry.put(TYPE, previous);
            }
        }
    }

    private IDependencyHandler handler(String name, int count, boolean canBeLifted) {
        return new DefaultDependencyHandlerBase() {
            @Override
            public String getHandler() {
                return name;
            }

            @Override
            public IFromType getFromType() {
                return TYPE;
            }

            @Override
            public boolean canBeLifted() {
                return canBeLifted;
            }

            @Override
            public int getDependencyCount(Object from) {
                return count;
            }

            @Override
            public List<DependencyInfoVo> getDependencyList(Object from, int startNum, int pageSize) {
                return List.of();
            }

            @Override
            protected DependencyInfoVo parse(DependencyVo dependencyVo) {
                return null;
            }
        };
    }
}
