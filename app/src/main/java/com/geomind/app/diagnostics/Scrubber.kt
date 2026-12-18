package com.geomind.app.diagnostics

import java.text.Normalizer

/** Intentionally conservative. Users must inspect names and other unstructured PII before retaining any sample. */
internal object Scrubber {
    private val secrets = Regex("""(?i)(验证码|动态码|一次性口令|密码|verification\s*code|one.time.password|\botp\b|bearer\s+|api[_ -]?key|access[_ -]?token|secret[_ -]?key|authorization\s*:)""")
    private val links = Regex("""(?i)(?:https?://|www\.)\S+|[\w.+-]+@[\w.-]+\.[a-z]{2,}|@[\p{L}\p{N}_-]+""")
    private val numbers = Regex("""(?i)(?:[a-z]?\d+[-－]){2}\d+|(?:\+?86[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}|(?:\d{4}[ -]){2,}\d{4}|\d{4,}|[A-Za-z0-9_/-]{18,}""")
    fun clean(text: String): String {
        val s = Normalizer.normalize(text.take(5000), Normalizer.Form.NFKC)
        if (secrets.containsMatchIn(s)) return "〔含验证码或凭据，整段隐藏〕"
        return numbers.replace(links.replace(s, "〔隐去〕"), "〔隐去〕").take(4500)
    }
}
