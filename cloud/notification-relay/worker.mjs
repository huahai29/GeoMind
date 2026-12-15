import { sessionSeconds } from './relay-budget.mjs';

export { RelayBudget } from './relay-budget.mjs';

const upstreamUrl = 'https://api.deepseek.com/chat/completions';
const maxRequestBytes = 32 * 1024;
const maxResponseBytes = 128 * 1024;
const upstreamTimeoutMs = 7_000;
const encoder = new TextEncoder();
const legacyTokenPattern = /^[a-zA-Z0-9_-]{32,128}$/;
const sessionTokenPattern = /^[a-f0-9]{64}$/;

function json(body, status = 200, headers = {}) {
    return Response.json(body, { status, headers: { 'Cache-Control': 'no-store', ...headers } });
}

function hex(bytes) {
    return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
}

async function tokenMatches(token, expectedToken) {
    if (!legacyTokenPattern.test(expectedToken ?? '')) return false;
    const [expected, supplied] = await Promise.all(
        [expectedToken, token].map(value => crypto.subtle.digest('SHA-256', encoder.encode(value)))
    );
    const expectedBytes = new Uint8Array(expected);
    const suppliedBytes = new Uint8Array(supplied);
    let difference = 0;
    for (let i = 0; i < expectedBytes.length; i++) {
        difference |= expectedBytes[i] ^ suppliedBytes[i];
    }
    return difference === 0;
}

async function budgetStatus(env, action, token = '') {
    try {
        const digest = token ? hex(new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(token)))) : '';
        const budget = env.RELAY_BUDGET.get(env.RELAY_BUDGET.idFromName('notification-relay'));
        const response = await budget.fetch(`https://relay-budget/${action}`, { method: 'POST', body: digest });
        return response.status;
    } catch {
        return 503;
    }
}

function budgetError(status) {
    if (status === 401) return json({ error: 'unauthorized' }, 401);
    if (status === 429) return json({ error: 'daily_quota_reached' }, 429);
    return json({ error: 'relay_unavailable' }, 503);
}

async function readJson(message, byteLimit) {
    if (!message.body) throw new SyntaxError('Missing JSON body');
    if (Number(message.headers.get('Content-Length')) > byteLimit) throw new RangeError('Invalid body size');

    const reader = message.body.getReader();
    const bytes = new Uint8Array(byteLimit);
    let totalBytes = 0;
    try {
        for (;;) {
            const { done, value } = await reader.read();
            if (done) break;
            if (totalBytes + value.length > byteLimit) {
                await reader.cancel();
                throw new RangeError('Invalid body size');
            }
            bytes.set(value, totalBytes);
            totalBytes += value.length;
        }
    } finally {
        reader.releaseLock();
    }
    return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, totalBytes)));
}

function notificationMessages(payload) {
    const messages = payload?.messages;
    if (!Array.isArray(messages) || messages.length !== 2) return null;
    const [system, user] = messages;
    if (system?.role !== 'system' || typeof system.content !== 'string' ||
        user?.role !== 'user' || typeof user.content !== 'string') return null;

    const notice = JSON.parse(user.content);
    if (typeof notice?.masked_text !== 'string' || typeof notice.source_app !== 'string' ||
        !Array.isArray(notice.candidate_tasks) || notice.candidate_tasks.length !== 0) return null;

    return [
        { role: 'system', content: system.content },
        { role: 'user', content: user.content },
    ];
}

export default {
    async fetch(request, env) {
        const url = new URL(request.url);
        const configured = Boolean(env.DEEPSEEK_API_KEY && env.RELAY_BUDGET && env.RELAY_RATE_LIMIT);
        if (request.method === 'GET' && url.pathname === '/health') {
            return json({ status: configured ? 'ok' : 'unavailable' }, configured ? 200 : 503);
        }
        const enrolling = url.pathname === '/v1/device-token';
        if ((!enrolling && url.pathname !== '/chat/completions') || url.search) return json({ error: 'not_found' }, 404);
        if (request.method !== 'POST') return json({ error: 'method_not_allowed' }, 405, { Allow: 'POST' });
        if (!configured) return json({ error: 'relay_unavailable' }, 503);

        const network = request.headers.get('CF-Connecting-IP') || 'unknown';
        const route = enrolling ? 'enrollment' : 'completion';
        const { success } = await env.RELAY_RATE_LIMIT.limit({ key: `${route}:${network}` });
        if (!success) return json({ error: 'rate_limited' }, 429, { 'Retry-After': '60' });

        if (enrolling) {
            const token = hex(crypto.getRandomValues(new Uint8Array(32)));
            const status = await budgetStatus(env, 'enroll', token);
            return status === 204 ? json({ token, expires_in: sessionSeconds }) : budgetError(status);
        }

        const authorization = request.headers.get('Authorization');
        const token = authorization?.startsWith('Bearer ') ? authorization.slice(7) : '';
        if (!legacyTokenPattern.test(token)) {
            return json({ error: 'unauthorized' }, 401);
        }
        const contentType = request.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase();
        if (contentType !== 'application/json') return json({ error: 'unsupported_media_type' }, 415);

        let messages;
        try {
            messages = notificationMessages(await readJson(request, maxRequestBytes));
        } catch (error) {
            if (error instanceof RangeError) return json({ error: 'request_too_large' }, 413);
        }
        if (!messages) return json({ error: 'invalid_notification_request' }, 400);

        const legacy = await tokenMatches(token, env.GEOMIND_RELAY_TOKEN);
        if (!legacy && !sessionTokenPattern.test(token)) return json({ error: 'unauthorized' }, 401);
        const status = await (legacy ? budgetStatus(env, 'authorize-legacy') : budgetStatus(env, 'authorize', token));
        if (status !== 204) return budgetError(status);

        const timeout = AbortSignal.timeout(upstreamTimeoutMs);
        try {
            const upstream = await fetch(upstreamUrl, {
                method: 'POST',
                headers: {
                    Authorization: `Bearer ${env.DEEPSEEK_API_KEY}`,
                    'Content-Type': 'application/json',
                },
                body: JSON.stringify({
                    model: 'deepseek-flash',
                    thinking: { type: 'disabled' },
                    response_format: { type: 'json_object' },
                    max_tokens: 2048,
                    messages,
                }),
                redirect: 'error',
                signal: timeout,
            });
            if (!upstream.ok) {
                await upstream.body?.cancel();
                return json({ error: 'upstream_error' }, upstream.status === 429 ? 429 : 502);
            }

            const result = await readJson(upstream, maxResponseBytes);
            const choice = result?.choices?.[0];
            const content = choice?.message?.content;
            if (choice?.finish_reason === 'length' || typeof content !== 'string' || !content.trim()) {
                return json({ error: 'upstream_invalid_response' }, 502);
            }
            return json({ choices: [{ message: { content } }] });
        } catch {
            return json({ error: timeout.aborted ? 'upstream_timeout' : 'upstream_error' }, timeout.aborted ? 504 : 502);
        }
    },
};
