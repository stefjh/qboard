"""Verify the entry points and permission surface actually packaged in a public Android APK."""
import os
from pathlib import Path
import re
import shutil
import subprocess
from xml.etree import ElementTree as ET

PUBLIC_ID = 'io.github.stefjh.qboard'
SETTINGS = 'org.example.qvackeyboard.settings.SettingsActivity'
IME = 'org.example.qvackeyboard.capture.LocalSpeechInputMethodService'
PRIVATE_PERMISSION = PUBLIC_ID + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'
TRUE = '(type 0x12)0xffffffff'
FALSE = '(type 0x12)0x0'


def release_version(properties):
    values = dict(line.split('=', 1) for line in properties.splitlines()
                  if line.startswith(('qboardVersionCode=', 'qboardVersionName=')))
    try:
        return int(values['qboardVersionCode']), values['qboardVersionName']
    except (KeyError, ValueError) as error:
        raise ValueError('Missing or invalid QBoard release version in gradle.properties.') from error


def compiled_xml(dump):
    """Preserve parentage when reading the binary XML printed by aapt."""
    elements = re.finditer(r'^( *)E: ([\w-]+) [^\n]*\n((?:\1  A: [^\n]*\n?)*)', dump, re.MULTILINE)
    document = ET.Element('document')
    parents = [(-1, document)]
    for match in elements:
        depth = len(match[1])
        while parents[-1][0] >= depth:
            parents.pop()
        attrs = {key: value.split(' (Raw:', 1)[0].strip('"') for key, value in
                 re.findall(r'A: android:(\w+)\(0x[0-9a-f]+\)=(.*)', match[3])}
        node = ET.SubElement(parents[-1][1], match[2], attrs)
        parents.append((depth, node))
    return document[0] if len(document) == 1 else None


def ime_descriptor(manifest, policy_path):
    if manifest is None or manifest.tag != 'manifest' or len(manifest.findall('application')) != 1:
        return None
    if manifest.get('sharedUserId') is not None or manifest.find('instrumentation') is not None:
        return None
    permissions = [(node.get('name'), node.get('protectionLevel')) for node in manifest.findall('permission')]
    if permissions != [(PRIVATE_PERMISSION, '(type 0x11)0x2')]:
        return None
    app = manifest.find('application')
    if (app.get('enabled', TRUE) != TRUE or app.get('networkSecurityConfig') is not None
            or any(app.get(k) != FALSE for k in ('allowBackup', 'usesCleartextTraffic', 'fullBackupContent'))
            or any(app.get(k, FALSE) != FALSE for k in ('testOnly', 'debuggable'))):
        return None

    alias = 'org.example.qvackeyboard.mock.MockSetupActivity'
    expected_exports = {
        ('activity', SETTINGS): None, ('activity-alias', alias): None,
        ('service', IME): 'android.permission.BIND_INPUT_METHOD',
        ('receiver', 'androidx.profileinstaller.ProfileInstallReceiver'): 'android.permission.DUMP',
    }
    workers = dict(line.split('=', 1) for line in policy_path.read_text().splitlines())
    if app.get('name') != workers.pop('application') or app.get('process') is not None:
        return None
    for worker, process in workers.items():
        services = [s for s in app.findall('service') if s.get('name') == worker]
        if len(services) != 1 or services[0].get('enabled', TRUE) != TRUE or services[0].get('process') != process:
            return None
    required_private = {
        ('activity', 'org.example.qvackeyboard.workspaceqr.WorkspaceQrActivity'),
    } | {('service', worker) for worker in workers}
    exports, private = {}, set()
    for node in app:
        if node.tag not in ('activity', 'activity-alias', 'service', 'receiver', 'provider'):
            continue
        key = node.tag, node.get('name')
        if not key[1] or key in exports or key in private:
            return None
        if node.get('exported') == TRUE:
            exports[key] = node.get('permission')
        elif node.get('exported') == FALSE:
            private.add(key)
        else:
            return None
    if exports != expected_exports or not required_private <= private:
        return None
    legacy = app.find(f"activity-alias[@name='{alias}']")
    if legacy.get('targetActivity') != SETTINGS or legacy.find('intent-filter') is not None:
        return None
    activity = app.find(f"activity[@name='{SETTINGS}']")
    if activity.get('enabled', TRUE) != TRUE or not any(
            f.find("action[@name='android.intent.action.MAIN']") is not None
            and f.find("category[@name='android.intent.category.LAUNCHER']") is not None
            for f in activity.findall('intent-filter')):
        return None
    service = app.find(f"service[@name='{IME}']")
    if service.get('enabled') != TRUE or service.find("intent-filter/action[@name='android.view.InputMethod']") is None:
        return None
    metadata = service.findall("meta-data[@name='android.view.im']")
    ref = metadata[0].get('resource', '') if len(metadata) == 1 else ''
    return ref[1:] if re.fullmatch(r'@0x[0-9a-f]{8}', ref) else None


def resource_file_paths(resources, name, suffix, ref=None):
    """Resolve the default and every qualified file by its logical Android resource name."""
    label = PUBLIC_ID + ':' + name + ':'
    ids = set(re.findall(r'^ +resource (0x[0-9a-f]{8}) ' + re.escape(label), resources, re.MULTILINE))
    if len(ids) != 1 or (ref is not None and ref not in ids):
        return set()
    prefix = 'resource ' + ids.pop() + ' '
    lines = iter(resources.splitlines())
    paths = set()
    default_config = found_default = False
    for line in lines:
        entry = line.lstrip()
        if entry.startswith('config '):
            default_config = entry == 'config (default):'
        elif entry.startswith(prefix):
            payload = next(lines, '').strip()
            match = re.fullmatch(r'\(string(?:8|16)\) "(res/[\w./-]+)"', payload)
            if (not entry.startswith(prefix + label) or not match
                    or not match[1].endswith(suffix) or '..' in Path(match[1]).parts):
                return set()
            paths.add(match[1])
            found_default |= default_config
    return paths if found_default else set()


def dump(*args):
    executable = shutil.which('aapt')
    if not executable:
        sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
        if not sdk:
            return ''
        candidates = [p for p in (Path(sdk) / 'build-tools').glob('*/aapt')
                      if re.fullmatch(r'\d+(?:\.\d+)*', p.parent.name)]
        if not candidates:
            return ''
        executable = max(candidates, key=lambda p: tuple(map(int, p.parent.name.split('.'))))

    result = subprocess.run([executable, 'dump', *args], capture_output=True, timeout=30, check=False)
    return result.stdout.decode() if result.returncode == 0 else ''


def matches(artifact, version_code, version_name, policy_path):
    lines = dump('badging', artifact).splitlines()
    identity = f"package: name='{PUBLIC_ID}' versionCode='{version_code}' versionName='{version_name}'"
    permissions = {m[1] for line in lines if (m := re.match(r"uses-permission(?:-sdk-\d+)?: name='([^']+)'", line))}
    expected = {'android.permission.' + name for name in ('CAMERA', 'RECORD_AUDIO', 'INTERNET')}
    if not lines or not (lines[0] + ' ').startswith(identity + ' ') or permissions != expected | {PRIVATE_PERMISSION}:
        return False
    ref = ime_descriptor(compiled_xml(dump('xmltree', artifact, 'AndroidManifest.xml')), policy_path)
    if ref is None:
        return False
    paths = resource_file_paths(dump('--values', 'resources', artifact), 'xml/mock_input_method', '.xml', ref)
    for path in paths:
        descriptor = compiled_xml(dump('xmltree', artifact, path))
        if descriptor is None or descriptor.tag != 'input-method' or descriptor.get('settingsActivity') != SETTINGS:
            return False
    return bool(paths)
