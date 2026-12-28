package neatlogic.module.tenant.api.matrix;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.RequestContext;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.NoAuth;
import neatlogic.framework.batch.BatchRunner;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.common.dto.ValueTextVo;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.matrix.constvalue.SearchExpression;
import neatlogic.framework.matrix.core.IMatrixDataSourceHandler;
import neatlogic.framework.matrix.core.MatrixDataSourceHandlerFactory;
import neatlogic.framework.matrix.core.MatrixPrivateDataSourceHandlerFactory;
import neatlogic.framework.matrix.dao.mapper.MatrixMapper;
import neatlogic.framework.matrix.dto.*;
import neatlogic.framework.matrix.exception.MatrixAttributeNotFoundException;
import neatlogic.framework.matrix.exception.MatrixDataSourceHandlerNotFoundException;
import neatlogic.framework.matrix.exception.MatrixNotFoundException;
import neatlogic.framework.restful.annotation.*;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.TableResultUtil;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Service
@AuthAction(action = NoAuth.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class MatrixColumnDataSearchForBatchApi extends PrivateApiComponentBase {

    private static final Logger logger = LoggerFactory.getLogger(MatrixColumnDataSearchForBatchApi.class);

    @Resource
    private MatrixMapper matrixMapper;

    @Override
    public String getName() {
        return "nmtam.matrixcolumndatasearchforbatchapi.getname";
    }

    @Override
    public boolean disableReturnCircularReferenceDetect() {
        return true;
    }

    @Input({
            @Param(name = "searchParamList", type = ApiParamType.JSONARRAY, isRequired = true, minSize = 1, desc = "nmtam.matrixcolumndatasearchforbatchapi.input.param.desc.searchparamlist")
    })
    @Output({
            @Param(name = "tbodyList", type = ApiParamType.JSONARRAY, desc = "common.tbodylist")
    })
    @Description(desc = "nmtam.matrixcolumndatasearchforbatchapi.getname")
    @Override
    public Object myDoService(JSONObject paramObj) throws Exception {
        long start = System.nanoTime();
        String batchId = UUID.randomUUID().toString();
        JSONArray params = paramObj.getJSONArray("searchParamList");
        Query[] queries = new Query[params.size()];
        AtomicInteger peak = new AtomicInteger();
        int queryCount = 0;
        int taskCount = 0;
        boolean success = false;
        try {
            // 提交任务前按原顺序校验，保留参数错误的原始下标。
            for (int i = 0; i < params.size(); i++) {
                JSONObject param = params.getJSONObject(i);
                if (MapUtils.isNotEmpty(param)) {
                    queries[i] = new Query(i, param);
                    queryCount++;
                }
            }
            taskCount = queries.length;
            if (taskCount > 0) {
                executeBatch(queries, batchId, peak);
            }

            // 前端按下标回填，必须在请求线程按输入顺序汇总，不按任务完成顺序追加。
            JSONArray results = new JSONArray(queryCount);
            for (Query query : queries) {
                if (query != null && query.result != null) {
                    results.add(query.result);
                }
            }
            success = true;
            return TableResultUtil.getResult(results);
        } finally {
            Query slowest = Arrays.stream(queries).filter(q -> q != null && q.costNanos > 0)
                    .max(Comparator.comparingLong(q -> q.costNanos)).orElse(null);
            logger.info("MatrixForBatch batchId={} queryCount={} taskCount={} peak={} totalMs={} slowestIndex={} maxItemMs={} success={}",
                    batchId, queryCount, taskCount, peak.get(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                    slowest == null ? null : slowest.index,
                    slowest == null ? null : TimeUnit.NANOSECONDS.toMillis(slowest.costNanos), success);
        }
    }

    private void executeBatch(Query[] queries, String batchId, AtomicInteger peak) throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        Throwable[] failures = new Throwable[queries.length];
        BatchRunner<Query> runner = new BatchRunner<>();
        long batchStart = System.nanoTime();
        // 并行度等于元素数，每项独立提交，由框架共享线程池调度。
        BatchRunner.State state = runner.execute(Arrays.asList(queries), queries.length, (threadIndex, dataIndex, query) -> {
            try {
                MDC.remove("param");
                if (query != null) {
                    executeQuery(query, batchId, batchStart, active, peak);
                }
            } catch (RuntimeException | Error ex) {
                // BatchRunner 的共享 State 只保存一个异常，按输入下标保留每项的原始错误。
                failures[dataIndex] = ex;
            } finally {
                // SQL 审计聚合对象由请求线程统一提交，避免子线程释放上下文时重复提交。
                RequestContext context = RequestContext.get();
                if (context != null) {
                    context.setRequestSqlAuditVo(null);
                }
                finished.incrementAndGet();
            }
        }, "MatrixForBatch");

        // BatchRunner 等待被中断时可能提前返回，不能把未完成的查询当成未匹配。
        if (finished.get() != queries.length) {
            throw new IllegalStateException("Matrix batch returned before all queries completed");
        }
        for (Throwable failure : failures) {
            if (failure instanceof RuntimeException ex) {
                throw ex;
            }
            if (failure instanceof Error error) {
                throw error;
            }
        }
        if (!state.isSucceed()) {
            if (state.getException() != null) {
                throw state.getException();
            }
            throw new IllegalStateException("Matrix batch failed");
        }
    }

    private void executeQuery(Query query, String batchId, long batchStart, AtomicInteger active, AtomicInteger peak) {
        long started = System.nanoTime();
        peak.accumulateAndGet(active.incrementAndGet(), Math::max);
        MatrixVo matrix = null;
        boolean completed = false;
        try {
            matrix = MatrixPrivateDataSourceHandlerFactory.getMatrixVo(query.matrixUuid);
            if (matrix == null) {
                matrix = matrixMapper.getMatrixByUuid(query.matrixUuid);
            }
            if (matrix == null) {
                throw new MatrixNotFoundException(query.matrixUuid);
            }
            query.result = search(query, matrix);
            completed = true;
        } finally {
            active.decrementAndGet();
            query.costNanos = System.nanoTime() - started;
            logger.info("MatrixForBatch batchId={} index={} matrixUuid={} type={} valueCount={} startDelayMs={} costMs={} success={}",
                    batchId, query.index, matrix == null ? null : matrix.getUuid(), matrix == null ? null : matrix.getType(),
                    query.defaultValue.size(), TimeUnit.NANOSECONDS.toMillis(started - batchStart),
                    TimeUnit.NANOSECONDS.toMillis(query.costNanos), completed);
        }
    }

    private static final class Query {
        final int index;
        final String matrixUuid;
        final String valueField;
        final String textField;
        final JSONArray defaultValue;
        final JSONArray filterArray;
        JSONObject result;
        volatile long costNanos;

        Query(int index, JSONObject param) {
            this.index = index;
            matrixUuid = param.getString("matrixUuid");
            valueField = param.getString("valueField");
            textField = param.getString("textField");
            String prefix = "searchParamList[" + index + "].";
            if (StringUtils.isBlank(matrixUuid)) {
                throw new ParamNotExistsException(prefix + "matrixUuid");
            }
            if (StringUtils.isBlank(valueField)) {
                throw new ParamNotExistsException(prefix + "valueField");
            }
            if (StringUtils.isBlank(textField)) {
                throw new ParamNotExistsException(prefix + "textField");
            }
            defaultValue = param.getJSONArray("defaultValue");
            if (CollectionUtils.isEmpty(defaultValue)) {
                throw new ParamNotExistsException(prefix + "defaultValue");
            }
            filterArray = param.getJSONArray("filterList");
        }
    }

    private JSONObject search(Query query, MatrixVo matrixVo) {
        String matrixUuid = query.matrixUuid;
        String valueField = query.valueField;
        String textField = query.textField;
        JSONArray defaultValue = query.defaultValue;
        JSONArray filterArray = query.filterArray;
        IMatrixDataSourceHandler matrixDataSourceHandler = MatrixDataSourceHandlerFactory.getHandler(matrixVo.getType());
        if (matrixDataSourceHandler == null) {
            throw new MatrixDataSourceHandlerNotFoundException(matrixVo.getType());
        }

        List<MatrixAttributeVo> matrixAttributeList = matrixDataSourceHandler.getAttributeList(matrixVo);
        if (CollectionUtils.isEmpty(matrixAttributeList)) {
            return null;
        }
        Set<String> notNullColumnSet = new HashSet<>();
        List<String> attributeList = matrixAttributeList.stream().map(MatrixAttributeVo::getUuid).collect(Collectors.toList());
        if (!attributeList.contains(valueField)) {
            throw new MatrixAttributeNotFoundException(matrixVo.getName(), valueField);
        }
        notNullColumnSet.add(valueField);
        if (!attributeList.contains(textField)) {
            throw new MatrixAttributeNotFoundException(matrixVo.getName(), textField);
        }
        notNullColumnSet.add(textField);
        List<String> columnList = new ArrayList<>();
        columnList.add(valueField);
        columnList.add(textField);
        JSONObject resultObj = new JSONObject();
        resultObj.put("matrixUuid", matrixUuid);
        resultObj.put("valueField", valueField);
        resultObj.put("textField", textField);
        List<ValueTextVo> dataList = new ArrayList<>();
        List<String> textList = new ArrayList<>();
        List<MatrixDefaultValueFilterVo> defaultValueFilterList = new ArrayList<>();
        for (int j = 0; j < defaultValue.size(); j++) {
            Object defaultValueObject = defaultValue.get(j);
            if (defaultValueObject instanceof JSONObject) {
                JSONObject defaultValueObj = (JSONObject) defaultValueObject;
                String value = defaultValueObj.getString("value");
                String text = defaultValueObj.getString("text");
                dataList.add(new ValueTextVo(value, text));
            } else if (defaultValueObject instanceof String) {
                String defaultValueStr = (String) defaultValueObject;
                MatrixDefaultValueFilterVo matrixDefaultValueFilterVo = new MatrixDefaultValueFilterVo(
                        null,
                        new MatrixKeywordFilterVo(textField, SearchExpression.EQ.getExpression(), defaultValueStr)
                );
                defaultValueFilterList.add(matrixDefaultValueFilterVo);
                textList.add(defaultValueStr);
            }
        }
        if (CollectionUtils.isNotEmpty(defaultValueFilterList)) {
            MatrixDataVo dataVo = new MatrixDataVo();
            dataVo.setMatrixUuid(matrixUuid);
            dataVo.setColumnList(columnList);
            dataVo.setNotNullColumnList(new ArrayList<>(notNullColumnSet));
            dataVo.setDefaultValueFilterList(defaultValueFilterList);
            if (CollectionUtils.isNotEmpty(filterArray)) {
                dataVo.setFilterList(filterArray.toJavaList(MatrixFilterVo.class));
            }
            List<Map<String, JSONObject>> list = matrixDataSourceHandler.searchTableDataNew(dataVo);
            for (String text : textList) {
                for (Map<String, JSONObject> e : list) {
                    String textStr = null;
                    JSONObject textObj = e.get(textField);
                    if (MapUtils.isNotEmpty(textObj)) {
                        textStr = textObj.getString("text");
                    }
                    if (!Objects.equals(textStr, text)) {
                        continue;
                    }
                    String valueStr = null;
                    JSONObject valueObj = e.get(valueField);
                    if (MapUtils.isNotEmpty(valueObj)) {
                        valueStr = valueObj.getString("value");
                    }
                    dataList.add(new ValueTextVo(valueStr, textStr));
                    break;
                }
            }
        }
        resultObj.put("dataList", dataList);
        return resultObj;
    }

    @Override
    public String getToken() {
        return "matrix/column/data/search/forbatch";
    }
}
