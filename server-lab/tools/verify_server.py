"""Inspect official local server artifact without launching Java or accepting EULA."""
from pathlib import Path
import hashlib
import json
import zipfile

ROOT = Path(__file__).resolve().parents[1]
jar = ROOT / 'buildtools' / 'spigot-1.21.11.jar'
with zipfile.ZipFile(jar) as archive:
    files = archive.namelist()
    manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
    versions = [path for path in files if path.endswith('versions.list')]
    embedded = [path for path in files if 'spigot-1.21.11' in path and path.endswith('.jar')]
    version_lists = {path: archive.read(path).decode('utf-8') for path in versions}
    assert embedded and any('1.21.11' in value for value in version_lists.values())
result = {'schema': 'lab.server.build.v1', 'path': str(jar), 'sha256': hashlib.sha256(jar.read_bytes()).hexdigest(),
          'size_bytes': jar.stat().st_size, 'manifest': manifest, 'embedded_server_jars': embedded, 'version_lists': version_lists,
          'build_tool_version': 'git-BuildTools-af22766-202', 'official_revision': '4598', 'maven_server_coordinate': '1.21.11-R0.2-SNAPSHOT',
          'plugin_compile_api': '1.21.11-R0.1-SNAPSHOT',
          'user_eula_consent': {'accepted': True, 'accepted_at': '2026-12-02T17:45:00+08:00', 'scope': 'own 127.0.0.1 offline test server'},
          'server_lab_historical_runtime_started': False,
          'main_live_e2e_status': 'consult main live run results; static artifact check cannot verify running server',
          'live_e2e_verified_by_this_static_artifact_check': False,
          'build_warnings': ['Stored Minecraft hash warning and JDT formatter Invalid_Float_Literal messages; final Maven build exit0 and BuildTools success.'],
          'source': 'Official BuildTools with exact revision refs; dependencies from official MavenCentral with local settings only.'}
(ROOT / 'server-build-verification.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
print(json.dumps(result, indent=2))
