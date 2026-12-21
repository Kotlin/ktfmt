package org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang

import com.google.googlejavaformat.Doc
import com.google.googlejavaformat.layout.LayoutBuilder
import org.jetbrains.kotlin.psi.KtBackingField
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtModifierList
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtTypeConstraintList
import org.jetbrains.kotlin.psi.KtTypeParameterList
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlinx.ktfmt.format.visitor.DeclarationFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.FormatterStateHolder
import org.jetbrains.kotlinx.ktfmt.format.visitor.Indentation.Companion.ZERO
import org.jetbrains.kotlinx.ktfmt.format.visitor.block
import org.jetbrains.kotlinx.ktfmt.format.visitor.blockIndent
import org.jetbrains.kotlinx.ktfmt.format.visitor.breakOp
import org.jetbrains.kotlinx.ktfmt.format.visitor.builder
import org.jetbrains.kotlinx.ktfmt.format.visitor.expressionBreakIndent
import org.jetbrains.kotlinx.ktfmt.format.visitor.forcedBreak
import org.jetbrains.kotlinx.ktfmt.format.visitor.format
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatAssignmentLikeExpression
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatCommaSeparatedList
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatModifierList
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatSuperTypeList
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatTypeConstraintList
import org.jetbrains.kotlinx.ktfmt.format.visitor.formatTypeParameterList
import org.jetbrains.kotlinx.ktfmt.format.visitor.hugPoint
import org.jetbrains.kotlinx.ktfmt.format.visitor.huggableBlock
import org.jetbrains.kotlinx.ktfmt.format.visitor.isPrefixedByLineBreak
import org.jetbrains.kotlinx.ktfmt.format.visitor.markHugPoint
import org.jetbrains.kotlinx.ktfmt.format.visitor.sync
import org.jetbrains.kotlinx.ktfmt.format.visitor.token

/**
 * Custom declaration formatter for KotlinLang style.
 *
 * - Uses [KotlinLangExpressionFormatterImpl.formatAssignmentLikeExpression] to format **both**
 *   property initializers and property delegates.
 *
 * - Uses [KotlinLangExpressionFormatterImpl.formatAssignmentLikeExpression] to format rhs of
 *   destructuring declarations.
 *
 * - A property's sole getter may stay on the same line as the property when it fits.
 *
 * - [formatClassOrObject] handles formatting of the supertype lists similar to how
 *   [formatAssignmentLikeExpression] works. General rule: preserve user-defined breaks after the
 *   `:` in the supertype list.
 */
internal class KotlinLangDeclarationFormatterImpl : DeclarationFormatterImpl() {
  context(_: FormatterStateHolder)
  override fun formatClassOrObject(classOrObject: KtClassOrObject) {
    builder.sync(classOrObject)
    val hugPoint = classOrObject.primaryConstructor?.let { hugPoint(it) }
    builder.block {
      classOrObject.modifierList?.let { formatModifierList(it) }
      builder.huggableBlock(hugPoint) {
        classOrObject.getDeclarationKeyword()?.let { builder.token(it.text) }

        classOrObject.nameIdentifier?.let { name ->
          builder.space()
          builder.token(name.text)
          format(classOrObject.typeParameterList)
        }
        format(classOrObject.primaryConstructor)

        var forceBreakBeforeTypeConstraints = false
        classOrObject.getSuperTypeList()?.let { superTypes ->
          forceBreakBeforeTypeConstraints =
              superTypes.entries.lastOrNull() is KtDelegatedSuperTypeEntry
          builder.space()
          builder.block {
            builder.token(":")
            val hugPoint =
                if (superTypes.isPrefixedByLineBreak) null else LayoutBuilder.newHugPoint()
            builder.huggableBlock(hugPoint, ZERO, ZERO) {
              builder.breakOp(
                  flat = " ",
                  plusIndent = expressionBreakIndent,
              )
              builder.block(expressionBreakIndent) {
                builder.fenceComments()
                // Only the break after ':' is flattened when hugging. The list's comma breaks
                // stay in a nested group, and the solver checks that its first rendered line fits.
                if (hugPoint != null) builder.hugPoint(hugPoint)
                formatSuperTypeList(superTypes)
              }
            }
          }
        }

        classOrObject.typeConstraintList?.let { typeConstraintList ->
          if (forceBreakBeforeTypeConstraints) {
            builder.forcedBreak(expressionBreakIndent)
          }
          formatTypeConstraintList(typeConstraintList)
        }

        classOrObject.body?.let {
          builder.space()
          builder.block { format(it) }
        }
      }
    }
    if (classOrObject.nameIdentifier != null) {
      builder.forcedBreak()
    }
  }

  context(_: FormatterStateHolder)
  override fun emitPropertyDeclaration(
      modifiers: KtModifierList?,
      valOrVarKeyword: String?,
      typeParameters: KtTypeParameterList?,
      receiver: KtTypeReference?,
      name: String?,
      type: KtTypeReference?,
      typeConstraintList: KtTypeConstraintList?,
      initializer: KtExpression?,
      delegate: KtPropertyDelegate?,
      accessors: List<KtPropertyAccessor>?,
      backingField: KtBackingField?,
  ) {
    format(modifiers)
    builder.block {
      builder.block {
        if (valOrVarKeyword != null) {
          builder.token(valOrVarKeyword)
          builder.space()
        }

        if (typeParameters != null) {
          formatTypeParameterList(typeParameters)
          builder.space()
        }

        // conditionally indent the name and initializer +4 if the type spans
        // multiple lines
        if (name != null) {
          if (receiver != null) {
            format(receiver)
            builder.token(".")
          }
          builder.token(name)
        }
      }

      builder.block(expressionBreakIndent, isEnabled = name != null) {
        // For example `: String` in `val thisIsALongName: String` or `fun f(): String`
        if (type != null) {
          if (name != null) {
            builder.token(":")
            builder.breakOp(Doc.FillMode.UNIFIED, " ", ZERO)
          }
          format(type)
        }
      }

      // For example `where T : Int` in a generic method
      if (typeConstraintList != null) {
        formatTypeConstraintList(typeConstraintList)
        builder.space()
      }

      // for example `by lazy { compute() }`
      if (delegate != null) {
        builder.space()
        formatAssignmentLikeExpression(delegate.expression!!, "by")
      } else if (initializer != null) {
        builder.space()
        formatAssignmentLikeExpression(initializer)
      }
    }
    // for example `field = value`, `private set`, or `get = 2 * field`
    val propertyComponents = buildList {
      if (backingField != null) {
        add(backingField)
      }
      if (accessors != null) {
        addAll(accessors)
      }
    }
        .sortedBy { it.startOffset }
    if (propertyComponents.isNotEmpty()) {
      val soleGetter = propertyComponents.singleOrNull() as? KtPropertyAccessor
      val canHugSoleGetter =
          soleGetter != null && soleGetter.isGetter && soleGetter.modifierList == null
      builder.block(blockIndent) {
        for (component in propertyComponents) {
          if (canHugSoleGetter) {
            builder.breakOp(" ")
          } else {
            builder.forcedBreak()
          }
          // The semicolon must come after the newline, or the output code will not parse.
          builder.guessToken(";")

          when (component) {
            is KtPropertyAccessor -> {
              builder.block {
                emitFunctionDeclaration(
                    contextReceiverList = null,
                    modifierList = component.modifierList,
                    keyword = component.namePlaceholder.text,
                    typeParameters = null,
                    receiverTypeReference = null,
                    name = null,
                    parameterList = component.parameterList,
                    typeConstraintList = null,
                    bodyExpression = component.bodyBlockExpression ?: component.bodyExpression,
                    typeOrDelegationCall = component.typeReference,
                )
              }
            }
            is KtBackingField -> emitBackingField(component)
            else -> error("Unexpected property component: ${component::class}")
          }
        }
      }
    }

    builder.guessToken(";")
  }

  context(_: FormatterStateHolder)
  override fun formatPrimaryConstructor(constructor: KtPrimaryConstructor) {
    builder.sync(constructor)
    if (constructor.hasConstructorKeyword()) {
      builder.breakOp(Doc.FillMode.UNIFIED, " ", ZERO)
      markHugPoint(constructor)
    }
    emitFunctionDeclaration(
        contextReceiverList = null,
        modifierList = constructor.modifierList,
        keyword = if (constructor.hasConstructorKeyword()) "constructor" else null,
        typeParameters = null,
        receiverTypeReference = null,
        name = null,
        parameterList = constructor.valueParameterList,
        typeConstraintList = null,
        bodyExpression = constructor.bodyExpression,
        typeOrDelegationCall = null,
    )
  }

  context(_: FormatterStateHolder)
  override fun formatDestructuringDeclaration(
      destructuringDeclaration: KtDestructuringDeclaration,
  ) {
    builder.sync(destructuringDeclaration)
    val modifierList = destructuringDeclaration.modifierList
    if (modifierList != null) {
      formatModifierList(modifierList)
      builder.forcedBreak()
    }
    val valOrVarKeyword = destructuringDeclaration.valOrVarKeyword
    if (valOrVarKeyword != null) {
      builder.token(valOrVarKeyword.text)
      builder.space()
    }
    val hasTrailingComma = destructuringDeclaration.trailingComma != null
    val openingDelimiter = destructuringDeclaration.lPar?.text
    val closingDelimiter = destructuringDeclaration.rPar?.text
    builder.block(expressionBreakIndent) {
      formatCommaSeparatedList(
          destructuringDeclaration.entries,
          forceMultiline = hasTrailingComma,
          prefix = openingDelimiter,
          postfix = closingDelimiter,
          breakBeforePostfix = true,
          breakAfterPrefix = true,
      )
    }
    val initializer = destructuringDeclaration.initializer
    if (initializer != null) {
      builder.space()
      formatAssignmentLikeExpression(initializer)
    }
  }
}
