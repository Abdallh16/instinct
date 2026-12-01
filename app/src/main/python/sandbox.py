"""Runs agent-written Python inside the dedicated :py process. Best-effort guard, not a security boundary."""
import builtins, io, json, os, sys, traceback

_BLOCKED = ["socket", "_socket", "subprocess", "ctypes", "_ctypes", "multiprocessing", "ssl", "http", "urllib", "ftplib", "smtplib", "telnetlib", "asyncio", "webbrowser", "pty", "pdb"]
_ROOT = None
_inited = False


def _inside(path):
    try:
        p = os.path.realpath(path if isinstance(path, (str, bytes)) else str(path))
        if isinstance(p, bytes):
            p = p.decode()
        return p == _ROOT or p.startswith(_ROOT + os.sep)
    except Exception:
        return False


def _guard_path(fn, name):
    def wrapper(path, *a, **k):
        if isinstance(path, int):
            return fn(path, *a, **k)
        if not _inside(path):
            raise PermissionError("%s: path outside the app folder is not allowed" % name)
        return fn(path, *a, **k)
    return wrapper


def _init(root):
    global _ROOT, _inited
    _ROOT = os.path.realpath(root)
    os.makedirs(_ROOT, exist_ok=True)
    os.chdir(_ROOT)
    if _inited:
        return
    for m in _BLOCKED:
        sys.modules[m] = None  # import raises ImportError
    def _no(*a, **k):
        raise PermissionError("not allowed")
    for n in ["system", "popen", "fork", "forkpty", "kill", "killpg", "execv", "execve", "execl", "execle", "execlp", "execlpe", "execvp", "execvpe",
              "spawnl", "spawnle", "spawnlp", "spawnlpe", "spawnv", "spawnve", "spawnvp", "spawnvpe", "posix_spawn", "posix_spawnp", "setuid", "setgid", "chroot"]:
        if hasattr(os, n):
            setattr(os, n, _no)
    builtins.open = _guard_path(builtins.open, "open")
    io.open = builtins.open
    for n in ["listdir", "scandir", "remove", "unlink", "rmdir", "mkdir", "makedirs", "rename", "replace", "chdir", "stat", "walk"]:
        if hasattr(os, n):
            setattr(os, n, _guard_path(getattr(os, n), n))
    try:
        import resource
        resource.setrlimit(resource.RLIMIT_FSIZE, (50 * 1024 * 1024, 50 * 1024 * 1024))
    except Exception:
        pass
    _inited = True


class _Cap(io.StringIO):
    LIMIT = 20000
    def write(self, s):
        if self.tell() < self.LIMIT:
            super().write(s[: self.LIMIT - self.tell()])
        return len(s)


def run(code, root):
    _init(root)
    out, err = _Cap(), _Cap()
    old = sys.stdout, sys.stderr
    sys.stdout, sys.stderr = out, err
    ok = True
    try:
        exec(compile(code, "<agent>", "exec"), {"__name__": "__main__"})
    except SystemExit:
        pass
    except BaseException:
        ok = False
        traceback.print_exc(limit=6, file=err)
    finally:
        sys.stdout, sys.stderr = old
    return json.dumps({"ok": ok, "stdout": out.getvalue(), "stderr": err.getvalue()})
