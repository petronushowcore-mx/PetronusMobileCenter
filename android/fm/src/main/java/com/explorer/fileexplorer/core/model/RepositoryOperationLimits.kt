/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC: none (as in upstream).
 */
package com.explorer.fileexplorer.core.model

/** Safety bounds shared by remote recursive operations. */
object RepositoryOperationLimits {
    const val MAX_NETWORK_TRAVERSAL_ENTRIES: Int = 100_000
    const val MAX_NETWORK_TRAVERSAL_DEPTH: Int = 64
    const val MAX_NETWORK_SEARCH_RESULTS: Int = 10_000
    const val MAX_NETWORK_CHECKSUM_BYTES: Long = 2L * 1024L * 1024L * 1024L
}
