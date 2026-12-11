package org.jetbrains.kotlinx.ktfmt.format

import com.google.googlejavaformat.layout.LayoutBuilder
import org.jetbrains.kotlinx.ktfmt.format.visitor.AbstractKotlinFormatter
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangAnnotationFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangCallFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangControlFlowExpressionFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangDeclarationFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangExpressionFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangFileFormatterImpl
import org.jetbrains.kotlinx.ktfmt.format.visitor.kotlinlang.KotlinLangListFormatterImpl

internal class KotlinLangInputAstVisitor(
    options: FormattingOptions,
    builder: LayoutBuilder,
) :
    AbstractKotlinFormatter(
        options,
        builder,
        annotationFormatter = KotlinLangAnnotationFormatterImpl(),
        callFormatter = KotlinLangCallFormatterImpl(),
        controlFlowExpressionFormatter = KotlinLangControlFlowExpressionFormatterImpl(),
        declarationFormatter = KotlinLangDeclarationFormatterImpl(),
        expressionFormatter = KotlinLangExpressionFormatterImpl(),
        fileFormatter = KotlinLangFileFormatterImpl(),
        listFormatter = KotlinLangListFormatterImpl(),
    )
