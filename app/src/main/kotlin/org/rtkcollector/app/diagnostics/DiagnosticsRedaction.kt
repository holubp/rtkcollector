package org.rtkcollector.app.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val AUTHORIZATION_REGEX = Regex("(?i)Authorization:\\s*\\S+(?:\\s+\\S+)?")
private const val SECRET_KEYS = "password|passwd|pwd|token|secret|sourcePassword|access_token|refresh_token"
private const val SECRET_VALUE = "(?:\"(?:\\\\.|[^\"\\\\])*(?:\"|$)|'(?:\\\\.|[^'\\\\])*(?:'|$)|[^\\s,;}]+)"
private val SECRET_ASSIGNMENT_REGEX = Regex("(?i)\\b($SECRET_KEYS)\\s*[:=]\\s*$SECRET_VALUE")
private val JSON_SECRET_REGEX = Regex("(?i)([\"'](?:$SECRET_KEYS|authorization)[\"']\\s*:\\s*)$SECRET_VALUE")
private val NTRIP_URL_CREDENTIALS_REGEX = Regex("(?i)((?:ntrips?|https?)://)[^:@/\\s]+:[^@/\\s]+@")
private val SOURCE_PASSWORD_REGEX = Regex("(?m)\\bSOURCE[ \\t]+\\S+|(?i:\\bSOURCE[ \\t]+\\S+(?=[ \\t]+/))")
private val SECRET_CONTAINER = Regex("(?i)\\b[\\w-]*(?:passwords|secrets|credentials|tokens)[\"']?\\s*[:=]")
private val ENCODED_SECRET = Regex("(?i)password|passwd|pwd|token|secret|authorization")
private val SECRET_KEY_PARTS = listOf("password", "passwd", "token", "secret", "authorization", "credential")
private val EXACT_SECRET_KEYS = setOf("pwd", "pass", "username", "user", "apikey", "api_key", "privatekey", "private_key")

internal fun redactDiagnosticText(text: String): String {
    return normalizeDiagnosticJsonValue(text, 0)
}

internal fun isDiagnosticSecretKey(key: String): Boolean {
    val normalized = key.lowercase(Locale.ROOT)
    return SECRET_KEY_PARTS.any { it in normalized } || normalized in EXACT_SECRET_KEYS
}

internal const val DIAGNOSTIC_REDACTION_DEPTH = 8

internal fun normalizeDiagnosticJsonValue(text: String, depth: Int): String {
    if (depth > DIAGNOSTIC_REDACTION_DEPTH) return "<omitted>"
    val normalized = runCatching {
        when (text.firstOrNull { !it.isWhitespace() }) {
            '{' -> sanitizeJson(JSONObject(text), depth).toString()
            '[' -> sanitizeJson(JSONArray(text), depth).toString()
            else -> redactPlainText(text)
        }
    }.getOrElse { redactPlainText(text) }
    return normalized
}

private fun redactPlainText(text: String): String {
    // Every pattern needs a key separator, the SOURCE verb, or an escaped quote.
    if (':' !in text && '=' !in text && !text.contains("SOURCE", ignoreCase = true) && !text.contains("\\\"")) {
        return text
    }
    if (SECRET_CONTAINER.containsMatchIn(text) || (text.contains("\\\"") && ENCODED_SECRET.containsMatchIn(text))) {
        return "<credential-bearing diagnostic content omitted>"
    }
    return text
        .replace(SOURCE_PASSWORD_REGEX, "SOURCE <redacted>")
        .replace(AUTHORIZATION_REGEX, "Authorization: <redacted>")
        .replace(JSON_SECRET_REGEX) { "${it.groupValues[1]}\"<redacted>\"" }
        .replace(SECRET_ASSIGNMENT_REGEX) { match ->
            "${match.groupValues[1]}=<redacted>"
        }
        .replace(NTRIP_URL_CREDENTIALS_REGEX) { match ->
            "${match.groupValues[1]}<redacted>@"
        }
}

private fun sanitizeJson(value: Any, depth: Int): Any {
    if (depth > DIAGNOSTIC_REDACTION_DEPTH) return "<omitted>"
    return when (value) {
        is JSONObject -> value.also {
            value.keys().forEach { key ->
                val original = value.get(key)
                val safe = if (isDiagnosticSecretKey(key)) "<redacted>" else sanitizeJson(original, depth + 1)
                if (safe !== original) value.put(key, safe)
            }
        }
        is JSONArray -> value.also {
            for (index in 0 until value.length()) {
                val original = value.get(index)
                val safe = sanitizeJson(original, depth + 1)
                if (safe !== original) value.put(index, safe)
            }
        }
        is String -> normalizeDiagnosticJsonValue(value, depth + 1)
        else -> value
    }
}
