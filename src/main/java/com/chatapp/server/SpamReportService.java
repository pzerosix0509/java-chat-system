package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.SpamReportDao;
import java.sql.SQLException;
import java.util.Objects;

/** Server-side service for creating spam reports. */
public final class SpamReportService {
    private final DbUtil database;
    private final SpamReportDao reports;

    public SpamReportService(DbUtil database) {
        this(database, new SpamReportDao());
    }

    public SpamReportService(DbUtil database, SpamReportDao reports) {
        this.database = Objects.requireNonNull(database, "database");
        this.reports = Objects.requireNonNull(reports, "reports");
    }

    public long createByUserId(long reporterId, long reportedUserId, Long messageId, String reason, String details) throws SQLException {
        return database.inTransaction(connection -> reports.create(connection, reporterId, reportedUserId, messageId, reason, details).reportId());
    }

    public long createByUsername(long reporterId, String reportedUsername, Long messageId, String reason, String details) throws SQLException {
        return database.inTransaction(connection -> {
            long reportedUserId = reports.findActiveUserIdByUsername(connection, reportedUsername)
                    .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy người dùng bị báo cáo."));
            return reports.create(connection, reporterId, reportedUserId, messageId, reason, details).reportId();
        });
    }
}
