package io.lsp4k.server

import io.lsp4k.protocol.CallHierarchyOptions
import io.lsp4k.protocol.CallHierarchyRegistrationOptions
import io.lsp4k.protocol.CodeActionKind
import io.lsp4k.protocol.CodeActionOptions
import io.lsp4k.protocol.CodeLensOptions
import io.lsp4k.protocol.CompletionOptions
import io.lsp4k.protocol.DeclarationOptions
import io.lsp4k.protocol.DeclarationRegistrationOptions
import io.lsp4k.protocol.DefinitionOptions
import io.lsp4k.protocol.DiagnosticOptions
import io.lsp4k.protocol.DiagnosticRegistrationOptions
import io.lsp4k.protocol.DocumentColorOptions
import io.lsp4k.protocol.DocumentColorRegistrationOptions
import io.lsp4k.protocol.DocumentFormattingOptions
import io.lsp4k.protocol.DocumentHighlightOptions
import io.lsp4k.protocol.DocumentLinkOptions
import io.lsp4k.protocol.DocumentOnTypeFormattingOptions
import io.lsp4k.protocol.DocumentRangeFormattingOptions
import io.lsp4k.protocol.DocumentSymbolOptions
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.Either3
import io.lsp4k.protocol.ExecuteCommandOptions
import io.lsp4k.protocol.FoldingRangeOptions
import io.lsp4k.protocol.FoldingRangeRegistrationOptions
import io.lsp4k.protocol.HoverOptions
import io.lsp4k.protocol.ImplementationOptions
import io.lsp4k.protocol.ImplementationRegistrationOptions
import io.lsp4k.protocol.InlayHintOptions
import io.lsp4k.protocol.InlayHintRegistrationOptions
import io.lsp4k.protocol.InlineCompletionOptions
import io.lsp4k.protocol.InlineValueOptions
import io.lsp4k.protocol.InlineValueRegistrationOptions
import io.lsp4k.protocol.LinkedEditingRangeOptions
import io.lsp4k.protocol.LinkedEditingRangeRegistrationOptions
import io.lsp4k.protocol.MonikerOptions
import io.lsp4k.protocol.MonikerRegistrationOptions
import io.lsp4k.protocol.NotebookDocumentSyncOptions
import io.lsp4k.protocol.NotebookDocumentSyncRegistrationOptions
import io.lsp4k.protocol.PositionEncodingKind
import io.lsp4k.protocol.ReferencesOptions
import io.lsp4k.protocol.RenameOptions
import io.lsp4k.protocol.SaveOptions
import io.lsp4k.protocol.SelectionRangeOptions
import io.lsp4k.protocol.SelectionRangeRegistrationOptions
import io.lsp4k.protocol.SemanticTokensLegend
import io.lsp4k.protocol.SemanticTokensOptions
import io.lsp4k.protocol.SemanticTokensRegistrationOptions
import io.lsp4k.protocol.ServerCapabilities
import io.lsp4k.protocol.ServerWorkspaceCapabilities
import io.lsp4k.protocol.SignatureHelpOptions
import io.lsp4k.protocol.TextDocumentFilter
import io.lsp4k.protocol.TextDocumentSyncKind
import io.lsp4k.protocol.TextDocumentSyncOptions
import io.lsp4k.protocol.TypeDefinitionOptions
import io.lsp4k.protocol.TypeDefinitionRegistrationOptions
import io.lsp4k.protocol.TypeHierarchyOptions
import io.lsp4k.protocol.TypeHierarchyRegistrationOptions
import io.lsp4k.protocol.WorkspaceSymbolOptions
import kotlinx.serialization.json.JsonPrimitive
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reflection guard verifying that every property of [ServerCapabilities] can be populated
 * through [ServerCapabilitiesBuilder], including every `Either` and `Either3` option and
 * registration form.
 */
class ServerCapabilitiesBuilderCompletenessTest {
    private val selector = listOf(TextDocumentFilter(language = "kotlin"))
    private val legend = SemanticTokensLegend(tokenTypes = listOf("class"), tokenModifiers = emptyList())

    @Test
    fun `every ServerCapabilities property is populated by the builder`() {
        val capabilities =
            languageServer {
                capabilities {
                    positionEncoding = PositionEncodingKind.UTF16
                    textDocumentSync = TextDocumentSyncKind.Incremental
                    notebookDocumentSync = NotebookDocumentSyncOptions(notebookSelector = emptyList())
                    hoverProvider = true
                    completionProvider = CompletionOptions(triggerCharacters = listOf("."))
                    signatureHelpProvider = SignatureHelpOptions(triggerCharacters = listOf("("))
                    declarationProvider = true
                    definitionProvider = true
                    typeDefinitionProvider = true
                    implementationProvider = true
                    referencesProvider = true
                    documentHighlightProvider = true
                    documentSymbolProvider = true
                    codeActionProvider = true
                    codeLensProvider = CodeLensOptions(resolveProvider = true)
                    documentLinkProvider = DocumentLinkOptions(resolveProvider = true)
                    colorProvider = true
                    documentFormattingProvider = true
                    documentRangeFormattingProvider = true
                    documentOnTypeFormattingProvider = DocumentOnTypeFormattingOptions(firstTriggerCharacter = ";")
                    renameProvider = true
                    foldingRangeProvider = true
                    executeCommandProvider = ExecuteCommandOptions(commands = listOf("example.run"))
                    selectionRangeProvider = true
                    linkedEditingRangeProvider = true
                    callHierarchyProvider = true
                    semanticTokensProvider = SemanticTokensOptions(legend = legend)
                    monikerProvider = true
                    typeHierarchyProvider = true
                    inlineValueProvider = true
                    inlineCompletionProvider = true
                    inlayHintProvider = true
                    diagnosticProvider = DiagnosticOptions(interFileDependencies = false, workspaceDiagnostics = false)
                    workspaceSymbolProvider = true
                    workspace = ServerWorkspaceCapabilities()
                    experimental = JsonPrimitive(true)
                }
            }.capabilities

        val fields = capabilityFields()
        assertTrue(fields.isNotEmpty(), "Expected ServerCapabilities to declare properties")

        val missing = fields.filter { capabilities.propertyValue(it.name) == null }.map { it.name }
        assertEquals(emptyList(), missing, "ServerCapabilities properties not populated by ServerCapabilitiesBuilder")
    }

    @Test
    fun `every union capability populates its option form through the builder`() {
        val capabilities =
            languageServer {
                capabilities {
                    provideTextDocumentSync(
                        TextDocumentSyncOptions(
                            openClose = true,
                            change = TextDocumentSyncKind.Incremental,
                            willSave = true,
                            willSaveWaitUntil = true,
                            save = Either.right(SaveOptions(includeText = true)),
                        ),
                    )
                    notebookDocumentSync = NotebookDocumentSyncOptions(notebookSelector = emptyList())
                    provideHover(HoverOptions(workDoneProgress = true))
                    provideDeclaration(DeclarationOptions(workDoneProgress = true))
                    provideDefinition(DefinitionOptions(workDoneProgress = true))
                    provideTypeDefinition(TypeDefinitionOptions(workDoneProgress = true))
                    provideImplementation(ImplementationOptions(workDoneProgress = true))
                    provideReferences(ReferencesOptions(workDoneProgress = true))
                    provideDocumentHighlight(DocumentHighlightOptions(workDoneProgress = true))
                    provideDocumentSymbol(DocumentSymbolOptions(label = "Outline", workDoneProgress = true))
                    provideCodeAction(
                        CodeActionOptions(
                            codeActionKinds = listOf(CodeActionKind.QUICK_FIX),
                            resolveProvider = true,
                        ),
                    )
                    provideDocumentColor(DocumentColorOptions(workDoneProgress = true))
                    provideDocumentFormatting(DocumentFormattingOptions(workDoneProgress = true))
                    provideDocumentRangeFormatting(DocumentRangeFormattingOptions(workDoneProgress = true, rangesSupport = true))
                    provideRename(RenameOptions(prepareProvider = true, workDoneProgress = true))
                    provideFoldingRange(FoldingRangeOptions(workDoneProgress = true))
                    provideSelectionRange(SelectionRangeOptions(workDoneProgress = true))
                    provideLinkedEditingRange(LinkedEditingRangeOptions(workDoneProgress = true))
                    provideCallHierarchy(CallHierarchyOptions(workDoneProgress = true))
                    semanticTokensProvider = SemanticTokensOptions(legend = legend)
                    provideMoniker(MonikerOptions(workDoneProgress = true))
                    provideTypeHierarchy(TypeHierarchyOptions(workDoneProgress = true))
                    provideInlineValue(InlineValueOptions(workDoneProgress = true))
                    provideInlineCompletion(InlineCompletionOptions(workDoneProgress = true))
                    provideInlayHint(InlayHintOptions(resolveProvider = true, workDoneProgress = true))
                    diagnosticProvider = DiagnosticOptions(interFileDependencies = false, workspaceDiagnostics = false)
                    provideWorkspaceSymbol(WorkspaceSymbolOptions(resolveProvider = true, workDoneProgress = true))
                }
            }.capabilities

        val syncOptions = assertNotNull(capabilities.textDocumentSync?.right, "Missing textDocumentSync option form")
        assertEquals(true, syncOptions.willSave, "Expected full TextDocumentSyncOptions from provideTextDocumentSync")
        assertEquals(true, syncOptions.willSaveWaitUntil, "Expected full TextDocumentSyncOptions from provideTextDocumentSync")
        assertEquals(true, syncOptions.save?.right?.includeText, "Expected SaveOptions(includeText = true) from provideTextDocumentSync")

        capabilityFields().forEach { field ->
            when (field.type) {
                Either::class.java -> {
                    val value = assertNotNull(capabilities.propertyValue(field.name) as? Either<*, *>, "Missing ${field.name}")
                    when (eitherShape(field)) {
                        EitherShape.OPTION_ON_LEFT_REGISTRATION_ON_RIGHT ->
                            assertNotNull(value.left, "Expected left option form for ${field.name}")
                        EitherShape.OPTION_ON_RIGHT ->
                            assertNotNull(value.right, "Expected right option form for ${field.name}")
                    }
                }
                Either3::class.java -> {
                    val value = assertNotNull(capabilities.propertyValue(field.name) as? Either3<*, *, *>, "Missing ${field.name}")
                    assertNotNull(value.second, "Expected second option form for ${field.name}")
                }
            }
        }
    }

    @Test
    fun `every registration capability populates its registration form through the builder`() {
        val capabilities =
            languageServer {
                capabilities {
                    provideNotebookDocumentSync(NotebookDocumentSyncRegistrationOptions(notebookSelector = emptyList(), id = "nb"))
                    provideDeclaration(DeclarationRegistrationOptions(documentSelector = selector, id = "decl"))
                    provideTypeDefinition(TypeDefinitionRegistrationOptions(documentSelector = selector, id = "typeDef"))
                    provideImplementation(ImplementationRegistrationOptions(documentSelector = selector, id = "impl"))
                    provideDocumentColor(DocumentColorRegistrationOptions(documentSelector = selector, id = "color"))
                    provideFoldingRange(FoldingRangeRegistrationOptions(documentSelector = selector, id = "fold"))
                    provideSelectionRange(SelectionRangeRegistrationOptions(documentSelector = selector, id = "sel"))
                    provideLinkedEditingRange(LinkedEditingRangeRegistrationOptions(documentSelector = selector, id = "linked"))
                    provideCallHierarchy(CallHierarchyRegistrationOptions(documentSelector = selector, id = "call"))
                    provideSemanticTokens(SemanticTokensRegistrationOptions(documentSelector = selector, legend = legend, id = "sem"))
                    provideMoniker(MonikerRegistrationOptions(documentSelector = selector))
                    provideTypeHierarchy(TypeHierarchyRegistrationOptions(documentSelector = selector, id = "type"))
                    provideInlineValue(InlineValueRegistrationOptions(documentSelector = selector, id = "inlineVal"))
                    provideInlayHint(InlayHintRegistrationOptions(documentSelector = selector, id = "inlay"))
                    provideDiagnostics(
                        DiagnosticRegistrationOptions(
                            documentSelector = selector,
                            interFileDependencies = true,
                            workspaceDiagnostics = true,
                            id = "diag",
                        ),
                    )
                }
            }.capabilities

        capabilityFields().forEach { field ->
            when (field.type) {
                Either3::class.java -> {
                    val value = assertNotNull(capabilities.propertyValue(field.name) as? Either3<*, *, *>, "Missing ${field.name}")
                    assertNotNull(value.third, "Expected third registration form for ${field.name}")
                }
                Either::class.java -> {
                    if (eitherShape(field) == EitherShape.OPTION_ON_LEFT_REGISTRATION_ON_RIGHT) {
                        val value = assertNotNull(capabilities.propertyValue(field.name) as? Either<*, *>, "Missing ${field.name}")
                        assertNotNull(value.right, "Expected right registration form for ${field.name}")
                    }
                }
            }
        }
    }

    private enum class EitherShape {
        OPTION_ON_RIGHT,
        OPTION_ON_LEFT_REGISTRATION_ON_RIGHT,
    }

    private companion object {
        fun capabilityFields(): List<Field> =
            ServerCapabilities::class.java.declaredFields.filter { field ->
                !Modifier.isStatic(field.modifiers) && !field.isSynthetic
            }

        fun eitherShape(field: Field): EitherShape {
            val parameterized =
                field.genericType as? ParameterizedType
                    ?: fail("Expected ParameterizedType for Either field ServerCapabilities.${field.name}")
            val left = parameterized.actualTypeArguments.getOrNull(0)?.rawClass()
            val right = parameterized.actualTypeArguments.getOrNull(1)?.rawClass()
            return when {
                left == Boolean::class.javaObjectType || left == TextDocumentSyncKind::class.java -> EitherShape.OPTION_ON_RIGHT
                right?.simpleName?.endsWith("RegistrationOptions") == true -> EitherShape.OPTION_ON_LEFT_REGISTRATION_ON_RIGHT
                else -> fail("Unrecognized Either<${left?.simpleName}, ${right?.simpleName}> shape on ServerCapabilities.${field.name}")
            }
        }

        fun Type.rawClass(): Class<*>? =
            when (this) {
                is Class<*> -> this
                is ParameterizedType -> rawType as? Class<*>
                is WildcardType -> upperBounds.firstOrNull()?.rawClass()
                else -> null
            }

        fun ServerCapabilities.propertyValue(fieldName: String): Any? {
            val getterName = "get" + fieldName.replaceFirstChar(Char::uppercaseChar)
            val getter =
                ServerCapabilities::class.java.methods.firstOrNull { method ->
                    !Modifier.isStatic(method.modifiers) &&
                        method.parameterCount == 0 &&
                        (method.name == getterName || method.name.startsWith("$getterName-"))
                }
            checkNotNull(getter) { "No getter found for ServerCapabilities.$fieldName" }
            return getter.invoke(this)
        }
    }
}
