"""Ordinary dedicated-server chunk unload/reload, restart, and optional graphical skin smoke."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import zipfile

PROJECT = Path(__file__).resolve().parents[2] / "forge-addon"
MARKER = "world-npc-smoke"
PNG_SHA256 = "a9e91b85f75490bf65ccb965cf609036cacc461dcdf771f8e8e394d7e4068fd2"


def read_log(path):
    return path.read_text(encoding="utf-8", errors="replace")


def wait_for(process, log, marker):
    deadline = time.monotonic() + 210
    while marker not in read_log(log):
        if process.poll() is not None or time.monotonic() >= deadline:
            raise RuntimeError(f"Missing {marker}; see {log}")
        time.sleep(0.5)


def stop(server):
    if server.poll() is None:
        server.stdin.write("stop\n")
        server.stdin.flush()
        server.wait(timeout=60)


def cleanup(process):
    if process is not None and process.poll() is None:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"], capture_output=True, check=False)
        else:
            process.terminate()


def setup_client(directory, png):
    directory.mkdir()
    (directory / MARKER).touch()
    (directory / "resourcepacks").mkdir()
    original = png.read_bytes()
    if hashlib.sha256(original).hexdigest() != PNG_SHA256 or original[16:24] != bytes.fromhex("0000004000000040"):
        raise ValueError("Expected the original 64x64 street bandit PNG")
    with zipfile.ZipFile(directory / "resourcepacks" / "utopia-fixture.zip", "w") as pack:
        pack.writestr("pack.mcmeta", json.dumps({"pack": {"pack_format": 15, "description": "Utopia external skin fixture"}}))
        pack.writestr("assets/utopia/textures/entity/npc/street_bandit.png", original)
    (directory / "options.txt").write_text(
        'version:3465\nonboardAccessibility:false\nskipMultiplayerWarning:true\ntutorialStep:none\n'
        'renderDistance:4\nmaxFps:60\nenableVsync:false\nfullscreen:false\noverrideWidth:960\noverrideHeight:540\n'
        'resourcePacks:["vanilla","file/utopia-fixture.zip"]\n', encoding="utf-8")


def check_client(command, output, client_dir, options):
    log = output / "client.log"
    client = None
    try:
        with log.open("w", encoding="utf-8") as stream:
            client = subprocess.Popen(command, stdout=stream, **options)
            client.wait(timeout=180)
        if client.returncode != 0 or "WORLD_NPC_SKIN_PASS" not in read_log(log):
            raise RuntimeError(f"Graphical skin check failed; see {log}")
        screenshot = client_dir / "screenshots" / "world-npc-skin.png"
        if not screenshot.is_file():
            raise RuntimeError(f"Missing screenshot {screenshot}")
        return str(screenshot)
    finally:
        cleanup(client)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skin", type=Path, help="Original PNG for the optional graphical check")
    parser.add_argument("--visual-from", type=Path, help="Check rendering in a local copy of this dedicated test run's saved world")
    parser.add_argument("--port", type=int, default=25597)
    args = parser.parse_args()
    if args.visual_from and not args.skin:
        parser.error("--visual-from requires --skin")
    output = PROJECT / "run" / "world-npc-check" / dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    server_dir, client_dir = output / "server", output / "client"
    base = [str(PROJECT / "gradlew.bat"), "--offline", "--console=plain", "-PclientSmoke",
            f"-PclientSmokePort={args.port}"]
    options = dict(cwd=PROJECT, text=True, stdin=subprocess.PIPE, stderr=subprocess.STDOUT,
                   creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
    if args.visual_from:
        output.mkdir(parents=True)
        setup_client(client_dir, args.skin)
        world_name = "world-npc-visual"
        shutil.copytree(args.visual_from / "server" / "world", client_dir / "saves" / world_name,
                        ignore=shutil.ignore_patterns("session.lock", "playerdata"))
        command = base + ["runClient", f"-PclientDir={client_dir}", f"-PclientSmokeWorld={world_name}"]
        receipt = {"status": "FAIL", "output": str(output), "client": "integrated", "commands": [command]}
        try:
            receipt["screenshot"] = check_client(command, output, client_dir, options)
            receipt["status"] = "PASS"
        except Exception as error:
            receipt["error"] = str(error)
            raise
        finally:
            (output / "receipt.json").write_text(json.dumps(receipt, indent=2), encoding="utf-8")
            print(json.dumps(receipt, indent=2))
        return

    server_dir.mkdir(parents=True)
    (server_dir / MARKER).touch()
    eula = (PROJECT / "run/standalone/eula.txt").read_bytes()
    if b"eula=true" not in eula:
        raise RuntimeError("The standalone fixture needs the existing accepted Forge server EULA")
    (server_dir / "eula.txt").write_bytes(eula)
    (server_dir / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={args.port}\nonline-mode=false\n"
        "level-type=minecraft:flat\nlevel-seed=8675309\nview-distance=4\nsimulation-distance=4\n"
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],'
        '"biome":"minecraft:plains"}\n',
        encoding="utf-8")
    if args.skin:
        setup_client(client_dir, args.skin)
    receipt = {"status": "FAIL", "output": str(output), "client": "NOT RUN", "commands": []}
    server = None
    try:
        for stage, marker in ((1, "WORLD_NPC_SMOKE_RELOAD_PASS"), (2, "WORLD_NPC_SMOKE_RESTART_PASS")):
            log = output / f"server-{stage}.log"
            command = base + ["runServer", f"-PdedicatedDir={server_dir}"]
            receipt["commands"].append(command)
            with log.open("w", encoding="utf-8") as stream:
                server = subprocess.Popen(command, stdout=stream, **options)
                wait_for(server, log, marker)
                if stage == 1 and args.skin:
                    wait_for(server, log, "WORLD_NPC_SMOKE_CLIENT_READY")
                    command = base + ["runClient", f"-PclientDir={client_dir}"]
                    receipt["commands"].append(command)
                    try:
                        receipt["screenshot"] = check_client(command, output, client_dir, options)
                        receipt["client"] = "PASS"
                    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
                        receipt["client"] = "FAIL"
                        receipt["client_error"] = str(error)
                stop(server)
                if server.returncode != 0 or "All dimensions are saved" not in read_log(log):
                    raise RuntimeError(f"Dedicated server did not save and stop cleanly; see {log}")
        receipt["dedicated"] = "PASS"
        if receipt["client"] == "FAIL":
            raise RuntimeError(receipt["client_error"])
        receipt["status"] = "PASS"
    except Exception as error:
        receipt["error"] = str(error)
        raise
    finally:
        cleanup(server)
        (output / "receipt.json").write_text(json.dumps(receipt, indent=2), encoding="utf-8")
        print(json.dumps(receipt, indent=2))


if __name__ == "__main__":
    main()
