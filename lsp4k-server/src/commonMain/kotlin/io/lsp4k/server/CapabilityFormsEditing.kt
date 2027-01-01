package io.lsp4k.server

import io.lsp4k.protocol.CodeActionOptions
import io.lsp4k.protocol.DocumentFormattingOptions
import io.lsp4k.protocol.DocumentRangeFormattingOptions
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.RenameOptions
import io.lsp4k.protocol.WorkspaceSymbolOptions

/** Advertises `textDocument/codeAction` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideCodeAction(options: CodeActionOptions) {
    forms.codeAction = Either.right(options)
}

/** Advertises `textDocument/formatting` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDocumentFormatting(options: DocumentFormattingOptions) {
    forms.documentFormatting = Either.right(options)
}

/** Advertises `textDocument/rangeFormatting` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDocumentRangeFormatting(options: DocumentRangeFormattingOptions) {
    forms.documentRangeFormatting = Either.right(options)
}

/** Advertises `textDocument/rename` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideRename(options: RenameOptions) {
    forms.rename = Either.right(options)
}

/** Advertises `workspace/symbol` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideWorkspaceSymbol(options: WorkspaceSymbolOptions) {
    forms.workspaceSymbol = Either.right(options)
}
