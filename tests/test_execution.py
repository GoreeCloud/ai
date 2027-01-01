"""Cooperative execution controls, with a deterministic clock."""
from threading import Event

import pytest

from goreecloud_ai import execution
from goreecloud_ai.execution import ExecutionController
from goreecloud_ai.gateway import GatewayError


@pytest.fixture
def clock(monkeypatch):
    now = [100.0]
    monkeypatch.setattr(execution.time, "monotonic", lambda: now[0])
    return now


@pytest.mark.parametrize("kwargs", [
    {"request_limit": 0}, {"request_limit": 33}, {"request_limit": True},
    {"request_limit": 1, "acceptance_seconds": 0},
    {"request_limit": 1, "acceptance_seconds": 301},
    {"request_limit": 1, "acceptance_seconds": 1.5},
])
def test_invalid_limits(kwargs):
    with pytest.raises(GatewayError):
        ExecutionController(**kwargs)


def test_success_receipt_and_single_use(clock):
    control = ExecutionController(request_limit=2, acceptance_seconds=3)
    assert control.step(lambda: "private-data") == "private-data"
    clock[0] += .5
    assert control.step(lambda: "second") == "second"
    receipt = control.finish()
    assert receipt == {
        "schema": 1, "status": "completed", "request_limit": 2,
        "steps_attempted": 2, "steps_accepted": 2, "acceptance_seconds": 3,
        "elapsed_ms": 500.0, "deadline_semantics": "cooperative-checkpoints",
    }
    clock[0] += 5
    assert control.receipt() == receipt
    with pytest.raises(GatewayError, match="no longer active"):
        control.step(lambda: pytest.fail("terminal execution resumed"))


def test_deadline_before_request(clock):
    control = ExecutionController(request_limit=2, acceptance_seconds=1)
    clock[0] += 1
    with pytest.raises(GatewayError, match="deadline exceeded"):
        control.step(lambda: pytest.fail("expired request executed"))
    assert control.receipt()["status"] == "deadline-exceeded"
    assert control.receipt()["steps_attempted"] == 0


def test_late_result_discarded(clock):
    control = ExecutionController(request_limit=2, acceptance_seconds=1)
    def late():
        clock[0] += 2
        return "late-private-result"
    with pytest.raises(GatewayError, match="deadline exceeded"):
        control.step(late)
    receipt = control.receipt()
    assert receipt["steps_attempted"] == 1 and receipt["steps_accepted"] == 0
    assert receipt["status"] == "deadline-exceeded"
    with pytest.raises(GatewayError, match="no longer active"):
        control.step(lambda: pytest.fail("late execution resumed"))


def test_cancel_before_and_during_steps(clock):
    for during in (False, True):
        event = Event()
        control = ExecutionController(request_limit=2, cancel_event=event)
        if not during:
            event.set()
        def operation():
            assert during
            event.set()
            return "discard"
        with pytest.raises(GatewayError, match="cancelled"):
            control.step(operation)
        receipt = control.receipt()
        assert receipt["status"] == "cancelled"
        assert receipt["steps_attempted"] == int(during)
        assert receipt["steps_accepted"] == 0
        event.clear()
        with pytest.raises(GatewayError, match="no longer active"):
            control.step(lambda: pytest.fail("cancelled execution resumed"))


def test_request_budget_and_failure_are_sticky(clock):
    control = ExecutionController(request_limit=1)
    control.step(lambda: "complete")
    with pytest.raises(GatewayError, match="budget exhausted"):
        control.step(lambda: pytest.fail("excess request executed"))
    assert control.receipt()["status"] == "request-budget-exhausted"
    control = ExecutionController(request_limit=2)
    def failure():
        raise GatewayError("private failure")
    with pytest.raises(GatewayError):
        control.step(failure)
    assert control.receipt()["status"] == "failed"
    assert control.receipt()["steps_accepted"] == 0
    assert "private" not in str(control.receipt())
    with pytest.raises(GatewayError, match="no longer active"):
        control.finish()


def test_deadline_between_last_step_and_finish(clock):
    control = ExecutionController(request_limit=1, acceptance_seconds=1)
    control.step(lambda: "complete")
    clock[0] += 1
    with pytest.raises(GatewayError, match="deadline exceeded"):
        control.finish()
    assert control.receipt()["status"] == "deadline-exceeded"
