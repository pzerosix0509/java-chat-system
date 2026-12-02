package com.chatapp.common.security;

import com.password4j.Argon2Function;
import com.password4j.BcryptFunction;
import com.password4j.Password;
import com.password4j.types.Argon2;
import com.password4j.types.Bcrypt;
import java.nio.charset.StandardCharsets;

public final class PasswordHasher {
    private final boolean bcrypt;

    public PasswordHasher(String algorithm) {
        bcrypt = switch (algorithm) {
            case "bcrypt" -> true;
            case "argon2id" -> false;
            default -> throw new IllegalArgumentException("Unknown password algorithm");
        };
    }

    public boolean supports(String password) {
        return !bcrypt || fitsBcrypt(password);
    }

    public String hash(String password) {
        if (bcrypt) {
            if (!fitsBcrypt(password)) throw new IllegalArgumentException("Password exceeds bcrypt limit");
            return Password.hash(password).with(BcryptFunction.getInstance(Bcrypt.B, 12)).getResult();
        }
        return Password.hash(password).addRandomSalt(16)
            .with(Argon2Function.getInstance(65536, 3, 1, 32, Argon2.ID)).getResult();
    }

    public boolean verify(String password, String encoded) {
        if (encoded.startsWith("$argon2id$"))
            return Password.check(password, encoded).with(Argon2Function.getInstanceFromHash(encoded));
        return encoded.startsWith("$2") && fitsBcrypt(password)
            && Password.check(password, encoded).with(BcryptFunction.getInstanceFromHash(encoded));
    }

    private static boolean fitsBcrypt(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
