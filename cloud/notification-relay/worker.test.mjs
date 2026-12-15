import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import worker, { RelayBudget } from './worker.mjs';

function fixture(t) {
    const db = new DatabaseSync(':memory:');
    t.after(() => db.close());
    const budget = new RelayBudget({ storage: {
        sql: { exec: (query, ...values) => {
            const statement = db.prepare(query);
            if (/^SELECT|RETURNING/.test(query)) {
                const rows = statement.all(...values);
                return { toArray: () => rows };
            }
            statement.run(...values);
        } },
        transactionSync: (callback) => {
            db.exec('BEGIN IMMEDIATE');
            try {
                const result = callback();
                db.exec('COMMIT');
                return result;
            } catch (error) {
                db.exec('ROLLBACK');
                throw error;
            }
        },
    } });
    return {
        DEEPSEEK_API_KEY: 'test-upstream-key',
        RELAY_RATE_LIMIT: { limit: async () => ({ success: true }) },
        RELAY_BUDGET: { idFromName: name => name, get: () => ({
            fetch: (url, init) => budget.fetch(new Request(url, init)),
        }) },
    };
}

const body = JSON.stringify({ messages: [
    { role: 'system', content: '返回 JSON' },
    { role: 'user', content: JSON.stringify({ source_app: 'CAMPUS_APP', masked_text: '假数据', candidate_tasks: [] }) },
] });

function enroll(env) {
    return worker.fetch(new Request('https://relay.test/v1/device-token', { method: 'POST' }), env);
}

function complete(env, token, network = '192.0.2.1') {
    return worker.fetch(new Request('https://relay.test/chat/completions', {
        method: 'POST',
        headers: {
            'Content-Type': 'application/json',
            'CF-Connecting-IP': network,
            Authorization: `Bearer ${token}`,
        },
        body,
    }), env);
}

function stubUpstream(t) {
    return t.mock.method(globalThis, 'fetch', async (url, request) => {
        assert.equal(url, 'https://api.deepseek.com/chat/completions');
        assert.equal(request.headers.Authorization, 'Bearer test-upstream-key');
        assert.equal(JSON.parse(request.body).model, 'deepseek-flash');
        return Response.json({ choices: [{ message: { content: '{"items":[]}' } }] });
    });
}

test('anonymous enrollment does not reach DeepSeek, and expired tokens cannot use it', async t => {
    const env = fixture(t);
    const upstream = stubUpstream(t);
    let now = Date.UTC(2026, 11, 13);
    t.mock.method(Date, 'now', () => now);
    assert.equal((await complete(env, 'f'.repeat(64))).status, 401);

    const enrollment = await enroll(env);
    const token = await enrollment.json();
    assert.equal(enrollment.status, 200);
    assert.match(token.token, /^[a-f0-9]{64}$/);
    assert.equal(upstream.mock.callCount(), 0);
    assert.equal((await complete(env, token.token)).status, 200);

    now += token.expires_in * 1000;
    assert.equal((await complete(env, token.token)).status, 401);
    assert.equal(upstream.mock.callCount(), 1);
});

test('concurrent requests on distinct networks share a hard daily limit', async t => {
    const env = fixture(t);
    env.GEOMIND_RELAY_TOKEN = 'legacy-token-kept-out-of-the-apk-1234';
    const upstream = stubUpstream(t);
    let now = Date.UTC(2026, 11, 13);
    t.mock.method(Date, 'now', () => now);
    const { token } = await (await enroll(env)).json();
    const requests = Array.from({ length: 127 }, (_, i) =>
        complete(env, i % 2 ? token : env.GEOMIND_RELAY_TOKEN, `192.0.2.${i + 1}`));
    const responses = await Promise.all(requests);
    assert.equal(responses.filter(response => response.status === 200).length, 120);
    assert.equal(responses.filter(response => response.status === 429).length, 7);
    assert.equal(upstream.mock.callCount(), 120);
    assert.equal((await enroll(env)).status, 429);

    now += 86_400_000;
    const nextDay = await enroll(env);
    assert.equal(nextDay.status, 200);
    assert.equal((await complete(env, (await nextDay.json()).token)).status, 200);
});

test('a client cannot forward an existing task to the model', async t => {
    const env = fixture(t);
    const upstream = stubUpstream(t);
    const { token } = await (await enroll(env)).json();
    const payload = JSON.parse(body);
    const message = JSON.parse(payload.messages[1].content);
    message.candidate_tasks.push({ title: '本机待办' });
    payload.messages[1].content = JSON.stringify(message);
    const response = await worker.fetch(new Request('https://relay.test/chat/completions', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify(payload),
    }), env);
    assert.equal(response.status, 400);
    assert.equal(upstream.mock.callCount(), 0);
});
