// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
import { createHash } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { evidenceHash } from './check-results.mjs';
import { parseAppVersion, validateUploadVersion, versionPath } from './version-policy.mjs';

export const versionFile = 'app/build.gradle.kts';
const acceptance = '.agents/docs/ACCEPTANCE.md';
const digest = bytes => createHash('sha256').update(bytes).digest('hex');

/** 只记录已通过本地交付校验的构建输入，用户测试结论由后续升版任务单独提供。 */
export function buildEvidence(repo, attemptDir, output) {
    const validation = path.join(output, 'VALIDATION.txt');
    return {
        validation, validationHash: evidenceHash(validation),
        sourceHash: evidenceHash(path.join(attemptDir, 'source-before.json')),
        acceptanceSize: statSync(path.join(repo, acceptance), { throwIfNoEntry: false })?.size,
    };
}

/** 升版前已提交的验收记录可在打包后追加，既有内容必须与打包时一致。 */
function matchesBuild(repo, inputs, snapshot, oldGradle, acceptanceSize) {
    const remaining = new Map(snapshot.filter(entry => entry.hash !== 'missing').map(entry => [entry.file, entry.hash]));
    for (const { file, hash } of inputs) {
        if (hash === 'missing') continue;
        let current = remaining.get(file);
        if (!current) return false;
        if (file === path.join(repo, versionFile)) current = digest(oldGradle);
        if (file === path.join(repo, acceptance) && current !== hash) {
            const record = readFileSync(file);
            if (!Number.isSafeInteger(acceptanceSize) || record.length <= acceptanceSize) return false;
            current = digest(record.subarray(0, acceptanceSize));
        }
        if (current !== hash) return false;
        remaining.delete(file);
    }
    return remaining.size === 0;
}

/** 仅在推 develop 前核对明确验收的原包，不读取历史 release 目录，也不把旧包当作新包。 */
export function checkPromotion({ repo, git, snapshot, files, task, testedTask, directory }) {
    const oldGradle = git(['show', 'HEAD:' + versionFile]);
    const gradle = readFileSync(path.join(repo, versionFile), 'utf8');
    const previous = parseAppVersion(oldGradle);
    const target = parseAppVersion(gradle);
    validateUploadVersion(target);
    if (!['official', 'build'].includes(versionPath(previous, target))) throw new Error('目标必须是更高的三段版本');
    if (previous.name.split('.').length !== 4 || files.length !== 1 || files[0] !== path.join(repo, versionFile) ||
        git(['branch', '--show-current']).trim() !== 'develop') return { reason: '不符合本地四段测试版转 develop 三段版本的范围' };
    const status = git(['status', '--porcelain=v1', '-z', '--untracked-files=all']);
    const expected = oldGradle.replace(/^([ \t]*versionName\s*=\s*")[^"\n]+"/m, '$1' + target.name + '"');
    if (![' M ', 'M  '].some(prefix => status === prefix + versionFile + '\0') || gradle !== expected) {
        return { reason: '暂存区或工作区存在版本值以外的改动' };
    }
    try {
        const tested = JSON.parse(readFileSync(path.join(directory, 'state.json'), 'utf8'));
        const docker = tested.results.at(-1);
        const proof = docker?.buildEvidence;
        if (testedTask === task || tested.task !== testedTask || tested.repo !== repo || tested.schema !== 1 ||
            tested.version !== `${previous.name} / ${previous.code}` || !tested.delivery ||
            !['needs-manual-validation', 'awaiting-review'].includes(tested.status) ||
            !tested.results.every(item => ['passed', 'reused'].includes(item.status) && item.currentValidity !== 'stale') ||
            docker?.step !== 'docker' || docker.status !== 'passed' || docker.code !== 0 || !proof ||
            evidenceHash(docker.log) !== docker.logHash || evidenceHash(proof.validation) !== proof.validationHash) {
            return { reason: '测试任务、版本或构建证据无效' };
        }
        const validation = readFileSync(proof.validation, 'utf8');
        if (!validation.split(/\r?\n/).includes(`EhReader-${previous.name}-local-arm64-v8a.apk: package/version/ABI/signature/zipalign PASS`) ||
            !/^Unit test XML files: [1-9]\d*$/m.test(validation)) return { reason: '缺少原包校验或单元测试证据' };
        const dir = path.dirname(docker.log);
        const source = readFileSync(path.join(dir, 'source-before.json'));
        if (digest(source) !== proof.sourceHash || evidenceHash(path.join(dir, 'source-after.json')) !== proof.sourceHash ||
            !matchesBuild(repo, JSON.parse(source), snapshot, oldGradle, proof.acceptanceSize)) {
            return { reason: '本地测试包源码与本次升版基线不一致' };
        }
        return { testedTask, from: previous.name, to: target.name, code: target.code, logHash: docker.logHash };
    } catch (error) {
        return { reason: '无法核实本地测试证据，保留完整构建。' + error.message };
    }
}
