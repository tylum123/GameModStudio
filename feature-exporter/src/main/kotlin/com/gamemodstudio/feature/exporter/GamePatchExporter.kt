package com.gamemodstudio.feature.exporter

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import java.io.File

/**
 * Exports translations into MTool-compatible ManualTransFile.json,
 * applies direct patches to PC game folders, or prepares APK repackaging.
 */
interface GamePatchExporter {
    suspend fun exportManualTransJson(entries: List<TranslationEntry>, outputFile: File)
    suspend fun applyFolderPatch(
        workspaceDir: File,
        entries: List<TranslationEntry>,
        moddedValues: List<GameValueRecord>,
        outputDir: File
    )
}
