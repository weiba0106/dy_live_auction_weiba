package com.dy.liveauction.common.result;

import lombok.Data;

/**
 * 统一返回体 —— 所有 Controller 返回此结构，
 * 前端统一解析 { code, message, data }
 */
@Data
public class Result<T> {

    private int code;
    private String message;
    private T data;

    /**
     * 私有构造，强制通过 ok/fail 静态工厂方法创建，避免外部随意构造非法 code
     */
    private Result(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    /**
     * 成功响应（携带数据）
     *
     * @param data 响应数据体
     * @param <T>  数据类型
     * @return code=200 的成功结果
     */
    public static <T> Result<T> ok(T data) {
        return new Result<>(200, "success", data);
    }

    /**
     * 成功响应（无数据），用于删除/状态变更等无返回体的接口
     *
     * @return code=200 的成功结果
     */
    public static <T> Result<T> ok() {
        return new Result<>(200, "success", null);
    }

    /**
     * 失败响应（自定义错误码）
     *
     * @param code    业务错误码，对应 ErrorCode 中的编号
     * @param message 用户可见的错误提示
     */
    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }

    /**
     * 失败响应（默认 500 系统错误码）
     *
     * @param message 用户可见的错误提示
     */
    public static <T> Result<T> fail(String message) {
        return new Result<>(500, message, null);
    }
}
