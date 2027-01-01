package io.lsp4k.server

import io.kotest.matchers.shouldBe
import io.lsp4k.protocol.CallHierarchyRegistrationOptions
import io.lsp4k.protocol.CodeActionKind
import io.lsp4k.protocol.CodeActionOptions
import io.lsp4k.protocol.DefinitionOptions
import io.lsp4k.protocol.DiagnosticOptions
import io.lsp4k.protocol.DiagnosticRegistrationOptions
import io.lsp4k.protocol.DocumentFormattingOptions
import io.lsp4k.protocol.DocumentHighlightOptions
import io.lsp4k.protocol.DocumentRangeFormattingOptions
import io.lsp4k.protocol.DocumentSymbolOptions
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.Either3
import io.lsp4k.protocol.FoldingRangeOptions
import io.lsp4k.protocol.FoldingRangeRegistrationOptions
import io.lsp4k.protocol.HoverOptions
import io.lsp4k.protocol.InlineCompletionOptions
import io.lsp4k.protocol.NotebookDocumentSyncOptions
import io.lsp4k.protocol.NotebookDocumentSyncRegistrationOptions
import io.lsp4k.protocol.ReferencesOptions
import io.lsp4k.protocol.RenameOptions
import io.lsp4k.protocol.SaveOptions
import io.lsp4k.protocol.SemanticTokensLegend
import io.lsp4k.protocol.SemanticTokensOptions
import io.lsp4k.protocol.SemanticTokensRegistrationOptions
import io.lsp4k.protocol.TextDocumentFilter
import io.lsp4k.protocol.TextDocumentSyncKind
import io.lsp4k.protocol.TextDocumentSyncOptions
import io.lsp4k.protocol.WorkspaceSymbolOptions
import kotlin.test.Test

/** The boolean flags, options forms and registration forms of [ServerCapabilitiesBuilder]. */
class CapabilityFormsTest {
    private val selector = listOf(TextDocumentFilter(language = "kotlin"))
    private val legend = SemanticTokensLegend(tokenTypes = listOf("class"), tokenModifiers = emptyList())

    @Test
    fun `boolean flag advertises the boolean form`() {
        val config = languageServer { capabilities { foldingRangeProvider = true } }
        config.capabilities.foldingRangeProvider shouldBe Either3.first(true)
        config.capabilities.selectionRangeProvider shouldBe null
    }

    @Test
    fun `options form replaces the boolean flag`() {
        val options = FoldingRangeOptions(workDoneProgress = true)
        val config =
            languageServer {
                capabilities {
                    foldingRangeProvider = true
                    provideFoldingRange(options)
                }
            }
        config.capabilities.foldingRangeProvider shouldBe Either3.second(options)
    }

    @Test
    fun `registration form carries selector and id`() {
        val config =
            languageServer {
                capabilities {
                    provideFoldingRange(FoldingRangeRegistrationOptions(documentSelector = selector, id = "fold"))
                    provideCallHierarchy(CallHierarchyRegistrationOptions(documentSelector = null))
                }
            }
        config.capabilities.foldingRangeProvider shouldBe
            Either3.third(FoldingRangeRegistrationOptions(documentSelector = selector, id = "fold"))
        config.capabilities.callHierarchyProvider shouldBe Either3.third(CallHierarchyRegistrationOptions(documentSelector = null))
    }

    @Test
    fun `semantic tokens diagnostics and notebook sync support both forms`() {
        val plain =
            languageServer {
                capabilities {
                    semanticTokensProvider = SemanticTokensOptions(legend = legend)
                    diagnosticProvider = DiagnosticOptions(interFileDependencies = false, workspaceDiagnostics = false)
                    notebookDocumentSync = NotebookDocumentSyncOptions(notebookSelector = emptyList())
                }
            }
        plain.capabilities.semanticTokensProvider shouldBe Either.left(SemanticTokensOptions(legend = legend))
        plain.capabilities.diagnosticProvider shouldBe
            Either.left(DiagnosticOptions(interFileDependencies = false, workspaceDiagnostics = false))
        plain.capabilities.notebookDocumentSync shouldBe Either.left(NotebookDocumentSyncOptions(notebookSelector = emptyList()))

        val registered =
            languageServer {
                capabilities {
                    provideSemanticTokens(SemanticTokensRegistrationOptions(documentSelector = null, legend = legend))
                    provideDiagnostics(
                        DiagnosticRegistrationOptions(documentSelector = null, interFileDependencies = true, workspaceDiagnostics = true),
                    )
                    provideNotebookDocumentSync(NotebookDocumentSyncRegistrationOptions(notebookSelector = emptyList(), id = "nb"))
                }
            }
        registered.capabilities.semanticTokensProvider shouldBe
            Either.right(SemanticTokensRegistrationOptions(documentSelector = null, legend = legend))
        registered.capabilities.diagnosticProvider shouldBe
            Either.right(DiagnosticRegistrationOptions(documentSelector = null, interFileDependencies = true, workspaceDiagnostics = true))
        registered.capabilities.notebookDocumentSync shouldBe
            Either.right(NotebookDocumentSyncRegistrationOptions(notebookSelector = emptyList(), id = "nb"))
    }

    @Test
    fun `text document sync options form replaces kind shorthand`() {
        val syncOptions =
            TextDocumentSyncOptions(
                openClose = true,
                change = TextDocumentSyncKind.Incremental,
                willSave = true,
                willSaveWaitUntil = true,
                save = Either.right(SaveOptions(includeText = true)),
            )
        val overridden =
            languageServer {
                capabilities {
                    textDocumentSync = TextDocumentSyncKind.Full
                    provideTextDocumentSync(syncOptions)
                }
            }
        overridden.capabilities.textDocumentSync shouldBe Either.right(syncOptions)

        val standalone =
            languageServer {
                capabilities {
                    provideTextDocumentSync(syncOptions)
                }
            }
        standalone.capabilities.textDocumentSync shouldBe Either.right(syncOptions)
    }

    @Test
    fun `text document navigation options forms replace boolean flags`() {
        val hoverOptions = HoverOptions(workDoneProgress = true)
        val definitionOptions = DefinitionOptions(workDoneProgress = true)
        val referencesOptions = ReferencesOptions(workDoneProgress = true)
        val documentHighlightOptions = DocumentHighlightOptions(workDoneProgress = true)
        val documentSymbolOptions = DocumentSymbolOptions(label = "Outline", workDoneProgress = true)

        val config =
            languageServer {
                capabilities {
                    hoverProvider = true
                    provideHover(hoverOptions)
                    definitionProvider = true
                    provideDefinition(definitionOptions)
                    referencesProvider = true
                    provideReferences(referencesOptions)
                    documentHighlightProvider = true
                    provideDocumentHighlight(documentHighlightOptions)
                    documentSymbolProvider = true
                    provideDocumentSymbol(documentSymbolOptions)
                }
            }

        config.capabilities.hoverProvider shouldBe Either.right(hoverOptions)
        config.capabilities.definitionProvider shouldBe Either.right(definitionOptions)
        config.capabilities.referencesProvider shouldBe Either.right(referencesOptions)
        config.capabilities.documentHighlightProvider shouldBe Either.right(documentHighlightOptions)
        config.capabilities.documentSymbolProvider shouldBe Either.right(documentSymbolOptions)
    }

    @Test
    fun `editing and workspace options forms replace boolean flags`() {
        val codeActionOptions =
            CodeActionOptions(
                codeActionKinds = listOf(CodeActionKind.QUICK_FIX, CodeActionKind.REFACTOR),
                resolveProvider = true,
                workDoneProgress = true,
            )
        val formattingOptions = DocumentFormattingOptions(workDoneProgress = true)
        val rangeFormattingOptions = DocumentRangeFormattingOptions(workDoneProgress = true, rangesSupport = true)
        val renameOptions = RenameOptions(prepareProvider = true, workDoneProgress = true)
        val workspaceSymbolOptions = WorkspaceSymbolOptions(resolveProvider = true, workDoneProgress = true)
        val inlineCompletionOptions = InlineCompletionOptions(workDoneProgress = true)

        val config =
            languageServer {
                capabilities {
                    codeActionProvider = true
                    provideCodeAction(codeActionOptions)
                    documentFormattingProvider = true
                    provideDocumentFormatting(formattingOptions)
                    documentRangeFormattingProvider = true
                    provideDocumentRangeFormatting(rangeFormattingOptions)
                    renameProvider = true
                    provideRename(renameOptions)
                    workspaceSymbolProvider = true
                    provideWorkspaceSymbol(workspaceSymbolOptions)
                    inlineCompletionProvider = true
                    provideInlineCompletion(inlineCompletionOptions)
                }
            }

        config.capabilities.codeActionProvider shouldBe Either.right(codeActionOptions)
        config.capabilities.documentFormattingProvider shouldBe Either.right(formattingOptions)
        config.capabilities.documentRangeFormattingProvider shouldBe Either.right(rangeFormattingOptions)
        config.capabilities.renameProvider shouldBe Either.right(renameOptions)
        config.capabilities.workspaceSymbolProvider shouldBe Either.right(workspaceSymbolOptions)
        config.capabilities.inlineCompletionProvider shouldBe Either.right(inlineCompletionOptions)
    }

    @Test
    fun `options forms work without setting boolean flags`() {
        val codeActionOptions = CodeActionOptions(codeActionKinds = listOf(CodeActionKind.QUICK_FIX), resolveProvider = true)
        val renameOptions = RenameOptions(prepareProvider = true)
        val workspaceSymbolOptions = WorkspaceSymbolOptions(resolveProvider = true)
        val inlineCompletionOptions = InlineCompletionOptions(workDoneProgress = true)

        val config =
            languageServer {
                capabilities {
                    provideCodeAction(codeActionOptions)
                    provideRename(renameOptions)
                    provideWorkspaceSymbol(workspaceSymbolOptions)
                    provideInlineCompletion(inlineCompletionOptions)
                }
            }

        config.capabilities.codeActionProvider shouldBe Either.right(codeActionOptions)
        config.capabilities.renameProvider shouldBe Either.right(renameOptions)
        config.capabilities.workspaceSymbolProvider shouldBe Either.right(workspaceSymbolOptions)
        config.capabilities.inlineCompletionProvider shouldBe Either.right(inlineCompletionOptions)
    }

    @Test
    fun `options forms win even when set before shorthand properties`() {
        val syncOptions =
            TextDocumentSyncOptions(
                openClose = true,
                change = TextDocumentSyncKind.Incremental,
                willSave = true,
                willSaveWaitUntil = true,
                save = Either.right(SaveOptions(includeText = true)),
            )
        val codeActionOptions = CodeActionOptions(codeActionKinds = listOf(CodeActionKind.QUICK_FIX), resolveProvider = true)
        val renameOptions = RenameOptions(prepareProvider = true)

        val config =
            languageServer {
                capabilities {
                    provideTextDocumentSync(syncOptions)
                    textDocumentSync = TextDocumentSyncKind.Full
                    provideCodeAction(codeActionOptions)
                    codeActionProvider = true
                    provideRename(renameOptions)
                    renameProvider = true
                }
            }

        config.capabilities.textDocumentSync shouldBe Either.right(syncOptions)
        config.capabilities.codeActionProvider shouldBe Either.right(codeActionOptions)
        config.capabilities.renameProvider shouldBe Either.right(renameOptions)
    }
}
