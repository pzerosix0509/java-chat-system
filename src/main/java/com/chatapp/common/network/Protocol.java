package com.chatapp.common.network;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** UTF-8 JSON lines. Each connection owns one buffered input for its lifetime. */
public final class Protocol {
    public static final int VERSION = 1;
    public static final int MAX_FRAME_BYTES = 65536;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private Protocol() {}

    public static final class Failure extends IOException {
        private final String code;

        public Failure(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() { return code; }
    }

    public static ObjectNode object() { return JSON.createObjectNode(); }

    static ObjectNode header(String type) {
        return object().put("version", VERSION).put("type", type);
    }

    public static ObjectNode request(String type, String id, ObjectNode payload) {
        return header(type).put("requestId", id).set("payload", payload);
    }

    public static ObjectNode success(String id, ObjectNode result) {
        return header("RESPONSE").put("requestId", id).put("ok", true).set("result", result);
    }

    public static ObjectNode error(String id, Failure failure) {
        var response = header("RESPONSE").put("requestId", id).put("ok", false);
        response.putObject("error").put("code", failure.code()).put("message", failure.getMessage());
        return response;
    }

    public static ObjectNode event(String topic, ObjectNode payload) {
        return header("EVENT").put("event", topic).set("payload", payload);
    }

    public static void checkVersion(ObjectNode packet) throws Failure {
        if (!packet.path("version").isInt() || packet.path("version").intValue() != VERSION)
            throw new Failure("VERSION", "Expected protocol version 1");
    }

    public static ObjectNode read(InputStream input) throws IOException {
        var frame = new ByteArrayOutputStream();
        int next;
        while ((next = input.read()) != '\n') {
            if (next < 0) {
                if (frame.size() == 0) return null;
                throw new Failure("MALFORMED", "Unterminated frame");
            }
            if (frame.size() == MAX_FRAME_BYTES) throw new Failure("OVERSIZE", "Frame exceeds 64 KiB");
            frame.write(next);
        }
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frame.toByteArray())).toString();
            if (JSON.readTree(json) instanceof ObjectNode packet) return packet;
        } catch (JsonProcessingException | CharacterCodingException invalid) {
            // Parser diagnostics may contain private payloads.
        }
        throw new Failure("MALFORMED", "Expected a UTF-8 JSON object");
    }

    public static void write(OutputStream output, ObjectNode packet) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(packet);
        if (bytes.length > MAX_FRAME_BYTES) throw new Failure("OVERSIZE", "Frame exceeds 64 KiB");
        output.write(bytes);
        output.write('\n');
        output.flush();
    }
}
