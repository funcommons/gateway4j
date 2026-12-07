package fun.commons.gateway4j.common.constant;

import java.util.List;

/**
 * 插件阶段（S23-B4a 起替代 {@code PluginPhase}）：只在前置段工作 / 只改写响应 /
 * 前后都有。<b>描述性元数据</b>——统计标签 / 运行态目录用，不参与排序（单链洋葱
 * 模型下链序只由 sort_order 决定，见 ADR-022）。
 */
public enum PluginStage implements CodeEnum {

    PRE("PRE"),
    POST("POST"),
    AROUND("AROUND");

    private final String code;

    PluginStage(String code) {
        this.code = code;
    }

    @Override
    public String code() {
        return code;
    }

    public static PluginStage fromCode(String code) {
        for (PluginStage value : values()) {
            if (value.code.equals(code)) {
                return value;
            }
        }
        throw new IllegalArgumentException("Unknown PluginStage code: " + code);
    }

    /**
     * 由插件（实例）的 {@code phase()} 推导该插件工作的链段（运行态目录 / 链页
     * 徽章口径）：PRE → [PRE]、POST → [POST]、AROUND → [PRE, POST]；null 或未知值
     * → 空列表（自定义插件未声明相位时前端不画阶段徽章）。
     */
    public static List<String> stagesOf(String phaseCode) {
        if (phaseCode == null) {
            return List.of();
        }
        return switch (phaseCode) {
            case "PRE" -> List.of("PRE");
            case "POST" -> List.of("POST");
            case "AROUND" -> List.of("PRE", "POST");
            default -> List.of();
        };
    }
}
