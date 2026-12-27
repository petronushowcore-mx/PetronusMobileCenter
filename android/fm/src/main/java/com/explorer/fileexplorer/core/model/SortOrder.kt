/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC: none (as in upstream).
 */
package com.explorer.fileexplorer.core.model

enum class SortField {
    NAME, SIZE, DATE, TYPE
}

enum class SortDirection {
    ASCENDING, DESCENDING
}

data class SortOrder(
    val field: SortField = SortField.NAME,
    val direction: SortDirection = SortDirection.ASCENDING,
    val foldersFirst: Boolean = true,
)

enum class ViewMode {
    LIST, GRID
}

enum class FileColumn(val label: String) {
    SIZE("Size"),
    DATE("Modified"),
    TYPE("Type"),
    ;

    companion object {
        val DEFAULT_VISIBLE_COLUMNS: Set<FileColumn> = setOf(SIZE, DATE)
    }
}
