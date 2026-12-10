"""Turns the campaign's raw JSON into markdown tables. Usage: python analyze.py <campaign dir>"""
import json, os, re, sys, glob, csv, math
from collections import defaultdict
C = sys.argv[1]
def load(run, label):
    p = os.path.join(C, run, label + '.json')
    if not os.path.exists(p) or os.path.getsize(p) == 0: return None
    try: return json.load(open(p, encoding='utf-8'))
    except Exception: return None
def runs(prefix): return sorted(d for d in os.listdir(C) if d.startswith(prefix) and os.path.isdir(os.path.join(C, d)))
def f(x): return '—' if x is None else (f'{x:,.0f}' if abs(x) >= 100 else f'{x:,.1f}')
def contention_rows(label, sizes=None):
    out = []
    for run in runs('p3-1r') + runs('p4-1r') + runs('p5-1r') + runs('p4-3r') + runs('p5-3r'):
        d = load(run, label)
        if not d: out.append((run, None)); continue
        for r in d['results']:
            out.append((run, r))
    return out
def table_contention(label, title):
    print(f'\n#### {title}\n')
    print('| Run | Players | Correct | Buzz ack p50 / p95 / p99 ms | Winner p95 | Loser p95 | Propagation p50 / p95 ms | Judge ack p95 | Judgements/s |')
    print('|---|---|---|---|---|---|---|---|---|')
    for run, r in contention_rows(label):
        if r is None: print(f'| {run} | — | no result | | | | | | |'); continue
        b = r['buzzAckMs']; w = r['winningBuzzAckMs']; l = r['losingBuzzAckMs']; p = r['propagationMs']; j = r['hostAckMs'].get('judge', {})
        ok = 'yes' if r['correct'] else 'NO: ' + '; '.join(r['failedChecks'])[:80]
        if r['unexpectedErrors']: ok += f" ({r['unexpectedErrors']} errors {r['errorCodes']})"
        print(f"| {run} | {r.get('playersPerRoom')} | {ok} | {f(b['p50'])} / {f(b['p95'])} / {f(b['p99'])} | {f(w['p95'])} | {f(l['p95'])} | {f(p['p50'])} / {f(p['p95'])} | {f(j.get('p95'))} | {f(r['committedJudgementsPerSecond'])} |")
def table_payload():
    print('\n#### Message size and REST snapshot after N questions\n')
    print('| Run | Questions | Host socket bytes | Public socket bytes | Host REST bytes | REST snapshot p50 / p95 ms | Statements per snapshot | Rows per snapshot | DB ms per snapshot |')
    print('|---|---|---|---|---|---|---|---|---|')
    for run in runs('p3-1r') + runs('p4-1r') + runs('p5-1r'):
        d = load(run, 'payload')
        if not d: print(f'| {run} | no result | | | | | | | |'); continue
        for pt in d['results'][0]['points']:
            db = pt.get('database') or {}
            per = lambda k: (db.get(k) / 10) if db.get(k) is not None else None
            print(f"| {run} | {pt['questions']} | {pt['hostSocketBytes']:,} | {pt['publicSocketBytes']:,} | {pt['hostRestBytes']:,} | {f(pt['restSnapshotMs']['p50'])} / {f(pt['restSnapshotMs']['p95'])} | {f(per('statements'))} | {f(per('rows'))} | {f(per('executionMs'))} |")
def table_simple(label, title, extra=None):
    print(f'\n#### {title}\n')
    print('| Run | Workload | Correct | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 / p99 ms | Judgements/s | Other |')
    print('|---|---|---|---|---|---|---|')
    for run in runs('p3-1r') + runs('p4-1r') + runs('p5-1r') + runs('p4-3r') + runs('p5-3r') + runs('p4-sus') + runs('p5-sus'):
        d = load(run, label)
        if d is None:
            if os.path.exists(os.path.join(C, run, label + '.err')): print(f'| {run} | {label} | no result | | | | |')
            continue
        for r in d['results']:
            if 'buzzAckMs' not in r:
                print(f"| {run} | {r.get('workload')} | | | | | {json.dumps({k: v for k, v in r.items() if k != 'workload'})} |"); continue
            b = r['buzzAckMs']; p = r['propagationMs']
            ok = 'yes' if r.get('correct', True) else 'NO: ' + '; '.join(r['failedChecks'])[:120]
            other = ''
            if 'reportMs' in r: other = f"reports+downloads p50/p95 {f(r['reportMs']['p50'])} / {f(r['reportMs']['p95'])} ms (n={r['reportMs']['n']})"
            if 'sockets' in r: other = f"{r['sockets']} spectator sockets"
            print(f"| {run} | {r['workload']} | {ok} | {f(b['p50'])} / {f(b['p95'])} / {f(b['p99'])} | {f(p['p50'])} / {f(p['p95'])} / {f(p['p99'])} | {f(r['committedJudgementsPerSecond'])} | {other} |")
def table_sustained():
    print('\n#### Sustained play, per minute\n')
    for run in runs('p4-sus') + runs('p5-sus'):
        d = load(run, 'sustained')
        if not d: print(f'{run}: no result\n'); continue
        r = d['results'][0]
        print(f"**{run}**: correct {r['correct']} {r['failedChecks'][:3]}, {r['questions']} questions, {f(r['committedJudgementsPerSecond'])} judgements/s overall\n")
        print('| Minute | Buzz ack p50 / p95 / p99 ms | Propagation p50 / p95 ms | Judgements/s | Host message bytes |')
        print('|---|---|---|---|---|')
        for m in r.get('perMinute', []):
            b = m['buzzAckMs']; p = m.get('propagationMs') or {}
            print(f"| {m['minute']} | {f(b['p50'])} / {f(b['p95'])} / {f(b['p99'])} | {f(p.get('p50'))} / {f(p.get('p95'))} | {f(m['judgementsPerSecond'])} | {m.get('hostSocketBytes', 0):,} |")
        print()
def resources():
    print('\n#### Containers: peak memory and mean CPU per run\n')
    print('| Run | Server peak memory | Server mean CPU % | PostgreSQL peak memory | PostgreSQL mean CPU % |')
    print('|---|---|---|---|---|')
    def mem(s):
        v = s.split('/')[0].strip(); m = re.match(r'([\d.]+)([KMG]i?B)', v)
        if not m: return 0
        return float(m.group(1)) * {'KiB': 1/1024, 'MiB': 1, 'GiB': 1024, 'kB': 1/1000, 'MB': 1, 'GB': 1000}.get(m.group(2), 1)
    for run in sorted(os.listdir(C)):
        p = os.path.join(C, run, 'stats.csv')
        if not os.path.exists(p): continue
        srv_mem = defaultdict(float); cpu = defaultdict(list)
        for row in csv.reader(open(p, encoding='utf-8')):
            if len(row) < 4: continue
            _, name, c, m = row[:4]
            kind = 'server' if '-server-' in name else 'db' if '-db-' in name else None
            if not kind: continue
            srv_mem[name] = max(srv_mem[name], mem(m))
            try: cpu[name].append(float(c.rstrip('%')))
            except ValueError: pass
        s = [n for n in srv_mem if '-server-' in n]; d = [n for n in srv_mem if '-db-' in n]
        sm = ', '.join(f'{srv_mem[n]:.0f} MiB' for n in sorted(s)); sc = ', '.join(f'{sum(cpu[n])/len(cpu[n]):.0f}' for n in sorted(s) if cpu[n])
        dm = ', '.join(f'{srv_mem[n]:.0f} MiB' for n in d); dc = ', '.join(f'{sum(cpu[n])/len(cpu[n]):.0f}' for n in d if cpu[n])
        print(f'| {run} | {sm} | {sc} | {dm} | {dc} |')
def hist(path, name, labels=None):
    """Cumulative buckets of one histogram summed over series matching labels."""
    b = defaultdict(float); count = 0.0; total = 0.0
    if not os.path.exists(path): return None
    for line in open(path, encoding='utf-8'):
        if not line.startswith(name): continue
        m = re.match(r'(\w+)\{(.*)\} ([\d.eE+-]+|NaN)', line)
        if not m: continue
        metric, lab, v = m.groups(); v = float(v)
        ld = dict(re.findall(r'(\w+)="([^"]*)"', lab))
        if labels and any(ld.get(k) != val for k, val in labels.items()): continue
        if metric == name + '_bucket': b[ld['le']] += v
        elif metric == name + '_count': count += v
        elif metric == name + '_sum': total += v
    return b, count, total
def quantile(b, q):
    items = sorted(((math.inf if k == '+Inf' else float(k)), v) for k, v in b.items())
    if not items or items[-1][1] == 0: return None
    target = q * items[-1][1]; prev_le, prev_c = 0.0, 0.0
    for le, c in items:
        if c >= target:
            if le == math.inf: return prev_le
            return prev_le + (le - prev_le) * ((target - prev_c) / (c - prev_c) if c > prev_c else 0)
        prev_le, prev_c = le, c
def server_side():
    print('\n#### Server side, Phase 5 (Micrometer histograms; one workload = difference of the dumps before and after it)\n')
    print('| Run | Workload | Metric | Count | p50 ms | p95 ms | p99 ms | Mean ms |')
    print('|---|---|---|---|---|---|---|---|')
    order = ['warmup', 'classic', 'ranked', 'rebound', 'independent', 'payload', 'reports', 'idle', 'recovery', 'sustained']
    for run in runs('p5-'):
        md = os.path.join(C, run, 'metrics')
        if not os.path.isdir(md): continue
        replicas = sorted({re.sub(r'^[a-z]+-', '', os.path.basename(x))[:-4] for x in glob.glob(os.path.join(md, '*.txt'))})
        prev = None
        for label in order:
            files = [os.path.join(md, f'{label}-{r}.txt') for r in replicas]
            if not all(os.path.exists(x) for x in files): continue
            if label in ('classic', 'ranked', 'rebound', 'independent', 'sustained', 'idle', 'reports'):
                for name, labels, title in [('livelight_command_seconds', {'type': 'buzz'}, 'buzz command'), ('livelight_command_seconds', {'type': 'judge'}, 'judge command'),
                                            ('livelight_room_lock_wait_seconds', None, 'room lock wait'), ('livelight_command_transaction_seconds', None, 'command transaction'),
                                            ('livelight_snapshot_load_seconds', None, 'snapshot read'), ('livelight_broadcast_seconds', None, 'broadcast'),
                                            ('livelight_outbox_lag_seconds', None, 'commit to Redis')]:
                    cur = defaultdict(float); cc = 0; ct = 0
                    for x in files:
                        h = hist(x, name, labels)
                        if not h: continue
                        for k, v in h[0].items(): cur[k] += v
                        cc += h[1]; ct += h[2]
                    if prev and label in prev:
                        pass
                    base = prev_hist.get((name, str(labels)), (defaultdict(float), 0, 0)) if prev else (defaultdict(float), 0, 0)
                    d = {k: cur[k] - base[0].get(k, 0) for k in cur}; dc = cc - base[1]; dt = ct - base[2]
                    if dc > 0:
                        print(f"| {run} | {label} | {title} | {dc:,.0f} | {f(quantile(d, .5) * 1000)} | {f(quantile(d, .95) * 1000)} | {f(quantile(d, .99) * 1000)} | {f(dt / dc * 1000)} |")
            # Remember this dump as the base for the next workload.
            prev = label
            prev_hist.clear()
            for name, labels in [('livelight_command_seconds', {'type': 'buzz'}), ('livelight_command_seconds', {'type': 'judge'}), ('livelight_room_lock_wait_seconds', None),
                                 ('livelight_command_transaction_seconds', None), ('livelight_snapshot_load_seconds', None), ('livelight_broadcast_seconds', None), ('livelight_outbox_lag_seconds', None)]:
                cur = defaultdict(float); cc = 0; ct = 0
                for x in files:
                    h = hist(x, name, labels)
                    if not h: continue
                    for k, v in h[0].items(): cur[k] += v
                    cc += h[1]; ct += h[2]
                prev_hist[(name, str(labels))] = (cur, cc, ct)
prev_hist = {}
section = sys.argv[2] if len(sys.argv) > 2 else 'all'
if section in ('all', 'contention'):
    table_contention('classic', 'Classic: one room, everyone presses every question')
    table_contention('ranked', 'Ranked')
    table_contention('rebound', 'Rebound: the first answer is wrong, the question reopens')
if section in ('all', 'payload'): table_payload()
if section in ('all', 'other'):
    table_simple('independent', 'Six independent rooms of ten')
    table_simple('reports', 'A 50-player room alone, then while reports and downloads run')
    table_simple('idle', 'Spectator sockets while each room plays')
    table_simple('recovery', 'Replica loss')
if section in ('all', 'sustained'): table_sustained()
if section in ('all', 'resources'): resources()
if section in ('all', 'server'): server_side()
