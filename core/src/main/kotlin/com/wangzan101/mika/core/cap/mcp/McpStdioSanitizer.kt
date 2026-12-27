package com.wangzan101.mika.core.cap.mcp

/**
 * Runtime launch sanitizers for stdio MCP servers.
 *
 * Encodes source-level fixes for known preset/launcher classes of bugs so both fresh installs
 * and existing saved preset snapshots launch cleanly:
 * - `@modelcontextprotocol/server-everything` accepts ONLY a transport name
 *   (`stdio`, `sse`, `streamableHttp`), never a workspace directory like `/workspace`.
 *   Any unrecognised positional argument falls back to `stdio`.
 * - `@modelcontextprotocol/server-postgres` reads the database URL from `argv[2]`, not
 *   `process.env.DATABASE_URL`. To keep the secret strictly out of `argv`/logs/config,
 *   launch through `/bin/sh -c 'exec "$1" "$DATABASE_URL"' _ <bin>` when `DATABASE_URL`
 *   is provided in the environment and no positional URL argument was supplied.
 * - `mergeLaunchEnvironment` merges package runtime paths (`PYTHONPATH`, `NODE_PATH`)
 *   with preset environment variables without clobbering existing entries.
 */
object McpStdioSanitizer {
    val EVERYTHING_TRANSPORTS = setOf("stdio", "sse", "streamableHttp")

    private val PATH_MERGE_VARS = setOf("PYTHONPATH", "NODE_PATH")

    fun sanitizeArgv(
        presetId: String?,
        argv: List<String>,
        environment: Map<String, String> = emptyMap(),
    ): List<String> {
        if (argv.isEmpty()) return argv
        val binName = argv.first().substringAfterLast('/')

        // Everything preset: only transport names are valid positional args; non-transport args
        // such as `/workspace` (from older saved snapshots or misconfigured commands) crash with
        // "Unknown transport: /workspace" -> fall back to `stdio`.
        if (presetId == "everything" || binName == "mcp-server-everything") {
            if (argv.size == 1) return argv
            val transport = argv[1].takeIf { it in EVERYTHING_TRANSPORTS } ?: "stdio"
            return listOf(argv.first(), transport)
        }

        // PostgreSQL preset: secret connection string stays in env (`DATABASE_URL`), never in argv.
        if ((presetId == "postgres" || binName == "mcp-server-postgres") &&
            argv.size == 1 &&
            !environment["DATABASE_URL"].isNullOrBlank()
        ) {
            return listOf("/bin/sh", "-c", "exec \"\$1\" \"\$DATABASE_URL\"", "_", argv.first())
        }

        return argv
    }

    /**
     * Merge package-provisioned environment (e.g. `PYTHONPATH` for PyPI, `NODE_PATH` for npm)
     * with preset-resolved environment. Path-list variables prepend package paths before any
     * existing entries without clobbering or duplicating them.
     */
    fun mergeEnvironment(
        packageEnv: Map<String, String>,
        presetEnv: Map<String, String>,
    ): Map<String, String> {
        if (packageEnv.isEmpty()) return presetEnv
        if (presetEnv.isEmpty()) return packageEnv
        val out = LinkedHashMap<String, String>(packageEnv.size + presetEnv.size)
        out.putAll(packageEnv)
        presetEnv.forEach { (k, v) ->
            val existing = out[k]
            out[k] = if (k in PATH_MERGE_VARS && !existing.isNullOrBlank() && v.isNotBlank()) {
                val parts = (existing.split(':') + v.split(':')).filter { it.isNotBlank() }.distinct()
                parts.joinToString(":")
            } else {
                v
            }
        }
        return out
    }
}
