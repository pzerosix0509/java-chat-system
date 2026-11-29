package com.chatapp.user.auth;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Expected, user-presentable failure from the auth boundary. */
public class AuthFailure extends RuntimeException {

    private final String code;

    public AuthFailure(String code, String message) {
        super(message);
        this.code = code == null ? "UNKNOWN" : code;
    }

    public String code() {
        return code;
    }

    /** Unwrap async wrappers and map low-level failures without leaking secrets. */
    public static String message(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException
            || current instanceof ExecutionException) {
            current = current.getCause();
        }
        if (current instanceof AuthFailure failure) {
            return failure.getMessage();
        }
        if (current instanceof java.net.ConnectException
            || current instanceof java.net.SocketTimeoutException
            || current instanceof java.io.IOException) {
            return "Không thể kết nối đến server. Vui lòng kiểm tra server và thử lại.";
        }
        return "Yêu cầu không thành công. Vui lòng thử lại.";
    }
}
