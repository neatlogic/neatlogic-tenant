package neatlogic.module.tenant.api.mq;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.MQ_MODIFY;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.exception.type.ParamNotExistsException;
import neatlogic.framework.mq.dao.mapper.MqSubscribeNodeMapper;
import neatlogic.framework.mq.dto.SubscribeNodeDiagnosticVo;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import neatlogic.framework.util.TableResultUtil;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.List;

@Service
@AuthAction(action = MQ_MODIFY.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class SearchSubscribeNodeDiagnosticApi extends PrivateApiComponentBase {
    @Resource
    private MqSubscribeNodeMapper mqSubscribeNodeMapper;

    @Override
    public String getToken() {
        return "/mq/subscribe/nodediagnostic/search";
    }

    @Override
    public String getName() {
        return "nmtamq.node.diagnostic.search";
    }

    @Override
    public String getConfig() {
        return null;
    }

    /** 仅在当前租户库按节点或订阅返回诊断明细。 */
    @Input({
            @Param(name = "serverId", type = ApiParamType.INTEGER, desc = "服务节点ID"),
            @Param(name = "subscribeId", type = ApiParamType.LONG, desc = "订阅ID"),
            @Param(name = "currentPage", type = ApiParamType.INTEGER, desc = "common.currentpage"),
            @Param(name = "pageSize", type = ApiParamType.INTEGER, desc = "common.pagesize")
    })
    @Override
    public Object myDoService(JSONObject jsonObj) {
        SubscribeNodeDiagnosticVo filter = jsonObj.toJavaObject(SubscribeNodeDiagnosticVo.class);
        if (filter.getServerId() == null && filter.getSubscribeId() == null) {
            throw new ParamNotExistsException("serverId / subscribeId");
        }
        int rowNum = mqSubscribeNodeMapper.searchDiagnosticCount(filter);
        filter.setRowNum(rowNum);
        List<SubscribeNodeDiagnosticVo> results = List.of();
        if (rowNum > 0) {
            results = mqSubscribeNodeMapper.searchDiagnostic(filter);
        }
        return TableResultUtil.getResult(results, filter);
    }
}
