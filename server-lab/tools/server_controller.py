"""Local-only fixture controller. Never silently accepts EULA or bypasses remote authentication.
prepare copies one plugin. start requires an already accepted eula.txt. Commands use an
unguessable token via authenticated HTTP on 127.0.0.1, forwarded to Java process stdin.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import secrets
import shutil
import subprocess
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / 'runtime'

def arguments():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('action', choices=['prepare', 'start', 'command'])
    p.add_argument('--server-jar', type=Path)
    p.add_argument('--runtime-dir', type=Path, default=RUNTIME, help='Separate clean runtime for each independently tested implementation.')
    p.add_argument('--implementation', choices=['target-A', 'target-B', 'target-C', 'reconstruction', 'baseline', 'no-plugin'], default='target-A')
    p.add_argument('--offline-loopback', action='store_true', help='Only an explicitly identified own loopback test. online-mode defaults true.')
    p.add_argument('--confirm-eula', action='store_true', help='Use ONLY after user explicitly accepts https://aka.ms/MinecraftEULA; never inferred from a task request.')
    p.add_argument('--port', type=int, default=25576)
    p.add_argument('--text', default='list')
    return p.parse_args()

def prepare(args):
    RUNTIME.mkdir(exist_ok=True)
    source = args.server_jar.resolve() if args.server_jar else None
    if source is None or not source.is_file():
        raise SystemExit('Exact Spigot 1.21.11 server jar required via --server-jar; no substituted version.')
    plugins = RUNTIME / 'plugins'
    plugins.mkdir(exist_ok=True)
    # One fixture at a time. Preserve unrelated files; refuse conflicting lab jars.
    if any(plugins.glob('lab-*.jar')):
        raise SystemExit('Existing lab jar(s) found; use a clean runtime or explicitly remove previous fixture first.')
    module = args.implementation if args.implementation in ('reconstruction', 'baseline') else 'target'
    jarname = 'lab-' + args.implementation
    candidates = [] if args.implementation == 'no-plugin' else sorted((ROOT / module / 'build' / 'libs').glob(jarname + '-[0-9]*.jar'))
    if args.implementation != 'no-plugin' and len(candidates) != 1:
        raise SystemExit('Build requested plugin first with root gradlew -p server-lab build.')
    # Ensure config saved by a prior fixture cannot silently override the selected jar variant.
    target_config = plugins / 'LabTarget' / 'config.yml'
    if module == 'target' and target_config.exists():
        raise SystemExit('Existing LabTarget config: use fresh runtime; saved variant would override jar default.')
    shutil.copy2(source, RUNTIME / 'server.jar')
    if candidates:
        shutil.copy2(candidates[0], plugins / candidates[0].name)
    (RUNTIME / 'server.properties').write_text(
        'server-ip=127.0.0.1\nserver-port=25565\nonline-mode=' + ('false' if args.offline_loopback else 'true') + '\n'
        'enable-rcon=false\nenable-query=false\nmax-players=4\nview-distance=2\nsimulation-distance=2\n'
        'level-type=minecraft:flat\ngenerator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}\ngenerate-structures=false\nspawn-protection=0\n'
        'difficulty=peaceful\ngamemode=creative\nforce-gamemode=true\nallow-flight=true\n'
        'motd=LOCAL RESEARCH FIXTURE\nenforce-secure-profile=false\n', encoding='utf-8')
    # Fixed own offline experiment identity only; never expose a general op command.
    if args.offline_loopback:
        digest = bytearray(hashlib.md5(b'OfflinePlayer:ObserverLab', usedforsecurity=False).digest())
        digest[6] = (digest[6] & 0x0f) | 0x30
        digest[8] = (digest[8] & 0x3f) | 0x80
        operator = {'uuid': str(uuid.UUID(bytes=bytes(digest))), 'name': 'ObserverLab',
                    'level': 2, 'bypassesPlayerLimit': False}
        ops_file = RUNTIME / 'ops.json'
        if ops_file.exists():
            raise SystemExit('Existing ops.json: use a fresh runtime; refusing to overwrite operators.')
        ops_file.write_text(json.dumps([operator], indent=2), encoding='utf-8')
    eula = RUNTIME / 'eula.txt'
    if args.confirm_eula:
        eula.write_text('# Explicit user acceptance supplied to controller\neula=true\n', encoding='utf-8')
    elif not eula.exists():
        eula.write_text('# Must obtain explicit user acceptance; controller does not infer consent.\neula=false\n', encoding='utf-8')
    manifest = {'minecraft_version_required': '1.21.11', 'server_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
                'plugin': candidates[0].name if candidates else None, 'auth_mode': 'explicit-own-loopback-offline' if args.offline_loopback else 'online-authenticated',
                'bind': '127.0.0.1', 'eula_confirmed_by_flag': args.confirm_eula,
                'truth_path': str(RUNTIME / 'truth'), 'client_observation_inputs': 'none; collect separately in client run directory',
                'server_version_verified_live': False}
    (RUNTIME / 'fixture-manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print(json.dumps(manifest, indent=2))

def start(args):
    accepted = any(line.strip().lower() == 'eula=true' for line in (RUNTIME / 'eula.txt').read_text(encoding='utf-8').splitlines()) if (RUNTIME / 'eula.txt').exists() else False
    if not accepted:
        raise SystemExit('BLOCKED: user must explicitly accept Minecraft EULA first; no acceptance performed.')
    props = (RUNTIME / 'server.properties').read_text(encoding='utf-8')
    if 'server-ip=127.0.0.1\n' not in props or 'enable-rcon=false\n' not in props:
        raise SystemExit('BLOCKED: controller requires loopback binding and RCON disabled.')
    token = secrets.token_urlsafe(32)
    (RUNTIME / 'controller-token.txt').write_text(token, encoding='utf-8')
    try: os.chmod(RUNTIME / 'controller-token.txt', 0o600)
    except OSError: pass
    process = subprocess.Popen(['java', '-Xms512M', '-Xmx2G', '-jar', 'server.jar', 'nogui'], cwd=RUNTIME,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace', bufsize=1)
    flags = {'ready': False, 'exit_code': None, 'version_verified': False}
    lock = threading.Lock()
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *unused): pass
        def do_GET(self):
            if self.headers.get('Authorization') != 'Bearer ' + token:
                self.send_error(403); return
            self.send_response(200); self.end_headers(); self.wfile.write(json.dumps(flags).encode())
        def do_POST(self):
            if self.path != '/command' or self.headers.get('Authorization') != 'Bearer ' + token:
                self.send_error(403); return
            size = int(self.headers.get('Content-Length', '0'))
            if size > 1024: self.send_error(413); return
            try: text = json.loads(self.rfile.read(size))['command'].strip()
            except (KeyError, ValueError): self.send_error(400); return
            if text not in {'list', 'stop', 'lab variant A', 'lab variant B', 'lab variant C'}:
                self.send_error(400, 'Only list, stop, and lab variant A/B/C permitted'); return
            if process.poll() is not None: self.send_error(409); return
            with lock: process.stdin.write(text + '\n'); process.stdin.flush()
            self.send_response(202); self.end_headers(); self.wfile.write(b'{"stdin_accepted":true}')
    server = ThreadingHTTPServer(('127.0.0.1', args.port), Handler)
    worker = threading.Thread(target=server.serve_forever, daemon=True); worker.start()
    try:
        with (RUNTIME / 'controller-server.log').open('a', encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line); log.flush(); print(line, end='', flush=True)
                if 'MC: 1.21.11' in line or 'Minecraft version 1.21.11' in line: flags['version_verified'] = True
                if 'Done (' in line: flags['ready'] = True
        flags['exit_code'] = process.wait()
    finally:
        if process.poll() is None:
            process.stdin.write('stop\n'); process.stdin.flush()
            try: process.wait(timeout=30)
            except subprocess.TimeoutExpired: process.terminate(); process.wait(timeout=10)
        server.shutdown(); server.server_close()

def command(args):
    import urllib.request
    token = (RUNTIME / 'controller-token.txt').read_text(encoding='utf-8').strip()
    request = urllib.request.Request(f'http://127.0.0.1:{args.port}/command', data=json.dumps({'command': args.text}).encode(),
                                     headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json'}, method='POST')
    with urllib.request.urlopen(request, timeout=5) as response: print(response.read().decode())

if __name__ == '__main__':
    args = arguments()
    RUNTIME = args.runtime_dir.resolve()
    {'prepare': prepare, 'start': start, 'command': command}[args.action](args)
