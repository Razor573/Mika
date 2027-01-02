Change one setting in Mika's settings registry and return the verified old and new values. Always find the exact ID with settings_search/settings_list and read its current value with settings_get before writing. Never guess setting IDs or values.

Normal and non-destructive secret changes apply immediately after validation. Destructive or costly changes (clearing memory/workspaces, removing providers/MCP servers/personas/schedules/plugins, unbinding channels, unblocking apps, enabling priority billing or remote access) automatically pause for explicit user confirmation in chat before changing anything. Read-only settings and guardrails (such as disabling safety confirmations) are always blocked.

Secret rule: never echo any API key, token, or password into chat—not even partially. Report only "key set" or "key replaced". After every change, report the setting name, old value, new value, and whether it takes effect immediately, on the next task, or after restart.
