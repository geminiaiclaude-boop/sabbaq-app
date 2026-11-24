import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

// The owner retired the web administration panel on 2026-11-02: the administration is an Android app only. Since
// 2026-11-23 it is its own app, the Gradle module in admin/ (owner: the drivers' app ships without the panel). This
// fails if a web panel comes back in it.
const repo = join(dirname(fileURLToPath(import.meta.url)), '..', '..');

function files(dir) {
    return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
        const path = join(dir, entry.name);
        if (entry.isDirectory()) return entry.name === 'build' ? [] : files(path);
        return [relative(repo, path).split(sep).join('/')];
    });
}

test('admin/ is the Android administration app, never a web panel', () => {
    const top = readdirSync(join(repo, 'admin')).filter((name) => name !== 'build').sort();
    assert.deepEqual(top, ['build.gradle.kts', 'proguard-rules.pro', 'src', 'tests']);
    assert.deepEqual(readdirSync(join(repo, 'admin', 'tests')), ['admin-static.test.mjs']);
    const web = files(join(repo, 'admin')).filter((path) => /\.(html?|jsx?|tsx?|vue|css)$/i.test(path))
        .filter((path) => path !== 'admin/tests/admin-static.test.mjs');
    assert.deepEqual(web, [], `no web files in the administration app: ${web.join(', ')}`);
});

test('the handbook names the app as the only administration', () => {
    const handbook = readFileSync(join(repo, 'docs', 'MAINTAINERS_HANDBOOK.md'), 'utf8');
    assert.match(handbook, /لوحة الإدارة داخل التطبيق هي الوحيدة/);
});
