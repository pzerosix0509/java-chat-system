# AUTH-02 — Reproducing the acceptance checks

This checklist covers [AUTH-02 #19](https://github.com/pzerosix0509/java-chat-system/issues/19). The agreed reset flow sends an OTP first and a generated password second. The generated password becomes the normal sign-in password after commit. Users can change it in the signed-in password form.

## Start a test instance

1. Use JDK 21, the Maven Wrapper and a disposable PostgreSQL database. For a fresh database run [install.sql](../../script/install.sql). For an existing database on the CORE-03 schema, apply [migration 004](../../script/migrations/004_password_reset_request_id.sql) before enabling reset. Earlier databases follow the migration order in the [script guide](../../script/README.md).
2. Keep the server configuration outside Git and point `CHATAPP_CONFIG` at it. The [CORE-01 guide](../core-01.md) describes the DB settings and how to run User App and the Java server.
3. Set `mail.enabled=true`, `mail.smtp.host`, `mail.smtp.port`, `mail.smtp.auth` and `mail.smtp.starttls.enable`. `mail.from` optionally overrides the sender. `mail.smtp.timeout.millis` defaults to 5000. Use `CHATAPP_SMTP_USERNAME`, `CHATAPP_SMTP_PASSWORD` and a separate `CHATAPP_RESET_OTP_SECRET` of at least 32 characters. For live SMTP, use the team's approved test mailbox and enable STARTTLS.
4. For the full verifier, set `CHATAPP_TEST_DB_URL`, `CHATAPP_TEST_DB_USERNAME` and `CHATAPP_TEST_DB_PASSWORD` for the disposable integration database. Use `python .github/scripts/verify_database.py --keep-databases --output <output-dir>` with the PostgreSQL client environment, then set `CHATAPP_DATA01_DB_URL` to the JDBC URL for `fresh_database` from the generated `summary.json`. Use the same DB credentials for both fixtures. Run `mvnw.cmd -B -ntp clean verify`. The SMTP integration test uses a loopback fixture. Confirm delivery separately in the approved inbox.

## Walk through acceptance

| QA case | Steps and expected result |
|---|---|
| TC-QAPROFILE-001 | Sign in as A, update A's profile and verify it persists after restarting the server. A duplicate email is rejected. Try reusing the current password and verify the existing session stays active. Change to a different password and verify the old password and previous sessions lose access. |
| TC-QAPROFILE-002 | Open Forgot password, submit the test email, read the six-digit OTP and enter it. Check the second email, return to Login and sign in with its password. Check that the old password and old token fail. |
| TC-QAPROFILE-003 | On a disposable fixture, simulate failed SMTP authentication, connection failure and a delivery timeout. If resending the first message fails, confirm with the previous unexpired OTP on the same form. A successful resend retires the previous OTP only when the replacement is saved. A failed second message leaves the current password and session usable while the OTP is retired. Check the console for outcome codes and absence of OTP values, message bodies, passwords and SMTP credentials. |

Issuance uses per-email and per-IP limits. Confirmation uses per-code and per-email limits. The counters reset on server restart. PostgreSQL stores a request UUID and OTP HMAC. Confirmation reserves a valid OTP before attempting the second email. The final transaction updates the password hash and ends old sessions.

## Developer evidence

- A local PostgreSQL 17.6/JDK 21 run exercised SMTP errors, concurrent confirmation, rollback and profile persistence.
- A separate JavaFX run with a real test mailbox delivered the SMTP smoke message, OTP and generated password. Sign-in with the new password worked and the old credentials failed. Negative JavaFX cases used a substitute mail gateway with real TCP and DB.
- Migration 004 was applied twice to a seeded database from the pre-migration baseline. Legacy rows remained available.
- Record independent QA and GitHub CI against the integrated PR build. Attach redacted JavaFX evidence to the PR and reference #19.
