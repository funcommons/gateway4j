package fun.commons.gateway4j.admin.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * S20-B4 错误码卫生钉（CP2）：ConfigService 的配置类型白名单校验
 * → PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)。
 */
class ConfigServiceErrorCodeTest {

    @Mock private com.baomidou.mybatisplus.core.mapper.BaseMapper<fun.commons.gateway4j.common.model.Config> configMapper;

    private ConfigService service;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        service = new ConfigService();
        Field field = findField(service, "baseMapper");
        field.setAccessible(true);
        field.set(service, configMapper);
    }

    private Field findField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try { return c.getDeclaredField(name); } catch (NoSuchFieldException e) { /* continue */ }
        }
        throw new RuntimeException("Field not found: " + name);
    }

    @Test
    void invalidConfigTypeThrowsParamError() {
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> service.getConfig("非法类型!"));
        assertEquals(10100, e.getCode(), "非法配置类型 = PARAM_ERROR");
        assertEquals("非法的配置类型: 非法类型!", e.getMessage());
    }

    @Test
    void blankConfigTypeThrowsParamError() {
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> service.saveConfig(null, java.util.Map.of()));
        assertEquals(10100, e.getCode());
    }

    @Test
    void validConfigTypePasses() {
        // 合法类型：getById 未命中 → 返回空对象（不抛）
        var result = service.getConfig("traffic");
        assertEquals(java.util.Map.of(), result);
    }
}
