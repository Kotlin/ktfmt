package org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang

import com.google.googlejavaformat.Doc
import com.google.googlejavaformat.Output
import com.google.googlejavaformat.layout.LayoutBuilder
import java.util.Optional
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlinx.ktfmt.format.visitor.ExpressionFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.FormatterStateHolder
import org.jetbrains.kotlinx.ktfmt.format.visitor.Indentation
import org.jetbrains.kotlinx.ktfmt.format.visitor.Indentation.Companion.ZERO
import org.jetbrains.kotlinx.ktfmt.format.visitor.block
import org.jetbrains.kotlinx.ktfmt.format.visitor.breakOp
import org.jetbrains.kotlinx.ktfmt.format.visitor.builder
import org.jetbrains.kotlinx.ktfmt.format.visitor.expressionBreakIndent
import org.jetbrains.kotlinx.ktfmt.format.visitor.format
import org.jetbrains.kotlinx.ktfmt.format.visitor.fullChain
import org.jetbrains.kotlinx.ktfmt.format.visitor.hasLineBreakingCommentBefore
import org.jetbrains.kotlinx.ktfmt.format.visitor.huggableBlock
import org.jetbrains.kotlinx.ktfmt.format.visitor.inAssignment
import org.jetbrains.kotlinx.ktfmt.format.visitor.isBlockLikeCall
import org.jetbrains.kotlinx.ktfmt.format.visitor.isPrefixedByLineBreak
import org.jetbrains.kotlinx.ktfmt.format.visitor.isPrefixedByLineComment
import org.jetbrains.kotlinx.ktfmt.format.visitor.openHuggable
import org.jetbrains.kotlinx.ktfmt.format.visitor.sync
import org.jetbrains.kotlinx.ktfmt.format.visitor.token

/**
 * Custom expression formatter for KotlinLang style.
 *
 * Implements a new unopinionated initializers formatting rule that preserves the user input:
 * - If there is a line break after the assignment operator, the initializer is formatted on a new
 *   line with an expression indent (same behaviour as
 *   [ExpressionFormatterImpl.formatAssignmentLikeExpression])
 * - If there is no line break after the assignment operator, the initializer is formatted on the
 *   same line as the assignment operator when its first line fits. Otherwise, it can break after
 *   the operator. Call chains are an exception: they stay on the assignment line and use selector
 *   breaks to wrap the rest of the chain.
 *
 * ```
 * fun exprBody1() = compute(alpha)
 *     ?: fallbackValue
 *
 * fun exprBody2() =
 *     compute(alpha) ?: fallbackValue
 * ```
 *
 * Overrides [formatBinaryExpression] to route **all** assignment-like binary expressions through
 * [formatAssignmentLikeExpression]. Hugs the block-like RHS of the first elvis operator when
 * possible.
 */
internal class KotlinLangExpressionFormatterImpl : ExpressionFormatterImpl() {
  context(_: FormatterStateHolder)
  override fun formatAssignmentLikeExpression(assignment: KtExpression, assignmentOp: String) {
    builder.token(assignmentOp)

    // if this is a call chain assignment, prefer selector breaks to the assignment breaks
    // therefore, we don't want to create a huggable block here
    if (!assignment.isPrefixedByLineBreak && assignment.hasCallChainPrefix) {
      builder.space()
      builder.block(ZERO) {
        builder.fenceComments()
        format(assignment)
      }
      return
    }

    val hugPoint = if (assignment.isPrefixedByLineBreak) null else LayoutBuilder.newHugPoint()
    builder.huggableBlock(hugPoint, ZERO, ZERO) {
      val movedToOwnLine = Output.BreakTag()
      val fillMode =
          if (assignment.isPrefixedByLineComment) Doc.FillMode.FORCED else Doc.FillMode.UNIFIED
      builder.breakOp(fillMode, " ", expressionBreakIndent, Optional.of(movedToOwnLine))

      val indent = Indentation.If(movedToOwnLine, expressionBreakIndent, ZERO)
      inAssignment(assignment, movedToOwnLine) {
        builder.block(indent) {
          builder.fenceComments()
          if (hugPoint != null) builder.hugPoint(hugPoint)
          format(assignment)
        }
      }
    }
  }

  /**
   * Returns whether the first line of this expression is owned by a call chain. Such expressions
   * prefer a selector break to a break after the assignment operator
   */
  private val KtExpression?.hasCallChainPrefix: Boolean
    get() =
        when (this) {
          is KtQualifiedExpression -> true
          is KtBinaryExpression -> left.hasCallChainPrefix
          is KtPostfixExpression -> baseExpression.hasCallChainPrefix
          is KtParenthesizedExpression -> expression.hasCallChainPrefix
          else -> false
        }

  /**
   * Keeps the first Elvis operator on the same line as its left operand when the RHS starts with a
   * block-like call.
   */
  context(_: FormatterStateHolder)
  override fun formatBinaryOperationToken(expression: KtBinaryExpression, isFirst: Boolean) {
    val canHug =
        !expression.operationReference.hasLineBreakingCommentBefore &&
            expression.right.startsWithBlockLikeCall

    if (expression.operationToken == KtTokens.ELVIS && isFirst && canHug) {
      val hugPoint = LayoutBuilder.newHugPoint()
      builder.openHuggable(expressionBreakIndent, ZERO, hugPoint)
      builder.breakOp(Doc.FillMode.UNIFIED, " ", ZERO)
      builder.token(expression.operationReference.text)
      builder.hugPoint(hugPoint)
      builder.space()
      return
    }
    super.formatBinaryOperationToken(expression, isFirst)
  }

  private val KtExpression?.startsWithBlockLikeCall: Boolean
    get() =
        when (this) {
          is KtCallExpression -> isBlockLikeCall
          is KtQualifiedExpression ->
              selectorExpression.isBlockLikeCall || receiverExpression.startsWithBlockLikeCall
          else -> false
        }

  context(_: FormatterStateHolder)
  override fun formatBinaryExpression(expression: KtBinaryExpression) {
    builder.sync(expression)
    val op = expression.operationToken

    if (KtTokens.ALL_ASSIGNMENTS.contains(op)) {
      format(expression.left)
      builder.space()
      formatAssignmentLikeExpression(expression.right!!, expression.operationReference.text)
      return
    }

    val allExpressions = expression.fullChain
    format(allExpressions.first().left)
    for ((index, currentExpression) in allExpressions.withIndex()) {
      formatBinaryOperationToken(currentExpression, isFirst = index == 0)
      format(currentExpression.right)
    }
    builder.close()
  }

  context(_: FormatterStateHolder)
  override fun formatCallableReferenceExpression(expression: KtCallableReferenceExpression) {
    builder.sync(expression)
    format(expression.receiverExpression)

    // For some reason, expression.receiverExpression doesn't contain the question-mark token in
    // case of a nullable type, e.g., in String?::isNullOrEmpty.
    // Instead, KtCallableReferenceExpression exposes a method that looks for the QUEST token in
    // its children.
    if (expression.hasQuestionMarks) {
      builder.token("?")
    }

    builder.token("::")
    format(expression.callableReference)
  }
}
