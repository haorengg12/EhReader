// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';
import { changedComponent, compareVersions, parseAppVersion, validateUploadVersion, versionPath } from './version-policy.mjs';

function checkSha(value) {
    assert(/^[a-f0-9]{40}$/.test(value) && !/^0+$/.test(value), 'Fixed full SHAs are required');
}

export function planSnapshot({ current, sha, snapshotId }) {
    checkSha(sha);
    assert.match(snapshotId, /^[a-f0-9]{6}$/, 'Snapshot suffix must contain six UUID hex characters');
    return { sha, version: current.name, code: current.code, path: 'snapshot', branch: `develop-${snapshotId}`,
        ci: 'none', afterCI: 'verify-remote-sha' };
}

/** 只生成固定源码和比较基准的上传计划；不提交、建分支、推送或合并。 */
export function planUpload({ previous, current, localPrevious, base, sha, master, highestRelease, expectedComponent }) {
    checkSha(base);
    checkSha(sha);
    validateUploadVersion(current);
    if (localPrevious) {
        versionPath(localPrevious, current);
    }
    const route = versionPath(previous, current);
    const component = changedComponent(previous, current);
    const localChange = localPrevious && changedComponent(localPrevious, current);
    const expected = expectedComponent ?? (localChange || component);
    assert(Number.isInteger(expected) && expected >= 0 && expected <= 3, 'Expected component must be 0 to 3');
    const remote = [previous, master, highestRelease].filter(Boolean);
    const highest = remote.reduce((a, b) => compareVersions(a.name, b.name) >= 0 ? a : b);
    if (route !== 'save') {
        for (const baseline of remote) {
            const change = versionPath(baseline, current);
            assert.notEqual(change, 'save', 'Version already used remotely');
            if (route === 'official') {
                assert.equal(change, 'official', 'Release must raise major or minor above master and published releases');
            }
        }
    }
    const requiresConfirmation = route !== 'save' &&
        (component !== expected || changedComponent(highest, current) !== component);
    return { base, sha, version: current.name, code: current.code, path: route, branch: 'develop',
        previous: previous.name, localPrevious: localPrevious?.name, highestRemote: highest.name,
        component, expectedComponent: expected, requiresConfirmation,
        defaultChoice: requiresConfirmation ? `按远端正常规则执行（第${component}位，${route === 'official' ? '正式发布' : '开发构建'}）` : undefined,
        ci: route === 'save' ? 'quality' : 'debug',
        afterCI: route === 'official' ? 'github-auto-merge-release' : route === 'build' ? 'tag-and-report' : 'report-only',
        releaseMarker: route === 'official' ? `<!-- ehreader-release ${sha} -->` : undefined };
}

function fromArguments() {
    const { values } = parseArgs({ options: {
        base: { type: 'string' }, snapshot: { type: 'string' }, expected: { type: 'string' },
        'highest-release': { type: 'string' },
    } });
    const git = (...values) => execFileSync('git', values, { encoding: 'utf8' }).trim();
    const read = ref => parseAppVersion(git('show', `${ref}:app/build.gradle.kts`));
    if (values.snapshot !== undefined) {
        assert.equal(Object.keys(values).length, 1, 'Snapshot and develop options cannot be combined');
        const sha = values.snapshot;
        checkSha(sha);
        assert.equal(git('cat-file', '-t', sha), 'commit');
        const snapshotId = randomUUID().replaceAll('-', '').slice(0, 6);
        return planSnapshot({ current: read(sha), sha, snapshotId });
    }
    assert.equal(git('branch', '--show-current'), 'develop', 'Prepare uploads from local develop');
    assert.equal(git('status', '--porcelain'), '', 'Commit the reviewed changes before planning an upload');
    const base = values.base;
    checkSha(base);
    assert.equal(base, git('rev-parse', 'origin/develop'), 'Base must match fetched origin/develop; fetch and recheck before upload');
    const sha = git('rev-parse', 'HEAD');
    git('merge-base', '--is-ancestor', base, sha);
    const tag = values['highest-release'];
    assert.match(tag ?? '', /^v\d+\.\d+\.\d+$/, 'Supply the latest confirmed public release with --highest-release');
    const highestRelease = read(`refs/tags/${tag}`);
    assert.equal(highestRelease.tag, tag);
    const master = read('refs/remotes/origin/master');
    if (values.expected !== undefined) assert.match(values.expected, /^[0-3]$/);
    return planUpload({ previous: read(base), current: read(sha), localPrevious: read(`${sha}^1`),
        base, sha, master, highestRelease, expectedComponent: values.expected === undefined ? undefined : Number(values.expected) });
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
    console.log(JSON.stringify(fromArguments(), null, 2));
}
