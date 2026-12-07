"""Publish Kafka group membership after the application release has passed its health checks."""
import json
import math
from subprocess import TimeoutExpired
import time

from deploy.nomad.render import ROOT, environment

SCRAPE = '{__name__=~"up|kafka_brokers|kafka_consumergroup_members",job="infrastructure",service="kafka"}[2m]'


def observe_groups(series, since):
    samples = {row['metric']['__name__']: row['values'] for row in series
               if row['metric']['__name__'] in ('up', 'kafka_brokers')}
    scrapes = [t for t, _ in samples.get('up', []) if t >= since][-3:]
    if len(scrapes) != 3:
        return None
    for name in ('up', 'kafka_brokers'):
        healthy = {t for t, value in samples.get(name, []) if float(value) >= 1}
        if not healthy.issuperset(scrapes):
            return None

    observed = {}
    for row in series:
        if row['metric']['__name__'] != 'kafka_consumergroup_members':
            continue
        values = [float(value) for t, value in row['values'] if t in scrapes]
        if any(value > 0 for value in values):
            observed[row['metric']['consumergroup']] = True
        elif len(values) == len(scrapes) and all(value == 0 for value in values):
            observed[row['metric']['consumergroup']] = False
    return observed or None


def group_version(group):
    name, separator, version = group.rpartition('.v')
    return (name, int(version)) if separator and version.isdecimal() else (group, 0)


def member_assignments(platform, groups):
    if not groups:
        return {}
    broker = platform.active_allocation('cowork-kafka')
    args = ['/usr/bin/env', 'KAFKA_HEAP_OPTS=-Xms32m -Xmx128m', '/opt/kafka/bin/kafka-consumer-groups.sh',
            '--bootstrap-server', '127.0.0.1:9092', '--describe', '--offsets', '--timeout', '10000']
    for group in sorted(groups):
        args.extend(['--group', group])
    assignments = {}
    for line in platform.alloc_exec(broker['ID'], 'broker', args).splitlines():
        fields = line.split()
        if len(fields) != 9:
            continue
        group, topic, partition, _, _, _, consumer_id, _, _ = fields
        if group in groups and partition.isdecimal() and consumer_id != '-':
            assignments.setdefault(group, set()).add((topic, partition))
    return assignments


def release_inventory(revisions, previous, observed, offsets, policy, assignments):
    inventory = {}
    for owner, revision in revisions.items():
        groups = {group: used for group, used in observed.items()
                  if group == owner or group.startswith((owner + '.', owner + '-'))}
        known = previous.get(owner, {})
        baselines = known.get('idle_offsets', {}).copy()
        if known.get('revision') == revision:
            groups.update({group: True for group, used in known['groups'].items() if used})
        for group in groups:
            if group in baselines and group in offsets and offsets[group] != baselines[group]:
                groups[group] = True
        active = [group for group, used in groups.items() if used]
        readable = set(policy[owner]['topics']) | set(policy[owner].get('readOnlyTopics', []))
        for group in groups.copy():
            if groups[group]:
                baselines.pop(group, None)
                continue
            family, version = group_version(group)
            covered = set()
            for candidate in active:
                other_family, other_version = group_version(candidate)
                if other_family == family and other_version > version:
                    covered.update(assignments.get(candidate, ()))
            previous_offsets = offsets.get(group, {})
            required = {(topic, partition) for topic, partitions in previous_offsets.items()
                        if topic in readable for partition in partitions}
            if not previous_offsets or not covered.issuperset(required):
                del groups[group]
            else:
                baselines[group] = offsets[group]
        inventory[owner] = {'revision': revision, 'groups': groups, 'idle_offsets': baselines}
    return inventory


def label_value(value):
    return value.replace('\\', '\\\\').replace('"', '\\"').replace('\n', '\\n')


def metrics(inventory):
    lines = ['# HELP cowork_kafka_release_consumer_group Group used by the verified release (1) or retired (0).',
             '# TYPE cowork_kafka_release_consumer_group gauge']
    snapshots = ['# HELP cowork_kafka_release_idle_snapshot_timestamp_seconds Start of the verified idle group observation.',
                 '# TYPE cowork_kafka_release_idle_snapshot_timestamp_seconds gauge']
    idle_offsets = ['# HELP cowork_kafka_release_idle_offset Last committed partition offset of a retired group.',
                    '# TYPE cowork_kafka_release_idle_offset gauge']
    for _, entry in sorted(inventory.items()):
        for group, used in sorted(entry['groups'].items()):
            lines.append(f'cowork_kafka_release_consumer_group{{consumergroup="{label_value(group)}"}} {int(used)}')
            if used:
                continue
            snapshots.append(f'cowork_kafka_release_idle_snapshot_timestamp_seconds{{consumergroup="{label_value(group)}"}} '
                             f'{entry["sampled_at"]}')
            for topic, partitions in sorted(entry['idle_offsets'][group].items()):
                for partition, value in sorted(partitions.items()):
                    labels = (f'consumergroup="{label_value(group)}",topic="{label_value(topic)}",'
                              f'partition="{label_value(partition)}"')
                    idle_offsets.append(f'cowork_kafka_release_idle_offset{{{labels}}} {value}')
    return '\n'.join(lines + snapshots + idle_offsets) + '\n'


def collect_inventory(platform, revisions, previous, principals):
    allocation = platform.active_allocation('cowork-monitoring')

    def query(expr):
        output = platform.alloc_exec(allocation['ID'], 'prometheus', [
            '/bin/promtool', 'query', 'instant', '-o', 'json', 'http://127.0.0.1:9090', expr])
        return json.loads(output)

    since = time.time()
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        time.sleep(15)
        observed = observe_groups(query(SCRAPE), since)
        if observed is not None:
            break
    else:
        raise RuntimeError('Kafka exporter did not produce three healthy release scrapes')

    for owner, revision in revisions.items():
        if not any(not used for group, used in observed.items()
                   if group == owner or group.startswith((owner + '.', owner + '-'))):
            continue
        known = previous.get(owner, {})
        if known.get('revision') == revision:
            start = known['sampled_at']
        else:
            job = platform.api('job/' + owner)
            deployment = platform.api(f'job/{owner}/deployment', missing=True)
            start = job['SubmitTime'] / 1e9
            if deployment and deployment['JobVersion'] == job['Version'] and deployment['Status'] == 'successful':
                start = max(start, deployment.get('ModifyTime', 0) / 1e9)
        seconds = max(1, math.ceil(time.time() - start))
        selector = f'kafka_consumergroup_members{{job="infrastructure",service="kafka",consumergroup=~"{owner}([.-].*)?"}}'
        for row in query(f'max_over_time({selector}[{seconds}s]) > 0'):
            observed[row['metric']['consumergroup']] = True

    offsets = {}
    for row in query('kafka_consumergroup_current_offset{job="infrastructure",service="kafka"}'):
        metric = row['metric']
        partitions = offsets.setdefault(metric['consumergroup'], {}).setdefault(metric['topic'], {})
        partitions[metric['partition']] = row['value'][1]
    idle_families = {group_version(group)[0] for group, used in observed.items() if not used}
    successors = {group for group, used in observed.items() if used and group_version(group)[1] > 0
                  and group_version(group)[0] in idle_families}
    assignments = member_assignments(platform, successors)
    inventory = release_inventory(revisions, previous, observed, offsets, principals, assignments)
    for entry in inventory.values():
        entry['sampled_at'] = since
    return inventory


def publish_consumer_groups(platform, manifest, directory):
    principals = json.loads((ROOT / 'deploy/runtime/kafka/policy.json').read_text())['principals']
    revisions = {'cowork-' + name: [app['image'], app['secret_version'], environment(name)]
                 for name, app in manifest['applications'].items() if 'cowork-' + name in principals}
    path = platform.state / 'kafka-consumer-groups.json'
    previous = json.loads(path.read_text()) if path.exists() else {}
    try:
        inventory = collect_inventory(platform, revisions, previous, principals)
    except (RuntimeError, TimeoutExpired, json.JSONDecodeError) as error:
        print(f'Kafka release observations unavailable ({type(error).__name__}); including all groups in alerts',
              flush=True)
        inventory = None
    extra = directory / 'kafka-consumer-groups-vars.json'
    extra.write_text(json.dumps({'kafka_consumer_group_metrics': metrics(inventory or {})}))
    platform.ansible('kafka-consumer-groups.yml', extra)
    if inventory is None:
        return
    staged = directory / 'kafka-consumer-groups.json'
    staged.write_text(json.dumps(inventory, sort_keys=True))
    staged.replace(path)
