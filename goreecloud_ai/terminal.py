"""Ask the person at the terminal, even when standard input carries a prompt."""
import os
import termios

from .history import HistoryError


def ask_yes(text, question, *, terminal="/dev/tty"):
    """Show text and wait for a typed yes. Anything else is no.

    Without a terminal there is nobody to ask, so this refuses.
    """
    try:
        fd = os.open(terminal, os.O_RDWR | os.O_NOCTTY | os.O_CLOEXEC)
    except OSError:
        raise HistoryError("There is no terminal to ask for permission") from None
    try:
        if not os.isatty(fd):
            raise HistoryError("There is no terminal to ask for permission")
        _write(fd, text)
        # A yes typed or pasted before the text appeared does not count.
        termios.tcflush(fd, termios.TCIFLUSH)
        _write(fd, question + " Type yes to allow it, or anything else to stop: ")
        answer = b""
        while not answer.endswith(b"\n") and len(answer) < 256:
            part = os.read(fd, 256 - len(answer))
            if not part:
                break
            answer += part
        return answer.endswith(b"\n") and answer.strip().lower() == b"yes"
    except (OSError, termios.error):
        raise HistoryError("The terminal could not be used to ask for permission") from None
    finally:
        os.close(fd)


def _write(fd, text):
    data = text.encode("utf-8", "backslashreplace")
    while data:
        data = data[os.write(fd, data):]
