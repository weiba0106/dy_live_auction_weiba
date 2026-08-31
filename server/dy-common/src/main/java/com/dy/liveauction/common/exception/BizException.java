package com.dy.liveauction.common.exception;

import lombok.Getter;

/**
 * 业务异常 —— 在 service 层抛出，GlobalExceptionHandler 统一捕获
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    /**
     * 自定义错误码 + 消息，用于需要动态拼接提示的场景（如携带当前价/封顶价）
     */
    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * 使用统一错误码枚举构造，推荐写法
     *
     * @param errorCode ErrorCode 中定义的业务错误码
     */
    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.code = errorCode.getCode();
    }

    /**
     * 仅传消息，错误码默认 500 系统错误
     */
    public BizException(String message) {
        super(message);
        this.code = 500;
    }
}
