"""Build exact Spigot locally with official BuildTools; does not launch or accept EULA."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / 'buildtools'
JAR = WORK / 'BuildTools.jar'
if not JAR.is_file():
    sys.exit('Download official BuildTools.jar into server-lab/buildtools first.')
for executable in ('java', 'git'):
    if not shutil.which(executable):
        sys.exit(f'{executable} missing; no automatic package installation is allowed.')
manifest = {'source': 'https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar',
            'sha256': hashlib.sha256(JAR.read_bytes()).hexdigest(), 'revision': '1.21.11',
            'eula_accepted_by_this_tool': False}
(WORK / 'download-manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
# Maven 3.9 honors MAVEN_ARGS. This environment change applies only to the
# BuildTools child; user ~/.m2/settings.xml and system packages are untouched.
settings = WORK / 'maven-settings.xml'
environment = os.environ.copy()
if settings.is_file():
    environment['MAVEN_ARGS'] = '--settings "' + settings.as_posix() + '"'
# Known Java/Git already available. No automatic OS package installation or TLS bypass.
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dont-update', action='store_true', help='Only after verifying all four local HEADs match official revision4598 refs.')
args = parser.parse_args()
command = ['java', '-Xmx2G', '-jar', str(JAR), '--rev', '1.21.11', '--output-dir', str(WORK)]
if args.dont_update:
    required = {'BuildData': 'beeae81d9ac5521b767517cee44d0c345a8be3fb', 'Bukkit': '9daba7255f227a8f9cf3a02a3df0a2285556be58',
                'CraftBukkit': 'd74c5d880bd53a6cb44e74eaa5a9167fa07a82c2', 'Spigot': '56165cab196da9518bcb05be7183420eaf261410'}
    for repo, expected in required.items():
        actual = subprocess.check_output(['git', '-C', str(WORK / repo), 'rev-parse', 'HEAD'], text=True).strip()
        if actual != expected: sys.exit('Ref mismatch in ' + repo + '; refusing --dont-update')
    # BuildTools explicitly rejects --rev combined with --dont-update. Verified local
    # refs + BuildData/info.json determine the exact version in this resumable path.
    command = ['java', '-Xmx2G', '-jar', str(JAR), '--output-dir', str(WORK), '--dont-update']
result = subprocess.run(command, cwd=WORK, env=environment)
sys.exit(result.returncode)
