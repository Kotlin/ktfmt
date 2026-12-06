package org.jetbrains.kotlinx.ktfmt.util

import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.psi.KtContextReceiverList
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement

fun KtContextReceiverList.listToVisit(): List<KtElement> {
  return contextParameters.ifEmpty { contextReceivers() }
}

val CONTEXT_PARAMETER_LIST = KtNodeTypes.CONTEXT_PARAMETER_LIST

val KtDestructuringDeclarationEntry.ownValOrVarKeywordText: String?
  get() = ownValOrVarKeyword?.text
