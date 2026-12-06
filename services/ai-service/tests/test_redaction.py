from rootwise_ai.application.redaction import redact


def test_redacts_credentials_and_tokens():
    text = "login failed password=hunter2 token: abc123 Authorization: Bearer eyJhbGciOi.x.y"
    out = redact(text)
    assert "hunter2" not in out
    assert "abc123" not in out
    assert "eyJhbGciOi" not in out


def test_redacts_emails_and_aws_keys():
    out = redact("user jane.doe@example.com used AKIAABCDEFGHIJKLMNOP")
    assert "jane.doe@example.com" not in out
    assert "AKIAABCDEFGHIJKLMNOP" not in out


def test_redacts_card_numbers_but_not_timestamps():
    out = redact("charge 4111 1111 1111 1111 at epoch 1767261600123")
    assert "4111 1111 1111 1111" not in out
    assert "[REDACTED_PAN]" in out
    assert "1767261600123" in out  # 13 digits but fails Luhn: kept


def test_leaves_normal_log_lines_alone():
    line = "HikariPool-1 - Connection is not available, request timed out after 300ms"
    assert redact(line) == line
