package com.chatapp.server;

/** Explicitly public fake endpoints for UI rendering tests, never production wiring. */
public final class PublicTestHandlers {
    private PublicTestHandlers() { }
    public static void register(MessageRouter router, String type, MessageRouter.Handler handler) {
        router.registerPublic(type, handler);
    }
}
