package com.ermao.library.features.reader.presentation

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.features.reader.application.PdfTextPanel
import com.ermao.library.features.reader.application.PdfTextProblem
import com.ermao.library.features.reader.application.ReaderExcerptAction
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.ui.theme.WarmPageThemeValues

internal fun PdfTextProblem.label() = when (this) {
    PdfTextProblem.Blank -> R.string.reader_pdf_no_text
    PdfTextProblem.Missed -> R.string.reader_pdf_text_missed
    PdfTextProblem.Unavailable -> R.string.reader_pdf_text_unavailable
    PdfTextProblem.Changed -> R.string.reader_pdf_text_changed
    PdfTextProblem.TooLong -> R.string.reader_pdf_text_too_long
}

@Composable
internal fun ReaderPdfSpeechBar(voice: ReadAloud, phase: TtsPlaybackState) {
    Row(Modifier.fillMaxWidth().testTag("reader-pdf-speech"), horizontalArrangement = Arrangement.SpaceEvenly) {
        when (phase) {
            TtsPlaybackState.Playing -> ReaderPanelTool(R.string.reader_tts_pause, Icons.Outlined.Pause,
                Modifier.weight(1f).testTag("reader-tts-pause"), onClick = voice::pause)
            TtsPlaybackState.Paused -> ReaderPanelTool(R.string.reader_tts_play, Icons.Outlined.PlayArrow,
                Modifier.weight(1f).testTag("reader-tts-resume"), onClick = voice::resume)
            else -> {
                ReaderPanelTool(R.string.reader_tts_cancel, Icons.Outlined.Close,
                    Modifier.testTag("reader-tts-cancel"), onClick = voice::stop)
                return@Row
            }
        }
        ReaderPanelTool(R.string.reader_tts_stop, Icons.Outlined.Stop,
            Modifier.weight(1f).testTag("reader-tts-stop"), onClick = voice::stop)
    }
}

@Composable
internal fun ReaderPdfTextPanel(tools: ReaderPdfTextTools, reader: ReaderScreenController) {
    val state = tools.panel.collectAsStateWithLifecycle().value ?: return
    if (state is PdfTextPanel.Scan) {
        ReaderPageImageDialog(state.page, null, reader::pdfOcrSource, tools::dismiss)
        return
    }
    val context = LocalContext.current
    val lookupLabel = stringResource(R.string.reader_pdf_lookup)
    val theme = WarmPageThemeValues
    ReaderActionSheet(stringResource(R.string.reader_pdf_text), tools::dismiss) {
        if (state is PdfTextPanel.Translate) {
            ReaderTranslationTools(null, null, Modifier.fillMaxWidth(), state.text) {}
            return@ReaderActionSheet
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("reader-pdf-text"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
        ) {
            when (state) {
                PdfTextPanel.Loading -> CircularProgressIndicator()
                is PdfTextPanel.Missing -> {
                    Text(stringResource(state.reason.label()))
                    ReaderPanelTool(R.string.reader_comic_text, Icons.Outlined.DocumentScanner) { tools.recognize(state.page) }
                }
                is PdfTextPanel.Selection -> {
                    val value = state.value
                    ReaderQuotedText(value.quote, value.color, value.style, 4)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        ReaderPanelTool(R.string.reader_notes_copy, Icons.Outlined.ContentCopy) {
                            tools.act(value, ReaderExcerptAction.Copy)
                        }
                        ReaderPanelTool(R.string.reader_notes_mark, Icons.Outlined.Highlight) {
                            tools.act(value, ReaderExcerptAction.Mark)
                        }
                        ReaderPanelTool(R.string.reader_notes_note, Icons.Outlined.EditNote) {
                            tools.act(value, ReaderExcerptAction.Write)
                        }
                        ReaderPanelTool(R.string.reader_notes_search_in, Icons.Outlined.Search) {
                            tools.act(value, ReaderExcerptAction.Search)
                        }
                        ReaderPanelTool(R.string.reader_pdf_lookup, Icons.AutoMirrored.Outlined.MenuBook) {
                            val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                                .putExtra(Intent.EXTRA_PROCESS_TEXT, value.quote)
                                .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                            try {
                                context.startActivity(Intent.createChooser(intent, lookupLabel))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, R.string.reader_pdf_no_dictionary, Toast.LENGTH_SHORT).show()
                            }
                        }
                        ReaderPanelTool(R.string.reader_pdf_translate, Icons.Outlined.Translate) { tools.translate(value.quote) }
                        ReaderPanelTool(R.string.reader_tts_title, Icons.Outlined.Headphones) {
                            tools.dismiss()
                            reader.speakPdfSelection(value)
                        }
                        ReaderPanelTool(R.string.reader_notes_image, Icons.Outlined.Image) {
                            tools.act(value, ReaderExcerptAction.Image)
                        }
                    }
                }
            }
        }
    }
}
