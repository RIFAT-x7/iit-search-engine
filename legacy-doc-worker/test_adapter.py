"""Run the permanent ordinary DOC adapter suite against a verified offline installation."""
import argparse
import csv
import json
import subprocess
from pathlib import Path

from build_worker import BIJOY_PROTOCOL, PROTOCOL, REPO, compile_java, digest, java_executables, require, run

def acceptance(java_home, built_worker, fixtures, output, skip_unicode_path_probe=False):
    java, javac = java_executables(java_home)
    pins = json.loads((built_worker / 'worker-build.json').read_text(encoding='ascii'))
    require(digest(java) == pins['java_sha256'] and java.stat().st_size == pins['java_size'],
            'Run the regression with the JDK that built this installation')
    package = built_worker / 'doc-worker'
    require(digest(package / 'manifest.tsv') == pins['manifest_sha256'], 'Worker manifest differs from its pin')

    with (REPO / 'tests/fixtures/legacy-doc/expected.tsv').open(encoding='ascii', newline='') as expected:
        frozen = list(csv.DictReader(expected, delimiter='\t'))
    require(len(frozen) == 8 and len({row['fixture'] for row in frozen}) == 8, 'Expected eight genuine fixtures')
    inputs = []
    for row in frozen:
        candidate = fixtures / row['fixture']
        require(Path(row['fixture']).name == row['fixture'] and digest(candidate) == row['sha256'],
                f'Original fixture hash differs: {row["fixture"]}')
        inputs.append('\t'.join([row['fixture'], str(candidate), row['sha256'],
                                 row['canonical_utf8_hex'], row['positions']]))

    results = output / 'results'
    output.mkdir(parents=True)
    results.mkdir()
    cwd = output / 'unrelated working directory'
    cwd.mkdir()
    (results / 'genuine-fixtures.tsv').write_text('\n'.join(inputs) + '\n', encoding='utf-8')
    tests = REPO / 'tests'
    parent = output / 'parent-and-tests'
    controls = output / 'test-child'
    names = ('LegacyDocAdapter', 'DocWorkerBundle', 'DocWorkerSupervisor', 'TextProcessor',
             'DocumentExtractionException')
    compile_java(javac, parent, [PROTOCOL, BIJOY_PROTOCOL, *(REPO / 'src' / (name + '.java') for name in names),
                                 tests / 'LegacyDocAdapterTests.java'])
    compile_java(javac, controls, [PROTOCOL, tests / 'LegacyDocTestChild.java'])

    command = [java, '-XX:-UsePerfData', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
               '-cp', parent, 'LegacyDocAdapterTests', package, java, pins['java_size'], pins['java_sha256'],
               pins['manifest_sha256'], output / 'installations-and-staging', results, controls]
    if skip_unicode_path_probe:
        command.append('--skip-unicode-path-probe')
    with (results / 'stdout.txt').open('wb') as stdout, (results / 'stderr.txt').open('wb') as stderr:
        result = run(command, cwd, stdout=stdout, stderr=stderr, timeout=120)
    print(f'Java adapter suite native exit {result.returncode}.')
    assertions = [line.split('\t') for line in (results / 'stdout.txt').read_text(encoding='utf-8').splitlines()
                  if line.startswith('PASS\t')]
    require(len(assertions) == 37 - int(skip_unicode_path_probe)
            and all(len(row) == 4 for row in assertions), 'Unexpected assertion count')
    (results / 'assertions.json').write_text(json.dumps(
        [{'name': name, 'expected': want, 'observed': got} for _, name, want, got in assertions],
        indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    with (results / 'fixture-observations.tsv').open(encoding='utf-8', newline='') as observed:
        rows = list(csv.DictReader(observed, delimiter='\t'))
    require(len(rows) == 8, 'Missing genuine fixture observations')
    for expected, actual in zip(frozen, rows):
        for key in ('fixture', 'sha256', 'positions', 'canonical_utf8_hex'):
            require(expected[key] == actual[key], f'Fixture observation differs: {expected["fixture"]} [{key}]')
    print(f'Adapter checks {len(assertions)} passed, 0 failed, {int(skip_unicode_path_probe)} skipped. '
          'Eight fixtures passed twice.')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, required=True)
    parser.add_argument('--worker-build', type=Path, required=True)
    parser.add_argument('--fixtures', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--skip-unicode-path-probe', action='store_true')
    args = parser.parse_args()
    try:
        acceptance(args.java_home, args.worker_build.resolve(strict=True),
                   args.fixtures.resolve(strict=True), args.output.resolve(), args.skip_unicode_path_probe)
    except subprocess.CalledProcessError as error:
        raise SystemExit(f'Functional regression failed with exit {error.returncode}. Review the build or suite log.') from error
