package com.tidechat.app;

/** Transport-level failure with a kind that the UI can translate into friendly advice. */
public class ApiException extends Exception {
    public enum Kind { HTTP, NETWORK, STREAM, INTERRUPTED, PROTOCOL, CANCELLED }

    public final Kind kind;
    public final int status;

    public ApiException(Kind kind, String message, int status) {
        super(message == null ? "" : message);
        this.kind = kind;
        this.status = status;
    }

    public boolean isAuth() {
        return kind == Kind.HTTP && (status == 401 || status == 403);
    }

    public String friendly() {
        if (kind == Kind.NETWORK) {
            return "网络连接失败，请检查网络后重试";
        }
        if (isAuth()) {
            return "API Key 无效或已过期，请到设置中检查";
        }
        if (kind == Kind.HTTP) {
            if (status == 402) return "账户余额不足，请前往 DeepSeek 开放平台充值";
            if (status == 429) return "请求过于频繁或已达到限额，请稍后再试";
            if (status == 400) return "请求参数有误：" + getMessage();
            if (status == 404) return "接口地址不存在，请检查 Base URL";
            if (status >= 500) return "DeepSeek 服务暂时不可用，请稍后重试";
            return "请求失败（" + status + "）：" + getMessage();
        }
        if (kind == Kind.INTERRUPTED) {
            return "连接意外中断，可点击重试";
        }
        if (kind == Kind.PROTOCOL) {
            return "接口返回了无法识别的数据：" + getMessage();
        }
        if (kind == Kind.CANCELLED) {
            return "已停止生成";
        }
        return getMessage().isEmpty() ? "请求失败，请重试" : getMessage();
    }
}
