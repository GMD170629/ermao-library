package com.ermao.library.showcase

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.ermao.library.R
import com.ermao.library.features.audio.ui.MediaMiniPlayer
import com.ermao.library.features.content.bookPaperColor
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.model.ContinueReadingCard
import com.ermao.library.features.content.ui.*
import com.ermao.library.features.home.ui.ContinueReadingTask
import com.ermao.library.features.home.ui.HomeShelf
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.shared.modules.library.*
import com.ermao.library.ui.components.*
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.visual.fixtureRepository
import com.ermao.library.visual.fixtureRequestContext
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShowcaseActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var revised by rememberSaveable { mutableStateOf(true) }
            ShowcaseTheme(revised) { Gallery(revised) { revised = it } }
        }
    }
}

private val sections = listOf(
    WarmPageNavigationItem(0, R.string.showcase_books, Icons.Filled.Book, Icons.Outlined.Book, "books"),
    WarmPageNavigationItem(1, R.string.showcase_controls, Icons.Filled.Tune, Icons.Outlined.Tune, "controls"),
    WarmPageNavigationItem(2, R.string.showcase_feedback, Icons.Filled.Notifications, Icons.Outlined.Notifications, "feedback"),
    WarmPageNavigationItem(3, R.string.showcase_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "settings"),
)

@Composable
private fun Gallery(revised: Boolean, select: (Boolean) -> Unit) {
    val theme = WarmPageThemeValues
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val feedback = rememberWarmPageFeedbackState()
    val saved = stringResource(R.string.showcase_saved)
    val message = { scope.launch { feedback.showFeedback(saved, OperationFeedbackKind.Success) }; Unit }
    var excerpt by rememberSaveable { mutableStateOf(false) }
    val active by remember { derivedStateOf {
        if (!scroll.canScrollForward && scroll.canScrollBackward) sections.lastIndex else scroll.firstVisibleItemIndex
    } }
    WarmPageNavigationSuite(sections, active, { scope.launch { scroll.scrollToItem(it) } }) {
        WarmPageScaffold(
            WarmPageTopBarRole.Root, stringResource(R.string.showcase_name),
            titleMark = { BrandImage(Modifier.size(theme.components.page.brandMarkSize)) },
            topBarContainerColor = if (active == 0) bookPaperColor() else theme.colors.canvas,
            actionContent = {
                WarmPageSegmentedControl(
                    listOf(WarmPageChoice(false, stringResource(R.string.showcase_old)),
                        WarmPageChoice(true, stringResource(R.string.showcase_new))),
                    revised, select, Modifier.padding(end = theme.spacing.one).width(theme.spacing.eight * 2.5f),
                )
            },
            snackbarHost = { WarmPageSnackbarHost(feedback) },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), state = scroll,
                contentPadding = PaddingValues(bottom = theme.spacing.three),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.three)) {
                item("books") { BookSamples { excerpt = true } }
                item("controls") { Controls(message) }
                item("feedback") { Feedback() }
                item("settings") { Settings(Modifier.fillParentMaxHeight(), { excerpt = true }) { select(true) } }
            }
        }
    }
    if (excerpt) WarmPageModalBottomSheet(onDismissRequest = { excerpt = false }) {
        Column(Modifier.navigationBarsPadding().padding(theme.spacing.three),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
            Text(stringResource(R.string.showcase_chapter), style = theme.typography.readerChapter)
            Text(stringResource(R.string.showcase_excerpt), style = theme.typography.readerBody)
        }
    }
}

private val covers = listOf(R.raw.sample_ridge, R.raw.sample_tide, R.raw.sample_train, R.raw.sample_garden,
    R.raw.sample_kyoto, R.raw.sample_night, R.raw.sample_time)
private val books = listOf("山海之间" to "林野", "潮汐来信" to "江澜", "远行列车" to "白川", "纸上花园" to "桑榆",
    "两个人的京都" to "纪禾", "白昼尽头" to "沈墨", "看见时间的形状" to "顾言").mapIndexed { index, (title, author) ->
    BookCard("sample-$index", title, author, "fixture://gallery/$index", listOf(34, 62, 19, 82, 0, 0, 100)[index])
}

@Composable
private fun BookSamples(read: () -> Unit) {
    val theme = WarmPageThemeValues
    val context = fixtureRequestContext
    val resources = LocalResources.current
    val repo = remember(resources) {
        object : ContentRepository by fixtureRepository {
            override suspend fun loadCover(context: ContentRequestContext, apiPath: String, etag: String?) =
                withContext(Dispatchers.IO) {
                    val asset = covers[books.indexOfFirst { it.coverUrl == apiPath }]
                    val bytes = resources.openRawResource(asset).use { it.readBytes() }
                    ContentResult.Content(AuthenticatedCover(bytes, "image/webp", apiPath))
                }
        }
    }
    val inset = Modifier.padding(horizontal = theme.components.page.compactGutter)
    val hero = books.first()
    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
        ContinueReadingTask(ContinueReadingCard(hero, hero.title, stringResource(R.string.showcase_chapter), null),
            repo, context, { read() }, { read() }, Clock.systemDefaultZone())
        HomeShelf(stringResource(R.string.home_recent_reading), "recent", books.slice(listOf(1, 2, 3, 6)),
            repo, context, {})
        WarmPageSectionHeader(stringResource(R.string.home_recent_added), inset,
            showBookmark = theme.components.page.showPageArtwork)
        BookListItem(books[4], repo, context, inset.fillMaxWidth())
        WarmPageSectionHeader(stringResource(R.string.showcase_reader), inset)
        var playing by rememberSaveable { mutableStateOf(false) }
        MediaMiniPlayer(books[5].title, books[5].author, "", 0.34f, playing, true, { playing = !playing }, { playing = !playing },
            modifier = inset) {
            BookCover(books[5], repo, context, CoverRole.Compact, Modifier.width(theme.spacing.four))
        }
    }
}
