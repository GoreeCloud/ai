"""Single-owner synchronous execution checkpoints; not an in-flight interrupt."""
import time

from .gateway import GatewayError, TransportDeadlineExceeded

MAX_EXECUTION_SECONDS = 300
MAX_EXECUTION_REQUESTS = 32


class ExecutionController:
    """Cooperative boundary checks for trusted synchronous operations.

    A caller may signal cancellation with a threading.Event. This controller
    starts no threads, schedules no work and cannot interrupt a blocked
    operation. The owner alone may call step(), checkpoint() and finish().
    Cancellation and expiration are sticky once observed.
    """

    def __init__(self, *, request_limit, acceptance_seconds=None, cancel_event=None,
                 shared_transport=False):
        if type(request_limit) is not int or not 1 <= request_limit <= MAX_EXECUTION_REQUESTS:
            raise GatewayError("Invalid execution request budget")
        if acceptance_seconds is not None and (
            type(acceptance_seconds) is not int
            or not 1 <= acceptance_seconds <= MAX_EXECUTION_SECONDS
        ):
            raise GatewayError("Invalid execution acceptance deadline")
        if type(shared_transport) is not bool or (shared_transport and acceptance_seconds is None):
            raise GatewayError("Shared transport requires an execution acceptance deadline")
        self._shared_transport = shared_transport
        self._limit = request_limit
        self._seconds = acceptance_seconds
        self._cancel = cancel_event
        self._start = time.monotonic()
        self._deadline = None if acceptance_seconds is None else self._start + acceptance_seconds
        self._attempted = 0
        self._accepted = 0
        self._status = "active"
        self._ended = None

    def _stop(self, status):
        if self._status == "active":
            self._status = status
            self._ended = time.monotonic()

    def checkpoint(self):
        if self._status != "active":
            raise GatewayError("Execution is no longer active")
        if self._cancel is not None and self._cancel.is_set():
            self._stop("cancelled")
            raise GatewayError("Execution cancelled at checkpoint")
        if self._deadline is not None and time.monotonic() >= self._deadline:
            self._stop("deadline-exceeded")
            raise GatewayError("Execution acceptance deadline exceeded")

    def transport_deadline(self):
        """Return the same absolute deadline at each authorized checkpoint."""
        self.checkpoint()
        if not self._shared_transport:
            raise GatewayError("Shared transport deadline not enabled")
        return self._deadline

    def step(self, operation):
        self.checkpoint()
        if self._attempted >= self._limit:
            self._stop("request-budget-exhausted")
            raise GatewayError("Execution request budget exhausted")
        self._attempted += 1
        try:
            result = operation()
            self.checkpoint()
        except TransportDeadlineExceeded:
            self._stop("deadline-exceeded" if self._shared_transport else "failed")
            raise
        except BaseException:
            self._stop("failed")
            raise
        self._accepted += 1
        return result

    def finish(self):
        self.checkpoint()
        if self._accepted != self._attempted:
            self._stop("failed")
            raise GatewayError("Execution contains an incomplete step")
        self._stop("completed")
        return self.receipt()

    def receipt(self):
        """Minimized snapshot; no input, response, provider ID or credential."""
        end = self._ended if self._ended is not None else time.monotonic()
        return {
            "schema": 1,
            "status": self._status,
            "request_limit": self._limit,
            "steps_attempted": self._attempted,
            "steps_accepted": self._accepted,
            "acceptance_seconds": self._seconds,
            "elapsed_ms": round((end - self._start) * 1000, 2),
            "deadline_semantics": ("shared-transport" if self._shared_transport
                                   else "cooperative-checkpoints"),
        }
