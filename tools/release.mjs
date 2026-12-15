#!/usr/bin/env node
// 构建和文案取自标签。恢复时先核对证据与摘要，只补传未完成的附件。
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { basename } from 'node:path';
import { parseArgs } from 'node:util';

const { values } = parseArgs({
    options: {
        repo: { type: 'string' },
        tag: { type: 'string' },
        version: { type: 'string' },
        title: { type: 'string' },
        asset: { type: 'string', multiple: true },
        changelog: { type: 'string' },
        commit: { type: 'string' },
        'tag-object': { type: 'string' }
    }
});
const { repo, tag, version, title, asset: assets, changelog, commit } = values;
const tagObject = values['tag-object'];

function check(condition, message) {
    if (!condition) {
        throw new Error(message);
    }
}

function gh(args, allowMissing = false) {
    const result = spawnSync('gh', args, { encoding: 'utf8' });
    if (result.error) {
        throw result.error;
    }
    if (result.status !== 0) {
        if (allowMissing && /release not found|HTTP 404/i.test(result.stderr)) {
            return null;
        }
        throw new Error('gh 执行失败：' + result.stderr.trim());
    }
    return result.stdout.trim();
}

function verifyTag() {
    const ref = JSON.parse(gh(['api', `repos/${repo}/git/ref/tags/${tag}`]));
    check(ref.object.type === 'tag' && ref.object.sha === tagObject, '远端附注标签已变化');
    const annotated = JSON.parse(gh(['api', `repos/${repo}/git/tags/${tagObject}`]));
    check(annotated.object.type === 'commit' && annotated.object.sha === commit, '标签未直接指向构建提交');
}

const match = /^[0-9]+[.][0-9]+[.][0-9]+(?:-(alpha|beta|rc)[.-]?[0-9]+)?$/.exec(tag);
check(match && tag === version, '标签与构建版本不一致或格式无效');
check(repo && repo === process.env.GITHUB_REPOSITORY, '目标仓库与工作流不一致');
check(title && assets?.length, '缺少标题或发布资产');
check(/^[0-9a-f]{40}$/.test(commit) && /^[0-9a-f]{40}$/.test(tagObject), '缺少有效提交或附注标签对象');
check(changelog === `.changelogs/${tag}.md`, '说明文件与标签不一致');
const notes = readFileSync(changelog, 'utf8').trim();
check(notes, '发布说明为空');
const prerelease = Boolean(match[1]);
const run = `${process.env.GITHUB_SERVER_URL}/${repo}/actions/runs/${process.env.GITHUB_RUN_ID}/attempts/${process.env.GITHUB_RUN_ATTEMPT}`;
const evidence = 'release-evidence.md';
const files = assets.map(path => {
    const bytes = readFileSync(path);
    check(bytes.length, `资产为空：${path}`);
    const sha256 = createHash('sha256').update(bytes).digest('hex');
    return { path, name: basename(path), size: bytes.length, sha256 };
});
const marker = `<!-- qz-release ${commit} ${tagObject} -->`;
writeFileSync(evidence, [
    notes,
    '',
    '<details>',
    '<summary>发布验证证据</summary>',
    '',
    `- [工作流运行](${run})`,
    `- 发布提交：<code>${commit}</code>`,
    `- 附注标签：<code>${tag}</code>（<code>${tagObject}</code>）`,
    `- 渠道：GitHub ${prerelease ? 'Pre-release' : 'Release'}，完整构建通过`,
    '- 资产 SHA-256：',
    ...files.map(file => `- ${file.name}：<code>${file.sha256}</code>`),
    '',
    '</details>',
    marker,
    ''
].join('\n'));

const common = [tag, '--repo', repo];
const body = ['--title', title, '--notes-file', evidence];

function releaseInfo() {
    const view = gh(['release', 'view', ...common, '--json', 'databaseId'], true);
    if (view === null) {
        return null;
    }
    const release = JSON.parse(gh(['api', `repos/${repo}/releases/${JSON.parse(view).databaseId}`]));
    check(release.tag_name === tag && release.body?.includes(marker), '已存在的版本与附注标签证据不一致');
    return release;
}

function missing(release) {
    return files.filter(file => {
        const remote = release.assets.find(item => item.name === file.name);
        return remote?.state !== 'uploaded' || remote.size !== file.size || remote.digest !== `sha256:${file.sha256}`;
    });
}

verifyTag();
let release = releaseInfo();
if (!release) {
    // 标签已经存在。为旧提交再传 --target 可能要求额外的工作流权限。
    gh(['release', 'create', ...common, '--verify-tag', '--draft', '--latest=false',
        `--prerelease=${prerelease}`, ...body]);
    release = releaseInfo();
    check(release?.draft, '草稿创建后未能核实，停止上传');
}
const pending = missing(release);
if (pending.length) {
    check(release.draft, '公开附件与本次构建不符，保留原版本');
    gh(['release', 'upload', ...common, ...pending.map(file => file.path), '--clobber']);
    release = releaseInfo();
    check(release && missing(release).length === 0, '附件未完整上传，重跑发布作业即可续传');
}
verifyTag();
if (release.draft) {
    gh(['release', 'edit', ...common, ...body, '--draft=false',
        `--prerelease=${prerelease}`, `--latest=${!prerelease}`]);
    release = releaseInfo();
}
check(release && !release.draft && release.prerelease === prerelease && !missing(release).length,
    '公开状态或附件摘要与本次构建不符');
console.log(`已核对 ${repo} ${tag}：${files.length} 件，本次上传 ${pending.length} 件`);
