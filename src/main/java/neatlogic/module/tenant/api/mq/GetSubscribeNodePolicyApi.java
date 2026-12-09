package neatlogic.module.tenant.api.mq;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.MQ_MODIFY;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import neatlogic.framework.mq.dao.mapper.MqSubscribeNodeMapper;
import neatlogic.framework.mq.dto.SubscribeNodeVo;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

@Service
@AuthAction(action = MQ_MODIFY.class)
@OperationType(type = OperationTypeEnum.SEARCH)
public class GetSubscribeNodePolicyApi extends PrivateApiComponentBase {
    @Resource
    private ServerMapper serverMapper;
    @Resource
    private MqSubscribeNodeMapper mqSubscribeNodeMapper;

    @Override
    public String getToken() {
        return "/mq/subscribe/nodepolicy/get";
    }

    @Override
    public String getName() {
        return "nmtamq.node.policy.get";
    }

    @Override
    public String getConfig() {
        return null;
    }

    /** 合并集群登记与租户节点记录，保留已移除登记的策略和诊断入口。 */
    @Override
    public Object myDoService(JSONObject jsonObj) {
        Map<Integer, SubscribeNodeVo> nodes = new TreeMap<>();
        for (SubscribeNodeVo node : mqSubscribeNodeMapper.listNodePolicies()) {
            node.setStatus("unregistered");
            nodes.put(node.getServerId(), node);
        }
        for (ServerClusterVo server : serverMapper.getAllServerList()) {
            SubscribeNodeVo node = nodes.computeIfAbsent(server.getServerId(), id -> new SubscribeNodeVo());
            node.setServerId(server.getServerId());
            node.setIp(server.getIp());
            node.setStatus(server.getStatus());
        }
        JSONObject result = new JSONObject();
        result.put("tbodyList", new ArrayList<>(nodes.values()));
        result.put("currentServerId", Config.SCHEDULE_SERVER_ID);
        result.put("syncInterval", Config.MQ_SUBSCRIBE_RECONNECT_PERIOD());
        return result;
    }
}
