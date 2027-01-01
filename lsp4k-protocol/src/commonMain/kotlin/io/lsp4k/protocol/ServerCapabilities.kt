package io.lsp4k.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Defines how the host (editor) should sync document changes to the language server.
 */
@Serializable(with = TextDocumentSyncKindSerializer::class)
public enum class TextDocumentSyncKind(
    public val value: Int,
) {
    /**
     * Documents should not be synced at all.
     */
    None(0),

    /**
     * Documents are synced by always sending the full content of the document.
     */
    Full(1),

    /**
     * Documents are synced by sending the full content on open.
     * After that only incremental updates to the document are sent.
     */
    Incremental(2),

    ;

    public companion object {
        public fun fromValue(value: Int): TextDocumentSyncKind =
            entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException("Unknown TextDocumentSyncKind: $value")
    }
}

/**
 * Serializer for TextDocumentSyncKind that encodes/decodes as integer.
 */
public object TextDocumentSyncKindSerializer : IntEnumSerializer<TextDocumentSyncKind>(
    "TextDocumentSyncKind",
    TextDocumentSyncKind::fromValue,
    { it.value },
)

/**
 * Completion options.
 */
@Serializable
public data class CompletionOptions(
    /**
     * The additional characters, beyond the defaults provided by the client, that trigger completion.
     */
    val triggerCharacters: List<String>? = null,
    /**
     * The list of all possible characters that commit a completion.
     */
    val allCommitCharacters: List<String>? = null,
    /**
     * The server provides support to resolve additional information for a completion item.
     */
    val resolveProvider: Boolean? = null,
    /**
     * The server supports the following `CompletionItem` specific capabilities.
     *
     * @since 3.17.0
     */
    val completionItem: ServerCompletionItemOptions? = null,
    /**
     * Whether the server supports work done progress.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Completion item specific server options.
 *
 * @since 3.18.0
 */
@Serializable
public data class ServerCompletionItemOptions(
    /**
     * The server has support for completion item label details (see also `CompletionItemLabelDetails`)
     * when receiving a completion item in a resolve call.
     *
     * @since 3.17.0
     */
    val labelDetailsSupport: Boolean? = null,
)

/**
 * Signature help options.
 */
@Serializable
public data class SignatureHelpOptions(
    /**
     * The characters that trigger signature help automatically.
     */
    val triggerCharacters: List<String>? = null,
    /**
     * List of characters that re-trigger signature help.
     */
    val retriggerCharacters: List<String>? = null,
    /**
     * Whether the server supports work done progress.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Server capabilities for a text document sync.
 */
@Serializable
public data class TextDocumentSyncOptions(
    /**
     * Open and close notifications are sent to the server.
     */
    val openClose: Boolean? = null,
    /**
     * Change notifications are sent to the server.
     */
    val change: TextDocumentSyncKind? = null,
    /**
     * Will save notifications are sent to the server.
     */
    val willSave: Boolean? = null,
    /**
     * Will save wait until requests are sent to the server.
     */
    val willSaveWaitUntil: Boolean? = null,
    /**
     * Save notifications are sent to the server.
     */
    @Serializable(with = SaveSer::class)
    val save: Either<Boolean, SaveOptions>? = null,
)

/**
 * Save options.
 */
@Serializable
public data class SaveOptions(
    /**
     * The client is supposed to include the content on save.
     */
    val includeText: Boolean? = null,
)

/**
 * Hover options.
 */
@Serializable
public data class HoverOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Definition options.
 */
@Serializable
public data class DefinitionOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Declaration options.
 */
@Serializable
public data class DeclarationOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Type definition options.
 */
@Serializable
public data class TypeDefinitionOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Implementation options.
 */
@Serializable
public data class ImplementationOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * References options.
 */
@Serializable
public data class ReferencesOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document highlight options.
 */
@Serializable
public data class DocumentHighlightOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document symbol options.
 */
@Serializable
public data class DocumentSymbolOptions(
    /**
     * A human-readable string that is shown when multiple outlines trees
     * are shown for the same document.
     */
    val label: String? = null,
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Code action options.
 */
@Serializable
public data class CodeActionOptions(
    /**
     * CodeActionKinds that this server may return.
     */
    val codeActionKinds: List<String>? = null,
    /**
     * The server provides support to resolve additional information for a code action.
     */
    val resolveProvider: Boolean? = null,
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
    /**
     * Static documentation for a class of code actions. Documentation from the provider should be shown
     * in the code actions menu if either:
     * - Code actions of `kind` are requested by the editor. In this case, the editor will show the documentation
     *   that most closely matches the requested code action kind.
     * - Any code actions of `kind` are returned by the provider.
     *
     * At most one documentation entry should be shown per provider.
     *
     * @since 3.18.0
     */
    val documentation: List<CodeActionKindDocumentation>? = null,
)

/**
 * Rename options.
 */
@Serializable
public data class RenameOptions(
    /**
     * Renames should be checked and tested before being executed.
     */
    val prepareProvider: Boolean? = null,
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Folding range options.
 */
@Serializable
public data class FoldingRangeOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Selection range options.
 */
@Serializable
public data class SelectionRangeOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document formatting options.
 */
@Serializable
public data class DocumentFormattingOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document range formatting options.
 */
@Serializable
public data class DocumentRangeFormattingOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
    /**
     * Whether the server supports formatting multiple ranges at once
     * (`textDocument/rangesFormatting`).
     */
    val rangesSupport: Boolean? = null,
)

/**
 * Document color options.
 */
@Serializable
public data class DocumentColorOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Linked editing range options.
 */
@Serializable
public data class LinkedEditingRangeOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Call hierarchy options.
 */
@Serializable
public data class CallHierarchyOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Type hierarchy options.
 */
@Serializable
public data class TypeHierarchyOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Inline value options.
 */
@Serializable
public data class InlineValueOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Moniker options.
 */
@Serializable
public data class MonikerOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Inlay hint options.
 */
@Serializable
public data class InlayHintOptions(
    /**
     * The server provides support to resolve additional information for an inlay hint item.
     */
    val resolveProvider: Boolean? = null,
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Inline completion options.
 * @since 3.18.0
 */
@Serializable
public data class InlineCompletionOptions(
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Workspace symbol options.
 */
@Serializable
public data class WorkspaceSymbolOptions(
    /**
     * The server provides support to resolve additional information for a workspace symbol.
     */
    val resolveProvider: Boolean? = null,
    /**
     * Work done progress options.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Server capabilities.
 */
@Serializable
public data class ServerCapabilities(
    /**
     * The position encoding the server picked from the encodings offered by the client.
     */
    val positionEncoding: PositionEncodingKind? = null,
    /**
     * Defines how text documents are synced.
     */
    @Serializable(with = TextDocumentSyncSer::class)
    val textDocumentSync: Either<TextDocumentSyncKind, TextDocumentSyncOptions>? = null,
    /**
     * Defines how notebook documents are synced.
     */
    @Serializable(with = NotebookDocumentSyncProviderSer::class)
    val notebookDocumentSync: Either<NotebookDocumentSyncOptions, NotebookDocumentSyncRegistrationOptions>? = null,
    /**
     * The server provides hover support.
     */
    @Serializable(with = HoverProviderSer::class)
    val hoverProvider: Either<Boolean, HoverOptions>? = null,
    /**
     * The server provides completion support.
     */
    val completionProvider: CompletionOptions? = null,
    /**
     * The server provides signature help support.
     */
    val signatureHelpProvider: SignatureHelpOptions? = null,
    /**
     * The server provides go to declaration support.
     */
    @Serializable(with = DeclarationProviderSer::class)
    val declarationProvider: Either3<Boolean, DeclarationOptions, DeclarationRegistrationOptions>? = null,
    /**
     * The server provides goto definition support.
     */
    @Serializable(with = DefinitionProviderSer::class)
    val definitionProvider: Either<Boolean, DefinitionOptions>? = null,
    /**
     * The server provides goto type definition support.
     */
    @Serializable(with = TypeDefinitionProviderSer::class)
    val typeDefinitionProvider: Either3<Boolean, TypeDefinitionOptions, TypeDefinitionRegistrationOptions>? = null,
    /**
     * The server provides goto implementation support.
     */
    @Serializable(with = ImplementationProviderSer::class)
    val implementationProvider: Either3<Boolean, ImplementationOptions, ImplementationRegistrationOptions>? = null,
    /**
     * The server provides find references support.
     */
    @Serializable(with = ReferencesProviderSer::class)
    val referencesProvider: Either<Boolean, ReferencesOptions>? = null,
    /**
     * The server provides document highlight support.
     */
    @Serializable(with = DocumentHighlightProviderSer::class)
    val documentHighlightProvider: Either<Boolean, DocumentHighlightOptions>? = null,
    /**
     * The server provides document symbol support.
     */
    @Serializable(with = DocumentSymbolProviderSer::class)
    val documentSymbolProvider: Either<Boolean, DocumentSymbolOptions>? = null,
    /**
     * The server provides code actions.
     */
    @Serializable(with = CodeActionProviderSer::class)
    val codeActionProvider: Either<Boolean, CodeActionOptions>? = null,
    /**
     * The server provides code lens.
     */
    val codeLensProvider: CodeLensOptions? = null,
    /**
     * The server provides document link support.
     */
    val documentLinkProvider: DocumentLinkOptions? = null,
    /**
     * The server provides color provider support.
     */
    @Serializable(with = ColorProviderSer::class)
    val colorProvider: Either3<Boolean, DocumentColorOptions, DocumentColorRegistrationOptions>? = null,
    /**
     * The server provides document formatting.
     */
    @Serializable(with = DocumentFormattingProviderSer::class)
    val documentFormattingProvider: Either<Boolean, DocumentFormattingOptions>? = null,
    /**
     * The server provides document range formatting.
     */
    @Serializable(with = DocumentRangeFormattingProviderSer::class)
    val documentRangeFormattingProvider: Either<Boolean, DocumentRangeFormattingOptions>? = null,
    /**
     * The server provides document formatting on typing.
     */
    val documentOnTypeFormattingProvider: DocumentOnTypeFormattingOptions? = null,
    /**
     * The server provides rename support.
     */
    @Serializable(with = RenameProviderSer::class)
    val renameProvider: Either<Boolean, RenameOptions>? = null,
    /**
     * The server provides folding provider support.
     */
    @Serializable(with = FoldingRangeProviderSer::class)
    val foldingRangeProvider: Either3<Boolean, FoldingRangeOptions, FoldingRangeRegistrationOptions>? = null,
    /**
     * The server provides execute command support.
     */
    val executeCommandProvider: ExecuteCommandOptions? = null,
    /**
     * The server provides selection range support.
     */
    @Serializable(with = SelectionRangeProviderSer::class)
    val selectionRangeProvider: Either3<Boolean, SelectionRangeOptions, SelectionRangeRegistrationOptions>? = null,
    /**
     * The server provides linked editing range support.
     */
    @Serializable(with = LinkedEditingRangeProviderSer::class)
    val linkedEditingRangeProvider: Either3<Boolean, LinkedEditingRangeOptions, LinkedEditingRangeRegistrationOptions>? = null,
    /**
     * The server provides call hierarchy support.
     */
    @Serializable(with = CallHierarchyProviderSer::class)
    val callHierarchyProvider: Either3<Boolean, CallHierarchyOptions, CallHierarchyRegistrationOptions>? = null,
    /**
     * The server provides semantic tokens support.
     */
    @Serializable(with = SemanticTokensProviderSer::class)
    val semanticTokensProvider: Either<SemanticTokensOptions, SemanticTokensRegistrationOptions>? = null,
    /**
     * The server provides moniker support.
     */
    @Serializable(with = MonikerProviderSer::class)
    val monikerProvider: Either3<Boolean, MonikerOptions, MonikerRegistrationOptions>? = null,
    /**
     * The server provides type hierarchy support.
     */
    @Serializable(with = TypeHierarchyProviderSer::class)
    val typeHierarchyProvider: Either3<Boolean, TypeHierarchyOptions, TypeHierarchyRegistrationOptions>? = null,
    /**
     * The server provides inline value support.
     */
    @Serializable(with = InlineValueProviderSer::class)
    val inlineValueProvider: Either3<Boolean, InlineValueOptions, InlineValueRegistrationOptions>? = null,
    /**
     * The server provides inline completion support.
     * @since 3.18.0
     */
    @Serializable(with = InlineCompletionProviderSer::class)
    val inlineCompletionProvider: Either<Boolean, InlineCompletionOptions>? = null,
    /**
     * The server provides inlay hints support.
     */
    @Serializable(with = InlayHintProviderSer::class)
    val inlayHintProvider: Either3<Boolean, InlayHintOptions, InlayHintRegistrationOptions>? = null,
    /**
     * The server provides diagnostic support.
     */
    @Serializable(with = DiagnosticProviderSer::class)
    val diagnosticProvider: Either<DiagnosticOptions, DiagnosticRegistrationOptions>? = null,
    /**
     * The server provides workspace symbol support.
     */
    @Serializable(with = WorkspaceSymbolProviderSer::class)
    val workspaceSymbolProvider: Either<Boolean, WorkspaceSymbolOptions>? = null,
    /**
     * Workspace specific server capabilities.
     */
    val workspace: ServerWorkspaceCapabilities? = null,
    /**
     * Experimental server capabilities.
     */
    val experimental: JsonElement? = null,
)

/**
 * Code lens options.
 */
@Serializable
public data class CodeLensOptions(
    /**
     * Code lens has a resolve provider as well.
     */
    val resolveProvider: Boolean? = null,
    /**
     * Whether the server supports work done progress.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document link options.
 */
@Serializable
public data class DocumentLinkOptions(
    /**
     * Document links have a resolve provider as well.
     */
    val resolveProvider: Boolean? = null,
    /**
     * Whether the server supports work done progress.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Document on type formatting options.
 */
@Serializable
public data class DocumentOnTypeFormattingOptions(
    /**
     * A character on which formatting should be triggered.
     */
    val firstTriggerCharacter: String,
    /**
     * More trigger characters.
     */
    val moreTriggerCharacter: List<String>? = null,
)

/**
 * Execute command options.
 */
@Serializable
public data class ExecuteCommandOptions(
    /**
     * The commands to be executed on the server.
     */
    val commands: List<String>,
    /**
     * Whether the server supports work done progress.
     */
    val workDoneProgress: Boolean? = null,
)

/**
 * Workspace specific server capabilities.
 */
@Serializable
public data class ServerWorkspaceCapabilities(
    /**
     * The server supports workspace folder.
     */
    val workspaceFolders: WorkspaceFoldersServerCapabilities? = null,
    /**
     * The server is interested in file notifications/requests.
     */
    val fileOperations: FileOperationOptions? = null,
    /**
     * The server is a provider of text document content for the listed URI schemes.
     *
     * @since 3.18.0
     */
    @Serializable(with = TextDocumentContentProviderSer::class)
    val textDocumentContent: Either<TextDocumentContentOptions, TextDocumentContentRegistrationOptions>? = null,
)

/**
 * Workspace folders server capabilities.
 */
@Serializable
public data class WorkspaceFoldersServerCapabilities(
    /**
     * The server has support for workspace folders.
     */
    val supported: Boolean? = null,
    /**
     * Whether the server wants to receive workspace folder change notifications.
     */
    @Serializable(with = ChangeNotificationsSer::class)
    val changeNotifications: Either<String, Boolean>? = null,
)

/**
 * File operation options.
 */
@Serializable
public data class FileOperationOptions(
    val didCreate: FileOperationRegistrationOptions? = null,
    val willCreate: FileOperationRegistrationOptions? = null,
    val didRename: FileOperationRegistrationOptions? = null,
    val willRename: FileOperationRegistrationOptions? = null,
    val didDelete: FileOperationRegistrationOptions? = null,
    val willDelete: FileOperationRegistrationOptions? = null,
)

/**
 * File operation registration options.
 */
@Serializable
public data class FileOperationRegistrationOptions(
    val filters: List<FileOperationFilter>,
)

/**
 * A filter to describe in which file operation requests or notifications
 * the server is interested in.
 */
@Serializable
public data class FileOperationFilter(
    /**
     * A Uri like `file` or `untitled`.
     */
    val scheme: String? = null,
    /**
     * The actual file operation pattern.
     */
    val pattern: FileOperationPattern,
)

/**
 * A pattern to describe in which file operation requests or notifications
 * the server is interested in.
 */
@Serializable
public data class FileOperationPattern(
    /**
     * The glob pattern to match.
     */
    val glob: String,
    /**
     * Whether to match files or folders.
     */
    val matches: FileOperationPatternKind? = null,
    /**
     * Additional options used during matching.
     */
    val options: FileOperationPatternOptions? = null,
)

/**
 * A pattern kind describing if a glob pattern matches a file a folder or both.
 */
@Serializable
public enum class FileOperationPatternKind {
    @SerialName("file")
    File,

    @SerialName("folder")
    Folder,
}

/**
 * Matching options for the file operation pattern.
 */
@Serializable
public data class FileOperationPatternOptions(
    /**
     * The pattern should be matched ignoring casing.
     */
    val ignoreCase: Boolean? = null,
)
