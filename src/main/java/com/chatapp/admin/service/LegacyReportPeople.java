package com.chatapp.admin.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.dto.UserRow.Status;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

// Isolated fixtures for the unrelated mock group and spam screens. Never submit these IDs.
final class LegacyReportPeople {

    private static final LegacyReportPeople INSTANCE =
        new LegacyReportPeople();

    private final ObservableList<UserRow> users =
        FXCollections.observableArrayList();

    private LegacyReportPeople() {
        seedUsers();
    }

    public static LegacyReportPeople getInstance() {
        return INSTANCE;
    }

    public ObservableList<UserRow> getUsers() {
        return users;
    }

    public void lockUser(
        UserRow user,
        LocalDateTime lockedUntil,
        String reason
    ) {
        user.setStatus(Status.LOCKED);
        user.setLockedUntil(lockedUntil);
        user.setLockReason(reason);
    }

    private void seedUsers() {
        users.addAll(
            createSeed(
                1, "truongduyphu", "Trương Duy Phú",
                "Thủ Đức, TP.HCM", LocalDate.of(2002, 8, 14),
                "Nam", "phu.truong@gmail.com",
                LocalDateTime.of(2024, 10, 12, 8, 45),
                Status.ACTIVE
            ),
            createSeed(
                2, "tuanvan", "Tuấn Văn",
                "Quận 7, TP.HCM", LocalDate.of(2002, 3, 21),
                "Nam", "tuan.van@gmail.com",
                LocalDateTime.of(2024, 10, 8, 19, 20),
                Status.ACTIVE
            ),
            createSeed(
                3, "duyhieu", "Duy Hiếu",
                "Bình Thạnh, TP.HCM", LocalDate.of(2001, 11, 9),
                "Nam", "hieu.duy@gmail.com",
                LocalDateTime.of(2024, 10, 2, 12, 10),
                Status.LOCKED
            ),
            createSeed(
                4, "tuananh", "Tuấn Anh",
                "Quận 3, TP.HCM", LocalDate.of(2003, 5, 26),
                "Nam", "anh.tuan@gmail.com",
                LocalDateTime.of(2024, 9, 29, 9, 30),
                Status.ACTIVE
            ),
            createSeed(
                5, "huuhiep", "Hữu Hiệp",
                "Gò Vấp, TP.HCM", LocalDate.of(2002, 12, 18),
                "Nam", "hiep.huu@gmail.com",
                LocalDateTime.of(2024, 9, 22, 14, 15),
                Status.ACTIVE
            ),
            createSeed(
                6, "dophuc", "Đỗ Phúc",
                "Tân Bình, TP.HCM", LocalDate.of(2001, 7, 7),
                "Nam", "phuc.do@gmail.com",
                LocalDateTime.of(2024, 9, 17, 10, 0),
                Status.ACTIVE
            ),
            createSeed(
                7, "lewlew", "Lew.Lew",
                "Quận 1, TP.HCM", LocalDate.of(2002, 1, 30),
                "Khác", "lew@gmail.com",
                LocalDateTime.of(2024, 9, 10, 15, 35),
                Status.LOCKED
            )
        );

        users.stream()
            .filter(user -> user.getStatus() == Status.LOCKED)
            .forEach(user -> {
                user.setLockedUntil(LocalDateTime.now().plusDays(7));
                user.setLockReason("Vi phạm quy định cộng đồng");
            });
    }

    private UserRow createSeed(
        long id,
        String username,
        String fullName,
        String address,
        LocalDate birthDate,
        String gender,
        String email,
        LocalDateTime createdAt,
        Status status
    ) {
        return new UserRow(
            id,
            username,
            fullName,
            address,
            birthDate,
            gender,
            email,
            createdAt,
            status
        );
    }
}
