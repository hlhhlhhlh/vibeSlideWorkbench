"""Configuration and process supervision for the Windows workbench."""
import getpass
import ipaddress
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
import webbrowser

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / "slidebranch.json"
# Old configurations may still contain these keys. Never pass them to either service.
RETIRED = {"SLIDEBRANCH_CLOUD_ALLOWED_EMAILS", "SLIDEBRANCH_CLOUD_ALLOWED_EMAILS_FILE"}
CLOUD_KEYS = {"SLIDEBRANCH_CLOUD_ADMIN_EMAIL", "SLIDEBRANCH_CLOUD_PUBLIC_URL",
              "SLIDEBRANCH_SMTP_USERNAME", "SLIDEBRANCH_SMTP_PASSWORD",
              "SLIDEBRANCH_SMTP_HOST", "SLIDEBRANCH_SMTP_PORT"}
DB_KEYS = {"SLIDEBRANCH_MYSQL_URL", "SLIDEBRANCH_MYSQL_USER", "SLIDEBRANCH_MYSQL_PASSWORD"}
KEYS = CLOUD_KEYS | DB_KEYS | {"MYSQL_BIN", "JAVA_HOME", "MYSQL_PORT", "SLIDEBRANCH_PORT",
                              "SLIDEBRANCH_CLOUD_PORT", "SLIDEBRANCH_CLOUD_URL", "SLIDEBRANCH_CLOUD_ORIGIN",
                              "SLIDEBRANCH_CLOUD_ALLOW_HTTP"}


def configuration(path=CONFIG):
    env = {}
    if path.exists():
        try:
            values = json.loads(path.read_text(encoding="utf-8-sig"))
        except ValueError as error:
            raise SystemExit(f"{path.name} 格式有误，请检查 JSON 和路径分隔符。") from error
        if not isinstance(values, dict) or set(values) - KEYS - RETIRED:
            raise SystemExit(f"{path.name} 包含未知选项，请对照 tools/slidebranch.example.json。")
        for key, value in values.items():
            if type(value) not in (str, int):
                raise SystemExit(f"{key} 必须是字符串或数字。")
            if str(value).strip():
                env[key] = str(value)
    env.update(os.environ)
    for key in RETIRED:
        env.pop(key, None)
    for key in ("MYSQL_PORT", "SLIDEBRANCH_PORT", "SLIDEBRANCH_CLOUD_PORT", "SLIDEBRANCH_SMTP_PORT"):
        if key in env and not (env[key].isascii() and env[key].isdigit() and 1 <= int(env[key]) <= 65535):
            raise SystemExit(f"{key} 端口无效。")
    return env


def mysql_bin(env):
    def valid(folder):
        return all((folder / name).is_file() for name in ("mysql.exe", "mysqld.exe"))

    if env.get("MYSQL_BIN"):
        folder = Path(env["MYSQL_BIN"]).expanduser().resolve()
        if not valid(folder):
            raise SystemExit("MYSQL_BIN 必须指向包含 mysql.exe 和 mysqld.exe 的 bin 目录。")
        return folder
    candidates = [ROOT / "MySQL/bin", *(parent / "MySQL/bin" for parent in ROOT.parents[:3])]
    if os.name == "nt":
        import winreg
        for service in ("MySQL84", "MySQL80", "MySQL"):
            try:
                key = rf"SYSTEM\CurrentControlSet\Services\{service}"
                with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, key) as handle:
                    command = winreg.QueryValueEx(handle, "ImagePath")[0]
                path = os.path.expandvars(command).split('"')[1] if command.startswith('"') else command.split()[0]
                candidates.append(Path(path).parent)
            except OSError:
                pass
    for base in ("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)"):
        if env.get(base):
            candidates.extend(sorted((Path(env[base]) / "MySQL").glob("MySQL Server */bin"), reverse=True))
    exe = shutil.which("mysqld.exe")
    if exe:
        candidates.append(Path(exe).parent)
    return next((folder.resolve() for folder in candidates if valid(folder)), None)


def java_exe(env):
    if env.get("JAVA_HOME"):
        java = Path(env["JAVA_HOME"]) / "bin/java.exe"
    else:
        java = shutil.which("java")
    if not java or not Path(java).is_file():
        raise SystemExit("请安装 JDK 21 或更高版本并配置 JAVA_HOME。")
    return str(java)


def java_command(role, env):
    jar = ROOT / "target" / ("slidebranch-cloud.jar" if role == "cloud" else "slidebranch.jar")
    if not jar.is_file():
        raise SystemExit(f"找不到 {jar.name}，请先运行 mvn package。")
    return [java_exe(env), "-jar", str(jar)]


def child_env(role, env):
    result = env.copy()
    if role == "app":
        for key in CLOUD_KEYS:
            result.pop(key, None)
    return result


def prepare_cloud(env):
    if env.get("SLIDEBRANCH_CLOUD_URL") or env.get("SLIDEBRANCH_CLOUD_ORIGIN"):
        return False
    if (ROOT / "slidebranch-cloud.env").is_file() and not env.get("SLIDEBRANCH_CLOUD_ADMIN_EMAIL"):
        return False
    admin = env.get("SLIDEBRANCH_CLOUD_ADMIN_EMAIL")
    if not admin and sys.stdin.isatty():
        admin = input("管理员邮箱（直接回车仅启动本机工作台）：").strip()
    if not admin:
        print("未配置账号服务，当前仅启动工作台和数据库。")
        return False
    env["SLIDEBRANCH_CLOUD_ADMIN_EMAIL"] = admin
    env.setdefault("SLIDEBRANCH_SMTP_USERNAME", admin)
    if not env.get("SLIDEBRANCH_SMTP_PASSWORD"):
        if not sys.stdin.isatty():
            raise SystemExit("请设置 SLIDEBRANCH_SMTP_PASSWORD。")
        env["SLIDEBRANCH_SMTP_PASSWORD"] = getpass.getpass("SMTP 授权码（仅本次使用）：")
        if not env["SLIDEBRANCH_SMTP_PASSWORD"]:
            raise SystemExit("未输入 SMTP 授权码。")
    port = env.get("SLIDEBRANCH_CLOUD_PORT", "8090")
    env["SLIDEBRANCH_CLOUD_URL"] = env.get("SLIDEBRANCH_CLOUD_PUBLIC_URL", f"http://127.0.0.1:{port}")
    return True


def wait_ready(process, url, role):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise SystemExit(f"{role} 启动失败，请检查上面的错误。")
        try:
            with opener.open(url, timeout=8) as response:
                status = json.load(response)
            if role == "cloud" and status.get("service") == "slidebranch-cloud" and status["database"]:
                return
            if role == "app" and status.get("workbench") == "online" and status["database"] == "online":
                return
        except (OSError, ValueError):
            pass
        time.sleep(.25)
    raise SystemExit(f"{role} 启动超时，请检查数据库和服务端口。")


def hotspot_address():
    """Select an active Wi-Fi address without guessing from a VPN or virtual switch."""
    script = """
    $ErrorActionPreference = 'Stop'
    foreach ($nic in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($nic.OperationalStatus -ne 'Up' -or $nic.NetworkInterfaceType -ne 'Wireless80211') { continue }
        if ($nic.Description -match 'Wi-Fi Direct|Virtual|Hosted Network') { continue }
        foreach ($item in $nic.GetIPProperties().UnicastAddresses) {
            if ($item.Address.AddressFamily -eq 'InterNetwork') { $item.Address.IPAddressToString }
        }
    }
    """
    try:
        lines = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                               check=True, capture_output=True, timeout=8).stdout.decode("ascii").splitlines()
        networks = [ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
        addresses = {line for line in lines if any(ipaddress.IPv4Address(line) in n for n in networks)}
        if len(addresses) == 1:
            return addresses.pop()
    except (ValueError, OSError, subprocess.SubprocessError):
        pass
    return None


def launch(env, browser):
    requested = env.pop("SLIDEBRANCH_HOTSPOT", None) == "1"
    cloud = prepare_cloud(env)
    if requested and not env.get("SLIDEBRANCH_CLOUD_URL") and not env.get("SLIDEBRANCH_CLOUD_ORIGIN"):
        raise SystemExit("热点协作需要邮箱登录，请重新启动并填写管理员邮箱。")
    if cloud and not env.get("SLIDEBRANCH_CLOUD_PUBLIC_URL") and not env.get("SLIDEBRANCH_BIND"):
        address = hotspot_address()
        if address:
            env.update(SLIDEBRANCH_HOTSPOT="1", SLIDEBRANCH_HOTSPOT_ADDRESS=address)
            env.setdefault("SLIDEBRANCH_PORT", "8080")
            print("已识别 Wi-Fi。请在可信热点下生成邀请链接，协作页面使用 HTTP。")
        elif requested:
            raise SystemExit("未能识别唯一的 Wi-Fi，请连接手机热点，断开其他无线连接后重试。")
    app_port = int(env.get("SLIDEBRANCH_PORT", "8080"))
    cloud_port = int(env.get("SLIDEBRANCH_CLOUD_PORT", "8090"))
    roles = ([("cloud", cloud_port, "/api/health")] if cloud else []) + [("app", app_port, "/api/services")]
    if cloud and app_port == cloud_port:
        raise SystemExit("工作台和云端端口不能相同。")
    for role, port, _ in roles:
        java_command(role, env)
        with socket.socket() as sock:
            sock.settimeout(.5)
            if sock.connect_ex(("127.0.0.1", port)) == 0:
                raise SystemExit(f"{role} 端口 {port} 已被占用，请检查已有服务或调整配置。")
    children = []
    try:
        for role, port, path in roles:
            process = subprocess.Popen(java_command(role, env), env=child_env(role, env))
            children.append(process)
            url = f"http://127.0.0.1:{port}"
            wait_ready(process, url + path, role)
            print(f"{role} 已就绪  {url}", flush=True)
        if browser:
            webbrowser.open(url)
        print("按 Ctrl+C 停止本次启动的 Java 服务。MySQL 会继续运行。", flush=True)
        while all(p.poll() is None for p in children):
            time.sleep(.5)
        raise SystemExit("服务已退出。")
    except KeyboardInterrupt:
        pass
    finally:
        for process in reversed(children):
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=10)
