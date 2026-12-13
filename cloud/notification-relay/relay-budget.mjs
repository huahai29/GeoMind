export const sessionSeconds = 1800;
const secondsPerDay = 86_400;
const dailyEnrollmentLimit = 800;
const dailyCompletionLimit = 120;
const digestPattern = /^[a-f0-9]{64}$/;

export class RelayBudget {
    constructor(state) {
        this.storage = state.storage;
        this.sql = state.storage.sql;
        this.sql.exec(`CREATE TABLE IF NOT EXISTS sessions (
            digest TEXT PRIMARY KEY,
            expires_at INTEGER NOT NULL
        )`);
        this.sql.exec('CREATE INDEX IF NOT EXISTS sessions_expiration ON sessions (expires_at)');
        this.sql.exec(`CREATE TABLE IF NOT EXISTS daily_counters (
            kind TEXT PRIMARY KEY,
            day INTEGER NOT NULL,
            used INTEGER NOT NULL
        )`);
    }

    async fetch(request) {
        const action = new URL(request.url).pathname;
        if (!['/enroll', '/authorize', '/authorize-legacy'].includes(action)) return new Response(null, { status: 404 });
        const digest = await request.text();
        if (action !== '/authorize-legacy' && !digestPattern.test(digest)) return new Response(null, { status: 400 });
        const now = Math.floor(Date.now() / 1000);
        const day = Math.floor(now / secondsPerDay);
        const status = this.storage.transactionSync(() => {
            if (action === '/enroll') {
                this.sql.exec('DELETE FROM sessions WHERE expires_at <= ?', now);
                const completions = this.sql.exec(
                    'SELECT used FROM daily_counters WHERE kind = ? AND day = ?', 'completion', day
                ).toArray()[0]?.used ?? 0;
                if (completions >= dailyCompletionLimit || !this.tryIncrement('enrollment', day, dailyEnrollmentLimit)) return 429;
                this.sql.exec('INSERT INTO sessions VALUES (?, ?)', digest, now + sessionSeconds);
                return 204;
            }

            if (action === '/authorize' && !this.sql.exec(
                'SELECT 1 FROM sessions WHERE digest = ? AND expires_at > ?', digest, now
            ).toArray().length) return 401;
            return this.tryIncrement('completion', day, dailyCompletionLimit) ? 204 : 429;
        });
        return new Response(null, { status });
    }

    tryIncrement(kind, day, limit) {
        return this.sql.exec(`INSERT INTO daily_counters VALUES (?, ?, 1)
            ON CONFLICT (kind) DO UPDATE SET
                day = excluded.day,
                used = CASE WHEN daily_counters.day = excluded.day THEN daily_counters.used + 1 ELSE 1 END
            WHERE daily_counters.day <> excluded.day OR daily_counters.used < ?
            RETURNING used`, kind, day, limit).toArray().length === 1;
    }
}
