// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
import assert from 'node:assert/strict';

/** 新版按四段两位计算编号，历史提交保留其实际发布的固定编号。 */
export function parseAppVersion(source) {
    const names = [...source.matchAll(/^\s*versionName\s*=\s*"([^"\n]+)"\s*$/gm)];
    const codes = [...source.matchAll(/^[ \t]*versionCode[ \t]*=[ \t]*([^\r\n]+)/gm)];
    assert.equal(names.length, 1, 'Exactly one versionName is required');
    assert.equal(codes.length, 1, 'Exactly one versionCode is required');
    const name = names[0][1];
    assert.match(name, /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:\.([1-9]\d*))?$/);
    const parts = name.split('.').map(Number);
    assert(parts.every(Number.isSafeInteger), 'Version component is too large');
    const expression = codes[0][1].trim();
    let code;
    if (expression === 'ehReaderVersionCode(requireNotNull(versionName))') {
        assert(parts.every(part => part <= 99), 'Each version component must fit two digits');
        code = parts[0] * 1000000 + parts[1] * 10000 + parts[2] * 100 + (parts[3] ?? 0);
    } else {
        assert.match(expression, /^\d+$/, 'Unknown versionCode expression');
        code = Number(expression);
    }
    assert(Number.isSafeInteger(code) && code > 0 && code <= 2100000000, 'Invalid versionCode');
    return { name, code, tag: `v${name}` };
}

export function compareVersions(a, b) {
    const left = a.split('.').map(Number);
    const right = b.split('.').map(Number);
    for (let i = 0; i < 4; i++) {
        const difference = (left[i] ?? 0) - (right[i] ?? 0);
        if (difference) return Math.sign(difference);
    }
    return 0;
}

// 仅对已批准的这一对发行版本及安装编号启用正式发布。
function approvedRelease190(previous, current) {
    return previous.name === '1.8.15' && previous.code === 10815
        && current.name === '1.9.0' && current.code === 10823;
}

/** 从左侧首个不同位选择路径，含 1.9.0 的单次发行授权。 */
export function versionPath(previous, current) {
    const before = previous.name.split('.').map(Number);
    const after = current.name.split('.').map(Number);
    if (previous.name === current.name) {
        assert.equal(current.code, previous.code, 'Changing only versionCode is not a version path');
        return 'save';
    }
    assert(compareVersions(current.name, previous.name) > 0, 'Version downgrade or equivalent spelling is forbidden');
    const index = after.findIndex((value, i) => value !== (before[i] ?? 0));
    assert(current.code > previous.code, 'New package versionCode must increase');
    if (approvedRelease190(previous, current)) return 'official';
    return ['official', 'build', 'snapshot', 'testing'][index];
}

/** 上传前禁止第四位；本地测试结束须先准备递增的三段版本和安装编号。 */
export function validateUploadVersion(current) {
    assert.equal(current.name.split('.').length, 3, 'Fourth component is local only; raise a three-component version before upload');
}

/** 正式发行相对最高公开正式版本必须提高第一位；历史版本保持原状。 */
export function validateOfficialVersion(current, history) {
    assert.equal(current.name.split('.').length, 3, 'Official releases require three components');
    const formal = history.filter(old => old.formal !== false && old.tag !== current.tag);
    if (!formal.length) return;
    const highest = formal.reduce((a, b) => compareVersions(a.name, b.name) > 0 ? a : b);
    if (approvedRelease190(highest, current)) return;
    assert(Number(current.name.split('.')[0]) > Number(highest.name.split('.')[0]), 'Official release must raise the major component');
}
