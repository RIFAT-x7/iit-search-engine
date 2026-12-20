"""Build the isolated legacy DOC worker using local, pinned artifacts."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

WORKER = Path(__file__).resolve().parent
REPO = WORKER.parent
MAIN_CLASS = 'edu.du.iit.spl1.docworker.LegacyDocChild'
JAVA_RELEASE = 'Temurin-25.0.5.1+2'
PROTOCOL = REPO / 'src/edu/du/iit/spl1/docworker/protocol/Frame.java'
BIJOY_PROTOCOL = PROTOCOL.with_name('BijoyRequest.java')
CONVERTER_API = REPO / 'src/edu/du/iit/spl1/bijoy'
CONVERTER_SOURCES = tuple(CONVERTER_API / (name + '.java') for name in
                          ('BijoyConverter', 'ConversionResult', 'LegacyEncoding', 'VersionedLegacyMapping',
                           'RuleBasedBijoyConverter', 'SutonnyMjConverter', 'SutonnyMjTable'))
WORKER_COORDINATE = 'local:doc-worker:1'
ENV = {name: value for name, value in os.environ.items()
       if name.upper() not in {'JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH'}}

def require(condition, message):
    if not condition:
        raise RuntimeError(message)

def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def java_executables(home):
    home = home.resolve(strict=True)
    release = (home / 'release').read_text(encoding='utf-8').splitlines()
    require(f'IMPLEMENTOR_VERSION="{JAVA_RELEASE}"' in release and
            'IMPLEMENTOR="Eclipse Adoptium"' in release, f'Expected {JAVA_RELEASE} in the configured JDK')
    java, javac = (home / 'bin' / (name + '.exe') for name in ('java', 'javac'))
    require(java.is_file() and javac.is_file(), 'Configured JDK must provide java.exe and javac.exe')
    return java, javac

def run(args, cwd, **options):
    return subprocess.run([str(arg) for arg in args], cwd=cwd, env=ENV, check=True, **options)

def compile_java(javac, output, sources, classpath=()):
    output.mkdir(parents=True)
    path_option = ['-classpath', os.pathsep.join(map(str, classpath))] if classpath else []
    run([javac, '-J-XX:-UsePerfData', '--release', '25', '-encoding', 'UTF-8', '-proc:none',
         *path_option, '-d', output, *sources], REPO)

def checked_dependencies(directory):
    with (WORKER / 'dependencies.tsv').open(encoding='ascii', newline='') as stream:
        rows = list(csv.DictReader(stream, delimiter='\t'))
    require(len(rows) == 8 and len({row['filename'] for row in rows}) == len(rows),
            'Dependency lock must provide eight unique JAR paths')
    files = []
    for row in rows:
        filename = row['filename']
        require(Path(filename).name == filename and filename.endswith('.jar'), 'Invalid JAR filename')
        path = directory / filename
        require(path.stat().st_size == int(row['bytes']) and digest(path) == row['sha256'],
                f'Dependency does not match the lock: {filename}')
        files.append((row['coordinate'], path, row['sha256']))
    return files

def zip_entry(archive, filename, data):
    entry = zipfile.ZipInfo(filename, (2026, 1, 1, 0, 0, 0))
    entry.create_system = 0
    archive.writestr(entry, data, compress_type=zipfile.ZIP_STORED)

def copy_material(artifact, install):
    entries = []
    with zipfile.ZipFile(artifact) as archive:
        manifest = archive.read('META-INF/MANIFEST.MF')
        require(not any(line.lower().startswith(b'class-path:') for line in manifest.splitlines()),
                f'Unexpected Class-Path attribute in {artifact.name}')
        for name in sorted(archive.namelist()):
            folder, _, leaf = name.partition('/')
            if folder != 'META-INF' or '/' in leaf:
                continue
            kind = leaf.split('.')[0].upper()
            if kind in {'LICENSE', 'NOTICE', 'DEPENDENCIES'}:
                target = install / ('licenses' if kind == 'LICENSE' else 'notices') / (artifact.stem + '-' + leaf)
                target.write_bytes(archive.read(name))
                entries.append(target)
    return entries

def build(artifact_dir, java_home, output):
    java, javac = java_executables(java_home)
    version = run([java, '-XX:-UsePerfData', '-version'], REPO, capture_output=True, text=True)
    require(JAVA_RELEASE in version.stderr, 'Java executable does not report the configured release')
    dependencies = checked_dependencies(artifact_dir)
    output.mkdir(parents=True)
    classes = output / 'classes'
    sources = sorted((WORKER / 'src/main/java').rglob('*.java'))
    compile_java(javac, classes, [PROTOCOL, BIJOY_PROTOCOL, *CONVERTER_SOURCES, *sources],
                 [path for _, path, _ in dependencies])
    install = output / 'doc-worker'
    for folder in ['lib', 'licenses', 'notices']:
        (install / folder).mkdir(parents=True)
    worker = install / 'doc-worker.jar'
    with zipfile.ZipFile(worker, 'x') as archive:
        zip_entry(archive, 'META-INF/MANIFEST.MF',
                  f'Manifest-Version: 1.0\r\nMain-Class: {MAIN_CLASS}\r\n\r\n'.encode('ascii'))
        for p in sorted(classes.rglob('*.class')):
            zip_entry(archive, p.relative_to(classes).as_posix(), p.read_bytes())

    rows = [(WORKER_COORDINATE, worker)]
    materials = []
    for coordinate, source, sha256 in dependencies:
        artifact = install / 'lib' / source.name
        shutil.copyfile(source, artifact)
        require(digest(artifact) == sha256, f'Dependency copy mismatch: {artifact.name}')
        rows.append((coordinate, artifact))
        materials.extend((coordinate, item) for item in copy_material(artifact, install))

    sparse = 'com.zaxxer:SparseBitSet:1.3'
    license_path = install / 'licenses/SparseBitSet-1.3-Apache-2.0.txt'
    shutil.copyfile(REPO / '.mvn/wrapper/LICENSE', license_path)
    materials.append((sparse, license_path))
    credits = install / 'notices/SparseBitSet-1.3-credits.txt'
    credits.write_text('SparseBitSet 1.3 (com.zaxxer:SparseBitSet:1.3)\n'
                       'Upstream https://github.com/brettwooldridge/SparseBitSet\n'
                       'Maintainer Brett Wooldridge. Algorithm and original code by Dr. Bruce K. Haddon.\n'
                       'Apache License 2.0, included in the licenses directory.\n',
                       encoding='ascii', newline='\n')
    materials.append((sparse, credits))
    own_notice = install / 'notices/local-doc-worker.txt'
    own_notice.write_text('IIT Search Engine SPL-1 isolated legacy DOC worker\n'
                          'Rifat Al Maruf, BSSE1705, Institute of Information Technology, University of Dhaka.\n',
                          encoding='ascii', newline='\n')
    materials.append((WORKER_COORDINATE, own_notice))
    attribution = install / 'notices/BIJOY_DIGITS_ATTRIBUTION.md'
    shutil.copyfile(REPO / 'docs/BIJOY_DIGITS_ATTRIBUTION.md', attribution)
    materials.append((WORKER_COORDINATE, attribution))

    manifest = install / 'manifest.tsv'
    lines = ['doc-worker-bundle\t1', 'protocol\t1+bijoy-3', f'main\t{MAIN_CLASS}', f'java\t{JAVA_RELEASE}']
    for coordinate, path in rows + sorted(materials, key=lambda item: item[1]):
        lines.append(f'{path.relative_to(install).as_posix()}\t{coordinate}\t{path.stat().st_size}\t{digest(path)}')
    manifest.write_text('\n'.join(lines) + '\n', encoding='ascii', newline='\n')
    pins = {'java_release': JAVA_RELEASE, 'java_size': java.stat().st_size, 'java_sha256': digest(java),
            'worker_sha256': digest(worker), 'manifest_sha256': digest(manifest)}
    (output / 'worker-build.json').write_text(json.dumps(pins, indent=2) + '\n', encoding='ascii', newline='\n')
    print(f'Worker installation {install}')
    print(f'Manifest SHA-256 {pins["manifest_sha256"]}')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--artifacts', type=Path, required=True, help='directory of the eight approved JAR files')
    parser.add_argument('--java-home', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True, help='fresh build directory')
    args = parser.parse_args()
    build(args.artifacts.resolve(strict=True), args.java_home, args.output.resolve())
