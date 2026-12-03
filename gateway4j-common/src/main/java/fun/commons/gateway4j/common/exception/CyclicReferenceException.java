package fun.commons.gateway4j.common.exception;

import fun.commons.gateway4j.common.constant.ErrorCode;

public class CyclicReferenceException extends BusinessException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;


    public CyclicReferenceException(String detail) {
        super(ErrorCode.CYCLIC_REFERENCE, detail);
    }
}
