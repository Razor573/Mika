List Mika's settings from the settings registry, optionally filtered by category (models, credentials, mcp, schedules, phone, access, appearance, language, capsule, voice, calls, channels, proactive, memory, personas, search, network, sandbox, plugins, updates, developer).

Returns each setting's ID, name, category, type, sensitivity (normal, sensitive, destructive, read_only), effect timing, and current value. Secrets are never returned—only status such as "set" or "not set". Use settings_search to find a specific setting quickly, and settings_get to read full details before changing it.
