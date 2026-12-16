import csv
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from PIL import Image
spec = importlib.util.spec_from_file_location('controls', Path(__file__).with_name('analyze-observer-control.py'))
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)


def write(path, data, sep):
    with path.open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=data[0], delimiter=sep)
        writer.writeheader(); writer.writerows(data)


class ControlTest(unittest.TestCase):
    def test_focus_loss_during_next_slot_preserves_the_full_undispatched_tail(self):
        for control in ('stage-focus', 'editor-focus'):
            reason = control.split('-')[0] + '_focus_lost'
            cell = [dict(input=i, keyDispatch=i+1 if i <= 10 else 0,
                         accepted=i+2 if i <= 10 else 0,
                         outcome='ok' if i <= 10 else 'aborted_' + reason) for i in range(100)]
            abort = dict(reason=reason, atNs='100')
            self.assertEqual(controls.focus_failures(control, cell, abort), [])
            cell[11]['outcome'] = 'focus_lost'
            self.assertEqual(controls.focus_failures(control, cell, abort), [])
            cell[12]['keyDispatch'] = 101
            self.assertTrue(controls.focus_failures(control, cell, abort))
            cell[12]['keyDispatch'] = 0
            cell[12]['accepted'] = 102
            self.assertTrue(controls.focus_failures(control, cell, abort))
            cell[12]['accepted'] = 0
            cell[12]['outcome'] = 'focus_lost'
            self.assertTrue(controls.focus_failures(control, cell, abort))
            cell[12]['outcome'] = 'aborted_' + reason
            cell[10]['outcome'] = 'focus_lost'
            self.assertTrue(controls.focus_failures(control, cell, abort))
            cell[10]['outcome'] = 'ok'
            self.assertTrue(controls.focus_failures(control, cell, dict(reason='harness_error', atNs='100')))
            self.assertTrue(controls.focus_failures(control, cell, dict(reason=reason, atNs='5')))

    def test_pre_action_failure_reports_incomplete_without_fabricating_slots(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root/'process.json').write_text(json.dumps(dict(control='positive',returncode=1)))
            result = controls.analyze(root)
            self.assertFalse(result['passed'])
            self.assertEqual(result['slots'],0)
            self.assertEqual(result['plannedSlots'],100)
            self.assertIn('setup/incomplete',result['failures'][0])

    def test_control_rejects_bad_baseline_and_sleep_hidden_in_native_duration(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            scratch = root / 'sessions/observer/pbs'
            scratch.mkdir(parents=True)
            (root / 'process.json').write_text(json.dumps(dict(control='delay', returncode=0)))
            for name in ('abort.txt', 'observer-freeze.txt', 'host.txt'):
                (scratch / name).write_text('fixture')
            (scratch/'edit-bank-100').mkdir()
            (scratch/'control-frames').mkdir()
            Image.new('RGB',(1,1),(255,255,255)).save(scratch/'edit-bank-100/positive-0.png')
            Image.new('RGB',(1,1),(0,0,0)).save(scratch/'edit-bank-100/negative-0.png')
            cell, captures, schedule, baselines = [], [], [], []
            for i in range(100):
                slot = 1_000_000_000+i*100_000_000
                delay = 200_000_000 if i % 20 == 10 else 0
                cell.append(dict(input=i, actionId=str(i), scheduled=slot, keyDispatch=slot+2,
                                 accepted=slot+3, ack=slot+4, ackOutcome='exact', paint=slot+21_000_000+delay,
                                 negativeStart=slot, attempts=3, correctness='ok', outcome='ok'))
                Image.new('RGB',(1,1),(0,0,0)).save(scratch/'control-frames'/('baseline-%03d.png'%i))
                baselines.append(dict(actionId=str(i), start=slot, end=slot+1, matched='false'))
                for n in (1, 2, 3):
                    start = slot+n*20_000_000+delay
                    schedule.append(dict(actionId=str(i), attempt=n, deadline=slot+n*20_000_000,
                                         queued=start, nativeStart=start, nativeEnd=start+1_000_000,
                                         injectedStart=slot+20_000_000 if n==1 and delay else 0,
                                         injectedEnd=slot+20_000_000+delay if n==1 and delay else 0, outcome='observed'))
                    Image.new('RGB',(1,1),(255,255,255)).save(scratch/'control-frames'/('frame-%03d-%d.png'%(i,n)))
                    captures.append(dict(actionId=str(i), attempt=n, start=start, end=start+1_000_000, matched='true',contrast=765,positiveDistance=0,negativeDistance=765))
            def save():
                write(root/'cell.csv',cell,',')
                write(scratch/'captures.tsv',captures,'\t')
                write(scratch/'attempt-schedule.tsv',schedule,'\t')
                write(scratch/'control-baseline.tsv',baselines,'\t')
            save()
            self.assertTrue(controls.analyze(root)['passed'])
            baselines[0]['matched']='true'
            save()
            self.assertFalse(controls.analyze(root)['passed'])
            baselines[0]['matched']='false'
            schedule[30]['nativeStart'] -= 200_000_000
            save()
            self.assertFalse(controls.analyze(root)['passed'])
            # A separate qualification audit must not turn a fixed-window censor into paint.
            schedule[30]['nativeStart'] += 200_000_000
            cell[0].update(paint=0,negativeStart=cell[0]['scheduled']+60_000_000,outcome='visual_censored')
            for frame in captures[:3]:
                frame.update(matched='false',positiveDistance=765,negativeDistance=0)
                Image.new('RGB',(1,1),(0,0,0)).save(scratch/'control-frames'/('frame-000-%s.png'%frame['attempt']))
            save()
            audit_start=cell[0]['scheduled']+80_000_000
            write(scratch/'positive-audit.tsv',[dict(actionId='0',attempt=1,deadline=audit_start-1,
                queued=audit_start-1,start=audit_start,end=audit_start+1,
                positiveDistance=0,negativeDistance=765,contrast=765,matched='true')],'\t')
            Image.new('RGB',(1,1),(255,255,255)).save(scratch/'control-frames/audit-000-1.png')
            result=controls.analyze(root)
            self.assertTrue(result['passed'])
            self.assertEqual(result['outcomes']['visual_censored'],1)
            self.assertEqual(controls.rows(root/'cell.csv',',')[0]['paint'],'0')
            (scratch/'positive-audit.tsv').unlink()
            self.assertFalse(controls.analyze(root)['passed'])


if __name__ == '__main__':
    unittest.main()
