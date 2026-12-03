#!/usr/bin/env python3
"""Compile OpenRTM-aist with JDK 8 and run its JUnit tests under JaCoCo.

Use: python scripts/test-coverage.py --tools-dir PATH [--output coverage]
PATH must contain junit.jar, hamcrest.jar, jacoco-agent.jar (runtime artifact)
and jacoco-cli.jar (nodeps artifact). Tested with JUnit 4.13.2, Hamcrest 1.3
and JaCoCo 0.8.13. Select an external ORB with --orb and its JARs.
Existing CORBA integration tests use a name server on port 2809. Start one
before running if you want to exercise those paths.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from threading import Lock
import xml.etree.ElementTree as ET
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tools-dir', type=Path)
    parser.add_argument('--orb', choices=('jdk8', 'jacorb', 'jboss'), default='jdk8')
    parser.add_argument('--orb-jar', action='append', default=[], type=Path,
                        help='ORB JAR or dependency. Repeat to supply multiple JARs.')
    parser.add_argument('--orb-java-home', type=Path,
                        help='JDK for building and running JBoss ORB (Java 17 or later).')
    parser.add_argument('--build-jar', type=Path,
                        help='Write an OpenRTM library JAR for the selected ORB.')
    parser.add_argument('--test-pattern', type=re.compile,
                        help='Run only test classes whose full name matches this regex.')
    parser.add_argument('--output', default=Path('coverage'), type=Path)
    parser.add_argument('--jobs', default=1, type=int,
                        help='Parallel JVMs. Use 1 for tests that share ports or files.')
    parser.add_argument('--timeout', default=45, type=int, help='Seconds per test class')
    args = parser.parse_args()
    if args.jobs < 1 or args.timeout < 1:
        parser.error('--jobs and --timeout must be positive')
    java_home = os.environ.get('JAVA_HOME')
    if not java_home:
        parser.error('set JAVA_HOME to a JDK 8 installation')
    jdk = Path(java_home) / 'bin'
    suffix = '.exe' if os.name == 'nt' else ''
    if not (jdk / ('idlj' + suffix)).is_file():
        parser.error('JAVA_HOME must provide the JDK 8 idlj compiler')
    if not args.build_jar and args.tools_dir is None:
        parser.error('--tools-dir is required when running tests')
    if args.orb != 'jdk8' and not args.orb_jar:
        parser.error('--orb-jar is required for external ORBs')
    if args.orb == 'jboss':
        if not args.orb_java_home:
            parser.error('--orb-java-home is required for JBoss ORB')
        args.orb_java_home = args.orb_java_home.resolve()
        if not (args.orb_java_home / 'bin' / ('javac' + suffix)).is_file():
            parser.error('--orb-java-home must point to a JDK installation')
    args.orb_jar = [path.resolve() for path in args.orb_jar]
    for path in args.orb_jar:
        if not path.is_file():
            parser.error(f'missing {path}')
    if args.tools_dir is not None:
        args.tools_dir = args.tools_dir.resolve()
        for name in ('junit.jar', 'hamcrest.jar', 'jacoco-agent.jar', 'jacoco-cli.jar'):
            if not (args.tools_dir / name).is_file():
                parser.error(f'missing {args.tools_dir / name}')
    root = Path(__file__).resolve().parents[1] / 'jp.go.aist.rtm.RTC'
    with tempfile.TemporaryDirectory(prefix='openrtm-', dir=root.parent) as work:
        return build_and_test(root, Path(work), jdk, suffix, args)


def build_and_test(root, tools, jdk, suffix, options):
    report = options.output.resolve()
    destination = options.build_jar.resolve() if options.build_jar else None
    jars = options.tools_dir
    jobs, timeout = options.jobs, options.timeout
    os.chdir(root)
    source = Path('src')
    generated = tools / 'idl'
    production = tools / 'production'
    auxiliary = tools / 'auxiliary'
    tests = tools / 'tests'
    for directory in (generated, production, auxiliary, tests):
        directory.mkdir(exist_ok=True)
    build = ET.parse('build.xml').getroot()
    props = {p.get('name'): p.get('value') for p in build.findall('property') if p.get('value')}
    props['source'] = str(generated)
    props['source.test'] = str(generated)

    def expand(text):
        while '${' in text:
            text = re.sub(r'\$\{([^}]+)}', lambda m: props[m[1]], text)
        return text

    def run(executable, *args):
        subprocess.run([str(jdk / (executable + suffix)), *map(str, args)], check=True)

    for target in ('idlCompile', 'idlCompileEtc'):
        for node in build.findall(f"target[@name='{target}']/exec/arg"):
            args = [expand(word) for word in node.get('line').split() if word != '-v']
            run('idlj', '-J-Dfile.encoding=UTF-8', *args)

    orb_args = []
    compiler = jdk / ('javac' + suffix)
    compiler_args = []
    if options.orb == 'jacorb':
        orb_args = ['-Dorg.omg.CORBA.ORBClass=org.jacorb.orb.ORB',
                    '-Dorg.omg.CORBA.ORBSingletonClass=org.jacorb.orb.ORBSingleton']
    elif options.orb == 'jboss':
        compiler = options.orb_java_home / 'bin' / ('javac' + suffix)
        compiler_args = ['--release', '8']
        # Newer JDKs supply no built-in CORBA implementation. Keep the IOR
        # prefix check in idlj stubs without depending on JDK 8 IORCheckImpl.
        for stub in generated.rglob('*Stub.java'):
            original = stub.read_text(encoding='utf-8')
            updated = re.sub(
                r'com\.sun\.corba\.se\.impl\.orbutil\.IORCheckImpl\.check\(str, "[^"]+"\);',
                'if (!str.startsWith("IOR:")) throw new java.io.InvalidObjectException("IOR: expected");',
                original)
            if updated != original:
                stub.write_text(updated, encoding='utf-8')
        orb_args = [
            '-Dorg.omg.CORBA.ORBClass=com.sun.corba.se.impl.orb.ORBImpl',
            '-Dorg.omg.CORBA.ORBSingletonClass=com.sun.corba.se.impl.orb.ORBSingleton',
            '-Dopenrtm.test.orb.jar=' + options.orb_jar[0].name]

    def compile(name, destination, cp, files):
        listing = tools / (name + '.txt')
        listing.write_text(''.join('"' + f.as_posix() + '"\n' for f in sorted(files)), encoding='utf-8')
        subprocess.run([compiler, '-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '-g',
                        *compiler_args, '-cp', cp, '-d', destination, '@' + str(listing)], check=True)

    libs = options.orb_jar + list((root / 'lib').glob('*.jar'))
    if jars:
        libs += [jars / 'junit.jar', jars / 'hamcrest.jar']
    cp = os.pathsep.join(map(str, libs + [production, auxiliary, tests]))
    compile('generated', auxiliary, cp, generated.rglob('*.java'))
    version = tools / 'Version.java'
    version.write_text((source / 'jp/go/aist/rtm/Version.java.in').read_text(encoding='utf-8')
                       .replace('@OPENRTM_NAME@', expand('${target.name}'))
                       .replace('@OPENRTM_VERSION@', expand('${version}')), encoding='utf-8')
    common = source / 'jp/go/aist/rtm'
    adapter = source / 'jp/go/aist' / ('ForJacOrb' if options.orb == 'jacorb' else 'ForSunOrb')
    runtime_sources = {p.relative_to(common): p for p in common.rglob('*.java')}
    runtime_sources.update({p.relative_to(adapter): p for p in adapter.rglob('*.java')})
    compile('production', production, cp, [version, *runtime_sources.values()] +
            [p for folder in ('Extension', 'rtcd', 'rtcprof') for p in (source / folder).rglob('*.java')])
    if destination:
        destination.parent.mkdir(parents=True, exist_ok=True)
        # Production sources take precedence over generated classes, as on the
        # test class path. Store only one entry per class in the packaged JAR.
        entries = {path.relative_to(auxiliary): path for path in auxiliary.rglob('*.class')}
        entries.update({path.relative_to(production): path for path in production.rglob('*.class')})
        jar = tools / 'OpenRTM-aist.jar'
        with zipfile.ZipFile(jar, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\r\n\r\n')
            for entry, path in sorted(entries.items()):
                archive.write(path, entry.as_posix())
        shutil.copyfile(jar, destination)
        if not jars:
            return 0
    compile('tests', tests, cp, list(Path('tests/src').rglob('*.java')) +
            [p for p in (source / 'RTMExamples').rglob('*.java') if 'StaticFsm' not in p.parts])

    java = compiler.with_name('java' + suffix)
    report_java = jdk / ('java' + suffix)
    test_cp = os.pathsep.join(map(str, [*libs, destination, tests])) if destination else cp
    report.mkdir(parents=True, exist_ok=True)
    execution = tools / 'exec'
    execution.mkdir(exist_ok=True)
    logs = report / 'tests'
    logs.mkdir(exist_ok=True)
    test_names = []
    test_sources = {}
    for source in (root / 'tests/src').rglob('*.java'):
        content = source.read_text(encoding='utf-8', errors='replace')
        package = re.search(r'^\s*package\s+([\w.]+);', content, re.M)
        if not package or not re.search(r'\bpublic\s+void\s+test\w*\s*\(\s*\)|@Test\b', content):
            continue
        name = package[1] + '.' + source.stem
        if options.test_pattern and not options.test_pattern.search(name):
            continue
        if (tools / 'tests' / (name.replace('.', '/') + '.class')).exists():
            test_names.append(name)
            test_sources[name] = content

    if not test_names:
        raise RuntimeError('No test classes matched.')
    naming_lock = Lock()

    def test(name):
        data = execution / (name + '.exec')
        if data.exists():
            data.unlink()
        # Each class gets its own JVM to isolate ORB, naming and static factories.
        # JDK 8 on Windows can corrupt non-ASCII absolute paths in agent options.
        workdir = tools / 'runs' / name
        shutil.copytree(root / 'tests/fixtures', workdir / 'tests/fixtures')
        for config in (root / 'src/RTMExamples').rglob('*.conf'):
            target = workdir / config.relative_to(root)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(config, target)
        sample_classes = Path('jp/go/aist/rtm/RTC/sample')
        shutil.copytree(tests / sample_classes, workdir / 'tests/bin' / sample_classes)
        agent_output = Path(os.path.relpath(data, workdir)).as_posix()
        env = os.environ.copy()
        env.pop('RTC_MANAGER_CONFIG', None)
        cmd = [java, *orb_args, '-Dfile.encoding=UTF-8',
               f'-javaagent:{jars / "jacoco-agent.jar"}=destfile={agent_output},append=false,includes=jp/go/aist/*:Extension/*:rtcd/*:rtcprof/*',
               '-cp', test_cp, 'org.junit.runner.JUnitCore', name]
        with (logs / (name + '.txt')).open('wb') as log:
            try:
                def execute():
                    with subprocess.Popen(cmd, cwd=workdir, env=env, stdin=subprocess.DEVNULL,
                                          stdout=log, stderr=subprocess.STDOUT) as child:
                        try:
                            return child.wait(timeout=timeout)
                        except subprocess.TimeoutExpired:
                            try:
                                subprocess.run([java.with_name('jstack' + suffix), str(child.pid)],
                                               stdout=log, stderr=subprocess.STDOUT,
                                               timeout=5, check=False)
                            except (OSError, subprocess.TimeoutExpired):
                                pass
                            finally:
                                child.kill()
                                child.wait()
                            raise
                if re.search(r'\b(Manager|CORBA|CorbaNaming|NameService|2809)\b', test_sources[name]):
                    with naming_lock:
                        result = execute()
                else:
                    result = execute()
                return result, name
            except subprocess.TimeoutExpired:
                log.write(f'\nTIMEOUT ({timeout} s)\n'.encode())
                return 124, name

    with ThreadPoolExecutor(max_workers=jobs) as pool:
        results = []
        for entry in pool.map(test, sorted(test_names)):
            results.append(entry)
            print(*entry, flush=True)

    execfiles = [str(execution / (name + '.exec')) for code, name in results
                 if (execution / (name + '.exec')).exists()]
    if not execfiles:
        raise RuntimeError('The test JVMs produced no coverage data. See coverage/tests logs.')
    subprocess.run([report_java, '-jar', jars / 'jacoco-cli.jar', 'merge', *execfiles,
                    '--destfile', report / 'jacoco.exec'], check=True)
    subprocess.run([report_java, '-jar', jars / 'jacoco-cli.jar', 'report', report / 'jacoco.exec',
                    '--classfiles', tools / 'production', '--sourcefiles', root / 'src',
                    '--encoding', 'UTF-8', '--html', report / 'html', '--xml', report / 'jacoco.xml',
                    '--csv', report / 'jacoco.csv', '--name', 'OpenRTM-aist Java'], check=True)
    with (report / 'results.tsv').open('w', encoding='utf-8') as f:
        f.write('status\ttests\tfailures\tclass\n')
        for code, name in results:
            log = (logs / (name + '.txt')).read_text(encoding='utf-8', errors='replace')
            passed = re.search(r'OK \((\d+) tests?\)', log)
            failed = re.search(r'Tests run: (\d+),\s+Failures: (\d+)', log)
            status = 'timeout' if code == 124 else 'failed' if code else 'passed'
            count, failures = failed.groups() if failed else (passed[1], '0') if passed else ('', '')
            f.write(f'{status}\t{count}\t{failures}\t{name}\n')
    for counter in ET.parse(report / 'jacoco.xml').getroot().findall('counter'):
        covered, missed = int(counter.get('covered')), int(counter.get('missed'))
        print(counter.get('type'), covered, missed, f'{covered/(covered+missed):.2%}')

    return int(any(code for code, _ in results))


if __name__ == '__main__':
    sys.exit(main())
