#!/usr/bin/env python3
"""제한된 SSH 명령으로 CI에서 검증한 JAR만 전달받아 배포한다."""

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import signal
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen
import zipfile


RELEASE_ROOT = Path('/home/ubuntu/fairplay-releases')
SERVICE = 'fairplay-be.service'
MAX_JAR_BYTES = 256 * 1024 * 1024
READINESS_SECONDS = 180


def service(action):
    subprocess.run(['sudo', '-n', 'systemctl', action, SERVICE], check=True, timeout=100)


def migration_history():
    return subprocess.check_output([
        'sudo', '-n', '-u', 'postgres', 'psql', '-X', '-At', '-v', 'ON_ERROR_STOP=1',
        '-d', 'fairplay_db', '-c',
        'SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank',
    ], timeout=15)


def is_ready():
    try:
        with urlopen('http://127.0.0.1:8080/api/auth/csrf', timeout=3) as response:
            csrf = json.load(response)
        if not csrf.get('token') or csrf.get('headerName') != 'X-CSRF-TOKEN':
            return False
        try:
            with urlopen('http://127.0.0.1:8080/api/me', timeout=3):
                return False
        except HTTPError as failure:
            return failure.code == 401
    except (URLError, TimeoutError, ValueError):
        return False


def wait_until_ready():
    deadline = time.monotonic() + READINESS_SECONDS
    while time.monotonic() < deadline:
        active = subprocess.run(['systemctl', 'is-active', '--quiet', SERVICE]).returncode == 0
        if active and is_ready():
            return
        failed = subprocess.run(['systemctl', 'is-failed', '--quiet', SERVICE]).returncode == 0
        if failed:
            break
        time.sleep(2)
    raise RuntimeError('Service did not become ready; inspect the systemd journal')


def point_release(name, directory):
    temporary = RELEASE_ROOT / f'.{name}-{os.getpid()}'
    try:
        temporary.symlink_to(directory)
        temporary.replace(RELEASE_ROOT / name)
    finally:
        temporary.unlink(missing_ok=True)


def receive_release(commit, expected_digest):
    directory = RELEASE_ROOT / commit
    with tempfile.TemporaryDirectory(prefix='.incoming-', dir=RELEASE_ROOT) as temporary:
        jar = Path(temporary) / 'fairplay-be.jar'
        digest = hashlib.sha256()
        size = 0
        with jar.open('wb') as output:
            while chunk := sys.stdin.buffer.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_JAR_BYTES:
                    raise ValueError('Release exceeds the JAR size limit')
                digest.update(chunk)
                output.write(chunk)
        if size == 0 or digest.hexdigest() != expected_digest:
            raise ValueError('Release checksum does not match')
        with zipfile.ZipFile(jar) as archive:
            manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
            if 'Start-Class: com.fairplay.FairplayApplication' not in manifest:
                raise ValueError('Release is not a Fairplay executable JAR')
        if directory.exists():
            with (directory / 'fairplay-be.jar').open('rb') as stored:
                stored_digest = hashlib.file_digest(stored, 'sha256').hexdigest()
            if stored_digest != expected_digest:
                raise ValueError('The same commit already has a different release')
        else:
            (Path(temporary) / 'release.json').write_text(json.dumps({'commit': commit, 'sha256': expected_digest}))
            Path(temporary).replace(directory)
    return directory


def deploy(directory):
    previous = (RELEASE_ROOT / 'current').resolve(strict=True)
    if not previous.is_relative_to(RELEASE_ROOT) or not (previous / 'fairplay-be.jar').is_file():
        raise RuntimeError('Current release is not a valid rollback target')
    active = subprocess.run(['systemctl', 'is-active', '--quiet', SERVICE]).returncode == 0
    if previous == directory and active and is_ready():
        print('Release is already active and ready', flush=True)
        return
    history_before = migration_history()
    try:
        service('stop')
        point_release('current', directory)
        service('reset-failed')
        service('start')
        wait_until_ready()
        point_release('previous', previous)
        print(f'Deployed commit {directory.name}; readiness and authentication checks passed', flush=True)
    except BaseException:
        # 종료 신호로 시작된 복구가 같은 신호에 다시 중단되지 않도록 한다.
        for signum in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
            signal.signal(signum, signal.SIG_IGN)
        service('stop')
        point_release('current', previous)
        if migration_history() != history_before:
            raise RuntimeError('DB migration history changed; automatic JAR rollback stopped. Manual DB compatibility review is required')
        service('reset-failed')
        service('start')
        wait_until_ready()
        print('Previous release restored and ready', file=sys.stderr, flush=True)
        raise


def interrupted(signum, frame):
    raise RuntimeError(f'Deployment interrupted by signal {signum}')


def main():
    os.umask(0o077)
    command = shlex.split(os.environ.get('SSH_ORIGINAL_COMMAND', ''))
    if (len(command) != 3 or command[0] != 'deploy'
            or not re.fullmatch(r'[0-9a-f]{40}', command[1])
            or not re.fullmatch(r'[0-9a-f]{64}', command[2])):
        raise ValueError('Only deploy <commit SHA> <JAR SHA256> is allowed')
    for signum in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(signum, interrupted)
    with (RELEASE_ROOT / '.deploy.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        deploy(receive_release(command[1], command[2]))


if __name__ == '__main__':
    try:
        main()
    except Exception as failure:
        print(f'Deployment failed: {failure}', file=sys.stderr, flush=True)
        sys.exit(1)
