package fun.commons.gateway4j.common.constant;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PluginStageTest {

    @Test
    void codes() {
        assertEquals("PRE", PluginStage.PRE.code());
        assertEquals("POST", PluginStage.POST.code());
        assertEquals("AROUND", PluginStage.AROUND.code());
    }

    @Test
    void fromCode() {
        assertEquals(PluginStage.PRE, PluginStage.fromCode("PRE"));
        assertEquals(PluginStage.POST, PluginStage.fromCode("POST"));
        assertEquals(PluginStage.AROUND, PluginStage.fromCode("AROUND"));
        assertThrows(IllegalArgumentException.class, () -> PluginStage.fromCode("UNKNOWN"));
    }

    /** S23-B4a：stages 推导（运行态目录 / 链页徽章口径）——AROUND 前后都有。 */
    @Test
    void stagesOfDerivesChainSegmentsFromPhase() {
        assertEquals(List.of("PRE"), PluginStage.stagesOf("PRE"));
        assertEquals(List.of("POST"), PluginStage.stagesOf("POST"));
        assertEquals(List.of("PRE", "POST"), PluginStage.stagesOf("AROUND"));
    }

    @Test
    void stagesOfNullOrUnknownYieldsEmptyList() {
        assertEquals(List.of(), PluginStage.stagesOf(null));
        assertEquals(List.of(), PluginStage.stagesOf("SIDEWAYS"));
    }
}
