package org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang

import com.google.googlejavaformat.OpsBuilder
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlinx.ktfmt.format.visitor.FileFormatterImpl

/**
 * Custom file formatter for KotlinLang style.
 *
 * - Preserves line spacing between consecutive type aliases instead of forcing a blank line.
 */
internal class KotlinLangFileFormatterImpl : FileFormatterImpl() {
  override fun shouldPreserveLineBreak(
      prev: PsiElement?,
      curr: PsiElement,
  ): OpsBuilder.BlankLineWanted =
      if (prev is KtTypeAlias && curr is KtTypeAlias) {
        OpsBuilder.BlankLineWanted.PRESERVE
      } else {
        super.shouldPreserveLineBreak(prev, curr)
      }
}
