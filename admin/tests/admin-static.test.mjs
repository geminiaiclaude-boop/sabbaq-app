import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

// The owner retired the web administration panel on 2026-11-02: the administration is an Android app only, the
// Gradle module :admin in admin/ (2026-11-23). This fails if any web page, script or style appears in it.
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
    // Every web kind (audit 25 D-01: the guard's own .mjs never matched the old pattern, so its exception was dead).
    const web = files(join(repo, 'admin')).filter((path) => /\.(html?|m?js|cjs|jsx|m?ts|cts|tsx|vue|svelte|astro|css|scss|sass|less|php|wasm)$/i.test(path))
        .filter((path) => path !== 'admin/tests/admin-static.test.mjs');
    assert.deepEqual(web, [], `no web files in the administration app: ${web.join(', ')}`);
});

test('the administration app is an Android module of the build', () => {
    assert.match(readFileSync(join(repo, 'settings.gradle.kts'), 'utf8'), /":admin"/);
    assert.match(readFileSync(join(repo, 'admin', 'src', 'main', 'AndroidManifest.xml'), 'utf8'), /app\.sabbaq\.admin\.AdminActivity/);
});

// The administration is its own app since 2026-11-23 (audit 25 N-05): the handbook says so, the old wording of a
// panel inside the drivers' app is gone, and the module really is that app.
test('the handbook names the separate administration app as the only administration', () => {
    const handbook = readFileSync(join(repo, 'docs', 'MAINTAINERS_HANDBOOK.md'), 'utf8');
    assert.match(handbook, /الإدارة الوحيدة هي تطبيق الإدارة المستقل `app\.sabbaq\.admin`/);
    assert.doesNotMatch(handbook, /لوحة الإدارة داخل التطبيق هي الوحيدة/);
    assert.match(readFileSync(join(repo, 'admin', 'build.gradle.kts'), 'utf8'), /applicationId = "app\.sabbaq\.admin"/);
});
