Read one setting from Mika's settings registry by its exact ID (from settings_search or settings_list).

Returns the setting's current value, description, type, allowed choices or range, sensitivity, effect timing, and read-only reason if applicable. Always call settings_get to inspect the current value before changing a setting. Secrets are never returned—only whether a key or token is set.
