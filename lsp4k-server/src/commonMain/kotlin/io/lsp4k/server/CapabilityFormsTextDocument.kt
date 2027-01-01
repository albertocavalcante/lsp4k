package io.lsp4k.server

import io.lsp4k.protocol.DeclarationOptions
import io.lsp4k.protocol.DeclarationRegistrationOptions
import io.lsp4k.protocol.DefinitionOptions
import io.lsp4k.protocol.DocumentColorOptions
import io.lsp4k.protocol.DocumentColorRegistrationOptions
import io.lsp4k.protocol.DocumentHighlightOptions
import io.lsp4k.protocol.DocumentSymbolOptions
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.Either3
import io.lsp4k.protocol.FoldingRangeOptions
import io.lsp4k.protocol.FoldingRangeRegistrationOptions
import io.lsp4k.protocol.HoverOptions
import io.lsp4k.protocol.ImplementationOptions
import io.lsp4k.protocol.ImplementationRegistrationOptions
import io.lsp4k.protocol.ReferencesOptions
import io.lsp4k.protocol.SelectionRangeOptions
import io.lsp4k.protocol.SelectionRangeRegistrationOptions
import io.lsp4k.protocol.TextDocumentSyncOptions
import io.lsp4k.protocol.TypeDefinitionOptions
import io.lsp4k.protocol.TypeDefinitionRegistrationOptions

/** Advertises text document sync with the given [options] instead of the [ServerCapabilitiesBuilder.textDocumentSync] kind shorthand. */
public fun ServerCapabilitiesBuilder.provideTextDocumentSync(options: TextDocumentSyncOptions) {
    forms.textDocumentSync = Either.right(options)
}

/** Advertises `textDocument/hover` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideHover(options: HoverOptions) {
    forms.hover = Either.right(options)
}

/** Advertises `textDocument/declaration` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDeclaration(options: DeclarationOptions) {
    forms.declaration = Either3.second(options)
}

/** Advertises `textDocument/declaration` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideDeclaration(registration: DeclarationRegistrationOptions) {
    forms.declaration = Either3.third(registration)
}

/** Advertises `textDocument/definition` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDefinition(options: DefinitionOptions) {
    forms.definition = Either.right(options)
}

/** Advertises `textDocument/typeDefinition` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideTypeDefinition(options: TypeDefinitionOptions) {
    forms.typeDefinition = Either3.second(options)
}

/** Advertises `textDocument/typeDefinition` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideTypeDefinition(registration: TypeDefinitionRegistrationOptions) {
    forms.typeDefinition = Either3.third(registration)
}

/** Advertises `textDocument/implementation` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideImplementation(options: ImplementationOptions) {
    forms.implementation = Either3.second(options)
}

/** Advertises `textDocument/implementation` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideImplementation(registration: ImplementationRegistrationOptions) {
    forms.implementation = Either3.third(registration)
}

/** Advertises `textDocument/references` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideReferences(options: ReferencesOptions) {
    forms.references = Either.right(options)
}

/** Advertises `textDocument/documentHighlight` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDocumentHighlight(options: DocumentHighlightOptions) {
    forms.documentHighlight = Either.right(options)
}

/** Advertises `textDocument/documentSymbol` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDocumentSymbol(options: DocumentSymbolOptions) {
    forms.documentSymbol = Either.right(options)
}

/** Advertises `textDocument/documentColor` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideDocumentColor(options: DocumentColorOptions) {
    forms.color = Either3.second(options)
}

/** Advertises `textDocument/documentColor` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideDocumentColor(registration: DocumentColorRegistrationOptions) {
    forms.color = Either3.third(registration)
}

/** Advertises `textDocument/foldingRange` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideFoldingRange(options: FoldingRangeOptions) {
    forms.foldingRange = Either3.second(options)
}

/** Advertises `textDocument/foldingRange` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideFoldingRange(registration: FoldingRangeRegistrationOptions) {
    forms.foldingRange = Either3.third(registration)
}

/** Advertises `textDocument/selectionRange` with the given [options] instead of the boolean flag. */
public fun ServerCapabilitiesBuilder.provideSelectionRange(options: SelectionRangeOptions) {
    forms.selectionRange = Either3.second(options)
}

/** Advertises `textDocument/selectionRange` as a registration with the given [registration] options (selector and id). */
public fun ServerCapabilitiesBuilder.provideSelectionRange(registration: SelectionRangeRegistrationOptions) {
    forms.selectionRange = Either3.third(registration)
}
