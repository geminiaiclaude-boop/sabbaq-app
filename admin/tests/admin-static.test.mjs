import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

// The owner retired the web administration panel on 2026-11-02: the administration lives only in
// the app (app/src/main/java/app/sabbaq/ui/admin/). This file stays because the CI workflow runs
// it and workflows may not be edited; it fails if a web panel comes back.
const repo = join(dirname(fileURLToPath(import.meta.url)), '..', '..');

test('no web administration panel: the administration is in the app only', () => {
    const left = readdirSync(join(repo, 'admin')).filter((name) => name !== 'tests');
    assert.deepEqual(left, [], `admin/ must hold nothing but this test: ${left.join(', ')}`);
    assert.deepEqual(readdirSync(join(repo, 'admin', 'tests')), ['admin-static.test.mjs']);
});

test('the handbook names the app panel as the only one', () => {
    const handbook = readFileSync(join(repo, 'docs', 'MAINTAINERS_HANDBOOK.md'), 'utf8');
    assert.match(handbook, /لوحة الإدارة داخل التطبيق هي الوحيدة/);
});
