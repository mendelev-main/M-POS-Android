#!/usr/bin/env python3
"""Local API36 data check: interrupt isolated detached capture fixtures, never production or userdata clear."""
import argparse
import os
from pathlib import Path
import subprocess
import time
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default=str(Path(os.environ.get('ANDROID_HOME', str(Path.home() / 'Library/Android/sdk'))) / 'platform-tools/adb'))
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    adb = [args.adb, '-s', args.serial]
    runner = 'com.mendelev.mpos.debug.test/com.mendelev.mpos.MposTestRunner'
    for phase in ('detached', 'validating'):
        fixture = str(uuid.uuid4())
        def command(mode):
            return adb + ['shell', 'am', 'instrument', '-w', '-r', '-e', 'nativeCaptureMode', mode,
                          '-e', 'nativeCaptureFixture', fixture, '-e', 'nativeCapturePhase', phase, runner]
        seed_log = args.output / f'{phase}-seed.log'
        with seed_log.open('w') as out:
            seed = subprocess.Popen(command('seed'), stdout=out, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 30
                while 'NATIVE CAPTURE PHASE READY' not in seed_log.read_text():
                    if seed.poll() is not None or time.monotonic() > deadline:
                        raise RuntimeError(f'{phase}: fixture never reached checkpoint; inspect seed log')
                    time.sleep(.1)
                # The snapshot pin must remain durable while no source gate/Room lock is held.
                subprocess.run(adb + ['shell', 'am', 'force-stop', 'com.mendelev.mpos.debug'], check=True, timeout=10)
                seed.wait(timeout=10)  # Instrumentation interruption is intentional, not a passing test.
            finally:
                if seed.poll() is None:
                    subprocess.run(adb + ['shell', 'am', 'force-stop', 'com.mendelev.mpos.debug'], timeout=10)
                    seed.kill()
                    seed.wait()
        verify = subprocess.run(command('verify'), capture_output=True, text=True, timeout=30)
        (args.output / f'{phase}-verify.log').write_text(verify.stdout + verify.stderr)
        if verify.returncode != 0 or f'NATIVE CAPTURE VERIFY PASSED: {phase}' not in verify.stdout:
            raise RuntimeError(f'{phase}: verification failed; inspect verify log')
        print(f'NATIVE CAPTURE PROCESS CHECK PASSED: {phase}', flush=True)


if __name__ == '__main__':
    main()
