package com.chatapp.user.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class ChatClientAuthGatewayTest {

    @Test
    void parsesSuccessfulResponseIntoAuthResult() {
        String json = """
            {"version":1,"type":"RESPONSE","requestId":"AUTH_LOGIN-1","ok":true,
             "result":{"sessionToken":"tok-9","userId":9,"username":"hieu",
                       "fullName":"Hieu Nguyen","role":"USER"}}
            """;

        AuthResult result = ChatClientAuthGateway.parseResponse(json, "AUTH_LOGIN-1");

        assertEquals("tok-9", result.sessionToken());
        assertEquals(9L, result.userId());
        assertEquals("hieu", result.username());
        assertEquals("Hieu Nguyen", result.fullName());
        assertEquals("USER", result.role());
    }

    @Test
    void mapsServerErrorWithoutLeakingPayload() {
        String json = """
            {"version":1,"requestId":"AUTH_LOGIN-2","ok":false,
             "error":{"code":"INVALID_CREDENTIALS","message":"Sai tên đăng nhập hoặc mật khẩu."}}
            """;

        AuthFailure failure = assertThrows(
            AuthFailure.class,
            () -> ChatClientAuthGateway.parseResponse(json, "AUTH_LOGIN-2")
        );

        assertEquals("INVALID_CREDENTIALS", failure.code());
        assertEquals("Sai tên đăng nhập hoặc mật khẩu.", failure.getMessage());
    }

    @Test
    void rejectsWrongRequestIdAndVersion() {
        String wrongId = """
            {"version":1,"requestId":"other","ok":false,
             "error":{"code":"X","message":"no"}}
            """;
        String wrongVersion = """
            {"version":2,"requestId":"AUTH_LOGIN-3","ok":false,
             "error":{"code":"X","message":"no"}}
            """;

        assertEquals("REQUEST_ID", assertThrows(
            AuthFailure.class,
            () -> ChatClientAuthGateway.parseResponse(wrongId, "AUTH_LOGIN-3")
        ).code());
        assertEquals("VERSION", assertThrows(
            AuthFailure.class,
            () -> ChatClientAuthGateway.parseResponse(wrongVersion, "AUTH_LOGIN-3")
        ).code());
    }

    @Test
    void rejectsMalformedResponseAndMissingSession() {
        String malformed = "{not json";
        String noSession = """
            {"version":1,"requestId":"AUTH_REGISTER-1","ok":true,
             "result":{"userId":10,"username":"hieu"}}
            """;

        assertEquals("MALFORMED", assertThrows(
            AuthFailure.class,
            () -> ChatClientAuthGateway.parseResponse(malformed, "AUTH_REGISTER-1")
        ).code());
        assertEquals("NO_SESSION", assertThrows(
            AuthFailure.class,
            () -> ChatClientAuthGateway.parseResponse(noSession, "AUTH_REGISTER-1")
        ).code());
    }

    @Test
    void closedGatewayFailsWithoutOpeningASocket() {
        ChatClientAuthGateway gateway = new ChatClientAuthGateway(
            "127.0.0.1", 1, Duration.ofMillis(50)
        );
        gateway.close();

        assertTrue(gateway.login(new LoginRequest("hieu", "secret12"))
            .isCompletedExceptionally());
        assertTrue(gateway.logout("tok").isCompletedExceptionally());
    }
}
