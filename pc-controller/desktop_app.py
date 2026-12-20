"""Desktop application launcher for Argo PC Controller with System Tray persistence."""

from __future__ import annotations

import argparse
import os
import socket
import sys
import threading
import time
import traceback
import urllib.request
import webbrowser
from pathlib import Path

import psutil
import uvicorn

from app.config import BASE_DIR, IS_FROZEN, RESOURCE_DIR, get_data_dir, load_settings
from app.main import app


def _ensure_stdio_for_pythonw() -> None:
    """pythonw.exe sets sys.stdout and sys.stderr to None; redirect them so uvicorn logging works."""
    if sys.stdout is None or sys.stderr is None:
        log_path = get_data_dir() / "desktop.log"
        log_file = open(log_path, "a", encoding="utf-8", buffering=1)
        if sys.stdout is None:
            sys.stdout = log_file
        if sys.stderr is None:
            sys.stderr = log_file


def _ancestor_pids() -> set[int]:
    ancestors: set[int] = {os.getpid()}
    try:
        proc = psutil.Process(os.getpid())
        for p in proc.parents():
            ancestors.add(p.pid)
    except Exception:
        pass
    return ancestors


def _terminate_previous_instance(port: int) -> None:
    """Cleanly stop any previous FleetPulse instance holding the port without touching ancestors."""
    pid_file = get_data_dir() / "desktop.pid"
    protected = _ancestor_pids()
    candidate_pids: set[int] = set()

    if pid_file.exists():
        try:
            old_pid = int(pid_file.read_text(encoding="utf-8").strip())
            if old_pid not in protected:
                candidate_pids.add(old_pid)
        except Exception:
            pass

    for proc in psutil.process_iter(["pid", "name", "cmdline"]):
        try:
            pid = proc.info["pid"]
            if pid in protected:
                continue
            cmd = " ".join(proc.info.get("cmdline") or [])
            name = (proc.info.get("name") or "").lower()
            if ("python" in name and "desktop_app.py" in cmd) or (IS_FROZEN and name.startswith("argo") and "windows" in name or (IS_FROZEN and name == Path(sys.executable).name.lower())):
                candidate_pids.add(pid)
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            pass

    for pid in candidate_pids:
        if pid in protected:
            continue
        try:
            proc = psutil.Process(pid)
            for child in proc.children(recursive=True):
                if child.pid not in protected:
                    try:
                        child.terminate()
                    except Exception:
                        pass
            proc.terminate()
            proc.wait(timeout=4)
        except Exception:
            try:
                if pid not in protected:
                    psutil.Process(pid).kill()
            except Exception:
                pass

    deadline = time.time() + 5.0
    while time.time() < deadline:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            if s.connect_ex(("127.0.0.1", port)) != 0:
                break
        time.sleep(0.15)

    pid_file.write_text(str(os.getpid()), encoding="utf-8")


def _wait_for_server(url: str, thread: threading.Thread, timeout: float = 12.0) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if not thread.is_alive():
            return False
        try:
            with urllib.request.urlopen(url, timeout=1.0) as resp:
                if resp.status == 200:
                    return True
        except Exception:
            time.sleep(0.15)
    return False


def _startup_shortcut_path() -> Path:
    appdata = os.environ.get("APPDATA", "")
    return Path(appdata) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup" / "Argo Controller.lnk"


def _is_autostart_enabled() -> bool:
    return os.name == "nt" and _startup_shortcut_path().exists()


def _toggle_autostart() -> None:
    if os.name != "nt":
        return
    lnk = _startup_shortcut_path()
    if lnk.exists():
        lnk.unlink(missing_ok=True)
        return
    try:
        import subprocess

        if IS_FROZEN:
            target = str(Path(sys.executable).resolve())
            args_str = "--tray"
        else:
            pythonw = Path(sys.executable).with_name("pythonw.exe")
            target = str(pythonw if pythonw.exists() else sys.executable)
            args_str = "desktop_app.py --tray"
        ico = str(RESOURCE_DIR / "app" / "static" / "fleetpulse.ico")
        ps = (
            f'$ws=New-Object -ComObject WScript.Shell;'
            f'$sc=$ws.CreateShortcut("{lnk}");'
            f'$sc.TargetPath="{target}";'
            f'$sc.Arguments="{args_str}";'
            f'$sc.WorkingDirectory="{BASE_DIR}";'
            f'$sc.IconLocation="{ico}";'
            f'$sc.Save()'
        )
        subprocess.run(
            ["powershell", "-NoProfile", "-Command", ps],
            creationflags=subprocess.CREATE_NO_WINDOW,
            timeout=10,
        )
    except Exception:
        pass


def main() -> None:
    _ensure_stdio_for_pythonw()
    try:
        parser = argparse.ArgumentParser(description="Argo Multi-Device PC Controller")
        parser.add_argument("--host", default="0.0.0.0", help="Bind host (default 0.0.0.0 for Wi-Fi & tunnels)")
        parser.add_argument("--port", type=int, default=int(load_settings().get("port", 8765)), help="Server port")
        parser.add_argument("--web", action="store_true", help="Open in default web browser instead of native window")
        parser.add_argument("--tray", action="store_true", help="Start minimized in Windows System Tray")
        args = parser.parse_args()

        _terminate_previous_instance(args.port)

        config = uvicorn.Config(
            app,
            host=args.host,
            port=args.port,
            log_level="info",
            use_colors=False,
        )
        server = uvicorn.Server(config)

        thread = threading.Thread(target=server.run, daemon=True)
        thread.start()

        local_ui_url = f"http://127.0.0.1:{args.port}"
        if not _wait_for_server(f"{local_ui_url}/api/health", thread):
            raise RuntimeError(f"Argo server failed to start on port {args.port}. Check data/desktop.log.")

        if args.web:
            webbrowser.open(local_ui_url)
            try:
                while thread.is_alive():
                    time.sleep(0.5)
            except KeyboardInterrupt:
                server.should_exit = True
            return

        try:
            import webview

            window = webview.create_window(
                "Argo — Multi-Device PC Controller",
                local_ui_url,
                width=1360,
                height=860,
                min_size=(920, 620),
                hidden=args.tray,
            )

            quitting = {"flag": False}
            tray_icon_holder: dict[str, object] = {"icon": None}

            def _on_closing() -> bool:
                if quitting["flag"]:
                    return True
                try:
                    window.hide()
                    return False
                except Exception:
                    return True

            window.events.closing += _on_closing

            def _start_tray() -> None:
                try:
                    import pystray
                    from PIL import Image

                    ico_path = RESOURCE_DIR / "app" / "static" / "fleetpulse.ico"
                    img = Image.open(ico_path) if ico_path.exists() else Image.new("RGBA", (64, 64), (37, 99, 235, 255))

                    def on_open(_icon, _item):
                        try:
                            window.show()
                            window.restore()
                        except Exception:
                            pass

                    def on_toggle_startup(icon, _item):
                        _toggle_autostart()
                        icon.update_menu()

                    def on_quit(icon, _item):
                        quitting["flag"] = True
                        try:
                            icon.stop()
                        except Exception:
                            pass
                        try:
                            window.destroy()
                        except Exception:
                            pass

                    menu = pystray.Menu(
                        pystray.MenuItem("Open Argo", on_open, default=True),
                        pystray.MenuItem(
                            "Start with Windows",
                            on_toggle_startup,
                            checked=lambda _item: _is_autostart_enabled(),
                        ),
                        pystray.MenuItem("Quit Server", on_quit),
                    )
                    tray = pystray.Icon("Argo", img, "Argo Controller (Running)", menu)
                    tray_icon_holder["icon"] = tray
                    tray.run()
                except Exception:
                    pass

            threading.Thread(target=_start_tray, daemon=True).start()
            webview.start()
        except Exception as exc:
            print(f"Native window unavailable ({exc}); opening browser at {local_ui_url}")
            webbrowser.open(local_ui_url)
            try:
                while thread.is_alive():
                    time.sleep(0.5)
            except KeyboardInterrupt:
                pass
        finally:
            server.should_exit = True
            try:
                icon = tray_icon_holder.get("icon")
                if icon is not None:
                    icon.stop()  # type: ignore[attr-defined]
            except Exception:
                pass
            try:
                app.state.tunnel.stop()
            except Exception:
                pass
    except Exception:
        traceback.print_exc()
        raise


if __name__ == "__main__":
    main()
