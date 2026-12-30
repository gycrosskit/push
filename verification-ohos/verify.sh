#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -n "${HARMONY_CLT_HOME:-}" ]]; then
    export DEVECO_SDK_HOME="$HARMONY_CLT_HOME/sdk"
    export DEVECO_NODE_HOME="$HARMONY_CLT_HOME/tool/node"
    export NODE_HOME="$DEVECO_NODE_HOME"
    export PATH="$NODE_HOME/bin:$HARMONY_CLT_HOME/ohpm/bin:$HARMONY_CLT_HOME/bin:$PATH"
fi
har=../ohos/push-native/build/default/outputs/default/PushNative.har
test -s "$har"
"${HARMONY_OHPM:-${OHPM_BIN:-ohpm}}" install --all

# 同版本构建可能复用旧的 ohpm 缓存。核对实际来源和实现，避免同名旧包误通过。
python3 - "$har" <<'PY'
from pathlib import Path
import hashlib
import json
import sys
import tarfile

har = Path(sys.argv[1]).resolve(strict=True)
name = '@gycrosskit/push-native'
installed = Path('consumer/oh_modules') / name
lock = json.loads(Path('consumer/oh-package-lock.json5').read_text())
package, = [item for item in lock['packages'].values() if item['name'] == name]
if package['registryType'] != 'local' or (Path('consumer') / package['resolved']).resolve() != har:
    sys.exit('Push consumer must resolve the local PushNative.har')
with tarfile.open(har) as archive:
    def read(path):
        return archive.extractfile('package/' + path).read()

    manifest = json.loads(read('oh-package.json5'))
    if manifest['name'] != name or manifest['version'] != package['version']:
        sys.exit('Push HAR package identity mismatch')
    if manifest['compatibleSdkVersion'] != 14:
        sys.exit('Push HAR must support HarmonyOS API 14')
    if json.loads(read('src/main/module.json'))['app']['versionName'] != manifest['version']:
        sys.exit('Push HAR app and package versions must match')
    for path in ('Index.ets', 'src/main/ets/GycPush.ets'):
        if read(path) != (installed / path).read_bytes():
            sys.exit('Push HAR installation mismatch: ' + path)
    if not read('LICENSE').strip() or f"ohpm install {name}@{package['version']}" not in read('README.md').decode():
        sys.exit('Push HAR license or installation instructions missing')
    if f"## {package['version']}" not in read('CHANGELOG.md').decode().splitlines():
        sys.exit('Push HAR changelog version mismatch')
print(name, package['version'], 'HAR SHA-256', hashlib.sha256(har.read_bytes()).hexdigest())
PY

hvigor="$(command -v "${HARMONY_HVIGOR:-${HVIGOR_BIN:-hvigorw}}")"
bash "$hvigor" --mode module -p module=PushConsumer@default -p product=default -p buildMode=release assembleHar --no-daemon
test -s consumer/build/default/outputs/default/PushConsumer.har
