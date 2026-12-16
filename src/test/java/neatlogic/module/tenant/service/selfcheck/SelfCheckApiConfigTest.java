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
package neatlogic.module.tenant.service.selfcheck;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.restful.core.IApiComponent;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentFactory;
import neatlogic.framework.restful.dto.ApiVo;
import neatlogic.framework.restful.enums.ApiType;
import neatlogic.framework.selfcheck.annotation.SelfCheckApi;
import neatlogic.framework.selfcheck.constvalue.SelfCheckRisk;
import neatlogic.module.tenant.api.mq.ListTopicApi;
import neatlogic.module.tenant.api.selfcheck.GetSelfCheckProbeApi;
import neatlogic.module.tenant.dto.selfcheck.SelfCheckApiConfigVo;
import org.junit.Assert;
import org.junit.Test;

import java.util.Date;

/** 验证配置编辑、数据库序列化和运行时表单的边界。 */
public class SelfCheckApiConfigTest {
    private final SelfCheckApiConfigServiceImpl service = new SelfCheckApiConfigServiceImpl();

    /** 展示时补充元数据，不得将展示语言和选项写回原配置。 */
    @Test
    public void buildLocalizedFormOnCopy() {
        SelfCheckApiConfigVo config = new SelfCheckApiConfigVo();
        config.setFormConfigStr("{fields:[{name:'state',type:'select'}]}");
        JSONArray inputs = JSON.parseArray("[{name:'state',isRequired:true,description:'状态',enumOptions:[{value:1}]}]");
        JSONObject form = service.buildFormConfig(new SelfCheckApiTarget(null, null, config), inputs);
        JSONObject field = form.getJSONArray("fields").getJSONObject(0);
        Assert.assertEquals("状态", field.getString("label"));
        Assert.assertTrue(field.getBooleanValue("required"));
        Assert.assertEquals(1, field.getJSONArray("dataList").size());
        Assert.assertFalse(config.getFormConfigStr().contains("label"));
    }

    /** 配置项必须对应接口入参，选项禁止外链和多来源。 */
    @Test
    public void rejectInvalidFields() {
        for (String fields : new String[]{"[{name:'absent',type:'text'}]",
                "[{name:'state',type:'text'},{name:'state',type:'text'}]",
                "[{name:'state',type:'select',url:'https://example.com'}]",
                "[{name:'state',type:'select',dataList:[],dynamicUrl:'/api/rest/demo'}]",
                "[{name:'state',type:'select',paramFields:{parent:'state'}}]"}) {
            SelfCheckApiConfigVo config = new SelfCheckApiConfigVo();
            config.setFormConfigStr("{fields:" + fields + "}");
            Assert.assertThrows(ApiRuntimeException.class, () -> service.buildFormConfig(
                    new SelfCheckApiTarget(null, null, config), JSON.parseArray("[{name:'state'}]")));
        }
    }

    /** 验证页面请求转换及数据库字段映射，不向管理界面输出冗余序列化字段。 */
    @Test
    public void roundTripConfig() {
        JSONObject input = JSON.parseObject("{risk:'EXTERNAL_EFFECT',reservedVariables:['testId'],"
                + "sensitiveParamPathList:['content'],executionConfig:{stopOnFailure:1}}");
        SelfCheckApiConfigVo config = input.toJavaObject(SelfCheckApiConfigVo.class);
        Assert.assertEquals(SelfCheckRisk.EXTERNAL_EFFECT, config.getRisk());
        SelfCheckApiConfigVo restored = new SelfCheckApiConfigVo();
        restored.setReservedVariablesStr(config.getReservedVariablesStr());
        restored.setSensitiveParamPathListStr(config.getSensitiveParamPathListStr());
        restored.setExecutionConfigStr(config.getExecutionConfigStr());
        Assert.assertArrayEquals(new String[]{"testId"}, restored.getReservedVariables());
        Assert.assertArrayEquals(new String[]{"content"}, restored.getSensitiveParamPathList());
        Assert.assertEquals(1, restored.getExecutionConfig().getIntValue("stopOnFailure"));
        Assert.assertFalse(JSON.toJSONString(restored).contains("executionConfigStr"));
    }

    /** 管理和执行类接口排除，数据库停用或过期优先于框架注册状态。 */
    @Test
    public void rejectInternalAndUnavailableTargets() {
        ApiVo api = new ApiVo();
        api.setIsPrivate(true);
        api.setType(ApiType.OBJECT.getValue());
        api.setIsActive(1);
        api.setToken("selfcheck/run/create");
        Assert.assertTrue(service.disabledReason(api, null).contains("管理"));
        api.setToken("demo/search");
        ApiVo status = new ApiVo();
        status.setIsActive(0);
        Assert.assertTrue(service.disabledReason(api, status).contains("激活"));
        status.setIsActive(1);
        status.setExpire(new Date(0));
        Assert.assertTrue(service.disabledReason(api, status).contains("过期"));
    }

    /** 出厂安全约束覆盖冲突项，用户可清空普通配置并增加脱敏范围。 */
    @Test
    public void mergeOnlySafetyConstraints() {
        SelfCheckApiConfigVo config = new SelfCheckApiConfigVo();
        config.setRisk(SelfCheckRisk.READ_ONLY);
        config.setStopPollingField("other");
        config.setReservedVariables(new String[]{"id", "extra"});
        config.setSensitiveParamPathList(new String[]{"other"});
        service.applyConstraints(config, FactorySettings.class.getAnnotation(SelfCheckApi.class));
        Assert.assertEquals(SelfCheckRisk.EXTERNAL_EFFECT, config.getRisk());
        Assert.assertEquals("terminal", config.getStopPollingField());
        Assert.assertArrayEquals(new String[]{"id", "extra"}, config.getReservedVariables());
        Assert.assertArrayEquals(new String[]{"secret", "other"}, config.getSensitiveParamPathList());
        Assert.assertArrayEquals(new String[]{"result"}, config.getSensitiveResultPathList());
        Assert.assertNull(config.getDefaultScript());
    }

    /** 模拟出厂声明，确保任意客户端参数都不能削弱约束。 */
    @SelfCheckApi(risk = SelfCheckRisk.EXTERNAL_EFFECT, defaultScript = "return false;", stopPollingField = "terminal",
            reservedVariables = {"id"}, sensitiveParamPathList = {"secret"}, sensitiveResultPathList = {"result"})
    private static class FactorySettings {
    }

    /** 出厂启用、显式停用、注解移除、自定义独立生效及处理器变更。 */
    @Test
    public void resolveModeAndAdmission() {
        Assert.assertNull(service.getMode(null, null));
        Assert.assertFalse(service.isEnabled(null, null));
        ApiVo api = new ApiVo();
        api.setToken("selfcheck/probe/config-test");
        api.setHandler(getClass().getName());
        IApiComponent previous = PrivateApiComponentFactory.getComponentMap().put(api.getHandler(), new GetSelfCheckProbeApi());
        try {
            Assert.assertEquals("DEFAULT", service.getMode(api, null));
            Assert.assertTrue(service.isEnabled(api, null));
            SelfCheckApiConfigVo config = new SelfCheckApiConfigVo();
            config.setToken(api.getToken());
            config.setHandler(api.getHandler());
            config.setConfigMode("DEFAULT");
            config.setIsActive(0);
            Assert.assertFalse(service.isEnabled(api, config));
            config.setIsActive(1);
            Assert.assertTrue(service.isEnabled(api, config));
            PrivateApiComponentFactory.getComponentMap().put(api.getHandler(), new ListTopicApi());
            Assert.assertNull(service.getMode(api, config));
            Assert.assertFalse(service.isEnabled(api, config));
            config.setConfigMode("CUSTOM");
            config.setRisk(SelfCheckRisk.READ_ONLY);
            Assert.assertEquals("CUSTOM", service.getMode(api, config));
            Assert.assertTrue(service.isEnabled(api, config));
            config.setRisk(SelfCheckRisk.SELF_CLEANING);
            Assert.assertFalse(service.isEnabled(api, config));
            config.setRisk(SelfCheckRisk.READ_ONLY);
            config.setHandler("old");
            Assert.assertFalse(service.isEnabled(api, config));
        } finally {
            if (previous == null) {
                PrivateApiComponentFactory.getComponentMap().remove(api.getHandler());
            } else {
                PrivateApiComponentFactory.getComponentMap().put(api.getHandler(), previous);
            }
        }
    }

    /** 数据库存储用的序列化属性不得绕过 API 的字段校验。 */
    @Test
    public void ignoreStorageFieldsInRequest() {
        JSONObject request = JSON.parseObject("{formConfigStr:'{}',executionConfigStr:'{}',reservedVariablesStr:'[1]',"
                + "sensitiveParamPathListStr:'[1]',sensitiveResultPathListStr:'[1]'}");
        SelfCheckApiConfigVo config = request.toJavaObject(SelfCheckApiConfigVo.class);
        Assert.assertNull(config.getFormConfig());
        Assert.assertNull(config.getExecutionConfig());
        Assert.assertEquals(0, config.getReservedVariables().length);
        Assert.assertEquals(0, config.getSensitiveParamPathList().length);
        Assert.assertEquals(0, config.getSensitiveResultPathList().length);
    }
}
