package com.chatapp.common.dto;

import java.time.LocalDate;

public record ProfileUpdate(
        String fullName,
        String address,
        LocalDate birthDate,
        String gender,
        String email
) {
    public ProfileUpdate {
        fullName = fullName == null ? "" : fullName.trim();
        email = email == null ? "" : email.trim();
        address = address == null || address.isBlank() ? null : address.trim();
    }
}