package com.wangzan101.mika.core.self

import java.util.Locale

/** Canonical root-cause classification shared across run diagnosis and connection diagnosis. */
enum class CauseClass(val wire: String) {
    Authentication("authentication"),
    Network("network"),
    ServerDown("server_down"),
    Configuration("configuration"),
    Permission("permission"),
    Timeout("timeout"),
    LauncherOrEnv("launcher_or_env"),
    Paused("paused"),
    RateLimit("rate_limit"),
    Unknown("unknown"),
}

/** Evidence strength so Mika distinguishes confirmed causes from likely causes and unknowns. */
enum class EvidenceConfidence(val wire: String) {
    Confirmed("confirmed"),
    Likely("likely"),
    Unknown("unknown"),
}

data class Classification(
    val cause: CauseClass,
    val confidence: EvidenceConfidence,
    val summary: String,
    val suggestedFix: String? = null,
    val manualAction: String? = null,
)

/**
 * Deterministic, evidence-based failure classifier for providers, MCP servers, channels,
 * scheduled tasks, phone permissions/accessibility, and paused state.
 *
 * Never echoes raw secret values; authentication issues are always phrased as
 * "key missing", "key rejected", or "sign-in required".
 */
object FailureClassifier {

    fun classify(
        errorText: String?,
        errorKind: String? = null,
        subsystem: String? = null,
        hasCredential: Boolean? = null,
        paused: Boolean = false,
    ): Classification {
        val raw = errorText.orEmpty().trim()
        val low = raw.lowercase(Locale.ROOT)
        val kindLow = errorKind.orEmpty().lowercase(Locale.ROOT)
        val subLow = subsystem.orEmpty().lowercase(Locale.ROOT)

        // 1. Paused state (hard-blocked: never auto-unpaused).
        if (paused || "mika is paused" in low || "paused" == kindLow || "pause_blocked" in low ||
            ("paused" in low && (subLow in setOf("pause", "phone", "schedules", "")))
        ) {
            return Classification(
                cause = CauseClass.Paused,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Mika is currently paused, so phone automation, helper recovery, and scheduled tasks are blocked.",
                manualAction = "Unpause manually in Settings > Pause Mika (Mika cannot unpause itself).",
            )
        }

        // 2. Launcher or runtime environment failures (especially stdio MCP presets & sandbox).
        if (isLauncherOrEnv(low, kindLow)) {
            val specific = when {
                "unknown transport" in low ->
                    "MCP stdio server rejected an invalid argument (e.g., workspace path passed instead of a transport name like stdio)."
                "modulenotfounderror" in low || "no module named" in low || "importerror" in low ->
                    "Python stdio MCP server could not import its local package (missing PYTHONPATH or incomplete package install)."
                "only-binary" in low || "no matching distribution" in low || "musllinux" in low ||
                    "cryptography" in low || "lxml" in low ->
                    "Python package install or wheel compatibility failure in the Alpine aarch64 sandbox."
                "mcp_package_consent" in low || "confirm to download" in low ->
                    "Stdio MCP package has not been approved for download yet."
                "please provide a database url as a command-line argument" in low ->
                    "PostgreSQL MCP server expects the database URL argument from DATABASE_URL."
                "slack_team_id" in low || "failed to load mysql settings" in low ->
                    "Stdio MCP server is missing required environment variable(s)."
                "mcp stdio server closed its output" in low || "not accepting input" in low ->
                    "Stdio MCP server process exited before completing the MCP handshake."
                "sandbox" in low && ("unsupported" in low || "not installed" in low || "broken" in low) ->
                    "Linux sandbox runtime required for stdio MCP servers is unavailable or broken."
                else -> "Local launcher or sandbox runtime environment error."
            }
            val fix = when {
                "unknown transport" in low ->
                    "Remove the invalid argument (such as /workspace) from the MCP server command via settings_set and re-verify through Settings connection test."
                "mcp_package_consent" in low ->
                    null
                "sandbox" in low && "network" in low ->
                    "Enable sandbox.network_allowed (requires user confirmation) via settings_set if package installation is needed."
                else ->
                    "Inspect the server command/fields via settings_get, fix configuration via settings_set if misconfigured, and re-verify through diag_connection(verify=true)."
            }
            val manual = if ("mcp_package_consent" in low) {
                "Approve the stdio package download in Settings > MCP Servers."
            } else if ("only-binary" in low || "no matching distribution" in low) {
                "This package has no prebuilt Alpine aarch64 musl wheel; use an alternative server or remote MCP endpoint."
            } else null
            return Classification(
                cause = CauseClass.LauncherOrEnv,
                confidence = if (raw.isNotEmpty()) EvidenceConfidence.Confirmed else EvidenceConfidence.Likely,
                summary = specific,
                suggestedFix = fix,
                manualAction = manual,
            )
        }

        // 3. Authentication / missing or rejected keys / OAuth sign-in.
        if ("oauth_registration_unsupported" in low || "registration_endpoint" in low) {
            return Classification(
                cause = CauseClass.Authentication,
                confidence = EvidenceConfidence.Confirmed,
                summary = "OAuth server does not provide a registration_endpoint for dynamic client registration (RFC 7591), which Mika's MCP OAuth flow requires.",
                manualAction = "Use a personal access token / bearer token instead of OAuth (for GitHub, use the built-in GitHub preset with a PAT).",
            )
        }
        if (hasCredential == false || isAuthentication(low, kindLow)) {
            val missing = hasCredential == false || "missing" in low || "not set" in low || "no api key" in low
            val oauth = "oauth" in low || "sign_in" in low || "signinexpired" in low || "needsbinding" in low ||
                "登录已失效" in raw || "重新登录" in raw || "re-bind" in low || "revoked" in low
            val summary = when {
                oauth -> "OAuth sign-in or channel binding is missing, expired, or revoked."
                missing -> "API key or credential is missing (key missing)."
                else -> "Authentication failed (key rejected or lacks permission)."
            }
            return Classification(
                cause = CauseClass.Authentication,
                confidence = EvidenceConfidence.Confirmed,
                summary = summary,
                suggestedFix = if (!oauth) "Set or replace the credential via settings_set (never echo the key) and re-verify." else null,
                manualAction = if (oauth) "Re-authenticate or re-bind manually in Settings (OAuth/QR flows cannot run in chat)." else null,
            )
        }

        // 4. Rate limit / quota / budget exceeded.
        if (isRateLimit(low, kindLow)) {
            return Classification(
                cause = CauseClass.RateLimit,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Provider rate limit, quota, or daily budget was exceeded.",
                suggestedFix = "Wait for cooldown or switch to a configured fallback provider/model via settings_set.",
            )
        }

        // 5. Permissions / Accessibility / Helper / Alarm / Battery.
        if (isPermission(low, kindLow, subLow)) {
            return Classification(
                cause = CauseClass.Permission,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Required Android permission or system service (accessibility, helper, exact alarm, or notification access) is off or restricted.",
                manualAction = "Grant or re-enable the missing permission/service in Settings > Permissions or Android System Settings.",
            )
        }

        // 6. Timeout.
        if (isTimeout(low, kindLow)) {
            return Classification(
                cause = CauseClass.Timeout,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Operation or handshake timed out before receiving a response.",
                suggestedFix = "Check network/proxy settings or increase the server/model timeout via settings_set if the server is slow to start.",
            )
        }

        // 7. Configuration error (invalid URL, model not found, bad effort/tier, invalid header/region, tool schema).
        if (isConfiguration(low, kindLow)) {
            val isSchema = "tool_schema_excluded" in low || "function_declarations" in low || "unknown name" in low || "cannot find field" in low
            return Classification(
                cause = CauseClass.Configuration,
                confidence = EvidenceConfidence.Confirmed,
                summary = if (isSchema) {
                    "An MCP or external tool schema was rejected by the model provider (unsupported JSON Schema field or format)."
                } else {
                    "Configuration value is invalid or rejected by the target (URL, model ID, reasoning effort, service tier, region, or required field)."
                },
                suggestedFix = if (isSchema) {
                    "Inspect the offending MCP server via diag_connection or disable/filter it via settings_set."
                } else {
                    "Inspect the relevant setting via settings_get and correct it via settings_set."
                },
            )
        }

        // 8. Remote server error (5xx / stream cut).
        if (isServerDown(low, kindLow)) {
            return Classification(
                cause = CauseClass.ServerDown,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Remote provider or MCP server returned a server-side error (5xx) or dropped the stream.",
                manualAction = "Wait for the remote service to recover, or switch to another configured provider/fallback.",
            )
        }

        // 9. Network / DNS / Proxy / Connection refused.
        if (isNetwork(low, kindLow)) {
            return Classification(
                cause = CauseClass.Network,
                confidence = EvidenceConfidence.Confirmed,
                summary = "Network, DNS, TLS, or proxy connection failed before reaching the target.",
                suggestedFix = "Check network.proxy via settings_get (clear or fix a broken proxy via settings_set) or check device internet access.",
            )
        }

        return Classification(
            cause = CauseClass.Unknown,
            confidence = EvidenceConfidence.Unknown,
            summary = if (raw.isEmpty()) "No error details recorded." else "Unclassified failure; inspect logs and run details for more evidence.",
        )
    }

    private fun isLauncherOrEnv(low: String, kind: String): Boolean =
        "unknown transport" in low ||
            "modulenotfounderror" in low ||
            "no module named" in low ||
            "importerror" in low ||
            "enoent" in low ||
            "command not found" in low ||
            "exec format error" in low ||
            "mcp_package_" in low && "mcp_package_network" !in low ||
            "only-binary" in low ||
            "no matching distribution" in low ||
            "musllinux" in low ||
            "mcp stdio server closed its output" in low ||
            "mcp stdio process is not accepting input" in low ||
            "stdio mcp servers are not available" in low ||
            "please provide a database url as a command-line argument" in low ||
            "slack_team_id" in low ||
            "failed to load mysql settings" in low ||
            ("sandbox" in low && ("broken" in low || "unsupported" in low || "not_installed" in low || "not installed" in low)) ||
            "launcher" in kind

    private fun isAuthentication(low: String, kind: String): Boolean =
        "401" in low || "403" in low ||
            "unauthorized" in low || "forbidden" in low ||
            "unauthenticated" in low || "permission_denied" in low ||
            "invalid_api_key" in low || "invalid api key" in low ||
            "incorrect api key" in low || "api key" in low && ("invalid" in low || "missing" in low || "expired" in low || "rejected" in low || "无效" in low) ||
            "key missing" in low || "key rejected" in low ||
            "oauth_login_required" in low || "oauth_timeout" in low || "oauth_no_token" in low ||
            "signinexpired" in low || "登录已失效" in low || "重新登录" in low ||
            "needsbinding" in low || "credentialrejected" in low || "revoked" in low ||
            "invalid_grant" in low || "service account" in low && ("invalid" in low || "missing" in low || "parse" in low) ||
            kind == "auth" || kind == "authentication"

    private fun isRateLimit(low: String, kind: String): Boolean =
        "429" in low || "rate limit" in low || "ratelimit" in low || "too many requests" in low ||
            "quota" in low || "resource_exhausted" in low || "额度" in low || "预算已用完" in low ||
            "请求太频繁" in low || kind == "rate_limit" || kind == "quota"

    private fun isPermission(low: String, kind: String, sub: String): Boolean =
        "accessibility" in low && ("off" in low || "disabled" in low || "not running" in low || "denied" in low) ||
            "无障碍" in low || "exact alarm" in low || "exact_alarm" in low ||
            "notification_listener" in low || "restricted_settings" in low ||
            "background_restricted" in low || "securityexception" in low ||
            (sub == "permissions" && ("off" in low || "missing" in low || "denied" in low)) ||
            kind == "permission"

    private fun isTimeout(low: String, kind: String): Boolean =
        "timed out" in low || "timeout" in low || "did not answer" in low && "in time" in low ||
            "did not connect within" in low || "deadline_exceeded" in low || "etimedout" in low ||
            kind == "timeout"

    private fun isConfiguration(low: String, kind: String): Boolean =
        "invalid url" in low || "http is only allowed" in low || "host is not allowed" in low ||
            "command is required" in low || "missing required preset field" in low ||
            "undeclared field" in low || "unclosed quote" in low ||
            "model not found" in low || "unknown model" in low || "404" in low ||
            "reasoningeffortrejected" in low || "思考强度" in low ||
            "servicetierrejected" in low || "响应速度" in low ||
            "illegalheader" in low || "请求头含有无法使用的字符" in low ||
            "contexttoolong" in low || "超出模型上下文" in low ||
            "invalid location" in low || "project_id" in low && "missing" in low ||
            "tool_schema_excluded" in low || "function_declarations" in low ||
            ("unknown name" in low && "cannot find field" in low) ||
            kind == "configuration" || kind == "config"

    private fun isServerDown(low: String, kind: String): Boolean =
        "500" in low || "502" in low || "503" in low || "504" in low ||
            "internal server error" in low || "bad gateway" in low || "service unavailable" in low ||
            "gateway timeout" in low || "streamcut" in low || "连接就被断开" in low ||
            kind == "server" || kind == "server_down"

    private fun isNetwork(low: String, kind: String): Boolean =
        "unknownhostexception" in low || "connectexception" in low || "connection refused" in low ||
            "failed to connect" in low || "unable to resolve host" in low ||
            "connection reset" in low || "broken pipe" in low || "unreachable" in low ||
            "econnrefused" in low || "enotfound" in low || "eai_again" in low ||
            "noroutetohost" in low || "network is unreachable" in low ||
            "sslhandshake" in low || "certificate" in low || "proxy" in low ||
            "网络连接失败" in low || "mcp_package_network" in low ||
            "socketexception" in low || "eofexception" in low ||
            kind == "network"
}
