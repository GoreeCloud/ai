"""Owner-local profile registry. Not authentication or multi-user authorization."""
from dataclasses import dataclass, asdict
import json
import os
from pathlib import Path
import re
import stat
from .gateway import LocalEndpoint, ModelGateway, GatewayError

_ID = re.compile(r"[a-z][a-z0-9-]{0,47}\Z", re.ASCII)
_MAX = 4096

class AccountError(RuntimeError):
    pass

def _id(value):
    if not isinstance(value, str) or not _ID.fullmatch(value):
        raise AccountError("Account ID must be 1–48 lowercase ASCII letters, digits or hyphens, starting with a letter")
    return value

@dataclass(frozen=True)
class Account:
    id: str
    name: str
    endpoint: str
    model: str

    def __post_init__(self):
        _id(self.id)
        if not isinstance(self.name, str) or not 1 <= len(self.name) <= 80 or self.name != self.name.strip() or not self.name.isprintable():
            raise AccountError("Invalid account name")
        if not isinstance(self.model, str) or not 1 <= len(self.model) <= 256 or self.model != self.model.strip() or not self.model.isprintable():
            raise AccountError("Invalid model ID")
        if not isinstance(self.endpoint, str) or len(self.endpoint) > 256:
            raise AccountError("Invalid endpoint")
        try:
            LocalEndpoint.parse(self.endpoint)
        except GatewayError:
            raise AccountError("Account requires a numeric loopback endpoint") from None

    @property
    def token_variable(self):
        return "GCAI_ACCOUNT_TOKEN_" + self.id.upper().replace("-", "_")

    def gateway(self, env):
        # No ambient/global credential fallback, even for another local account.
        return ModelGateway(self.endpoint, env.get(self.token_variable, ""))

class AccountStore:
    """Only an OS-account-private, explicit local directory; no shared-host security claim."""
    def __init__(self, root: Path):
        self.root = Path(root)
        if not self.root.is_absolute():
            raise AccountError("An absolute private state directory is required")

    def _open(self, create=False):
        try:
            if create:
                self.root.mkdir(mode=0o700, exist_ok=True)
            fd = os.open(self.root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            s = os.fstat(fd)
            if s.st_uid != os.getuid() or stat.S_IMODE(s.st_mode) != 0o700:
                os.close(fd)
                raise AccountError("State directory must belong to the current OS user and have mode 0700")
            return fd
        except OSError:
            raise AccountError("Private account directory unavailable") from None

    def add(self, account: Account):
        if not isinstance(account, Account):
            raise AccountError("Invalid account")
        data = json.dumps(asdict(account), ensure_ascii=True, sort_keys=True).encode("ascii") + b"\n"
        if len(data) > _MAX:
            raise AccountError("Account configuration too large")
        root = self._open(create=True)
        try:
            # Exclusive creation prevents overwriting an existing account.
            fd = os.open(account.id + ".json", os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=root)
            with os.fdopen(fd, "wb") as f:
                f.write(data)
                f.flush()
                os.fsync(f.fileno())
            os.fsync(root)
        except FileExistsError:
            raise AccountError("Account ID already exists") from None
        except OSError:
            raise AccountError("Account creation failed; inspect state before retrying") from None
        finally:
            os.close(root)

    def _read(self, root, account_id):
        _id(account_id)
        try:
            fd = os.open(account_id + ".json", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=root)
            with os.fdopen(fd, "rb") as f:
                s = os.fstat(f.fileno())
                if not stat.S_ISREG(s.st_mode) or s.st_uid != os.getuid() or stat.S_IMODE(s.st_mode) != 0o600 or s.st_nlink != 1:
                    raise AccountError("Account file is not private and regular")
                data = f.read(_MAX+1)
            if len(data) > _MAX:
                raise AccountError("Account configuration too large")
            account = Account(**json.loads(data))
            if account.id != account_id:
                raise AccountError("Account identity mismatch")
            return account
        except (OSError, ValueError, TypeError):
            raise AccountError("Account unavailable or malformed") from None

    def get(self, account_id):
        root = self._open()
        try:
            return self._read(root, account_id)
        finally:
            os.close(root)

    def list(self):
        root = self._open()
        try:
            return [self._read(root, x[:-5]) for x in sorted(os.listdir(root)) if x.endswith(".json") and _ID.fullmatch(x[:-5])]
        finally:
            os.close(root)
