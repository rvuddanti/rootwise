from rootwise_notify.application.retry import previous_failures, should_park


def test_no_headers_means_first_attempt():
    assert previous_failures(None, "notify.email") == 0
    assert previous_failures({}, "notify.email") == 0


def test_counts_only_rejections_from_this_queue():
    headers = {"x-death": [
        {"queue": b"notify.email", "reason": b"rejected", "count": 2, "exchange": b"rootwise.notifications"},
        {"queue": "notify.email.retry", "reason": "expired", "count": 2},
        {"queue": "notify.inapp", "reason": "rejected", "count": 5},
    ]}
    assert previous_failures(headers, "notify.email") == 2
    assert previous_failures(headers, "notify.inapp") == 5


def test_parks_on_the_last_attempt():
    assert not should_park(1, 4)
    assert not should_park(3, 4)
    assert should_park(4, 4)
