package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles authenticated spam report submissions from user clients. */
public final class SpamReportHandler {
    private static final Logger LOG = LoggerFactory.getLogger(SpamReportHandler.class);
    private final AccountAuthService accountAuth;
    private final SpamReportService reports;

    public SpamReportHandler(AccountAuthService accountAuth, SpamReportService reports) {
        this.accountAuth = accountAuth;
        this.reports = reports;
    }

    public void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.REPORT_CREATE.name(), (payload, peer) -> create(router, payload, peer));
    }

    private ObjectNode create(MessageRouter router, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long reporterId = router.authenticatedUserId(peer);
        accountAuth.requireUserRole(reporterId);

        String reason = text(payload, "reason", "SPAM");
        String details = text(payload, "details", "");
        Long messageId = nullablePositive(payload, "messageId");
        try {
            long reportId;
            long reportedUserId = positiveOrZero(payload, "reportedUserId");
            if (reportedUserId > 0) {
                reportId = reports.createByUserId(reporterId, reportedUserId, messageId, reason, details);
            } else {
                String username = text(payload, "reportedUsername", "");
                if (username.isBlank()) throw new Protocol.Failure("VALIDATION", "Vui lòng nhập người dùng cần báo cáo.");
                reportId = reports.createByUsername(reporterId, username, messageId, reason, details);
            }
            return Protocol.object().put("reportId", reportId).put("status", "OPEN");
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", message(failure, "Không thể gửi báo cáo."));
        } catch (SQLException failure) {
            LOG.error("Spam report create failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể gửi báo cáo lúc này.");
        }
    }

    private static String text(ObjectNode payload, String field, String fallback) {
        var value = payload.get(field);
        if (value == null || !value.isTextual()) return fallback;
        return value.textValue();
    }
    private static long positiveOrZero(ObjectNode payload, String field) {
        var value = payload.get(field);
        if (value == null || !value.canConvertToLong()) return 0;
        long v = value.longValue();
        return v > 0 ? v : 0;
    }
    private static Long nullablePositive(ObjectNode payload, String field) {
        long v = positiveOrZero(payload, field);
        return v > 0 ? v : null;
    }
    private static String message(IllegalArgumentException failure, String fallback) {
        return failure.getMessage() == null || failure.getMessage().isBlank() ? fallback : failure.getMessage();
    }
}
