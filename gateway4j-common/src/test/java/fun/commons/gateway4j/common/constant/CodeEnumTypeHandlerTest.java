package fun.commons.gateway4j.common.constant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CodeEnumTypeHandlerTest {

    private final CodeEnumTypeHandler<RouteType> handler = new CodeEnumTypeHandler<>(RouteType.class);

    @Test
    void roundTripDispatch() {
        assertEquals(RouteType.DISPATCH, handler.fromCodeString("DISPATCH"));
    }

    @Test
    void roundTripBackend() {
        assertEquals(RouteType.BACKEND, handler.fromCodeString("BACKEND"));
    }

    @Test
    void fromCodeStringNull() {
        assertNull(handler.fromCodeString(null));
    }

    @Test
    void fromCodeStringUnknown() {
        assertThrows(IllegalArgumentException.class, () -> handler.fromCodeString("UNKNOWN"));
    }

    @Test
    void worksWithAllCodeEnums() {
        // S23-B4a：PluginPhase 已删，换 PluginStage（PRE/POST/AROUND）
        CodeEnumTypeHandler<PluginStage> stageHandler = new CodeEnumTypeHandler<>(PluginStage.class);
        assertEquals(PluginStage.PRE, stageHandler.fromCodeString("PRE"));
        assertEquals(PluginStage.AROUND, stageHandler.fromCodeString("AROUND"));

        CodeEnumTypeHandler<ConditionOperator> opHandler = new CodeEnumTypeHandler<>(ConditionOperator.class);
        assertEquals(ConditionOperator.EQ, opHandler.fromCodeString("EQ"));
        assertEquals(ConditionOperator.REGEX, opHandler.fromCodeString("REGEX"));
    }
}
