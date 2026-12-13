// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
import test from 'node:test';
import assert from 'node:assert/strict';
import { ensurePatchTag, originalVersionPush, planCI, REPOSITORY } from './ci.mjs';
import { planSnapshot, planUpload } from './upload-plan.mjs';
import { parseAppVersion, versionPath, compareVersions, validateOfficialVersion } from './version-policy.mjs';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const before = 'a'.repeat(40), after = 'b'.repeat(40);
const source = (name, code = 102) => 'versionName = "' + name + '"\nversionCode = ' + code + '\n';
const version = (name, code = 102) => parseAppVersion(source(name, code));
test('新编号按四段两位计算，历史实际编号保持可比较', () => {
    const computed = name => parseAppVersion(source(name, 'ehReaderVersionCode(requireNotNull(versionName))'));
    assert.equal(version('1.9.0.2', 10825).code, 10825);
    for (const [name, code] of [['1.9.0.3', 1090003], ['1.9.1', 1090100], ['99.99.99.99', 99999999]]) {
        assert.equal(computed(name).code, code);
    }
    for (const name of ['100.1.0', '1.9.0.100', '0.0.0']) assert.throws(() => computed(name));
});
const push = () => ({ repository: { full_name: REPOSITORY }, ref: 'refs/heads/develop', before, after });
function plan(event = push(), old = '1.8.15', current = '2.9.16', eventName = 'push', oldCode = 102, newCode = 103) {
    return planCI({ event, eventName, sha: after, repository: REPOSITORY,
        readVersion: sha => { assert([before, after].includes(sha)); return source(sha === before ? old : current, sha === before ? oldCode : newCode); },
        isAncestor: (base, head) => base === before && head === after });
}
test('版本解析、整数比较与四位优先级；右侧允许保留、增加或清零', () => {
    for (const [from, to, route] of [
        ['1.8.15.2', '2.9.16.3', 'official'], ['1.8.15.2', '1.9.16.3', 'official'],
        ['1.8.15.2', '1.8.16.3', 'build'], ['1.8.15.2', '1.8.15.3', 'testing'],
        ['1.8.15.2', '2.1.0', 'official'], ['1.8.15.2', '1.9.0', 'official'],
        ['1.8.15.2', '1.8.16', 'build'], ['0.1.2', '1.8.15', 'official']]) {
        assert.equal(versionPath(version(from), version(to, 103)), route);
    }
    assert.equal(compareVersions('1.8.10', '1.8.9'), 1);
    assert.equal(compareVersions('1.8.15', '1.8.15.0'), 0);
    assert.equal(versionPath(version('1.8.15'), version('1.8.15')), 'save');
    for (const name of ['1.8.15.0', '1.8.15.01', '01.8.15', '1.8', '1.8.15-beta', '1.8.15.1.1', '9007199254740992.0.0']) assert.throws(() => version(name));
});
test('降版、仅去掉第四位、非递增安装编号和只改编号均失败', () => {
    for (const [from,to] of [['1.8.15.2','1.8.15'], ['1.8.15.2','1.8.15.1'], ['1.8.15','1.7.99']]) assert.throws(() => versionPath(version(from), version(to,103)), /downgrade/);
    assert.throws(() => versionPath(version('1.8.15'),version('1.8.15',103)), /only versionCode/);
    assert.throws(() => versionPath(version('1.8.15'),version('2.0.0')), /versionCode must increase/);
});
test('develop 前三位均打包，不升版仅基础检查，四段版本拒绝上传', () => {
    assert.equal(plan().path,'official'); assert.equal(plan().debug,true);
    assert.equal(plan(push(),'1.8.15','1.9.16').path,'official');
    assert.equal(plan(push(),'1.8.15','1.9.16').debug,true);
    assert.equal(plan(push(),'1.8.15','1.8.15','push',102,102).debug,false);
    assert.equal(plan(push(),'1.8.15','1.8.16').path, 'build');
    for (const current of ['1.8.15.1','1.9.16.1','2.9.16.1']) assert.throws(() => plan(push(),'1.8.15',current), /three components/);
});
test('第三位按已构建 SHA 创建独立 Tag，重复执行不改写，前缀相同的其他标签不影响', () => {
    const patch = plan(push(), '1.9.0.1', '1.9.1');
    const refs = [{ ref: 'refs/tags/v1.9.10', object: { type: 'commit', sha: before } }];
    const api = (path, data) => {
        if (!data) {
            assert.equal(path, 'git/matching-refs/tags/v1.9.1');
            return refs;
        }
        assert.equal(path, 'git/refs');
        assert.deepEqual(data, { ref: 'refs/tags/v1.9.1', sha: after });
        refs.push({ ref: data.ref, object: { type: 'commit', sha: data.sha } });
    };
    assert.equal(ensurePatchTag(patch, api).created, true);
    assert.equal(ensurePatchTag(patch, api).created, false);
    assert.equal(refs.length, 2);
    assert.throws(() => ensurePatchTag({ ...patch, sha: before }, api), /conflicting/);
    assert.throws(() => ensurePatchTag(patch, () => []), /Missing/);
    assert.equal(refs.length, 2);
});

test('正式升版、普通推送和未实际补构建不能打开发 Tag，写权限仅在成功构建后使用', () => {
    const basic = plan({ ...push(), inputs: { base_sha: before } }, '1.9.0', '1.9.1', 'workflow_dispatch');
    for (const item of [plan(), plan(push(), '1.9.1', '1.10.0'), plan(push(), '1.9.1', '1.9.1', 'push', 102, 102), basic]) {
        assert.throws(() => ensurePatchTag(item, () => assert.fail()), /patch Debug/);
    }
    const ci = readFileSync(new URL('../.github/workflows/ci.yml', import.meta.url), 'utf8');
    const [readOnly, tag] = ci.split('\n  patch-tag:');
    assert(!readOnly.includes('contents: write'));
    for (const check of ['needs: [quality, debug]', "needs.quality.outputs.path == 'build'", "needs.debug.result == 'success'",
        'needs.quality.outputs.sha == github.sha', 'node scripts/ci.mjs tag', 'contents: write']) assert(tag.includes(check));
    assert(!ci.includes('release.mjs publish'));
});

test('临时分支只由独立指令触发，保留三段或四段版本', () => {
    for (const name of ['1.8.16', '1.8.16.1']) {
        const snapshot = planSnapshot({current:version(name),sha:after,snapshotId:'a1b2c3'});
        assert.deepEqual([snapshot.branch,snapshot.ci,snapshot.version],['develop-a1b2c3','none',name]);
        assert.equal(snapshot.releaseMarker, undefined);
    }
    assert.throws(() => planSnapshot({current:version('1.8.16'),sha:after,snapshotId:'abcdef7'}), /six UUID/);
});
test('上传计划按远端 develop 分流，跨位要求确认并提示正式发布', () => {
    const args = {previous:version('1.9.0',100),localPrevious:version('1.9.0.2',103),base:before,sha:after};
    const upload = (name, extra={}) => planUpload({...args,current:version(name,104),...extra});
    assert.equal(upload('2.0.0').afterCI,'github-auto-merge-release');
    assert.equal(upload('1.10.0').afterCI,'github-auto-merge-release');
    assert.equal(upload('1.9.1').afterCI,'tag-and-report');
    assert.equal(upload('1.9.1').branch,'develop');
    assert.equal(upload('1.9.1').requiresConfirmation,false);
    const cross = upload('1.10.1',{localPrevious:version('1.10.0.5',103)});
    assert.equal(cross.requiresConfirmation,true);
    assert.equal(cross.expectedComponent,3);
    assert.match(cross.defaultChoice,/第2位，正式发布/);
    assert.ok(cross.releaseMarker.includes(after));
    assert.throws(() => upload('1.9.1.1'), /three components/);
    assert.throws(() => upload('1.9.0'), /downgrade/);
    assert.throws(() => upload('1.9.1',{highestRelease:version('1.10.0')}), /downgrade/);
    assert.throws(() => upload('1.10.1',{master:version('1.10.0')}), /above master/);
    assert.throws(() => upload('1.10.1',{highestRelease:version('1.8.0',105)}), /versionCode must increase/);
    const save = upload('1.9.1',{previous:version('1.9.1',104)});
    assert.equal(save.requiresConfirmation,false);
    assert.equal(save.ci,'quality');
    assert.throws(() => upload('1.9.1',{current:version('1.9.1',103)}), /versionCode must increase/);
});
test('同版本修复沿实际 push 追溯原始升版，拒绝无来源或不匹配的构建', () => {
    const head = 'c'.repeat(40);
    const repo = {full_name:REPOSITORY};
    const readPush = sha => ({event:'push',head_sha:sha,head_branch:'develop',repository:repo,head_repository:repo,
        path:'.github/workflows/ci.yml',display_title:'EhReader push '+(sha===head?after:before)});
    const options = {readPush,checkAncestor:(a,b)=>assert.notEqual(a,b),
        readVersion:sha=>sha===before?version('1.9.0',100):version('1.10.1')};
    assert.deepEqual(originalVersionPush(head,options),{base:before,sha:after,path:'official'});
    assert.equal(originalVersionPush(head,{...options,readVersion:sha=>sha===before?version('1.10.0',101):version('1.10.1')}).path,'build');
    for (const change of [{event:'workflow_dispatch'},{head_sha:before},{display_title:'old title'}]) {
        assert.throws(()=>originalVersionPush(head,{...options,readPush:sha=>({...readPush(sha),...change})}));
    }
});
test('所有 PR 固定 head 只读检查，第四位不能通过远端检查', () => {
    for (const base of ['develop','master']) {
        const event={repository:{full_name:REPOSITORY},action:'synchronize',pull_request:{head:{sha:after},base:{ref:base,repo:{full_name:REPOSITORY}}}};
        assert.equal(plan(event,'1.8.15','2.1.1','pull_request').debug,false);
        assert.throws(() => plan(event,'1.8.15','1.8.15.2','pull_request'), /three components/);
        event.pull_request.head.sha=before;
        assert.throws(() => plan(event,'1.8.15','2.1.1','pull_request'), /head SHA/);
    }
});
test('前三位手动补构建必须提供原始基准，不能自动合并或发布', () => {
    const event={...push(),inputs:{repair_debug:'true',base_sha:before}};
    assert.equal(plan(event,'1.8.15','2.1.1','workflow_dispatch').debug,true);
    assert.equal(plan({...push(),inputs:{}},'1.8.15','2.1.1','workflow_dispatch').debug,false);
    assert.throws(() => plan({...event,inputs:{repair_debug:'true'}},'1.8.15','2.1.1','workflow_dispatch'), /fixed non-zero/);
    assert.throws(() => plan(event,'2.1.1','2.1.1','workflow_dispatch',103,103), /original pre-version-change/);
    assert.equal(plan(event,'1.8.15','1.8.16','workflow_dispatch').debug, true);
});
test('固定事件SHA和祖先门禁拒绝误触发、首次建 develop、删除与临时分支', () => {
    assert.throws(() => plan({...push(),before:'0'.repeat(40)}), /fixed non-zero/);
    assert.throws(() => plan({...push(),before:after}), /ancestor/);
    assert.throws(() => plan({...push(),after:before}));
    assert.throws(() => plan({...push(),deleted:true}), /Deleted/);
    for (const ref of ['refs/heads/develop-abcdef','refs/heads/master','refs/heads/brody-1.8.15.1','refs/tags/v2.0.0']) assert.throws(() => plan({...push(),ref}), /Only develop/);
    assert.throws(() => plan(push(),'1.8.15','2.0.0','release'), /Unsupported/);
});
test('正式版本接受第一或第二位提升，开发标签不混入正式历史', () => {
    const history=[version('1.8.15'),{...version('8.0.0'),formal:false}];
    validateOfficialVersion(version('2.9.16',103),history);
    validateOfficialVersion(version('1.9.16',103),history);
    assert.throws(() => validateOfficialVersion(version('1.8.16',103),history), /major or minor/);
    assert.throws(() => validateOfficialVersion(version('2.9.16.1',103),history), /three components/);
});
test('真实 CLI 仅输出固定 major 计划，不调用 gh、不创建分支或 Tag；四段误推失败', t => {
    const base=path.resolve(process.env.EHREADER_TEST_TEMP||tmpdir());
    const repo=mkdtempSync(path.join(base,'ci-plan-'));
    t.after(()=>{const rel=path.relative(base,repo);assert(rel.startsWith('ci-plan-')&&!rel.includes(path.sep));rmSync(repo,{recursive:true,force:true,maxRetries:6,retryDelay:100});});
    const git=(...args)=>execFileSync('git',args,{cwd:repo,encoding:'utf8'}).trim();
    git('init','-q','-b','develop'); mkdirSync(path.join(repo,'app'));
    writeFileSync(path.join(repo,'.git/info/exclude'),'event.json\noutput.txt\n');
    const commit=(name,code)=>{writeFileSync(path.join(repo,'app/build.gradle.kts'),source(name,code));git('add','.');git('-c','user.name=Fixture','-c','user.email=fixture@example.invalid','commit','-qm','fixture');return git('rev-parse','HEAD');};
    const baseSha=commit('1.8.15',102);git('update-ref','refs/remotes/origin/develop',baseSha);
    git('update-ref','refs/remotes/origin/master',baseSha);
    git('update-ref','refs/tags/v1.8.15',baseSha);
    const headSha=commit('2.9.16',103);
    const eventFile=path.join(repo,'event.json'); writeFileSync(eventFile,JSON.stringify({...push(),before:baseSha,after:headSha}));
    const output=path.join(repo,'output.txt');
    const env={...process.env,GITHUB_EVENT_PATH:eventFile,GITHUB_EVENT_NAME:'push',GITHUB_REPOSITORY:REPOSITORY,GITHUB_SHA:headSha,GITHUB_OUTPUT:output};
    const cli=fileURLToPath(new URL('./ci.mjs',import.meta.url));
    execFileSync(process.execPath,[cli,'plan'],{cwd:repo,env});
    assert.match(readFileSync(output,'utf8'),/path=official\ndebug=true/);
    const uploadCLI=fileURLToPath(new URL('./upload-plan.mjs',import.meta.url));
    assert.throws(()=>execFileSync(process.execPath,[uploadCLI,'--base',baseSha],{cwd:repo,stdio:'pipe'}),/highest-release/);
    const upload=JSON.parse(execFileSync(process.execPath,[uploadCLI,'--base',baseSha,'--highest-release','v1.8.15','--expected','1'],{cwd:repo,encoding:'utf8'}));
    assert.equal(upload.branch,'develop');assert.equal(upload.sha,headSha);assert.equal(git('tag','--list'),'v1.8.15');
    env.GITHUB_SHA=commit('2.9.16.1',104);writeFileSync(eventFile,JSON.stringify({...push(),before:headSha,after:env.GITHUB_SHA}));
    const snapshot=JSON.parse(execFileSync(process.execPath,[uploadCLI,
        '--snapshot',env.GITHUB_SHA],{cwd:repo,encoding:'utf8'}));
    assert.match(snapshot.branch,/^develop-[a-f0-9]{6}$/);
    assert.equal(snapshot.version,'2.9.16.1');
    assert.equal(git('tag','--list'),'v1.8.15');
    assert.equal(git('branch','--list',snapshot.branch),'');
    assert.throws(()=>execFileSync(process.execPath,[cli,'plan'],{cwd:repo,env,stdio:'pipe'}),/three components/);
});
