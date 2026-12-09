package neatlogic.module.tenant.api.mq;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.UserContext;
import neatlogic.framework.auth.core.AuthAction;
import neatlogic.framework.auth.label.MQ_MODIFY;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.exception.type.ParamIrregularException;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import neatlogic.framework.mq.core.SubscribeManager;
import neatlogic.framework.mq.dao.mapper.MqSubscribeNodeMapper;
import neatlogic.framework.mq.dto.SubscribeNodeVo;
import neatlogic.framework.restful.annotation.Input;
import neatlogic.framework.restful.annotation.OperationType;
import neatlogic.framework.restful.annotation.Param;
import neatlogic.framework.restful.constvalue.OperationTypeEnum;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentBase;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
@AuthAction(action = MQ_MODIFY.class)
@OperationType(type = OperationTypeEnum.UPDATE)
@Transactional
public class SaveSubscribeNodePolicyApi extends PrivateApiComponentBase {
    @Resource
    private ServerMapper serverMapper;
    @Resource
    private MqSubscribeNodeMapper mqSubscribeNodeMapper;
    @Resource
    private SubscribeManager subscribeManager;

    @Override
    public String getToken() {
        return "/mq/subscribe/nodepolicy/save";
    }

    @Override
    public String getName() {
        return "nmtamq.node.policy.save";
    }

    @Override
    public String getConfig() {
        return null;
    }

    /** 同一事务按节点 ID 加锁，任意版本冲突都撤销本批次。 */
    @Input(@Param(name = "changeList", type = ApiParamType.JSONARRAY, isRequired = true, desc = "节点配置变更"))
    @Override
    public Object myDoService(JSONObject jsonObj) {
        Map<Integer, SubscribeNodeVo> changes = new TreeMap<>();
        for (Object item : jsonObj.getJSONArray("changeList")) {
            SubscribeNodeVo change = parseChange(item);
            if (changes.putIfAbsent(change.getServerId(), change) != null) {
                throw new ParamIrregularException("changeList.serverId");
            }
        }
        if (changes.isEmpty()) {
            return null;
        }
        Set<Integer> registeredIds = serverMapper.getAllServerList().stream()
                .map(ServerClusterVo::getServerId).collect(Collectors.toSet());
        String userUuid = UserContext.get().getUserUuid();
        for (SubscribeNodeVo change : changes.values()) {
            if (!registeredIds.contains(change.getServerId()) && (change.getIsExcluded() == 1
                    || mqSubscribeNodeMapper.getNodeExclusion(change.getServerId()) == null)) {
                throw new ApiRuntimeException("nmtamq.node.policy.unregistered", change.getServerId());
            }
            change.setLcu(userUuid);
            mqSubscribeNodeMapper.ensureNodePolicy(change);
            if (mqSubscribeNodeMapper.lockNodeRevision(change.getServerId()) != change.getRevision()) {
                throw new ApiRuntimeException("nmtamq.node.policy.conflict", change.getServerId());
            }
            mqSubscribeNodeMapper.updateNodePolicy(change);
        }
        subscribeManager.synchronizeAfterCommit();
        return null;
    }

    /** 校验变更数组元素的结构和值域。 */
    private SubscribeNodeVo parseChange(Object item) {
        if (!(item instanceof JSONObject)) {
            throw new ParamIrregularException("changeList");
        }
        JSONObject json = (JSONObject) item;
        Object serverId = json.get("serverId");
        Object isExcluded = json.get("isExcluded");
        Object revision = json.get("revision");
        if (!(serverId instanceof Integer)) {
            throw new ParamIrregularException("changeList.serverId");
        }
        if (!Integer.valueOf(0).equals(isExcluded) && !Integer.valueOf(1).equals(isExcluded)) {
            throw new ParamIrregularException("changeList.isExcluded");
        }
        if (!(revision instanceof Integer || revision instanceof Long) || ((Number) revision).longValue() < 0) {
            throw new ParamIrregularException("changeList.revision");
        }
        SubscribeNodeVo change = new SubscribeNodeVo();
        change.setServerId((Integer) serverId);
        change.setIsExcluded((Integer) isExcluded);
        change.setRevision(((Number) revision).longValue());
        return change;
    }
}
