package neatlogic.module.tenant.api.user;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.common.util.RC4Util;
import neatlogic.framework.dao.mapper.UserMapper;
import neatlogic.framework.dto.UserVo;
import org.junit.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** 使用内存 Mapper 验证真实保存接口的新增、编辑及恢复分支。 */
public class UserSavePhoneEncryptionTest {
    /** 每个分支都将请求原值交给 UserVo，取入库参数时才加密。 */
    @Test
    public void encryptAllSaveBranches() throws Exception {
        Field rawPhone = UserVo.class.getDeclaredField("phone");
        rawPhone.setAccessible(true);
        String plain = "13800138000";
        String cipher = RC4Util.encrypt(plain);
        for (String mode : new String[]{"new", "edit", "restore"}) {
            for (String phone : new String[]{plain, cipher, "RC4:" + cipher.substring(5), "{ENCRYPTED}" + cipher.substring(5), null, "", "  "}) {
                List<String> calls = new ArrayList<>();
                List<UserVo> saved = new ArrayList<>();
                UserSaveApi api = new UserSaveApi();
                api.userMapper = (UserMapper) Proxy.newProxyInstance(UserMapper.class.getClassLoader(), new Class<?>[]{UserMapper.class}, (proxy, method, args) -> {
                    calls.add(method.getName());
                    if (method.getName().equals("getUserBaseInfoByUuid") || (method.getName().equals("getUserByUserId") && mode.equals("restore"))) {
                        UserVo old = new UserVo("existing");
                        old.setIsDelete(mode.equals("restore") ? 1 : 0);
                        return old;
                    }
                    if (method.getName().equals("insertUser") || method.getName().equals("updateUser")) {
                        saved.add((UserVo) args[0]);
                    }
                    return method.getReturnType() == int.class ? 0 : null;
                });
                JSONObject input = new JSONObject();
                input.put("userId", "phone-test");
                input.put("userName", "电话测试");
                input.put("phone", phone);
                if (mode.equals("edit")) input.put("uuid", "existing");
                Object uuid = api.myDoService(input);
                assertEquals(1, saved.size());
                // 直接核对字段，防止接口层提前加密被明文 getter 掩盖。
                assertEquals(phone, rawPhone.get(saved.get(0)));
                assertEquals(plain.equals(phone) ? cipher : phone, saved.get(0).getPhoneCipher());
                assertEquals(phone == null || phone.trim().isEmpty() ? phone : RC4Util.decrypt(phone), saved.get(0).getPhone());
                assertEquals(saved.get(0).getUuid(), uuid);
                assertTrue(calls.contains(mode.equals("new") ? "insertUser" : "updateUser"));
                if (mode.equals("restore")) assertTrue(calls.contains("updateUserIsNotDeletedByUuid"));
            }
        }
    }
}
