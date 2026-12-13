package com.wangzan101.mika.files.ui

import com.wangzan101.mika.settings.DeviceDirectory

/** A system folder grant as the page shows it. [location] is the shared-storage path when the system reports one. */
internal data class FolderGrantInfo(val uri: String, val name: String, val location: String?, val available: Boolean, val writable: Boolean)

/** One folder on the page: a system grant, a saved path, or both for the same folder. */
internal data class DirectoryRow(
    val name: String, val location: String?, val recursive: Boolean, val readable: Boolean, val writable: Boolean,
    val grantUri: String?, val savedPath: String?,
)

/**
 * Saved folders in the order they were added, each joined with the grant for the same location; then grants
 * with no saved path (SD cards, cloud providers). A saved folder without a grant is readable only while the
 * phone helper reads it ([helperReads]).
 */
internal fun directoryRows(
    grants: List<FolderGrantInfo>, saved: List<DeviceDirectory>,
    helperReads: (String) -> Boolean, canonical: (String) -> String,
): List<DirectoryRow> {
    val byLocation = grants.filter { it.location != null }.associateBy { canonical(it.location!!) }
    val joined = mutableSetOf<String>()
    val rows = saved.map { d ->
        val helper = d.allowed && helperReads(d.path)
        val grant = byLocation[canonical(d.path)]
        if (grant == null) DirectoryRow(d.name, d.path, d.allowed && d.includeSubdirectories, helper, false, null, d.path)
        else {
            joined += grant.uri
            DirectoryRow(d.name, d.path, true, grant.available || helper, grant.available && grant.writable, grant.uri, d.path)
        }
    }
    return rows + grants.filter { it.uri !in joined }.map {
        DirectoryRow(it.name, it.location, true, it.available, it.available && it.writable, it.uri, null)
    }
}
