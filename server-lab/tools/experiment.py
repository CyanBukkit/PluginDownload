"""Executable SYNTHETIC domain experiment, NOT live Minecraft/client validation.
Fixed budget=20 whole sessions. No server truth files are read by this program.
Observables omit scheduler/task implementation and monotonic wall time; logical tick
is a synthetic replay input, never asserted to equal captured client timing.
"""
from pathlib import Path
import argparse
import json
import random

ROOT = Path(__file__).resolve().parents[1]
COOLDOWN = 100

class SyntheticFixture:
    def __init__(self, variant='A'):
        self.variant = variant
        self.tick = 0
        self.allowed = True
        self.claimed = False
        self.ready = 0
        self.menu = False
        self.rewards = 0
        self.truth = []
    def act(self, action):
        verb = action['action']
        output = []
        if verb == 'reset':
            self.allowed, self.claimed, self.ready, self.menu, self.rewards = True, False, 0, False, 0
            output = ['LAB_RESET', 'inventory:compass@0,stone@1']
        elif verb == 'role':
            self.allowed = action['allowed']; output = ['LAB_ROLE ' + ('allowed' if self.allowed else 'denied')]
        elif verb == 'wait': self.tick += action['ticks']
        elif verb == 'use':
            if action.get('hand', 'main') == 'main' and action.get('item', 'compass') == 'compass':
                if not self.allowed: output = ['LAB_DENIED']
                else: self.menu = True; output = ['menu:Lab Rewards:27', 'slot:13:diamond:1']
        elif verb == 'click' and self.menu and action.get('slot', 13) == 13 and action.get('button', 'left') == 'left':
            if not self.allowed: output = ['LAB_DENIED']
            elif self.claimed and self.variant != 'C': output = ['LAB_ALREADY_CLAIMED']
            elif self.tick < self.ready: output = ['LAB_COOLDOWN']
            else:
                self.claimed = True; self.ready = self.tick + COOLDOWN; self.rewards += 1
                output = ['inventory_delta:diamond:+1', 'LAB_REWARD']
        elif verb in ('close', 'reconnect'): self.menu = False
        self.truth.append({'tick': self.tick, 'branch': verb, 'variant': self.variant,
                           'scheduled_structure': 'same_tick_queue_plus_audit' if self.variant == 'B' else 'direct',
                           'claimed': self.claimed, 'next_claim_tick': self.ready})
        return {'logical_tick': self.tick, 'observable': output}

class DeclaredModel:
    """Independent minimal model candidate, not target source recovery."""
    def __init__(self, repeat=False, gated=True):
        self.now, self.allowed, self.spent, self.deadline, self.opened = 0, True, False, 0, False
        self.repeat, self.gated = repeat, gated
    def act(self, action):
        verb = action['action']; response = []
        if verb == 'reset':
            self.allowed, self.spent, self.deadline, self.opened = True, False, 0, False
            response = ['LAB_RESET', 'inventory:compass@0,stone@1']
        elif verb == 'role':
            self.allowed = action['allowed']; response = ['LAB_ROLE ' + ('allowed' if self.allowed else 'denied')]
        elif verb == 'wait': self.now += action['ticks']
        elif verb == 'use' and action.get('item', 'compass') == 'compass' and action.get('hand', 'main') == 'main':
            if self.gated and not self.allowed: response = ['LAB_DENIED']
            else: self.opened = True; response = ['menu:Lab Rewards:27', 'slot:13:diamond:1']
        elif verb == 'click' and self.opened and action.get('slot', 13) == 13 and action.get('button', 'left') == 'left':
            if self.gated and not self.allowed: response = ['LAB_DENIED']
            elif self.spent and not self.repeat: response = ['LAB_ALREADY_CLAIMED']
            elif self.now < self.deadline: response = ['LAB_COOLDOWN']
            else:
                self.spent = True; self.deadline = self.now + 100; response = ['inventory_delta:diamond:+1', 'LAB_REWARD']
        elif verb in ('close', 'reconnect'): self.opened = False
        return {'logical_tick': self.now, 'observable': response}

class NaiveBaseline(DeclaredModel):
    """Menu template only: ignores permission, single-claim state, and cooldown."""
    def act(self, action):
        self.allowed = True; self.spent = False; self.deadline = 0
        return super().act(action)

def schedule(seed):
    rng = random.Random(seed); sessions = []
    for number in range(20):
        # Whole trials, no random row split: all reset/action/outcome rows stay together.
        actions = [{'action': 'reset'}, {'action': 'use', 'item': 'stone'},
                   {'action': 'use', 'hand': 'offhand'}, {'action': 'use'},
                   {'action': 'click', 'slot': 12}, {'action': 'click', 'button': 'right'},
                   {'action': 'click'}, {'action': 'click'}, {'action': 'wait', 'ticks': 99},
                   {'action': 'click'}, {'action': 'wait', 'ticks': 1}, {'action': 'click'},
                   {'action': 'close'}, {'action': 'use'}, {'action': 'click'},
                   {'action': 'reconnect'}, {'action': 'use'}, {'action': 'click'},
                   {'action': 'role', 'allowed': False}, {'action': 'use'}, {'action': 'click'},
                   {'action': 'role', 'allowed': True}, {'action': 'wait', 'ticks': rng.randrange(100, 251)},
                   {'action': 'use'}, {'action': 'click'}]
        # Negative/cooldown boundary probes are fixed; extra timings are seeded variation.
        if number % 3 == 0:
            actions.extend([{'action': 'reset'}, {'action': 'role', 'allowed': False}, {'action': 'use'},
                            {'action': 'role', 'allowed': True}, {'action': 'use'}, {'action': 'click'}])
        sessions.append({'session': f'synthetic-{number:02}', 'split': 'train' if number < 14 else 'heldout', 'actions': actions})
    return sessions

def collect_live(result_path, output):
    """Collect actual client traces without reading isolated server truth or selecting on outcomes."""
    import hashlib
    import shutil
    result = json.loads(result_path.read_text(encoding='utf-8'))
    if result.get('scope') != 'real_fabric_client_loopback_spigot_1.21.11':
        raise ValueError('Expected actual live driver result, never synthetic observations')
    output.mkdir(parents=True, exist_ok=True)
    rows = []
    for case in result['cases']:
        split = 'train' if case['variant'] in ('A', 'B') else 'test'
        target = output / split
        target.mkdir(exist_ok=True)
        for value in case.get('traces', [case['trace']]):
            source = Path(value)
            data = source.read_bytes()
            records = [json.loads(line) for line in data.decode('utf-8').splitlines() if line.strip()]
            if records[0]['kind'] != 'session_start' or records[-1]['kind'] != 'session_end':
                raise ValueError('Incomplete live session: ' + source.name)
            destination = target / source.name
            shutil.copy2(source, destination)
            rows.append({'case': case['case'], 'variant': case['variant'], 'split': split,
                         'trace': str(destination), 'sha256': hashlib.sha256(data).hexdigest(),
                         'dropped': records[-1].get('dropped'), 'records': len(records)})
    manifest = {'scope': 'ACTUAL_CLIENT_TRACES_NOT_SYNTHETIC',
                'split_policy': 'A+B client sessions train; C or other variants held out; no packet-row split',
                'inputs': 'client traces only; server truth, plugin implementation, driver assertions excluded',
                'sessions': rows,
                'limits': 'One live trial per scenario in this run; reference implementation is not learned source recovery.'}
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print(json.dumps({'sessions': len(rows), 'train': sum(r['split'] == 'train' for r in rows),
                      'test': sum(r['split'] == 'test' for r in rows)}, indent=2))


def replay(factory, actions):
    machine = factory(); return [machine.act(action) for action in actions]

def mismatch(expected, actual):
    return sum(left != right for left, right in zip(expected, actual)) + abs(len(expected) - len(actual))

def run(seed=20261202):
    sessions = schedule(seed)
    variants = {variant: {session['session']: replay(lambda v=variant: SyntheticFixture(v), session['actions']) for session in sessions} for variant in 'ABC'}
    candidates = {'once_permission': lambda: DeclaredModel(False, True), 'repeat_permission': lambda: DeclaredModel(True, True),
                  'once_no_permission': lambda: DeclaredModel(False, False)}
    fit = {name: sum(mismatch(variants['A'][s['session']], replay(factory, s['actions'])) for s in sessions if s['split'] == 'train') for name, factory in candidates.items()}
    selected = min(fit, key=lambda name: (fit[name], name))
    evaluations = {}
    for variant in 'ABC':
        held = [s for s in sessions if s['split'] == 'heldout']; errors = 0; exact = 0; baseline_errors = 0; first = None
        for session in held:
            reference = variants[variant][session['session']]; prediction = replay(candidates[selected], session['actions'])
            count = mismatch(reference, prediction); errors += count; exact += count == 0
            baseline_errors += mismatch(reference, replay(NaiveBaseline, session['actions']))
            if count and first is None:
                index = next(i for i, (left, right) in enumerate(zip(reference, prediction)) if left != right)
                first = {'session': session['session'], 'action_index': index, 'action': session['actions'][index], 'target': reference[index], 'prediction': prediction[index],
                         'causal_prefix': session['actions'][:index + 1]}
        evaluations[variant] = {'heldout_sessions': len(held), 'session_exact_matches': exact, 'observable_step_mismatches': errors,
                                'naive_baseline_step_mismatches': baseline_errors, 'first_counterexample': first}
    return {'schema': 'lab.synthetic.experiment.v1', 'evidence': 'SYNTHETIC_ONLY_NOT_LIVE_SERVER_OR_CLIENT', 'seed': seed,
            'budget_trials': 20, 'train_sessions': 14, 'heldout_sessions': 6, 'whole_session_split': True,
            'domain': 'declared fixture probes only; no source-identifiability claim',
            'observable_projection': ['menu title/size', 'reward slot/item', 'reward delta', 'LAB messages', 'synthetic logical tick'],
            'excluded_from_inputs': ['server truth JSONL', 'task scheduling', 'handler source', 'wall-clock nanos', 'packet transport'],
            'selected_model': selected, 'training_errors': fit,
            'AB_observable_equivalent_in_this_probe_domain': all(variants['A'][s['session']] == variants['B'][s['session']] for s in sessions),
            'AB_instrumented_structure_deliberately_different': True, 'heldout': evaluations,
            'live_e2e_verified': False, 'limitations': ['Synthetic fixture execution is not evidence of Minecraft networking equivalence.',
                'A/B invariant is limited to declared actions; Bukkit events, inventory sync, scheduling TPS and reconnect require live tests.',
                'Cold restart uses remaining server ticks, not offline wall time.', 'First claim is immediate; cooldown is identifiable only on repeat-allowed C.']}, sessions, variants

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__); parser.add_argument('--out', type=Path, default=ROOT / 'synthetic-results')
    parser.add_argument('--live-result', type=Path, help='Separate actual client trace collection mode; does not run synthetic experiment.')
    args = parser.parse_args()
    if args.live_result:
        collect_live(args.live_result, args.out)
        raise SystemExit(0)
    result, sessions, variants = run(); args.out.mkdir(parents=True, exist_ok=True)
    (args.out / 'summary.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    (args.out / 'sessions.json').write_text(json.dumps(sessions, indent=2), encoding='utf-8')
    with (args.out / 'synthetic-observations.jsonl').open('w', encoding='utf-8') as file:
        for variant in 'ABC':
            for session in sessions:
                for index, observation in enumerate(variants[variant][session['session']]):
                    file.write(json.dumps({'origin': 'synthetic_only', 'variant': variant, 'session': session['session'], 'split': session['split'],
                                           'action_index': index, 'action': session['actions'][index], **observation}) + '\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))
