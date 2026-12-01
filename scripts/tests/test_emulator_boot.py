import importlib.util
from pathlib import Path
import unittest

spec=importlib.util.spec_from_file_location('ci_emulator',Path(__file__).resolve().parents[1]/'ci/emulator.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)

class BootReadinessTests(unittest.TestCase):
    def test_boot_completed_without_focus_does_not_admit_tests_or_send_keys(self):
        events=[];ticks=[0]
        def call(*args):
            events.append(args)
            if args[-1]=='sys.boot_completed':return '1'
            return 'mCurrentFocus=null\nmFocusedApp=ActivityRecord{launcher}'
        def sleep(seconds):ticks[0]+=seconds
        with self.assertRaises(TimeoutError):module.wait_ready(call,lambda:ticks[0],sleep,timeout=5)
        self.assertFalse(any('input' in e for e in events))
    def test_focus_must_be_stable_before_tests_can_start(self):
        ticks=[0];focus=iter(['mCurrentFocus=null','mCurrentFocus=Window{a launcher}','mCurrentFocus=null','mCurrentFocus=Window{b launcher}','mCurrentFocus=Window{b launcher}']);events=[]
        def call(*args):
            events.append(args)
            return '1' if args[-1]=='sys.boot_completed' else next(focus) if args[-1]=='window' else ''
        def sleep(seconds):ticks[0]+=seconds
        module.wait_ready(call,lambda:ticks[0],sleep,timeout=30)
        self.assertEqual(8,ticks[0]);self.assertFalse(any('input' in e for e in events))
    def test_final_readiness_waits_after_settings_changes(self):
        from unittest.mock import patch
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            with patch.object(module, 'wait_ready') as wait, patch.object(module, 'adb', return_value='ready') as adb:
                module.assert_ready(Path(tmp))
            wait.assert_called_once()
            self.assertEqual(60, wait.call_args.kwargs['timeout'])
            adb.assert_called_once_with('logcat', '-d', '-v', 'brief')

    def test_boot_anr_is_never_dismissed_or_ignored(self):
        for package in ['systemui','launcher3']:
            with self.assertRaises(RuntimeError):module.assert_clean_boot('E/ActivityManager: ANR in com.android.'+package+' (app)')
        module.assert_clean_boot('I/ActivityManager: focused launcher ready')
    def test_launcher_refuses_non_ci_machine(self):
        from unittest.mock import patch
        with patch.dict('os.environ',{},clear=True):
            with self.assertRaises(RuntimeError):module.ci_only()

    def test_start_uses_one_explicit_job_temp_path_for_sdk_and_emulator(self):
        from unittest.mock import patch,Mock
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            manager=Path(tmp)/'sdk/cmdline-tools/latest/bin/avdmanager'
            (Path(tmp)/'mpos-ci-avd/mpos-ci-api36.avd').mkdir(parents=True)
            process=Mock();process.pid=123;process.poll.return_value=None
            with patch.dict('os.environ',{'RUNNER_TEMP':tmp,'ANDROID_HOME':str(Path(tmp)/'sdk'),'ANDROID_AVD_HOME':'/legacy/path','ANDROID_USER_HOME':'/different/sdk-home'}):
                with patch.object(module.subprocess,'run') as run,patch.object(module.subprocess,'Popen',return_value=process),patch.object(module,'wait_ready'),patch.object(module,'assert_ready',side_effect=[module.BootFailure('SystemUI ANR'),None]),patch.object(module,'adb',return_value='boot diagnostics'),patch.object(module.importlib.util,'module_from_spec') as load,patch.object(module,'REPORTS',Path(tmp)/'reports'):
                    load.return_value=Mock()
                    # The real loader would execute configure-emulator.py against a dummy module;
                    # use the real configure module, but stub only its file mutation.
                    fake=Mock();fake.configure=Mock()
                    loader=Mock();loader.loader.exec_module=Mock()
                    with patch.object(module.importlib.util,'spec_from_file_location',return_value=loader):
                        load.return_value=fake
                        module.start()
                    command=run.call_args.args[0]
                    self.assertEqual(str(Path(tmp)/'mpos-ci-avd/mpos-ci-api36.avd'),command[command.index('--path')+1])
                    launch=module.subprocess.Popen.call_args.args[0]
                    self.assertEqual('swiftshader',launch[launch.index('-gpu')+1])
                    self.assertEqual('-Vulkan',launch[launch.index('-feature')+1])
                    self.assertIn('-no-snapshot',launch)
                    values=dict(line.split('=',1) for line in (Path(tmp)/'mpos-ci-avd/mpos-ci-api36.avd/config.ini').read_text().splitlines() if '=' in line)
                    self.assertGreaterEqual(int(values['hw.cpu.ncore']),1)
                    self.assertLessEqual(int(values['hw.cpu.ncore']),2)
                    self.assertEqual(2,module.wait_ready.call_count)
                    self.assertEqual(2,module.assert_ready.call_count)
                    first_launch, retry_launch = [call.args[0] for call in module.subprocess.Popen.call_args_list]
                    self.assertNotIn('-wipe-data',first_launch)
                    self.assertIn('-wipe-data',retry_launch)
                    process.terminate.assert_called_once()
                    process.wait.assert_called_once_with(timeout=15)
                    self.assertEqual('boot diagnostics',(Path(tmp)/'reports/boot-attempt-1/logcat.txt').read_text())
                    import os
                    self.assertEqual(str(Path(tmp)/'mpos-ci-avd'),os.environ['ANDROID_AVD_HOME'])
