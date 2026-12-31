package com.ermao.library.features.reader.infrastructure

import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.shared.modules.reader.ReaderDocumentPresentation

/** Platform CSS that completes Readium's semantic theme mapping for authored backgrounds and links. */
internal object ReadiumPublicationVisualStyle {
    val markup: String = """
        <style data-shuku-reader-theme-adapter="v1">
        ${ReaderDocumentPresentation.publicationBackgroundCss}
        :root.readium-sepia-on {
          --RS__linkColor: ${GeneratedDesignTokens.Reader.Warm.Link} !important;
          --RS__visitedColor: ${GeneratedDesignTokens.Reader.Warm.Link} !important;
        }
        :root.readium-night-on {
          --RS__linkColor: ${GeneratedDesignTokens.Reader.Night.Link} !important;
          --RS__visitedColor: ${GeneratedDesignTokens.Reader.Night.Link} !important;
        }
        :root[style*="${GeneratedDesignTokens.Reader.Day.Canvas}" i] {
          --RS__linkColor: ${GeneratedDesignTokens.Reader.Day.Link} !important;
          --RS__visitedColor: ${GeneratedDesignTokens.Reader.Day.Link} !important;
        }
        :root[style*="${GeneratedDesignTokens.Reader.Green.Canvas}" i] {
          --RS__linkColor: ${GeneratedDesignTokens.Reader.Green.Link} !important;
          --RS__visitedColor: ${GeneratedDesignTokens.Reader.Green.Link} !important;
        }
        :root[style*="${GeneratedDesignTokens.Reader.EInk.Canvas}" i] {
          --RS__linkColor: ${GeneratedDesignTokens.Reader.EInk.Link} !important;
          --RS__visitedColor: ${GeneratedDesignTokens.Reader.EInk.Link} !important;
        }
        :root[style*="${GeneratedDesignTokens.Reader.EInk.Canvas}" i] a[href] {
          text-decoration: underline !important;
        }
        </style>
    """.trimIndent()
}
