package org.jetbrains.kotlinx.ktfmt.format.visitor

import com.google.googlejavaformat.Doc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtContextReceiverList
import org.jetbrains.kotlin.psi.KtDynamicType
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtIntersectionType
import org.jetbrains.kotlin.psi.KtModifierList
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtProjectionKind
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeConstraint
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.children
import org.jetbrains.kotlinx.ktfmt.util.CONTEXT_PARAMETER_LIST

/** Formatter that handles formatting of all type-related elements. */
interface TypeFormatter {
  context(_: FormatterStateHolder)
  fun formatTypeReference(type: KtTypeReference)

  context(_: FormatterStateHolder)
  fun formatDynamicType(type: KtDynamicType)

  context(_: FormatterStateHolder)
  fun formatNullableType(type: KtNullableType)

  context(_: FormatterStateHolder)
  fun formatUserType(type: KtUserType)

  context(_: FormatterStateHolder)
  fun formatIntersectionType(type: KtIntersectionType)

  context(_: FormatterStateHolder)
  fun formatTypeProjection(type: KtTypeProjection)

  context(_: FormatterStateHolder)
  fun formatTypeParameter(parameter: KtTypeParameter)

  context(_: FormatterStateHolder)
  fun formatTypeConstraint(constraint: KtTypeConstraint)

  context(_: FormatterStateHolder)
  fun formatFunctionType(type: KtFunctionType)

  context(_: FormatterStateHolder)
  fun formatTypeAlias(typeAlias: KtTypeAlias)

  context(_: FormatterStateHolder)
  fun formatType(
      type: KtElement,
      typeElement: KtTypeElement?,
  )
}

internal class TypeFormatterImpl : TypeFormatter {
  context(_: FormatterStateHolder)
  override fun formatTypeReference(type: KtTypeReference) {
    formatType(type, type.typeElement)
  }

  context(_: FormatterStateHolder)
  override fun formatDynamicType(type: KtDynamicType) {
    builder.token("dynamic")
  }

  context(_: FormatterStateHolder)
  override fun formatNullableType(type: KtNullableType) {
    formatType(type, type.innerType)
    builder.token("?")
  }

  context(_: FormatterStateHolder)
  override fun formatUserType(type: KtUserType) {
    builder.sync(type)

    if (type.qualifier != null) {
      format(type.qualifier)
      builder.token(".")
    }
    format(type.referenceExpression)
    val typeArgumentList = type.typeArgumentList
    if (typeArgumentList != null) {
      builder.block(expressionBreakIndent) { format(typeArgumentList) }
    }
  }

  context(_: FormatterStateHolder)
  override fun formatIntersectionType(type: KtIntersectionType) {
    builder.sync(type)

    // TODO(strulovich): Should this have the same indentation behaviour as `x && y`?
    format(type.getLeftTypeRef())
    builder.space()
    builder.token("&")
    builder.space()
    format(type.getRightTypeRef())
  }

  context(_: FormatterStateHolder)
  override fun formatTypeProjection(type: KtTypeProjection) {
    builder.sync(type)
    val typeReference = type.typeReference
    when (type.projectionKind) {
      KtProjectionKind.IN -> {
        builder.token("in")
        builder.space()
        format(typeReference)
      }
      KtProjectionKind.OUT -> {
        builder.token("out")
        builder.space()
        format(typeReference)
      }
      KtProjectionKind.STAR -> builder.token("*")
      KtProjectionKind.NONE -> format(typeReference)
    }
  }

  context(_: FormatterStateHolder)
  override fun formatTypeParameter(parameter: KtTypeParameter) {
    builder.sync(parameter)
    format(parameter.modifierList)
    builder.token(parameter.nameIdentifier?.text ?: "")
    val extendsBound = parameter.extendsBound
    if (extendsBound != null) {
      builder.space()
      builder.token(":")
      builder.space()
      format(extendsBound)
    }
  }

  context(_: FormatterStateHolder)
  override fun formatTypeConstraint(constraint: KtTypeConstraint) {
    builder.sync(constraint)
    // TODO(nreid260): What about annotations on the type reference? `where @A T : Int`
    format(constraint.subjectTypeParameterName)
    builder.space()
    builder.token(":")
    builder.space()
    format(constraint.boundTypeReference)
  }

  context(_: FormatterStateHolder)
  override fun formatFunctionType(type: KtFunctionType) {
    builder.sync(type)

    (type.getStubOrPsiChild(CONTEXT_PARAMETER_LIST) as? KtContextReceiverList)?.let {
        functionTypeContextReceiverList ->
      formatContextReceiverList(functionTypeContextReceiverList)
      builder.space()
    }

    val receiver = type.receiver
    if (receiver != null) {
      format(receiver)
      builder.token(".")
    }
    builder.block(expressionBreakIndent) { format(type.parameterList) }
    builder.space()
    builder.token("->")
    builder.space()
    builder.block(expressionBreakIndent) { format(type.returnTypeReference) }
  }

  context(_: FormatterStateHolder)
  override fun formatTypeAlias(typeAlias: KtTypeAlias) {
    builder.sync(typeAlias)
    builder.block {
      format(typeAlias.modifierList)
      builder.token("typealias")
      builder.space()
      builder.token(typeAlias.nameIdentifier?.text ?: fail())
      format(typeAlias.typeParameterList)

      builder.space()
      builder.token("=")
      builder.breakOp(Doc.FillMode.INDEPENDENT, " ", expressionBreakIndent)
      builder.block(expressionBreakIndent) {
        format(typeAlias.getTypeReference())
        format(typeAlias.typeConstraintList)
        builder.guessToken(";")
      }
      builder.forcedBreak()
    }
  }

  context(_: FormatterStateHolder)
  override fun formatType(
      type: KtElement,
      typeElement: KtTypeElement?,
  ) {
    builder.sync(type)
    // Normally we'd visit the children nodes through accessors on 'typeReference', and we wouldn't
    // loop over children. However, in this case the [type] can have several modifier lists,
    // either be inside the parenthesis:
    // ... (@Composable (x) -> Unit)
    // or outside of them:
    // ... @Composable ((x) -> Unit)
    // or both:
    // ... @Composable (suspend (x) -> Unit)
    for (child in type.node.children()) {
      when {
        child.psi is KtModifierList -> format(child.psi)
        child.psi == typeElement -> format(typeElement)
        child.elementType == KtTokens.LPAR -> builder.token("(")
        child.elementType == KtTokens.RPAR -> builder.token(")")
      }
    }
  }
}
