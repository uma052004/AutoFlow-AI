import os
from pathlib import Path
import signal
import subprocess
import time
from urllib.parse import parse_qs, urlsplit
from urllib.request import urlopen


def run():
    started = time.monotonic()
    port = int(os.environ.get("PORT", "10000"))
    if not 1024 <= port <= 65535 or port in {8000, 8080}:
        raise ValueError("Invalid public port")
    required = ("DB_URL", "DB_OWNER_PASSWORD", "DB_APP_PASSWORD", "AI_INTERNAL_TOKEN")
    if any(not os.environ.get(key) for key in required) or len(os.environ["AI_INTERNAL_TOKEN"]) < 32:
        raise ValueError("Missing required runtime configuration")
    url = os.environ["DB_URL"]
    options = parse_qs(urlsplit(url.removeprefix("jdbc:")).query)
    if (options.get("sslmode") != ["verify-full"]
            or options.get("sslfactory") != ["org.postgresql.ssl.DefaultJavaSSLFactory"]
            or set(options) - {"sslmode", "sslfactory", "connectTimeout"}
            or urlsplit(url.removeprefix("jdbc:")).username is not None):
        raise ValueError("Database TLS hostname verification is required")
    if os.environ["DB_OWNER_PASSWORD"] == os.environ["DB_APP_PASSWORD"]:
        raise ValueError("Migration and runtime database credentials must differ")

    stopping = False

    def stop(*_):
        nonlocal stopping
        stopping = True

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    processes = []
    status = 0
    config = Path("/tmp/autoflow-nginx.conf")
    ready = Path("/tmp/autoflow-ready")
    ready.unlink(missing_ok=True)
    config.write_text(Path("nginx.conf").read_text().replace("__PORT__", str(port)))
    backend = os.environ | {
        "SERVER_ADDRESS": "127.0.0.1", "SERVER_PORT": "8080",
        "SERVER_SHUTDOWN": "graceful", "SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE": "6s",
        "SESSION_COOKIE_SECURE": "true", "ENABLE_SWAGGER": "false", "DEMO_PASSWORD": "",
        "DB_OWNER_USER": "autoflow_owner", "DB_APP_USER": "autoflow_app",
        "AI_EVALUATE_URL": "http://127.0.0.1:8000/internal/v1/runs/evaluate",
        "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE": "4",
        "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE": "0",
        "SPRING_DATASOURCE_HIKARI_IDLE_TIMEOUT": "30000",
        "SPRING_FLYWAY_CONNECT_RETRIES": "2",
        "SPRING_FLYWAY_CONNECT_RETRIES_INTERVAL": "5s",
        "SPRING_MAIN_BANNER_MODE": "off",
        "SERVER_TOMCAT_THREADS_MAX": "16", "SERVER_TOMCAT_THREADS_MIN_SPARE": "2",
        "MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE": "readinessState",
        "AUTOFLOW_WORKER_QUIET_POLL_MS": "360000",
    }
    for key in ("AI_LLM_API_KEY", "AI_EMBEDDING_API_KEY"):
        backend.pop(key, None)
    ai = {key: value for key, value in os.environ.items() if key.startswith("AI_") or key == "PATH"}
    ai.update({"AI_CALLBACK_URL": "http://127.0.0.1:8080/internal/v1/workflow-progress",
               "AI_PROGRESS_TIMEOUT_SECONDS": "8",
               "LANGSMITH_TRACING": "false", "LANGCHAIN_TRACING_V2": "false",
               "PYTHONUNBUFFERED": "1", "PYTHONDONTWRITEBYTECODE": "1"})
    ai.setdefault("AI_PROVIDER", "mock")
    ai.setdefault("AI_EMBEDDING_PROVIDER", "mock")
    try:
        processes.append(("AI", subprocess.Popen(
            ["python", "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1",
             "--port", "8000", "--workers", "1", "--no-access-log"], env=ai)))
        if not stopping:
            processes.append(("backend", subprocess.Popen(
                ["java", "-Xms32m", "-Xmx160m", "-Xss384k", "-XX:+UseSerialGC",
                 "-XX:ActiveProcessorCount=1", "-XX:TieredStopAtLevel=1",
                 "-XX:ReservedCodeCacheSize=40m", "-XX:MaxDirectMemorySize=24m",
                 "-XX:+ExitOnOutOfMemoryError", "-XX:AOTCache=backend.aot", "-Xlog:aot=info",
                 "-jar", "backend.jar"], cwd="server", env=backend)))
            processes.append(("edge", subprocess.Popen(
                ["nginx", "-c", str(config), "-g", "daemon off;"], env={"PATH": os.environ["PATH"]})))
            print(f"Startup processes launched after {time.monotonic() - started:.1f}s", flush=True)
        # Leave room for CPU-throttled initialization while staying inside
        # Render's documented 15-minute new-deploy health window.
        deadline = time.monotonic() + 600
        next_probe = 0.0
        failures = 0
        measured = set()
        while not stopping:
            for name, process in processes:
                if process.poll() is not None:
                    print(f"{name} exited with status {process.returncode}", flush=True)
                    return 1
            if time.monotonic() >= next_probe:
                try:
                    for service, endpoint in (("FastAPI", "http://127.0.0.1:8000/health/ready"),
                                              ("Spring", "http://127.0.0.1:8080/actuator/health/readiness")):
                        with urlopen(endpoint, timeout=10) as response:
                            if response.status != 200:
                                raise OSError("Service is not ready")
                        if service not in measured:
                            print(f"{service} readiness observed after {time.monotonic() - started:.1f}s", flush=True)
                            measured.add(service)
                    ready.touch()
                    failures = 0
                    next_probe = time.monotonic() + 30
                except OSError:
                    failures += 1
                    if failures >= 2:
                        ready.unlink(missing_ok=True)
                    if time.monotonic() >= deadline and not ready.exists():
                        raise RuntimeError("Service readiness timed out")
                    next_probe = time.monotonic() + 2
            time.sleep(0.25)
    finally:
        ready.unlink(missing_ok=True)
        for name, process in reversed(processes):
            if process.poll() is None:
                process.send_signal(signal.SIGQUIT if name == "edge" else signal.SIGTERM)
        deadline = time.monotonic() + 8
        for _, process in processes:
            try:
                process.wait(timeout=max(0, deadline - time.monotonic()))
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                status = 1
    return status


if __name__ == "__main__":
    try:
        raise SystemExit(run())
    except (ValueError, OSError, RuntimeError) as error:
        category = "configuration" if isinstance(error, ValueError) else "service readiness or launch"
        print(f"AutoFlow startup failed during {category}.", flush=True)
        raise SystemExit(1) from None
