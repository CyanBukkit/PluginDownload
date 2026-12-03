"""Verify plugin artifact independence, embedded defaults, and test counts."""
from pathlib import Path
import hashlib
import json
import xml.etree.ElementTree as ET
import zipfile
import argparse

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--integration', action='store_true', help='Also require completed main live runs and package client release.')
args = parser.parse_args()

ROOT = Path(__file__).resolve().parents[1]
result = {'schema': 'lab.build.verification.v1', 'java_release': 21, 'spigot_api': '1.21.11-R0.1-SNAPSHOT', 'artifacts': [], 'live_e2e_verified': False}
for module in ('target', 'reconstruction', 'baseline'):
    for path in sorted((ROOT / module / 'build' / 'libs').glob('*.jar')):
        with zipfile.ZipFile(path) as jar:
            names = jar.namelist()
            if module == 'reconstruction': assert not any(name.startswith('lab/target/') for name in names)
            for name in names:
                if name.endswith('.class'):
                    header = jar.read(name)[:8]
                    assert int.from_bytes(header[6:8], 'big') == 65, name
            config = jar.read('config.yml').decode()
            if '-A-' in path.name: assert 'variant: A' in config
            if '-B-' in path.name: assert 'variant: B' in config
            if '-C-' in path.name: assert 'variant: C' in config
            result['artifacts'].append({'path': str(path), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'classes': [name for name in names if name.endswith('.class')], 'config': config})
result['tests'] = []
for file in ROOT.glob('*/build/test-results/test/TEST-*.xml'):
    suite = ET.parse(file).getroot()
    entry = {key: suite.attrib.get(key) for key in ('name', 'tests', 'failures', 'errors', 'skipped')}
    assert int(entry['failures']) == 0 and int(entry['errors']) == 0
    result['tests'].append(entry)
assert len(result['artifacts']) == 6
output = ROOT / 'build-verification.json'
output.write_text(json.dumps(result, indent=2), encoding='utf-8')
print(json.dumps(result, indent=2))

if not args.integration:
    raise SystemExit(0)

# Main integration verification stays separate from synthetic/static plugin evidence.
WORKSPACE = ROOT.parent
BUILD = WORKSPACE / 'build'
client_jar = BUILD / 'libs' / 'labs-plugin-observer-0.2.0.jar'
with zipfile.ZipFile(client_jar) as jar:
    names = jar.namelist()
    assert not any('/smoke/' in name or name.startswith('lab/target/') for name in names)
    metadata = json.loads(jar.read('fabric.mod.json'))
    assert metadata['version'] == '0.2.0' and 'modmenu' in metadata['entrypoints']
    for name in names:
        if name.endswith('.class'):
            assert int.from_bytes(jar.read(name)[6:8], 'big') == 65
client_tests = []
for file in sorted((BUILD / 'test-results' / 'test').glob('TEST-*.xml')):
    suite = ET.parse(file).getroot()
    entry = {key: suite.attrib.get(key) for key in ('name', 'tests', 'failures', 'errors', 'skipped')}
    assert int(entry['failures']) == 0 and int(entry['errors']) == 0
    client_tests.append(entry)
assert sum(int(s['tests']) for s in client_tests) == 39
live = {}
for tag in ('target', 'reconstruction', 'no-plugin'):
    file = BUILD / f'live-{tag}-result.json'
    data = json.loads(file.read_text(encoding='utf-8'))
    assert data['passed'] and all(case['passed'] for case in data['cases'])
    runtime_name = {'target': 'target', 'reconstruction': 'reconstruction', 'no-plugin': 'no-plugin'}[tag]
    runtime = ROOT / f'runtime-live-{runtime_name}'
    log = (runtime / 'controller-server.log').read_text(encoding='utf-8')
    assert '(MC: 1.21.11 Unobfuscated)' in log and 'Done (' in log and 'Stopping server' in log
    trace_rows = []
    for case in data['cases']:
        for value in case.get('traces', [case['trace']]):
            trace = Path(value)
            content = trace.read_bytes()
            records = [json.loads(line) for line in content.decode('utf-8').splitlines() if line.strip()]
            assert records[0]['kind'] == 'session_start' and records[-1]['kind'] == 'session_end'
            assert records[-1]['dropped'] == 0
            assert all(row.get('fields', {}).get('extraction_errors', 0) == 0 for row in records if row['kind'] == 'recorder_stats')
            trace_rows.append({'case': case['case'], 'trace': str(trace), 'sha256': hashlib.sha256(content).hexdigest(), 'records': len(records)})
    live[tag] = {'passed_cases': len(data['cases']), 'client_sessions': len(trace_rows),
                 'result_sha256': hashlib.sha256(file.read_bytes()).hexdigest(),
                 'server_version_verified_from_live_log': True, 'server_stopped_normally': True,
                 'traces': trace_rows, 'limits': data['limits']}
assert len(list((ROOT / 'runtime-live-no-plugin' / 'plugins').glob('*.jar'))) == 0
analysis = json.loads((BUILD / 'live-analysis' / 'analysis-report.json').read_text(encoding='utf-8'))
summary = {
    'schema': 'labs.integration.verification.v1',
    'implementation_status': 'WORKING_RESEARCH_TOOLCHAIN_NOT_COMPLETE_FORMAL_STUDY',
    'minecraft': '1.21.11', 'java_release': 21,
    'mod': {'path': str(client_jar), 'sha256': hashlib.sha256(client_jar.read_bytes()).hexdigest(),
            'release_has_no_test_harness': True, 'modmenu_entrypoint_verified': True},
    'client_junit': {'tests': 39, 'failures': 0, 'suites': client_tests},
    'server_junit': {'tests': sum(int(s['tests']) for s in result['tests']), 'failures': 0},
    'live_runs': live,
    'client_only_frozen_evaluation': {
        'training_sessions': analysis['training_session_count'], 'held_out_sessions': analysis['test_session_count'],
        'model_sha256': analysis['model_sha256'],
        'metrics': {key: value for key, value in analysis['held_out'].items() if key not in ('examples', 'testSessions')},
        'scope_coverage': analysis['observational_scope_coverage'],
        'interpretation': 'Low prediction coverage is a negative research result, not hidden or replaced by functional driver success. Exact abstracted whitelist-output matching only; not full plugin postcondition.',
        'reconnect_boundary': 'Each connection is a separate complete client session. A reconnect test case has two sessions; model metrics are session-level, not whole reconnect-case postconditions.'},
    'ai_validation': 'Local mock transport tested; no paid provider call, AI off by default and upload requires explicit consent.',
    'reference_boundary': 'Reconstruction is independently coded from the published minimal specification, NOT generated from the client-learned model or recovered source.',
    'no_plugin_baseline_boundary': 'Real no-plugin server idle/empty-hand baseline only; not yet a matched compass/slot probe matrix.',
    'known_warnings': ['Initial target flat-world generator settings were absent; server used fallback and emitted No key layers. Fixed controller for subsequent isolated runtimes.', 'Dev client profile/Realms authentication warnings do not validate online auth; experiment was explicitly authorized offline loopback only.'],
    'remaining_formal_study': [
        '20 independent real resets per condition and exact independently measured server-tick cooldown boundaries.',
        'Matched active/passive query and wait budgets with actual exploration execution.',
        'Instrumentation overhead and performance measurements.',
        'Event/handler candidate scoring against isolated server truth; truth is logged but never used in client model inputs.',
        'Full application postcondition BCR including multi-session reconnect cases.',
        'Broader observation coverage and model supported histories; current measured model abstains heavily.',
        'Blind clean-room learned-model-to-plugin generation and held-out reconstruction replay.',
        'Real provider AI analysis after user supplies endpoint/key and explicitly authorizes billing.'],
    'usage_zh': [
        'Minecraft 1.21.11 + Fabric Loader >=0.20.1 + Java 21。将发行包 mods/ 下四个JAR放入游戏 mods。',
        '模组菜单 -> Labs Plugin Observer -> 设置，或进入世界后 /observe settings。',
        'API配置填写OpenAI兼容Chat Completions地址、模型、API Key、温度和超时；留空Key则使用OPENAI_API_KEY环境变量。',
        '隐私与授权页默认关闭AI；只有显式启用且同意上传才可AI分析。API Key默认不写盘。',
        '在获授权测试服确认授权 -> 开始录制 -> 正常操作 -> 停止录制 -> 本地分析或AI分析。',
        '本地数据写入游戏目录observations/，分析写入analysis/；系统消息只保留收悉，不上传聊天/NBT/原始UUID。',
        '命令：/observe start、/observe stop、/observe analyze、/observe analyze ai。'],
}
verification = BUILD / 'integration-verification.json'
verification.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding='utf-8')
# Installable dependency bundle. Never package server implementation sources, world,
# private player files, controller tokens, API settings, or isolated server truth.
cache = Path.home() / '.gradle' / 'caches' / 'modules-2' / 'files-2.1'
dependency_names = ['fabric-api-0.141.6+1.21.11.jar', 'modmenu-17.0.0.jar', 'placeholder-api-2.8.1+1.21.10.jar']
dependencies = []
for name in dependency_names:
    paths = list(cache.rglob(name))
    assert len(paths) == 1, name
    dependencies.append(paths[0])
package = BUILD / 'libs' / 'labs-plugin-observer-0.2.0-bundle.zip'
with zipfile.ZipFile(package, 'w', zipfile.ZIP_DEFLATED) as archive:
    for path in [client_jar, *dependencies]: archive.write(path, 'mods/' + path.name)
    archive.write(verification, 'verification/integration-verification.json')
    for name in ('analysis-report.json', 'client-evidence.json', 'frozen-behavior-model.json'):
        archive.write(BUILD / 'live-analysis' / name, 'sample-analysis/' + name)
    for path in (WORKSPACE / 'run-preview' / 'screenshots').glob('observer-*.png'):
        archive.write(path, 'screenshots/' + path.name)
print(json.dumps({'integration_verification': str(verification), 'installable_bundle': str(package),
                  'bundle_sha256': hashlib.sha256(package.read_bytes()).hexdigest()}, indent=2))
