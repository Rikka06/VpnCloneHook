# Copyright (c) 2026 RikkaX | https://github.com/Rikka06/VpnCloneHook
# PolyForm Noncommercial License 1.0.0 (noncommercial only; no resale or commercial use)
"""Standalone pure-LSPosed APK build for VpnCloneHook (no KSU module shell)."""
from pathlib import Path
import os, shutil, subprocess, zipfile

ROOT = Path(__file__).resolve().parent
SDK = Path(os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_HOME') or str(Path.home() / 'AppData/Local/Android/Sdk'))
TOOLS = SDK / 'build-tools/37.0.0'
ANDROID = SDK / 'platforms/android-37.0/android.jar'
DEPS = ROOT.parent / 'build/dependencies'
BUILD = ROOT / 'build'
DIST = ROOT / 'dist'

def run(*args):
    subprocess.run([str(a) for a in args], cwd=ROOT, check=True)

def signing_key():
    shared = ROOT.parent / '.local/signing.p12'
    if shared.is_file():
        os.environ.setdefault('VPN_SIGNING_PASSWORD', 'miapp-local-build')
        return shared
    key = ROOT / '.local/signing.p12'
    key.parent.mkdir(exist_ok=True)
    os.environ.setdefault('VPN_SIGNING_PASSWORD', 'vpn-local-build')
    if not key.exists():
        run('keytool', '-genkeypair', '-keystore', key, '-storetype', 'PKCS12',
            '-storepass:env', 'VPN_SIGNING_PASSWORD', '-keypass:env', 'VPN_SIGNING_PASSWORD',
            '-alias', 'miapp', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '3650',
            '-dname', 'CN=VpnCloneHook local build')
    return key

def main():
    api = DEPS / 'libxposed-api-102.0.0.jar'
    if not api.is_file():
        raise FileNotFoundError(f'Missing {api}; run ../prepare_dependencies.py first')
    classes = BUILD / 'classes'
    dex = BUILD / 'dex'
    for d in (classes, dex):
        if d.exists(): shutil.rmtree(d)
        d.mkdir(parents=True, exist_ok=True)
    DIST.mkdir(exist_ok=True)
    src = ROOT / 'src/main'
    java = sorted((src / 'java').rglob('*.java'))
    run('javac', '-J-Duser.language=en', '-encoding', 'UTF-8', '--release', '17',
        '-cp', os.pathsep.join([str(ANDROID), str(api)]), '-d', classes, *java)
    compiled = BUILD / 'classes.jar'
    with zipfile.ZipFile(compiled, 'w', zipfile.ZIP_DEFLATED) as z:
        for p in sorted(classes.rglob('*.class')):
            z.write(p, p.relative_to(classes).as_posix())
    run(TOOLS / 'd8.bat', '--min-api', '36', '--lib', ANDROID, '--classpath', api, '--output', dex, compiled)
    unsigned = BUILD / 'unsigned.apk'
    run(TOOLS / 'aapt2.exe', 'link', '-I', ANDROID, '--manifest', src / 'AndroidManifest.xml', '-o', unsigned)
    with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as z:
        for p in dex.glob('*.dex'):
            z.write(p, p.name)
        for p in sorted((src / 'resources').rglob('*')):
            if p.is_file():
                z.write(p, p.relative_to(src / 'resources').as_posix())
    aligned = BUILD / 'aligned.apk'
    run(TOOLS / 'zipalign.exe', '-f', '4', unsigned, aligned)
    out = DIST / 'VpnCloneHook.apk'
    key = signing_key()
    run(TOOLS / 'apksigner.bat', 'sign', '--ks', key, '--ks-key-alias', 'miapp',
        '--ks-pass', 'env:VPN_SIGNING_PASSWORD', '--key-pass', 'env:VPN_SIGNING_PASSWORD',
        '--out', out, aligned)
    run(TOOLS / 'apksigner.bat', 'verify', '--verbose', out)
    print('BUILT:', out)

if __name__ == '__main__':
    main()
