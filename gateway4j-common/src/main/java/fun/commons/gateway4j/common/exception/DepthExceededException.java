package fun.commons.gateway4j.common.exception;

import fun.commons.gateway4j.common.constant.ErrorCode;

public class DepthExceededException extends BusinessException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;


    public DepthExceededException(int depth) {
        super(ErrorCode.DEPTH_EXCEEDED, "当前深度: " + depth + ", 最大允许: 5");
    }
}
