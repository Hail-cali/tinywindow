"""Generate README figures from the fork medians. Requires matplotlib."""
import csv
from pathlib import Path
from statistics import median

import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

root = Path(__file__).parent / 'results'
with (root / 'm4.csv').open() as source:
    rows = list(csv.DictReader(source))


def samples(workload, variant, metric):
    values = []
    for fork in range(1, 6):
        runs = [r for r in rows if r['workload'] == workload and r['variant'] == variant
                and int(r['fork']) == fork and int(r['round']) >= 0]
        assert sorted(int(r['round']) for r in runs) == list(range(5))
        values.append(median(int(r[metric]) for r in runs) / 1000)
    return values


def plot(name, title, groups, variants, legend):
    height = 3.1 if len(groups) == 1 else 5.8
    fig, axes = plt.subplots(1, 2, figsize=(12, height))
    fig.subplots_adjust(left=.16, right=.97, top=1-.99/height, bottom=.54/height, wspace=.24)
    fig.text(.025, 1-.31/height, title, fontsize=16, weight='bold', color='#172e44')
    colors = ['#007b71', '#5368ad']
    for ax, metric, label in zip(axes, ['ops_s', 'p99_ns'],
                                ['Throughput · k decisions/s  ↑', 'p99 latency · µs  ↓']):
        data = [[samples(w, v, metric) for v in variants] for w, _ in groups]
        maximum = max(max(x) for pair in data for x in pair)
        for i, pair in enumerate(data):
            for j, values in enumerate(pair):
                y = -i + (.185 if j == 0 else -.185)
                x = median(values)
                ax.barh(y, x, height=.29, color=colors[j], label=legend[j] if i == 0 else None)
                ax.errorbar(x, y, xerr=[[x-min(values)], [max(values)-x]], fmt='none',
                            capsize=4, color='#142638', lw=1.4)
                value = f'{x:,.1f}' if metric == 'ops_s' else f'{x:.2f}'
                ax.text(max(values)+maximum*.03, y, value, fontsize=11, va='center', color='#142638')
        ax.set(xlim=(0, maximum*1.32), ylim=(-len(groups)+.52, .48))
        ax.set_title(label, loc='left', fontsize=13, color='#172e44')
        ax.set_yticks([-i for i in range(len(groups))], [s for _, s in groups] if ax == axes[0] else [])
        ax.tick_params(length=0, labelcolor='#344960', pad=7)
        ax.set_axisbelow(True)
        ax.grid(axis='x', color='#e0e7ed')
        ax.spines[:].set_visible(False)
    fig.legend(*axes[0].get_legend_handles_labels(), loc='lower left', bbox_to_anchor=(.016, -.005),
               ncol=2, frameon=False, fontsize=10)
    fig.text(.97, .13/height, 'Median of 5 JVM forks  ·  Whiskers show min–max', ha='right',
             color='#344960', fontsize=10)
    fig.savefig(root / (name + '.png'), dpi=160, facecolor='white')


plot('admission', 'Frequency cap  /  4,096 keys, four requests per key',
     [('replay', 'One caller')], ['tinywindow', 'redis'], ['tinywindow · JNI', 'Redis · loopback Lua'])
plot('dispatch', 'Coroutine admission  /  8 concurrent callers',
     [('loop-hot', 'Single thread\n1 key'), ('loop-spread', 'Single thread\n1,024 keys'),
      ('pool-hot', 'Default pool\n1 key'), ('pool-spread', 'Default pool\n1,024 keys')],
     ['current', 'moved'], ['Lock before dispatch', 'Dispatch before lock'])

with (root / 'capacity.csv').open() as source:
    capacity = list(csv.DictReader(source))
sizes = sorted({int(r['keys']) for r in capacity})
assert {int(r['counter_bytes']) for r in capacity} == {7091280}
fig, ax = plt.subplots(figsize=(12, 3.25))
fig.subplots_adjust(left=.085, right=.96, top=.77, bottom=.24)
fig.text(.025, .87, 'False rejections  /  10,000 planned keys, 6.76 MiB of counters',
         fontsize=16, weight='bold', color='#172e44')
for i, size in enumerate(sizes):
    rates = [100*int(r['false_rejections'])/int(r['eligible'])
             for r in capacity if int(r['keys']) == size]
    assert len(rates) == 5
    mid = median(rates)
    color = '#007b71' if size <= 10000 else '#b45224'
    ax.bar(i, mid, width=.53, color=color)
    ax.errorbar(i, mid, yerr=[[mid-min(rates)], [max(rates)-mid]], fmt='none',
                color='#142638', capsize=5)
    ax.text(i, max(rates)+1, f'{mid:.3f}%', ha='center', fontsize=11, color='#142638')
ax.set_xticks(range(len(sizes)), [f'{n:,} keys' for n in sizes])
ax.set_yticks([0, 10, 20], ['0%', '10%', '20%'])
ax.set_ylim(0, 29)
ax.tick_params(length=0, labelcolor='#344960', pad=7)
ax.set_axisbelow(True)
ax.grid(axis='y', color='#e0e7ed')
ax.spines[:].set_visible(False)
fig.text(.96, .04, 'Share of eligible requests denied  ·  Median and range across 5 key sets',
         ha='right', color='#344960', fontsize=10)
fig.savefig(root / 'capacity.png', dpi=160, facecolor='white')
