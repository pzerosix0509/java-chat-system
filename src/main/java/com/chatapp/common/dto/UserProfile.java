package com.chatapp.common.dto;

import java.time.LocalDate;

public record UserProfile (
    String username,
    String fullname,
    String address,
    LocalDate birthDate,
    String gender,
    String email
) {}
