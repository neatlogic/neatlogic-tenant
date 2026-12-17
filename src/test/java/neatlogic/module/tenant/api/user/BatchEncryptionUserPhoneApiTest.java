package neatlogic.module.tenant.api.user;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.common.util.RC4Util;
import neatlogic.framework.dao.mapper.UserMapper;
import neatlogic.framework.dao.node.NeatlogicLanguageDriver;
import neatlogic.framework.dao.plugin.CompressHandler;
import neatlogic.framework.dto.UserVo;
import neatlogic.framework.transaction.util.TransactionUtil;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

/** 在显式指定的本地测试实例上使用独立临时库，验证生产 Mapper 和真实的分页事务。 */
public class BatchEncryptionUserPhoneApiTest {
    private final BatchEncryptionUserPhoneApi api = new BatchEncryptionUserPhoneApi();
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private UserMapper mapper;
    private DataSourceTransactionManager originalManager;

    /** 使用随机测试库和与应用一致的 MyBatis 语言驱动，关闭依赖租户上下文的二级缓存。 */
    @Before
    public void setUp() {
        String port = System.getenv("NL_BATCH_PHONE_TEST_PORT");
        String password = System.getenv("NL_BATCH_PHONE_TEST_PASSWORD");
        assumeNotNull(port, password);
        assertNotEquals(3306, Integer.parseInt(port));
        String url = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=UTF-8";
        originalManager = (DataSourceTransactionManager) ReflectionTestUtils.getField(TransactionUtil.class, "dataSourceTransactionManager");
        admin = new JdbcTemplate(new DriverManagerDataSource(url + options, "root", password));
        String name = "nl_phone_batch_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
        schema = name;
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url + schema + options, "root", password);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE `user` (uuid CHAR(32) PRIMARY KEY, phone VARCHAR(100), "
                + "is_active INT DEFAULT 1, is_delete INT DEFAULT 0) ENGINE=InnoDB");
        new TransactionUtil(new DataSourceTransactionManager(dataSource));
        Configuration config = new Configuration(new Environment("phone", new SpringManagedTransactionFactory(), dataSource));
        config.setCacheEnabled(false);
        config.setDefaultScriptingLanguage(NeatlogicLanguageDriver.class);
        config.getTypeAliasRegistry().registerAlias(CompressHandler.class);
        config.addMapper(UserMapper.class);
        mapper = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config)).getMapper(UserMapper.class);
        ReflectionTestUtils.setField(api, "userMapper", mapper);
    }

    /** 恢复原事务管理器，只清理本测试成功创建的临时库。 */
    @After
    public void tearDown() {
        if (schema != null) {
            new TransactionUtil(originalManager);
            admin.execute("DROP DATABASE `" + schema + "`");
        }
    }

    /** SQL 排除空值、普通空格和三种已有密文，Java 跳过其余空白，停用和软删除用户仍需处理。 */
    @Test
    public void filterAndRepeat() throws Exception {
        assertCounts(0, 0, 0);
        String cipher = RC4Util.encrypt("13800138000");
        String[] skipped = {null, "", "  ", "\t\n", cipher, "RC4:" + cipher.substring(5), "{ENCRYPTED}" + cipher.substring(5)};
        for (int i = 0; i < skipped.length; i++) {
            jdbc.update("INSERT INTO `user` (uuid, phone) VALUES (?, ?)", "skip" + i, skipped[i]);
        }
        jdbc.update("INSERT INTO `user` VALUES ('inactive', '13800138000', 0, 0), ('deleted', '13900139000', 1, 1)");
        assertCounts(3, 2, 1);
        assertEquals(cipher, read("inactive"));
        assertEquals(RC4Util.encrypt("13900139000"), read("deleted"));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM `user` WHERE is_active=0 OR is_delete=1", Integer.class).intValue());
        // 制表符和换行符仍是查询候选，但每次都应被安全跳过。
        assertCounts(1, 0, 1);
        for (int i = 0; i < skipped.length; i++) {
            assertEquals(skipped[i], read("skip" + i));
        }
        UserVo user = new UserVo();
        user.setPhone(read("inactive"));
        assertEquals("13800138000", user.getPhone());
    }

    /** 恰好一页和超过两页时均不能因待处理集合缩小而漏查。 */
    @Test
    public void completePagesWithoutSkippingRows() throws Exception {
        for (int size : new int[]{500, 1001}) {
            jdbc.execute("DELETE FROM `user`");
            insertUsers(size);
            assertCounts(size, size, 0);
            assertEquals(size, jdbc.queryForObject("SELECT COUNT(*) FROM `user` WHERE phone = ?", Integer.class,
                    RC4Util.encrypt("13800138000")).intValue());
            assertCounts(0, 0, 0);
        }
    }

    /** 在第二页第二条记录制造异常，验证第一页已提交、第二页整体回滚且可重试。 */
    @Test
    public void retryAfterSecondPageFailure() throws Exception {
        insertUsers(502);
        jdbc.execute("CREATE TRIGGER reject_phone BEFORE UPDATE ON `user` FOR EACH ROW "
                + "BEGIN IF OLD.uuid='0502' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='reject-test'; END IF; END");
        assertThrows(RuntimeException.class, () -> api.myDoService(new JSONObject()));
        assertEquals(RC4Util.encrypt("13800138000"), read("0500"));
        assertEquals("13800138000", read("0501"));
        assertEquals("13800138000", read("0502"));
        jdbc.execute("DROP TRIGGER reject_phone");
        assertCounts(2, 2, 0);
        assertCounts(0, 0, 0);
    }

    /** 在分页查询返回后模拟另一个请求已提交修改，即使仅大小写不同也不能覆盖。 */
    @Test
    public void keepConcurrentChange() throws Exception {
        jdbc.update("INSERT INTO `user` (uuid, phone) VALUES ('changed', 'abc123')");
        UserMapper concurrent = (UserMapper) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{UserMapper.class},
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(mapper, args);
                        if ("getUnencryptedUserPhoneList".equals(method.getName()) && args[0] == null) {
                            jdbc.update("UPDATE `user` SET phone='ABC123' WHERE uuid='changed'");
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        ReflectionTestUtils.setField(api, "userMapper", concurrent);
        assertCounts(1, 0, 1);
        assertEquals("ABC123", read("changed"));
    }

    /** 使用定长 UUID 保持分页顺序与编号一致。 */
    private void insertUsers(int size) {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 1; i <= size; i++) {
            rows.add(new Object[]{String.format("%04d", i), "13800138000"});
        }
        jdbc.batchUpdate("INSERT INTO `user` (uuid, phone) VALUES (?, ?)", rows);
    }

    /** 直接核对数据库原值，避免查询 getter 自动解密。 */
    private String read(String uuid) {
        return jdbc.queryForObject("SELECT phone FROM `user` WHERE uuid = ?", String.class, uuid);
    }

    /** 接口仅返回三项统计，不暴露号码和用户明细。 */
    private void assertCounts(int count, int success, int skipped) throws Exception {
        JSONObject result = (JSONObject) api.myDoService(new JSONObject());
        assertEquals(3, result.size());
        assertEquals(count, result.get("count"));
        assertEquals(success, result.get("successCount"));
        assertEquals(skipped, result.get("skipCount"));
    }
}
